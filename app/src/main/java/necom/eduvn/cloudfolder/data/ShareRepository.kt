package necom.eduvn.cloudfolder.data

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.tasks.await
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.data.model.Share
import necom.eduvn.cloudfolder.data.model.UserProfile
import javax.inject.Inject
import javax.inject.Singleton

// Một mục được chia sẻ với người dùng hiện tại: bản ghi share + folder/file thật (null nếu
// chủ sở hữu đã xóa hoặc không còn quyền đọc).
data class SharedEntry(val share: Share, val folder: Folder?, val file: CloudFile?)

// Chia sẻ chỉ xem giữa các tài khoản. Hai phần dữ liệu:
// - collection "shares": ai chia sẻ gì cho ai (để liệt kê và gỡ chia sẻ);
// - trường sharedWith trên folder/file của cả cây con: quyền đọc thực tế, để Security Rules
//   chỉ cần kiểm tra "uid có trong resource.data.sharedWith không".
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class ShareRepository @Inject constructor(
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
    private val repo: FirebaseRepository
) {

    private fun requireUid(): String =
        auth.currentUser?.uid ?: throw RepositoryException("Bạn cần đăng nhập.")

    private suspend inline fun <T> result(crossinline block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    // ============ Phía chủ sở hữu ============

    suspend fun shareFolder(folder: Folder, email: String): Result<Unit> = result {
        val uid = requireUid()
        if (folder.ownerId != uid) throw RepositoryException("Bạn không có quyền chia sẻ thư mục này.")
        val target = findUser(email)
        // Ghi sharedWith cho cả cây con: thư mục, thư mục con cháu và mọi file bên trong.
        val descendants = repo.collectDescendantFolders(uid, folder.id)
        val files = repo.getFilesInFolders(uid, listOf(folder.id) + descendants.map { it.id })
        val refs = (listOf(folder.id) + descendants.map { it.id }).map { firestore.collection("folders").document(it) } +
            files.map { firestore.collection("files").document(it.id) }
        updateInBatches(refs, FieldValue.arrayUnion(target.uid))
        writeShare(folder.id, Share.TYPE_FOLDER, folder.name, uid, target)
    }

    suspend fun shareFile(file: CloudFile, email: String): Result<Unit> = result {
        val uid = requireUid()
        if (file.ownerId != uid) throw RepositoryException("Bạn không có quyền chia sẻ file này.")
        val target = findUser(email)
        firestore.collection("files").document(file.id)
            .update("sharedWith", FieldValue.arrayUnion(target.uid)).await()
        writeShare(file.id, Share.TYPE_FILE, file.name, uid, target)
    }

    // Những người đang được chia sẻ một folder/file (để hiển thị và gỡ chia sẻ).
    suspend fun getSharesOf(resourceId: String): Result<List<Share>> = result {
        firestore.collection("shares")
            .whereEqualTo("ownerId", requireUid())
            .whereEqualTo("resourceId", resourceId)
            .get().await()
            .toObjects(Share::class.java)
            .sortedBy { it.sharedWithEmail }
    }

    // Gỡ chia sẻ: xóa uid khỏi sharedWith của cây con (trừ chỗ người đó vẫn được xem qua đường khác) rồi xóa bản ghi share.
    suspend fun unshare(share: Share): Result<Unit> = result {
        val uid = requireUid()
        if (share.ownerId != uid) throw RepositoryException("Bạn không có quyền gỡ chia sẻ này.")
        val target = share.sharedWithUid
        val isFolder = share.resourceType == Share.TYPE_FOLDER
        // Người nhận vẫn có thể xem qua đường khác, khi đó không được xóa uid khỏi sharedWith:
        // - thư mục cha của mục đang được chia sẻ cho họ -> giữ nguyên cả cây;
        // - một mục con/cháu được chia sẻ trực tiếp cho họ -> giữ nguyên nhánh đó.
        val resource = firestore.collection(if (isFolder) "folders" else "files").document(share.resourceId).get().await()
        val parentId = resource.getString(if (isFolder) "parentFolderId" else "folderId").orEmpty()
        val parentGrants = parentId.isNotEmpty() &&
            target in firestore.collection("folders").document(parentId).get().await()
                .toObject(Folder::class.java)?.sharedWith.orEmpty()
        if (!parentGrants) {
            val otherDirect = firestore.collection("shares")
                .whereEqualTo("ownerId", uid)
                .whereEqualTo("sharedWithUid", target)
                .get().await()
                .documents.mapNotNull { it.getString("resourceId") }
                .toSet() - share.resourceId
            val refs = if (isFolder) {
                val descendants = repo.collectDescendantFolders(uid, share.resourceId).associateBy { it.id }
                // Duyệt từ trên xuống: một thư mục còn quyền nếu nó hoặc một tổ tiên (trong cây con) còn chia sẻ trực tiếp.
                val keeps = mutableMapOf(share.resourceId to false)
                fun keeps(folderId: String): Boolean = keeps.getOrPut(folderId) {
                    folderId in otherDirect || keeps(descendants.getValue(folderId).parentFolderId)
                }
                val folderIds = listOf(share.resourceId) + descendants.keys
                val files = repo.getFilesInFolders(uid, folderIds)
                folderIds.filterNot { keeps(it) }.map { firestore.collection("folders").document(it) } +
                    files.filterNot { it.id in otherDirect || keeps(it.folderId) }
                        .map { firestore.collection("files").document(it.id) }
            } else {
                listOf(firestore.collection("files").document(share.resourceId))
            }
            updateInBatches(refs, FieldValue.arrayRemove(target))
        }
        firestore.collection("shares").document(share.id).delete().await()
        Unit
    }

    // Những gì mình đã chia sẻ cho người khác (tab Chia sẻ › "Tôi đã chia sẻ"), mới nhất trước.
    fun observeSharedByMe(): Flow<List<Share>> = flow {
        val uid = requireUid()
        emitAll(
            snapshots(firestore.collection("shares").whereEqualTo("ownerId", uid)) { snapshot ->
                snapshot.toObjects(Share::class.java).sortedByDescending { it.createdAt }
            }
        )
    }

    private suspend fun findUser(email: String): UserProfile {
        val normalized = email.trim().lowercase()
        if (normalized.isEmpty()) throw RepositoryException("Vui lòng nhập email người nhận.")
        if (normalized == auth.currentUser?.email?.lowercase()) {
            throw RepositoryException("Không thể chia sẻ cho chính mình.")
        }
        return firestore.collection("users")
            .whereEqualTo("email", normalized)
            .limit(1)
            .get().await()
            .toObjects(UserProfile::class.java)
            .firstOrNull()
            ?: throw RepositoryException("Không tìm thấy người dùng có email $normalized (người đó cần đăng nhập app ít nhất một lần).")
    }

    private suspend fun writeShare(resourceId: String, type: String, name: String, ownerId: String, target: UserProfile) {
        val id = Share.idFor(resourceId, target.uid)
        val share = Share(
            id = id,
            resourceId = resourceId,
            resourceType = type,
            resourceName = name,
            ownerId = ownerId,
            ownerEmail = auth.currentUser?.email.orEmpty(),
            sharedWithUid = target.uid,
            sharedWithEmail = target.email,
            createdAt = System.currentTimeMillis()
        )
        firestore.collection("shares").document(id).set(share).await()
    }

    // Một WriteBatch tối đa 500 thao tác: chia nhỏ khi cây thư mục lớn.
    private suspend fun updateInBatches(refs: List<DocumentReference>, sharedWith: FieldValue) {
        refs.chunked(450).forEach { chunk ->
            val batch = firestore.batch()
            chunk.forEach { batch.update(it, "sharedWith", sharedWith) }
            batch.commit().await()
        }
    }

    // ============ Phía người được chia sẻ ============

    // Các mục được chia sẻ trực tiếp với mình, mới nhất trước. Cập nhật real-time khi có
    // người chia sẻ thêm hoặc gỡ chia sẻ.
    fun observeSharedWithMe(): Flow<List<SharedEntry>> = flow {
        val uid = requireUid()
        val shares = snapshots(firestore.collection("shares").whereEqualTo("sharedWithUid", uid)) {
            it.toObjects(Share::class.java)
        }
        emitAll(shares.mapLatest { list -> loadEntries(list.sortedByDescending { it.createdAt }) })
    }

    // Nội dung một thư mục được chia sẻ. Lọc theo sharedWith để truy vấn khớp với Security Rules
    // (rules chỉ cho đọc document có uid của mình trong sharedWith).
    fun observeSharedFolder(folderId: String): Flow<Pair<List<Folder>, List<CloudFile>>> = flow {
        val uid = requireUid()
        val folders = snapshots(
            firestore.collection("folders")
                .whereEqualTo("parentFolderId", folderId)
                .whereArrayContains("sharedWith", uid)
        ) { snapshot -> snapshot.toObjects(Folder::class.java).filter { !it.isDeleted }.sortedBy { it.name.lowercase() } }
        val files = snapshots(
            firestore.collection("files")
                .whereEqualTo("folderId", folderId)
                .whereArrayContains("sharedWith", uid)
        ) { snapshot -> snapshot.toObjects(CloudFile::class.java).filter { !it.isDeleted }.sortedBy { it.name.lowercase() } }
        emitAll(combine(folders, files) { f, fi -> f to fi })
    }

    // Đọc từng document (không dùng query theo id): Security Rules đánh giá trên chính document đó.
    private suspend fun loadEntries(shares: List<Share>): List<SharedEntry> = coroutineScope {
        shares.map { share ->
            async {
                val collection = if (share.resourceType == Share.TYPE_FOLDER) "folders" else "files"
                val snapshot = try {
                    firestore.collection(collection).document(share.resourceId).get().await()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                SharedEntry(
                    share = share,
                    folder = if (share.resourceType == Share.TYPE_FOLDER) snapshot?.toObject(Folder::class.java)?.takeIf { !it.isDeleted } else null,
                    file = if (share.resourceType == Share.TYPE_FILE) snapshot?.toObject(CloudFile::class.java)?.takeIf { !it.isDeleted } else null
                )
            }
        }.awaitAll()
    }

    private fun <T> snapshots(query: Query, map: (QuerySnapshot) -> T): Flow<T> = callbackFlow {
        val registration = query.addSnapshotListener { snapshot, error ->
            if (error != null) {
                close(error)
                return@addSnapshotListener
            }
            if (snapshot != null) trySend(map(snapshot))
        }
        awaitClose { registration.remove() }
    }
}

package necom.eduvn.cloudfolder.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageMetadata
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import necom.eduvn.cloudfolder.data.local.CloudFolderDao
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.data.sync.CloudSync
import necom.eduvn.cloudfolder.data.sync.SyncStatus
import necom.eduvn.cloudfolder.di.ApplicationScope
import javax.inject.Inject
import javax.inject.Singleton

// Lỗi nghiệp vụ có thông báo hiển thị thẳng cho người dùng (chưa đăng nhập, không có quyền...).
class RepositoryException(message: String) : Exception(message)

// Một instance duy nhất cho toàn app, Hilt tự truyền các instance Firebase từ FirebaseModule.
// Thao tác một lần là suspend fun trả về Result. Dữ liệu để hiển thị (danh sách, thùng rác,
// thống kê) đọc từ Room - bản sao cục bộ do CloudSync giữ đồng bộ với Firestore - nên vẫn
// xem được khi offline. Thao tác ghi đi thẳng lên Firestore rồi tự chảy ngược về Room qua CloudSync.
@Singleton
class FirebaseRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
    private val storage: FirebaseStorage,
    private val dao: CloudFolderDao,
    private val sync: CloudSync,
    @ApplicationScope private val appScope: CoroutineScope
) {

    fun currentUserId(): String? = auth.currentUser?.uid

    private fun requireUid(): String =
        currentUserId() ?: throw RepositoryException("Bạn cần đăng nhập.")

    // Giống runCatching nhưng không nuốt CancellationException, để coroutine bị hủy vẫn dừng đúng.
    private suspend inline fun <T> result(crossinline block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    //Xác thực
    suspend fun register(email: String, password: String): Result<Unit> = result {
        auth.createUserWithEmailAndPassword(email, password).await()
        ensureUserProfile()
        Unit
    }

    suspend fun login(email: String, password: String): Result<Unit> = result {
        auth.signInWithEmailAndPassword(email, password).await()
        ensureUserProfile()
        Unit
    }

    // Ghi hồ sơ users/{uid} (email viết thường) để người khác tìm được uid này khi chia sẻ.
    // Best-effort: lỗi ở đây không được làm hỏng việc đăng nhập.
    suspend fun ensureUserProfile() {
        val user = auth.currentUser ?: return
        val email = user.email?.lowercase() ?: return
        try {
            firestore.collection("users").document(user.uid)
                .set(mapOf("uid" to user.uid, "email" to email), SetOptions.merge())
                .await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    // sharedWith của thư mục cha, để folder/file mới tạo bên trong được chia sẻ theo.
    // Đọc từ Room (thư mục của chính mình luôn có trong cache) nên không cần mạng.
    private suspend fun inheritedSharedWith(folderId: String): List<String> =
        if (folderId.isEmpty()) emptyList() else dao.getFolder(folderId)?.sharedWith.orEmpty()

    fun logout() {
        auth.signOut()
        // Xóa bản sao cục bộ để tài khoản đăng nhập sau không thấy dữ liệu của tài khoản này.
        appScope.launch { dao.clearAll() }
    }

    // Trạng thái đồng bộ của dữ liệu đang hiển thị (đang offline? lần cuối đồng bộ lúc nào?).
    fun observeSyncStatus(): Flow<SyncStatus> = flow { emitAll(sync.syncStatus(requireUid())) }

    // Đọc từ Room và giữ listener Firestore chạy trong lúc đang được quan sát.
    private fun <T> observeLocal(query: (uid: String) -> Flow<T>): Flow<T> = flow {
        emitAll(sync.whileSyncing(query(requireUid())))
    }


    //Hàm tạo folder: Trả về ID để dùng cho tính năng Move
    suspend fun createFolder(name: String, parentFolderId: String = ""): Result<String> = result {
        val uid = requireUid()
        val docRef = firestore.collection("folders").document()

        // Sử dụng Object thay vì mapOf để tránh sai tên trường
        val folder = Folder(
            id = docRef.id,
            name = name,
            createdAt = System.currentTimeMillis(),
            ownerId = uid,
            parentFolderId = parentFolderId,
            sharedWith = inheritedSharedWith(parentFolderId)
        )

        docRef.set(folder).await()
        docRef.id
    }

    fun observeFolders(parentFolderId: String = ""): Flow<List<Folder>> = observeLocal { uid ->
        dao.observeFolders(uid, parentFolderId).map { rows -> rows.map { it.toModel() } }
    }

    suspend fun updateFolderName(folderId: String, newName: String): Result<Unit> = result {
        requireUid()
        firestore.collection("folders").document(folderId).update("name", newName).await()
        Unit
    }

    fun observeFiles(folderId: String = ""): Flow<List<CloudFile>> = observeLocal { uid ->
        dao.observeFiles(uid, folderId).map { rows -> rows.map { it.toModel() } }
    }

    // Trả về file vừa tạo (id, loại file...) để bên gọi xử lý tiếp, ví dụ mô tả ảnh bằng AI.
    suspend fun uploadFile(
        folderId: String,
        fileUri: Uri,
        onProgress: (Int) -> Unit
    ): Result<CloudFile> = result {
        val uid = requireUid()
        val resolver = context.contentResolver
        val (fileName, mimeType, size) = withContext(Dispatchers.IO) {
            Triple(
                resolveDisplayName(resolver, fileUri) ?: "file_${System.currentTimeMillis()}",
                resolver.getType(fileUri) ?: "application/octet-stream",
                resolveSize(resolver, fileUri)
            )
        }

        // Nếu là ảnh, chạy OCR (ML Kit, on-device) để lấy chữ trong ảnh trước khi upload,
        // giúp file có thể được tìm kiếm theo nội dung, không chỉ theo tên.
        val extractedText = recognizeTextIfImage(fileUri, mimeType)

        // Mỗi file một object riêng theo id document: nếu đặt theo thư mục + tên, hai file trùng tên
        // (upload lại, hoặc upload sau khi file cũ đã được di chuyển đi) sẽ ghi đè lên nhau, và xóa
        // vĩnh viễn một file sẽ xóa luôn dữ liệu của file kia. Di chuyển file chỉ đổi folderId, không đổi path.
        val docRef = firestore.collection("files").document()
        val storagePath = "users/$uid/files/${docRef.id}/$fileName"
        val storageRef = storage.reference.child(storagePath)
        val metadata = StorageMetadata.Builder()
            .setContentType(mimeType)
            .build()

        storageRef.putFile(fileUri, metadata)
            .addOnProgressListener {
                val percent = (100.0 * it.bytesTransferred / it.totalByteCount).toInt()
                onProgress(percent)
            }
            .await()
        val url = storageRef.downloadUrl.await()

        // Chuyển sang dùng Object cho File luôn
        val newFile = CloudFile(
            id = docRef.id,
            name = fileName,
            downloadUrl = url.toString(),
            storagePath = storagePath,
            mimeType = mimeType,
            sizeBytes = size,
            createdAt = System.currentTimeMillis(),
            folderId = folderId, // File dùng folderId
            ownerId = uid,
            extractedText = extractedText,
            sharedWith = inheritedSharedWith(folderId)
        )
        docRef.set(newFile).await()
        newFile
    }

    // Best-effort: nếu file không phải ảnh, hoặc OCR lỗi/không đọc được chữ nào,
    // trả về text rỗng và vẫn tiếp tục upload bình thường.
    private suspend fun recognizeTextIfImage(fileUri: Uri, mimeType: String): String {
        if (!mimeType.startsWith("image/")) return ""
        return try {
            val image = withContext(Dispatchers.IO) { InputImage.fromFilePath(context, fileUri) }
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(image).await().text
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ""
        }
    }

    // Tải nội dung file về bộ nhớ (dùng cho tóm tắt AI).
    suspend fun downloadBytes(file: CloudFile): Result<ByteArray> = result {
        withContext(Dispatchers.IO) { java.net.URL(file.downloadUrl).readBytes() }
    }

    // Tải file về bộ nhớ tạm của app (cache/open/<id>/<tên>) để mở bằng ứng dụng khác qua FileProvider:
    // app khác (Word, trình xem PDF...) không mở được link https của Firebase Storage.
    // Đã có bản tạm đúng kích thước thì dùng lại, không tải lần nữa.
    suspend fun downloadToCache(file: CloudFile, onProgress: (Int) -> Unit): Result<java.io.File> = result {
        val dir = java.io.File(context.cacheDir, "open/${file.id}").apply { mkdirs() }
        val safeName = file.name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "file" }
        val target = java.io.File(dir, safeName)
        if (!(target.exists() && file.sizeBytes > 0 && target.length() == file.sizeBytes)) {
            downloadToUri(file, Uri.fromFile(target), onProgress).onFailure {
                target.delete()
                throw it
            }
        }
        target
    }

    // Tải file về vị trí người dùng chọn qua Storage Access Framework, báo tiến độ theo %.
    suspend fun downloadToUri(file: CloudFile, destinationUri: Uri, onProgress: (Int) -> Unit): Result<Unit> = result {
        withContext(Dispatchers.IO) {
            val connection = java.net.URL(file.downloadUrl).openConnection()
            connection.connect()
            val outputStream = context.contentResolver.openOutputStream(destinationUri)
                ?: throw RepositoryException("Không thể tạo file tại vị trí đã chọn")

            val contentLength = connection.contentLengthLong
            connection.getInputStream().use { input ->
                outputStream.use { output ->
                    var downloaded = 0L
                    var lastProgress = -1
                    val buffer = ByteArray(8192)
                    var bytesRead: Int
                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        ensureActive()
                        output.write(buffer, 0, bytesRead)
                        downloaded += bytesRead
                        // Tính bằng Long để không tràn số với file lớn.
                        val progress = if (contentLength > 0) (downloaded * 100 / contentLength).toInt() else -1
                        if (progress >= 0 && progress != lastProgress) {
                            lastProgress = progress
                            withContext(Dispatchers.Main) { onProgress(progress) }
                        }
                    }
                }
            }
        }
    }

    suspend fun updateFileName(fileId: String, newName: String): Result<Unit> = result {
        firestore.collection("files").document(fileId).update("name", newName).await()
        Unit
    }

    suspend fun deleteFilePermanently(file: CloudFile): Result<Unit> = result {
        val uid = requireUid()
        if (file.ownerId != uid) throw RepositoryException("Bạn không có quyền xóa file này.")
        val docRef = firestore.collection("files").document(file.id)
        try {
            storage.reference.child(file.storagePath).delete().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nếu xóa storage lỗi (ví dụ file ko tồn tại), vẫn cố xóa metadata
            docRef.delete()
            throw RepositoryException("Lỗi xóa storage nhưng đã xóa data: " + e.localizedMessage)
        }
        docRef.delete().await()
        Unit
    }

    // Đọc từ Room: trả về ngay kể cả khi offline (dữ liệu của lần đồng bộ gần nhất).
    suspend fun getAllFiles(): Result<List<CloudFile>> = result {
        dao.getAllFiles(requireUid()).map { it.toModel() }
    }

    // Di chuyển nhiều mục cùng lúc trong một WriteBatch: hoặc tất cả cùng chuyển, hoặc không mục nào.
    suspend fun moveItems(folderIds: List<String>, fileIds: List<String>, newParentId: String): Result<Unit> = result {
        val uid = requireUid()
        // Quyền xem đi theo vị trí: sharedWith của mỗi mục = của thư mục cha ∪ những người được chia sẻ
        // trực tiếp mục đó. Tính lại cho mục được chuyển và cả cây con, để chuyển vào thư mục đang chia sẻ
        // thì người nhận thấy được, chuyển ra thì mất quyền (trừ khi được chia sẻ trực tiếp).
        val targetShared = if (newParentId.isEmpty()) emptySet() else {
            firestore.collection("folders").document(newParentId).get().await()
                .toObject(Folder::class.java)?.sharedWith.orEmpty().toSet()
        }
        val directShares: Map<String, Set<String>> = firestore.collection("shares")
            .whereEqualTo("ownerId", uid)
            .get().await()
            .documents
            .groupBy({ it.getString("resourceId").orEmpty() }, { it.getString("sharedWithUid").orEmpty() })
            .mapValues { (_, uids) -> uids.toSet() }
        fun direct(id: String) = directShares[id].orEmpty()

        val updates = mutableListOf<Pair<DocumentReference, Map<String, Any>>>()
        fileIds.forEach { id ->
            updates += firestore.collection("files").document(id) to
                mapOf("folderId" to newParentId, "sharedWith" to (targetShared + direct(id)).toList())
        }
        folderIds.forEach { id ->
            val descendants = collectDescendantFolders(uid, id).associateBy { it.id }
            // Duyệt từ trên xuống: quyền của một thư mục con = quyền của cha nó ∪ chia sẻ trực tiếp.
            val shared = mutableMapOf(id to targetShared + direct(id))
            fun sharedOf(folderId: String): Set<String> = shared.getOrPut(folderId) {
                sharedOf(descendants.getValue(folderId).parentFolderId) + direct(folderId)
            }
            updates += firestore.collection("folders").document(id) to
                mapOf("parentFolderId" to newParentId, "sharedWith" to sharedOf(id).toList())
            descendants.keys.forEach { childId ->
                updates += firestore.collection("folders").document(childId) to mapOf("sharedWith" to sharedOf(childId).toList())
            }
            getFilesInFolders(uid, listOf(id) + descendants.keys).forEach { file ->
                updates += firestore.collection("files").document(file.id) to
                    mapOf("sharedWith" to (sharedOf(file.folderId) + direct(file.id)).toList())
            }
        }
        // Một WriteBatch tối đa 500 thao tác.
        updates.chunked(450).forEach { chunk ->
            val batch = firestore.batch()
            chunk.forEach { (ref, fields) -> batch.update(ref, fields) }
            batch.commit().await()
        }
    }

    // Tải nhiều file vào một thư mục người dùng chọn (ACTION_OPEN_DOCUMENT_TREE).
    // Trả về số file tải thành công; dừng ở file lỗi đầu tiên.
    suspend fun downloadToTree(files: List<CloudFile>, treeUri: Uri, onProgress: (Int) -> Unit): Result<Int> = result {
        val directory = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw RepositoryException("Không mở được thư mục đã chọn")
        files.forEachIndexed { index, file ->
            val target = directory.createFile(file.mimeType.ifEmpty { "application/octet-stream" }, file.name)
                ?: throw RepositoryException("Không tạo được file ${file.name}")
            downloadToUri(file, target.uri) { percent -> onProgress((index * 100 + percent) / files.size) }
                .getOrThrow()
        }
        files.size
    }

    // Một file của mình, đọc từ Room (dùng cho màn hình hỏi đáp tài liệu).
    suspend fun getFile(fileId: String): Result<CloudFile> = result {
        dao.getFile(fileId)?.toModel() ?: throw RepositoryException("Không tìm thấy file")
    }

    // File bất kỳ mình được xem: thử Room trước (file của mình), không có thì đọc Firestore
    // (file người khác chia sẻ — Security Rules đánh giá trên chính document này).
    suspend fun fetchFile(fileId: String): Result<CloudFile> = result {
        dao.getFile(fileId)?.toModel()
            ?: firestore.collection("files").document(fileId).get().await().toObject(CloudFile::class.java)
            ?: throw RepositoryException("Không tìm thấy file")
    }

    suspend fun getFolder(folderId: String): Result<Folder> = result {
        dao.getFolder(folderId)?.toModel() ?: throw RepositoryException("Không tìm thấy thư mục")
    }

    // Toàn bộ thư mục / file (chưa xóa) của mình, cập nhật liên tục: dùng cho trang chủ,
    // breadcrumb, số mục trong thư mục và thống kê nhanh ở tab Tôi.
    fun observeAllFolders(): Flow<List<Folder>> = observeLocal { uid ->
        dao.observeAllFolders(uid).map { rows -> rows.map { it.toModel() } }
    }

    fun observeAllFiles(): Flow<List<CloudFile>> = observeLocal { uid ->
        dao.observeAllFiles(uid).map { rows -> rows.map { it.toModel() } }
    }

    fun currentUserEmail(): String = auth.currentUser?.email.orEmpty()

    suspend fun getAllFolders(): Result<List<Folder>> = result {
        dao.getAllFolders(requireUid()).map { it.toModel() }
    }

    suspend fun updateImageDescription(fileId: String, description: String): Result<Unit> = result {
        firestore.collection("files").document(fileId).update("imageDescription", description).await()
        Unit
    }

    suspend fun updateFileSummary(fileId: String, summary: String): Result<Unit> = result {
        firestore.collection("files").document(fileId).update("summary", summary).await()
        Unit
    }


    // ============ Thùng rác (Trash) ============
    // "Xóa" trong UI thông thường chỉ đánh dấu isDeleted = true (trashFile/trashFolder) để
    // có thể khôi phục. Xóa vĩnh viễn (deleteFilePermanently/deleteFolderPermanently) chỉ được
    // gọi từ màn hình Thùng rác.

    suspend fun trashFile(file: CloudFile): Result<Unit> = result {
        val uid = requireUid()
        if (file.ownerId != uid) throw RepositoryException("Bạn không có quyền xóa file này.")

        firestore.collection("files").document(file.id)
            .update(mapOf("isDeleted" to true, "deletedAt" to System.currentTimeMillis()))
            .await()
        Unit
    }

    // Xóa thư mục: nó thành một gốc thùng rác (deletedAt > 0); cả cây con bị xóa kéo theo (chỉ isDeleted = true).
    // Con cháu đã bị xóa riêng từ trước giữ nguyên deletedAt nên vẫn là một dòng riêng trong Thùng rác.
    suspend fun trashFolder(folder: Folder): Result<Unit> = result {
        val uid = requireUid()
        if (folder.ownerId != uid) throw RepositoryException("Bạn không có quyền xóa thư mục này.")

        val tree = loadTree(uid)
        val folderIds = descendantFolderIds(folder.id, tree)
        val fileIds = (listOf(folder.id) + folderIds).flatMap { id -> tree.filesByFolder[id].orEmpty() }.map { it.id }
        val pulledAlong = mapOf<String, Any>("isDeleted" to true)
        commitUpdates(
            listOf(
                firestore.collection("folders").document(folder.id) to
                    mapOf<String, Any>("isDeleted" to true, "deletedAt" to System.currentTimeMillis())
            ) +
                folderIds.map { firestore.collection("folders").document(it) to pulledAlong } +
                fileIds.map { firestore.collection("files").document(it) to pulledAlong }
        )
    }

    // Khôi phục (xem TrashRules.kt). Thư mục chứa mục vẫn bình thường -> về đúng chỗ cũ. Thư mục chứa cũng đang
    // ở thùng rác -> withParents = true: khôi phục luôn các thư mục đó; false: đưa mục ra "Tệp của tôi".
    // Không bao giờ để một mục "còn sống" nằm trong thư mục đã xóa (sẽ vô hình ở mọi nơi).
    suspend fun restoreFile(file: CloudFile, withParents: Boolean = false): Result<RestoreResult> = result {
        restoreItem(file.id, isFolder = false, withParents = withParents)
    }

    suspend fun restoreFolder(folder: Folder, withParents: Boolean = false): Result<RestoreResult> = result {
        restoreItem(folder.id, isFolder = true, withParents = withParents)
    }

    private suspend fun restoreItem(id: String, isFolder: Boolean, withParents: Boolean): RestoreResult {
        val uid = requireUid()
        val tree = loadTree(uid)
        val parentId = if (isFolder) {
            tree.foldersById[id]?.parentFolderId
        } else {
            tree.files.firstOrNull { it.id == id }?.folderId
        } ?: throw RepositoryException("Không tìm thấy mục cần khôi phục (có thể đã bị xóa vĩnh viễn).")

        val location = locate(parentId, tree)
        val mode = when {
            location.inPlace -> RestoreMode.IN_PLACE
            withParents && !location.brokenPath -> RestoreMode.WITH_PARENTS
            else -> RestoreMode.TO_ROOT
        }

        val folderIds = LinkedHashSet<String>()
        val fileIds = LinkedHashSet<String>()
        if (mode == RestoreMode.WITH_PARENTS) {
            location.trashedAncestors.forEach { ancestor ->
                val set = restoreSetForFolder(ancestor.id, tree)
                folderIds += set.folderIds
                fileIds += set.fileIds
            }
        }
        if (isFolder) {
            val set = restoreSetForFolder(id, tree)
            folderIds += set.folderIds
            fileIds += set.fileIds
        } else {
            fileIds += id
        }

        // Đưa ra "Tệp của tôi" trước (moveItems tính lại sharedWith theo vị trí mới); nếu bước khôi phục sau
        // đó lỗi thì mục vẫn nằm trong thùng rác, không bị mất.
        if (mode == RestoreMode.TO_ROOT) {
            moveItems(if (isFolder) listOf(id) else emptyList(), if (isFolder) emptyList() else listOf(id), "").getOrThrow()
        }
        val restored = mapOf<String, Any>("isDeleted" to false, "deletedAt" to 0L)
        commitUpdates(
            folderIds.map { firestore.collection("folders").document(it) to restored } +
                fileIds.map { firestore.collection("files").document(it) to restored }
        )
        return RestoreResult(
            mode,
            if (mode == RestoreMode.WITH_PARENTS) location.trashedAncestors.map { it.name } else emptyList()
        )
    }

    // Xóa vĩnh viễn folder + toàn bộ con cháu: xóa file trên Storage rồi xóa mọi document liên quan.
    // Mục còn sống lỡ nằm trong cây (dữ liệu lỗi cũ) được đưa ra "Tệp của tôi" trước, không bị xóa nhầm.
    suspend fun deleteFolderPermanently(folder: Folder): Result<Unit> = result {
        val uid = requireUid()
        if (folder.ownerId != uid) throw RepositoryException("Bạn không có quyền xóa thư mục này.")

        val tree = repairOrphans(uid, loadTree(uid))
        val allFolderIds = listOf(folder.id) + descendantFolderIds(folder.id, tree)
        val files = allFolderIds.flatMap { tree.filesByFolder[it].orEmpty() }
        deleteFilesFromStorage(files)
        commitDeletes(
            files.map { firestore.collection("files").document(it.id) } +
                allFolderIds.map { firestore.collection("folders").document(it) }
        )
    }

    // Dọn sạch thùng rác: xóa vĩnh viễn mọi folder/file đang có isDeleted=true của user
    // (sau khi cứu các mục còn sống bị kẹt trong thư mục đã xóa, nếu có).
    suspend fun emptyTrash(): Result<Unit> = result {
        val uid = requireUid()
        val tree = repairOrphans(uid, loadTree(uid))
        val files = tree.files.filter { it.isDeleted }
        deleteFilesFromStorage(files)
        commitDeletes(
            files.map { firestore.collection("files").document(it.id) } +
                tree.folders.filter { it.isDeleted }.map { firestore.collection("folders").document(it.id) }
        )
    }

    // Tự động dọn các mục đã nằm trong thùng rác quá TRASH_RETENTION_DAYS ngày.
    // Chỉ xét các mục người dùng CHỦ ĐỘNG xóa (deletedAt > 0); con cháu bị kéo theo
    // (deletedAt == 0) sẽ tự bị dọn cùng khi tổ tiên của chúng bị xóa vĩnh viễn.
    // Trước đó sửa luôn dữ liệu lỗi cũ: mục còn sống nằm trong thư mục đã xóa (vô hình) được đưa ra "Tệp của tôi".
    suspend fun purgeExpiredTrash(): Result<Unit> = result {
        val uid = requireUid()
        val cutoff = System.currentTimeMillis() - TRASH_RETENTION_DAYS * 24L * 60 * 60 * 1000
        val tree = repairOrphans(uid, loadTree(uid))

        val expiredFolders = tree.folders.filter { it.isDeleted && it.deletedAt in 1 until cutoff }
        val expiredFiles = tree.files.filter { it.isDeleted && it.deletedAt in 1 until cutoff }

        // Xóa song song; xóa hết rồi mới báo lỗi đầu tiên (nếu có), giống hành vi cũ.
        val failure = coroutineScope {
            expiredFolders.map { async { deleteFolderPermanently(it) } } +
                expiredFiles.map { async { deleteFilePermanently(it) } }
        }.awaitAll().firstNotNullOfOrNull { it.exceptionOrNull() }
        if (failure != null) throw failure
    }

    // Toàn bộ thư mục/tệp của user, kể cả đã xóa, đọc từ máy chủ (thao tác thùng rác dựa trên dữ liệu thật).
    private suspend fun loadTree(uid: String): TrashTree = coroutineScope {
        val folders = async {
            firestore.collection("folders").whereEqualTo("ownerId", uid).get().await().toObjects(Folder::class.java)
        }
        val files = async {
            firestore.collection("files").whereEqualTo("ownerId", uid).get().await().toObjects(CloudFile::class.java)
        }
        TrashTree(folders.await(), files.await())
    }

    // Đưa các mục mồ côi (còn sống nhưng cha đã bị xóa / không còn) ra "Tệp của tôi". Trả về cây đã cập nhật.
    private suspend fun repairOrphans(uid: String, tree: TrashTree): TrashTree {
        val orphans = orphanRoots(tree)
        if (orphans.folderIds.isEmpty() && orphans.fileIds.isEmpty()) return tree
        moveItems(orphans.folderIds.toList(), orphans.fileIds.toList(), "").getOrThrow()
        return loadTree(uid)
    }

    // Một WriteBatch tối đa 500 thao tác.
    private suspend fun commitUpdates(updates: List<Pair<DocumentReference, Map<String, Any>>>) {
        updates.chunked(450).forEach { chunk ->
            val batch = firestore.batch()
            chunk.forEach { (ref, fields) -> batch.update(ref, fields) }
            batch.commit().await()
        }
    }

    private suspend fun commitDeletes(refs: List<DocumentReference>) {
        refs.chunked(450).forEach { chunk ->
            val batch = firestore.batch()
            chunk.forEach { batch.delete(it) }
            batch.commit().await()
        }
    }

    // Chỉ hiện các mục người dùng CHỦ ĐỘNG xóa (deletedAt > 0) trong màn Thùng rác,
    // không hiện từng folder/file con bị kéo theo khi cha của nó bị xóa.
    fun observeTrashedFolders(): Flow<List<Folder>> = observeLocal { uid ->
        dao.observeTrashedFolders(uid).map { rows -> rows.map { it.toModel() } }
    }

    // Mọi thư mục kể cả đã xóa: Thùng rác dùng để hiện "nơi ở cũ" và biết thư mục chứa có đang bị xóa không.
    fun observeEveryFolder(): Flow<List<Folder>> = observeLocal { uid ->
        dao.observeEveryFolder(uid).map { rows -> rows.map { it.toModel() } }
    }

    fun observeTrashedFiles(): Flow<List<CloudFile>> = observeLocal { uid ->
        dao.observeTrashedFiles(uid).map { rows -> rows.map { it.toModel() } }
    }

    // Duyệt đệ quy toàn bộ cây con của một folder (không bao gồm chính nó), các nhánh chạy song song.
    // Khác bản cũ: lỗi mạng giữa chừng giờ làm thao tác thất bại hẳn, thay vì âm thầm
    // chỉ xóa/khôi phục được một phần cây thư mục.
    internal suspend fun collectDescendantFolders(uid: String, rootFolderId: String): List<Folder> =
        coroutineScope {
            val children = firestore.collection("folders")
                .whereEqualTo("ownerId", uid)
                .whereEqualTo("parentFolderId", rootFolderId)
                .get().await()
                .toObjects(Folder::class.java)
            children + children
                .map { child -> async { collectDescendantFolders(uid, child.id) } }
                .awaitAll()
                .flatten()
        }

    // Lấy toàn bộ file có folderId nằm trong danh sách đã cho (chia nhỏ vì whereIn giới hạn 30 phần tử).
    internal suspend fun getFilesInFolders(uid: String, folderIds: List<String>): List<CloudFile> =
        coroutineScope {
            folderIds.chunked(30)
                .map { chunk ->
                    async {
                        firestore.collection("files")
                            .whereEqualTo("ownerId", uid)
                            .whereIn("folderId", chunk)
                            .get().await()
                            .toObjects(CloudFile::class.java)
                    }
                }
                .awaitAll()
                .flatten()
        }

    // Xóa (best-effort) từng file khỏi Storage, bỏ qua lỗi (ví dụ file đã không còn tồn tại)
    // để không chặn việc dọn document ở Firestore.
    private suspend fun deleteFilesFromStorage(files: List<CloudFile>) = coroutineScope {
        files.map { file ->
            async {
                try {
                    storage.reference.child(file.storagePath).delete().await()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        }.awaitAll()
    }

    private fun resolveDisplayName(resolver: ContentResolver, uri: Uri): String? {
        resolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && nameIndex >= 0) {
                return cursor.getString(nameIndex)
            }
        }
        return null
    }

    private fun resolveSize(resolver: ContentResolver, uri: Uri): Long {
        resolver.query(uri, null, null, null, null)?.use { cursor ->
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (cursor.moveToFirst() && sizeIndex >= 0) {
                return cursor.getLong(sizeIndex)
            }
        }
        return 0L
    }

    companion object {
        const val TRASH_RETENTION_DAYS = 30
        // Hạn mức hiển thị trên giao diện (gói miễn phí); app không chặn upload khi vượt.
        const val STORAGE_QUOTA_BYTES = 5L * 1024 * 1024 * 1024
    }
}

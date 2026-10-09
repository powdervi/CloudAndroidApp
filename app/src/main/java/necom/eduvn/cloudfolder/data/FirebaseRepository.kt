package necom.eduvn.cloudfolder.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageMetadata
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import javax.inject.Inject
import javax.inject.Singleton

// Lỗi nghiệp vụ có thông báo hiển thị thẳng cho người dùng (chưa đăng nhập, không có quyền...).
class RepositoryException(message: String) : Exception(message)

// Một instance duy nhất cho toàn app, Hilt tự truyền các instance Firebase từ FirebaseModule.
// Thao tác một lần là suspend fun trả về Result; dữ liệu real-time là Flow (listener Firestore
// tự gỡ khi bên thu ngừng collect, không cần giữ ListenerRegistration ở Fragment).
@Singleton
class FirebaseRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
    private val storage: FirebaseStorage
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
        Unit
    }

    suspend fun login(email: String, password: String): Result<Unit> = result {
        auth.signInWithEmailAndPassword(email, password).await()
        Unit
    }

    fun logout() {
        auth.signOut()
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
            parentFolderId = parentFolderId
        )

        docRef.set(folder).await()
        docRef.id
    }

    fun observeFolders(parentFolderId: String = ""): Flow<List<Folder>> = callbackFlow {
        val uid = requireUid()
        val registration = firestore.collection("folders")
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("parentFolderId", parentFolderId)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val data = snapshot?.documents?.mapNotNull { doc ->
                    doc.toObject(Folder::class.java)
                }.orEmpty().filter { !it.isDeleted }
                trySend(data)
            }
        awaitClose { registration.remove() }
    }

    suspend fun updateFolderName(folderId: String, newName: String): Result<Unit> = result {
        requireUid()
        firestore.collection("folders").document(folderId).update("name", newName).await()
        Unit
    }

    fun observeFiles(folderId: String = ""): Flow<List<CloudFile>> = callbackFlow {
        val uid = requireUid()
        val registration = firestore.collection("files")
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("folderId", folderId)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val data = snapshot?.documents?.mapNotNull { doc ->
                    doc.toObject(CloudFile::class.java)
                }.orEmpty().filter { !it.isDeleted }
                trySend(data)
            }
        awaitClose { registration.remove() }
    }

    suspend fun uploadFile(
        folderId: String,
        fileUri: Uri,
        onProgress: (Int) -> Unit
    ): Result<Unit> = result {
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

        val storagePath = if (folderId.isEmpty()) {
            "users/$uid/files/$fileName"
        } else {
            "users/$uid/folders/$folderId/$fileName"
        }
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

        val docRef = firestore.collection("files").document()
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
            extractedText = extractedText
        )
        docRef.set(newFile).await()
        Unit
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

    suspend fun getAllFiles(): Result<List<CloudFile>> = result {
        val uid = requireUid()
        firestore.collection("files")
            .whereEqualTo("ownerId", uid)
            .get().await()
            .toObjects(CloudFile::class.java)
            .filter { !it.isDeleted }
    }

    suspend fun moveFile(fileId: String, newParentId: String): Result<Unit> = result {
        firestore.collection("files").document(fileId).update("folderId", newParentId).await()
        Unit
    }

    suspend fun moveFolder(folderId: String, newParentId: String): Result<Unit> = result {
        firestore.collection("folders").document(folderId).update("parentFolderId", newParentId).await()
        Unit
    }

    // Trước đây lỗi bị nuốt thành danh sách rỗng (UI hiện "0 thư mục" khi mất mạng);
    // giờ lỗi được trả về để màn hình phân biệt "không có dữ liệu" với "tải thất bại".
    suspend fun getAllFolders(): Result<List<Folder>> = result {
        val uid = requireUid()
        firestore.collection("folders")
            .whereEqualTo("ownerId", uid)
            .get().await()
            .toObjects(Folder::class.java)
            .filter { !it.isDeleted }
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

    suspend fun restoreFile(file: CloudFile): Result<Unit> = result {
        val uid = requireUid()
        if (file.ownerId != uid) throw RepositoryException("Bạn không có quyền khôi phục file này.")

        firestore.collection("files").document(file.id)
            .update(mapOf("isDeleted" to false, "deletedAt" to 0L))
            .await()
        Unit
    }

    // Đánh dấu isDeleted=true cho folder này và toàn bộ folder/file con cháu (đệ quy),
    // khắc phục lỗi cũ chỉ xóa mỗi document của folder gốc, để lại dữ liệu mồ côi.
    suspend fun trashFolder(folder: Folder): Result<Unit> = result {
        val uid = requireUid()
        if (folder.ownerId != uid) throw RepositoryException("Bạn không có quyền xóa thư mục này.")

        val descendants = collectDescendantFolders(uid, folder.id)
        val files = getFilesInFolders(uid, listOf(folder.id) + descendants.map { it.id })
        val batch = firestore.batch()
        batch.update(
            firestore.collection("folders").document(folder.id),
            mapOf("isDeleted" to true, "deletedAt" to System.currentTimeMillis())
        )
        descendants.forEach { child ->
            batch.update(firestore.collection("folders").document(child.id), "isDeleted", true)
        }
        files.forEach { file ->
            batch.update(firestore.collection("files").document(file.id), "isDeleted", true)
        }
        batch.commit().await()
        Unit
    }

    // Khôi phục folder + con cháu. Con cháu đã bị người dùng xóa RIÊNG trước đó
    // (deletedAt > 0) sẽ không được khôi phục theo, để không "hồi sinh" nhầm thứ họ đã xóa.
    suspend fun restoreFolder(folder: Folder): Result<Unit> = result {
        val uid = requireUid()
        if (folder.ownerId != uid) throw RepositoryException("Bạn không có quyền khôi phục thư mục này.")

        val descendants = collectDescendantFolders(uid, folder.id)
        val files = getFilesInFolders(uid, listOf(folder.id) + descendants.map { it.id })
        val batch = firestore.batch()
        batch.update(
            firestore.collection("folders").document(folder.id),
            mapOf("isDeleted" to false, "deletedAt" to 0L)
        )
        descendants.filter { it.deletedAt == 0L }.forEach { child ->
            batch.update(firestore.collection("folders").document(child.id), "isDeleted", false)
        }
        files.filter { it.deletedAt == 0L }.forEach { file ->
            batch.update(firestore.collection("files").document(file.id), "isDeleted", false)
        }
        batch.commit().await()
        Unit
    }

    // Xóa vĩnh viễn folder + toàn bộ con cháu: xóa file trên Storage rồi xóa mọi document liên quan.
    suspend fun deleteFolderPermanently(folder: Folder): Result<Unit> = result {
        val uid = requireUid()
        if (folder.ownerId != uid) throw RepositoryException("Bạn không có quyền xóa thư mục này.")

        val allFolderIds = listOf(folder.id) + collectDescendantFolders(uid, folder.id).map { it.id }
        val files = getFilesInFolders(uid, allFolderIds)
        deleteFilesFromStorage(files)
        val batch = firestore.batch()
        files.forEach { file -> batch.delete(firestore.collection("files").document(file.id)) }
        allFolderIds.forEach { id -> batch.delete(firestore.collection("folders").document(id)) }
        batch.commit().await()
        Unit
    }

    // Dọn sạch thùng rác: xóa vĩnh viễn mọi folder/file đang có isDeleted=true của user.
    suspend fun emptyTrash(): Result<Unit> = result {
        val uid = requireUid()
        val files = firestore.collection("files")
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("isDeleted", true)
            .get().await()
            .toObjects(CloudFile::class.java)
        deleteFilesFromStorage(files)
        val folderSnapshot = firestore.collection("folders")
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("isDeleted", true)
            .get().await()
        val batch = firestore.batch()
        files.forEach { file -> batch.delete(firestore.collection("files").document(file.id)) }
        folderSnapshot.documents.forEach { doc -> batch.delete(doc.reference) }
        batch.commit().await()
        Unit
    }

    // Tự động dọn các mục đã nằm trong thùng rác quá TRASH_RETENTION_DAYS ngày.
    // Chỉ xét các mục người dùng CHỦ ĐỘNG xóa (deletedAt > 0); con cháu bị kéo theo
    // (deletedAt == 0) sẽ tự bị dọn cùng khi tổ tiên của chúng bị xóa vĩnh viễn.
    // Gọi best-effort (không cần index Firestore mới) bằng cách lọc hạn ở client.
    suspend fun purgeExpiredTrash(): Result<Unit> = result {
        val uid = requireUid()
        val cutoff = System.currentTimeMillis() - TRASH_RETENTION_DAYS * 24L * 60 * 60 * 1000

        val expiredFolders = firestore.collection("folders")
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("isDeleted", true)
            .get().await()
            .toObjects(Folder::class.java)
            .filter { it.deletedAt in 1 until cutoff }
        val expiredFiles = firestore.collection("files")
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("isDeleted", true)
            .get().await()
            .toObjects(CloudFile::class.java)
            .filter { it.deletedAt in 1 until cutoff }

        // Xóa song song; xóa hết rồi mới báo lỗi đầu tiên (nếu có), giống hành vi cũ.
        val failure = coroutineScope {
            expiredFolders.map { async { deleteFolderPermanently(it) } } +
                expiredFiles.map { async { deleteFilePermanently(it) } }
        }.awaitAll().firstNotNullOfOrNull { it.exceptionOrNull() }
        if (failure != null) throw failure
    }

    // Chỉ hiện các mục người dùng CHỦ ĐỘNG xóa (deletedAt > 0) trong màn Thùng rác,
    // không hiện từng folder/file con bị kéo theo khi cha của nó bị xóa.
    fun observeTrashedFolders(): Flow<List<Folder>> = callbackFlow {
        val uid = requireUid()
        val registration = firestore.collection("folders")
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("isDeleted", true)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val data = snapshot?.toObjects(Folder::class.java).orEmpty()
                    .filter { it.deletedAt > 0 }
                    .sortedByDescending { it.deletedAt }
                trySend(data)
            }
        awaitClose { registration.remove() }
    }

    fun observeTrashedFiles(): Flow<List<CloudFile>> = callbackFlow {
        val uid = requireUid()
        val registration = firestore.collection("files")
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("isDeleted", true)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val data = snapshot?.toObjects(CloudFile::class.java).orEmpty()
                    .filter { it.deletedAt > 0 }
                    .sortedByDescending { it.deletedAt }
                trySend(data)
            }
        awaitClose { registration.remove() }
    }

    // Duyệt đệ quy toàn bộ cây con của một folder (không bao gồm chính nó), các nhánh chạy song song.
    // Khác bản cũ: lỗi mạng giữa chừng giờ làm thao tác thất bại hẳn, thay vì âm thầm
    // chỉ xóa/khôi phục được một phần cây thư mục.
    private suspend fun collectDescendantFolders(uid: String, rootFolderId: String): List<Folder> =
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
    private suspend fun getFilesInFolders(uid: String, folderIds: List<String>): List<CloudFile> =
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
    }
}

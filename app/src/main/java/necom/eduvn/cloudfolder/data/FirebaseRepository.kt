package necom.eduvn.cloudfolder.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.storage.FirebaseStorage
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import javax.inject.Inject
import javax.inject.Singleton

// Một instance duy nhất cho toàn app, Hilt tự truyền các instance Firebase từ FirebaseModule.
@Singleton
class FirebaseRepository @Inject constructor(
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
    private val storage: FirebaseStorage
) {

    fun currentUserId(): String? = auth.currentUser?.uid

    //Xác thực
    fun register(email: String, password: String, onResult: (Boolean, String?) -> Unit) {
        auth.createUserWithEmailAndPassword(email, password)
            .addOnSuccessListener { onResult(true, null) }
            .addOnFailureListener { onResult(false, it.localizedMessage) }
    }

    fun login(email: String, password: String, onResult: (Boolean, String?) -> Unit) {
        auth.signInWithEmailAndPassword(email, password)
            .addOnSuccessListener { onResult(true, null) }
            .addOnFailureListener { onResult(false, it.localizedMessage) }
    }

    fun logout() {
        auth.signOut()
    }


    //Hàm tạo folder: Trả về cả ID để dùng cho tính năng Move
    fun createFolder(name: String, parentFolderId: String = "", onResult: (Boolean, String?, String?) -> Unit) {
        val uid = currentUserId() ?: return onResult(false, "Bạn cần đăng nhập.", null)
        val docRef = firestore.collection("folders").document()

        // Sử dụng Object thay vì mapOf để tránh sai tên trường
        val folder = Folder(
            id = docRef.id,
            name = name,
            createdAt = System.currentTimeMillis(),
            ownerId = uid,
            parentFolderId = parentFolderId
        )

        docRef.set(folder)
            .addOnSuccessListener { onResult(true, null, docRef.id) }
            .addOnFailureListener { onResult(false, it.localizedMessage, null) }
    }

    fun listenFolders(parentFolderId: String = "", onEvent: (List<Folder>, String?) -> Unit): ListenerRegistration? {
        val uid = currentUserId() ?: return null
        val query = firestore.collection("folders")
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("parentFolderId", parentFolderId)

        return query
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onEvent(emptyList(), error.localizedMessage)
                    return@addSnapshotListener
                }
                val data = snapshot?.documents?.mapNotNull { doc ->
                    doc.toObject(Folder::class.java)
                }.orEmpty().filter { !it.isDeleted }
                onEvent(data, null)
            }
    }

    fun updateFolderName(folderId: String, newName: String, onResult: (Boolean, String?) -> Unit) {
        val uid = currentUserId() ?: return onResult(false, "Bạn cần đăng nhập.")
        firestore.collection("folders").document(folderId)
            .update("name", newName)
            .addOnSuccessListener { onResult(true, null) }
            .addOnFailureListener { onResult(false, it.localizedMessage) }
    }

    fun listenFiles(
        folderId: String = "",
        onEvent: (List<CloudFile>, String?) -> Unit
    ): ListenerRegistration? {
        val uid = currentUserId() ?: return null
        val query = firestore.collection("files")
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("folderId", folderId)

        return query
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onEvent(emptyList(), error.localizedMessage)
                    return@addSnapshotListener
                }
                val data = snapshot?.documents?.mapNotNull { doc ->
                    doc.toObject(CloudFile::class.java)
                }.orEmpty().filter { !it.isDeleted }
                onEvent(data, null)
            }
    }

    fun uploadFile(
        context: Context,
        folderId: String,
        fileUri: Uri,
        onProgress: (Int) -> Unit,
        onResult: (Boolean, String?) -> Unit
    ) {
        val uid = currentUserId() ?: return onResult(false, "Bạn cần đăng nhập.")
        val resolver = context.contentResolver
        val fileName = resolveDisplayName(resolver, fileUri) ?: "file_${System.currentTimeMillis()}"
        val mimeType = resolver.getType(fileUri) ?: "application/octet-stream"
        val size = resolveSize(resolver, fileUri)

        // Nếu là ảnh, chạy OCR (ML Kit, on-device) để lấy chữ trong ảnh trước khi upload,
        // giúp file có thể được tìm kiếm theo nội dung, không chỉ theo tên.
        recognizeTextIfImage(context, fileUri, mimeType) { extractedText ->
            uploadFileWithExtractedText(
                uid, folderId, fileUri, fileName, mimeType, size, extractedText, onProgress, onResult
            )
        }
    }

    // Best-effort: nếu file không phải ảnh, hoặc OCR lỗi/không đọc được chữ nào,
    // trả về text rỗng và vẫn tiếp tục upload bình thường.
    private fun recognizeTextIfImage(
        context: Context,
        fileUri: Uri,
        mimeType: String,
        onDone: (String) -> Unit
    ) {
        if (!mimeType.startsWith("image/")) return onDone("")
        try {
            val image = InputImage.fromFilePath(context, fileUri)
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            recognizer.process(image)
                .addOnSuccessListener { result -> onDone(result.text) }
                .addOnFailureListener { onDone("") }
        } catch (e: Exception) {
            onDone("")
        }
    }

    private fun uploadFileWithExtractedText(
        uid: String,
        folderId: String,
        fileUri: Uri,
        fileName: String,
        mimeType: String,
        size: Long,
        extractedText: String,
        onProgress: (Int) -> Unit,
        onResult: (Boolean, String?) -> Unit
    ) {
        val storagePath = if (folderId.isEmpty()) {
            "users/$uid/files/$fileName"
        } else {
            "users/$uid/folders/$folderId/$fileName"
        }
        val storageRef = storage.reference.child(storagePath)

        val metadata = com.google.firebase.storage.StorageMetadata.Builder()
            .setContentType(mimeType)
            .build()

        val uploadTask = storageRef.putFile(fileUri, metadata)

        uploadTask
            .addOnProgressListener {
                val percent = (100.0 * it.bytesTransferred / it.totalByteCount).toInt()
                onProgress(percent)
            }
            .addOnFailureListener { ex -> onResult(false, ex.localizedMessage) }
            .addOnSuccessListener {
                storageRef.downloadUrl
                    .addOnSuccessListener { url ->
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

                        docRef.set(newFile)
                            .addOnSuccessListener { onResult(true, null) }
                            .addOnFailureListener { ex2 -> onResult(false, ex2.localizedMessage) }
                    }
                    .addOnFailureListener { ex -> onResult(false, ex.localizedMessage) }
            }
    }

    fun updateFileName(fileId: String, newName: String, onResult: (Boolean, String?) -> Unit) {
        firestore.collection("files").document(fileId)
            .update("name", newName)
            .addOnSuccessListener { onResult(true, null) }
            .addOnFailureListener { onResult(false, it.localizedMessage) }
    }

    fun deleteFilePermanently(file: CloudFile, onResult: (Boolean, String?) -> Unit) {
        val uid = currentUserId() ?: return onResult(false, "Bạn cần đăng nhập.")
        if (file.ownerId != uid) {
            onResult(false, "Bạn không có quyền xóa file này.")
            return
        }
        val storageRef = storage.reference.child(file.storagePath)
        storageRef.delete()
            .addOnSuccessListener {
                firestore.collection("files").document(file.id)
                    .delete()
                    .addOnSuccessListener { onResult(true, null) }
                    .addOnFailureListener { ex -> onResult(false, ex.localizedMessage) }
            }
            .addOnFailureListener {
                // Nếu xóa storage lỗi (ví dụ file ko tồn tại), vẫn cố xóa metadata
                firestore.collection("files").document(file.id).delete()
                onResult(false, "Lỗi xóa storage nhưng đã xóa data: " + it.localizedMessage)
            }
    }
    fun getAllFiles(onResult: (List<CloudFile>, String?) -> Unit) {
        val uid = currentUserId() ?: return onResult(emptyList(), "Bạn cần đăng nhập.")

        firestore.collection("files")
            .whereEqualTo("ownerId", uid)
            .get()
            .addOnSuccessListener { snapshot ->
                // Chuyển đổi dữ liệu từ Firestore sang List<CloudFile>
                val files = snapshot.toObjects(CloudFile::class.java).filter { !it.isDeleted }
                onResult(files, null)
            }
            .addOnFailureListener { ex ->
                onResult(emptyList(), ex.localizedMessage)
            }
    }

    fun moveFile(fileId: String, newParentId: String, onResult: (Boolean, String?) -> Unit) {
        firestore.collection("files").document(fileId)
            .update("folderId", newParentId)
            .addOnSuccessListener { onResult(true, null) }
            .addOnFailureListener { e -> onResult(false, e.message) }
    }

    fun moveFolder(folderId: String, newParentId: String, onResult: (Boolean, String?) -> Unit) {
        firestore.collection("folders").document(folderId)
            .update("parentFolderId", newParentId)
            .addOnSuccessListener { onResult(true, null) }
            .addOnFailureListener { e -> onResult(false, e.message) }
    }

    fun getAllFolders(onResult: (List<Folder>) -> Unit) {
        val uid = currentUserId() ?: return onResult(emptyList())
        firestore.collection("folders")
            .whereEqualTo("ownerId", uid)
            .get()
            .addOnSuccessListener { snapshot ->
                val folders = snapshot.toObjects(Folder::class.java).filter { !it.isDeleted }
                onResult(folders)
            }
            .addOnFailureListener { onResult(emptyList()) }
    }

    fun updateFileSummary(fileId: String, summary: String, onResult: (Boolean, String?) -> Unit) {
        firestore.collection("files").document(fileId)
            .update("summary", summary)
            .addOnSuccessListener { onResult(true, null) }
            .addOnFailureListener { onResult(false, it.localizedMessage) }
    }


    // ============ Thùng rác (Trash) ============
    // "Xóa" trong UI thông thường chỉ đánh dấu isDeleted = true (trashFile/trashFolder) để
    // có thể khôi phục. Xóa vĩnh viễn (deleteFilePermanently/deleteFolderPermanently) chỉ được
    // gọi từ màn hình Thùng rác.

    fun trashFile(file: CloudFile, onResult: (Boolean, String?) -> Unit) {
        val uid = currentUserId() ?: return onResult(false, "Bạn cần đăng nhập.")
        if (file.ownerId != uid) return onResult(false, "Bạn không có quyền xóa file này.")

        firestore.collection("files").document(file.id)
            .update(mapOf("isDeleted" to true, "deletedAt" to System.currentTimeMillis()))
            .addOnSuccessListener { onResult(true, null) }
            .addOnFailureListener { onResult(false, it.localizedMessage) }
    }

    fun restoreFile(file: CloudFile, onResult: (Boolean, String?) -> Unit) {
        val uid = currentUserId() ?: return onResult(false, "Bạn cần đăng nhập.")
        if (file.ownerId != uid) return onResult(false, "Bạn không có quyền khôi phục file này.")

        firestore.collection("files").document(file.id)
            .update(mapOf("isDeleted" to false, "deletedAt" to 0L))
            .addOnSuccessListener { onResult(true, null) }
            .addOnFailureListener { onResult(false, it.localizedMessage) }
    }

    // Đánh dấu isDeleted=true cho folder này và toàn bộ folder/file con cháu (đệ quy),
    // khắc phục lỗi cũ chỉ xóa mỗi document của folder gốc, để lại dữ liệu mồ côi.
    fun trashFolder(folder: Folder, onResult: (Boolean, String?) -> Unit) {
        val uid = currentUserId() ?: return onResult(false, "Bạn cần đăng nhập.")
        if (folder.ownerId != uid) return onResult(false, "Bạn không có quyền xóa thư mục này.")

        collectDescendantFolders(uid, folder.id) { descendants ->
            val allFolderIds = listOf(folder.id) + descendants.map { it.id }
            getFilesInFolders(uid, allFolderIds) { files ->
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
                batch.commit()
                    .addOnSuccessListener { onResult(true, null) }
                    .addOnFailureListener { onResult(false, it.localizedMessage) }
            }
        }
    }

    // Khôi phục folder + con cháu. Con cháu đã bị người dùng xóa RIÊNG trước đó
    // (deletedAt > 0) sẽ không được khôi phục theo, để không "hồi sinh" nhầm thứ họ đã xóa.
    fun restoreFolder(folder: Folder, onResult: (Boolean, String?) -> Unit) {
        val uid = currentUserId() ?: return onResult(false, "Bạn cần đăng nhập.")
        if (folder.ownerId != uid) return onResult(false, "Bạn không có quyền khôi phục thư mục này.")

        collectDescendantFolders(uid, folder.id) { descendants ->
            val cascadedFolders = descendants.filter { it.deletedAt == 0L }
            val allFolderIds = listOf(folder.id) + descendants.map { it.id }
            getFilesInFolders(uid, allFolderIds) { files ->
                val cascadedFiles = files.filter { it.deletedAt == 0L }
                val batch = firestore.batch()
                batch.update(
                    firestore.collection("folders").document(folder.id),
                    mapOf("isDeleted" to false, "deletedAt" to 0L)
                )
                cascadedFolders.forEach { child ->
                    batch.update(firestore.collection("folders").document(child.id), "isDeleted", false)
                }
                cascadedFiles.forEach { file ->
                    batch.update(firestore.collection("files").document(file.id), "isDeleted", false)
                }
                batch.commit()
                    .addOnSuccessListener { onResult(true, null) }
                    .addOnFailureListener { onResult(false, it.localizedMessage) }
            }
        }
    }

    // Xóa vĩnh viễn folder + toàn bộ con cháu: xóa file trên Storage rồi xóa mọi document liên quan.
    fun deleteFolderPermanently(folder: Folder, onResult: (Boolean, String?) -> Unit) {
        val uid = currentUserId() ?: return onResult(false, "Bạn cần đăng nhập.")
        if (folder.ownerId != uid) return onResult(false, "Bạn không có quyền xóa thư mục này.")

        collectDescendantFolders(uid, folder.id) { descendants ->
            val allFolderIds = listOf(folder.id) + descendants.map { it.id }
            getFilesInFolders(uid, allFolderIds) { files ->
                deleteFilesFromStorage(files) {
                    val batch = firestore.batch()
                    files.forEach { file -> batch.delete(firestore.collection("files").document(file.id)) }
                    allFolderIds.forEach { id -> batch.delete(firestore.collection("folders").document(id)) }
                    batch.commit()
                        .addOnSuccessListener { onResult(true, null) }
                        .addOnFailureListener { onResult(false, it.localizedMessage) }
                }
            }
        }
    }

    // Dọn sạch thùng rác: xóa vĩnh viễn mọi folder/file đang có isDeleted=true của user.
    fun emptyTrash(onResult: (Boolean, String?) -> Unit) {
        val uid = currentUserId() ?: return onResult(false, "Bạn cần đăng nhập.")

        firestore.collection("files")
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("isDeleted", true)
            .get()
            .addOnSuccessListener { fileSnapshot ->
                val files = fileSnapshot.toObjects(CloudFile::class.java)
                deleteFilesFromStorage(files) {
                    firestore.collection("folders")
                        .whereEqualTo("ownerId", uid)
                        .whereEqualTo("isDeleted", true)
                        .get()
                        .addOnSuccessListener { folderSnapshot ->
                            val batch = firestore.batch()
                            files.forEach { file -> batch.delete(firestore.collection("files").document(file.id)) }
                            folderSnapshot.documents.forEach { doc -> batch.delete(doc.reference) }
                            batch.commit()
                                .addOnSuccessListener { onResult(true, null) }
                                .addOnFailureListener { onResult(false, it.localizedMessage) }
                        }
                        .addOnFailureListener { onResult(false, it.localizedMessage) }
                }
            }
            .addOnFailureListener { onResult(false, it.localizedMessage) }
    }

    // Tự động dọn các mục đã nằm trong thùng rác quá TRASH_RETENTION_DAYS ngày.
    // Chỉ xét các mục người dùng CHỦ ĐỘNG xóa (deletedAt > 0); con cháu bị kéo theo
    // (deletedAt == 0) sẽ tự bị dọn cùng khi tổ tiên của chúng bị xóa vĩnh viễn.
    // Gọi best-effort (không cần index Firestore mới) bằng cách lọc hạn ở client.
    fun purgeExpiredTrash(onResult: (Boolean, String?) -> Unit) {
        val uid = currentUserId() ?: return onResult(false, "Bạn cần đăng nhập.")
        val cutoff = System.currentTimeMillis() - TRASH_RETENTION_DAYS * 24L * 60 * 60 * 1000

        firestore.collection("folders")
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("isDeleted", true)
            .get()
            .addOnSuccessListener { folderSnapshot ->
                val expiredFolders = folderSnapshot.toObjects(Folder::class.java)
                    .filter { it.deletedAt in 1 until cutoff }
                firestore.collection("files")
                    .whereEqualTo("ownerId", uid)
                    .whereEqualTo("isDeleted", true)
                    .get()
                    .addOnSuccessListener { fileSnapshot ->
                        val expiredFiles = fileSnapshot.toObjects(CloudFile::class.java)
                            .filter { it.deletedAt in 1 until cutoff }
                        purgeExpiredItems(expiredFolders, expiredFiles, onResult)
                    }
                    .addOnFailureListener { onResult(false, it.localizedMessage) }
            }
            .addOnFailureListener { onResult(false, it.localizedMessage) }
    }

    private fun purgeExpiredItems(
        folders: List<Folder>,
        files: List<CloudFile>,
        onResult: (Boolean, String?) -> Unit
    ) {
        if (folders.isEmpty() && files.isEmpty()) return onResult(true, null)

        var remaining = folders.size + files.size
        var hadError: String? = null
        val checkDone: () -> Unit = {
            remaining--
            if (remaining == 0) onResult(hadError == null, hadError)
        }

        folders.forEach { folder ->
            deleteFolderPermanently(folder) { success, message ->
                if (!success) hadError = message
                checkDone()
            }
        }
        files.forEach { file ->
            deleteFilePermanently(file) { success, message ->
                if (!success) hadError = message
                checkDone()
            }
        }
    }

    // Chỉ hiện các mục người dùng CHỦ ĐỘNG xóa (deletedAt > 0) trong màn Thùng rác,
    // không hiện từng folder/file con bị kéo theo khi cha của nó bị xóa.
    fun listenTrashedFolders(onEvent: (List<Folder>, String?) -> Unit): ListenerRegistration? {
        val uid = currentUserId() ?: return null
        return firestore.collection("folders")
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("isDeleted", true)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onEvent(emptyList(), error.localizedMessage)
                    return@addSnapshotListener
                }
                val data = snapshot?.toObjects(Folder::class.java).orEmpty()
                    .filter { it.deletedAt > 0 }
                    .sortedByDescending { it.deletedAt }
                onEvent(data, null)
            }
    }

    fun listenTrashedFiles(onEvent: (List<CloudFile>, String?) -> Unit): ListenerRegistration? {
        val uid = currentUserId() ?: return null
        return firestore.collection("files")
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("isDeleted", true)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onEvent(emptyList(), error.localizedMessage)
                    return@addSnapshotListener
                }
                val data = snapshot?.toObjects(CloudFile::class.java).orEmpty()
                    .filter { it.deletedAt > 0 }
                    .sortedByDescending { it.deletedAt }
                onEvent(data, null)
            }
    }

    // Duyệt đệ quy toàn bộ cây con của một folder (không bao gồm chính nó).
    private fun collectDescendantFolders(
        uid: String,
        rootFolderId: String,
        onComplete: (List<Folder>) -> Unit
    ) {
        val result = mutableListOf<Folder>()
        fun collectChildren(parentId: String, onDone: () -> Unit) {
            firestore.collection("folders")
                .whereEqualTo("ownerId", uid)
                .whereEqualTo("parentFolderId", parentId)
                .get()
                .addOnSuccessListener { snapshot ->
                    val children = snapshot.toObjects(Folder::class.java)
                    if (children.isEmpty()) {
                        onDone()
                        return@addOnSuccessListener
                    }
                    result.addAll(children)
                    var remaining = children.size
                    children.forEach { child ->
                        collectChildren(child.id) {
                            remaining--
                            if (remaining == 0) onDone()
                        }
                    }
                }
                .addOnFailureListener { onDone() }
        }
        collectChildren(rootFolderId) { onComplete(result) }
    }

    // Lấy toàn bộ file có folderId nằm trong danh sách đã cho (chia nhỏ vì whereIn giới hạn 30 phần tử).
    private fun getFilesInFolders(
        uid: String,
        folderIds: List<String>,
        onComplete: (List<CloudFile>) -> Unit
    ) {
        if (folderIds.isEmpty()) return onComplete(emptyList())
        val chunks = folderIds.chunked(30)
        val result = mutableListOf<CloudFile>()
        var remaining = chunks.size
        chunks.forEach { chunk ->
            firestore.collection("files")
                .whereEqualTo("ownerId", uid)
                .whereIn("folderId", chunk)
                .get()
                .addOnSuccessListener { snapshot ->
                    result.addAll(snapshot.toObjects(CloudFile::class.java))
                    remaining--
                    if (remaining == 0) onComplete(result)
                }
                .addOnFailureListener {
                    remaining--
                    if (remaining == 0) onComplete(result)
                }
        }
    }

    // Xóa (best-effort) từng file khỏi Storage rồi báo hoàn tất, kể cả khi có lỗi
    // (ví dụ file đã không còn tồn tại) để không chặn việc dọn document ở Firestore.
    private fun deleteFilesFromStorage(files: List<CloudFile>, onDone: () -> Unit) {
        if (files.isEmpty()) return onDone()
        var remaining = files.size
        files.forEach { file ->
            storage.reference.child(file.storagePath).delete()
                .addOnCompleteListener {
                    remaining--
                    if (remaining == 0) onDone()
                }
        }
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
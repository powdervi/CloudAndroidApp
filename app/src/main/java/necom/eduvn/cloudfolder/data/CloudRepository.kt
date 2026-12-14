package necom.eduvn.cloudfolder.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import coil.imageLoader
import necom.eduvn.cloudfolder.security.purgePreviews
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import necom.eduvn.cloudfolder.data.remote.Challenge
import com.google.gson.Gson
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import necom.eduvn.cloudfolder.data.local.CloudFolderDao
import necom.eduvn.cloudfolder.data.local.FileEntity
import necom.eduvn.cloudfolder.data.local.FolderEntity
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.data.remote.ApiConfig
import necom.eduvn.cloudfolder.data.remote.ApiService
import necom.eduvn.cloudfolder.data.remote.AuthReq
import necom.eduvn.cloudfolder.data.remote.AuthRes
import necom.eduvn.cloudfolder.data.remote.CreateFolderReq
import necom.eduvn.cloudfolder.data.remote.MoveReq
import necom.eduvn.cloudfolder.data.remote.RefreshReq
import necom.eduvn.cloudfolder.data.remote.RenameReq
import necom.eduvn.cloudfolder.data.remote.RestoreReq
import necom.eduvn.cloudfolder.data.remote.Session
import necom.eduvn.cloudfolder.data.remote.SessionStore
import necom.eduvn.cloudfolder.data.remote.apiResult
import necom.eduvn.cloudfolder.data.remote.errorFromBody
import necom.eduvn.cloudfolder.data.remote.withAbsoluteUrl
import necom.eduvn.cloudfolder.data.sync.CloudSync
import necom.eduvn.cloudfolder.data.sync.SyncStatus
import necom.eduvn.cloudfolder.data.upload.UploadScheduler
import necom.eduvn.cloudfolder.di.ApplicationScope
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import javax.inject.Inject
import javax.inject.Singleton

// Lỗi nghiệp vụ có thông báo hiển thị thẳng cho người dùng (chưa đăng nhập, không có quyền...).
open class RepositoryException(message: String, cause: Throwable? = null) : Exception(message, cause)

// Một instance duy nhất cho toàn app. Mọi thao tác với backend REST (Spring Boot) đi qua đây.
// Thao tác một lần là suspend fun trả về Result. Dữ liệu để hiển thị (danh sách, thùng rác,
// thống kê) đọc từ Room - bản sao cục bộ do CloudSync đồng bộ bằng GET /sync - nên vẫn xem được
// khi offline. Sau mỗi thao tác ghi, app đồng bộ lại để Room khớp với server.
// Quyền (chủ sở hữu / người được chia sẻ) do server quyết định; app chỉ hiển thị lỗi server trả về.
@Singleton
class CloudRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: ApiService,
    private val httpClient: OkHttpClient,
    private val sessions: SessionStore,
    private val dao: CloudFolderDao,
    private val sync: CloudSync,
    private val uploads: UploadScheduler,
    @ApplicationScope private val appScope: CoroutineScope
) {

    fun currentUserId(): String? = sessions.currentUid()

    fun currentUserEmail(): String = sessions.current()?.email.orEmpty()

    // true khi server từ chối refresh token (phiên hết hạn): MainActivity đưa người dùng về màn đăng nhập.
    val needsLogin = sessions.needsLogin
    val sessionExpired: Flow<Boolean> = sessions.expired

    private fun requireUid(): String =
        currentUserId() ?: throw RepositoryException("Bạn cần đăng nhập.")

    // ============ Xác thực ============

    suspend fun register(email: String, password: String): Result<Unit> = apiResult {
        startSession(api.register(AuthReq(email.trim(), password)))
    }

    suspend fun login(email: String, password: String): Result<Challenge?> = apiResult {
        val response = api.login(AuthReq(email.trim(), password))
        when (response.code()) {
            202 -> Gson().fromJson(response.body(), Challenge::class.java).also {
                require(it.mfaRequired && it.challengeId.isNotBlank())
            }
            200 -> {
                startSession(Gson().fromJson(response.body(), AuthRes::class.java))
                null
            }
            else -> throw errorFromBody(response.code(), response.errorBody())
        }
    }

    suspend fun factor(challenge: String, code: String): Result<Unit> = apiResult {
        startSession(api.factor(mapOf("challengeId" to challenge, "code" to code)))
    }

    private val transitions = Mutex()

    private suspend fun startSession(res: AuthRes) = transitions.withLock {
        require(res.sessionId.isNotBlank() && res.accessToken.isNotBlank() && res.refreshToken.isNotBlank())
        check(sessions.current() == null)
        clearCache()
        sessions.save(Session(res.sessionId, res.user.uid, res.user.email, res.accessToken, res.refreshToken))
        sync.requestSync()
        Unit
    }

    private suspend fun clearCache() = withContext(Dispatchers.IO) {
        uploads.cancelAll()
        sync.clearLocal()
        context.purgePreviews(true)
        context.imageLoader.memoryCache?.clear()
        context.imageLoader.diskCache?.clear()
    }

    init {
        appScope.launch {
            sessions.expired.collect { expired ->
                if (expired) transitions.withLock {
                    if (sessions.current() == null) clearCache()
                }
            }
        }
    }

    fun logout() {
        val original = sessions.current() ?: return
        appScope.launch(Dispatchers.IO) {
            transitions.withLock {
                val success = synchronized(sessions.rotation) {
                    val now = sessions.current()
                    if (now?.sessionId != original.sessionId) return@launch
                    val ok = runCatching {
                        val call = api.logout(RefreshReq(now.refreshToken))
                        call.timeout().timeout(10, java.util.concurrent.TimeUnit.SECONDS)
                        call.execute().isSuccessful
                    }.getOrDefault(false)
                    sessions.expire(now.refreshToken)
                    ok
                }
                if (!success) withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(context,
                        "Đã thoát trên máy. Phiên trên máy chủ có thể còn hiệu lực đến khi thu hồi hoặc hết hạn.",
                        android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun observeSyncStatus(): Flow<SyncStatus> = flow { emitAll(sync.syncStatus(requireUid())) }

    // Đồng bộ lại ngay (kéo để làm mới).
    suspend fun refresh(): Result<Unit> = sync.syncNow()

    // Đọc từ Room và giữ vòng đồng bộ chạy trong lúc đang được quan sát.
    private fun <T> observeLocal(query: (uid: String) -> Flow<T>): Flow<T> = flow {
        emitAll(sync.whileSyncing(query(requireUid())))
    }

    // Sau thao tác ghi: đồng bộ lại để danh sách (đọc từ Room) cập nhật. Lỗi đồng bộ không làm hỏng thao tác đã xong.
    private suspend fun syncAfterWrite() {
        withContext(NonCancellable) { sync.syncNow() }
    }

    // ============ Thư mục / tệp ============

    // Trả về ID thư mục mới (dùng cho tính năng Move: tạo thư mục ngay trong hộp chọn nơi đến).
    suspend fun createFolder(name: String, parentFolderId: String = ""): Result<String> = apiResult {
        requireUid()
        val folder = api.createFolder(CreateFolderReq(name, parentFolderId))
        dao.insertFolders(listOf(FolderEntity.from(folder)))
        syncAfterWrite()
        folder.id
    }

    fun observeFolders(parentFolderId: String = ""): Flow<List<Folder>> = observeLocal { uid ->
        dao.observeFolders(uid, parentFolderId).map { rows -> rows.map { it.toModel() } }
    }

    suspend fun updateFolderName(folderId: String, newName: String): Result<Unit> = apiResult {
        dao.insertFolders(listOf(FolderEntity.from(api.renameFolder(folderId, RenameReq(newName)))))
        syncAfterWrite()
    }

    fun observeFiles(folderId: String = ""): Flow<List<CloudFile>> = observeLocal { uid ->
        dao.observeFiles(uid, folderId).map { rows -> rows.map { it.toModel() } }
    }

    // Upload multipart (file + folderId + chữ OCR). idempotencyKey = id của WorkManager: thử lại nhiều lần
    // cũng không tạo file trùng (server trả lại đúng file đã tạo). Trả về file vừa tạo.
    suspend fun uploadFile(
        folderId: String,
        fileUri: Uri,
        idempotencyKey: String,
        allowAi: Boolean,
        uploadSession: String,
        onProgress: (Int) -> Unit
    ): Result<CloudFile> = apiResult {
        requireUid()
        val resolver = context.contentResolver
        val (fileName, mimeType, size) = withContext(Dispatchers.IO) {
            Triple(
                resolveDisplayName(resolver, fileUri) ?: "file_${System.currentTimeMillis()}",
                resolver.getType(fileUri) ?: "application/octet-stream",
                resolveSize(resolver, fileUri)
            )
        }

        // Nếu là ảnh, chạy OCR (ML Kit, trên máy) để tìm kiếm được theo chữ trong ảnh; gửi kèm lên server.
        val extractedText = recognizeTextIfImage(fileUri, mimeType)

        val body = UriRequestBody(resolver, fileUri, mimeType, size, onProgress)
        val text = "text/plain; charset=utf-8".toMediaTypeOrNull()
        check(sessions.current()?.sessionId == uploadSession)
        val file = api.upload(
            idempotencyKey = idempotencyKey,
            file = MultipartBody.Part.createFormData("file", fileName, body),
            folderId = folderId.toRequestBody(text),
            allowAiDescription = allowAi.toString().toRequestBody(text),
            extractedText = extractedText.toRequestBody(text)
        ).withAbsoluteUrl()
        dao.insertFiles(listOf(FileEntity.from(file)))
        file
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

    // Tải file về bộ nhớ tạm của app (cache/open/<id>/<tên>) để mở bằng ứng dụng khác qua FileProvider
    // (app khác không có JWT nên không đọc được link của backend). Đã có bản tạm đúng kích thước thì dùng lại.
    suspend fun downloadToCache(file: CloudFile, onProgress: (Int) -> Unit): Result<java.io.File> = apiResult {
        val dir = java.io.File(context.cacheDir, "open/${file.id}").apply { mkdirs() }
        val safeName = file.name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "file" }
        val target = java.io.File(dir, safeName)
        if (file.ownerId != requireUid() || !(target.exists() && file.sizeBytes > 0 && target.length() == file.sizeBytes)) {
            downloadToUri(file, Uri.fromFile(target), onProgress).onFailure {
                target.delete()
                throw it
            }
        }
        target
    }

    // Tải file (GET downloadUrl, có Bearer token) về vị trí người dùng chọn qua Storage Access Framework.
    suspend fun downloadToUri(file: CloudFile, destinationUri: Uri, onProgress: (Int) -> Unit): Result<Unit> = apiResult {
        withContext(Dispatchers.IO) {
            val url = ApiConfig.absolute(file.downloadUrl)
            if (url.isEmpty()) throw RepositoryException("Tệp chưa có đường dẫn tải xuống.")
            httpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) throw errorFromBody(response.code, response.body)
                val body = response.body ?: throw RepositoryException("Máy chủ không trả nội dung tệp.")
                val outputStream = context.contentResolver.openOutputStream(destinationUri)
                    ?: throw RepositoryException("Không thể tạo file tại vị trí đã chọn")
                val contentLength = body.contentLength()
                body.byteStream().use { input ->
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
    }

    suspend fun updateFileName(fileId: String, newName: String): Result<Unit> = apiResult {
        dao.insertFiles(listOf(FileEntity.from(api.renameFile(fileId, RenameReq(newName)).withAbsoluteUrl())))
        syncAfterWrite()
    }

    // Đọc từ Room: trả về ngay kể cả khi offline (dữ liệu của lần đồng bộ gần nhất).
    suspend fun getAllFiles(): Result<List<CloudFile>> = apiResult {
        dao.getAllFiles(requireUid()).map { it.toModel() }
    }

    // Di chuyển nhiều mục cùng lúc: server làm tất cả hoặc không mục nào. Quyền xem (sharedWith) tự đi theo vị trí mới.
    suspend fun moveItems(folderIds: List<String>, fileIds: List<String>, newParentId: String): Result<Unit> = apiResult {
        api.move(MoveReq(folderIds, fileIds, newParentId))
        syncAfterWrite()
    }

    // Tải nhiều file vào một thư mục người dùng chọn (ACTION_OPEN_DOCUMENT_TREE).
    // Trả về số file tải thành công; dừng ở file lỗi đầu tiên.
    suspend fun downloadToTree(files: List<CloudFile>, treeUri: Uri, onProgress: (Int) -> Unit): Result<Int> = apiResult {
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

    // Một file của mình, đọc từ Room.
    suspend fun getFile(fileId: String): Result<CloudFile> = apiResult {
        dao.getFile(fileId)?.toModel() ?: throw RepositoryException("Không tìm thấy file")
    }

    // File bất kỳ mình được xem: thử Room trước (file của mình), không có thì hỏi server
    // (file người khác chia sẻ; không ghi vào Room vì Room chỉ chứa dữ liệu của chính mình).
    suspend fun fetchFile(fileId: String): Result<CloudFile> = apiResult {
        dao.getFile(fileId)?.toModel() ?: api.getFile(fileId).withAbsoluteUrl()
    }

    suspend fun getFolder(folderId: String): Result<Folder> = apiResult {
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

    suspend fun getAllFolders(): Result<List<Folder>> = apiResult {
        dao.getAllFolders(requireUid()).map { it.toModel() }
    }

    // ============ Thùng rác ============
    // Luật thùng rác (TrashRules) chạy trên server. Server tự dọn mục quá 30 ngày mỗi ngày lúc 03:00.

    suspend fun trashFile(file: CloudFile): Result<Unit> = apiResult {
        api.trash(TYPE_FILE, file.id)
        syncAfterWrite()
    }

    suspend fun trashFolder(folder: Folder): Result<Unit> = apiResult {
        api.trash(TYPE_FOLDER, folder.id)
        syncAfterWrite()
    }

    // Thư mục chứa mục vẫn bình thường -> về đúng chỗ cũ. Thư mục chứa cũng đang ở thùng rác ->
    // withParents = true: khôi phục luôn các thư mục đó; false: đưa mục ra "Tệp của tôi". Server quyết định mode.
    suspend fun restoreFile(file: CloudFile, withParents: Boolean = false): Result<RestoreResult> = apiResult {
        restore(TYPE_FILE, file.id, withParents)
    }

    suspend fun restoreFolder(folder: Folder, withParents: Boolean = false): Result<RestoreResult> = apiResult {
        restore(TYPE_FOLDER, folder.id, withParents)
    }

    private suspend fun restore(type: String, id: String, withParents: Boolean): RestoreResult {
        val res = api.restore(type, id, RestoreReq(withParents))
        syncAfterWrite()
        val mode = runCatching { RestoreMode.valueOf(res.mode) }.getOrDefault(RestoreMode.IN_PLACE)
        return RestoreResult(mode, res.restoredParentNames.orEmpty())
    }

    suspend fun deleteFilePermanently(file: CloudFile): Result<Unit> = apiResult {
        api.deletePermanently(TYPE_FILE, file.id)
        syncAfterWrite()
    }

    suspend fun deleteFolderPermanently(folder: Folder): Result<Unit> = apiResult {
        api.deletePermanently(TYPE_FOLDER, folder.id)
        syncAfterWrite()
    }

    suspend fun emptyTrash(): Result<Unit> = apiResult {
        api.emptyTrash()
        syncAfterWrite()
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

    // Đọc file từ content:// theo từng khối khi OkHttp gửi đi (không nạp cả file vào RAM), báo tiến độ %.
    // Có thể được gửi lại (sau khi refresh token) nên mỗi lần writeTo mở lại stream.
    private class UriRequestBody(
        private val resolver: ContentResolver,
        private val uri: Uri,
        private val mimeType: String,
        private val size: Long,
        private val onProgress: (Int) -> Unit
    ) : RequestBody() {
        override fun contentType() = mimeType.toMediaTypeOrNull()

        override fun contentLength(): Long = if (size > 0) size else -1

        override fun writeTo(sink: BufferedSink) {
            val input = resolver.openInputStream(uri) ?: throw java.io.IOException("Không đọc được tệp")
            input.source().use { source ->
                var sent = 0L
                var lastPercent = -1
                while (true) {
                    val read = source.read(sink.buffer, 64 * 1024)
                    if (read == -1L) break
                    sink.emitCompleteSegments()
                    sent += read
                    if (size > 0) {
                        val percent = (sent * 100 / size).toInt().coerceAtMost(100)
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress(percent)
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val TRASH_RETENTION_DAYS = 30
        // Hạn mức mặc định của server (5 GiB/người, tính cả thùng rác).
        const val STORAGE_QUOTA_BYTES = 5L * 1024 * 1024 * 1024
        private const val TYPE_FILE = "file"
        private const val TYPE_FOLDER = "folder"
    }
}

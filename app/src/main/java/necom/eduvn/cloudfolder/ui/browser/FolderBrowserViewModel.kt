package necom.eduvn.cloudfolder.ui.browser

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.ShareRepository
import necom.eduvn.cloudfolder.data.ai.GeminiService
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.data.model.Share
import necom.eduvn.cloudfolder.data.sync.SyncStatus
import necom.eduvn.cloudfolder.data.upload.UploadInfo
import necom.eduvn.cloudfolder.data.upload.UploadScheduler
import necom.eduvn.cloudfolder.data.upload.UploadState
import necom.eduvn.cloudfolder.ui.common.UiText
import necom.eduvn.cloudfolder.util.DocumentTextExtractor
import javax.inject.Inject

enum class SortType { NAME_ASC, NAME_DESC, DATE_NEWEST, DATE_OLDEST, SIZE_LARGEST, SIZE_SMALLEST }

data class FolderBrowserUiState(
    val items: List<FileFolderItem> = emptyList(),
    val isLoading: Boolean = true,
    val isSearchVisible: Boolean = false,
    // % tải xuống đang chạy (null = không tải xuống).
    val downloadPercent: Int? = null,
    // Upload đang chờ hoặc đang chạy trong thư mục này (WorkManager).
    val uploads: List<UploadInfo> = emptyList(),
    val isSummarizing: Boolean = false,
    // Khóa (FileFolderItem.key) các mục đang được chọn; rỗng = không ở chế độ chọn.
    val selectedKeys: Set<String> = emptySet(),
    // null = chưa biết (chưa đăng nhập hoặc chưa có phản hồi từ listener đầu tiên).
    val syncStatus: SyncStatus? = null
)

data class MoveTarget(val folderId: String, val name: String)

// Sự kiện chỉ xử lý một lần (không phải trạng thái lâu dài), gửi qua Channel.
sealed interface FolderBrowserEvent {
    data class Message(val text: UiText) : FolderBrowserEvent
    data class ShowMovePicker(val items: List<FileFolderItem>, val targets: List<MoveTarget>) : FolderBrowserEvent
    data class ShowSummary(val summary: String) : FolderBrowserEvent
    data class ShowShares(val item: FileFolderItem, val shares: List<Share>) : FolderBrowserEvent
}

// ViewModel dùng chung cho thư mục gốc (Dashboard) và mọi thư mục con: chỉ khác nhau ở folderId,
// nhận từ nav argument qua SavedStateHandle ("" = thư mục gốc).
@HiltViewModel
class FolderBrowserViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val repo: FirebaseRepository,
    private val gemini: GeminiService,
    private val uploadScheduler: UploadScheduler,
    private val shareRepo: ShareRepository
) : ViewModel() {

    val folderId: String = savedStateHandle.get<String>("folderId").orEmpty()
    val folderName: String = savedStateHandle.get<String>("folderName").orEmpty()
    val isRoot: Boolean get() = folderId.isEmpty()

    private data class Overlay(
        val isSearchVisible: Boolean = false,
        val downloadPercent: Int? = null,
        val isSummarizing: Boolean = false
    )

    private val query = MutableStateFlow("")
    private val sortType = MutableStateFlow(SortType.DATE_NEWEST)
    private val overlay = MutableStateFlow(Overlay())

    // Các mục đang được chọn (chế độ chọn nhiều), theo FileFolderItem.key. Nằm trong ViewModel
    // nên xoay màn hình không mất lựa chọn.
    private val selection = MutableStateFlow<Set<String>>(emptySet())

    // Upload của thư mục này (cả đang chạy và đã xong), dùng chung cho UiState và việc báo kết quả.
    private val uploads: SharedFlow<List<UploadInfo>> = uploadScheduler.observeUploads(folderId)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    private val _events = Channel<FolderBrowserEvent>(Channel.BUFFERED)
    val events: Flow<FolderBrowserEvent> = _events.receiveAsFlow()

    // WhileSubscribed: listener Firestore chỉ chạy khi màn hình đang được hiển thị
    // (giữ thêm 5s để xoay màn hình không phải đăng ký lại).
    val uiState: StateFlow<FolderBrowserUiState> = combine(
        observeOrEmpty { repo.observeFolders(folderId) },
        observeOrEmpty { repo.observeFiles(folderId) },
        combine(query, sortType, ::Pair),
        combine(overlay, uploads, selection) { overlay, uploads, selection ->
            Triple(overlay, uploads.filterNot { it.isFinished }, selection)
        },
        observeSyncStatus()
    ) { folders, files, (query, sortType), (overlay, activeUploads, selected), syncStatus ->
        val items = buildItems(folders, files, query, sortType)
        FolderBrowserUiState(
            items = items,
            // Bỏ các mục không còn trong danh sách (ví dụ vừa bị xóa từ thiết bị khác).
            selectedKeys = selected.intersect(items.map { it.key }.toSet()),
            isLoading = false,
            isSearchVisible = overlay.isSearchVisible,
            downloadPercent = overlay.downloadPercent,
            uploads = activeUploads,
            isSummarizing = overlay.isSummarizing,
            syncStatus = syncStatus
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FolderBrowserUiState())

    // Uri ảnh đang chờ app camera chụp xong. Lưu trong SavedStateHandle vì hệ thống
    // có thể hủy app trong lúc camera đang mở.
    var pendingPhotoUri: Uri?
        get() = savedStateHandle[KEY_PENDING_PHOTO]
        set(value) {
            savedStateHandle[KEY_PENDING_PHOTO] = value
        }

    // File đang chờ người dùng chọn nơi lưu để tải xuống.
    var pendingDownload: CloudFile? = null

    init {
        // Dọn ngầm các mục trong thùng rác đã quá hạn lưu trữ, không cần báo người dùng.
        if (isRoot) viewModelScope.launch { repo.purgeExpiredTrash() }
        // Bổ sung hồ sơ users/{uid} cho tài khoản đăng nhập từ trước khi có tính năng chia sẻ.
        if (isRoot) viewModelScope.launch { repo.ensureUserProfile() }
        viewModelScope.launch { reportFinishedUploads() }
    }

    // Báo Toast khi một upload vừa xong/thất bại. Upload đã kết thúc từ trước khi mở màn hình
    // (WorkManager còn giữ lịch sử) thì bỏ qua, chỉ báo những cái kết thúc trong lúc đang xem.
    private suspend fun reportFinishedUploads() {
        var reported: Set<java.util.UUID>? = null
        uploads.collect { list ->
            val finished = list.filter { it.isFinished }
            val alreadyReported = reported
            if (alreadyReported != null) {
                finished.filter { it.id !in alreadyReported }.forEach { upload ->
                    if (upload.state == UploadState.SUCCEEDED) {
                        message(UiText.Plain("Đã tải lên: ${upload.fileName}"))
                    } else {
                        message(UiText.Plain("Tải lên thất bại: ${upload.fileName}" + (upload.error?.let { " ($it)" } ?: "")))
                    }
                }
            }
            reported = finished.map { it.id }.toSet()
        }
    }

    // ============ Tìm kiếm & sắp xếp ============

    fun toggleSearch() {
        overlay.update { it.copy(isSearchVisible = !it.isSearchVisible) }
        if (!overlay.value.isSearchVisible) query.value = ""
    }

    fun setQuery(text: String) {
        query.value = text
    }

    fun setSortType(type: SortType) {
        sortType.value = type
    }

    // ============ Thư mục ============

    // moveAfter != null: đang tạo thư mục từ bảng "Di chuyển" -> tạo xong thì chuyển luôn các mục vào đó,
    // lỗi thì mở lại bảng Di chuyển để người dùng không mất thao tác đang dở.
    fun createFolder(name: String, moveAfter: List<FileFolderItem>? = null) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            message(UiText.Plain("Tên folder không được để trống"))
            moveAfter?.let(::requestMove)
            return
        }
        viewModelScope.launch {
            repo.createFolder(trimmed, folderId)
                .onSuccess { newId ->
                    if (moveAfter != null) move(moveAfter, newId) else message(UiText.Resource(R.string.folder_created))
                }
                .onFailure {
                    message(UiText.error(it, "Lỗi tạo folder"))
                    moveAfter?.let(::requestMove)
                }
        }
    }

    fun renameFolder(folder: Folder, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return message(UiText.Plain("Tên folder không được để trống"))
        runAction(UiText.Plain("Thư mục đã được cập nhật"), "Lỗi cập nhật thư mục") {
            repo.updateFolderName(folder.id, trimmed)
        }
    }

    fun trashFolder(folder: Folder) =
        runAction(UiText.Resource(R.string.moved_to_trash), "Lỗi xóa thư mục") { repo.trashFolder(folder) }

    // ============ File ============

    fun renameFile(file: CloudFile, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return message(UiText.Resource(R.string.file_name_cannot_empty))
        runAction(UiText.Resource(R.string.file_updated), "Lỗi cập nhật file") { repo.updateFileName(file.id, trimmed) }
    }

    fun trashFile(file: CloudFile) =
        runAction(UiText.Resource(R.string.moved_to_trash), "Lỗi xóa file") { repo.trashFile(file) }

    // Đưa vào hàng đợi WorkManager: upload chạy nền, sống sót khi thoát app và chờ có mạng.
    fun upload(uri: Uri) {
        uploadScheduler.enqueue(uri, folderId)
        message(UiText.Plain("Đã thêm vào hàng đợi tải lên"))
    }

    fun download(file: CloudFile, destinationUri: Uri) {
        viewModelScope.launch {
            overlay.update { it.copy(downloadPercent = 0) }
            val result = repo.downloadToUri(file, destinationUri) { percent ->
                overlay.update { it.copy(downloadPercent = percent) }
            }
            overlay.update { it.copy(downloadPercent = null) }
            result
                .onSuccess { message(UiText.Resource(R.string.file_downloaded)) }
                .onFailure { message(UiText.Plain("Lỗi tải xuống: ${it.localizedMessage}")) }
        }
    }

    // ============ Di chuyển ============

    fun requestMove(item: FileFolderItem) = requestMove(listOf(item))

    fun requestMove(items: List<FileFolderItem>) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            val allFolders = repo.getAllFolders().getOrElse {
                return@launch message(UiText.error(it, "Không tải được danh sách thư mục"))
            }
            // Không cho chuyển một thư mục vào chính nó hoặc vào thư mục con cháu của nó
            // (bản cũ chỉ loại chính nó -> tạo vòng lặp, cả nhánh biến mất khỏi cây thư mục).
            val movingFolderIds = items.filterIsInstance<FileFolderItem.FolderItem>().map { it.folder.id }
            val excluded = movingFolderIds.flatMap { descendantIds(allFolders, it) + it }.toSet()
            val targets = listOf(MoveTarget("", "Thư mục gốc")) +
                allFolders.filter { it.id !in excluded }.map { MoveTarget(it.id, it.name) }
            _events.send(FolderBrowserEvent.ShowMovePicker(items, targets))
        }
    }

    fun move(items: List<FileFolderItem>, targetFolderId: String) {
        val folderIds = items.filterIsInstance<FileFolderItem.FolderItem>().map { it.folder.id }
        val fileIds = items.filterIsInstance<FileFolderItem.FileItem>().map { it.file.id }
        val success = when {
            items.size > 1 -> "Đã chuyển ${items.size} mục"
            folderIds.isNotEmpty() -> "Đã chuyển thư mục"
            else -> "Đã chuyển tệp"
        }
        clearSelection()
        runAction(UiText.Plain(success), "Lỗi di chuyển") { repo.moveItems(folderIds, fileIds, targetFolderId) }
    }

    // ============ Chọn nhiều ============

    fun toggleSelection(item: FileFolderItem) {
        selection.update { if (item.key in it) it - item.key else it + item.key }
    }

    fun selectAll() {
        selection.value = uiState.value.items.map { it.key }.toSet()
    }

    fun clearSelection() {
        selection.value = emptySet()
    }

    private fun selectedItems(): List<FileFolderItem> =
        uiState.value.let { state -> state.items.filter { it.key in state.selectedKeys } }

    fun selectedFileCount(): Int = selectedItems().count { it is FileFolderItem.FileItem }

    fun moveSelected() = requestMove(selectedItems())

    // Chuyển các mục đã chọn vào thùng rác (song song); báo số mục lỗi nếu có.
    fun trashSelected() {
        val items = selectedItems()
        if (items.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            val failures = items.map { item ->
                async {
                    when (item) {
                        is FileFolderItem.FolderItem -> repo.trashFolder(item.folder)
                        is FileFolderItem.FileItem -> repo.trashFile(item.file)
                    }
                }
            }.awaitAll().mapNotNull { it.exceptionOrNull() }
            message(
                if (failures.isEmpty()) {
                    UiText.Plain("Đã chuyển ${items.size} mục vào thùng rác")
                } else {
                    UiText.Plain("Đã xóa ${items.size - failures.size}/${items.size} mục, lỗi: ${failures.first().localizedMessage}")
                }
            )
        }
    }

    // Tải các file đã chọn vào thư mục người dùng chọn (thư mục con không được tải).
    fun downloadSelected(treeUri: Uri) {
        val files = selectedItems().filterIsInstance<FileFolderItem.FileItem>().map { it.file }
        if (files.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            overlay.update { it.copy(downloadPercent = 0) }
            val result = repo.downloadToTree(files, treeUri) { percent ->
                overlay.update { it.copy(downloadPercent = percent) }
            }
            overlay.update { it.copy(downloadPercent = null) }
            result
                .onSuccess { message(UiText.Plain("Đã tải xuống $it file")) }
                .onFailure { message(UiText.Plain("Lỗi tải xuống: ${it.localizedMessage}")) }
        }
    }

    // ============ Chia sẻ ============

    fun share(item: FileFolderItem, email: String) {
        runAction(UiText.Plain("Đã chia sẻ cho ${email.trim()}"), "Lỗi chia sẻ") {
            when (item) {
                is FileFolderItem.FolderItem -> shareRepo.shareFolder(item.folder, email)
                is FileFolderItem.FileItem -> shareRepo.shareFile(item.file, email)
            }
        }
    }

    fun showShares(item: FileFolderItem) {
        val resourceId = when (item) {
            is FileFolderItem.FolderItem -> item.folder.id
            is FileFolderItem.FileItem -> item.file.id
        }
        viewModelScope.launch {
            shareRepo.getSharesOf(resourceId)
                .onSuccess { _events.send(FolderBrowserEvent.ShowShares(item, it)) }
                .onFailure { message(UiText.error(it, "Không tải được danh sách chia sẻ")) }
        }
    }

    fun unshare(share: Share) =
        runAction(UiText.Plain("Đã gỡ chia sẻ với ${share.sharedWithEmail}"), "Lỗi gỡ chia sẻ") { shareRepo.unshare(share) }

    // ============ Tóm tắt AI ============

    // Tóm tắt bằng Gemini. Ưu tiên chữ OCR đã đọc sẵn từ ảnh; nếu file là PDF/text
    // thì tải nội dung nhị phân về và gửi thẳng cho Gemini đọc + tóm tắt luôn; file Word thì
    // tự trích chữ trước. Có cached (lưu ở Firestore) thì hiện ngay, không gọi lại API.
    fun summarize(file: CloudFile) {
        if (file.summary.isNotBlank()) {
            _events.trySend(FolderBrowserEvent.ShowSummary(file.summary))
            return
        }
        val summarizeStep: suspend () -> Result<String> = when {
            file.extractedText.isNotBlank() -> {
                { gemini.summarizeText(file.extractedText) }
            }
            file.mimeType == "application/pdf" || file.mimeType.startsWith("text/") -> {
                {
                    repo.downloadBytes(file).fold(
                        onSuccess = { gemini.summarizeDocument(file.mimeType, it) },
                        onFailure = { Result.failure(Exception("Không tải được nội dung file")) }
                    )
                }
            }
            DocumentTextExtractor.isWordDocument(file.mimeType) -> {
                { summarizeWordDocument(file) }
            }
            else -> return message(UiText.Resource(R.string.ai_no_text_to_summarize))
        }

        viewModelScope.launch {
            overlay.update { it.copy(isSummarizing = true) }
            val result = summarizeStep()
            overlay.update { it.copy(isSummarizing = false) }
            result
                .onSuccess { summary ->
                    // Lưu cache để lần sau không phải gọi lại Gemini.
                    launch { repo.updateFileSummary(file.id, summary) }
                    _events.send(FolderBrowserEvent.ShowSummary(summary))
                }
                .onFailure { message(UiText.error(it, "Lỗi tóm tắt")) }
        }
    }

    private suspend fun summarizeWordDocument(file: CloudFile): Result<String> {
        val bytes = repo.downloadBytes(file).getOrNull()
        val text = bytes?.let {
            withContext(Dispatchers.IO) {
                try {
                    DocumentTextExtractor.extractText(file.mimeType, it)
                } catch (e: Exception) {
                    null
                }
            }
        }
        return if (text.isNullOrBlank()) {
            Result.failure(Exception("Không đọc được nội dung file Word"))
        } else {
            gemini.summarizeText(text)
        }
    }

    fun isLoggedOut(): Boolean = repo.currentUserId() == null

    fun logout() = repo.logout()

    // ============ Tiện ích ============

    private fun message(text: UiText) {
        _events.trySend(FolderBrowserEvent.Message(text))
    }

    private fun runAction(success: UiText, fallbackError: String, action: suspend () -> Result<Unit>) {
        viewModelScope.launch {
            action()
                .onSuccess { message(success) }
                .onFailure { message(UiText.error(it, fallbackError)) }
        }
    }

    // Phát sẵn null để combine ở trên không phải chờ listener Firestore (có thể đang thử lại vì lỗi).
    private fun observeSyncStatus(): Flow<SyncStatus?> = flow<SyncStatus?> {
        if (repo.currentUserId() != null) emitAll(repo.observeSyncStatus())
    }.onStart { emit(null) }.catch { emit(null) }

    // Chưa đăng nhập thì trả danh sách rỗng thay vì lỗi; lỗi Firestore thì báo và coi như rỗng.
    private fun <T> observeOrEmpty(source: () -> Flow<List<T>>): Flow<List<T>> = flow {
        if (repo.currentUserId() == null) emit(emptyList()) else emitAll(source())
    }.catch {
        message(UiText.error(it, "Lỗi tải dữ liệu"))
        emit(emptyList())
    }

    companion object {
        private const val KEY_PENDING_PHOTO = "pendingPhotoUri"
    }
}

// Lọc theo từ khóa rồi sắp xếp; thư mục luôn đứng trước file.
internal fun buildItems(
    folders: List<Folder>,
    files: List<CloudFile>,
    query: String,
    sortType: SortType
): List<FileFolderItem> {
    val q = query.lowercase()
    val filteredFolders = if (q.isEmpty()) folders else folders.filter { it.name.lowercase().contains(q) }
    val filteredFiles = if (q.isEmpty()) files else files.filter {
        it.name.lowercase().contains(q) ||
            it.mimeType.lowercase().contains(q) ||
            it.extractedText.lowercase().contains(q)
    }

    val sortedFolders = when (sortType) {
        SortType.NAME_ASC -> filteredFolders.sortedBy { it.name.lowercase() }
        SortType.NAME_DESC -> filteredFolders.sortedByDescending { it.name.lowercase() }
        SortType.DATE_NEWEST -> filteredFolders.sortedByDescending { it.createdAt }
        SortType.DATE_OLDEST -> filteredFolders.sortedBy { it.createdAt }
        // Thư mục không có dung lượng: giữ nguyên thứ tự.
        SortType.SIZE_LARGEST, SortType.SIZE_SMALLEST -> filteredFolders
    }
    val sortedFiles = when (sortType) {
        SortType.NAME_ASC -> filteredFiles.sortedBy { it.name.lowercase() }
        SortType.NAME_DESC -> filteredFiles.sortedByDescending { it.name.lowercase() }
        SortType.DATE_NEWEST -> filteredFiles.sortedByDescending { it.createdAt }
        SortType.DATE_OLDEST -> filteredFiles.sortedBy { it.createdAt }
        SortType.SIZE_LARGEST -> filteredFiles.sortedByDescending { it.sizeBytes }
        SortType.SIZE_SMALLEST -> filteredFiles.sortedBy { it.sizeBytes }
    }
    return sortedFolders.map { FileFolderItem.FolderItem(it) } + sortedFiles.map { FileFolderItem.FileItem(it) }
}

// Id của mọi thư mục con cháu (không gồm chính rootId), duyệt trên danh sách đã tải sẵn.
internal fun descendantIds(allFolders: List<Folder>, rootId: String): Set<String> {
    val childrenByParent = allFolders.groupBy { it.parentFolderId }
    val result = mutableSetOf<String>()
    val pending = ArrayDeque(listOf(rootId))
    while (pending.isNotEmpty()) {
        childrenByParent[pending.removeLast()].orEmpty().forEach { child ->
            if (result.add(child.id)) pending.add(child.id)
        }
    }
    return result
}

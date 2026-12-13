package necom.eduvn.cloudfolder.ui.browser

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.CloudRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.data.prefs.AppPrefs
import necom.eduvn.cloudfolder.data.sync.SyncStatus
import necom.eduvn.cloudfolder.data.upload.UploadInfo
import necom.eduvn.cloudfolder.data.upload.UploadScheduler
import necom.eduvn.cloudfolder.data.upload.UploadState
import necom.eduvn.cloudfolder.ui.common.UiText
import necom.eduvn.cloudfolder.util.SearchText
import javax.inject.Inject

enum class SortType(val label: String) {
    NAME_ASC("A–Z"),
    NAME_DESC("Z–A"),
    DATE_NEWEST("Mới nhất"),
    DATE_OLDEST("Cũ nhất"),
    SIZE_LARGEST("Lớn nhất"),
    SIZE_SMALLEST("Nhỏ nhất")
}

// Một mắt xích của breadcrumb: "Tệp của tôi" (id "") › ... › thư mục hiện tại.
data class Crumb(val folderId: String, val name: String)

data class FolderBrowserUiState(
    val items: List<FileFolderItem> = emptyList(),
    val isLoading: Boolean = true,
    val isSearchVisible: Boolean = false,
    val query: String = "",
    val sortType: SortType = SortType.DATE_NEWEST,
    val gridMode: Boolean = false,
    val crumbs: List<Crumb> = emptyList(),
    // Số mục trực tiếp trong mỗi thư mục con (để hiện "3 mục").
    val folderCounts: Map<String, Int> = emptyMap(),
    // % tải xuống đang chạy (null = không tải xuống).
    val downloadPercent: Int? = null,
    // Khóa (FileFolderItem.key) các mục đang được chọn; rỗng = không ở chế độ chọn.
    val selectedKeys: Set<String> = emptySet(),
    // null = chưa biết (chưa đăng nhập hoặc chưa có phản hồi từ listener đầu tiên).
    val syncStatus: SyncStatus? = null
)

// Sự kiện chỉ xử lý một lần (không phải trạng thái lâu dài), gửi qua Channel.
sealed interface FolderBrowserEvent {
    data class Message(val text: UiText) : FolderBrowserEvent
    // Đã chuyển vào thùng rác: hiện Snackbar có nút "Hoàn tác".
    data class Trashed(val items: List<FileFolderItem>) : FolderBrowserEvent
    // Mở màn hình chọn thư mục đích cho các mục này.
    data class PickMoveTarget(val items: List<FileFolderItem>) : FolderBrowserEvent
}

// ViewModel của tab Tệp, dùng chung cho "Tệp của tôi" và mọi thư mục con: chỉ khác nhau ở folderId,
// nhận từ nav argument qua SavedStateHandle ("" = thư mục gốc).
@HiltViewModel
class FolderBrowserViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repo: CloudRepository,
    private val prefs: AppPrefs,
    uploadScheduler: UploadScheduler
) : ViewModel() {

    val folderId: String = savedStateHandle.get<String>("folderId").orEmpty()
    val folderName: String = savedStateHandle.get<String>("folderName").orEmpty()
    val isRoot: Boolean get() = folderId.isEmpty()

    private data class ViewOptions(
        val query: String = "",
        val isSearchVisible: Boolean = false,
        val sortType: SortType = SortType.DATE_NEWEST,
        val gridMode: Boolean = false
    )

    private val options = MutableStateFlow(ViewOptions(gridMode = prefs.isGridView(folderId)))
    private val downloadPercent = MutableStateFlow<Int?>(null)

    // Các mục đang được chọn (chế độ chọn nhiều), theo FileFolderItem.key. Nằm trong ViewModel
    // nên xoay màn hình không mất lựa chọn.
    private val selection = MutableStateFlow<Set<String>>(emptySet())

    // Upload của thư mục này: chỉ dùng để báo kết quả khi một upload vừa xong.
    private val uploads: SharedFlow<List<UploadInfo>> = uploadScheduler.observeUploads(folderId)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    private val _events = Channel<FolderBrowserEvent>(Channel.BUFFERED)
    val events: Flow<FolderBrowserEvent> = _events.receiveAsFlow()

    // WhileSubscribed: vòng đồng bộ chỉ chạy khi màn hình đang được hiển thị
    // (giữ thêm 5s để xoay màn hình không phải đăng ký lại).
    val uiState: StateFlow<FolderBrowserUiState> = combine(
        observeOrEmpty { repo.observeAllFolders() },
        observeOrEmpty { repo.observeAllFiles() },
        options,
        combine(selection, downloadPercent, ::Pair),
        observeSyncStatus()
    ) { allFolders, allFiles, opts, (selected, download), syncStatus ->
        val folders = allFolders.filter { it.parentFolderId == folderId }
        val files = allFiles.filter { it.folderId == folderId }
        val items = buildItems(folders, files, opts.query, opts.sortType)
        FolderBrowserUiState(
            items = items,
            isLoading = false,
            isSearchVisible = opts.isSearchVisible,
            query = opts.query,
            sortType = opts.sortType,
            gridMode = opts.gridMode,
            crumbs = crumbsFor(folderId, folderName, allFolders),
            folderCounts = folders.associate { folder ->
                folder.id to (allFolders.count { it.parentFolderId == folder.id } + allFiles.count { it.folderId == folder.id })
            },
            downloadPercent = download,
            // Bỏ các mục không còn trong danh sách (ví dụ vừa bị xóa từ thiết bị khác).
            selectedKeys = selected.intersect(items.map { it.key }.toSet()),
            syncStatus = syncStatus
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FolderBrowserUiState(gridMode = options.value.gridMode))

    // Tệp đang chờ người dùng chọn nơi lưu để tải xuống.
    var pendingDownload: CloudFile? = null

    // Các mục đang chờ người dùng chọn thư mục đích (giữ qua lúc mở màn hình chọn, kể cả khi xoay màn hình).
    var pendingMove: List<FileFolderItem> = emptyList()

    init {
        viewModelScope.launch { reportFinishedUploads() }
    }

    // Kéo để làm mới: đồng bộ lại toàn bộ dữ liệu với server.
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing

    fun refresh() {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            repo.refresh().onFailure { _events.send(FolderBrowserEvent.Message(UiText.error(it, "Không đồng bộ được"))) }
            _isRefreshing.value = false
        }
    }

    // Báo khi một upload vào thư mục này vừa xong/thất bại trong lúc đang xem (bỏ qua lịch sử cũ).
    private suspend fun reportFinishedUploads() {
        var reported: Set<java.util.UUID>? = null
        uploads.collect { list ->
            val finished = list.filter { it.isFinished }
            reported?.let { already ->
                finished.filter { it.id !in already }.forEach { upload ->
                    message(
                        if (upload.state == UploadState.SUCCEEDED) UiText.Plain("Đã tải lên: ${upload.fileName}")
                        else UiText.Plain("Tải lên thất bại: ${upload.fileName}" + (upload.error?.let { " ($it)" } ?: ""))
                    )
                }
            }
            reported = finished.map { it.id }.toSet()
        }
    }

    // ============ Tìm kiếm, sắp xếp, kiểu xem ============

    fun toggleSearch() {
        options.update { if (it.isSearchVisible) it.copy(isSearchVisible = false, query = "") else it.copy(isSearchVisible = true) }
    }

    fun setQuery(text: String) = options.update { it.copy(query = text) }

    fun setSortType(type: SortType) = options.update { it.copy(sortType = type) }

    fun setGridMode(grid: Boolean) {
        prefs.setGridView(folderId, grid)
        options.update { it.copy(gridMode = grid) }
    }

    // ============ Thao tác trên một mục ============

    fun findItem(key: String): FileFolderItem? = uiState.value.items.firstOrNull { it.key == key }

    fun rename(item: FileFolderItem, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return message(UiText.Plain("Tên không được để trống"))
        when (item) {
            is FileFolderItem.FolderItem ->
                runAction(UiText.Plain("Đã đổi tên thư mục"), "Lỗi đổi tên") { repo.updateFolderName(item.folder.id, trimmed) }
            is FileFolderItem.FileItem ->
                runAction(UiText.Resource(R.string.file_updated), "Lỗi đổi tên") { repo.updateFileName(item.file.id, trimmed) }
        }
    }

    fun trash(items: List<FileFolderItem>) {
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
            if (failures.isEmpty()) {
                _events.send(FolderBrowserEvent.Trashed(items))
            } else {
                message(UiText.Plain("Đã xóa ${items.size - failures.size}/${items.size} mục, lỗi: ${failures.first().localizedMessage}"))
            }
        }
    }

    // Hoàn tác thao tác xóa vừa rồi (khôi phục từ thùng rác).
    fun undoTrash(items: List<FileFolderItem>) {
        viewModelScope.launch {
            items.map { item ->
                async {
                    when (item) {
                        is FileFolderItem.FolderItem -> repo.restoreFolder(item.folder)
                        is FileFolderItem.FileItem -> repo.restoreFile(item.file)
                    }
                }
            }.awaitAll().firstOrNull { it.isFailure }?.exceptionOrNull()?.let { message(UiText.error(it, "Lỗi hoàn tác")) }
        }
    }

    fun download(file: CloudFile, destinationUri: Uri) {
        viewModelScope.launch {
            downloadPercent.value = 0
            val result = repo.downloadToUri(file, destinationUri) { percent -> downloadPercent.value = percent }
            downloadPercent.value = null
            result
                .onSuccess { message(UiText.Resource(R.string.file_downloaded)) }
                .onFailure { message(UiText.Plain("Lỗi tải xuống: ${it.localizedMessage}")) }
        }
    }

    // ============ Di chuyển ============

    fun requestMove(items: List<FileFolderItem>) {
        if (items.isNotEmpty()) _events.trySend(FolderBrowserEvent.PickMoveTarget(items))
    }

    fun move(items: List<FileFolderItem>, targetFolderId: String) {
        val folderIds = items.filterIsInstance<FileFolderItem.FolderItem>().map { it.folder.id }
        val fileIds = items.filterIsInstance<FileFolderItem.FileItem>().map { it.file.id }
        val success = if (items.size > 1) "Đã chuyển ${items.size} mục" else "Đã chuyển “${items.first().name}”"
        clearSelection()
        runAction(UiText.Plain(success), "Lỗi di chuyển") { repo.moveItems(folderIds, fileIds, targetFolderId) }
    }

    // ============ Chọn nhiều ============

    fun toggleSelection(item: FileFolderItem) {
        selection.update { if (item.key in it) it - item.key else it + item.key }
    }

    // Chọn tất cả; nếu đã chọn hết rồi thì bỏ chọn tất cả (thoát chế độ chọn).
    fun selectAll() {
        val all = uiState.value.items.map { it.key }.toSet()
        selection.value = if (selection.value.containsAll(all)) emptySet() else all
    }

    fun clearSelection() {
        selection.value = emptySet()
    }

    fun selectedItems(): List<FileFolderItem> =
        uiState.value.let { state -> state.items.filter { it.key in state.selectedKeys } }

    fun selectedFileCount(): Int = selectedItems().count { it is FileFolderItem.FileItem }

    // Tải các tệp đã chọn vào thư mục người dùng chọn (thư mục con không được tải).
    fun downloadSelected(treeUri: Uri) {
        val files = selectedItems().filterIsInstance<FileFolderItem.FileItem>().map { it.file }
        if (files.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            downloadPercent.value = 0
            val result = repo.downloadToTree(files, treeUri) { percent -> downloadPercent.value = percent }
            downloadPercent.value = null
            result
                .onSuccess { message(UiText.Plain("Đã tải xuống $it tệp")) }
                .onFailure { message(UiText.Plain("Lỗi tải xuống: ${it.localizedMessage}")) }
        }
    }

    fun isLoggedOut(): Boolean = repo.currentUserId() == null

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

    // Phát sẵn null để combine ở trên không phải chờ lần đồng bộ đầu.
    private fun observeSyncStatus(): Flow<SyncStatus?> = flow<SyncStatus?> {
        if (repo.currentUserId() != null) emitAll(repo.observeSyncStatus())
    }.onStart { emit(null) }.catch { emit(null) }

    // Chưa đăng nhập thì trả danh sách rỗng thay vì lỗi; lỗi thì báo và coi như rỗng.
    private fun <T> observeOrEmpty(source: () -> Flow<List<T>>): Flow<List<T>> = flow {
        if (repo.currentUserId() == null) emit(emptyList()) else emitAll(source())
    }.catch {
        message(UiText.error(it, "Lỗi tải dữ liệu"))
        emit(emptyList())
    }
}

// Đường dẫn từ "Tệp của tôi" tới thư mục hiện tại, dựa trên danh sách thư mục đã có trong Room.
internal fun crumbsFor(folderId: String, folderName: String, allFolders: List<Folder>): List<Crumb> {
    if (folderId.isEmpty()) return emptyList()
    val byId = allFolders.associateBy { it.id }
    val chain = mutableListOf<Crumb>()
    var current: Folder? = byId[folderId]
    if (current == null) chain += Crumb(folderId, folderName)
    // Giới hạn độ sâu phòng dữ liệu lỗi tạo vòng lặp.
    while (current != null && chain.size < 64) {
        chain += Crumb(current.id, current.name)
        current = current.parentFolderId.takeIf { it.isNotEmpty() }?.let(byId::get)
    }
    return listOf(Crumb("", "Tệp của tôi")) + chain.reversed()
}

// Lọc theo từ khóa rồi sắp xếp; thư mục luôn đứng trước tệp.
internal fun buildItems(
    folders: List<Folder>,
    files: List<CloudFile>,
    query: String,
    sortType: SortType
): List<FileFolderItem> {
    // So khớp không phân biệt dấu: gõ "hoa don" vẫn tìm ra "Hóa đơn".
    val q = SearchText.normalize(query.trim())
    val filteredFolders = if (q.isEmpty()) folders else folders.filter { SearchText.containsNormalized(it.name, q) }
    val filteredFiles = if (q.isEmpty()) files else files.filter {
        SearchText.containsNormalized(it.name, q) ||
            SearchText.containsNormalized(it.mimeType, q) ||
            SearchText.containsNormalized(it.extractedText, q) ||
            SearchText.containsNormalized(it.imageDescription, q)
    }

    val sortedFolders = when (sortType) {
        SortType.NAME_ASC -> filteredFolders.sortedBy { it.name.lowercase() }
        SortType.NAME_DESC -> filteredFolders.sortedByDescending { it.name.lowercase() }
        SortType.DATE_NEWEST -> filteredFolders.sortedByDescending { it.createdAt }
        SortType.DATE_OLDEST -> filteredFolders.sortedBy { it.createdAt }
        // Thư mục không có dung lượng: xếp theo tên.
        SortType.SIZE_LARGEST, SortType.SIZE_SMALLEST -> filteredFolders.sortedBy { it.name.lowercase() }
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

package necom.eduvn.cloudfolder.ui.detail

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.CloudRepository
import necom.eduvn.cloudfolder.data.ShareRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.ui.browser.Crumb
import necom.eduvn.cloudfolder.ui.browser.crumbsFor
import necom.eduvn.cloudfolder.ui.common.UiText
import javax.inject.Inject

data class FileDetailUiState(
    val file: CloudFile? = null,
    val location: List<Crumb> = emptyList(),
    val sharedWithEmails: List<String> = emptyList(),
    val downloadPercent: Int? = null,
    val notFound: Boolean = false
)

sealed interface FileDetailEvent {
    data class Message(val text: UiText) : FileDetailEvent
    // Tệp đã bị xóa/chuyển vào thùng rác: đóng màn hình.
    data object Closed : FileDetailEvent
    // Đã tải bản tạm của tệp: mở bằng ứng dụng khác.
    data class OpenLocal(val path: String, val mimeType: String) : FileDetailEvent
}

// Chi tiết một tệp. Tệp của mình: theo dõi Room (đổi tên, mô tả AI mới... cập nhật ngay).
// Tệp được chia sẻ (readOnly): đọc một lần từ server, chỉ cho xem và tải xuống.
@HiltViewModel
class FileDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repo: CloudRepository,
    private val shareRepo: ShareRepository
) : ViewModel() {

    val fileId: String = savedStateHandle.get<String>("fileId").orEmpty()
    val readOnly: Boolean = savedStateHandle.get<Boolean>("readOnly") ?: false

    private val _uiState = MutableStateFlow(FileDetailUiState())
    val uiState: StateFlow<FileDetailUiState> = _uiState.asStateFlow()

    private val _events = Channel<FileDetailEvent>(Channel.BUFFERED)
    val events: Flow<FileDetailEvent> = _events.receiveAsFlow()

    init {
        if (readOnly) {
            viewModelScope.launch {
                while (true) {
                    val result = repo.fetchFile(fileId)
                    val file = result.getOrNull()
                    if (file == null) {
                        _uiState.update { it.copy(file = null, notFound = true) }
                        break
                    }
                    _uiState.update { it.copy(file = file) }
                    kotlinx.coroutines.delay(15_000)
                }
            }
        } else {
            viewModelScope.launch {
                combine(repo.observeAllFiles(), repo.observeAllFolders()) { files, folders ->
                    val file = files.firstOrNull { it.id == fileId }
                    file to (file?.let { crumbsFor(it.folderId, "", folders).ifEmpty { listOf(Crumb("", "Tệp của tôi")) } }.orEmpty())
                }.catch { emit(null to emptyList()) }.collect { (file, location) ->
                    // Tệp biến mất khỏi danh sách (bị xóa ở nơi khác) thì báo không tìm thấy.
                    _uiState.update { it.copy(file = file ?: it.file, location = location, notFound = file == null && it.file == null) }
                }
            }
            loadShares()
        }
    }

    private fun loadShares() {
        viewModelScope.launch {
            shareRepo.getSharesOf(fileId).onSuccess { shares ->
                _uiState.update { state -> state.copy(sharedWithEmails = shares.map { it.sharedWithEmail }) }
            }
        }
    }

    // Gọi lại khi đóng bảng chia sẻ để danh sách "Chia sẻ với" cập nhật.
    fun refreshShares() {
        if (!readOnly) loadShares()
    }

    fun rename(newName: String) {
        val file = _uiState.value.file ?: return
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return message(UiText.Plain("Tên không được để trống"))
        viewModelScope.launch {
            repo.updateFileName(file.id, trimmed)
                .onSuccess { message(UiText.Resource(R.string.file_updated)) }
                .onFailure { message(UiText.error(it, "Lỗi đổi tên")) }
        }
    }

    fun move(targetFolderId: String) {
        viewModelScope.launch {
            repo.moveItems(emptyList(), listOf(fileId), targetFolderId)
                .onSuccess { message(UiText.Plain("Đã chuyển tệp")) }
                .onFailure { message(UiText.error(it, "Lỗi di chuyển")) }
        }
    }

    fun trash() {
        val file = _uiState.value.file ?: return
        viewModelScope.launch {
            repo.trashFile(file)
                .onSuccess {
                    message(UiText.Resource(R.string.moved_to_trash))
                    _events.send(FileDetailEvent.Closed)
                }
                .onFailure { message(UiText.error(it, "Lỗi xóa tệp")) }
        }
    }

    fun download(destinationUri: Uri) {
        val file = _uiState.value.file ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(downloadPercent = 0) }
            val result = repo.downloadToUri(file, destinationUri) { percent ->
                _uiState.update { it.copy(downloadPercent = percent) }
            }
            _uiState.update { it.copy(downloadPercent = null) }
            result
                .onSuccess { message(UiText.Resource(R.string.file_downloaded)) }
                .onFailure { message(UiText.Plain("Lỗi tải xuống: ${it.localizedMessage}")) }
        }
    }

    // Mở bằng ứng dụng khác: tải bản tạm (hiện tiến độ như tải xuống) rồi báo Fragment mở.
    fun openExternally() {
        val file = _uiState.value.file ?: return
        if (_uiState.value.downloadPercent != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(downloadPercent = 0) }
            val result = repo.downloadToCache(file) { percent ->
                _uiState.update { it.copy(downloadPercent = percent) }
            }
            _uiState.update { it.copy(downloadPercent = null) }
            result
                .onSuccess { _events.send(FileDetailEvent.OpenLocal(it.absolutePath, file.mimeType)) }
                .onFailure { message(UiText.error(it, "Không mở được tệp")) }
        }
    }

    private fun message(text: UiText) {
        _events.trySend(FileDetailEvent.Message(text))
    }
}

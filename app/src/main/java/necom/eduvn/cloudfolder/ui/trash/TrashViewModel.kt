package necom.eduvn.cloudfolder.ui.trash

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.ui.common.UiText
import javax.inject.Inject

data class TrashUiState(
    val items: List<FileFolderItem> = emptyList(),
    val isLoading: Boolean = true
)

@HiltViewModel
class TrashViewModel @Inject constructor(
    private val repo: FirebaseRepository
) : ViewModel() {

    private val _messages = Channel<UiText>(Channel.BUFFERED)
    val messages: Flow<UiText> = _messages.receiveAsFlow()

    // Folder đứng trước file; chỉ lắng nghe Firestore khi màn hình đang hiển thị.
    val uiState: StateFlow<TrashUiState> = combine(
        repo.observeTrashedFolders().catch { reportError(it); emit(emptyList()) },
        repo.observeTrashedFiles().catch { reportError(it); emit(emptyList()) }
    ) { folders, files ->
        TrashUiState(
            items = folders.map { FileFolderItem.FolderItem(it) } + files.map { FileFolderItem.FileItem(it) },
            isLoading = false
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TrashUiState())

    init {
        // Dọn ngay các mục đã quá hạn khi người dùng mở màn hình này,
        // để danh sách hiển thị không còn các mục lẽ ra đã bị xóa vĩnh viễn.
        viewModelScope.launch { repo.purgeExpiredTrash() }
    }

    fun isLoggedOut(): Boolean = repo.currentUserId() == null

    fun restoreFolder(folder: Folder) = runAction(R.string.restored, "Lỗi khôi phục") { repo.restoreFolder(folder) }

    fun restoreFile(file: CloudFile) = runAction(R.string.restored, "Lỗi khôi phục") { repo.restoreFile(file) }

    fun deleteFolderForever(folder: Folder) =
        runAction(R.string.deleted_forever, "Lỗi xóa") { repo.deleteFolderPermanently(folder) }

    fun deleteFileForever(file: CloudFile) =
        runAction(R.string.deleted_forever, "Lỗi xóa") { repo.deleteFilePermanently(file) }

    fun emptyTrash() = runAction(R.string.deleted_forever, "Lỗi xóa") { repo.emptyTrash() }

    private suspend fun reportError(error: Throwable) {
        _messages.send(UiText.error(error, "Lỗi tải thùng rác"))
    }

    private fun runAction(successMessage: Int, fallbackError: String, action: suspend () -> Result<Unit>) {
        viewModelScope.launch {
            action()
                .onSuccess { _messages.send(UiText.Resource(successMessage)) }
                .onFailure { _messages.send(UiText.error(it, fallbackError)) }
        }
    }
}

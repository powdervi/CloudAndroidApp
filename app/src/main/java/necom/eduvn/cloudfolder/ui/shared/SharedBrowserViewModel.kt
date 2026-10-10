package necom.eduvn.cloudfolder.ui.shared

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import necom.eduvn.cloudfolder.data.ShareRepository
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.ui.common.UiText
import javax.inject.Inject

data class SharedBrowserUiState(
    val items: List<FileFolderItem> = emptyList(),
    // Dòng phụ theo id folder/file, ví dụ "Từ: a@gmail.com" ở danh sách gốc.
    val subtitles: Map<String, String> = emptyMap(),
    val isLoading: Boolean = true
)

// Duyệt (chỉ xem) những gì người khác chia sẻ với mình. folderId "" = danh sách gốc các mục
// được chia sẻ; khác "" = nội dung một thư mục được chia sẻ (kể cả thư mục con của nó).
@HiltViewModel
class SharedBrowserViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    shareRepo: ShareRepository
) : ViewModel() {

    val folderId: String = savedStateHandle.get<String>("folderId").orEmpty()
    val folderName: String = savedStateHandle.get<String>("folderName").orEmpty()
    val isRoot: Boolean get() = folderId.isEmpty()

    private val _errors = Channel<UiText>(Channel.BUFFERED)
    val errors: Flow<UiText> = _errors.receiveAsFlow()

    private val source: Flow<SharedBrowserUiState> = if (isRoot) {
        shareRepo.observeSharedWithMe().map { entries ->
            // Bỏ các mục chủ sở hữu đã xóa (hoặc mình không còn quyền đọc).
            val available = entries.filter { it.folder != null || it.file != null }
            SharedBrowserUiState(
                items = available.map { entry ->
                    entry.folder?.let { FileFolderItem.FolderItem(it) } ?: FileFolderItem.FileItem(entry.file!!)
                },
                subtitles = available.associate { it.share.resourceId to "Từ: ${it.share.ownerEmail}" },
                isLoading = false
            )
        }
    } else {
        shareRepo.observeSharedFolder(folderId).map { (folders, files) ->
            SharedBrowserUiState(
                items = folders.map { FileFolderItem.FolderItem(it) } + files.map { FileFolderItem.FileItem(it) },
                isLoading = false
            )
        }
    }

    val uiState: StateFlow<SharedBrowserUiState> = source
        .catch {
            _errors.send(UiText.error(it, "Không tải được mục được chia sẻ"))
            emit(SharedBrowserUiState(isLoading = false))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SharedBrowserUiState())
}

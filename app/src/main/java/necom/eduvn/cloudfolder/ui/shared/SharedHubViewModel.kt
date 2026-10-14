package necom.eduvn.cloudfolder.ui.shared

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.ShareRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Share
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.ui.common.UiText
import javax.inject.Inject

data class SharedHubUiState(
    val showByMe: Boolean = false,
    // "Với tôi": người khác chia sẻ cho mình (chỉ xem), kèm dòng "Từ: email".
    val withMe: List<FileFolderItem> = emptyList(),
    val withMeFrom: Map<String, String> = emptyMap(),
    // "Tôi đã chia sẻ": mục của mình đang chia sẻ, kèm dòng "Với: email, email".
    val byMe: List<FileFolderItem> = emptyList(),
    val byMeTo: Map<String, String> = emptyMap(),
    val isLoading: Boolean = true
)

// Tab Chia sẻ: hai phần "Với tôi" và "Tôi đã chia sẻ" (segmented control).
@HiltViewModel
class SharedHubViewModel @Inject constructor(
    private val repo: FirebaseRepository,
    shareRepo: ShareRepository
) : ViewModel() {

    private val showByMe = MutableStateFlow(false)

    private val _messages = Channel<UiText>(Channel.BUFFERED)
    val messages: Flow<UiText> = _messages.receiveAsFlow()

    private val withMe = loggedIn { shareRepo.observeSharedWithMe() }
        .catch {
            _messages.send(UiText.error(it, "Không tải được mục được chia sẻ"))
            emit(emptyList())
        }

    private val byMe: Flow<List<Share>> = loggedIn { shareRepo.observeSharedByMe() }
        .catch { emit(emptyList()) }

    val uiState: StateFlow<SharedHubUiState> = combine(
        showByMe,
        withMe,
        byMe,
        loggedIn { repo.observeAllFolders() }.catch { emit(emptyList()) },
        loggedIn { repo.observeAllFiles() }.catch { emit(emptyList()) }
    ) { byMeSelected, entries, myShares, folders, files ->
        // Bỏ các mục chủ sở hữu đã xóa (hoặc mình không còn quyền đọc).
        val available = entries.filter { it.folder != null || it.file != null }
        val withMeItems = available.map { entry ->
            entry.folder?.let { FileFolderItem.FolderItem(it) } ?: FileFolderItem.FileItem(entry.file!!)
        }
        // Gộp các lượt chia sẻ cùng một mục; chỉ giữ mục còn trong thư mục của mình (chưa xóa).
        val foldersById = folders.associateBy { it.id }
        val filesById = files.associateBy { it.id }
        val grouped = myShares.groupBy { it.resourceId }
        val byMeItems = grouped.keys.mapNotNull { id ->
            foldersById[id]?.let { FileFolderItem.FolderItem(it) } ?: filesById[id]?.let { FileFolderItem.FileItem(it) }
        }
        SharedHubUiState(
            showByMe = byMeSelected,
            withMe = withMeItems,
            withMeFrom = available.associate { (if (it.folder != null) "folder:" else "file:") + it.share.resourceId to it.share.ownerEmail },
            byMe = byMeItems,
            byMeTo = byMeItems.associate { item ->
                val id = item.key.substringAfter(':')
                item.key to grouped[id].orEmpty().joinToString(", ") { it.sharedWithEmail }
            },
            isLoading = false
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SharedHubUiState())

    // Tệp người khác chia sẻ đang chờ chọn nơi lưu.
    var pendingDownload: CloudFile? = null

    fun setShowByMe(value: Boolean) {
        showByMe.value = value
    }

    fun download(file: CloudFile, destination: Uri) {
        viewModelScope.launch {
            _messages.send(UiText.Plain("Đang tải xuống…"))
            repo.downloadToUri(file, destination) { }
                .onSuccess { _messages.send(UiText.Resource(R.string.file_downloaded)) }
                .onFailure { _messages.send(UiText.Plain("Lỗi tải xuống: ${it.localizedMessage}")) }
        }
    }

    private fun <T> loggedIn(source: () -> Flow<List<T>>): Flow<List<T>> = flow {
        if (repo.currentUserId() == null) emit(emptyList()) else emitAll(source())
    }
}

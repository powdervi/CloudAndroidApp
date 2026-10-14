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
import necom.eduvn.cloudfolder.data.RestoreMode
import necom.eduvn.cloudfolder.data.RestoreResult
import necom.eduvn.cloudfolder.data.TrashTree
import necom.eduvn.cloudfolder.data.locate
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.ui.common.UiText
import javax.inject.Inject

// "Nơi ở cũ" của một dòng trong Thùng rác.
data class TrashOrigin(
    val path: String,                 // "Tệp của tôi › A › B"
    val trashedParent: String? = null // tên thư mục chứa ngoài cùng đang ở thùng rác (null = khôi phục tại chỗ được)
)

data class TrashUiState(
    val items: List<FileFolderItem> = emptyList(),
    val origins: Map<String, TrashOrigin> = emptyMap(),
    val isLoading: Boolean = true
)

sealed interface TrashEvent {
    data class Message(val text: UiText) : TrashEvent
    // Thư mục chứa mục cũng đang ở thùng rác: hỏi khôi phục kèm thư mục đó hay đưa ra "Tệp của tôi".
    data class AskRestoreMode(val item: FileFolderItem, val trashedParent: String) : TrashEvent
}

@HiltViewModel
class TrashViewModel @Inject constructor(
    private val repo: FirebaseRepository
) : ViewModel() {

    private val _events = Channel<TrashEvent>(Channel.BUFFERED)
    val events: Flow<TrashEvent> = _events.receiveAsFlow()

    // Folder đứng trước file; chỉ lắng nghe Firestore khi màn hình đang hiển thị.
    val uiState: StateFlow<TrashUiState> = combine(
        repo.observeTrashedFolders().catch { reportError(it); emit(emptyList()) },
        repo.observeTrashedFiles().catch { reportError(it); emit(emptyList()) },
        repo.observeEveryFolder().catch { emit(emptyList()) }
    ) { folders, files, everyFolder ->
        val items = folders.map { FileFolderItem.FolderItem(it) } + files.map { FileFolderItem.FileItem(it) }
        val tree = TrashTree(everyFolder, emptyList())
        TrashUiState(
            items = items,
            origins = items.associate { item ->
                val parentId = when (item) {
                    is FileFolderItem.FolderItem -> item.folder.parentFolderId
                    is FileFolderItem.FileItem -> item.file.folderId
                }
                val location = locate(parentId, tree)
                item.key to TrashOrigin(
                    path = (listOf("Tệp của tôi") + location.path.map { it.name }).joinToString(" › "),
                    trashedParent = if (location.inPlace) null
                    else location.trashedAncestors.firstOrNull()?.name ?: location.path.firstOrNull { it.isDeleted }?.name ?: ""
                )
            },
            isLoading = false
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TrashUiState())

    init {
        // Dọn ngay các mục đã quá hạn khi người dùng mở màn hình này,
        // để danh sách hiển thị không còn các mục lẽ ra đã bị xóa vĩnh viễn.
        viewModelScope.launch { repo.purgeExpiredTrash() }
    }

    fun isLoggedOut(): Boolean = repo.currentUserId() == null

    // Bấm "Khôi phục": nếu thư mục chứa còn bình thường thì khôi phục luôn, nếu không thì hỏi cách khôi phục.
    fun requestRestore(item: FileFolderItem) {
        val trashedParent = uiState.value.origins[item.key]?.trashedParent
        if (trashedParent != null) {
            _events.trySend(TrashEvent.AskRestoreMode(item, trashedParent))
        } else {
            restore(item, withParents = false)
        }
    }

    fun restore(item: FileFolderItem, withParents: Boolean) {
        viewModelScope.launch {
            val result = when (item) {
                is FileFolderItem.FolderItem -> repo.restoreFolder(item.folder, withParents)
                is FileFolderItem.FileItem -> repo.restoreFile(item.file, withParents)
            }
            result
                .onSuccess { message(UiText.Plain(restoredMessage(item.name, it))) }
                .onFailure { message(UiText.error(it, "Lỗi khôi phục")) }
        }
    }

    fun deleteFolderForever(folder: Folder) =
        runAction(R.string.deleted_forever, "Lỗi xóa") { repo.deleteFolderPermanently(folder) }

    fun deleteFileForever(file: CloudFile) =
        runAction(R.string.deleted_forever, "Lỗi xóa") { repo.deleteFilePermanently(file) }

    fun emptyTrash() = runAction(R.string.deleted_forever, "Lỗi xóa") { repo.emptyTrash() }

    private fun restoredMessage(name: String, result: RestoreResult): String = when (result.mode) {
        RestoreMode.IN_PLACE -> "Đã khôi phục “$name”"
        RestoreMode.WITH_PARENTS -> "Đã khôi phục “$name” cùng thư mục “${result.restoredParentNames.joinToString("”, “")}”"
        RestoreMode.TO_ROOT -> "Đã khôi phục “$name” vào Tệp của tôi"
    }

    private fun message(text: UiText) {
        _events.trySend(TrashEvent.Message(text))
    }

    private fun reportError(error: Throwable) {
        message(UiText.error(error, "Lỗi tải thùng rác"))
    }

    private fun runAction(successMessage: Int, fallbackError: String, action: suspend () -> Result<Unit>) {
        viewModelScope.launch {
            action()
                .onSuccess { message(UiText.Resource(successMessage)) }
                .onFailure { message(UiText.error(it, fallbackError)) }
        }
    }
}

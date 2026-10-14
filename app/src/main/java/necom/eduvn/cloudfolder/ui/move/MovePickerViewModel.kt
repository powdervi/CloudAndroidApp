package necom.eduvn.cloudfolder.ui.move

import androidx.lifecycle.SavedStateHandle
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
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.ui.browser.descendantIds
import necom.eduvn.cloudfolder.ui.common.UiText
import javax.inject.Inject

// Một dòng trên cây thư mục đã "trải phẳng" để hiển thị bằng RecyclerView.
data class TreeRow(
    val id: String,           // "" = Tệp của tôi (thư mục gốc)
    val name: String,
    val depth: Int,
    val hasChildren: Boolean,
    val expanded: Boolean,
    val enabled: Boolean,     // false: chính thư mục đang chuyển, con cháu của nó, hoặc nơi đang chứa mục
    val isCurrent: Boolean,
    val selected: Boolean
)

data class MovePickerUiState(val rows: List<TreeRow> = emptyList(), val selectedId: String? = null)

// Chọn thư mục đích để di chuyển. Tham số (arguments của MovePickerDialog): các thư mục đang được chuyển
// (bị loại cùng con cháu, tránh tạo vòng lặp) và thư mục đang chứa các mục (làm mờ, chuyển vào đó vô nghĩa).
@HiltViewModel
class MovePickerViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repo: FirebaseRepository
) : ViewModel() {

    private val movingFolderIds: Set<String> =
        savedStateHandle.get<Array<String>>(MovePickerDialog.ARG_MOVING_FOLDERS)?.toSet().orEmpty()
    private val currentFolderId: String = savedStateHandle.get<String>(MovePickerDialog.ARG_CURRENT_FOLDER).orEmpty()

    // Mặc định mở sẵn nhánh gốc.
    private val expanded = MutableStateFlow(setOf(ROOT))
    private val selected = MutableStateFlow<String?>(null)

    private val _messages = Channel<UiText>(Channel.BUFFERED)
    val messages: Flow<UiText> = _messages.receiveAsFlow()

    val uiState: StateFlow<MovePickerUiState> = combine(
        repo.observeAllFolders().catch { emit(emptyList()) },
        expanded,
        selected
    ) { folders, expandedIds, selectedId ->
        MovePickerUiState(rows = flatten(folders, expandedIds, selectedId), selectedId = selectedId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MovePickerUiState())

    private fun flatten(folders: List<Folder>, expandedIds: Set<String>, selectedId: String?): List<TreeRow> {
        val excluded = movingFolderIds.flatMap { descendantIds(folders, it) + it }.toSet()
        val children = folders.groupBy { it.parentFolderId }.mapValues { (_, list) -> list.sortedBy { it.name.lowercase() } }
        val rows = mutableListOf<TreeRow>()
        fun add(id: String, name: String, depth: Int) {
            val kids = children[id].orEmpty()
            val isExpanded = id in expandedIds
            rows += TreeRow(
                id = id,
                name = if (id == currentFolderId) "$name (hiện tại)" else name,
                depth = depth,
                hasChildren = kids.isNotEmpty(),
                expanded = isExpanded,
                enabled = id !in excluded && id != currentFolderId,
                isCurrent = id == currentFolderId,
                selected = id == selectedId
            )
            // Không mở vào nhánh đang bị chuyển (không chọn được gì trong đó).
            if (isExpanded && id !in excluded) kids.forEach { add(it.id, it.name, depth + 1) }
        }
        add(ROOT, "Tệp của tôi", 0)
        return rows
    }

    fun toggleExpanded(id: String) {
        expanded.update { if (id in it) it - id else it + id }
    }

    fun select(row: TreeRow) {
        if (row.enabled) selected.value = row.id
    }

    // Tạo thư mục mới bên trong nhánh đang chọn (hoặc ở gốc) rồi tự chọn nó.
    fun createFolder(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            _messages.trySend(UiText.Plain("Tên thư mục không được để trống"))
            return
        }
        val parent = selected.value ?: ROOT
        viewModelScope.launch {
            repo.createFolder(trimmed, parent)
                .onSuccess { newId ->
                    expanded.update { it + parent }
                    selected.value = newId
                }
                .onFailure { _messages.send(UiText.error(it, "Lỗi tạo thư mục")) }
        }
    }

    private companion object {
        const val ROOT = ""
    }
}

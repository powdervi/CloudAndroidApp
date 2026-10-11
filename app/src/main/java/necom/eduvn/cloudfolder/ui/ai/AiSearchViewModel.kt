package necom.eduvn.cloudfolder.ui.ai

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.ai.GeminiService
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.ui.common.UiText
import necom.eduvn.cloudfolder.util.SearchText
import javax.inject.Inject

data class AiSearchUiState(
    val isSearching: Boolean = false,
    // null = chưa tìm lần nào, giữ dòng hướng dẫn mặc định của layout.
    val status: UiText? = null,
    val results: List<FileFolderItem> = emptyList()
)

// Trợ lý tìm file bằng ngôn ngữ tự nhiên: Gemini đọc câu hỏi của người dùng và
// chuyển thành bộ lọc có cấu trúc (từ khóa/loại file/khoảng thời gian), sau đó
// app tự lọc trên toàn bộ file/folder của user (không giới hạn theo thư mục hiện tại).
@HiltViewModel
class AiSearchViewModel @Inject constructor(
    private val repo: FirebaseRepository,
    private val gemini: GeminiService
) : ViewModel() {

    private val _uiState = MutableStateFlow(AiSearchUiState())
    val uiState: StateFlow<AiSearchUiState> = _uiState.asStateFlow()

    fun search(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || repo.currentUserId() == null || _uiState.value.isSearching) return

        _uiState.value = AiSearchUiState(isSearching = true, status = UiText.Resource(R.string.ai_searching))
        viewModelScope.launch {
            // Gọi Gemini và tải dữ liệu song song thay vì lần lượt.
            val filesDeferred = async { repo.getAllFiles() }
            val foldersDeferred = async { repo.getAllFolders() }
            val filter = gemini.parseSearchQuery(trimmed)
            val files = filesDeferred.await()
            val folders = foldersDeferred.await()

            val error = filter.exceptionOrNull() ?: files.exceptionOrNull() ?: folders.exceptionOrNull()
            if (error != null) {
                _uiState.update {
                    it.copy(isSearching = false, status = UiText.error(error, "Lỗi không xác định"))
                }
                return@launch
            }

            val results = applySearchFilter(files.getOrThrow(), folders.getOrThrow(), filter.getOrThrow())
            _uiState.value = AiSearchUiState(
                isSearching = false,
                status = if (results.isEmpty()) {
                    UiText.Resource(R.string.ai_search_no_result)
                } else {
                    UiText.Resource(R.string.ai_search_result_count, listOf(results.size))
                },
                results = results
            )
        }
    }
}

internal fun applySearchFilter(
    files: List<CloudFile>,
    folders: List<Folder>,
    filter: GeminiService.SearchFilter,
    now: Long = System.currentTimeMillis()
): List<FileFolderItem> {
    val cutoff = filter.daysAgo?.let { now - it * 24L * 60 * 60 * 1000 }
    // Từ khóa Gemini trả về có thể có dấu hoặc không (theo cách người dùng gõ): so khớp không phân biệt dấu.
    val keywords = filter.keywords.map(SearchText::normalize).filter { it.isNotBlank() }

    val matchedFiles = files.filter { file ->
        val matchesCategory = when (filter.fileCategory) {
            "image" -> file.mimeType.startsWith("image/")
            "pdf" -> file.mimeType.contains("pdf")
            "document" -> file.mimeType.contains("word") ||
                file.mimeType.contains("document") ||
                file.mimeType.startsWith("text/")
            else -> true
        }
        val matchesKeyword = keywords.isEmpty() || keywords.any { kw ->
            SearchText.containsNormalized(file.name, kw) ||
                SearchText.containsNormalized(file.extractedText, kw) ||
                SearchText.containsNormalized(file.imageDescription, kw)
        }
        val matchesDate = cutoff == null || file.createdAt >= cutoff
        matchesCategory && matchesKeyword && matchesDate
    }

    // Chỉ khớp folder theo tên khi người dùng không chỉ định rõ loại file cụ thể.
    val matchedFolders = if (filter.fileCategory == "any" && keywords.isNotEmpty()) {
        folders.filter { folder -> keywords.any { kw -> SearchText.containsNormalized(folder.name, kw) } }
    } else {
        emptyList()
    }

    return matchedFolders.map { FileFolderItem.FolderItem(it) } + matchedFiles.map { FileFolderItem.FileItem(it) }
}

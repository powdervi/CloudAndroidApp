package necom.eduvn.cloudfolder.ui.ai

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.ai.GeminiService
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.ui.common.UiText
import necom.eduvn.cloudfolder.util.SearchText
import javax.inject.Inject

// Một kết quả tìm kiếm kèm lý do khớp ("Khớp mô tả AI: …") và vị trí ("Ảnh du lịch · 13/10").
data class SearchResult(val item: FileFolderItem, val reason: String, val location: String)

// Một điều kiện AI hiểu được từ câu hỏi, hiển thị thành chip có thể bỏ.
sealed interface AiCondition {
    val label: String
    data class Category(val value: String, override val label: String) : AiCondition
    data class Keyword(val value: String) : AiCondition { override val label get() = value.replaceFirstChar { it.uppercase() } }
    data class Days(val days: Int) : AiCondition {
        override val label get() = when (days) {
            1 -> "Hôm qua"
            7 -> "7 ngày qua"
            30 -> "30 ngày qua"
            else -> "$days ngày qua"
        }
    }
}

data class AiSearchUiState(
    val query: String = "",
    // null: đang tìm thường (theo tên, chữ trong ảnh, mô tả ảnh); khác null: kết quả theo cách AI hiểu câu hỏi.
    val aiFilter: GeminiService.SearchFilter? = null,
    val conditions: List<AiCondition> = emptyList(),
    val results: List<SearchResult> = emptyList(),
    val isAsking: Boolean = false,
    val error: UiText? = null
)

// Một ô cho mọi kiểu tìm: gõ là có kết quả ngay (tìm không dấu trên tên tệp, chữ trong ảnh OCR và mô tả ảnh
// do AI viết); bấm tìm thì nhờ Gemini hiểu câu tự nhiên thành điều kiện lọc (loại tệp, từ khóa, thời gian).
@HiltViewModel
class AiSearchViewModel @Inject constructor(
    private val repo: FirebaseRepository,
    private val gemini: GeminiService
) : ViewModel() {

    private data class Input(
        val query: String = "",
        val aiFilter: GeminiService.SearchFilter? = null,
        val isAsking: Boolean = false,
        val error: UiText? = null
    )

    private val input = MutableStateFlow(Input())

    val uiState: StateFlow<AiSearchUiState> = combine(
        loggedIn { repo.observeAllFiles() },
        loggedIn { repo.observeAllFolders() },
        input
    ) { files, folders, inp ->
        val filter = inp.aiFilter
        val results = when {
            filter != null -> applySearchFilter(files, folders, filter)
            inp.query.isBlank() -> emptyList()
            else -> instantSearch(files, folders, inp.query)
        }
        AiSearchUiState(
            query = inp.query,
            aiFilter = filter,
            conditions = filter?.let(::conditionsOf).orEmpty(),
            results = results.map { describe(it, filter?.keywords ?: listOf(inp.query), folders) },
            isAsking = inp.isAsking,
            error = inp.error
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AiSearchUiState())

    // Gõ: tìm ngay trên dữ liệu đã có (không gọi AI); bỏ bộ lọc AI cũ vì câu hỏi đã đổi.
    fun setQuery(text: String) {
        input.update { if (it.query == text) it else it.copy(query = text, aiFilter = null, error = null) }
    }

    fun askAi(query: String = input.value.query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || input.value.isAsking || repo.currentUserId() == null) return
        input.update { it.copy(query = trimmed, isAsking = true, error = null) }
        viewModelScope.launch {
            gemini.parseSearchQuery(trimmed)
                .onSuccess { filter -> input.update { it.copy(aiFilter = filter, isAsking = false) } }
                .onFailure { e -> input.update { it.copy(isAsking = false, error = UiText.error(e, "AI không hiểu được câu hỏi")) } }
        }
    }

    // Bỏ một điều kiện AI đã hiểu (chip ✕) rồi lọc lại tại chỗ, không gọi AI lần nữa.
    fun removeCondition(condition: AiCondition) {
        input.update { state ->
            val filter = state.aiFilter ?: return@update state
            state.copy(
                aiFilter = when (condition) {
                    is AiCondition.Category -> filter.copy(fileCategory = "any")
                    is AiCondition.Keyword -> filter.copy(keywords = filter.keywords - condition.value)
                    is AiCondition.Days -> filter.copy(daysAgo = null)
                }
            )
        }
    }

    private fun conditionsOf(filter: GeminiService.SearchFilter): List<AiCondition> = buildList {
        when (filter.fileCategory) {
            "image" -> add(AiCondition.Category("image", "Ảnh"))
            "pdf" -> add(AiCondition.Category("pdf", "PDF"))
            "document" -> add(AiCondition.Category("document", "Tài liệu"))
        }
        filter.keywords.forEach { add(AiCondition.Keyword(it)) }
        filter.daysAgo?.let { add(AiCondition.Days(it)) }
    }

    private fun <T> loggedIn(source: () -> Flow<List<T>>): Flow<List<T>> = flow {
        if (repo.currentUserId() == null) emit(emptyList()) else emitAll(source())
    }.catch { emit(emptyList()) }
}

// Tìm ngay khi gõ: khớp không dấu trên tên thư mục/tệp, chữ trong ảnh và mô tả ảnh.
internal fun instantSearch(files: List<CloudFile>, folders: List<Folder>, query: String): List<FileFolderItem> {
    val terms = SearchText.keywordTerms(query)
    if (terms.isEmpty()) return emptyList()
    val matchedFolders = folders.filter { SearchText.containsAllTerms(it.name, terms) }
    val matchedFiles = files
        .filter { SearchText.containsAllTerms("${it.name} ${it.extractedText} ${it.imageDescription}", terms) }
        .sortedByDescending { it.createdAt }
    return matchedFolders.map { FileFolderItem.FolderItem(it) } + matchedFiles.map { FileFolderItem.FileItem(it) }
}

// Lý do khớp + vị trí cho một kết quả, để người dùng hiểu vì sao tệp xuất hiện.
internal fun describe(item: FileFolderItem, keywords: List<String>, folders: List<Folder>): SearchResult {
    val folderNames = folders.associate { it.id to it.name }
    return when (item) {
        is FileFolderItem.FolderItem -> SearchResult(
            item,
            "Khớp tên thư mục",
            folderNames[item.folder.parentFolderId] ?: "Tệp của tôi"
        )
        is FileFolderItem.FileItem -> {
            val file = item.file
            val termSets = keywords.map(SearchText::keywordTerms).filter { it.isNotEmpty() }
            fun matches(text: String) = termSets.any { SearchText.containsAllTerms(text, it) }
            val reason = when {
                termSets.isEmpty() -> "Khớp loại tệp / thời gian"
                matches(file.name) -> "Khớp tên tệp"
                file.imageDescription.isNotBlank() && matches(file.imageDescription) ->
                    "Khớp mô tả AI: “${file.imageDescription.trim()}”"
                file.extractedText.isNotBlank() && matches(file.extractedText) ->
                    "Khớp chữ trong ảnh: “${file.extractedText.trim().take(80)}”"
                else -> "Khớp nội dung"
            }
            val date = necom.eduvn.cloudfolder.util.FormatUtils.formatDate(file.createdAt)
            SearchResult(item, reason, "${folderNames[file.folderId] ?: "Tệp của tôi"} · $date")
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
    // Từ khóa Gemini trả về có thể có dấu hoặc không (theo cách người dùng gõ): so khớp không phân biệt dấu,
    // theo từng từ ("con mèo" vẫn khớp mô tả "một chú mèo cam").
    val keywords = filter.keywords.map(SearchText::keywordTerms).filter { it.isNotEmpty() }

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
            SearchText.containsAllTerms("${file.name} ${file.extractedText} ${file.imageDescription}", kw)
        }
        val matchesDate = cutoff == null || file.createdAt >= cutoff
        matchesCategory && matchesKeyword && matchesDate
    }

    // Chỉ khớp folder theo tên khi người dùng không chỉ định rõ loại file cụ thể.
    val matchedFolders = if (filter.fileCategory == "any" && keywords.isNotEmpty()) {
        folders.filter { folder -> keywords.any { kw -> SearchText.containsAllTerms(folder.name, kw) } }
    } else {
        emptyList()
    }

    return matchedFolders.map { FileFolderItem.FolderItem(it) } + matchedFiles.map { FileFolderItem.FileItem(it) }
}

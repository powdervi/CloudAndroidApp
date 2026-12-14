package necom.eduvn.cloudfolder.ui.chat

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.data.CloudRepository
import necom.eduvn.cloudfolder.data.ai.AiService
import necom.eduvn.cloudfolder.data.remote.ChatTurn
import javax.inject.Inject

data class ChatMessage(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    val isError: Boolean = false
)

data class DocumentChatUiState(
    val fileName: String = "",
    val mimeType: String = "",
    // Bản tóm tắt AI ở đầu cuộc trò chuyện (null = chưa có; mở từ "Tóm tắt bằng AI" thì tự tạo).
    val summary: String? = null,
    val isSummarizing: Boolean = false,
    val messages: List<ChatMessage> = emptyList(),
    // Đang tải và đọc tài liệu, chưa hỏi được.
    val isPreparing: Boolean = true,
    val isAnswering: Boolean = false,
    // false khi không đọc được tài liệu (loại file không hỗ trợ, lỗi mạng...).
    val canAsk: Boolean = false
)

// Hỏi đáp AI về một file qua backend. Lịch sử chat chỉ giữ trong ViewModel (sống qua xoay màn hình,
// không lưu lên server); mỗi câu hỏi gửi kèm các lượt trước để AI hiểu ngữ cảnh.
@HiltViewModel
class DocumentChatViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repo: CloudRepository,
    private val ai: AiService
) : ViewModel() {

    private val fileId: String = savedStateHandle.get<String>("fileId").orEmpty()
    private val autoSummary: Boolean = savedStateHandle.get<Boolean>("autoSummary") ?: false

    private val _uiState = MutableStateFlow(DocumentChatUiState(fileName = savedStateHandle.get<String>("fileName").orEmpty()))
    val uiState: StateFlow<DocumentChatUiState> = _uiState.asStateFlow()

    private var nextMessageId = 0L

    var accepted = false
        private set

    fun prepare() {
        if (accepted) return
        accepted = true
        viewModelScope.launch {
            // fetchFile: file của mình (Room) hoặc file người khác chia sẻ (hỏi server).
            val file = repo.fetchFile(fileId).getOrElse { return@launch fail(it.localizedMessage ?: "Không tìm thấy file") }
            if (!ai.isSupported(file)) return@launch fail("Loại file này chưa hỗ trợ đọc nội dung bằng AI")
            val cached = file.summary.takeIf { it.isNotBlank() }
            _uiState.update {
                it.copy(
                    mimeType = file.mimeType,
                    summary = cached,
                    isPreparing = false,
                    canAsk = true,
                    isSummarizing = cached == null && autoSummary
                )
            }
            // Mở từ "Tóm tắt bằng AI" mà chưa có bản tóm tắt: server tạo mới và tự lưu vào tệp.
            if (cached == null && autoSummary) {
                ai.summarize(file.id)
                    .onSuccess { summary ->
                        _uiState.update { it.copy(summary = summary, isSummarizing = false) }
                    }
                    .onFailure { e ->
                        _uiState.update {
                            it.copy(isSummarizing = false, messages = it.messages + message(false, "Không tóm tắt được: ${e.localizedMessage}", isError = true))
                        }
                    }
            }
        }
    }

    fun ask(question: String) {
        val trimmed = question.trim()
        val state = _uiState.value
        if (trimmed.isEmpty() || !state.canAsk || state.isAnswering) return

        // Lịch sử = các lượt hỏi/đáp trước (bỏ thông báo lỗi), KHÔNG gồm câu hỏi đang gửi.
        val history = state.messages.filterNot { it.isError }.map {
            ChatTurn(if (it.fromUser) AiService.ROLE_USER else AiService.ROLE_MODEL, it.text)
        }
        _uiState.update { it.copy(isAnswering = true, messages = it.messages + message(fromUser = true, text = trimmed)) }
        viewModelScope.launch {
            val reply = ai.ask(fileId, trimmed, history).fold(
                onSuccess = { message(fromUser = false, text = it.ifBlank { "(AI không trả lời)" }) },
                onFailure = { message(fromUser = false, text = "Lỗi: ${it.localizedMessage}", isError = true) }
            )
            _uiState.update { it.copy(isAnswering = false, messages = it.messages + reply) }
        }
    }

    private fun fail(reason: String) {
        _uiState.update {
            it.copy(
                isPreparing = false,
                canAsk = false,
                messages = it.messages + message(fromUser = false, text = reason, isError = true)
            )
        }
    }

    private fun message(fromUser: Boolean, text: String, isError: Boolean = false) =
        ChatMessage(id = nextMessageId++, fromUser = fromUser, text = text, isError = isError)
}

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
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.ai.DocumentContentLoader
import necom.eduvn.cloudfolder.data.ai.GeminiService
import javax.inject.Inject

data class ChatMessage(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    val isError: Boolean = false
)

data class DocumentChatUiState(
    val fileName: String = "",
    val messages: List<ChatMessage> = emptyList(),
    // Đang tải và đọc tài liệu, chưa hỏi được.
    val isPreparing: Boolean = true,
    val isAnswering: Boolean = false,
    // false khi không đọc được tài liệu (loại file không hỗ trợ, lỗi mạng...).
    val canAsk: Boolean = false
)

// Hỏi đáp với Gemini về một file. Lịch sử chat chỉ giữ trong ViewModel (sống qua xoay màn hình,
// không lưu lên Firestore); phiên chat của Gemini tự giữ ngữ cảnh các câu hỏi trước.
@HiltViewModel
class DocumentChatViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repo: FirebaseRepository,
    private val contentLoader: DocumentContentLoader,
    private val gemini: GeminiService
) : ViewModel() {

    private val fileId: String = savedStateHandle.get<String>("fileId").orEmpty()

    private val _uiState = MutableStateFlow(DocumentChatUiState(fileName = savedStateHandle.get<String>("fileName").orEmpty()))
    val uiState: StateFlow<DocumentChatUiState> = _uiState.asStateFlow()

    private var chat: GeminiService.DocumentChat? = null
    private var nextMessageId = 0L

    init {
        prepare()
    }

    private fun prepare() {
        viewModelScope.launch {
            val file = repo.getFile(fileId).getOrElse { return@launch fail(it.localizedMessage ?: "Không tìm thấy file") }
            val source = contentLoader.load(file).getOrElse {
                return@launch fail(it.localizedMessage ?: "Không đọc được nội dung tài liệu")
            }
            chat = gemini.startDocumentChat(file.name, source)
            _uiState.update {
                it.copy(
                    isPreparing = false,
                    canAsk = true,
                    messages = it.messages + message(
                        fromUser = false,
                        text = "Mình đã đọc \"${file.name}\". Bạn muốn hỏi gì về tài liệu này?"
                    )
                )
            }
        }
    }

    fun ask(question: String) {
        val trimmed = question.trim()
        val currentChat = chat ?: return
        if (trimmed.isEmpty() || _uiState.value.isAnswering) return

        _uiState.update { it.copy(isAnswering = true, messages = it.messages + message(fromUser = true, text = trimmed)) }
        viewModelScope.launch {
            val reply = currentChat.ask(trimmed).fold(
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

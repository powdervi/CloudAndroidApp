package necom.eduvn.cloudfolder.data.ai

import com.google.ai.client.generativeai.Chat
import com.google.ai.client.generativeai.GenerativeModel
import com.google.ai.client.generativeai.type.InvalidAPIKeyException
import com.google.ai.client.generativeai.type.PromptBlockedException
import com.google.ai.client.generativeai.type.QuotaExceededException
import com.google.ai.client.generativeai.type.RequestTimeoutException
import com.google.ai.client.generativeai.type.ServerException
import com.google.ai.client.generativeai.type.content
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import necom.eduvn.cloudfolder.BuildConfig
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

// Bọc Gemini API (Google AI SDK) thành các suspend fun trả về Result, cùng phong cách
// với FirebaseRepository. Lời gọi mạng tự chạy trên Dispatchers.IO, bên gọi không cần chuyển thread.
@Singleton
class GeminiService @Inject constructor() {

    data class SearchFilter(
        val keywords: List<String>,
        val fileCategory: String,
        val daysAgo: Int?
    )

    private val model by lazy {
        GenerativeModel(
            modelName = "gemini-2.5-flash",
            apiKey = BuildConfig.GEMINI_API_KEY
        )
    }

    // Model riêng cho hỏi đáp tài liệu: system instruction buộc trả lời dựa trên tài liệu, không bịa.
    private val documentChatModel by lazy {
        GenerativeModel(
            modelName = "gemini-2.5-flash",
            apiKey = BuildConfig.GEMINI_API_KEY,
            systemInstruction = content {
                text(
                    "Bạn là trợ lý đọc tài liệu trong ứng dụng quản lý file. Chỉ trả lời dựa trên nội dung " +
                        "tài liệu người dùng đã cung cấp ở đầu cuộc trò chuyện. Nếu tài liệu không có thông tin " +
                        "để trả lời thì nói rõ là không tìm thấy trong tài liệu, không tự suy đoán. " +
                        "Trả lời bằng tiếng Việt, ngắn gọn, đi thẳng vào câu hỏi."
                )
            }
        )
    }

    private suspend inline fun <T> callGemini(crossinline block: suspend () -> T): Result<T> {
        if (BuildConfig.GEMINI_API_KEY.isBlank()) {
            return Result.failure(IllegalStateException("Chưa cấu hình GEMINI_API_KEY trong local.properties."))
        }
        return try {
            Result.success(withContext(Dispatchers.IO) { block() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(friendlyError(e))
        }
    }

    // Lỗi của SDK là câu tiếng Anh dài (kèm link, thời gian chờ...): đổi các lỗi hay gặp sang tiếng Việt.
    private fun friendlyError(e: Exception): Exception = when (e) {
        is QuotaExceededException -> IllegalStateException(
            "AI đã hết lượt dùng (giới hạn của gói Gemini miễn phí). Vui lòng thử lại sau."
        )
        is InvalidAPIKeyException -> IllegalStateException("GEMINI_API_KEY không hợp lệ.")
        is ServerException, is RequestTimeoutException -> IllegalStateException(
            "Máy chủ AI đang bận hoặc phản hồi quá lâu. Vui lòng thử lại."
        )
        is PromptBlockedException -> IllegalStateException("AI từ chối xử lý nội dung này.")
        else -> e
    }

    // Nhờ Gemini đọc câu hỏi tiếng Việt tự nhiên của người dùng và chuyển thành
    // bộ lọc có cấu trúc (keywords/loại file/khoảng thời gian) để app tự lọc dữ liệu.
    suspend fun parseSearchQuery(userQuery: String): Result<SearchFilter> = callGemini {
        val prompt = """
            Bạn là bộ phân tích truy vấn tìm kiếm file cho app quản lý file lưu trữ đám mây.
            Đọc câu hỏi của người dùng và trả lời DUY NHẤT một đối tượng JSON hợp lệ, không thêm
            chữ nào khác, không dùng markdown code block, đúng theo schema sau:
            {"keywords": string[], "fileCategory": "image"|"pdf"|"document"|"any", "daysAgo": number|null}

            - keywords: các từ khóa quan trọng để tìm trong tên file, nội dung chữ đọc được từ ảnh (OCR) hoặc mô tả nội dung ảnh (ví dụ: "bãi biển", "con mèo"). Mảng rỗng nếu không có từ khóa cụ thể.
            - fileCategory: loại file người dùng muốn tìm, "any" nếu không nói rõ.
            - daysAgo: nếu câu hỏi có nhắc mốc thời gian (ví dụ "hôm qua" ~1, "tuần trước" ~7, "tháng trước" ~30), ước lượng số ngày; null nếu không đề cập.

            Câu hỏi: "$userQuery"
        """.trimIndent()

        val response = model.generateContent(prompt)
        val raw = response.text?.trim().orEmpty()
        val cleaned = raw.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val json = JSONObject(cleaned)

        val keywords = mutableListOf<String>()
        json.optJSONArray("keywords")?.let { arr ->
            for (i in 0 until arr.length()) keywords.add(arr.getString(i))
        }
        SearchFilter(
            keywords = keywords,
            fileCategory = json.optString("fileCategory", "any"),
            daysAgo = if (json.isNull("daysAgo")) null else json.optInt("daysAgo")
        )
    }

    // Tóm tắt ngắn gọn nội dung chữ (thường lấy từ extractedText do OCR đọc được).
    suspend fun summarizeText(content: String): Result<String> = callGemini {
        val prompt = """
            Tóm tắt ngắn gọn nội dung sau bằng tiếng Việt, tối đa 3 câu, chỉ giữ lại
            thông tin quan trọng nhất, không thêm lời dẫn hay giải thích gì khác:

            $content
        """.trimIndent()
        model.generateContent(prompt).text?.trim().orEmpty()
    }

    // Tóm tắt trực tiếp file dạng chữ (PDF, .txt...) bằng cách gửi thẳng nội dung nhị phân
    // cho Gemini (model hỗ trợ đọc hiểu tài liệu đa phương thức) — không cần thư viện
    // parse PDF riêng ở phía app.
    suspend fun summarizeDocument(mimeType: String, bytes: ByteArray): Result<String> {
        if (bytes.size > MAX_DOCUMENT_BYTES) {
            return Result.failure(IllegalArgumentException("File quá lớn để tóm tắt bằng AI (giới hạn khoảng 15MB)."))
        }
        return callGemini {
            val prompt = content {
                blob(mimeType, bytes)
                text(
                    "Tóm tắt ngắn gọn nội dung tài liệu trên bằng tiếng Việt, tối đa 3 câu, " +
                        "chỉ giữ lại thông tin quan trọng nhất, không thêm lời dẫn hay giải thích gì khác."
                )
            }
            model.generateContent(prompt).text?.trim().orEmpty()
        }
    }

    // Mô tả nội dung một ảnh (Gemini Vision) để tìm kiếm được cả ảnh không có chữ.
    suspend fun describeImage(mimeType: String, bytes: ByteArray): Result<String> = callGemini {
        val prompt = content {
            blob(mimeType, bytes)
            text(
                "Mô tả ngắn gọn nội dung bức ảnh trên bằng tiếng Việt trong 1-2 câu: chủ thể chính, " +
                    "bối cảnh/địa điểm, màu sắc hoặc chi tiết nổi bật giúp tìm lại ảnh sau này. " +
                    "Chỉ trả về câu mô tả, không thêm lời dẫn."
            )
        }
        model.generateContent(prompt).text?.trim().orEmpty()
    }

    suspend fun summarize(source: DocumentSource): Result<String> = when (source) {
        is DocumentSource.Text -> summarizeText(source.text)
        is DocumentSource.Binary -> summarizeDocument(source.mimeType, source.bytes)
    }

    // Mở phiên hỏi đáp về một tài liệu. Lượt đầu tiên của cuộc trò chuyện là nội dung tài liệu,
    // SDK tự giữ lịch sử nên câu hỏi sau hiểu được ngữ cảnh câu trước.
    fun startDocumentChat(fileName: String, source: DocumentSource): DocumentChat {
        val documentTurn = content(role = "user") {
            when (source) {
                is DocumentSource.Text -> text("Nội dung tài liệu \"$fileName\":\n\n${source.text}")
                is DocumentSource.Binary -> {
                    blob(source.mimeType, source.bytes)
                    text("Đây là tài liệu \"$fileName\".")
                }
            }
        }
        val acknowledgement = content(role = "model") { text("Tôi đã đọc tài liệu. Bạn muốn hỏi gì?") }
        return DocumentChat(documentChatModel.startChat(listOf(documentTurn, acknowledgement)))
    }

    // Một cuộc hỏi đáp đang mở. Không gửi câu hỏi mới khi câu trước chưa trả lời xong (Chat của SDK
    // không cho gửi đồng thời).
    inner class DocumentChat(private val chat: Chat) {
        suspend fun ask(question: String): Result<String> = callGemini {
            chat.sendMessage(question).text?.trim().orEmpty()
        }
    }

    companion object {
        private const val MAX_DOCUMENT_BYTES = 15 * 1024 * 1024
    }
}

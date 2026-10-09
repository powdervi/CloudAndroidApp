package necom.eduvn.cloudfolder.data.ai

import com.google.ai.client.generativeai.GenerativeModel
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

    private suspend inline fun <T> callGemini(crossinline block: suspend () -> T): Result<T> {
        if (BuildConfig.GEMINI_API_KEY.isBlank()) {
            return Result.failure(IllegalStateException("Chưa cấu hình GEMINI_API_KEY trong local.properties."))
        }
        return try {
            Result.success(withContext(Dispatchers.IO) { block() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Nhờ Gemini đọc câu hỏi tiếng Việt tự nhiên của người dùng và chuyển thành
    // bộ lọc có cấu trúc (keywords/loại file/khoảng thời gian) để app tự lọc dữ liệu.
    suspend fun parseSearchQuery(userQuery: String): Result<SearchFilter> = callGemini {
        val prompt = """
            Bạn là bộ phân tích truy vấn tìm kiếm file cho app quản lý file lưu trữ đám mây.
            Đọc câu hỏi của người dùng và trả lời DUY NHẤT một đối tượng JSON hợp lệ, không thêm
            chữ nào khác, không dùng markdown code block, đúng theo schema sau:
            {"keywords": string[], "fileCategory": "image"|"pdf"|"document"|"any", "daysAgo": number|null}

            - keywords: các từ khóa quan trọng để tìm trong tên file hoặc nội dung chữ đọc được từ ảnh (OCR). Mảng rỗng nếu không có từ khóa cụ thể.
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

    companion object {
        private const val MAX_DOCUMENT_BYTES = 15 * 1024 * 1024
    }
}

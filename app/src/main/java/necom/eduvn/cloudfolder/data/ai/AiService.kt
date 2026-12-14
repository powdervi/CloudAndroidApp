package necom.eduvn.cloudfolder.data.ai

import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.remote.AiSearchReq
import necom.eduvn.cloudfolder.data.remote.ApiService
import necom.eduvn.cloudfolder.data.remote.ChatReq
import necom.eduvn.cloudfolder.data.remote.ChatTurn
import necom.eduvn.cloudfolder.data.remote.apiResult
import necom.eduvn.cloudfolder.util.WordTypes
import javax.inject.Inject
import javax.inject.Singleton

// Các tính năng AI qua backend (/ai/*). Server giữ Gemini API key, tự đọc nội dung tệp từ kho lưu trữ
// và lưu kết quả (tóm tắt, mô tả ảnh) vào tệp; app không gọi Gemini và không gửi nội dung tệp lên AI.
// Lỗi AI (hết lượt, nội dung bị chặn, tệp quá lớn...) là ApiException với thông báo tiếng Việt của server.
@Singleton
class AiService @Inject constructor(
    private val api: ApiService
) {

    data class SearchFilter(
        val keywords: List<String>,
        val fileCategory: String,
        val daysAgo: Int?
    )

    // Chuyển câu hỏi tiếng Việt tự nhiên thành bộ lọc có cấu trúc (từ khóa / loại tệp / khoảng thời gian);
    // app tự lọc dữ liệu trong Room theo bộ lọc này.
    suspend fun parseSearchQuery(userQuery: String): Result<SearchFilter> = apiResult {
        require(userQuery.length <= 4000)
        val res = api.aiSearch(AiSearchReq(userQuery))
        SearchFilter(
            keywords = res.keywords.orEmpty(),
            fileCategory = res.fileCategory ?: "any",
            daysAgo = res.daysAgo
        )
    }

    // Tóm tắt tệp (server lưu luôn vào CloudFile.summary).
    suspend fun summarize(fileId: String): Result<String> = apiResult {
        api.summarize(fileId).summary.trim()
    }

    // Hỏi đáp về một tệp. history: các lượt trước (không gồm câu hỏi hiện tại), role "user"/"model".
    suspend fun ask(fileId: String, question: String, history: List<ChatTurn>): Result<String> = apiResult {
        require(question.length <= 4000)
        val recent = history.takeLast(12).map { it.copy(text = it.text.take(4000)) }.toMutableList()
        while (recent.sumOf { it.text.length } > 24000) recent.removeAt(0)
        api.chat(fileId, ChatReq(question, recent)).answer.trim()
    }

    // Loại tệp AI đọc được (cùng thứ tự với server): chữ OCR -> mô tả ảnh -> ảnh (server sẽ mô tả)
    // -> PDF / text -> Word/RTF.
    fun isSupported(file: CloudFile): Boolean =
        file.extractedText.isNotBlank() || file.imageDescription.isNotBlank() ||
            file.mimeType.startsWith("image/") || file.mimeType == "application/pdf" ||
            file.mimeType.startsWith("text/") || WordTypes.isWordDocument(file.mimeType, file.name)

    companion object {
        const val ROLE_USER = "user"
        const val ROLE_MODEL = "model"
    }
}

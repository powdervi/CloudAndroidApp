package necom.eduvn.cloudfolder.data.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.util.DocumentTextExtractor
import javax.inject.Inject
import javax.inject.Singleton

// Nội dung tài liệu đưa cho Gemini: chữ thuần, hoặc nguyên file nhị phân (PDF/txt) để
// Gemini tự đọc hiểu (model hỗ trợ tài liệu đa phương thức).
sealed interface DocumentSource {
    data class Text(val text: String) : DocumentSource
    class Binary(val mimeType: String, val bytes: ByteArray) : DocumentSource
}

// Chọn cách lấy nội dung một file để dùng cho AI (tóm tắt, hỏi đáp). Thứ tự ưu tiên:
// chữ OCR đã đọc sẵn từ ảnh -> mô tả ảnh do AI tạo -> PDF/text gửi thẳng bytes -> Word thì trích chữ bằng Apache POI.
@Singleton
class DocumentContentLoader @Inject constructor(
    private val repo: FirebaseRepository
) {

    fun isSupported(file: CloudFile): Boolean =
        file.extractedText.isNotBlank() || file.imageDescription.isNotBlank() ||
            isBinaryDocument(file) || DocumentTextExtractor.isWordDocument(file.mimeType)

    suspend fun load(file: CloudFile): Result<DocumentSource> = when {
        file.extractedText.isNotBlank() -> Result.success(DocumentSource.Text(file.extractedText))
        // Ảnh không có chữ nhưng đã được Gemini Vision mô tả: dùng mô tả làm nội dung.
        file.imageDescription.isNotBlank() -> Result.success(DocumentSource.Text("Mô tả nội dung ảnh: ${file.imageDescription}"))
        isBinaryDocument(file) -> repo.downloadBytes(file).fold(
            onSuccess = { bytes ->
                if (bytes.size > MAX_DOCUMENT_BYTES) {
                    Result.failure(IllegalArgumentException("File quá lớn để đọc bằng AI (giới hạn khoảng 15MB)."))
                } else {
                    Result.success(DocumentSource.Binary(file.mimeType, bytes))
                }
            },
            onFailure = { Result.failure(Exception("Không tải được nội dung file")) }
        )
        DocumentTextExtractor.isWordDocument(file.mimeType) -> loadWordText(file)
        else -> Result.failure(UnsupportedOperationException("Loại file này chưa hỗ trợ đọc nội dung bằng AI"))
    }

    private suspend fun loadWordText(file: CloudFile): Result<DocumentSource> {
        val text = repo.downloadBytes(file).getOrNull()?.let { bytes ->
            withContext(Dispatchers.IO) {
                try {
                    DocumentTextExtractor.extractText(file.mimeType, bytes)
                } catch (e: Exception) {
                    null
                }
            }
        }
        return if (text.isNullOrBlank()) {
            Result.failure(Exception("Không đọc được nội dung file Word"))
        } else {
            Result.success(DocumentSource.Text(text))
        }
    }

    private fun isBinaryDocument(file: CloudFile) =
        file.mimeType == "application/pdf" || file.mimeType.startsWith("text/")

    private companion object {
        const val MAX_DOCUMENT_BYTES = 15 * 1024 * 1024
    }
}

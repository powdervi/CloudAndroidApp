package necom.eduvn.cloudfolder.util

import org.apache.poi.hwpf.extractor.WordExtractor
import org.apache.poi.xwpf.extractor.XWPFWordExtractor
import org.apache.poi.xwpf.usermodel.XWPFDocument
import java.io.ByteArrayInputStream

// Trích xuất chữ thô từ file Word (.doc/.docx) bằng Apache POI, để đưa vào Gemini
// tóm tắt như văn bản thường (Gemini không đọc trực tiếp định dạng Word).
object DocumentTextExtractor {
    private const val MIME_DOC = "application/msword"
    private const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    fun isWordDocument(mimeType: String): Boolean = mimeType == MIME_DOC || mimeType == MIME_DOCX

    fun extractText(mimeType: String, bytes: ByteArray): String {
        return when (mimeType) {
            MIME_DOC -> WordExtractor(ByteArrayInputStream(bytes)).use { it.text }
            MIME_DOCX -> XWPFWordExtractor(XWPFDocument(ByteArrayInputStream(bytes))).use { it.text }
            else -> throw IllegalArgumentException("Unsupported Word mimeType: $mimeType")
        }
    }
}

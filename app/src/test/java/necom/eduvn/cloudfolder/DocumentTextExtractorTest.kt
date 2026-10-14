package necom.eduvn.cloudfolder

import necom.eduvn.cloudfolder.util.DocumentTextExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Trích chữ từ file Word. Các file mẫu trong test/resources/word được tạo bằng Microsoft Word, cùng một nội dung,
// lưu ở các định dạng hay gặp ngoài thực tế dưới đuôi ".doc": Word 97-2003 thật, .docx bị đổi đuôi, RTF, HTML.
class DocumentTextExtractorTest {

    private fun bytes(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("word/$name")!!.use { it.readBytes() }

    private fun assertMeetingText(text: String) {
        assertTrue(text, text.contains("BIÊN BẢN HỌP NHÓM"))
        assertTrue(text, text.contains("phòng A203"))
        assertTrue(text, text.contains("30/10/2026"))
        assertFalse("không lẫn mã định dạng: $text", text.contains("\\rtf") || text.contains("<") || text.contains("fonttbl"))
    }

    @Test
    fun detectsFormatByContentNotExtension() {
        assertEquals(DocumentTextExtractor.Format.OLE2, DocumentTextExtractor.detect(bytes("word97.doc")))
        assertEquals(DocumentTextExtractor.Format.OOXML, DocumentTextExtractor.detect(bytes("docx_as.doc")))
        assertEquals(DocumentTextExtractor.Format.RTF, DocumentTextExtractor.detect(bytes("rtf_as.doc")))
        assertEquals(DocumentTextExtractor.Format.HTML, DocumentTextExtractor.detect(bytes("html_as.doc")))
        assertEquals(DocumentTextExtractor.Format.UNKNOWN, DocumentTextExtractor.detect(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun extractsWord97() = assertMeetingText(DocumentTextExtractor.extractText(bytes("word97.doc")))

    @Test
    fun extractsDocx() = assertMeetingText(DocumentTextExtractor.extractText(bytes("real.docx")))

    @Test
    fun extractsDocxRenamedToDoc() = assertMeetingText(DocumentTextExtractor.extractText(bytes("docx_as.doc")))

    @Test
    fun extractsRtfSavedAsDoc() = assertMeetingText(DocumentTextExtractor.extractText(bytes("rtf_as.doc")))

    @Test
    fun extractsHtmlSavedAsDoc() = assertMeetingText(DocumentTextExtractor.extractText(bytes("html_as.doc")))

    @Test
    fun wordDetectionFallsBackToFileExtension() {
        assertTrue(DocumentTextExtractor.isWordDocument("application/octet-stream", "Bao_cao.DOC"))
        assertTrue(DocumentTextExtractor.isWordDocument("application/msword"))
        assertFalse(DocumentTextExtractor.isWordDocument("application/pdf", "a.pdf"))
    }
}

package necom.eduvn.cloudfolder.util

object WordTypes {
    private const val MIME_DOC = "application/msword"
    private const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    // Theo MIME, hoặc theo đuôi tên khi MIME không rõ (một số máy trả application/octet-stream cho .doc).
    fun isWordDocument(mimeType: String, fileName: String = ""): Boolean =
        mimeType == MIME_DOC || mimeType == MIME_DOCX || mimeType == "application/rtf" || mimeType == "text/rtf" ||
            fileName.substringAfterLast('.', "").lowercase() in setOf("doc", "docx", "rtf")
}

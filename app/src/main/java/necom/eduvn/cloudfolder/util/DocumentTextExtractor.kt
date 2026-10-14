package necom.eduvn.cloudfolder.util

import org.apache.poi.hwpf.extractor.Word6Extractor
import org.apache.poi.hwpf.extractor.WordExtractor
import org.apache.poi.xwpf.extractor.XWPFWordExtractor
import org.apache.poi.xwpf.usermodel.XWPFDocument
import java.io.ByteArrayInputStream

// Trích xuất chữ thô từ file Word (.doc/.docx) bằng Apache POI, để đưa vào Gemini
// tóm tắt như văn bản thường (Gemini không đọc trực tiếp định dạng Word).
// Nhận dạng định dạng theo NỘI DUNG chứ không theo đuôi/MIME: nhiều file ".doc" ngoài thực tế là .docx
// bị đổi đuôi, RTF hoặc HTML (Word "lưu dưới dạng", file tải từ web), đọc theo đuôi sẽ lỗi.
object DocumentTextExtractor {
    private const val MIME_DOC = "application/msword"
    private const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    // Theo MIME, hoặc theo đuôi tên khi MIME không rõ (một số máy trả application/octet-stream cho .doc).
    fun isWordDocument(mimeType: String, fileName: String = ""): Boolean =
        mimeType == MIME_DOC || mimeType == MIME_DOCX || mimeType == "application/rtf" || mimeType == "text/rtf" ||
            fileName.substringAfterLast('.', "").lowercase() in setOf("doc", "docx", "rtf")

    fun extractText(bytes: ByteArray): String = when (detect(bytes)) {
        Format.OOXML -> XWPFWordExtractor(XWPFDocument(ByteArrayInputStream(bytes))).use { it.text }
        Format.OLE2 -> extractOle2(bytes)
        Format.RTF -> rtfToText(String(bytes, Charsets.ISO_8859_1))
        Format.HTML -> htmlToText(decodeHtml(bytes))
        Format.UNKNOWN -> throw IllegalArgumentException("Không nhận dạng được định dạng tệp Word")
    }

    internal enum class Format { OOXML, OLE2, RTF, HTML, UNKNOWN }

    internal fun detect(bytes: ByteArray): Format {
        fun startsWith(vararg sig: Int) = bytes.size >= sig.size && sig.indices.all { bytes[it] == sig[it].toByte() }
        if (startsWith(0x50, 0x4B, 0x03, 0x04)) return Format.OOXML                                   // ZIP (.docx)
        if (startsWith(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)) return Format.OLE2            // Word 97-2003
        val head = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1).trimStart('﻿', 'ï', '»', '¿', ' ', '\r', '\n', '\t')
        if (head.startsWith("{\\rtf")) return Format.RTF
        val lower = head.lowercase()
        if (lower.startsWith("<") && ("<html" in lower || "<!doctype" in lower || "<?xml" in lower) ||
            lower.startsWith("mime-version")
        ) return Format.HTML
        return Format.UNKNOWN
    }

    // Word 97-2003; tệp cũ hơn (Word 6/95) dùng bộ đọc riêng.
    private fun extractOle2(bytes: ByteArray): String = try {
        WordExtractor(ByteArrayInputStream(bytes)).use { it.text }
    } catch (e: Exception) {
        try {
            Word6Extractor(ByteArrayInputStream(bytes)).use { it.text }
        } catch (_: Exception) {
            throw e
        }
    }

    // RTF -> chữ: bỏ nhóm ẩn (font, màu, style, ảnh...), đổi \par thành xuống dòng, giải mã \'hh và \uN.
    internal fun rtfToText(rtf: String): String {
        val out = StringBuilder()
        val skipDepth = ArrayDeque<Boolean>()
        var skipping = false
        var ucSkip = 1          // số ký tự thay thế sau \uN cần bỏ qua
        var pendingSkip = 0
        var i = 0
        while (i < rtf.length) {
            val c = rtf[i]
            when {
                c == '{' -> { skipDepth.addLast(skipping); i++ }
                c == '}' -> { skipping = skipDepth.removeLastOrNull() ?: false; i++ }
                c == '\\' && i + 1 < rtf.length -> {
                    val next = rtf[i + 1]
                    when {
                        next == '\'' && i + 3 < rtf.length -> {
                            if (pendingSkip > 0) pendingSkip-- else if (!skipping) {
                                rtf.substring(i + 2, i + 4).toIntOrNull(16)?.let { out.append(cp1252(it)) }
                            }
                            i += 4
                        }
                        next == '*' -> { skipping = true; i += 2 }
                        next == '\\' || next == '{' || next == '}' -> { if (!skipping) out.append(next); i += 2 }
                        next.isLetter() -> {
                            var j = i + 1
                            while (j < rtf.length && rtf[j].isLetter()) j++
                            val word = rtf.substring(i + 1, j)
                            var k = j
                            if (k < rtf.length && (rtf[k] == '-' || rtf[k].isDigit())) {
                                k++
                                while (k < rtf.length && rtf[k].isDigit()) k++
                            }
                            val param = rtf.substring(j, k).toIntOrNull()
                            if (k < rtf.length && rtf[k] == ' ') k++
                            when (word) {
                                "fonttbl", "colortbl", "stylesheet", "info", "pict", "header", "footer",
                                "headerl", "headerr", "footerl", "footerr", "listtable", "listoverridetable",
                                "rsidtbl", "generator", "xmlnstbl", "themedata", "colorschememapping",
                                "datastore", "latentstyles", "fldinst" -> skipping = true
                                "par", "line", "sect", "page", "row" -> if (!skipping) out.append('\n')
                                "tab", "cell" -> if (!skipping) out.append('\t')
                                "uc" -> ucSkip = param ?: 1
                                "u" -> if (param != null) {
                                    if (!skipping) out.append((if (param < 0) param + 65536 else param).toChar())
                                    pendingSkip = ucSkip
                                }
                            }
                            i = k
                        }
                        else -> i += 2
                    }
                }
                c == '\r' || c == '\n' -> i++
                else -> {
                    if (pendingSkip > 0) pendingSkip-- else if (!skipping) out.append(c)
                    i++
                }
            }
        }
        return out.toString().lines().joinToString("\n") { it.trimEnd() }.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    // Ký tự 0x80–0x9F của Windows-1252 khác ISO-8859-1 (dấu nháy cong, gạch ngang...).
    private fun cp1252(code: Int): Char =
        String(byteArrayOf(code.toByte()), charset("windows-1252")).firstOrNull() ?: code.toChar()

    // Đọc HTML theo charset khai báo trong thẻ meta (Word hay lưu windows-1252), mặc định UTF-8.
    private fun decodeHtml(bytes: ByteArray): String {
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        val declared = Regex("(?i)charset=[\"']?([a-z0-9_-]+)").find(head)?.groupValues?.get(1)
        val charset = declared?.let { runCatching { charset(it) }.getOrNull() } ?: Charsets.UTF_8
        return String(bytes, charset)
    }

    // HTML (Word "Lưu dưới dạng trang web" đặt đuôi .doc) -> chữ: bỏ style/script/thẻ, giải mã thực thể cơ bản.
    internal fun htmlToText(html: String): String = html
        .replace(Regex("(?is)<(style|script|head|xml)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</h[1-6]>|</li>|</tr>"), "\n")
        .replace(Regex("(?s)<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")
        .replace(Regex("(?i)&#(x?)([0-9a-f]+);")) { m ->
            m.groupValues[2].toIntOrNull(if (m.groupValues[1].isEmpty()) 10 else 16)
                ?.let { String(Character.toChars(it)) } ?: ""
        }
        .lines().joinToString("\n") { it.replace(Regex("[ \\t]+"), " ").trim() }
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
}

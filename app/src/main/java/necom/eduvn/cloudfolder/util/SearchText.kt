package necom.eduvn.cloudfolder.util

import java.text.Normalizer

// So khớp chữ khi tìm kiếm, không phân biệt hoa thường và dấu tiếng Việt: người dùng hay gõ
// không dấu ("mat troi") trong khi dữ liệu có dấu ("mặt trời"), và ngược lại.
object SearchText {
    private val combiningMarks = Regex("\\p{Mn}+")
    private val whitespace = Regex("\\s+")

    // Loại từ/lượng từ tiếng Việt (đã bỏ dấu): "con mèo" và "chú mèo" là cùng một thứ, nên khi
    // so từ khóa theo từng từ thì bỏ qua các từ này.
    private val fillerWords = setOf("con", "chu", "cai", "chiec", "buc", "tam", "qua", "mot", "nhung", "cac")

    fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
            .replace(combiningMarks, "")
            .replace('đ', 'd')

    // needle nên đã được normalize sẵn khi so với nhiều haystack.
    fun containsNormalized(haystack: String, normalizedNeedle: String): Boolean =
        normalizedNeedle.isEmpty() || normalize(haystack).contains(normalizedNeedle)

    // Tách từ khóa thành các từ có nghĩa (đã normalize, bỏ loại từ). Nếu chỉ toàn loại từ thì giữ nguyên.
    fun keywordTerms(keyword: String): List<String> {
        val words = normalize(keyword).split(whitespace).filter { it.isNotBlank() }
        return words.filter { it !in fillerWords }.ifEmpty { words }
    }

    // Đúng khi mọi từ của từ khóa đều xuất hiện trong văn bản (không cần liền nhau, đúng thứ tự).
    fun containsAllTerms(haystack: String, terms: List<String>): Boolean {
        val normalized = normalize(haystack)
        return terms.all { normalized.contains(it) }
    }
}

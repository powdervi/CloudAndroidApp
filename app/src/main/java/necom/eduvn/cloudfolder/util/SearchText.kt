package necom.eduvn.cloudfolder.util

import java.text.Normalizer

// So khớp chữ khi tìm kiếm, không phân biệt hoa thường và dấu tiếng Việt: người dùng hay gõ
// không dấu ("mat troi") trong khi dữ liệu có dấu ("mặt trời"), và ngược lại.
object SearchText {
    private val combiningMarks = Regex("\\p{Mn}+")

    fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
            .replace(combiningMarks, "")
            .replace('đ', 'd')

    // needle nên đã được normalize sẵn khi so với nhiều haystack.
    fun containsNormalized(haystack: String, normalizedNeedle: String): Boolean =
        normalizedNeedle.isEmpty() || normalize(haystack).contains(normalizedNeedle)
}

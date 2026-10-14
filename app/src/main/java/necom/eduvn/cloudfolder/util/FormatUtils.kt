package necom.eduvn.cloudfolder.util

import android.webkit.MimeTypeMap
import java.text.DateFormat
import java.util.Date
import java.util.Locale

object FormatUtils {
    fun formatDate(timeMillis: Long): String {
        if (timeMillis == 0L) return "--"
        val date = Date(timeMillis)
        val calendar = java.util.Calendar.getInstance()
        calendar.time = date
        val day = calendar.get(java.util.Calendar.DAY_OF_MONTH)
        val month = calendar.get(java.util.Calendar.MONTH) + 1
        return String.format(Locale.getDefault(), "%d/%d", day, month)
    }

    // Ngày đầy đủ: 13/10/2026.
    fun formatFullDate(timeMillis: Long): String {
        if (timeMillis == 0L) return "--"
        return java.text.SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(timeMillis))
    }

    // Ngày giờ: 13/10/2026, 08:14.
    fun formatDateTime(timeMillis: Long): String {
        if (timeMillis == 0L) return "--"
        return java.text.SimpleDateFormat("dd/MM/yyyy, HH:mm", Locale.getDefault()).format(Date(timeMillis))
    }

    // Ngày tương đối cho mục "Gần đây": Hôm nay, Hôm qua, hoặc 13/10.
    fun formatRelativeDay(timeMillis: Long, now: Long = System.currentTimeMillis()): String {
        if (timeMillis == 0L) return "--"
        val day = 24L * 60 * 60 * 1000
        val tz = java.util.TimeZone.getDefault()
        val dayIndex = { t: Long -> (t + tz.getOffset(t)) / day }
        return when (dayIndex(now) - dayIndex(timeMillis)) {
            0L -> "Hôm nay"
            1L -> "Hôm qua"
            else -> formatDate(timeMillis)
        }
    }

    // Dung lượng gọn cho tiêu đề: 234 KB, 2,4 MB (một chữ số thập phân, bỏ ",0").
    fun shortSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var size = bytes.toDouble()
        var unitIndex = 0
        while (size >= 1024 && unitIndex < units.lastIndex) {
            size /= 1024
            unitIndex++
        }
        val text = if (size >= 100 || unitIndex == 0) String.format(Locale.getDefault(), "%.0f", size)
        else String.format(Locale.getDefault(), "%.1f", size).removeSuffix(".0").removeSuffix(",0")
        return "$text ${units[unitIndex]}".replace(".", ",")
    }

    fun readableSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var size = bytes.toDouble()
        var unitIndex = 0
        while (size >= 1024 && unitIndex < units.lastIndex) {
            size /= 1024
            unitIndex++
        }
        // Format với dấu phẩy như trong hình: 1,87 KB
        return String.format(Locale.getDefault(), "%.2f %s", size, units[unitIndex]).replace(".", ",")
    }

    fun iconLabel(name: String, mimeType: String?): String {
        val lowered = name.lowercase(Locale.getDefault())
        return when {
            lowered.endsWith(".pdf") || mimeType?.contains("pdf") == true -> "PDF"
            lowered.endsWith(".doc") || lowered.endsWith(".docx") || mimeType?.contains("word") == true -> "DOC"
            lowered.endsWith(".zip") || lowered.endsWith(".rar") -> "ZIP"
            mimeType?.startsWith("video/") == true -> "VID"
            mimeType?.startsWith("image/") == true -> "IMG"
            else -> MimeTypeMap.getFileExtensionFromUrl(name).uppercase(Locale.getDefault()).takeIf { it.isNotEmpty() }
                ?: "FILE"
        }
    }

    fun isImageOrVideo(mimeType: String?): Boolean {
        if (mimeType.isNullOrEmpty()) return false
        return mimeType.startsWith("image/") || mimeType.startsWith("video/")
    }
}


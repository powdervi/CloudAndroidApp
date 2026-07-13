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


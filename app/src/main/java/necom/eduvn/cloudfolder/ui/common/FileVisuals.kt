package necom.eduvn.cloudfolder.ui.common

import android.content.res.ColorStateList
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import coil.load
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.model.CloudFile
import java.util.Locale

// Nhận diện loại tệp theo thiết kế "Trang nhất": ô vuông màu theo loại + chữ viết tắt (PDF, MP4, XLS...).
// Dùng chung cho mọi danh sách, thẻ lưới, trang chi tiết, chat và biểu đồ thống kê.
object FileVisuals {

    enum class Kind(val label: String, @ColorRes val color: Int, @ColorRes val onColor: Int) {
        IMAGE("Hình ảnh", R.color.type_image, R.color.type_on),
        VIDEO("Video", R.color.type_video, R.color.type_video_on),
        PDF("PDF", R.color.type_pdf, R.color.type_on),
        DOCUMENT("Tài liệu", R.color.type_doc, R.color.type_on),
        SHEET("Bảng tính", R.color.type_sheet, R.color.type_on),
        TEXT("Văn bản", R.color.type_text, R.color.type_on),
        ARCHIVE("Nén", R.color.type_archive, R.color.type_on),
        OTHER("Khác", R.color.type_other, R.color.type_on)
    }

    fun kindOf(name: String, mimeType: String?): Kind {
        val mime = mimeType.orEmpty()
        val ext = extensionOf(name)
        return when {
            mime.startsWith("image/") -> Kind.IMAGE
            mime.startsWith("video/") -> Kind.VIDEO
            mime.contains("pdf") || ext == "pdf" -> Kind.PDF
            mime.contains("sheet") || mime.contains("excel") || ext in setOf("xls", "xlsx", "csv") -> Kind.SHEET
            mime.contains("word") || mime.contains("presentation") || ext in setOf("doc", "docx", "ppt", "pptx", "rtf") -> Kind.DOCUMENT
            mime.startsWith("text/") || ext in setOf("txt", "md") -> Kind.TEXT
            mime.contains("zip") || mime.contains("compressed") || ext in setOf("zip", "rar", "7z") -> Kind.ARCHIVE
            else -> Kind.OTHER
        }
    }

    // Chữ trên ô loại tệp: phần mở rộng viết hoa (tối đa 4 ký tự), hoặc nhãn mặc định theo loại.
    fun abbreviation(name: String, mimeType: String?): String {
        val ext = extensionOf(name).uppercase(Locale.ROOT)
        return when (kindOf(name, mimeType)) {
            Kind.SHEET -> "XLS"
            Kind.DOCUMENT -> if (ext.startsWith("PPT")) "PPT" else "DOC"
            Kind.VIDEO -> ext.takeIf { it.isNotEmpty() && it.length <= 4 } ?: "VID"
            else -> ext.takeIf { it.isNotEmpty() && it.length <= 4 } ?: "FILE"
        }
    }

    // Dòng mô tả loại ở trang chi tiết: "Ảnh JPG", "Tài liệu PDF", "Video MP4"...
    fun kindLabel(file: CloudFile): String {
        val abbr = abbreviation(file.name, file.mimeType)
        return when (kindOf(file.name, file.mimeType)) {
            Kind.IMAGE -> "Ảnh $abbr"
            Kind.VIDEO -> "Video $abbr"
            Kind.PDF -> "Tài liệu PDF"
            Kind.DOCUMENT -> "Tài liệu $abbr"
            Kind.SHEET -> "Bảng tính $abbr"
            Kind.TEXT -> "Văn bản $abbr"
            Kind.ARCHIVE -> "Tệp nén $abbr"
            Kind.OTHER -> "Tệp $abbr"
        }
    }

    fun isImage(file: CloudFile) = file.mimeType.startsWith("image/") && file.downloadUrl.isNotEmpty()

    // Ô loại tệp: nền màu loại, chữ viết tắt.
    fun bindTile(tile: TextView, name: String, mimeType: String?) {
        val kind = kindOf(name, mimeType)
        tile.text = abbreviation(name, mimeType)
        tile.backgroundTintList = ContextCompat.getColorStateList(tile.context, kind.color)
        tile.setTextColor(ContextCompat.getColor(tile.context, kind.onColor))
    }

    // Ảnh: hiện thumbnail (lỗi tải thì quay về ô loại tệp). Loại khác: chỉ hiện ô loại tệp.
    fun bindPreview(thumbnail: ImageView, tile: TextView, file: CloudFile) {
        bindTile(tile, file.name, file.mimeType)
        if (!isImage(file)) {
            thumbnail.visibility = View.GONE
            tile.visibility = View.VISIBLE
            return
        }
        thumbnail.visibility = View.VISIBLE
        tile.visibility = View.INVISIBLE
        thumbnail.load(file.downloadUrl) {
            crossfade(true)
            listener(onError = { _, _ ->
                thumbnail.visibility = View.GONE
                tile.visibility = View.VISIBLE
            })
        }
    }

    fun tint(view: View, @ColorRes color: Int) {
        view.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(view.context, color))
    }

    private fun extensionOf(name: String): String =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT)
}

package necom.eduvn.cloudfolder.ui.common

import android.content.res.ColorStateList
import android.view.View
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import coil.load
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.databinding.ItemFileBinding
import necom.eduvn.cloudfolder.util.FormatUtils
import java.util.Locale

// Icon + màu theo loại file, dùng chung cho danh sách chính, thùng rác, tìm kiếm AI và màn chia sẻ.
object FileVisuals {

    data class TypeStyle(
        @DrawableRes val icon: Int,
        @ColorRes val container: Int,
        @ColorRes val onContainer: Int
    )

    fun styleFor(name: String, mimeType: String?): TypeStyle {
        val mime = mimeType.orEmpty()
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            mime.contains("pdf") || ext == "pdf" ->
                TypeStyle(R.drawable.ic_pdf, R.color.type_pdf_container, R.color.type_pdf_on)
            mime.startsWith("image/") ->
                TypeStyle(R.drawable.ic_image, R.color.type_image_container, R.color.type_image_on)
            mime.startsWith("video/") ->
                TypeStyle(R.drawable.ic_video, R.color.type_media_container, R.color.type_media_on)
            mime.startsWith("audio/") ->
                TypeStyle(R.drawable.ic_audio, R.color.type_media_container, R.color.type_media_on)
            mime.contains("sheet") || mime.contains("excel") || ext in setOf("xls", "xlsx", "csv") ->
                TypeStyle(R.drawable.ic_sheet, R.color.type_sheet_container, R.color.type_sheet_on)
            mime.contains("presentation") || mime.contains("powerpoint") || ext in setOf("ppt", "pptx") ->
                TypeStyle(R.drawable.ic_slides, R.color.type_slide_container, R.color.type_slide_on)
            mime.contains("word") || mime.startsWith("text/") || ext in setOf("doc", "docx", "txt", "md", "rtf") ->
                TypeStyle(R.drawable.ic_document, R.color.type_doc_container, R.color.type_doc_on)
            mime.contains("zip") || mime.contains("compressed") || ext in setOf("zip", "rar", "7z") ->
                TypeStyle(R.drawable.ic_archive, R.color.type_archive_container, R.color.type_archive_on)
            else -> TypeStyle(R.drawable.ic_file_other, R.color.type_other_container, R.color.type_other_on)
        }
    }

    // Ảnh/video: thumbnail bo góc (lỗi tải thì quay về icon). Loại khác: icon trên ô màu.
    fun bindFileIcon(binding: ItemFileBinding, file: CloudFile) {
        val context = binding.root.context
        val style = styleFor(file.name, file.mimeType)
        binding.layoutIcon.setImageResource(style.icon)
        binding.layoutIcon.backgroundTintList = ContextCompat.getColorStateList(context, style.container)
        ImageViewCompat.setImageTintList(binding.layoutIcon, ContextCompat.getColorStateList(context, style.onContainer))
        binding.layoutIcon.contentDescription = FormatUtils.iconLabel(file.name, file.mimeType)

        val showThumbnail = FormatUtils.isImageOrVideo(file.mimeType) && file.downloadUrl.isNotEmpty()
        binding.imgThumbnail.visibility = if (showThumbnail) View.VISIBLE else View.GONE
        binding.layoutIcon.visibility = if (showThumbnail) View.INVISIBLE else View.VISIBLE
        if (showThumbnail) {
            binding.imgThumbnail.load(file.downloadUrl) {
                crossfade(true)
                listener(onError = { _, _ ->
                    binding.imgThumbnail.visibility = View.GONE
                    binding.layoutIcon.visibility = View.VISIBLE
                })
            }
        }
    }

    // Nhãn tròn (ví dụ số ngày còn lại trong thùng rác): nền + màu chữ lấy từ theme.
    fun tintBadge(badge: android.widget.TextView, containerAttr: Int, onContainerAttr: Int) {
        val container = com.google.android.material.color.MaterialColors.getColor(badge, containerAttr)
        val onContainer = com.google.android.material.color.MaterialColors.getColor(badge, onContainerAttr)
        badge.backgroundTintList = ColorStateList.valueOf(container)
        badge.setTextColor(onContainer)
    }
}

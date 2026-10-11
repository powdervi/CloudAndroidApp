package necom.eduvn.cloudfolder.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

// Thu nhỏ ảnh trước khi gửi cho AI: ảnh chụp điện thoại thường vài MB, còn để mô tả nội dung
// thì cạnh dài ~1024px là đủ, gửi nhanh hơn và rẻ hơn nhiều.
object ImageCompressor {
    const val MAX_EDGE = 1024
    private const val JPEG_QUALITY = 85

    // Trả về ảnh JPEG đã thu nhỏ, hoặc null nếu không đọc/giải mã được ảnh.
    fun toJpeg(context: Context, uri: Uri, maxEdge: Int = MAX_EDGE): ByteArray? {
        val resolver = context.contentResolver

        // Lần 1: chỉ đọc kích thước, chưa giải mã điểm ảnh.
        // (decodeStream luôn trả null khi inJustDecodeBounds, nên chỉ kiểm tra null cho việc mở stream.)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val stream = resolver.openInputStream(uri) ?: return null
        stream.use { BitmapFactory.decodeStream(it, null, bounds) }
        val longestEdge = maxOf(bounds.outWidth, bounds.outHeight)
        if (longestEdge <= 0) return null

        // Lần 2: giải mã với hệ số thu nhỏ lũy thừa của 2, tránh nạp nguyên ảnh lớn vào bộ nhớ.
        var sampleSize = 1
        while (longestEdge / (sampleSize * 2) >= maxEdge) sampleSize *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sampleSize })
        } ?: return null

        // Thu nhỏ nốt phần còn dư để cạnh dài đúng bằng maxEdge.
        val scale = maxEdge.toFloat() / maxOf(decoded.width, decoded.height)
        val bitmap = if (scale < 1f) {
            val width = (decoded.width * scale).roundToInt()
            val height = (decoded.height * scale).roundToInt()
            Bitmap.createScaledBitmap(decoded, width, height, true)
                .also { decoded.recycle() }
        } else {
            decoded
        }
        return ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
            bitmap.recycle()
            output.toByteArray()
        }
    }
}

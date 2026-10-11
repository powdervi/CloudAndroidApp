package necom.eduvn.cloudfolder

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import necom.eduvn.cloudfolder.data.ai.GeminiService
import necom.eduvn.cloudfolder.util.ImageCompressor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

// Kiểm tra hai bước UploadWorker dùng để mô tả ảnh: thu nhỏ ảnh rồi gửi Gemini Vision.
// Dùng ảnh tự vẽ nên không cần Firebase Storage.
@RunWith(AndroidJUnit4::class)
class ImageDescriptionTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    // Ảnh 3000x2000 (cỡ ảnh chụp điện thoại): bầu trời xanh, mặt trời vàng, ngôi nhà đỏ, bãi cỏ xanh lá.
    private fun drawSceneToFile(): Uri {
        val bitmap = Bitmap.createBitmap(3000, 2000, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(Color.rgb(120, 190, 255))
        paint.color = Color.rgb(60, 170, 60)
        canvas.drawRect(0f, 1400f, 3000f, 2000f, paint)
        paint.color = Color.YELLOW
        canvas.drawCircle(2500f, 400f, 220f, paint)
        paint.color = Color.rgb(200, 30, 30)
        canvas.drawRect(1000f, 900f, 1800f, 1500f, paint)
        paint.color = Color.rgb(110, 60, 20)
        canvas.drawPath(android.graphics.Path().apply {
            moveTo(900f, 900f); lineTo(1400f, 500f); lineTo(1900f, 900f); close()
        }, paint)

        val file = File(context.cacheDir, "test_scene.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return Uri.fromFile(file)
    }

    @Test
    fun compressor_shrinksLargePhotoToMaxEdge() {
        val jpeg = ImageCompressor.toJpeg(context, drawSceneToFile())
        assertNotNull("Phải đọc được ảnh", jpeg)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg!!.size, bounds)
        assertEquals("Cạnh dài phải đúng bằng MAX_EDGE", ImageCompressor.MAX_EDGE, maxOf(bounds.outWidth, bounds.outHeight))
        assertEquals("Giữ đúng tỉ lệ 3:2", 683, bounds.outHeight)
        assertTrue("JPEG thu nhỏ phải nhỏ hơn 500KB, thực tế ${jpeg.size}B", jpeg.size < 500_000)
    }

    @Test
    fun gemini_describesImageInVietnamese() = runBlocking {
        assumeTrue("Cần GEMINI_API_KEY trong local.properties", BuildConfig.GEMINI_API_KEY.isNotBlank())
        val jpeg = ImageCompressor.toJpeg(context, drawSceneToFile())!!

        val result = GeminiService().describeImage("image/jpeg", jpeg)

        assertTrue("Gọi Gemini lỗi: ${result.exceptionOrNull()}", result.isSuccess)
        val description = result.getOrThrow()
        Log.i("ImageDescriptionTest", "Mô tả: $description")
        assertFalse("Mô tả không được rỗng", description.isBlank())
    }
}

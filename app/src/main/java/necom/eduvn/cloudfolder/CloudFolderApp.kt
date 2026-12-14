package necom.eduvn.cloudfolder

import android.app.Application
import necom.eduvn.cloudfolder.data.prefs.AppPrefs
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil.ImageLoader
import coil.ImageLoaderFactory
import dagger.hilt.android.HiltAndroidApp
import okhttp3.OkHttpClient
import javax.inject.Inject

// Điểm khởi tạo của Hilt: sinh ra container chứa các dependency dùng chung toàn app.
// Đồng thời cấu hình WorkManager dùng HiltWorkerFactory để Worker (UploadWorker) được inject dependency,
// và Coil dùng chung OkHttpClient của app để ảnh preview (cần JWT) tải được từ backend.
@HiltAndroidApp
class CloudFolderApp : Application(), Configuration.Provider, ImageLoaderFactory {

    @Inject lateinit var workerFactory: HiltWorkerFactory

    @Inject lateinit var appPrefs: AppPrefs

    @Inject lateinit var okHttpClient: OkHttpClient

    override fun onCreate() {
        super.onCreate()
        // Chế độ sáng/tối người dùng chọn ở tab Tôi (mặc định theo hệ thống).
        appPrefs.applyTheme()
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .diskCachePolicy(coil.request.CachePolicy.DISABLED)
            .memoryCachePolicy(coil.request.CachePolicy.DISABLED)
            .okHttpClient(okHttpClient)
            .build()
}

package necom.eduvn.cloudfolder

import android.app.Application
import com.google.android.material.color.DynamicColors
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

// Điểm khởi tạo của Hilt: sinh ra container chứa các dependency dùng chung toàn app.
// Đồng thời cấu hình WorkManager dùng HiltWorkerFactory để Worker (UploadWorker) được inject dependency.
@HiltAndroidApp
class CloudFolderApp : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory

    override fun onCreate() {
        super.onCreate()
        // Material You: trên Android 12+ lấy bảng màu theo hình nền của người dùng; máy cũ hơn dùng màu trong colors.xml.
        DynamicColors.applyToActivitiesIfAvailable(this)
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
}

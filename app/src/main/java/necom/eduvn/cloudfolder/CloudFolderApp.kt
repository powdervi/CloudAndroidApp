package necom.eduvn.cloudfolder

import android.app.Application
import necom.eduvn.cloudfolder.data.prefs.AppPrefs
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

// Điểm khởi tạo của Hilt: sinh ra container chứa các dependency dùng chung toàn app.
// Đồng thời cấu hình WorkManager dùng HiltWorkerFactory để Worker (UploadWorker) được inject dependency.
@HiltAndroidApp
class CloudFolderApp : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory

    @Inject lateinit var appPrefs: AppPrefs

    override fun onCreate() {
        super.onCreate()
        // Chế độ sáng/tối người dùng chọn ở tab Tôi (mặc định theo hệ thống).
        appPrefs.applyTheme()
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
}

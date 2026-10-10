package necom.eduvn.cloudfolder

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

// Điểm khởi tạo của Hilt: sinh ra container chứa các dependency dùng chung toàn app.
// Đồng thời cấu hình WorkManager dùng HiltWorkerFactory để Worker (UploadWorker) được inject dependency.
@HiltAndroidApp
class CloudFolderApp : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
}

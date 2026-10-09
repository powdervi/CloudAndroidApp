package necom.eduvn.cloudfolder

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

// Điểm khởi tạo của Hilt: sinh ra container chứa các dependency dùng chung toàn app.
@HiltAndroidApp
class CloudFolderApp : Application()

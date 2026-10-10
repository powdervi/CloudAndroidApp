package necom.eduvn.cloudfolder.data.upload

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import necom.eduvn.cloudfolder.MainActivity
import necom.eduvn.cloudfolder.R
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

// Báo kết quả upload bằng thông báo hệ thống - chỉ khi app đang ở nền,
// vì lúc app đang mở thì màn hình đã tự hiện Toast.
@Singleton
class UploadNotifier @Inject constructor(
    @ApplicationContext private val context: Context
) {

    fun notifyFinished(workId: UUID, fileName: String, error: String?) {
        val appInForeground = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (appInForeground) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        ensureChannel()
        val openApp = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cloud_storage)
            .setContentTitle(if (error == null) "Đã tải lên" else "Tải lên thất bại")
            .setContentText(if (error == null) fileName else "$fileName: $error")
            .setStyle(NotificationCompat.BigTextStyle().bigText(if (error == null) fileName else "$fileName: $error"))
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(workId.hashCode(), notification)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Tải lên", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
    }

    companion object {
        private const val CHANNEL_ID = "uploads"
    }
}

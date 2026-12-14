package necom.eduvn.cloudfolder.data.upload

import android.content.Context
import android.net.Uri
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.data.CloudRepository
import necom.eduvn.cloudfolder.data.remote.ApiException
import necom.eduvn.cloudfolder.data.remote.NetworkException
import necom.eduvn.cloudfolder.data.remote.SessionStore
import necom.eduvn.cloudfolder.data.sync.CloudSync

// Upload một file lên backend (multipart), do WorkManager chạy nền: vẫn chạy tiếp khi người dùng
// thoát app, chỉ chạy khi có mạng và tự thử lại khi lỗi tạm thời.
// Ảnh: server tự nhờ Gemini mô tả nội dung sau khi upload; app chỉ đồng bộ lại để thấy mô tả.
@HiltWorker
class UploadWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val repo: CloudRepository,
    private val sessions: SessionStore,
    private val sync: CloudSync,
    private val notifier: UploadNotifier
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val uri = inputData.getString(KEY_URI)?.let(Uri::parse) ?: return Result.failure()
        val folderId = inputData.getString(KEY_FOLDER_ID).orEmpty()
        val fileName = inputData.getString(KEY_FILE_NAME).orEmpty()

        // Upload thuộc về tài khoản đã tạo nó: đã đăng xuất / đổi tài khoản thì không chạy.
        val ownerUid = inputData.getString(KEY_USER_ID)
        if (inputData.getString("sid") != sessions.current()?.sessionId || ownerUid == null || ownerUid != sessions.currentUid()) {
            return Result.failure(workDataOf(KEY_ERROR to "Đã hủy vì tài khoản đã đăng xuất"))
        }

        // Callback tiến độ không phải suspend: đẩy vào StateFlow, một coroutine phụ
        // chuyển tiếp sang setProgress để UI (qua WorkInfo) thấy % đang tải.
        val progress = MutableStateFlow(0)
        val outcome = coroutineScope {
            val reporter = launch { progress.collect { setProgress(workDataOf(KEY_PROGRESS to it)) } }
            // id của WorkRequest không đổi qua các lần thử lại -> Idempotency-Key: không bao giờ tạo file trùng.
            val result = repo.uploadFile(folderId, uri, idempotencyKey = id.toString(), allowAi = inputData.getBoolean("allowAi", false),
                uploadSession = inputData.getString("sid").orEmpty()) { percent -> progress.value = percent }
            reporter.cancel()
            result
        }

        if (inputData.getString("sid") != sessions.current()?.sessionId) return Result.failure()
        val error = outcome.exceptionOrNull() ?: run {
            sync.syncNow()
            // Server mô tả ảnh chạy nền sau upload: đồng bộ lại sau vài giây để hiện mô tả.
            if (outcome.getOrThrow().mimeType.startsWith("image/")) {
                sync.requestSync(delayMs = 10_000)
                sync.requestSync(delayMs = 30_000)
            }
            notifier.notifyFinished(id, fileName, error = null)
            return Result.success()
        }
        // Lỗi tạm thời (mạng, server/kho lưu trữ tạm lỗi): để WorkManager thử lại sau (thời gian chờ tăng dần).
        // Lỗi dữ liệu / quyền / hết dung lượng / tệp quá lớn: thử lại cũng vô ích -> báo thất bại.
        if (isTransient(error) && runAttemptCount < MAX_ATTEMPTS) return Result.retry()

        val message = error.localizedMessage ?: "Lỗi tải lên"
        notifier.notifyFinished(id, fileName, error = message)
        return Result.failure(workDataOf(KEY_ERROR to message))
    }

    private fun isTransient(error: Throwable): Boolean = when (error) {
        is NetworkException -> true
        is ApiException -> error.status == 500 || error.status == 502 || error.status == 503 || error.status == 504 ||
            // 401 mà phiên vẫn còn: refresh token thất bại do mạng, không phải bị từ chối.
            (error.status == 401 && sessions.current() != null)
        else -> false
    }

    companion object {
        const val KEY_URI = "uri"
        const val KEY_FOLDER_ID = "folderId"
        const val KEY_FILE_NAME = "fileName"
        const val KEY_USER_ID = "userId"
        const val KEY_PROGRESS = "progress"
        const val KEY_ERROR = "error"
        private const val MAX_ATTEMPTS = 5
    }
}

package necom.eduvn.cloudfolder.data.upload

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.storage.StorageException
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.ai.GeminiService
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.util.ImageCompressor
import java.io.IOException

// Upload một file lên Storage + ghi metadata vào Firestore, do WorkManager chạy nền:
// vẫn chạy tiếp khi người dùng thoát app, chỉ chạy khi có mạng và tự thử lại khi lỗi tạm thời.
@HiltWorker
class UploadWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val repo: FirebaseRepository,
    private val gemini: GeminiService,
    private val notifier: UploadNotifier
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val uri = inputData.getString(KEY_URI)?.let(Uri::parse) ?: return Result.failure()
        val folderId = inputData.getString(KEY_FOLDER_ID).orEmpty()
        val fileName = inputData.getString(KEY_FILE_NAME).orEmpty()

        // Callback tiến độ của Firebase không phải suspend: đẩy vào StateFlow, một coroutine phụ
        // chuyển tiếp sang setProgress để UI (qua WorkInfo) thấy % đang tải.
        val progress = MutableStateFlow(0)
        val outcome = coroutineScope {
            val reporter = launch { progress.collect { setProgress(workDataOf(KEY_PROGRESS to it)) } }
            val result = repo.uploadFile(folderId, uri) { percent -> progress.value = percent }
            reporter.cancel()
            result
        }

        val error = outcome.exceptionOrNull() ?: run {
            describeImageIfNeeded(outcome.getOrThrow(), uri)
            notifier.notifyFinished(id, fileName, error = null)
            return Result.success()
        }
        // Lỗi mạng tạm thời: để WorkManager thử lại sau (thời gian chờ tăng dần).
        // Lỗi khác (không có quyền, billing, file không đọc được...) thử lại cũng vô ích -> báo thất bại.
        if (isTransient(error) && runAttemptCount < MAX_ATTEMPTS) return Result.retry()

        val message = userMessage(error)
        notifier.notifyFinished(id, fileName, error = message)
        return Result.failure(workDataOf(KEY_ERROR to message))
    }

    // Thông báo lỗi của Firebase Storage là câu tiếng Anh chung chung; đổi các lỗi hay gặp sang tiếng Việt.
    private fun userMessage(error: Throwable): String = when {
        error is StorageException && error.httpResultCode == 402 ->
            "Kho lưu trữ đang tạm khóa (tài khoản thanh toán Firebase chưa kích hoạt)"
        error is StorageException && error.errorCode == StorageException.ERROR_NOT_AUTHORIZED -> "Không có quyền tải lên"
        error is StorageException && error.errorCode == StorageException.ERROR_QUOTA_EXCEEDED -> "Đã hết dung lượng lưu trữ"
        else -> error.localizedMessage ?: "Lỗi tải lên"
    }

    // Ảnh vừa upload: nhờ Gemini Vision mô tả nội dung để tìm kiếm được cả ảnh không có chữ.
    // Best-effort: lỗi ở bước này không làm upload thất bại (file đã lên Storage + Firestore rồi).
    // Dùng luôn ảnh gốc trên máy (đã thu nhỏ), không cần tải lại từ Storage.
    private suspend fun describeImageIfNeeded(file: CloudFile, uri: Uri) {
        if (!file.mimeType.startsWith("image/")) return
        val jpeg = withContext(Dispatchers.IO) {
            try {
                ImageCompressor.toJpeg(applicationContext, uri)
            } catch (e: Exception) {
                Log.w(TAG, "Không đọc được ảnh để mô tả: $uri", e)
                null
            }
        } ?: return Unit.also { Log.w(TAG, "Bỏ qua mô tả ảnh: không giải mã được $uri") }
        gemini.describeImage("image/jpeg", jpeg)
            .onSuccess { description ->
                if (description.isNotBlank()) {
                    repo.updateImageDescription(file.id, description)
                        .onFailure { Log.w(TAG, "Không lưu được mô tả ảnh ${file.id}", it) }
                }
            }
            .onFailure { Log.w(TAG, "Gemini không mô tả được ảnh ${file.id}", it) }
    }

    private fun isTransient(error: Throwable): Boolean = when (error) {
        is StorageException -> error.isRecoverableException || error.errorCode == StorageException.ERROR_RETRY_LIMIT_EXCEEDED
        is FirebaseNetworkException, is IOException -> true
        else -> false
    }

    companion object {
        const val KEY_URI = "uri"
        const val KEY_FOLDER_ID = "folderId"
        const val KEY_FILE_NAME = "fileName"
        const val KEY_PROGRESS = "progress"
        const val KEY_ERROR = "error"
        private const val MAX_ATTEMPTS = 5
        private const val TAG = "UploadWorker"
    }
}

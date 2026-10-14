package necom.eduvn.cloudfolder.data.upload

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

enum class UploadState { QUEUED, RUNNING, SUCCEEDED, FAILED }

data class UploadInfo(
    val id: UUID,
    val fileName: String,
    val state: UploadState,
    val progress: Int,
    val error: String?
) {
    val isFinished: Boolean get() = state == UploadState.SUCCEEDED || state == UploadState.FAILED
}

// Đưa yêu cầu upload vào hàng đợi WorkManager và theo dõi trạng thái các upload của từng thư mục.
@Singleton
class UploadScheduler @Inject constructor(
    @ApplicationContext private val context: Context
) {

    private val workManager: WorkManager get() = WorkManager.getInstance(context)

    fun enqueue(uri: Uri, folderId: String) {
        val fileName = displayName(uri) ?: "file_${System.currentTimeMillis()}"
        val request = OneTimeWorkRequestBuilder<UploadWorker>()
            .setInputData(
                workDataOf(
                    UploadWorker.KEY_URI to uri.toString(),
                    UploadWorker.KEY_FOLDER_ID to folderId,
                    UploadWorker.KEY_FILE_NAME to fileName
                )
            )
            // Chỉ chạy khi có mạng; mất mạng giữa chừng thì WorkManager dừng và tự chạy lại khi có mạng.
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(TAG_UPLOAD)
            .addTag(folderTag(folderId))
            // WorkInfo không trả lại inputData, nên lưu tên file trong tag để UI hiển thị.
            .addTag(NAME_TAG_PREFIX + fileName)
            .build()
        workManager.enqueue(request)
    }

    // Mọi upload của app (trang chủ, bảng "Thêm mới" hiển thị hàng đợi chung).
    fun observeAllUploads(): Flow<List<UploadInfo>> =
        workManager.getWorkInfosByTagFlow(TAG_UPLOAD).map { infos -> infos.mapNotNull { it.toUploadInfo() } }

    // Hủy một upload đang chờ hoặc đang chạy (nút ✕ trong hàng đợi).
    fun cancel(id: UUID) {
        workManager.cancelWorkById(id)
    }

    // Upload (đang chờ, đang chạy và đã xong) của một thư mục; "" = thư mục gốc.
    fun observeUploads(folderId: String): Flow<List<UploadInfo>> =
        workManager.getWorkInfosByTagFlow(folderTag(folderId)).map { infos ->
            infos.mapNotNull { it.toUploadInfo() }
        }

    private fun WorkInfo.toUploadInfo(): UploadInfo? {
        val state = when (state) {
            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> UploadState.QUEUED
            WorkInfo.State.RUNNING -> UploadState.RUNNING
            WorkInfo.State.SUCCEEDED -> UploadState.SUCCEEDED
            WorkInfo.State.FAILED -> UploadState.FAILED
            WorkInfo.State.CANCELLED -> return null
        }
        return UploadInfo(
            id = id,
            fileName = tags.firstOrNull { it.startsWith(NAME_TAG_PREFIX) }?.removePrefix(NAME_TAG_PREFIX).orEmpty(),
            state = state,
            progress = progress.getInt(UploadWorker.KEY_PROGRESS, 0),
            error = outputData.getString(UploadWorker.KEY_ERROR)
        )
    }

    private fun displayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    private fun folderTag(folderId: String) = "folder:$folderId"

    companion object {
        private const val TAG_UPLOAD = "upload"
        private const val NAME_TAG_PREFIX = "name:"
    }
}

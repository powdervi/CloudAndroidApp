package necom.eduvn.cloudfolder.data.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import necom.eduvn.cloudfolder.data.RepositoryException
import necom.eduvn.cloudfolder.data.local.CloudFolderDao
import necom.eduvn.cloudfolder.data.local.FileEntity
import necom.eduvn.cloudfolder.data.local.FolderEntity
import necom.eduvn.cloudfolder.data.remote.ApiService
import necom.eduvn.cloudfolder.data.remote.NetworkException
import necom.eduvn.cloudfolder.data.remote.SessionStore
import necom.eduvn.cloudfolder.data.remote.toAppError
import necom.eduvn.cloudfolder.data.remote.withAbsoluteUrl
import necom.eduvn.cloudfolder.di.ApplicationScope
import javax.inject.Inject
import javax.inject.Singleton

// isOffline: lần đồng bộ gần nhất không tới được server, dữ liệu đang hiển thị là bản lưu trong Room.
// lastSyncedAt: lần gần nhất đồng bộ thành công (null = chưa đồng bộ lần nào).
data class SyncStatus(val isOffline: Boolean, val lastSyncedAt: Long?)

// Giữ Room đồng bộ với backend: GET /sync trả toàn bộ thư mục/tệp của user (kể cả thùng rác),
// ghi đè vào Room trong một transaction. UI chỉ đọc Room nên vẫn xem được khi offline.
// Đồng bộ khi: đăng nhập, sau mỗi thao tác ghi, và định kỳ trong lúc có màn hình đang hiển thị dữ liệu
// (mở app / quay lại từ nền cũng đồng bộ ngay vì vòng định kỳ chạy lại từ đầu).
@Singleton
class CloudSync @Inject constructor(
    private val api: ApiService,
    private val dao: CloudFolderDao,
    private val sessions: SessionStore,
    @ApplicationScope private val appScope: CoroutineScope
) {

    private val offline = MutableStateFlow(false)
    // Một lượt đồng bộ tại một thời điểm.
    private val syncMutex = Mutex()
    // Ghi Room và xóa Room khi đăng xuất không được xen nhau (không ghi dữ liệu của tài khoản cũ sau logout).
    private val writeMutex = Mutex()

    // Vòng đồng bộ định kỳ, chỉ chạy khi có ít nhất một màn hình đang quan sát dữ liệu (xem whileSyncing).
    private val poller: SharedFlow<Unit> = flow<Unit> {
        while (true) {
            syncNow()
            delay(POLL_INTERVAL_MS)
        }
    }.shareIn(appScope, SharingStarted.WhileSubscribed(5_000))

    fun syncStatus(uid: String): Flow<SyncStatus> =
        combine(offline, dao.observeLastSyncedAt(uid)) { isOffline, lastSyncedAt -> SyncStatus(isOffline, lastSyncedAt) }

    // Phát dữ liệu từ source (Room), đồng thời giữ vòng đồng bộ chạy trong lúc đang được collect.
    fun <T> whileSyncing(source: Flow<T>): Flow<T> = channelFlow {
        launch { poller.collect {} }
        source.collect { send(it) }
    }

    // Đồng bộ ngay. Lỗi (mất mạng...) không xóa dữ liệu đang có trong Room.
    suspend fun syncNow(): Result<Unit> = syncMutex.withLock {
        val uid = sessions.currentUid() ?: return Result.failure(RepositoryException("Bạn cần đăng nhập."))
        try {
            val res = api.sync()
            writeMutex.withLock {
                // Đã đăng xuất / đổi tài khoản trong lúc chờ server: bỏ kết quả.
                if (sessions.currentUid() != uid) return Result.success(Unit)
                dao.replaceAll(
                    ownerId = uid,
                    folders = res.folders.map(FolderEntity::from),
                    files = res.files.map { FileEntity.from(it.withAbsoluteUrl()) },
                    syncedAt = System.currentTimeMillis()
                )
            }
            offline.value = false
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = e.toAppError()
            if (error is NetworkException) offline.value = true
            Result.failure(error)
        }
    }

    // Đồng bộ chạy nền, không chờ (sau upload, hoặc chờ server mô tả ảnh xong).
    fun requestSync(delayMs: Long = 0) {
        appScope.launch {
            if (delayMs > 0) delay(delayMs)
            syncNow()
        }
    }

    // Đăng xuất: xóa toàn bộ bản sao cục bộ.
    suspend fun clearLocal() {
        writeMutex.withLock { dao.clearAll() }
        offline.value = false
    }

    private companion object {
        const val POLL_INTERVAL_MS = 15_000L
    }
}

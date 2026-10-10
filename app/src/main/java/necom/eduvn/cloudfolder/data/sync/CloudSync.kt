package necom.eduvn.cloudfolder.data.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.QuerySnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.data.local.CloudFolderDao
import necom.eduvn.cloudfolder.data.local.FileEntity
import necom.eduvn.cloudfolder.data.local.FolderEntity
import necom.eduvn.cloudfolder.data.local.SyncInfoEntity
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.di.ApplicationScope
import javax.inject.Inject
import javax.inject.Singleton

// isOffline: dữ liệu đang hiển thị lấy từ cache, chưa được server xác nhận.
// lastSyncedAt: lần gần nhất server xác nhận dữ liệu (null = chưa đồng bộ lần nào).
data class SyncStatus(val isOffline: Boolean, val lastSyncedAt: Long?)

// Giữ Room đồng bộ với Firestore: một listener cho toàn bộ folder và một cho toàn bộ file
// của user đang đăng nhập, mỗi ảnh chụp mới được ghi đè vào Room. UI chỉ đọc Room.
// Listener chỉ chạy khi có màn hình đang quan sát dữ liệu (xem whileSyncing).
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class CloudSync @Inject constructor(
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
    private val dao: CloudFolderDao,
    @ApplicationScope appScope: CoroutineScope
) {

    private val userId: Flow<String?> = callbackFlow {
        val listener = FirebaseAuth.AuthStateListener { trySend(it.currentUser?.uid) }
        auth.addAuthStateListener(listener)
        awaitClose { auth.removeAuthStateListener(listener) }
    }.distinctUntilChanged()

    // true = đang dùng dữ liệu cache (offline). Đổi tài khoản thì listener cũ bị hủy, mở listener mới.
    private val isOffline: SharedFlow<Boolean> = userId
        .flatMapLatest { uid ->
            if (uid == null) {
                flowOf(false)
            } else {
                combine(syncFolders(uid), syncFiles(uid)) { foldersFromCache, filesFromCache ->
                    foldersFromCache || filesFromCache
                }
            }
        }
        // Giữ listener thêm 5s sau khi màn hình cuối cùng ngừng quan sát (ví dụ lúc xoay màn hình).
        .shareIn(appScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    fun syncStatus(uid: String): Flow<SyncStatus> =
        combine(isOffline, dao.observeLastSyncedAt(uid)) { offline, lastSyncedAt -> SyncStatus(offline, lastSyncedAt) }

    // Phát dữ liệu từ source (Room), đồng thời giữ listener Firestore chạy trong lúc đang được collect.
    fun <T> whileSyncing(source: Flow<T>): Flow<T> = channelFlow {
        launch { isOffline.collect {} }
        source.collect { send(it) }
    }

    private fun syncFolders(uid: String): Flow<Boolean> = snapshots("folders", uid)
        .onEach { snapshot ->
            if (shouldWrite(uid, snapshot)) {
                dao.replaceFolders(uid, snapshot.toObjects(Folder::class.java).map(FolderEntity::from))
                markSyncedIfFromServer(uid, snapshot)
            }
        }
        .map { it.metadata.isFromCache }

    private fun syncFiles(uid: String): Flow<Boolean> = snapshots("files", uid)
        .onEach { snapshot ->
            if (shouldWrite(uid, snapshot)) {
                dao.replaceFiles(uid, snapshot.toObjects(CloudFile::class.java).map(FileEntity::from))
                markSyncedIfFromServer(uid, snapshot)
            }
        }
        .map { it.metadata.isFromCache }

    // MetadataChanges.INCLUDE: nhận cả sự kiện khi chỉ trạng thái cache/server thay đổi
    // (ví dụ có mạng trở lại) để cập nhật banner offline kịp thời.
    private fun snapshots(collection: String, uid: String): Flow<QuerySnapshot> = callbackFlow {
        val registration = firestore.collection(collection)
            .whereEqualTo("ownerId", uid)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                if (snapshot != null) trySend(snapshot)
            }
        awaitClose { registration.remove() }
    }.retryWhen { _, _ ->
        // Lỗi tạm thời (mạng, token hết hạn...): thử lại sau 5s thay vì để lỗi lọt ra scope của app.
        delay(5_000)
        true
    }

    private fun shouldWrite(uid: String, snapshot: QuerySnapshot): Boolean {
        // Đã đăng xuất/đổi tài khoản trong lúc chờ: không ghi dữ liệu của user cũ vào Room.
        if (auth.currentUser?.uid != uid) return false
        // Ảnh chụp rỗng lấy từ cache (ví dụ mở app khi offline mà cache Firestore trống) không có
        // nghĩa là user không có dữ liệu -> giữ nguyên bản đã lưu trong Room thay vì xóa sạch.
        return !(snapshot.metadata.isFromCache && snapshot.isEmpty)
    }

    private suspend fun markSyncedIfFromServer(uid: String, snapshot: QuerySnapshot) {
        if (!snapshot.metadata.isFromCache) {
            dao.upsertSyncInfo(SyncInfoEntity(uid, System.currentTimeMillis()))
        }
    }
}

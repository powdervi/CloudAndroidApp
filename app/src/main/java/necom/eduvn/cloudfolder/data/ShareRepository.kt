package necom.eduvn.cloudfolder.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.data.model.Share
import necom.eduvn.cloudfolder.data.remote.ApiService
import necom.eduvn.cloudfolder.data.remote.ShareReq
import necom.eduvn.cloudfolder.data.remote.apiResult
import necom.eduvn.cloudfolder.data.remote.toAppError
import necom.eduvn.cloudfolder.data.remote.withAbsoluteUrl
import necom.eduvn.cloudfolder.data.sync.CloudSync
import javax.inject.Inject
import javax.inject.Singleton

// Một mục được chia sẻ với người dùng hiện tại: bản ghi share + folder/file thật (null nếu
// chủ sở hữu đã đưa vào thùng rác). Đúng dạng SharedEntry của GET /shares/with-me.
data class SharedEntry(val share: Share, val folder: Folder?, val file: CloudFile?)

// Chia sẻ chỉ xem giữa các tài khoản, qua các endpoint /shares của backend. Server lưu ai được
// chia sẻ gì, tự tính quyền thừa kế theo cây thư mục (sharedWith) và quyết định ai được làm gì.
// Dữ liệu được chia sẻ KHÔNG ghi vào Room (Room chỉ giữ dữ liệu của chính mình): các màn hình
// "Chia sẻ" đọc thẳng từ server, làm mới định kỳ và ngay sau mỗi lần chia sẻ / gỡ chia sẻ.
@Singleton
class ShareRepository @Inject constructor(
    private val api: ApiService,
    private val sync: CloudSync
) {

    // Báo các màn hình đang mở tải lại ngay sau khi chia sẻ / gỡ chia sẻ.
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    // ============ Phía chủ sở hữu ============

    suspend fun shareFolder(folder: Folder, email: String): Result<Unit> = share(folder.id, Share.TYPE_FOLDER, email)

    suspend fun shareFile(file: CloudFile, email: String): Result<Unit> = share(file.id, Share.TYPE_FILE, email)

    private suspend fun share(resourceId: String, type: String, email: String): Result<Unit> = apiResult {
        val normalized = email.trim().lowercase()
        if (normalized.isEmpty()) throw RepositoryException("Vui lòng nhập email người nhận.")
        api.share(ShareReq(resourceId, type, normalized))
        afterChange()
    }

    // Những người đang được chia sẻ trực tiếp một folder/file (để hiển thị và gỡ chia sẻ).
    suspend fun getSharesOf(resourceId: String): Result<List<Share>> = apiResult {
        api.sharesOf(resourceId)
    }

    // Gỡ chia sẻ. Server giữ quyền nếu người đó vẫn được xem qua đường khác (thư mục cha, chia sẻ trực tiếp).
    suspend fun unshare(share: Share): Result<Unit> = apiResult {
        api.unshare(share.id)
        afterChange()
    }

    // sharedWith trên thư mục/tệp của mình đổi theo -> đồng bộ lại Room (nhãn "Đã chia sẻ").
    private suspend fun afterChange() {
        changes.tryEmit(Unit)
        sync.syncNow()
    }

    // Những gì mình đã chia sẻ cho người khác (tab Chia sẻ › "Tôi đã chia sẻ"), mới nhất trước.
    fun observeSharedByMe(): Flow<List<Share>> = polling { api.sharesByMe() }

    // ============ Phía người được chia sẻ ============

    // Các mục được chia sẻ trực tiếp với mình, mới nhất trước.
    fun observeSharedWithMe(): Flow<List<SharedEntry>> = polling {
        api.sharedWithMe().map { it.copy(file = it.file?.withAbsoluteUrl()) }
    }

    // Nội dung (chưa xóa) của một thư mục được chia sẻ, sắp theo tên.
    fun observeSharedFolder(folderId: String): Flow<Pair<List<Folder>, List<CloudFile>>> = polling {
        val res = api.sharedChildren(folderId)
        res.folders to res.files.map { it.withAbsoluteUrl() }
    }

    // Tải ngay, rồi tải lại mỗi POLL_INTERVAL_MS hoặc ngay khi có thay đổi chia sẻ. Lần tải đầu lỗi thì báo lỗi
    // cho màn hình; các lần sau lỗi (mất mạng tạm thời) thì giữ dữ liệu đang hiển thị.
    private fun <T> polling(fetch: suspend () -> T): Flow<T> = channelFlow {
        var loaded = false
        while (true) {
            try {
                send(fetch())
                loaded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!loaded || (e as? retrofit2.HttpException)?.code() in listOf(401, 403, 404)) throw e.toAppError()
            }
            withTimeoutOrNull(POLL_INTERVAL_MS) { changes.first() }
        }
    }

    private companion object {
        const val POLL_INTERVAL_MS = 15_000L
    }
}

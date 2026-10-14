package necom.eduvn.cloudfolder.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.data.sync.SyncStatus
import necom.eduvn.cloudfolder.data.upload.UploadInfo
import necom.eduvn.cloudfolder.data.upload.UploadScheduler
import java.util.Calendar
import javax.inject.Inject

data class HomeUiState(
    val dateLine: String = "",
    val greeting: String = "",
    val avatarLetter: String = "",
    val usedBytes: Long = 0,
    val recentFiles: List<CloudFile> = emptyList(),
    val rootFolders: List<Folder> = emptyList(),
    val folderCounts: Map<String, Int> = emptyMap(),
    // Upload chưa xong (đang chạy trước).
    val uploads: List<UploadInfo> = emptyList(),
    val syncStatus: SyncStatus? = null,
    val isLoading: Boolean = true
)

// Trang chủ: tổng hợp từ bản lưu Room (toàn bộ tệp/thư mục) + hàng đợi tải lên của WorkManager.
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repo: FirebaseRepository,
    uploadScheduler: UploadScheduler
) : ViewModel() {

    val uiState: StateFlow<HomeUiState> = combine(
        loggedIn { repo.observeAllFiles() }.catch { emit(emptyList()) },
        loggedIn { repo.observeAllFolders() }.catch { emit(emptyList()) },
        uploadScheduler.observeAllUploads(),
        flow<SyncStatus?> { if (repo.currentUserId() != null) emitAll(repo.observeSyncStatus()) }
            .onStart { emit(null) }.catch { emit(null) }
    ) { files, folders, uploads, syncStatus ->
        val rootFolders = folders.filter { it.parentFolderId.isEmpty() }.sortedBy { it.name.lowercase() }
        HomeUiState(
            dateLine = todayLine(),
            greeting = greeting(),
            avatarLetter = repo.currentUserEmail().firstOrNull()?.uppercase() ?: "?",
            usedBytes = files.sumOf { it.sizeBytes },
            recentFiles = files.sortedByDescending { it.createdAt }.take(RECENT_COUNT),
            rootFolders = rootFolders,
            folderCounts = rootFolders.associate { folder ->
                folder.id to (folders.count { it.parentFolderId == folder.id } + files.count { it.folderId == folder.id })
            },
            uploads = uploads.filterNot { it.isFinished }.sortedByDescending { it.progress },
            syncStatus = syncStatus,
            isLoading = false
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState(dateLine = todayLine(), greeting = greeting()))

    init {
        // Bổ sung hồ sơ users/{uid} (để người khác chia sẻ được cho mình) và dọn thùng rác quá hạn.
        viewModelScope.launch { repo.ensureUserProfile() }
        viewModelScope.launch { repo.purgeExpiredTrash() }
    }

    fun isLoggedOut() = repo.currentUserId() == null

    private fun <T> loggedIn(source: () -> Flow<List<T>>): Flow<List<T>> = flow {
        if (repo.currentUserId() == null) emit(emptyList()) else emitAll(source())
    }

    private companion object {
        const val RECENT_COUNT = 12
        val WEEKDAYS = arrayOf("Chủ Nhật", "Thứ Hai", "Thứ Ba", "Thứ Tư", "Thứ Năm", "Thứ Sáu", "Thứ Bảy")

        // "Thứ Tư, 14 tháng 10"
        fun todayLine(): String {
            val c = Calendar.getInstance()
            return "${WEEKDAYS[c.get(Calendar.DAY_OF_WEEK) - 1]}, ${c.get(Calendar.DAY_OF_MONTH)} tháng ${c.get(Calendar.MONTH) + 1}"
        }

        fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 4..10 -> "Chào buổi sáng"
            in 11..12 -> "Chào buổi trưa"
            in 13..17 -> "Chào buổi chiều"
            else -> "Chào buổi tối"
        }
    }
}

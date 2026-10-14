package necom.eduvn.cloudfolder.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.prefs.AppPrefs
import necom.eduvn.cloudfolder.data.sync.SyncStatus
import javax.inject.Inject

data class ProfileUiState(
    val email: String = "",
    val usedBytes: Long = 0,
    val fileCount: Int = 0,
    val folderCount: Int = 0,
    val trashCount: Int = 0,
    val themeMode: AppPrefs.ThemeMode = AppPrefs.ThemeMode.SYSTEM,
    val syncStatus: SyncStatus? = null
)

// Tab Tôi: thông tin tài khoản, số liệu nhanh và tùy chọn giao diện sáng/tối.
@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val repo: FirebaseRepository,
    private val prefs: AppPrefs
) : ViewModel() {

    private val themeMode = MutableStateFlow(prefs.themeMode)

    val uiState: StateFlow<ProfileUiState> = combine(
        loggedIn { repo.observeAllFiles() },
        loggedIn { repo.observeAllFolders() },
        combine(loggedIn { repo.observeTrashedFiles() }, loggedIn { repo.observeTrashedFolders() }) { f, d -> f.size + d.size },
        themeMode,
        flow<SyncStatus?> { if (repo.currentUserId() != null) emitAll(repo.observeSyncStatus()) }
            .onStart { emit(null) }.catch { emit(null) }
    ) { files, folders, trash, theme, sync ->
        ProfileUiState(
            email = repo.currentUserEmail(),
            usedBytes = files.sumOf { it.sizeBytes },
            fileCount = files.size,
            folderCount = folders.size,
            trashCount = trash,
            themeMode = theme,
            syncStatus = sync
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ProfileUiState(email = repo.currentUserEmail(), themeMode = prefs.themeMode))

    fun setThemeMode(mode: AppPrefs.ThemeMode) {
        themeMode.value = mode
        prefs.themeMode = mode
    }

    fun logout() = repo.logout()

    private fun <T> loggedIn(source: () -> Flow<List<T>>): Flow<List<T>> = flow {
        if (repo.currentUserId() == null) emit(emptyList()) else emitAll(source())
    }.catch { emit(emptyList()) }
}

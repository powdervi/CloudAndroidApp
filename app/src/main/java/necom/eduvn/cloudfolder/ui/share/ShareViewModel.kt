package necom.eduvn.cloudfolder.ui.share

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.ShareRepository
import necom.eduvn.cloudfolder.data.model.Share
import necom.eduvn.cloudfolder.ui.common.UiText
import javax.inject.Inject

data class ShareUiState(
    val name: String = "",
    val ownerEmail: String = "",
    val shares: List<Share> = emptyList(),
    // Số người xem được nhờ thư mục cha đang chia sẻ (không phải chia sẻ trực tiếp mục này).
    val inheritedViewers: Int = 0,
    val isBusy: Boolean = true
)

// Bảng chia sẻ một thư mục/tệp: tải danh sách người đang xem, chia sẻ thêm (nhiều email một lần) và gỡ chia sẻ.
// Tham số từ arguments của ShareSheet: resourceId, isFolder.
@HiltViewModel
class ShareViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repo: FirebaseRepository,
    private val shareRepo: ShareRepository
) : ViewModel() {

    private val resourceId: String = savedStateHandle.get<String>(ShareSheet.ARG_RESOURCE_ID).orEmpty()
    private val isFolder: Boolean = savedStateHandle.get<Boolean>(ShareSheet.ARG_IS_FOLDER) ?: false

    private val _uiState = MutableStateFlow(ShareUiState(ownerEmail = repo.currentUserEmail()))
    val uiState: StateFlow<ShareUiState> = _uiState.asStateFlow()

    // sharedWith hiện tại của mục (gồm cả quyền thừa hưởng từ thư mục cha).
    private var sharedWith: List<String> = emptyList()

    private val _messages = Channel<UiText>(Channel.BUFFERED)
    val messages: Flow<UiText> = _messages.receiveAsFlow()

    // Sau mỗi lần gửi: các email chưa chia sẻ được (giữ lại trong ô nhập để sửa), rỗng = xong hết.
    private val _failedInput = Channel<String>(Channel.BUFFERED)
    val failedInput: Flow<String> = _failedInput.receiveAsFlow()

    init {
        viewModelScope.launch { reload() }
    }

    // Đọc lại cả mục (sharedWith đổi sau mỗi lần chia sẻ / gỡ) lẫn danh sách chia sẻ trực tiếp.
    private suspend fun reload() {
        _uiState.update { it.copy(isBusy = true) }
        if (isFolder) repo.getFolder(resourceId).getOrNull()?.let { sharedWith = it.sharedWith; _uiState.update { s -> s.copy(name = it.name) } }
        else repo.getFile(resourceId).getOrNull()?.let { sharedWith = it.sharedWith; _uiState.update { s -> s.copy(name = it.name) } }
        shareRepo.getSharesOf(resourceId)
            .onSuccess { shares ->
                val direct = shares.map { it.sharedWithUid }.toSet()
                _uiState.update { it.copy(shares = shares, inheritedViewers = (sharedWith - direct).size, isBusy = false) }
            }
            .onFailure {
                _uiState.update { it.copy(isBusy = false) }
                _messages.send(UiText.error(it, "Không tải được danh sách chia sẻ"))
            }
    }

    // Chia sẻ cho một hoặc nhiều email (cách nhau bằng dấu phẩy). Báo email nào lỗi.
    fun share(input: String) {
        val emails = input.split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (emails.isEmpty()) {
            _messages.trySend(UiText.Plain("Vui lòng nhập email người nhận"))
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val failures = mutableListOf<String>()
            val failedEmails = mutableListOf<String>()
            for (email in emails) {
                val result = if (isFolder) {
                    repo.getFolder(resourceId).fold({ shareRepo.shareFolder(it, email) }, { Result.failure(it) })
                } else {
                    repo.getFile(resourceId).fold({ shareRepo.shareFile(it, email) }, { Result.failure(it) })
                }
                result.onFailure {
                    failures += it.localizedMessage ?: email
                    failedEmails += email
                }
            }
            reload()
            _failedInput.send(failedEmails.joinToString(", "))
            _messages.send(
                when {
                    failures.isEmpty() && emails.size == 1 -> UiText.Plain("Đã chia sẻ cho ${emails.first()}")
                    failures.isEmpty() -> UiText.Plain("Đã chia sẻ cho ${emails.size} người")
                    else -> UiText.Plain(failures.first())
                }
            )
        }
    }

    fun unshare(share: Share) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            shareRepo.unshare(share)
                .onSuccess {
                    sharedWith = sharedWith - share.sharedWithUid
                    _messages.send(UiText.Plain("Đã gỡ quyền xem của ${share.sharedWithEmail}"))
                }
                .onFailure { _messages.send(UiText.error(it, "Lỗi gỡ chia sẻ")) }
            reload()
        }
    }
}

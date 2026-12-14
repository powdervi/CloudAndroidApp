package necom.eduvn.cloudfolder.ui.add

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.data.CloudRepository
import necom.eduvn.cloudfolder.data.upload.UploadInfo
import necom.eduvn.cloudfolder.data.upload.UploadScheduler
import necom.eduvn.cloudfolder.ui.common.UiText
import java.util.UUID
import javax.inject.Inject

sealed interface AddNewEvent {
    data class Message(val text: UiText) : AddNewEvent
    data object FolderCreated : AddNewEvent
}

// Bảng "Thêm mới": tải tệp / chụp ảnh / tạo thư mục vào một thư mục (argument folderId, "" = gốc),
// và hiển thị hàng đợi tải lên chung của app (có thể hủy từng tệp).
@HiltViewModel
class AddNewViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val repo: CloudRepository,
    private val uploadScheduler: UploadScheduler
) : ViewModel() {

    val folderId: String = savedStateHandle.get<String>(AddNewSheet.ARG_FOLDER_ID).orEmpty()

    // Upload chưa kết thúc (đang chạy trước, rồi đang chờ).
    val uploads: StateFlow<List<UploadInfo>> = uploadScheduler.observeAllUploads()
        .map { list -> list.filterNot { it.isFinished }.sortedByDescending { it.progress } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _events = Channel<AddNewEvent>(Channel.BUFFERED)
    val events: Flow<AddNewEvent> = _events.receiveAsFlow()

    // Uri ảnh đang chờ app camera chụp xong; lưu trong SavedStateHandle vì hệ thống có thể hủy app lúc camera mở.
    var pendingPhotoUri: Uri?
        get() = savedStateHandle[KEY_PENDING_PHOTO]
        set(value) {
            savedStateHandle[KEY_PENDING_PHOTO] = value
        }

    // Đưa vào hàng đợi WorkManager: upload chạy nền, sống sót khi thoát app và chờ có mạng.
    fun upload(uri: Uri, allowAi: Boolean) {
        uploadScheduler.enqueue(uri, folderId, allowAi)
    }

    fun cancel(id: UUID) = uploadScheduler.cancel(id)

    fun createFolder(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            _events.trySend(AddNewEvent.Message(UiText.Plain("Tên thư mục không được để trống")))
            return
        }
        viewModelScope.launch {
            repo.createFolder(trimmed, folderId)
                .onSuccess { _events.send(AddNewEvent.FolderCreated) }
                .onFailure { _events.send(AddNewEvent.Message(UiText.error(it, "Lỗi tạo thư mục"))) }
        }
    }

    private companion object {
        const val KEY_PENDING_PHOTO = "pendingPhotoUri"
    }
}

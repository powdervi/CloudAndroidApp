package necom.eduvn.cloudfolder.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.data.CloudRepository
import necom.eduvn.cloudfolder.ui.common.UiText
import javax.inject.Inject

sealed interface AuthEvent {
    data object Factor : AuthEvent
    data object LoggedIn : AuthEvent
    data object Registered : AuthEvent
    data class Message(val text: UiText) : AuthEvent
}

// Dùng cho cả LoginFragment và RegisterFragment (mỗi fragment một instance riêng).
@HiltViewModel
class AuthViewModel @Inject constructor(
    private val repo: CloudRepository
) : ViewModel() {

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _events = Channel<AuthEvent>(Channel.BUFFERED)
    val events: Flow<AuthEvent> = _events.receiveAsFlow()

    private var challenge: String? = null

    fun verify(code: String) {
        val id = challenge ?: return
        if (_isLoading.value) return
        viewModelScope.launch {
            _isLoading.value = true
            val result = repo.factor(id, code)
            _isLoading.value = false
            if (result.isSuccess) _events.send(AuthEvent.LoggedIn)
            else {
                _events.send(AuthEvent.Message(UiText.Plain("Mã không hợp lệ hoặc hết hạn. Hãy đăng nhập lại nếu cần.")))
                _events.send(AuthEvent.Factor)
            }
        }
    }

    fun login(email: String, password: String) {
        val credentials = validate(email, password) ?: return
        if (_isLoading.value) return
        viewModelScope.launch {
            _isLoading.value = true
            val result = repo.login(credentials.first, credentials.second)
            _isLoading.value = false
            result.onSuccess {
                challenge = it?.challengeId
                _events.send(if (it == null) AuthEvent.LoggedIn else AuthEvent.Factor)
            }.onFailure { _events.send(AuthEvent.Message(UiText.error(it, "Đăng nhập thất bại"))) }
        }
    }

    fun register(email: String, password: String) {
        val credentials = validate(email, password) ?: return
        if (credentials.second.toByteArray().size !in 12..72) {
            _events.trySend(AuthEvent.Message(UiText.Plain("Mật khẩu cần 12–72 byte UTF-8")))
            return
        }
        submit(AuthEvent.Registered, "Đăng ký thất bại") { repo.register(credentials.first, credentials.second) }
    }

    // Trả về (email, password) đã trim, hoặc null (kèm thông báo) nếu còn trống.
    private fun validate(email: String, password: String): Pair<String, String>? {
        val trimmedEmail = email.trim()
        val trimmedPassword = password
        if (trimmedEmail.isEmpty() || trimmedPassword.isEmpty()) {
            _events.trySend(AuthEvent.Message(UiText.Plain("Vui lòng nhập email và mật khẩu")))
            return null
        }
        return trimmedEmail to trimmedPassword
    }

    private fun submit(onSuccess: AuthEvent, fallbackError: String, action: suspend () -> Result<Unit>) {
        if (_isLoading.value) return
        viewModelScope.launch {
            _isLoading.value = true
            val result = action()
            _isLoading.value = false
            result
                .onSuccess { _events.send(onSuccess) }
                .onFailure { _events.send(AuthEvent.Message(UiText.error(it, fallbackError))) }
        }
    }
}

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
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.ui.common.UiText
import javax.inject.Inject

sealed interface AuthEvent {
    data object LoggedIn : AuthEvent
    data object Registered : AuthEvent
    data class Message(val text: UiText) : AuthEvent
}

// Dùng cho cả LoginFragment và RegisterFragment (mỗi fragment một instance riêng).
@HiltViewModel
class AuthViewModel @Inject constructor(
    private val repo: FirebaseRepository
) : ViewModel() {

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _events = Channel<AuthEvent>(Channel.BUFFERED)
    val events: Flow<AuthEvent> = _events.receiveAsFlow()

    fun login(email: String, password: String) {
        val credentials = validate(email, password) ?: return
        submit(AuthEvent.LoggedIn, "Đăng nhập thất bại") { repo.login(credentials.first, credentials.second) }
    }

    fun register(email: String, password: String) {
        val credentials = validate(email, password) ?: return
        if (credentials.second.length < 6) {
            _events.trySend(AuthEvent.Message(UiText.Plain("Mật khẩu tối thiểu 6 ký tự")))
            return
        }
        submit(AuthEvent.Registered, "Đăng ký thất bại") { repo.register(credentials.first, credentials.second) }
    }

    // Trả về (email, password) đã trim, hoặc null (kèm thông báo) nếu còn trống.
    private fun validate(email: String, password: String): Pair<String, String>? {
        val trimmedEmail = email.trim()
        val trimmedPassword = password.trim()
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

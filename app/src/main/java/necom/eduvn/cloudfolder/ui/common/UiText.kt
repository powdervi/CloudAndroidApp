package necom.eduvn.cloudfolder.ui.common

import android.content.Context
import androidx.annotation.StringRes
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuthException

// Thông báo cho người dùng mà ViewModel tạo ra mà không cần giữ Context:
// hoặc là chuỗi resource, hoặc là chuỗi có sẵn (ví dụ thông báo lỗi từ Firebase).
sealed interface UiText {
    data class Resource(@StringRes val id: Int, val args: List<Any> = emptyList()) : UiText
    data class Plain(val text: String) : UiText

    fun asString(context: Context): String = when (this) {
        is Resource -> context.getString(id, *args.toTypedArray())
        is Plain -> text
    }

    companion object {
        // Thông báo lỗi của exception nếu có, nếu không thì dùng câu dự phòng. Lỗi Firebase Auth / mạng
        // thường gặp (thông báo gốc bằng tiếng Anh) được đổi sang tiếng Việt.
        fun error(error: Throwable, fallback: String): UiText =
            Plain(vietnameseMessage(error) ?: error.localizedMessage ?: fallback)

        private fun vietnameseMessage(error: Throwable): String? = when (error) {
            is FirebaseNetworkException -> "Không có kết nối mạng. Vui lòng thử lại."
            is FirebaseTooManyRequestsException -> "Bạn thử quá nhiều lần. Vui lòng đợi một lát rồi thử lại."
            is FirebaseAuthException -> when (error.errorCode) {
                "ERROR_EMAIL_ALREADY_IN_USE" -> "Email này đã được dùng cho một tài khoản khác."
                "ERROR_INVALID_EMAIL" -> "Email không hợp lệ."
                "ERROR_WEAK_PASSWORD" -> "Mật khẩu quá yếu (tối thiểu 6 ký tự)."
                "ERROR_INVALID_CREDENTIAL", "ERROR_WRONG_PASSWORD", "ERROR_USER_NOT_FOUND" ->
                    "Email hoặc mật khẩu không đúng."
                "ERROR_USER_DISABLED" -> "Tài khoản này đã bị vô hiệu hóa."
                "ERROR_TOO_MANY_REQUESTS" -> "Bạn thử quá nhiều lần. Vui lòng đợi một lát rồi thử lại."
                else -> null
            }
            else -> null
        }
    }
}

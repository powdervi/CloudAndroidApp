package necom.eduvn.cloudfolder.ui.common

import android.content.Context
import androidx.annotation.StringRes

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
        // Thông báo lỗi của exception nếu có, nếu không thì dùng câu dự phòng.
        fun error(error: Throwable, fallback: String): UiText = Plain(error.localizedMessage ?: fallback)
    }
}

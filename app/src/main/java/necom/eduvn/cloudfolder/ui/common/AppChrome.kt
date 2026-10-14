package necom.eduvn.cloudfolder.ui.common

import android.view.View
import androidx.fragment.app.Fragment
import com.google.android.material.snackbar.Snackbar

// Phần khung dùng chung do MainActivity quản lý (thanh tab dưới). Fragment gọi qua đây thay vì
// truy cập trực tiếp Activity.
interface AppChrome {
    // Chế độ chọn nhiều: thanh tab dưới nhường chỗ cho thanh thao tác hàng loạt của màn hình.
    fun setBottomNavSuppressed(suppressed: Boolean)

    // View để Snackbar nằm phía trên thanh tab (null khi thanh tab đang ẩn).
    fun snackbarAnchor(): View?
}

val Fragment.appChrome: AppChrome? get() = activity as? AppChrome

// Thông báo ngắn kiểu Snackbar (thiết kế dùng Snackbar thay cho Toast), có thể kèm nút hành động.
fun Fragment.showSnackbar(
    text: CharSequence,
    actionLabel: String? = null,
    long: Boolean = false,
    action: (() -> Unit)? = null
) {
    val root = view ?: return
    val bar = Snackbar.make(root, text, if (long || action != null) Snackbar.LENGTH_LONG else Snackbar.LENGTH_SHORT)
    appChrome?.snackbarAnchor()?.let { bar.anchorView = it }
    if (actionLabel != null && action != null) bar.setAction(actionLabel) { action() }
    bar.show()
}

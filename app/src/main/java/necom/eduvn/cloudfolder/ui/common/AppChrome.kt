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

    // Đăng nhập xong: vào giao diện chính (tab Trang chủ), xóa màn hình đăng nhập khỏi back stack.
    fun openMain()

    // Đăng xuất / phiên hết hạn: về màn hình đăng nhập, xóa toàn bộ back stack các tab.
    fun openAuth()

    // Chuyển sang một tab (id graph của tab, ví dụ R.id.files_graph).
    fun selectTab(graphId: Int)

    // Mở một thư mục của mình trong tab Tệp (chuyển tab nếu đang ở tab khác), để thư mục luôn nằm
    // trong back stack của tab Tệp và thanh tab đánh dấu đúng "Tệp".
    fun openFolder(folderId: String, folderName: String)
}

val Fragment.appChrome: AppChrome? get() = activity as? AppChrome

private const val ACTION_SNACKBAR_MS = 6_000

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
    if (actionLabel != null && action != null) {
        bar.setAction(actionLabel) { action() }
        // Có nút (vd "Hoàn tác") thì để lâu hơn LENGTH_LONG (2,75s) cho người dùng kịp bấm.
        bar.duration = ACTION_SNACKBAR_MS
    }
    bar.show()
}

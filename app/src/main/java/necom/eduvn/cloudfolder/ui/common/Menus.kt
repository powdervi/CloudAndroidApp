package necom.eduvn.cloudfolder.ui.common

import android.os.Build
import android.widget.PopupMenu

// PopupMenu mặc định ẩn icon; từ Android 10 có thể bật để menu dễ nhìn hơn (máy cũ chỉ hiện chữ).
fun PopupMenu.showWithIcons() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setForceShowIcon(true)
    show()
}

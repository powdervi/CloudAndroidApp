package necom.eduvn.cloudfolder.security

import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder

const val NOTICE = "Dữ liệu tài liệu thường, câu hỏi hoặc nội dung tìm kiếm sẽ được gửi tới Gemini (bên ngoài). Vault không được gửi. AI có thể bị chỉ dẫn ẩn trong tệp đánh lừa. Mô tả và tóm tắt đã lưu tồn tại tới khi xóa tệp."

fun Fragment.consent(title: String, decline: () -> Unit = {}, accept: () -> Unit) {
    MaterialAlertDialogBuilder(requireContext())
        .setTitle(title).setMessage(NOTICE)
        .setPositiveButton("Đồng ý") { _, _ -> if (view != null) accept() }
        .setNegativeButton("Từ chối") { _, _ -> if (view != null) decline() }
        .setOnCancelListener { if (view != null) decline() }
        .show()
}

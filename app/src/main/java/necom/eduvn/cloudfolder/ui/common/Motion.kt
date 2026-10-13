package necom.eduvn.cloudfolder.ui.common

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.AnimationUtils
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.transition.MaterialFadeThrough
import com.google.android.material.transition.MaterialSharedAxis
import necom.eduvn.cloudfolder.R

// Chuyển động dùng chung theo Material motion.
object Motion {

    // Màn hình có quan hệ trước/sau (danh sách -> thư mục con, -> thùng rác...): trượt ngang + mờ dần.
    // Gọi trong onCreate của Fragment.
    fun sharedAxisX(fragment: Fragment) {
        fragment.enterTransition = MaterialSharedAxis(MaterialSharedAxis.X, true)
        fragment.returnTransition = MaterialSharedAxis(MaterialSharedAxis.X, false)
        fragment.exitTransition = MaterialSharedAxis(MaterialSharedAxis.X, true)
        fragment.reenterTransition = MaterialSharedAxis(MaterialSharedAxis.X, false)
    }

    // Màn hình không liên quan trực tiếp (khởi động -> đăng nhập -> trang chính): mờ chéo.
    fun fadeThrough(fragment: Fragment) {
        fragment.enterTransition = MaterialFadeThrough()
        fragment.exitTransition = MaterialFadeThrough()
    }

    // Các dòng trong danh sách hiện lần lượt (trượt lên + rõ dần). Chỉ gọi cho lần dữ liệu đầu tiên,
    // không gọi mỗi lần danh sách cập nhật để tránh "nhảy" khi đang dùng.
    fun animateListEntry(recyclerView: RecyclerView) {
        recyclerView.layoutAnimation =
            AnimationUtils.loadLayoutAnimation(recyclerView.context, R.anim.layout_list_enter)
        recyclerView.scheduleLayoutAnimation()
    }

    // Nhấp nháy nhẹ cho skeleton khi đang tải. Trả về animator để dừng khi view bị hủy.
    fun pulse(view: View): ValueAnimator =
        ObjectAnimator.ofFloat(view, View.ALPHA, 1f, 0.45f).apply {
            duration = 750
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
}

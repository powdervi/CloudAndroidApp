package necom.eduvn.cloudfolder.security

import android.graphics.Bitmap
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.google.android.material.button.MaterialButton
import com.google.android.material.textview.MaterialTextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import necom.eduvn.cloudfolder.data.remote.*
import java.util.Date
import javax.inject.Inject

@AndroidEntryPoint
class SecurityFragment : Fragment() {
    @Inject lateinit var api: ApiService
    @Inject lateinit var sessions: SessionStore
    private lateinit var column: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var sid: String
    lateinit var uid: String
        private set
    private val vault = VaultPanel(this)
    private var job: Job? = null
    private var reauth = false
    private var sensitive = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        val context = requireContext()
        column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        scroll = ScrollView(context).apply { addView(column) }
        return scroll
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        (requireActivity() as necom.eduvn.cloudfolder.MainActivity).protectUntilDestroyed(viewLifecycleOwner)
        val session = sessions.current() ?: return
        sid = session.sessionId
        uid = session.uid
        home()
    }

    fun touch() = vault.touch()

    override fun onStop() {
        vault.lock()
        if (sensitive) {
            cancelTask()
            home()
        }
        super.onStop()
    }

    override fun onDestroyView() {
        vault.lock()
        column.removeAllViews()
        super.onDestroyView()
    }

    fun active() = view != null && ::sid.isInitialized && sessions.current()?.sessionId == sid

    fun page(title: String, secret: Boolean = false) {
        sensitive = secret
        column.removeAllViews()
        scroll.scrollTo(0, 0)
        label(title, 23f)
    }

    fun label(value: String, size: Float = 16f) {
        column.addView(MaterialTextView(requireContext()).apply {
            text = value
            textSize = size
            setPadding(0, 20, 0, 20)
            isSaveEnabled = false
        })
    }

    fun button(title: String, block: () -> Unit) {
        column.addView(MaterialButton(requireContext()).apply {
            text = title
            isAllCaps = false
            setOnClickListener { if (active() && job?.isActive != true) block() }
        })
    }

    fun picture(bitmap: Bitmap) {
        column.addView(ImageView(requireContext()).apply {
            adjustViewBounds = true
            setImageBitmap(bitmap)
        })
    }

    private fun field(title: String) = EditText(requireContext()).apply {
        hint = title
        isSaveEnabled = false
        inputType = 129
        column.addView(this)
    }

    fun notifyUser(message: String) = Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()

    fun runTask(failure: (() -> Unit)? = null, block: suspend () -> Unit) {
        if (!active() || job?.isActive == true) return
        job = viewLifecycleOwner.lifecycleScope.launch {
            val progress = ProgressBar(requireContext())
            column.addView(progress)
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (active()) {
                    val status = (e as? retrofit2.HttpException)?.code()
                    notifyUser(when (status) {
                        429 -> "Quá nhiều yêu cầu. Vui lòng thử lại sau."
                        409 -> "Trạng thái đã thay đổi. Hãy kiểm tra lại."
                        413, 507 -> "Vượt giới hạn kích thước hoặc dung lượng."
                        400, 401, 403 -> "Thông tin xác thực không hợp lệ hoặc đã hết hạn."
                        else -> "Không thể hoàn tất. Kiểm tra kết nối, khóa thiết bị và tính toàn vẹn dữ liệu."
                    })
                    failure?.invoke()
                }
            } finally { column.removeView(progress) }
        }
    }

    fun cancelTask() { job?.cancel(); job = null }

    private fun endSession() {
        sessions.current()?.takeIf { it.sessionId == sid }?.let { sessions.expire(it.refreshToken) }
    }

    fun home() {
        if (reauth) {
            column.removeAllViews()
            endSession()
            return
        }
        if (!active()) return
        page("Trung tâm bảo mật")
        button("Xác thực hai bước") { runTask { mfa(api.mfa().enabled) } }
        val prefs = requireContext().securityPrefs()
        val locked = prefs.getBoolean("lock.$uid", false)
        button(if (locked) "Tắt khóa ứng dụng" else "Bật khóa ứng dụng") {
            requireActivity().authenticate("Xác nhận khóa ứng dụng") {
                if (active()) {
                    prefs.edit().putBoolean("lock.$uid", !locked).commit()
                    home()
                }
            }
        }
        label("Tự khóa khi khởi động và sau 60 giây chạy nền.")
        button("Secure Vault") { vault.start() }
        button("Phiên đăng nhập") { runTask { devices() } }
        button("Hoạt động tài khoản") { audit("account", 0) }
        button("Nhật ký truy cập tài liệu") { audit("files", 0) }
        label("Quyền riêng tư AI", 19f)
        label(NOTICE)
        prefs.getString("warning", null)?.let { label(it) }
        button("Quay lại") { findNavController().popBackStack() }
    }

    private fun mfa(enabled: Boolean) {
        page(if (enabled) "Xác thực hai bước đang bật" else "Bật xác thực hai bước", true)
        label("Nếu mất cả thiết bị xác thực và mã khôi phục, bạn không thể tự khôi phục tài khoản.")
        val password = field("Mật khẩu")
        if (!enabled) {
            button("Tạo mã QR") {
                runTask {
                    val setup = api.enroll(mapOf("password" to password.text.toString()))
                    page("Quét bằng ứng dụng xác thực", true)
                    val matrix = QRCodeWriter().encode(setup.otpauthUri, BarcodeFormat.QR_CODE, 640, 640)
                    val pixels = IntArray(640*640) { if (matrix[it%640, it/640]) -16777216 else -1 }
                    picture(Bitmap.createBitmap(pixels, 640, 640, Bitmap.Config.ARGB_8888))
                    label("Khóa nhập tay (5 phút)\n" + setup.secret)
                    val code = field("Mã 6 chữ số")
                    button("Xác nhận và thoát mọi phiên") {
                        runTask {
                            codes(api.confirm(mapOf("enrollmentId" to setup.enrollmentId,
                                "code" to code.text.toString())), true)
                        }
                    }
                    button("Hủy") { home() }
                }
            }
        } else {
            val code = field("Mã xác thực hoặc khôi phục")
            fun body() = mapOf("password" to password.text.toString(), "code" to code.text.toString())
            button("Tạo lại mã khôi phục (chỉ dùng TOTP)") {
                runTask { codes(api.regenerate(body()), false) }
            }
            button("Tắt xác thực và thoát mọi phiên") {
                runTask { api.disable(body()); endSession() }
            }
        }
        button("Quay lại") { home() }
    }

    private fun codes(result: Codes, logout: Boolean) {
        reauth = logout || result.reauthRequired
        if (reauth) sessions.forgetPersisted()
        page("Lưu ngoại tuyến ngay", true)
        label("Chỉ hiển thị một lần. Mỗi mã dùng một lần. Không chia sẻ các mã này.")
        result.recoveryCodes.forEach { label(it) }
        button(if (reauth) "Đã lưu · Đăng nhập lại" else "Đã lưu") { home() }
    }

    private suspend fun devices() {
        val list = api.sessions()
        page("Phiên đang hoạt động")
        list.forEach { item ->
            label((item.deviceLabel ?: "Android") + (if (item.current) " · Máy này" else "") +
                "\nBắt đầu: ${Date(item.createdAt)}\nGần nhất: ${Date(item.lastSeenAt)}\nHết hạn: ${Date(item.expiresAt)}")
            button("Thu hồi phiên") {
                runTask {
                    api.revoke(item.id)
                    if (item.current || item.id == sid) endSession() else devices()
                }
            }
        }
        button("Quay lại") { home() }
    }

    private fun audit(scope: String, index: Int) {
        runTask {
            val log = api.audit(scope, index)
            page(if (scope == "files") "Truy cập tài liệu" else "Hoạt động tài khoản")
            if (scope == "files") label("Tải xuống ghi nhận lúc bắt đầu phản hồi, không xác nhận đã đọc.")
            if (log.items.isEmpty()) label("Chưa có hoạt động.")
            log.items.forEach {
                label(listOfNotNull("${Date(it.createdAt)} · ${it.action} · ${it.result}",
                    it.reasonCode, it.resourceId?.let { id -> "Tài liệu $id" },
                    it.actorId?.let { id -> "Người thực hiện $id" }, it.requestId).joinToString("\n"))
            }
            if (index > 0) button("Trang trước") { audit(scope, index - 1) }
            if (log.hasMore) button("Trang sau") { audit(scope, index + 1) }
            button("Quay lại") { home() }
        }
    }
}

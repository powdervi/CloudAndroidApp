package necom.eduvn.cloudfolder.ui.auth

import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.text.bold
import androidx.core.text.inSpans
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.databinding.FragmentAuthBinding
import necom.eduvn.cloudfolder.ui.common.Motion
import necom.eduvn.cloudfolder.ui.common.appChrome
import necom.eduvn.cloudfolder.ui.common.showSnackbar

// Đăng nhập / Đăng ký trên cùng một màn hình (segmented control). Lỗi nhập liệu hiện ở helper text
// của ô nhập; lỗi từ máy chủ hiện bằng Snackbar.
@AndroidEntryPoint
class AuthFragment : Fragment() {

    private var _binding: FragmentAuthBinding? = null
    private val binding get() = _binding!!
    private val viewModel: AuthViewModel by viewModels()

    private var registerMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.fadeThrough(this)
        registerMode = savedInstanceState?.getBoolean(KEY_REGISTER) ?: false
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentAuthBinding.inflate(inflater, container, false)
        binding.edtPassword.isSaveEnabled = false
        binding.edtConfirm.isSaveEnabled = false
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        (requireActivity() as necom.eduvn.cloudfolder.MainActivity).protectUntilDestroyed(viewLifecycleOwner)
        super.onViewCreated(view, savedInstanceState)
        binding.segment.check(if (registerMode) R.id.btnModeRegister else R.id.btnModeLogin)
        binding.segment.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) setMode(checkedId == R.id.btnModeRegister)
        }
        binding.tvSwitch.setOnClickListener {
            binding.segment.check(if (registerMode) R.id.btnModeLogin else R.id.btnModeRegister)
        }
        binding.btnSubmit.setOnClickListener { submit() }
        binding.edtPassword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE && !registerMode) { submit(); true } else false
        }
        binding.edtConfirm.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { submit(); true } else false
        }
        // Xóa thông báo lỗi khi người dùng sửa lại.
        listOf(binding.edtEmail to binding.emailLayout, binding.edtPassword to binding.passwordLayout, binding.edtConfirm to binding.confirmLayout)
            .forEach { (edit, layout) -> edit.doAfterTextChanged { layout.error = null } }
        setMode(registerMode)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.isLoading.collect(::setLoading) }
                launch {
                    viewModel.events.collect { event ->
                        when (event) {
                            AuthEvent.Factor -> {
                                binding.edtPassword.text?.clear()
                                val code = android.widget.EditText(requireContext()).apply {
                                    isSaveEnabled = false
                                    inputType = 129
                                }
                                com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                                    .setTitle("Mã xác thực hoặc mã khôi phục")
                                    .setView(code)
                                    .setPositiveButton("Xác nhận") { _, _ -> viewModel.verify(code.text.toString().trim()) }
                                    .setNegativeButton("Hủy", null).create().apply {
                                        window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                                        show()
                                    }
                            }
                            AuthEvent.LoggedIn, AuthEvent.Registered -> appChrome?.openMain()
                            is AuthEvent.Message -> showSnackbar(event.text.asString(requireContext()), long = true)
                        }
                    }
                }
            }
        }
    }

    private fun setMode(register: Boolean) {
        registerMode = register
        binding.confirmLayout.isVisible = register
        binding.tvHeadline.text = if (register) "Tạo tài khoản" else "Chào mừng trở lại"
        binding.tvSubtitle.text = if (register) "Miễn phí 5 GB để lưu và hỏi AI về tài liệu." else "Đăng nhập để mở thư mục của bạn."
        binding.btnSubmit.text = getString(if (register) R.string.sign_up else R.string.login)
        binding.passwordLayout.helperText = if (register) "12–72 byte UTF-8" else null
        binding.edtPassword.imeOptions = if (register) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_DONE
        val accent = requireContext().getColor(R.color.cf_accent_text)
        binding.tvSwitch.text = SpannableStringBuilder()
            .append(if (register) "Đã có tài khoản? " else "Chưa có tài khoản? ")
            .inSpans(ForegroundColorSpan(accent)) { bold { append(if (register) "Đăng nhập" else "Đăng ký") } }
        listOf(binding.emailLayout, binding.passwordLayout, binding.confirmLayout).forEach { it.error = null }
    }

    // Kiểm tra nhập liệu tại chỗ (báo ngay dưới ô), phần còn lại để ViewModel/Firebase xử lý.
    private fun submit() {
        val email = binding.edtEmail.text?.toString().orEmpty().trim()
        val password = binding.edtPassword.text?.toString().orEmpty()
        var valid = true
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            binding.emailLayout.error = "Email không hợp lệ"
            valid = false
        }
        if (password.isEmpty()) {
            binding.passwordLayout.error = "Vui lòng nhập mật khẩu"
            valid = false
        } else if (registerMode && password.toByteArray().size !in 12..72) {
            binding.passwordLayout.error = "Mật khẩu cần 12–72 byte UTF-8"
            valid = false
        }
        if (registerMode && binding.edtConfirm.text?.toString() != password) {
            binding.confirmLayout.error = "Mật khẩu nhập lại không khớp"
            valid = false
        }
        if (!valid) return
        if (registerMode) viewModel.register(email, password) else viewModel.login(email, password)
    }

    private fun setLoading(show: Boolean) {
        binding.loading.visibility = if (show) View.VISIBLE else View.INVISIBLE
        binding.btnSubmit.isEnabled = !show
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_REGISTER, registerMode)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private companion object {
        const val KEY_REGISTER = "registerMode"
    }
}

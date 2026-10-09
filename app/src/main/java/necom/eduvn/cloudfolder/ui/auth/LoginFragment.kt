package necom.eduvn.cloudfolder.ui.auth

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.databinding.FragmentLoginBinding
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class LoginFragment : Fragment() {

    private var _binding: FragmentLoginBinding? = null
    private val binding get() = _binding!!
    @Inject lateinit var repo: FirebaseRepository

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLoginBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.btnLogin.setOnClickListener { doLogin() }
    }

    private fun doLogin() {
        val email = binding.edtEmail.text?.toString()?.trim().orEmpty()
        val password = binding.edtPassword.text?.toString()?.trim().orEmpty()
        if (email.isEmpty() || password.isEmpty()) {
            Toast.makeText(requireContext(), "Vui lòng nhập email và mật khẩu", Toast.LENGTH_SHORT)
                .show()
            return
        }
        setLoading(true)
        repo.login(email, password) { success, message ->
            // Bỏ qua nếu view đã bị hủy trong lúc chờ đăng nhập.
            if (_binding == null) return@login
            setLoading(false)
            if (success) {
                findNavController().navigate(R.id.action_auth_to_dashboard)
            } else {
                Toast.makeText(requireContext(), message ?: "Đăng nhập thất bại", Toast.LENGTH_LONG)
                    .show()
            }
        }
    }

    private fun setLoading(show: Boolean) {
        binding.loading.visibility = if (show) View.VISIBLE else View.GONE
        binding.btnLogin.isEnabled = !show
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}


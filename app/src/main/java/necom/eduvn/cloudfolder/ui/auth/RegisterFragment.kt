package necom.eduvn.cloudfolder.ui.auth

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.widget.ViewPager2
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.databinding.FragmentRegisterBinding
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch

@AndroidEntryPoint
class RegisterFragment : Fragment() {

    private var _binding: FragmentRegisterBinding? = null
    private val binding get() = _binding!!
    @Inject lateinit var repo: FirebaseRepository

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentRegisterBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.btnRegister.setOnClickListener { doRegister() }
    }

    private fun doRegister() {
        val email = binding.edtEmail.text?.toString()?.trim().orEmpty()
        val password = binding.edtPassword.text?.toString()?.trim().orEmpty()
        if (email.isEmpty() || password.isEmpty()) {
            Toast.makeText(requireContext(), "Vui lòng nhập email và mật khẩu", Toast.LENGTH_SHORT)
                .show()
            return
        }
        if (password.length < 6) {
            Toast.makeText(requireContext(), "Mật khẩu tối thiểu 6 ký tự", Toast.LENGTH_SHORT)
                .show()
            return
        }
        setLoading(true)
        // Coroutine gắn với vòng đời view: tự hủy nếu người dùng rời màn hình trong lúc chờ.
        viewLifecycleOwner.lifecycleScope.launch {
            val result = repo.register(email, password)
            setLoading(false)
            result
                .onSuccess {
                    Toast.makeText(requireContext(), "Đăng ký thành công, hãy đăng nhập", Toast.LENGTH_SHORT)
                        .show()
                    requireParentFragment().view?.findViewById<ViewPager2>(R.id.viewPager)?.setCurrentItem(
                        0,
                        true
                    )
                }
                .onFailure {
                    Toast.makeText(requireContext(), it.localizedMessage ?: "Đăng ký thất bại", Toast.LENGTH_LONG)
                        .show()
                }
        }
    }

    private fun setLoading(show: Boolean) {
        binding.loading.visibility = if (show) View.VISIBLE else View.GONE
        binding.btnRegister.isEnabled = !show
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}


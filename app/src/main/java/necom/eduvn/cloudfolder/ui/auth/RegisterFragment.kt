package necom.eduvn.cloudfolder.ui.auth

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.viewpager2.widget.ViewPager2
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.databinding.FragmentRegisterBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class RegisterFragment : Fragment() {

    private var _binding: FragmentRegisterBinding? = null
    private val binding get() = _binding!!
    private val viewModel: AuthViewModel by viewModels()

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
        binding.btnRegister.setOnClickListener {
            viewModel.register(binding.edtEmail.text?.toString().orEmpty(), binding.edtPassword.text?.toString().orEmpty())
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.isLoading.collect(::setLoading) }
                launch {
                    viewModel.events.collect { event ->
                        when (event) {
                            AuthEvent.Registered -> {
                                Toast.makeText(requireContext(), "Đăng ký thành công, hãy đăng nhập", Toast.LENGTH_SHORT).show()
                                // Chuyển sang tab Đăng nhập
                                requireParentFragment().view?.findViewById<ViewPager2>(R.id.viewPager)?.setCurrentItem(0, true)
                            }
                            is AuthEvent.Message ->
                                Toast.makeText(requireContext(), event.text.asString(requireContext()), Toast.LENGTH_LONG).show()
                            AuthEvent.LoggedIn -> Unit
                        }
                    }
                }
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

package necom.eduvn.cloudfolder.ui.launcher

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.google.firebase.auth.FirebaseAuth
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.databinding.FragmentLauncherBinding

class LauncherFragment : Fragment() {

    private var _binding: FragmentLauncherBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLauncherBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val user = FirebaseAuth.getInstance().currentUser
        view.postDelayed({
            if (user == null) {
                findNavController().navigate(R.id.action_launcher_to_auth)
            } else {
                findNavController().navigate(R.id.action_launcher_to_dashboard)
            }
        }, 400)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}


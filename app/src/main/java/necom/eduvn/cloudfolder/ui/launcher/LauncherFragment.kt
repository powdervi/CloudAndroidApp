package necom.eduvn.cloudfolder.ui.launcher

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.databinding.FragmentLauncherBinding
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import necom.eduvn.cloudfolder.ui.common.Motion

@AndroidEntryPoint
class LauncherFragment : Fragment() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.fadeThrough(this)
    }

    private var _binding: FragmentLauncherBinding? = null
    private val binding get() = _binding!!
    @Inject lateinit var repo: FirebaseRepository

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
        val isLoggedIn = repo.currentUserId() != null
        view.postDelayed({
            if (!isLoggedIn) {
                findNavController().navigate(R.id.action_launcher_to_auth)
            } else {
                findNavController().navigate(R.id.action_launcher_to_dashboard)
            }
        }, 250)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}


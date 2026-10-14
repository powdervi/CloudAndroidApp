package necom.eduvn.cloudfolder.ui.trash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.databinding.FragmentTrashBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.ui.common.Motion
import necom.eduvn.cloudfolder.ui.common.showSnackbar

@AndroidEntryPoint
class TrashFragment : Fragment() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.sharedAxisX(this)
    }

    private var _binding: FragmentTrashBinding? = null
    private val binding get() = _binding!!
    private val viewModel: TrashViewModel by viewModels()

    private val adapter = TrashAdapter(
        onRestoreFolder = { folder -> viewModel.restoreFolder(folder) },
        onDeleteFolderForever = { folder -> confirmDeleteForever { viewModel.deleteFolderForever(folder) } },
        onRestoreFile = { file -> viewModel.restoreFile(file) },
        onDeleteFileForever = { file -> confirmDeleteForever { viewModel.deleteFileForever(file) } }
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTrashBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.recyclerTrash.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerTrash.adapter = adapter
        binding.btnBack.setOnClickListener { findNavController().popBackStack() }
        binding.btnEmptyTrash.setOnClickListener { confirmEmptyTrash() }

        if (viewModel.isLoggedOut()) {
            findNavController().popBackStack()
            return
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collect { state ->
                        adapter.submitList(state.items)
                        binding.btnEmptyTrash.isEnabled = state.items.isNotEmpty()
                        binding.emptyView.visibility =
                            if (!state.isLoading && state.items.isEmpty()) View.VISIBLE else View.GONE
                    }
                }
                launch {
                    viewModel.messages.collect { showSnackbar(it.asString(requireContext())) }
                }
            }
        }
    }

    private fun confirmDeleteForever(onConfirmed: () -> Unit) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.delete_forever)
            .setMessage(R.string.delete_forever_confirm)
            .setPositiveButton(R.string.yes) { _, _ -> onConfirmed() }
            .setNegativeButton(R.string.no, null)
            .show()
    }

    private fun confirmEmptyTrash() {
        if (viewModel.uiState.value.items.isEmpty()) return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.empty_trash)
            .setMessage(R.string.empty_trash_confirm)
            .setPositiveButton(R.string.yes) { _, _ -> viewModel.emptyTrash() }
            .setNegativeButton(R.string.no, null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

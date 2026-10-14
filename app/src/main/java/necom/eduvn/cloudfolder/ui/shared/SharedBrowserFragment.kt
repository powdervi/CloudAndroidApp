package necom.eduvn.cloudfolder.ui.shared

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.databinding.FragmentSharedBrowserBinding
import necom.eduvn.cloudfolder.ui.browser.FileFolderAdapter
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.ui.common.Motion
import necom.eduvn.cloudfolder.ui.common.showSnackbar

// Nội dung một thư mục người khác chia sẻ (chỉ xem): mở thư mục con, mở tệp ở trang chi tiết chỉ xem.
@AndroidEntryPoint
class SharedBrowserFragment : Fragment() {

    private var _binding: FragmentSharedBrowserBinding? = null
    private val binding get() = _binding!!
    private val viewModel: SharedBrowserViewModel by viewModels()

    private val adapter = FileFolderAdapter(
        onOpen = { open(it) },
        tagFor = { null }
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.sharedAxisX(this)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSharedBrowserBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.tvTitle.text = viewModel.folderName
        binding.btnBack.setOnClickListener { findNavController().popBackStack() }
        binding.recyclerItems.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerItems.adapter = adapter

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collect { state ->
                        adapter.submitList(state.items)
                        binding.progressBar.isVisible = state.isLoading
                        binding.emptyView.isVisible = !state.isLoading && state.items.isEmpty()
                    }
                }
                launch { viewModel.errors.collect { showSnackbar(it.asString(requireContext())) } }
            }
        }
    }

    private fun open(item: FileFolderItem) {
        when (item) {
            is FileFolderItem.FolderItem -> findNavController().navigate(
                R.id.action_sharedFolder_to_sharedFolder,
                bundleOf("folderId" to item.folder.id, "folderName" to item.folder.name)
            )
            is FileFolderItem.FileItem -> findNavController().navigate(
                R.id.action_global_fileDetail,
                bundleOf("fileId" to item.file.id, "readOnly" to true)
            )
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

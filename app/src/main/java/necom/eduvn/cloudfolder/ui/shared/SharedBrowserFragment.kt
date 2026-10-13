package necom.eduvn.cloudfolder.ui.shared

import android.content.Intent
import android.net.Uri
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
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.databinding.FragmentSharedBrowserBinding
import necom.eduvn.cloudfolder.ui.browser.FileFolderAdapter
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.ui.common.Motion

// Danh sách "Được chia sẻ với tôi" (folderId rỗng) và nội dung thư mục được chia sẻ, chỉ xem.
@AndroidEntryPoint
class SharedBrowserFragment : Fragment() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.sharedAxisX(this)
    }

    private var _binding: FragmentSharedBrowserBinding? = null
    private val binding get() = _binding!!
    private val viewModel: SharedBrowserViewModel by viewModels()

    private val adapter = FileFolderAdapter(
        onFolderClick = { folder -> openFolder(folder) },
        onFileClick = { file -> openFile(file) },
        onFileEdit = {},
        onFileDelete = {},
        onFileDownload = {},
        onItemMove = {},
        readOnly = true,
        subtitleFor = { item -> subtitleOf(item) }
    )

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSharedBrowserBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.tvTitle.text = if (viewModel.isRoot) "Được chia sẻ với tôi" else viewModel.folderName
        binding.tvEmpty.text = if (viewModel.isRoot) "Chưa có gì được chia sẻ với bạn" else "Trống"
        binding.btnBack.setOnClickListener { findNavController().popBackStack() }
        binding.recyclerItems.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerItems.adapter = adapter

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collect { state ->
                        adapter.submitList(state.items)
                        binding.progressBar.visibility = if (state.isLoading) View.VISIBLE else View.GONE
                        binding.emptyView.visibility =
                            if (!state.isLoading && state.items.isEmpty()) View.VISIBLE else View.GONE
                    }
                }
                launch {
                    viewModel.errors.collect {
                        Toast.makeText(requireContext(), it.asString(requireContext()), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun subtitleOf(item: FileFolderItem): String? {
        val id = when (item) {
            is FileFolderItem.FolderItem -> item.folder.id
            is FileFolderItem.FileItem -> item.file.id
        }
        return viewModel.uiState.value.subtitles[id]
    }

    private fun openFolder(folder: Folder) {
        val bundle = Bundle().apply {
            putString("folderId", folder.id)
            putString("folderName", folder.name)
        }
        findNavController().navigate(R.id.action_shared_to_shared, bundle)
    }

    private fun openFile(file: CloudFile) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(file.downloadUrl), file.mimeType.ifEmpty { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (ex: Exception) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(file.downloadUrl)))
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

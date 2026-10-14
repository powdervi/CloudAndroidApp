package necom.eduvn.cloudfolder.ui.shared

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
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
import necom.eduvn.cloudfolder.databinding.FragmentSharedHubBinding
import necom.eduvn.cloudfolder.ui.browser.FileFolderAdapter
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.ui.common.FileActionsSheet
import necom.eduvn.cloudfolder.ui.common.Motion
import necom.eduvn.cloudfolder.ui.common.showSnackbar
import necom.eduvn.cloudfolder.ui.share.ShareSheet

// Tab Chia sẻ. "Với tôi": mục người khác chia sẻ (chỉ xem; mở thư mục -> sharedFolderFragment,
// mở tệp -> chi tiết ở chế độ chỉ xem). "Tôi đã chia sẻ": mục của mình đang chia sẻ, ⋮ mở bảng chia sẻ để quản lý.
@AndroidEntryPoint
class SharedHubFragment : Fragment() {

    private var _binding: FragmentSharedHubBinding? = null
    private val binding get() = _binding!!
    private val viewModel: SharedHubViewModel by viewModels()

    private val withMeAdapter = FileFolderAdapter(
        onOpen = { openShared(it) },
        onMenu = { FileActionsSheet.show(this, REQUEST_ACTION, it, readOnly = true) },
        metaFor = { item -> viewModel.uiState.value.withMeFrom[item.key]?.let { "Từ: $it" } },
        tagFor = { "Chỉ xem" }
    )

    private val byMeAdapter = FileFolderAdapter(
        onOpen = { openMine(it) },
        onMenu = { ShareSheet.show(this, it) },
        metaFor = { item -> viewModel.uiState.value.byMeTo[item.key]?.let { "Với: $it" } },
        tagFor = { null }
    )

    private val saveFileContract = object : ActivityResultContracts.CreateDocument("*/*") {
        override fun createIntent(context: android.content.Context, input: String) =
            super.createIntent(context, input)
                .setType(viewModel.pendingDownload?.mimeType?.takeIf { it.isNotBlank() } ?: "*/*")
    }
    private val saveFileLauncher = registerForActivityResult(saveFileContract) { uri: Uri? ->
        val file = viewModel.pendingDownload ?: return@registerForActivityResult
        viewModel.pendingDownload = null
        uri?.let { viewModel.download(file, it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.fadeThrough(this)
        FileActionsSheet.listen(this, REQUEST_ACTION) { action, key ->
            val item = viewModel.uiState.value.withMe.firstOrNull { it.key == key } ?: return@listen
            when (action) {
                FileActionsSheet.Action.DOWNLOAD -> (item as? FileFolderItem.FileItem)?.let {
                    viewModel.pendingDownload = it.file
                    saveFileLauncher.launch(it.file.name)
                }
                FileActionsSheet.Action.INFO -> openShared(item)
                else -> Unit
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSharedHubBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.recyclerItems.layoutManager = LinearLayoutManager(requireContext())
        binding.segment.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) viewModel.setShowByMe(checkedId == R.id.btnByMe)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.uiState.collect(::render) }
                launch { viewModel.messages.collect { showSnackbar(it.asString(requireContext())) } }
            }
        }
    }

    private fun render(state: SharedHubUiState) {
        binding.btnWithMe.text = "Với tôi · ${state.withMe.size}"
        binding.btnByMe.text = "Tôi đã chia sẻ · ${state.byMe.size}"
        binding.segment.check(if (state.showByMe) R.id.btnByMe else R.id.btnWithMe)

        val adapter = if (state.showByMe) byMeAdapter else withMeAdapter
        if (binding.recyclerItems.adapter !== adapter) binding.recyclerItems.adapter = adapter
        val items = if (state.showByMe) state.byMe else state.withMe
        adapter.submitList(items)
        adapter.notifyItemRangeChanged(0, items.size)

        binding.progressBar.isVisible = state.isLoading
        binding.emptyView.isVisible = !state.isLoading && items.isEmpty()
        binding.tvEmptyTitle.text = if (state.showByMe) "Bạn chưa chia sẻ gì" else "Chưa có gì được chia sẻ với bạn"
        binding.tvEmptyHint.text = if (state.showByMe) "Mở ⋮ trên một tệp hoặc thư mục và chọn “Chia sẻ”."
        else "Khi ai đó chia sẻ tệp hoặc thư mục cho bạn, chúng sẽ hiện ở đây (chỉ xem)."
    }

    private fun openShared(item: FileFolderItem) {
        when (item) {
            is FileFolderItem.FolderItem -> findNavController().navigate(
                R.id.action_global_sharedFolder,
                bundleOf("folderId" to item.folder.id, "folderName" to item.folder.name)
            )
            is FileFolderItem.FileItem -> findNavController().navigate(
                R.id.action_global_fileDetail,
                bundleOf("fileId" to item.file.id, "readOnly" to true)
            )
        }
    }

    private fun openMine(item: FileFolderItem) {
        when (item) {
            is FileFolderItem.FolderItem -> findNavController().navigate(
                R.id.action_global_folder,
                bundleOf("folderId" to item.folder.id, "folderName" to item.folder.name)
            )
            is FileFolderItem.FileItem -> findNavController().navigate(
                R.id.action_global_fileDetail,
                bundleOf("fileId" to item.file.id)
            )
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private companion object {
        const val REQUEST_ACTION = "shared_hub_action"
    }
}

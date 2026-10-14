package necom.eduvn.cloudfolder.ui.home

import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.text.bold
import androidx.core.text.inSpans
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.upload.UploadState
import necom.eduvn.cloudfolder.databinding.FragmentHomeBinding
import necom.eduvn.cloudfolder.databinding.ItemRecentBinding
import necom.eduvn.cloudfolder.ui.add.AddNewSheet
import necom.eduvn.cloudfolder.ui.browser.FileFolderAdapter
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.ui.common.FileVisuals
import necom.eduvn.cloudfolder.ui.common.Motion
import necom.eduvn.cloudfolder.ui.common.appChrome
import necom.eduvn.cloudfolder.util.FormatUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Tab Trang chủ. Ô tìm kiếm -> Trợ lý AI; thanh dung lượng -> Thống kê; hàng "Đang tải lên" -> bảng Thêm mới
// (có hàng đợi); thẻ gần đây -> chi tiết tệp; ô thư mục -> duyệt thư mục; FAB -> bảng Thêm mới.
@AndroidEntryPoint
class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!
    private val viewModel: HomeViewModel by viewModels()

    private val recentAdapter = RecentAdapter { file -> openFile(file) }
    private val foldersAdapter = FileFolderAdapter(onOpen = { item ->
        if (item is FileFolderItem.FolderItem) {
            appChrome?.openFolder(item.folder.id, item.folder.name)
        }
    }).apply { gridMode = true }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.fadeThrough(this)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.recyclerRecent.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        binding.recyclerRecent.adapter = recentAdapter
        binding.recyclerFolders.layoutManager = GridLayoutManager(requireContext(), 2)
        binding.recyclerFolders.adapter = foldersAdapter

        binding.searchBox.setOnClickListener { findNavController().navigate(R.id.action_global_aiSearch) }
        binding.btnAi.setOnClickListener {
            findNavController().navigate(R.id.action_global_aiSearch, bundleOf("startWithAi" to true))
        }
        binding.btnStats.setOnClickListener { findNavController().navigate(R.id.action_global_statistics) }
        binding.progressStorage.setOnClickListener { findNavController().navigate(R.id.action_global_statistics) }
        binding.uploadRow.setOnClickListener { AddNewSheet.show(this, "", "") }
        binding.fabAdd.setOnClickListener { AddNewSheet.show(this, "", "") }
        binding.tvAvatar.setOnClickListener { selectTab(R.id.profile_graph) }
        binding.btnAllFolders.setOnClickListener { selectTab(R.id.files_graph) }
        binding.scroll.setOnScrollChangeListener { _: View, _: Int, y: Int, _: Int, oldY: Int ->
            if (y > oldY + 8) binding.fabAdd.shrink() else if (y < oldY - 8) binding.fabAdd.extend()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect(::render)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (viewModel.isLoggedOut()) appChrome?.openAuth()
    }

    private fun render(state: HomeUiState) {
        binding.tvDate.text = state.dateLine
        binding.tvGreeting.text = state.greeting
        binding.tvAvatar.text = state.avatarLetter

        // "234 KB / 5 GB đã dùng" — số đã dùng in đậm.
        val quota = FirebaseRepository.STORAGE_QUOTA_BYTES
        binding.tvStorage.text = SpannableStringBuilder()
            .bold { append(FormatUtils.shortSize(state.usedBytes)) }
            .inSpans(ForegroundColorSpan(requireContext().getColor(R.color.cf_text2))) {
                append(" / ${FormatUtils.shortSize(quota)} đã dùng")
            }
        // Dù dùng rất ít vẫn hiện một vạch nhỏ để thanh không trông như lỗi.
        val permille = (state.usedBytes * 1000 / quota).toInt()
        binding.progressStorage.setProgressCompat(if (state.usedBytes > 0) permille.coerceAtLeast(8) else 0, true)

        renderUploads(state)

        binding.tvOfflineBanner.isVisible = state.syncStatus?.isOffline == true
        state.syncStatus?.lastSyncedAt?.let {
            binding.tvOfflineBanner.text = "Đang offline — dữ liệu cập nhật lúc " +
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(it))
        }

        // Có tệp mới chèn vào đầu: cuộn về đầu, nếu không RecyclerView giữ nguyên thẻ cũ làm mốc và thẻ mới bị che.
        val firstChanged = recentAdapter.currentList.firstOrNull()?.id != state.recentFiles.firstOrNull()?.id
        recentAdapter.submitList(state.recentFiles) {
            if (firstChanged) _binding?.recyclerRecent?.scrollToPosition(0)
        }
        binding.recyclerRecent.isVisible = state.recentFiles.isNotEmpty()
        binding.tvRecentEmpty.isVisible = !state.isLoading && state.recentFiles.isEmpty()

        foldersAdapter.folderCounts = state.folderCounts
        foldersAdapter.submitList(state.rootFolders.take(MAX_FOLDERS).map { FileFolderItem.FolderItem(it) })
        binding.tvFoldersEmpty.isVisible = !state.isLoading && state.rootFolders.isEmpty()
        binding.btnAllFolders.isVisible = state.rootFolders.size > MAX_FOLDERS
    }

    private fun renderUploads(state: HomeUiState) {
        val uploads = state.uploads
        binding.uploadRow.isVisible = uploads.isNotEmpty()
        val first = uploads.firstOrNull() ?: return
        val running = first.state == UploadState.RUNNING
        binding.tvUploadName.text = if (running) "${first.fileName} · ${first.progress}%" else first.fileName
        binding.progressUpload.setProgressCompat(if (running) first.progress else 0, true)
        val waiting = uploads.drop(1).size
        binding.tvUploadMore.text = when {
            !running && !AddNewSheet.isOnline(requireContext()) -> "Đang chờ mạng" + if (waiting > 0) " · +$waiting tệp" else ""
            waiting > 0 -> "+$waiting tệp đang chờ"
            running -> "Đang tải lên"
            else -> "Đang chờ"
        }
    }

    private fun openFile(file: CloudFile) {
        findNavController().navigate(R.id.action_global_fileDetail, bundleOf("fileId" to file.id))
    }

    private fun selectTab(graphId: Int) {
        appChrome?.selectTab(graphId)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class RecentAdapter(private val onClick: (CloudFile) -> Unit) :
        ListAdapter<CloudFile, RecentAdapter.Holder>(object : DiffUtil.ItemCallback<CloudFile>() {
            override fun areItemsTheSame(oldItem: CloudFile, newItem: CloudFile) = oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: CloudFile, newItem: CloudFile) = oldItem == newItem
        }) {
        class Holder(val b: ItemRecentBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemRecentBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val file = getItem(position)
            holder.b.tvName.text = file.name
            holder.b.tvMeta.text = "${FormatUtils.shortSize(file.sizeBytes)} · ${FormatUtils.formatRelativeDay(file.createdAt)}"
            FileVisuals.bindPreview(holder.b.imgThumbnail, holder.b.tvType, file)
            holder.b.root.setOnClickListener { onClick(file) }
        }
    }

    private companion object {
        const val MAX_FOLDERS = 6
    }
}

package necom.eduvn.cloudfolder.ui.browser

import android.animation.ValueAnimator
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.sync.SyncStatus
import necom.eduvn.cloudfolder.databinding.FragmentFolderBrowserBinding
import necom.eduvn.cloudfolder.ui.add.AddNewSheet
import necom.eduvn.cloudfolder.ui.common.FileActionsSheet
import necom.eduvn.cloudfolder.ui.common.Motion
import necom.eduvn.cloudfolder.ui.common.appChrome
import necom.eduvn.cloudfolder.ui.common.showSnackbar
import necom.eduvn.cloudfolder.ui.common.showWithIcons
import necom.eduvn.cloudfolder.ui.move.MovePickerDialog
import necom.eduvn.cloudfolder.ui.share.ShareSheet
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Tab Tệp: "Tệp của tôi" và mọi thư mục con (destination filesFragment / folderDetailFragment).
// Fragment chỉ lo hiển thị, điều hướng, dialog và Activity Result; dữ liệu nằm ở FolderBrowserViewModel.
// Các thao tác dùng bảng chung: FileActionsSheet (⋮), ShareSheet, MovePickerDialog, AddNewSheet.
@AndroidEntryPoint
class FolderBrowserFragment : Fragment() {

    private var _binding: FragmentFolderBrowserBinding? = null
    private val binding get() = _binding!!
    private val viewModel: FolderBrowserViewModel by viewModels()

    private val adapter = FileFolderAdapter(
        onOpen = { item -> open(item) },
        onMenu = { item -> FileActionsSheet.show(this, REQUEST_ITEM_ACTION, item) },
        onToggleSelect = { item -> viewModel.toggleSelection(item) }
    )

    // Đang chọn nhiều mục thì nút Back của hệ thống chỉ thoát chế độ chọn.
    private val selectionBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = viewModel.clearSelection()
    }

    private val downloadTreeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            uri?.let(viewModel::downloadSelected)
        }

    // Truyền đúng mimeType cho hộp thoại lưu: nếu để "*/*", khi trùng tên hệ thống đặt "ten.txt (1)" làm mất đuôi.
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

    private var downloadDialog: AlertDialog? = null
    private var downloadProgressBar: ProgressBar? = null
    private var downloadPercentView: TextView? = null
    private var listAnimated = false
    private var skeletonPulse: ValueAnimator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (viewModel.isRoot) Motion.fadeThrough(this) else Motion.sharedAxisX(this)
        FileActionsSheet.listen(this, REQUEST_ITEM_ACTION) { action, key ->
            viewModel.findItem(key)?.let { handleAction(action, it) }
        }
        MovePickerDialog.listen(this, REQUEST_MOVE) { target ->
            viewModel.move(viewModel.pendingMove, target)
            viewModel.pendingMove = emptyList()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentFolderBrowserBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupHeader()
        setupSelection()
        binding.recyclerItems.adapter = adapter
        binding.fabAdd.setOnClickListener { AddNewSheet.show(this, viewModel.folderId, viewModel.folderName) }
        binding.btnEmptyUpload.setOnClickListener {
            AddNewSheet.show(this, viewModel.folderId, viewModel.folderName, AddNewSheet.START_UPLOAD)
        }
        binding.btnEmptyCamera.setOnClickListener {
            AddNewSheet.show(this, viewModel.folderId, viewModel.folderName, AddNewSheet.START_CAMERA)
        }
        // Cuộn xuống thì thu gọn nút "Thêm mới" thành nút vuông, cuộn lên thì mở rộng lại.
        binding.recyclerItems.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy > 8) binding.fabAdd.shrink() else if (dy < -8) binding.fabAdd.extend()
            }
        })

        // Kéo xuống: đồng bộ lại ngay với server.
        binding.swipeRefresh.setOnRefreshListener { viewModel.refresh() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.uiState.collect(::render) }
                launch { viewModel.events.collect(::handleEvent) }
                launch { viewModel.isRefreshing.collect { binding.swipeRefresh.isRefreshing = it } }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (viewModel.isLoggedOut()) appChrome?.openAuth()
    }

    // "Tệp của tôi": tiêu đề lớn, không có nút back. Thư mục con: back + tên thư mục.
    private fun setupHeader() {
        if (viewModel.isRoot) {
            binding.btnBack.isVisible = false
            binding.tvTitle.text = "Tệp của tôi"
            binding.tvTitle.setTextAppearance(R.style.TextAppearance_CF_HeadlineMedium)
            binding.tvTitle.setPadding(resources.getDimensionPixelSize(R.dimen.cf_title_inset), 0, 0, 0)
        } else {
            binding.tvTitle.text = viewModel.folderName
            binding.btnBack.setOnClickListener { findNavController().popBackStack() }
        }
        binding.btnSearch.setOnClickListener { viewModel.toggleSearch() }
        binding.edtSearch.doAfterTextChanged { viewModel.setQuery(it?.toString().orEmpty()) }
        binding.btnMore.setOnClickListener { showMoreMenu(it) }
        binding.chipSort.setOnClickListener { showSortMenu(it) }
        binding.chipSort.setOnCloseIconClickListener { showSortMenu(binding.chipSort) }
        binding.btnListView.setOnClickListener { viewModel.setGridMode(false) }
        binding.btnGridView.setOnClickListener { viewModel.setGridMode(true) }
    }

    private fun setupSelection() {
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, selectionBackCallback)
        binding.btnCloseSelection.setOnClickListener { viewModel.clearSelection() }
        binding.btnSelectAll.setOnClickListener { viewModel.selectAll() }
        binding.btnMoveSelected.setOnClickListener { viewModel.requestMove(viewModel.selectedItems()) }
        binding.btnDeleteSelected.setOnClickListener { confirmTrash(viewModel.selectedItems()) }
        binding.btnDownloadSelected.setOnClickListener {
            if (viewModel.selectedFileCount() == 0) showSnackbar("Chỉ tải xuống được tệp, hãy chọn ít nhất một tệp")
            else downloadTreeLauncher.launch(null)
        }
    }

    private fun render(state: FolderBrowserUiState) {
        applyLayoutMode(state.gridMode)
        adapter.folderCounts = state.folderCounts
        adapter.submitList(state.items)
        adapter.setSelection(state.selectedKeys)
        renderSelection(state.selectedKeys.size, allSelected = state.items.isNotEmpty() && state.selectedKeys.size == state.items.size)
        renderCrumbs(state.crumbs)
        renderSkeleton(state.isLoading)
        renderEmpty(state)
        if (!state.isLoading && state.items.isNotEmpty() && !listAnimated) {
            listAnimated = true
            Motion.animateListEntry(binding.recyclerItems)
        }
        binding.chipSort.text = state.sortType.label

        val wasSearchVisible = binding.searchLayout.isVisible
        binding.searchLayout.isVisible = state.isSearchVisible
        if (state.isSearchVisible && !wasSearchVisible) {
            binding.edtSearch.hint = if (viewModel.isRoot) "Tìm trong Tệp của tôi" else "Tìm trong ${viewModel.folderName}"
            binding.edtSearch.requestFocus()
        }
        if (!state.isSearchVisible && !binding.edtSearch.text.isNullOrEmpty()) binding.edtSearch.text?.clear()

        renderOffline(state.syncStatus)
        renderDownload(state.downloadPercent)
    }

    private fun applyLayoutMode(grid: Boolean) {
        binding.btnListView.isChecked = !grid
        binding.btnGridView.isChecked = grid
        val current = binding.recyclerItems.layoutManager
        if (grid && current !is GridLayoutManager) {
            binding.recyclerItems.layoutManager = GridLayoutManager(requireContext(), 2).apply {
                spanSizeLookup = adapter.spanSizeLookup()
            }
            val side = resources.getDimensionPixelSize(R.dimen.cf_grid_side)
            binding.recyclerItems.setPadding(side, 0, side, binding.recyclerItems.paddingBottom)
        } else if (!grid && (current == null || current is GridLayoutManager)) {
            binding.recyclerItems.layoutManager = LinearLayoutManager(requireContext())
            binding.recyclerItems.setPadding(0, 0, 0, binding.recyclerItems.paddingBottom)
        }
        adapter.gridMode = grid
    }

    // Chọn nhiều: thanh ngữ cảnh thay thanh tiêu đề, thanh thao tác hàng loạt thay thanh tab dưới.
    private fun renderSelection(count: Int, allSelected: Boolean) {
        val selecting = count > 0
        binding.titleRow.isVisible = !selecting
        binding.selectionBar.isVisible = selecting
        binding.batchBar.isVisible = selecting
        binding.tvSelectionCount.text = "$count đã chọn"
        // Đã chọn hết thì nút thành "Bỏ chọn" (ViewModel.selectAll() khi đó bỏ chọn tất cả).
        binding.btnSelectAll.text = if (allSelected) "Bỏ chọn" else "Chọn tất cả"
        if (selecting) binding.fabAdd.hide() else binding.fabAdd.show()
        selectionBackCallback.isEnabled = selecting
        appChrome?.setBottomNavSuppressed(selecting)
    }

    private fun renderCrumbs(crumbs: List<Crumb>) {
        binding.crumbsScroll.isVisible = crumbs.isNotEmpty()
        val container = binding.crumbsContainer
        container.removeAllViews()
        crumbs.forEachIndexed { index, crumb ->
            val last = index == crumbs.lastIndex
            if (index > 0) {
                container.addView(ImageView(requireContext()).apply {
                    setImageResource(R.drawable.ic_chevron_right)
                    imageTintList = requireContext().getColorStateList(R.color.cf_text2)
                    layoutParams = ViewGroup.LayoutParams(dp(18), dp(18))
                })
            }
            container.addView(TextView(requireContext()).apply {
                text = crumb.name
                setTextAppearance(R.style.TextAppearance_CF_BodyMedium)
                textSize = 14f
                setTextColor(requireContext().getColor(if (last) R.color.cf_text2 else R.color.cf_accent_text))
                setPadding(dp(4), dp(4), dp(4), dp(4))
                if (!last) setOnClickListener { openCrumb(crumb) }
            })
        }
        binding.crumbsScroll.post { _binding?.crumbsScroll?.fullScroll(View.FOCUS_RIGHT) }
    }

    private fun openCrumb(crumb: Crumb) {
        val nav = findNavController()
        if (crumb.folderId.isEmpty()) {
            // "Tệp của tôi": quay về đầu tab Tệp (nếu đang ở tab Tệp) hoặc chuyển sang tab Tệp.
            if (!nav.popBackStack(R.id.filesFragment, false)) appChrome?.selectTab(R.id.files_graph)
        } else {
            // Thư mục cha đã nằm ngay phía dưới trong back stack: lùi về đó thay vì mở thêm một màn hình.
            var steps = 0
            var entry = nav.previousBackStackEntry
            while (entry != null && steps < MAX_CRUMB_POPS && entry.destination.id == R.id.folderDetailFragment) {
                steps++
                if (entry.arguments?.getString("folderId") == crumb.folderId) {
                    repeat(steps) { nav.popBackStack() }
                    return
                }
                entry = previousEntry(nav, entry)
            }
            nav.navigate(R.id.action_global_folder, bundleOf("folderId" to crumb.folderId, "folderName" to crumb.name))
        }
    }

    // Mục ngay dưới [entry] trong back stack (NavController chỉ cho đọc back stack theo id đích),
    // tìm bằng cách so sánh với danh sách hiện có.
    @android.annotation.SuppressLint("RestrictedApi")
    private fun previousEntry(nav: androidx.navigation.NavController, entry: androidx.navigation.NavBackStackEntry) =
        nav.currentBackStack.value.let { stack -> stack.getOrNull(stack.indexOf(entry) - 1) }

    private fun renderEmpty(state: FolderBrowserUiState) {
        val empty = !state.isLoading && state.items.isEmpty()
        binding.emptyView.isVisible = empty
        if (!empty) return
        val searching = state.query.isNotBlank()
        binding.imgEmpty.setImageResource(if (searching) R.drawable.ic_search else R.drawable.ic_folder_open)
        binding.tvEmptyTitle.text = when {
            searching -> "Không tìm thấy “${state.query.trim()}”"
            viewModel.isRoot -> "Chưa có tệp nào"
            else -> "Thư mục này còn trống"
        }
        binding.tvEmptyHint.text = if (searching) "Thử từ khóa khác. Gõ không dấu cũng được: “mat troi” sẽ ra “mặt trời”."
        else "Tải tệp từ máy lên hoặc chụp ảnh tài liệu để bắt đầu."
        binding.emptyActions.isVisible = !searching
    }

    // Skeleton nhấp nháy trong lúc chờ dữ liệu lần đầu.
    private fun renderSkeleton(loading: Boolean) {
        binding.progressBar.isVisible = loading
        if (loading && skeletonPulse == null) skeletonPulse = Motion.pulse(binding.progressBar)
        if (!loading) {
            skeletonPulse?.cancel()
            skeletonPulse = null
        }
    }

    // Đang offline: dải thông báo dưới thanh tiêu đề, nút Thêm mới mờ đi (tải lên vẫn vào hàng chờ).
    private fun renderOffline(status: SyncStatus?) {
        val offline = status?.isOffline == true
        binding.tvOfflineBanner.isVisible = offline
        binding.fabAdd.alpha = if (offline) 0.45f else 1f
        if (!offline) return
        binding.tvOfflineBanner.text = status?.lastSyncedAt?.let {
            "Đang offline — dữ liệu cập nhật lúc " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(it))
        } ?: "Đang offline — chưa có dữ liệu đồng bộ"
    }

    private fun renderDownload(percent: Int?) {
        if (percent == null) {
            downloadDialog?.dismiss()
            downloadDialog = null
            return
        }
        if (downloadDialog == null) {
            val dialogView = layoutInflater.inflate(R.layout.dialog_upload_progress, null)
            downloadProgressBar = dialogView.findViewById<ProgressBar>(R.id.progressBar).apply { max = 100 }
            downloadPercentView = dialogView.findViewById(R.id.tvPercent)
            downloadDialog = MaterialAlertDialogBuilder(requireContext())
                .setTitle("Đang tải xuống…")
                .setView(dialogView)
                .setCancelable(false)
                .show()
        }
        downloadProgressBar?.progress = percent
        downloadPercentView?.text = "$percent%"
    }

    private fun handleEvent(event: FolderBrowserEvent) {
        when (event) {
            is FolderBrowserEvent.Message -> showSnackbar(event.text.asString(requireContext()))
            is FolderBrowserEvent.Trashed -> {
                val text = if (event.items.size == 1) "Đã chuyển “${event.items.first().name}” vào thùng rác"
                else "Đã chuyển ${event.items.size} mục vào thùng rác"
                showSnackbar(text, "Hoàn tác") { viewModel.undoTrash(event.items) }
            }
            is FolderBrowserEvent.PickMoveTarget -> {
                viewModel.pendingMove = event.items
                MovePickerDialog.show(
                    this,
                    REQUEST_MOVE,
                    count = event.items.size,
                    movingFolderIds = event.items.filterIsInstance<FileFolderItem.FolderItem>().map { it.folder.id },
                    currentFolderId = viewModel.folderId
                )
            }
        }
    }

    // ============ Thao tác trên một mục (từ bảng ⋮) ============

    private fun handleAction(action: FileActionsSheet.Action, item: FileFolderItem) {
        when (action) {
            FileActionsSheet.Action.SUMMARIZE -> (item as? FileFolderItem.FileItem)?.let { openChat(it.file, autoSummary = true) }
            FileActionsSheet.Action.ASK_AI -> (item as? FileFolderItem.FileItem)?.let { openChat(it.file, autoSummary = false) }
            FileActionsSheet.Action.RENAME -> showRenameDialog(item)
            FileActionsSheet.Action.DOWNLOAD -> (item as? FileFolderItem.FileItem)?.let { download(it.file) }
            FileActionsSheet.Action.MOVE -> viewModel.requestMove(listOf(item))
            FileActionsSheet.Action.SHARE -> ShareSheet.show(this, item)
            FileActionsSheet.Action.INFO -> open(item)
            FileActionsSheet.Action.DELETE -> confirmTrash(listOf(item))
        }
    }

    private fun open(item: FileFolderItem) {
        val nav = findNavController()
        when (item) {
            is FileFolderItem.FolderItem -> nav.navigate(
                if (viewModel.isRoot) R.id.action_global_folder else R.id.action_folderDetail_to_folderDetail,
                bundleOf("folderId" to item.folder.id, "folderName" to item.folder.name)
            )
            is FileFolderItem.FileItem -> nav.navigate(R.id.action_global_fileDetail, bundleOf("fileId" to item.file.id))
        }
    }

    private fun openChat(file: CloudFile, autoSummary: Boolean) {
        findNavController().navigate(
            R.id.action_global_documentChat,
            bundleOf("fileId" to file.id, "fileName" to file.name, "autoSummary" to autoSummary)
        )
    }

    private fun download(file: CloudFile) {
        viewModel.pendingDownload = file
        saveFileLauncher.launch(file.name)
    }

    private fun showRenameDialog(item: FileFolderItem) {
        val layout = if (item is FileFolderItem.FolderItem) R.layout.dialog_create_folder else R.layout.dialog_edit_file
        val editId = if (item is FileFolderItem.FolderItem) R.id.edtFolderName else R.id.edtFileName
        val input = layoutInflater.inflate(layout, null)
        val edtName: TextInputEditText = input.findViewById(editId)
        edtName.setText(item.name)
        // Chọn sẵn phần tên, giữ nguyên đuôi tệp.
        val dot = item.name.lastIndexOf('.')
        if (item is FileFolderItem.FileItem && dot > 0) edtName.setSelection(0, dot) else edtName.selectAll()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Đổi tên")
            .setView(input)
            .setPositiveButton("Lưu") { _, _ -> viewModel.rename(item, edtName.text?.toString().orEmpty()) }
            .setNegativeButton(R.string.cancel, null)
            .show()
        edtName.requestFocus()
    }

    private fun confirmTrash(items: List<FileFolderItem>) {
        if (items.isEmpty()) return
        val title = if (items.size == 1) "Xóa “${items.first().name}”?" else "Xóa ${items.size} mục?"
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setMessage("Mục sẽ được chuyển vào thùng rác và giữ trong 30 ngày.")
            .setPositiveButton("Xóa") { _, _ -> viewModel.trash(items) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ============ Menu ============

    private fun showMoreMenu(anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.menu.add(0, 1, 0, "Chọn nhiều").setIcon(R.drawable.ic_check_box)
        popup.menu.add(0, 2, 1, "Thùng rác").setIcon(R.drawable.ic_delete)
        popup.menu.add(0, 3, 2, "Thống kê").setIcon(R.drawable.ic_pie_chart)
        popup.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                // Chọn nhiều: bắt đầu bằng mục đầu tiên (giống nhấn giữ).
                1 -> viewModel.uiState.value.items.firstOrNull()?.let(viewModel::toggleSelection)
                    ?: showSnackbar("Thư mục chưa có mục nào để chọn")
                2 -> findNavController().navigate(R.id.action_global_trash)
                3 -> findNavController().navigate(R.id.action_global_statistics)
            }
            true
        }
        popup.showWithIcons()
    }

    private fun showSortMenu(anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        val current = viewModel.uiState.value.sortType
        SortType.entries.forEachIndexed { index, type ->
            popup.menu.add(0, index, index, type.label).apply {
                isCheckable = true
                isChecked = type == current
            }
        }
        popup.setOnMenuItemClickListener { menuItem ->
            viewModel.setSortType(SortType.entries[menuItem.itemId])
            true
        }
        popup.show()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroyView() {
        super.onDestroyView()
        appChrome?.setBottomNavSuppressed(false)
        skeletonPulse?.cancel()
        skeletonPulse = null
        listAnimated = false
        downloadDialog?.dismiss()
        downloadDialog = null
        _binding = null
    }

    private companion object {
        const val REQUEST_ITEM_ACTION = "browser_item_action"
        const val REQUEST_MOVE = "browser_move"
        const val MAX_CRUMB_POPS = 32
    }
}

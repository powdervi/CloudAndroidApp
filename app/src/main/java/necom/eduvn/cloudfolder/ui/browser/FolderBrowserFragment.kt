package necom.eduvn.cloudfolder.ui.browser

import android.Manifest
import android.animation.ValueAnimator
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.ui.common.showWithIcons
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.data.model.Share
import necom.eduvn.cloudfolder.data.sync.SyncStatus
import necom.eduvn.cloudfolder.data.upload.UploadInfo
import necom.eduvn.cloudfolder.data.upload.UploadState
import necom.eduvn.cloudfolder.databinding.FragmentFolderBrowserBinding
import necom.eduvn.cloudfolder.ui.common.Motion
import necom.eduvn.cloudfolder.util.FormatUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Màn hình duyệt thư mục, dùng cho cả thư mục gốc (destination dashboardFragment) lẫn
// thư mục con (destination folderDetailFragment). Fragment chỉ lo hiển thị, dialog và
// Activity Result; mọi xử lý dữ liệu nằm ở FolderBrowserViewModel.
@AndroidEntryPoint
class FolderBrowserFragment : Fragment() {

    private var _binding: FragmentFolderBrowserBinding? = null
    private val binding get() = _binding!!
    private val viewModel: FolderBrowserViewModel by viewModels()

    private val adapter = FileFolderAdapter(
        onFolderClick = { folder -> openFolder(folder) },
        onFileClick = { file -> openFile(file) },
        onFileEdit = { file -> showRenameDialog(R.string.edit_file, R.layout.dialog_edit_file, R.id.edtFileName, file.name) { viewModel.renameFile(file, it) } },
        onFileDelete = { file -> confirm(R.string.delete_file, R.string.delete_file_confirm) { viewModel.trashFile(file) } },
        onFileDownload = { file -> downloadFile(file) },
        onFolderEdit = { folder -> showRenameDialog(R.string.edit_folder, R.layout.dialog_create_folder, R.id.edtFolderName, folder.name) { viewModel.renameFolder(folder, it) } },
        onFolderDelete = { folder -> confirm(R.string.delete_folder, R.string.delete_folder_confirm) { viewModel.trashFolder(folder) } },
        onFileSummarize = { file -> viewModel.summarize(file) },
        onFileAskAi = { file -> openDocumentChat(file) },
        onItemMove = { item -> viewModel.requestMove(item) },
        onItemShare = { item -> showShareDialog(item) },
        subtitleFor = { item -> sharedSubtitle(item) },
        onToggleSelect = { item -> viewModel.toggleSelection(item) }
    )

    // Đang chọn nhiều mục thì nút Back của hệ thống chỉ thoát chế độ chọn.
    private val selectionBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = viewModel.clearSelection()
    }

    // Chọn thư mục để tải nhiều file đã chọn vào đó.
    private val downloadTreeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            uri?.let(viewModel::downloadSelected)
        }

    // Các dialog "đang xử lý" được dựng theo UiState, giữ tham chiếu để cập nhật/đóng.
    private var downloadDialog: AlertDialog? = null
    private var downloadProgressBar: ProgressBar? = null
    private var downloadPercentView: TextView? = null
    private var summarizingDialog: AlertDialog? = null
    private var downloadReceiver: BroadcastReceiver? = null

    // Hiệu ứng: danh sách chỉ chạy animation xuất hiện ở lần có dữ liệu đầu tiên; skeleton nhấp nháy khi tải.
    private var listAnimated = false
    private var skeletonPulse: ValueAnimator? = null

    // Xin quyền thông báo (Android 13+) để báo kết quả upload chạy nền; từ chối thì app vẫn upload bình thường.
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val filePicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri?.let {
                try {
                    requireContext().contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: SecurityException) {
                }
                upload(it)
            }
        }

    private val cameraLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != android.app.Activity.RESULT_OK) {
                Toast.makeText(requireContext(), "Đã hủy chụp", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            val photoUri = viewModel.pendingPhotoUri
            if (photoUri == null) {
                Toast.makeText(requireContext(), "Lỗi: Không tìm thấy đường dẫn ảnh", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            viewModel.pendingPhotoUri = null
            upload(photoUri)
        }

    // Truyền đúng mimeType của file cho hộp thoại lưu: nếu để "*/*", khi trùng tên hệ thống
    // sẽ đặt "ten.txt (1)" làm mất phần mở rộng.
    private val saveFileContract = object : ActivityResultContracts.CreateDocument("*/*") {
        override fun createIntent(context: android.content.Context, input: String) =
            super.createIntent(context, input)
                .setType(viewModel.pendingDownload?.mimeType?.takeIf { it.isNotBlank() } ?: "*/*")
    }

    private val saveFileLauncher =
        registerForActivityResult(saveFileContract) { uri: Uri? ->
            val file = viewModel.pendingDownload ?: return@registerForActivityResult
            viewModel.pendingDownload = null
            uri?.let { viewModel.download(file, it) }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.sharedAxisX(this)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentFolderBrowserBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupHeader()
        binding.recyclerItems.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerItems.adapter = adapter
        binding.fabAdd.setOnClickListener { showCreateMenu() }
        // Cuộn xuống thì thu gọn nút "Thêm mới" thành nút tròn, cuộn lên thì mở rộng lại.
        binding.recyclerItems.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy > 8) binding.fabAdd.shrink() else if (dy < -8) binding.fabAdd.extend()
            }
        })
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, selectionBackCallback)
        setupSelectionBar()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.uiState.collect(::render) }
                launch { viewModel.events.collect(::handleEvent) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (viewModel.isLoggedOut()) {
            if (viewModel.isRoot) findNavController().navigate(R.id.action_dashboard_to_auth)
            else findNavController().popBackStack()
        }
    }

    override fun onStop() {
        downloadReceiver?.let { requireContext().unregisterReceiver(it) }
        downloadReceiver = null
        super.onStop()
    }

    // Thư mục gốc: tiêu đề lớn "My Folders" + menu More; thư mục con: nút Back + tên thư mục.
    private fun setupHeader() {
        if (viewModel.isRoot) {
            binding.btnBack.visibility = View.GONE
            binding.tvGreeting.visibility = View.VISIBLE
            binding.tvTitle.text = getString(R.string.my_folders)
            binding.tvTitle.setTextAppearance(themeAttr(com.google.android.material.R.attr.textAppearanceHeadlineSmall))
            binding.edtSearch.hint = getString(R.string.search_folders)
            binding.btnMore.setOnClickListener { showMoreMenu(it) }
        } else {
            binding.btnMore.visibility = View.GONE
            binding.tvTitle.text = viewModel.folderName
            binding.edtSearch.hint = getString(R.string.search_files)
            binding.btnBack.setOnClickListener { findNavController().popBackStack() }
        }
        binding.btnSearch.setOnClickListener { viewModel.toggleSearch() }
        binding.edtSearch.doAfterTextChanged { viewModel.setQuery(it?.toString().orEmpty()) }
        binding.btnSort.setOnClickListener { showSortMenu(it) }
    }

    private fun render(state: FolderBrowserUiState) {
        adapter.submitList(state.items)
        adapter.setSelection(state.selectedKeys)
        renderSelection(state.selectedKeys.size)
        renderSkeleton(state.isLoading)
        if (!state.isLoading && state.items.isNotEmpty() && !listAnimated) {
            listAnimated = true
            Motion.animateListEntry(binding.recyclerItems)
        }
        binding.emptyView.visibility = if (!state.isLoading && state.items.isEmpty()) View.VISIBLE else View.GONE

        val wasSearchVisible = binding.searchLayout.visibility == View.VISIBLE
        binding.searchLayout.visibility = if (state.isSearchVisible) View.VISIBLE else View.GONE
        if (state.isSearchVisible && !wasSearchVisible) binding.edtSearch.requestFocus()
        if (!state.isSearchVisible && !binding.edtSearch.text.isNullOrEmpty()) binding.edtSearch.text?.clear()

        renderOfflineBanner(state.syncStatus)
        renderUploads(state.uploads)
        renderDownload(state.downloadPercent)
        renderSummarizing(state.isSummarizing)
    }

    // Đang chọn: thay hàng tiêu đề bằng thanh công cụ chọn nhiều và ẩn nút thêm mới.
    private fun renderSelection(count: Int) {
        val selecting = count > 0
        binding.titleRow.visibility = if (selecting) View.GONE else View.VISIBLE
        binding.selectionBar.visibility = if (selecting) View.VISIBLE else View.GONE
        binding.tvSelectionCount.text = "Đã chọn $count"
        if (selecting) binding.fabAdd.hide() else binding.fabAdd.show()
        selectionBackCallback.isEnabled = selecting
    }

    private fun setupSelectionBar() {
        binding.btnCloseSelection.setOnClickListener { viewModel.clearSelection() }
        binding.btnSelectAll.setOnClickListener { viewModel.selectAll() }
        binding.btnMoveSelected.setOnClickListener { viewModel.moveSelected() }
        binding.btnDeleteSelected.setOnClickListener {
            val count = viewModel.uiState.value.selectedKeys.size
            confirm("Xóa $count mục", "Chuyển $count mục đã chọn vào thùng rác?") { viewModel.trashSelected() }
        }
        binding.btnDownloadSelected.setOnClickListener {
            if (viewModel.selectedFileCount() == 0) {
                Toast.makeText(requireContext(), "Chỉ tải xuống được file, hãy chọn ít nhất một file", Toast.LENGTH_SHORT).show()
            } else {
                downloadTreeLauncher.launch(null)
            }
        }
    }

    // Đang offline thì cho người dùng biết dữ liệu hiển thị là bản lưu lúc nào.
    private fun renderOfflineBanner(status: SyncStatus?) {
        if (status == null || !status.isOffline) {
            binding.tvOfflineBanner.visibility = View.GONE
            return
        }
        binding.tvOfflineBanner.visibility = View.VISIBLE
        binding.tvOfflineBanner.text = status.lastSyncedAt?.let {
            "Đang offline — hiển thị dữ liệu cập nhật lúc " +
                SimpleDateFormat("HH:mm dd/MM", Locale.getDefault()).format(Date(it))
        } ?: "Đang offline — chưa có dữ liệu đồng bộ"
    }

    // Skeleton nhấp nháy trong lúc chờ dữ liệu lần đầu.
    private fun renderSkeleton(loading: Boolean) {
        binding.progressBar.visibility = if (loading) View.VISIBLE else View.GONE
        if (loading && skeletonPulse == null) skeletonPulse = Motion.pulse(binding.progressBar)
        if (!loading) {
            skeletonPulse?.cancel()
            skeletonPulse = null
        }
    }

    // Upload chạy nền nên không chặn màn hình bằng dialog, chỉ hiện một thẻ trạng thái + thanh tiến độ.
    private fun renderUploads(uploads: List<UploadInfo>) {
        binding.uploadsCard.visibility = if (uploads.isEmpty()) View.GONE else View.VISIBLE
        val running = uploads.filter { it.state == UploadState.RUNNING }
        binding.uploadProgress.isIndeterminate = running.isEmpty()
        if (running.isNotEmpty()) binding.uploadProgress.setProgressCompat(running.sumOf { it.progress } / running.size, true)
        binding.tvUploads.text = "Đang tải lên: " + uploads.joinToString(" · ") { upload ->
            if (upload.state == UploadState.RUNNING) "${upload.fileName} ${upload.progress}%" else "${upload.fileName} (đang chờ)"
        }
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
                .setTitle("Đang tải xuống...")
                .setView(dialogView)
                .setCancelable(false)
                .show()
        }
        downloadProgressBar?.progress = percent
        downloadPercentView?.text = "$percent%"
    }

    private fun renderSummarizing(isSummarizing: Boolean) {
        if (!isSummarizing) {
            summarizingDialog?.dismiss()
            summarizingDialog = null
        } else if (summarizingDialog == null) {
            summarizingDialog = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.ai_summarize)
                .setMessage(R.string.ai_summarizing)
                .setCancelable(false)
                .show()
        }
    }

    private fun handleEvent(event: FolderBrowserEvent) {
        when (event) {
            is FolderBrowserEvent.Message ->
                Toast.makeText(requireContext(), event.text.asString(requireContext()), Toast.LENGTH_LONG).show()
            is FolderBrowserEvent.ShowMovePicker -> showMovePicker(event.items, event.targets)
            is FolderBrowserEvent.ShowShares -> showSharesDialog(event.shares)
            is FolderBrowserEvent.ShowSummary ->
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.ai_summary_title)
                    .setMessage(event.summary)
                    .setPositiveButton(R.string.close, null)
                    .show()
        }
    }

    // ============ Menu ============

    private fun showMoreMenu(anchor: View) {
        val popupMenu = PopupMenu(requireContext(), anchor)
        popupMenu.menuInflater.inflate(R.menu.menu_dashboard, popupMenu.menu)
        popupMenu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_statistics -> findNavController().navigate(R.id.action_dashboard_to_statistics)
                R.id.action_trash -> findNavController().navigate(R.id.action_dashboard_to_trash)
                R.id.action_shared_with_me -> findNavController().navigate(R.id.action_dashboard_to_shared)
                R.id.action_ai_assistant -> findNavController().navigate(R.id.action_dashboard_to_aiSearch)
                R.id.action_logout -> {
                    viewModel.logout()
                    findNavController().navigate(R.id.action_dashboard_to_auth)
                }
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        popupMenu.showWithIcons()
    }

    private fun showSortMenu(anchor: View) {
        val popupMenu = PopupMenu(requireContext(), anchor)
        popupMenu.menuInflater.inflate(R.menu.menu_sort_file, popupMenu.menu)
        popupMenu.setOnMenuItemClickListener { item ->
            val type = when (item.itemId) {
                R.id.sort_name_asc -> SortType.NAME_ASC
                R.id.sort_name_desc -> SortType.NAME_DESC
                R.id.sort_date_newest -> SortType.DATE_NEWEST
                R.id.sort_date_oldest -> SortType.DATE_OLDEST
                R.id.sort_size_largest -> SortType.SIZE_LARGEST
                R.id.sort_size_smallest -> SortType.SIZE_SMALLEST
                else -> return@setOnMenuItemClickListener false
            }
            viewModel.setSortType(type)
            true
        }
        popupMenu.showWithIcons()
    }

    private fun showCreateMenu() {
        val menuView = LayoutInflater.from(requireContext()).inflate(R.layout.menu_create_options, null)
        val dialog = BottomSheetDialog(requireContext())
        dialog.setContentView(menuView)
        dialog.show()

        // Đóng menu trước khi mở hành động con, tránh menu còn nằm chồng bên dưới.
        menuView.findViewById<View>(R.id.optionUploadFile)?.setOnClickListener {
            dialog.dismiss()
            selectFile()
        }
        menuView.findViewById<View>(R.id.optionCreateFolder)?.setOnClickListener {
            dialog.dismiss()
            showCreateFolderDialog()
        }
        menuView.findViewById<View>(R.id.optionTakePhoto)?.setOnClickListener {
            dialog.dismiss()
            takePhoto()
        }
    }

    // ============ Dialog ============

    // moveAfter != null: mở từ bảng Di chuyển; Hủy thì quay lại bảng Di chuyển.
    private fun showCreateFolderDialog(moveAfter: List<FileFolderItem>? = null) {
        val input = layoutInflater.inflate(R.layout.dialog_create_folder, null)
        val edtName: TextInputEditText = input.findViewById(R.id.edtFolderName)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.create_folder))
            .setView(input)
            .setPositiveButton(R.string.ok) { _, _ -> viewModel.createFolder(edtName.text?.toString().orEmpty(), moveAfter) }
            .setNegativeButton(R.string.cancel) { _, _ -> moveAfter?.let { viewModel.requestMove(it) } }
            .show()
    }

    private fun showRenameDialog(title: Int, layout: Int, editTextId: Int, currentName: String, onConfirm: (String) -> Unit) {
        val input = layoutInflater.inflate(layout, null)
        val edtName: TextInputEditText = input.findViewById(editTextId)
        edtName.setText(currentName)
        edtName.selectAll()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setView(input)
            .setPositiveButton(R.string.ok) { _, _ -> onConfirm(edtName.text?.toString().orEmpty()) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirm(title: String, message: String, onConfirmed: () -> Unit) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.yes) { _, _ -> onConfirmed() }
            .setNegativeButton(R.string.no, null)
            .show()
    }

    private fun confirm(title: Int, message: Int, onConfirmed: () -> Unit) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.yes) { _, _ -> onConfirmed() }
            .setNegativeButton(R.string.no, null)
            .show()
    }

    private fun showMovePicker(items: List<FileFolderItem>, targets: List<MoveTarget>) {
        var selectedIndex = 0
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (items.size > 1) "Chuyển ${items.size} mục đến" else "Chọn nơi chuyển đến")
            .setSingleChoiceItems(targets.map { it.name }.toTypedArray(), 0) { _, which -> selectedIndex = which }
            .setPositiveButton("Chuyển") { _, _ -> viewModel.move(items, targets[selectedIndex].folderId) }
            .setNegativeButton("Hủy", null)
            // Tạo thư mục mới ngay trong bảng Di chuyển, tạo xong thì chuyển luôn item vào đó.
            .setNeutralButton("Thư mục mới +") { _, _ -> showCreateFolderDialog(moveAfter = items) }
            .show()
    }

    // ============ Chia sẻ ============

    private fun showShareDialog(item: FileFolderItem) {
        val name = when (item) {
            is FileFolderItem.FolderItem -> item.folder.name
            is FileFolderItem.FileItem -> item.file.name
        }
        val input = layoutInflater.inflate(R.layout.dialog_share, null)
        val edtEmail: TextInputEditText = input.findViewById(R.id.edtEmail)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Chia sẻ \"$name\"")
            .setMessage("Người nhận chỉ xem và tải xuống được, không sửa hay xóa được.")
            .setView(input)
            .setPositiveButton("Chia sẻ") { _, _ -> viewModel.share(item, edtEmail.text?.toString().orEmpty()) }
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton("Đã chia sẻ với...") { _, _ -> viewModel.showShares(item) }
            .show()
    }

    // Danh sách người đang được chia sẻ; bấm vào một người để gỡ chia sẻ.
    private fun showSharesDialog(shares: List<Share>) {
        if (shares.isEmpty()) {
            Toast.makeText(requireContext(), "Chưa chia sẻ cho ai", Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Đang chia sẻ với (bấm để gỡ)")
            .setItems(shares.map { it.sharedWithEmail }.toTypedArray()) { _, which ->
                val share = shares[which]
                confirm("Gỡ chia sẻ", "Gỡ quyền xem của ${share.sharedWithEmail}?") { viewModel.unshare(share) }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    // Đánh dấu mục đang được chia sẻ cho người khác ngay trên dòng phụ.
    private fun sharedSubtitle(item: FileFolderItem): String? = when (item) {
        is FileFolderItem.FolderItem -> item.folder.takeIf { it.sharedWith.isNotEmpty() }
            ?.let { "${FormatUtils.formatDate(it.createdAt)} · Đã chia sẻ" }
        is FileFolderItem.FileItem -> item.file.takeIf { it.sharedWith.isNotEmpty() }
            ?.let { "${FormatUtils.formatDate(it.createdAt)} | ${FormatUtils.readableSize(it.sizeBytes)} · Đã chia sẻ" }
    }

    // ============ Upload / chụp ảnh / tải xuống / mở ============

    private fun upload(uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        viewModel.upload(uri)
    }

    private fun selectFile() {
        filePicker.launch(
            arrayOf(
                "application/pdf",
                "application/msword",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/zip",
                "text/plain",
                "video/*",
                "image/*"
            )
        )
    }

    private fun takePhoto() {
        try {
            // Lưu ảnh vào thư mục Pictures riêng của app, chia sẻ cho app camera qua FileProvider.
            val storageDir = requireContext().getExternalFilesDir(Environment.DIRECTORY_PICTURES)
            val photoFile = java.io.File.createTempFile("IMG_${System.currentTimeMillis()}_", ".jpg", storageDir)
            val photoUri = FileProvider.getUriForFile(requireContext(), requireContext().packageName + ".provider", photoFile)
            viewModel.pendingPhotoUri = photoUri

            val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            cameraLauncher.launch(intent)
        } catch (e: Exception) {
            Toast.makeText(requireContext(), "Lỗi: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun downloadFile(file: CloudFile) {
        // Android 10+: để người dùng chọn nơi lưu qua Storage Access Framework.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            viewModel.pendingDownload = file
            try {
                saveFileLauncher.launch(file.name)
            } catch (ex: Exception) {
                Toast.makeText(requireContext(), "Lỗi mở file picker: ${ex.localizedMessage}", Toast.LENGTH_LONG).show()
            }
        } else {
            downloadFileWithDownloadManager(file)
        }
    }

    // Android 8-9: dùng DownloadManager của hệ thống, lưu thẳng vào thư mục Downloads.
    private fun downloadFileWithDownloadManager(file: CloudFile) {
        try {
            val downloadManager = requireContext().getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val request = DownloadManager.Request(Uri.parse(file.downloadUrl))
                .setTitle(file.name)
                .setDescription("Đang tải xuống...")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, file.name)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(true)
            val downloadId = downloadManager.enqueue(request)

            downloadReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != downloadId) return
                    Toast.makeText(requireContext(), R.string.file_downloaded, Toast.LENGTH_SHORT).show()
                    try {
                        requireContext().unregisterReceiver(this)
                    } catch (_: Exception) {
                    }
                    downloadReceiver = null
                }
            }
            ContextCompat.registerReceiver(
                requireContext(),
                downloadReceiver,
                IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                ContextCompat.RECEIVER_EXPORTED
            )
            Toast.makeText(requireContext(), "Đang tải xuống vào thư mục Downloads...", Toast.LENGTH_SHORT).show()
        } catch (ex: Exception) {
            Toast.makeText(requireContext(), "Lỗi tải xuống: ${ex.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun openFolder(folder: Folder) {
        val bundle = Bundle().apply {
            putString("folderId", folder.id)
            putString("folderName", folder.name)
        }
        val action = if (viewModel.isRoot) R.id.action_dashboard_to_folderDetail else R.id.action_folderDetail_to_folderDetail
        findNavController().navigate(action, bundle)
    }

    private fun openDocumentChat(file: CloudFile) {
        val bundle = Bundle().apply {
            putString("fileId", file.id)
            putString("fileName", file.name)
        }
        findNavController().navigate(R.id.action_global_documentChat, bundle)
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
        skeletonPulse?.cancel()
        skeletonPulse = null
        listAnimated = false
        // Đóng dialog đang mở để không rò rỉ window; UiState sẽ dựng lại khi view được tạo lại.
        downloadDialog?.dismiss()
        downloadDialog = null
        summarizingDialog?.dismiss()
        summarizingDialog = null
        _binding = null
    }
}

// Đọc một style (ví dụ textAppearance) từ theme hiện tại.
private fun Fragment.themeAttr(attr: Int): Int {
    val value = android.util.TypedValue()
    requireContext().theme.resolveAttribute(attr, value, true)
    return value.resourceId
}

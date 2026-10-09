package necom.eduvn.cloudfolder.ui.folder

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.firebase.firestore.ListenerRegistration
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.databinding.FragmentFolderDetailBinding
import necom.eduvn.cloudfolder.ui.dashboard.FileFolderAdapter
import necom.eduvn.cloudfolder.ui.dashboard.FileFolderItem
import java.io.InputStream
import java.io.OutputStream
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class FolderDetailFragment : Fragment() {

    private var _binding: FragmentFolderDetailBinding? = null
    private val binding get() = _binding!!
    @Inject lateinit var repo: FirebaseRepository
    @Inject lateinit var gemini: necom.eduvn.cloudfolder.data.ai.GeminiService
    private val adapter = FileFolderAdapter(
        onFolderClick = { folder -> openFolder(folder) },
        onFileClick = { file -> openFile(file) },
        onFileEdit = { file -> showEditFileDialog(file) },
        onFileDelete = { file -> showDeleteConfirmDialog(file) },
        onFileDownload = { file -> downloadFile(file) },
        onFolderEdit = { folder -> showEditFolderDialog(folder) },
        onFolderDelete = { folder -> showDeleteFolderConfirmDialog(folder) },
        onFileSummarize = { file -> showSummarizeDialog(file) },
        onItemMove = { item -> showMovePickerDialog(item) }
    )
    private var fileListener: ListenerRegistration? = null
    private var folderListener: ListenerRegistration? = null
    private var downloadReceiver: BroadcastReceiver? = null
    private var currentDownloadFile: CloudFile? = null
    private var allFiles: List<CloudFile> = emptyList()
    private var allFolders: List<Folder> = emptyList()
    private var currentSortType: SortType = SortType.DATE_NEWEST
    private var isSearchVisible = false
    private var currentFolderId: String = ""

    enum class SortType {
        NAME_ASC, NAME_DESC, DATE_NEWEST, DATE_OLDEST, SIZE_LARGEST, SIZE_SMALLEST
    }

    private val filePicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri?.let {
                try {
                    requireContext().contentResolver.takePersistableUriPermission(
                        it,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: SecurityException) {
                }
                uploadFile(it)
            }
        }

    // Launcher để chọn thư mục lưu file
    private val saveFileLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument()) { uri: Uri? ->
            uri?.let { destinationUri ->
                currentDownloadFile?.let { file ->
                    downloadFileToUri(file, destinationUri)
                }
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentFolderDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        currentFolderId = arguments?.getString("folderId").orEmpty()
        val folderName = arguments?.getString("folderName").orEmpty()
        binding.tvFolderName.text = folderName
        binding.btnBack.setOnClickListener { findNavController().popBackStack() }

        setupSearch()
        setupSort()
        binding.recyclerFiles.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerFiles.adapter = adapter

        binding.fabUpload.setOnClickListener {
            showCreateMenu()
        }
    }

    override fun onStart() {
        super.onStart()
        if (repo.currentUserId() == null) {
            findNavController().popBackStack()
            return
        }
        
        // Listen folders in current folder
        folderListener = repo.listenFolders(currentFolderId) { folders, error ->
            if (error != null) {
                Toast.makeText(requireContext(), error, Toast.LENGTH_LONG).show()
                return@listenFolders
            }
            allFolders = folders
            updateList()
        }
        
        // Listen files in current folder
        fileListener = repo.listenFiles(currentFolderId) { files, error ->
            if (error != null) {
                Toast.makeText(requireContext(), error, Toast.LENGTH_LONG).show()
                return@listenFiles
            }
            allFiles = files
            updateList()
        }
    }

    override fun onStop() {
        fileListener?.remove()
        fileListener = null
        folderListener?.remove()
        folderListener = null
        downloadReceiver?.let {
            requireContext().unregisterReceiver(it)
        }
        downloadReceiver = null
        super.onStop()
    }

    private fun setupSearch() {
        binding.btnSearch.setOnClickListener {
            isSearchVisible = !isSearchVisible
            binding.searchLayout.visibility = if (isSearchVisible) View.VISIBLE else View.GONE
            if (!isSearchVisible) {
                binding.edtSearch.text?.clear()
                filterAndSort()
            } else {
                binding.edtSearch.requestFocus()
            }
        }

        binding.edtSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                filterAndSort()
            }
        })
    }

    private fun setupSort() {
        binding.btnSort.setOnClickListener { view ->
            val popupMenu = PopupMenu(requireContext(), view)
            popupMenu.menuInflater.inflate(R.menu.menu_sort_file, popupMenu.menu)
            popupMenu.setOnMenuItemClickListener { item ->
                currentSortType = when (item.itemId) {
                    R.id.sort_name_asc -> SortType.NAME_ASC
                    R.id.sort_name_desc -> SortType.NAME_DESC
                    R.id.sort_date_newest -> SortType.DATE_NEWEST
                    R.id.sort_date_oldest -> SortType.DATE_OLDEST
                    R.id.sort_size_largest -> SortType.SIZE_LARGEST
                    R.id.sort_size_smallest -> SortType.SIZE_SMALLEST
                    else -> currentSortType
                }
                filterAndSort()
                true
            }
            popupMenu.show()
        }
    }

    private fun filterAndSort() {
        val query = binding.edtSearch.text?.toString()?.lowercase() ?: ""
        var filteredFolders = allFolders
        var filteredFiles = allFiles

        // Filter by search query
        // Sort folders
        if (query.isNotEmpty()) {
            filteredFolders = allFolders.filter {
                it.name.lowercase().contains(query)
            }
            filteredFiles = allFiles.filter {
                it.name.lowercase().contains(query) ||
                it.mimeType.lowercase().contains(query) ||
                it.extractedText.lowercase().contains(query)
            }
        }

        // Sort folders
        filteredFolders = when (currentSortType) {
            SortType.NAME_ASC -> filteredFolders.sortedBy { it.name.lowercase() }
            SortType.NAME_DESC -> filteredFolders.sortedByDescending { it.name.lowercase() }
            SortType.DATE_NEWEST -> filteredFolders.sortedByDescending { it.createdAt }
            SortType.DATE_OLDEST -> filteredFolders.sortedBy { it.createdAt }
            else -> filteredFolders
        }

        // Sort files
        filteredFiles = when (currentSortType) {
            SortType.NAME_ASC -> filteredFiles.sortedBy { it.name.lowercase() }
            SortType.NAME_DESC -> filteredFiles.sortedByDescending { it.name.lowercase() }
            SortType.DATE_NEWEST -> filteredFiles.sortedByDescending { it.createdAt }
            SortType.DATE_OLDEST -> filteredFiles.sortedBy { it.createdAt }
            SortType.SIZE_LARGEST -> filteredFiles.sortedByDescending { it.sizeBytes }
            SortType.SIZE_SMALLEST -> filteredFiles.sortedBy { it.sizeBytes }
        }

        // Combine: folders first, then files
        val combined = mutableListOf<FileFolderItem>()
        combined.addAll(filteredFolders.map { FileFolderItem.FolderItem(it) })
        combined.addAll(filteredFiles.map { FileFolderItem.FileItem(it) })

        adapter.submitList(combined)
        binding.emptyView.visibility = if (combined.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun updateList() {
        filterAndSort()
    }

    private fun showCreateMenu() {
        val menuView = LayoutInflater.from(requireContext())
            .inflate(R.layout.menu_create_options, null)
        
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setView(menuView)
            .setCancelable(true)
            .show()

        // Màn hình này chưa hỗ trợ chụp ảnh: ẩn đi thay vì để một nút bấm không có tác dụng.
        menuView.findViewById<View>(R.id.optionTakePhoto)?.visibility = View.GONE
        // Đóng menu trước khi mở hành động con, tránh menu còn nằm chồng bên dưới.
        menuView.findViewById<View>(R.id.optionUploadFile)?.setOnClickListener {
            dialog.dismiss()
            selectFile()
        }
        menuView.findViewById<View>(R.id.optionCreateFolder)?.setOnClickListener {
            dialog.dismiss()
            showCreateFolderDialog()
        }
    }

    private fun selectFile() {
        val mimeTypes = arrayOf(
            "application/pdf",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/zip",
            "text/plain",
            "video/*",
            "image/*"
        )
        filePicker.launch(mimeTypes)
    }

    // --- COPY ĐOẠN NÀY VÀO CUỐI FolderDetailFragment.kt ---

    // 1. Hàm tạo folder nâng cấp
    // --- COPY VÀO CUỐI FolderDetailFragment.kt ---

    // 1. Hàm tạo folder (Logic cho màn hình chi tiết: dùng currentFolderId)
    private fun showCreateFolderDialog(itemToMove: Any? = null, onSuccess: (() -> Unit)? = null) {
        val input = layoutInflater.inflate(R.layout.dialog_create_folder, null)
        val edtName: com.google.android.material.textfield.TextInputEditText = input.findViewById(R.id.edtFolderName)

        com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.create_folder))
            .setView(input)
            .setPositiveButton(R.string.ok) { dialog, _ ->
                val name = edtName.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    android.widget.Toast.makeText(requireContext(), "Tên trống!", android.widget.Toast.LENGTH_SHORT).show()
                    onSuccess?.invoke()
                } else {
                    // QUAN TRỌNG: Ở màn hình này, parentId chính là currentFolderId (biến lưu ID thư mục đang xem)
                    // Hãy thay 'currentFolderId' bằng tên biến thực tế trong file của bạn (ví dụ: args.folderId hoặc viewModel.folderId)
                    // Nếu không tìm thấy biến, hãy nhìn lên hàm onStart() xem bạn load folder bằng ID nào.
                    val parentId = arguments?.getString("folderId") ?: ""

                    repo.createFolder(name, parentId) { success, msg, newId ->
                        if (success) {
                            if (itemToMove != null && newId != null) {
                                performMove(itemToMove, newId)
                            } else {
                                android.widget.Toast.makeText(requireContext(), R.string.folder_created, android.widget.Toast.LENGTH_SHORT).show()
                                onSuccess?.invoke()
                            }
                        } else {
                            android.widget.Toast.makeText(requireContext(), msg ?: "Lỗi", android.widget.Toast.LENGTH_LONG).show()
                            onSuccess?.invoke()
                        }
                    }
                }
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel) { dialog, _ ->
                dialog.dismiss()
                onSuccess?.invoke()
            }
            .show()
    }

    // 2. Hàm hiển thị danh sách di chuyển
    private fun showMovePickerDialog(itemToMove: Any) {
        android.widget.Toast.makeText(requireContext(), "Đang tải danh sách...", android.widget.Toast.LENGTH_SHORT).show()

        repo.getAllFolders { allFolders ->
            val targetFolders = ArrayList<Pair<String, String>>()
            targetFolders.add(Pair("", "Thư mục gốc (Root)"))

            val itemToMoveId = if (itemToMove is Folder) itemToMove.id else ""
            // Lọc bỏ chính nó
            targetFolders.addAll(allFolders.filter { it.id != itemToMoveId }.map { Pair(it.id, it.name) })

            val folderNames = targetFolders.map { it.second }.toTypedArray()
            var selectedIndex = 0

            com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle("Chọn nơi chuyển đến")
                .setSingleChoiceItems(folderNames, 0) { _, which ->
                    selectedIndex = which
                }
                .setPositiveButton("Chuyển") { dialog, _ ->
                    val targetFolderId = targetFolders[selectedIndex].first
                    performMove(itemToMove, targetFolderId)
                    dialog.dismiss()
                }
                .setNegativeButton("Hủy", null)
                .setNeutralButton("Thư mục mới +") { dialog, _ ->
                    showCreateFolderDialog(itemToMove = itemToMove, onSuccess = {
                        showMovePickerDialog(itemToMove)
                    })
                }
                .show()
        }
    }

    // 3. Hàm thực hiện di chuyển
    private fun performMove(item: Any, newParentId: String) {
        if (item is CloudFile) {
            repo.moveFile(item.id, newParentId) { success, msg ->
                if (success) android.widget.Toast.makeText(requireContext(), "Đã chuyển tệp", android.widget.Toast.LENGTH_SHORT).show()
                else android.widget.Toast.makeText(requireContext(), "Lỗi: $msg", android.widget.Toast.LENGTH_SHORT).show()
            }
        } else if (item is Folder) {
            repo.moveFolder(item.id, newParentId) { success, msg ->
                if (success) android.widget.Toast.makeText(requireContext(), "Đã chuyển thư mục", android.widget.Toast.LENGTH_SHORT).show()
                else android.widget.Toast.makeText(requireContext(), "Lỗi: $msg", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    private fun uploadFile(uri: Uri) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_upload_progress, null)
        val progressBar = dialogView.findViewById<ProgressBar>(R.id.progressBar)
        val percentView = dialogView.findViewById<TextView>(R.id.tvPercent)
        progressBar.max = 100

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.upload_file))
            .setView(dialogView)
            .setCancelable(false)
            .create()
        dialog.show()

        repo.uploadFile(
            requireContext(),
            currentFolderId,
            uri,
            onProgress = { percent ->
                progressBar.progress = percent
                percentView.text = "$percent%"
            },
            onResult = { success, message ->
                dialog.dismiss()
                if (success) {
                    Toast.makeText(requireContext(), R.string.upload_success, Toast.LENGTH_SHORT)
                        .show()
                } else {
                    Toast.makeText(
                        requireContext(),
                        message ?: getString(R.string.upload_failed),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        )
    }

    private fun openFolder(folder: Folder) {
        val bundle = Bundle().apply {
            putString("folderId", folder.id)
            putString("folderName", folder.name)
        }
        findNavController().navigate(R.id.action_folderDetail_to_folderDetail, bundle)
    }

    private fun openFile(file: CloudFile) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(file.downloadUrl), file.mimeType.ifEmpty { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (ex: ActivityNotFoundException) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(file.downloadUrl)))
        }
    }

    private fun showEditFileDialog(file: CloudFile) {
        val input = layoutInflater.inflate(R.layout.dialog_edit_file, null)
        val edtName: TextInputEditText = input.findViewById(R.id.edtFileName)
        edtName.setText(file.name)
        edtName.selectAll()
        
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.edit_file))
            .setView(input)
            .setPositiveButton(R.string.ok) { dialog, _ ->
                val newName = edtName.text?.toString()?.trim().orEmpty()
                if (newName.isEmpty()) {
                    Toast.makeText(requireContext(), R.string.file_name_cannot_empty, Toast.LENGTH_SHORT)
                        .show()
                } else {
                    repo.updateFileName(file.id, newName) { success, message ->
                        if (success) {
                            Toast.makeText(requireContext(), R.string.file_updated, Toast.LENGTH_SHORT)
                                .show()
                        } else {
                            Toast.makeText(
                                requireContext(),
                                message ?: "Lỗi cập nhật file",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel) { dialog, _ -> dialog.dismiss() }
            .show()
    }

    private fun showDeleteConfirmDialog(file: CloudFile) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.delete_file))
            .setMessage(R.string.delete_file_confirm)
            .setPositiveButton(R.string.yes) { dialog, _ ->
                repo.trashFile(file) { success, message ->
                    if (success) {
                        Toast.makeText(requireContext(), R.string.moved_to_trash, Toast.LENGTH_SHORT)
                            .show()
                    } else {
                        Toast.makeText(
                            requireContext(),
                            message ?: "Lỗi xóa file",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                dialog.dismiss()
            }
            .setNegativeButton(R.string.no) { dialog, _ -> dialog.dismiss() }
            .show()
    }

    private fun downloadFile(file: CloudFile) {
        currentDownloadFile = file
        
        // Sử dụng Storage Access Framework để cho phép người dùng chọn thư mục lưu
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android 10+ - Sử dụng SAF để chọn thư mục lưu
            try {
                val mimeType = file.mimeType.ifEmpty { "application/octet-stream" }
                saveFileLauncher.launch(file.name)
            } catch (ex: Exception) {
                Toast.makeText(
                    requireContext(),
                    "Lỗi mở file picker: ${ex.localizedMessage}",
                    Toast.LENGTH_LONG
                ).show()
            }
        } else {
            // Android 9 trở xuống - Sử dụng DownloadManager với thư mục Downloads
            downloadFileWithDownloadManager(file)
        }
    }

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

            // Đăng ký receiver để thông báo khi download hoàn thành
            downloadReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val id = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
                    if (id == downloadId.toLong()) {
                        Toast.makeText(requireContext(), R.string.file_downloaded, Toast.LENGTH_SHORT)
                            .show()
                        downloadReceiver?.let {
                            try {
                                requireContext().unregisterReceiver(it)
                            } catch (_: Exception) {
                            }
                        }
                        downloadReceiver = null
                    }
                }
            }
            requireContext().registerReceiver(
                downloadReceiver,
                IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                Context.RECEIVER_EXPORTED
            )

            Toast.makeText(requireContext(), "Đang tải xuống vào thư mục Downloads...", Toast.LENGTH_SHORT).show()
        } catch (ex: Exception) {
            Toast.makeText(
                requireContext(),
                "Lỗi tải xuống: ${ex.localizedMessage}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun downloadFileToUri(file: CloudFile, destinationUri: Uri) {
        // Hiển thị dialog progress
        val dialogView = layoutInflater.inflate(R.layout.dialog_upload_progress, null)
        val progressBar = dialogView.findViewById<ProgressBar>(R.id.progressBar)
        val percentView = dialogView.findViewById<TextView>(R.id.tvPercent)
        progressBar.max = 100

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("Đang tải xuống...")
            .setView(dialogView)
            .setCancelable(false)
            .create()
        dialog.show()

        // Download file trong background coroutine
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val url = java.net.URL(file.downloadUrl)
                val connection = url.openConnection()
                connection.connect()

                val inputStream: InputStream = connection.getInputStream()
                val outputStream: OutputStream? = requireContext().contentResolver.openOutputStream(destinationUri)

                if (outputStream == null) {
                    withContext(Dispatchers.Main) {
                        dialog.dismiss()
                        Toast.makeText(requireContext(), "Không thể tạo file tại vị trí đã chọn", Toast.LENGTH_LONG).show()
                    }
                    return@launch
                }

                val contentLength = connection.contentLength
                var downloaded = 0
                val buffer = ByteArray(8192)
                var bytesRead: Int

                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    outputStream.write(buffer, 0, bytesRead)
                    downloaded += bytesRead

                    if (contentLength > 0) {
                        val progress = (downloaded * 100 / contentLength).toInt()
                        withContext(Dispatchers.Main) {
                            progressBar.progress = progress
                            percentView.text = "$progress%"
                        }
                    }
                }

                outputStream.close()
                inputStream.close()

                withContext(Dispatchers.Main) {
                    dialog.dismiss()
                    Toast.makeText(requireContext(), R.string.file_downloaded, Toast.LENGTH_SHORT).show()
                }
            } catch (ex: Exception) {
                withContext(Dispatchers.Main) {
                    dialog.dismiss()
                    Toast.makeText(
                        requireContext(),
                        "Lỗi tải xuống: ${ex.localizedMessage}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showEditFolderDialog(folder: Folder) {
        val input = layoutInflater.inflate(R.layout.dialog_create_folder, null)
        val edtName: TextInputEditText = input.findViewById(R.id.edtFolderName)
        edtName.setText(folder.name)
        edtName.selectAll()
        
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.edit_folder))
            .setView(input)
            .setPositiveButton(R.string.ok) { dialog, _ ->
                val newName = edtName.text?.toString()?.trim().orEmpty()
                if (newName.isEmpty()) {
                    Toast.makeText(requireContext(), "Tên folder không được để trống", Toast.LENGTH_SHORT)
                        .show()
                } else {
                    repo.updateFolderName(folder.id, newName) { success, message ->
                        if (success) {
                            Toast.makeText(requireContext(), "Thư mục đã được cập nhật", Toast.LENGTH_SHORT)
                                .show()
                        } else {
                            Toast.makeText(
                                requireContext(),
                                message ?: "Lỗi cập nhật thư mục",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel) { dialog, _ -> dialog.dismiss() }
            .show()
    }

    private fun showDeleteFolderConfirmDialog(folder: Folder) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.delete_folder))
            .setMessage(R.string.delete_folder_confirm)
            .setPositiveButton(R.string.yes) { dialog, _ ->
                repo.trashFolder(folder) { success, message ->
                    if (success) {
                        Toast.makeText(requireContext(), R.string.moved_to_trash, Toast.LENGTH_SHORT)
                            .show()
                    } else {
                        Toast.makeText(
                            requireContext(),
                            message ?: "Lỗi xóa thư mục",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                dialog.dismiss()
            }
            .setNegativeButton(R.string.no) { dialog, _ -> dialog.dismiss() }
            .show()
    }

    // Tóm tắt bằng Gemini. Ưu tiên chữ OCR đã đọc sẵn từ ảnh; nếu file là PDF/text
    // thì tải nội dung nhị phân về và gửi thẳng cho Gemini đọc + tóm tắt luôn.
    // Có cached (lưu ở Firestore) thì hiện ngay, không gọi lại API.
    private fun showSummarizeDialog(file: CloudFile) {
        if (file.summary.isNotBlank()) {
            showSummaryResultDialog(file.summary)
            return
        }
        if (file.extractedText.isNotBlank()) {
            runSummarizeText(file, file.extractedText)
            return
        }
        if (file.mimeType == "application/pdf" || file.mimeType.startsWith("text/")) {
            runSummarizeDocument(file)
            return
        }
        if (necom.eduvn.cloudfolder.util.DocumentTextExtractor.isWordDocument(file.mimeType)) {
            runSummarizeWordDocument(file)
            return
        }
        Toast.makeText(requireContext(), R.string.ai_no_text_to_summarize, Toast.LENGTH_LONG).show()
    }

    private fun runSummarizeWordDocument(file: CloudFile) {
        val progressDialog = showSummarizingProgressDialog()
        lifecycleScope.launch(Dispatchers.IO) {
            val text = try {
                val bytes = java.net.URL(file.downloadUrl).readBytes()
                necom.eduvn.cloudfolder.util.DocumentTextExtractor.extractText(file.mimeType, bytes)
            } catch (e: Exception) {
                null
            }
            withContext(Dispatchers.Main) {
                if (text.isNullOrBlank()) {
                    progressDialog.dismiss()
                    Toast.makeText(requireContext(), "Không đọc được nội dung file Word", Toast.LENGTH_LONG).show()
                    return@withContext
                }
                gemini.summarizeText(lifecycleScope, text) { summary, error ->
                    progressDialog.dismiss()
                    onSummarizeResult(file, summary, error)
                }
            }
        }
    }

    private fun runSummarizeText(file: CloudFile, text: String) {
        val progressDialog = showSummarizingProgressDialog()
        gemini.summarizeText(lifecycleScope, text) { summary, error ->
            progressDialog.dismiss()
            onSummarizeResult(file, summary, error)
        }
    }

    private fun runSummarizeDocument(file: CloudFile) {
        val progressDialog = showSummarizingProgressDialog()
        lifecycleScope.launch(Dispatchers.IO) {
            val bytes = try {
                java.net.URL(file.downloadUrl).readBytes()
            } catch (e: Exception) {
                null
            }
            withContext(Dispatchers.Main) {
                if (bytes == null) {
                    progressDialog.dismiss()
                    Toast.makeText(requireContext(), "Không tải được nội dung file", Toast.LENGTH_LONG).show()
                    return@withContext
                }
                gemini.summarizeDocument(lifecycleScope, file.mimeType, bytes) { summary, error ->
                    progressDialog.dismiss()
                    onSummarizeResult(file, summary, error)
                }
            }
        }
    }

    private fun onSummarizeResult(file: CloudFile, summary: String?, error: String?) {
        if (summary != null) {
            repo.updateFileSummary(file.id, summary) { _, _ -> }
            showSummaryResultDialog(summary)
        } else {
            Toast.makeText(requireContext(), error ?: "Lỗi tóm tắt", Toast.LENGTH_LONG).show()
        }
    }

    private fun showSummarizingProgressDialog(): androidx.appcompat.app.AlertDialog {
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.ai_summarize)
            .setMessage(R.string.ai_summarizing)
            .setCancelable(false)
            .create()
        dialog.show()
        return dialog
    }

    private fun showSummaryResultDialog(summary: String) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.ai_summary_title)
            .setMessage(summary)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

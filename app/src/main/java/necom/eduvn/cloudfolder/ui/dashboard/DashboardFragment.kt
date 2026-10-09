package necom.eduvn.cloudfolder.ui.dashboard

import android.annotation.SuppressLint
import android.app.Activity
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
import android.provider.MediaStore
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
import androidx.core.content.ContextCompat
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
import java.io.InputStream
import java.io.OutputStream
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.databinding.FragmentDashboardBinding
import necom.eduvn.cloudfolder.ui.dashboard.FileFolderAdapter
import necom.eduvn.cloudfolder.ui.dashboard.FileFolderItem
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class DashboardFragment : Fragment() {

    private var _binding: FragmentDashboardBinding? = null
    private val binding get() = _binding!!
    @Inject lateinit var repo: FirebaseRepository
    @Inject lateinit var gemini: necom.eduvn.cloudfolder.data.ai.GeminiService
    private var photoUri: android.net.Uri? = null
    private val adapter = FileFolderAdapter(
        onFolderClick = { folder -> openFolder(folder) },
        onFileClick = { file -> openFile(file) },
        onFileEdit = { file -> showEditFileDialog(file) },
        onFileDelete = { file -> showDeleteConfirmDialog(file) },
        onFileDownload = { file -> downloadFile(file) },
        onFolderEdit = { folder -> showEditFolderDialog(folder) },
        onFolderDelete = { folder -> showDeleteFolderConfirmDialog(folder) },
        onFileSummarize = { file -> showSummarizeDialog(file) },
        onItemMove = { item -> showMovePickerDialog(item) } // <--- Dòng mới thêm
    )
    private var folderListener: ListenerRegistration? = null
    private var fileListener: ListenerRegistration? = null
    private var downloadReceiver: BroadcastReceiver? = null
    private var currentDownloadFile: CloudFile? = null
    private var allFolders: List<Folder> = emptyList()
    private var allFiles: List<CloudFile> = emptyList()
    private var currentSortType: SortType = SortType.DATE_NEWEST
    private var isSearchVisible = false

    enum class SortType {
        NAME_ASC, NAME_DESC, DATE_NEWEST, DATE_OLDEST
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
                uploadFile(it, "")
            }
        }

    private val cameraLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        // 1. Kiểm tra xem người dùng có bấm dấu "Tích" (OK) không
        if (result.resultCode == android.app.Activity.RESULT_OK) {

            // 2. Kiểm tra xem biến photoUri có còn dữ liệu không
            if (photoUri != null) {
                // Hiện thông báo để biết code đã chạy vào đây
                android.widget.Toast.makeText(requireContext(), "Đang tải ảnh lên...", android.widget.Toast.LENGTH_SHORT).show()

                // 3. GỌI HÀM UPLOAD
                // Tham số thứ 2 là "" vì đang ở Dashboard (Thư mục gốc)
                uploadImageToFirebase(photoUri!!, "")
            } else {
                android.widget.Toast.makeText(requireContext(), "Lỗi: Không tìm thấy đường dẫn ảnh", android.widget.Toast.LENGTH_SHORT).show()
            }
        } else {
            // Người dùng bấm Hủy hoặc Back
            android.widget.Toast.makeText(requireContext(), "Đã hủy chụp", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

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
        _binding = FragmentDashboardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupToolbar()
        setupSearch()
        setupSort()
        binding.recyclerFolders.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerFolders.adapter = adapter

        binding.swipeRefresh.isEnabled = false
        binding.fabAdd.setOnClickListener {
            showCreateMenu()
        }
    }

    override fun onStart() {
        super.onStart()
        if (repo.currentUserId() == null) {
            findNavController().navigate(R.id.action_dashboard_to_auth)
            return
        }

        // Dọn ngầm các mục trong thùng rác đã quá hạn lưu trữ, không cần báo người dùng.
        repo.purgeExpiredTrash { _, _ -> }

        // Listen folders at root level
        folderListener = repo.listenFolders("") { folders, error ->
            binding.swipeRefresh.isRefreshing = false
            if (error != null) {
                Toast.makeText(requireContext(), error, Toast.LENGTH_LONG).show()
                return@listenFolders
            }
            allFolders = folders
            updateList()
        }
        
        // Listen files at root level
        fileListener = repo.listenFiles("") { files, error ->
            if (error != null) {
                Toast.makeText(requireContext(), error, Toast.LENGTH_LONG).show()
                return@listenFiles
            }
            allFiles = files
            updateList()
        }
    }

    override fun onStop() {
        folderListener?.remove()
        folderListener = null
        fileListener?.remove()
        fileListener = null
        downloadReceiver?.let {
            requireContext().unregisterReceiver(it)
        }
        downloadReceiver = null
        super.onStop()
    }

    private fun setupToolbar() {
        binding.btnMore.setOnClickListener { view ->
            val popupMenu = PopupMenu(requireContext(), view)
            popupMenu.menuInflater.inflate(R.menu.menu_dashboard, popupMenu.menu)
            popupMenu.setOnMenuItemClickListener { item: MenuItem ->
                when (item.itemId) {
                    R.id.action_statistics -> {
                        findNavController().navigate(R.id.action_dashboard_to_statistics)
                        true
                    }
                    R.id.action_trash -> {
                        findNavController().navigate(R.id.action_dashboard_to_trash)
                        true
                    }
                    R.id.action_ai_assistant -> {
                        findNavController().navigate(R.id.action_dashboard_to_aiSearch)
                        true
                    }
                    R.id.action_logout -> {
                        repo.logout()
                        findNavController().navigate(R.id.action_dashboard_to_auth)
                        true
                    }
                    else -> false
                }
            }
            popupMenu.show()
        }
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
            popupMenu.menuInflater.inflate(R.menu.menu_sort, popupMenu.menu)
            popupMenu.setOnMenuItemClickListener { item ->
                currentSortType = when (item.itemId) {
                    R.id.sort_name_asc -> SortType.NAME_ASC
                    R.id.sort_name_desc -> SortType.NAME_DESC
                    R.id.sort_date_newest -> SortType.DATE_NEWEST
                    R.id.sort_date_oldest -> SortType.DATE_OLDEST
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
        }

        // Sort files
        filteredFiles = when (currentSortType) {
            SortType.NAME_ASC -> filteredFiles.sortedBy { it.name.lowercase() }
            SortType.NAME_DESC -> filteredFiles.sortedByDescending { it.name.lowercase() }
            SortType.DATE_NEWEST -> filteredFiles.sortedByDescending { it.createdAt }
            SortType.DATE_OLDEST -> filteredFiles.sortedBy { it.createdAt }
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

    // Hàm tạo folder
    private fun showCreateFolderDialog(onSuccess: (() -> Unit)? = null) {
        val input = layoutInflater.inflate(R.layout.dialog_create_folder, null)
        val edtName: TextInputEditText = input.findViewById(R.id.edtFolderName)

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.create_folder))
            .setView(input)
            .setPositiveButton(R.string.ok) { dialog, _ ->
                val name = edtName.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    Toast.makeText(requireContext(), "Tên folder không được để trống", Toast.LENGTH_SHORT).show()
                    // Nếu lỗi, gọi lại callback để người dùng không bị mất bảng Move
                    onSuccess?.invoke()
                } else {
                    repo.createFolder(name, "") { success, message, newId ->
                        if (!success) {
                            Toast.makeText(requireContext(), message ?: "Lỗi tạo folder", Toast.LENGTH_LONG).show()
                            onSuccess?.invoke()
                        } else {
                            Toast.makeText(requireContext(), R.string.folder_created, Toast.LENGTH_SHORT).show()
                            // Thành công thì thực hiện hành động tiếp theo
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

    //  Hàm hiển thị danh sách chọn thư mục đích
    private fun showMovePickerDialog(itemToMove: Any) {
        // Hiện thông báo nhỏ để user biết đang tải
        Toast.makeText(requireContext(), "Đang tải danh sách...", Toast.LENGTH_SHORT).show()

        repo.getAllFolders { allFolders ->

            // Luôn thêm tùy chọn "Thư mục gốc" đầu tiên
            val targetFolders = ArrayList<Pair<String, String>>()
            targetFolders.add(Pair("", "Thư mục gốc"))

            // Không cho folder di chuyển vào chính nó
            val itemToMoveId = if (itemToMove is Folder) itemToMove.id else ""

            // Lấy danh sách folder, trừ folder đang di chuyển
            targetFolders.addAll(allFolders.filter { it.id != itemToMoveId }.map { Pair(it.id, it.name) })

            // Chuyển sang mảng String để hiển thị lên Dialog
            val folderNames = targetFolders.map { it.second }.toTypedArray()
            var selectedIndex = 0

            MaterialAlertDialogBuilder(requireContext())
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
                // Tạo folder mới -> Tạo xong quay lại gọi MOVE
                .setNeutralButton("Thư mục mới +") { dialog, _ ->
                    showCreateFolderDialog(onSuccess = {
                        // Sau khi tạo xong, nó gọi lại chính hàm này
                        showMovePickerDialog(itemToMove)
                    })
                }
                .show()
        }
    }

    // Hàm gọi API thực hiện di chuyển
    private fun performMove(item: Any, newParentId: String) {
        if (item is CloudFile) {
            repo.moveFile(item.id, newParentId) { success, msg ->
                if (success) Toast.makeText(requireContext(), "Đã chuyển tệp", Toast.LENGTH_SHORT).show()
                else Toast.makeText(requireContext(), "Lỗi: $msg", Toast.LENGTH_SHORT).show()
            }
        } else if (item is Folder) {
            repo.moveFolder(item.id, newParentId) { success, msg ->
                if (success) Toast.makeText(requireContext(), "Đã chuyển thư mục", Toast.LENGTH_SHORT).show()
                else Toast.makeText(requireContext(), "Lỗi: $msg", Toast.LENGTH_SHORT).show()
            }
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

    private fun takePhoto() {
        try {
            // 1. Tạo file trong thư mục Pictures của App (Khớp với xml ở Bước 1)
            // Cách này an toàn hơn cacheDir
            val storageDir = requireContext().getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES)
            val photoFile = java.io.File.createTempFile(
                "IMG_${System.currentTimeMillis()}_", /* Tên file */
                ".jpg", /* Đuôi file */
                storageDir /* Thư mục lưu */
            )

            // 2. Tự động lấy tên Package chuẩn + .provider
            // Dùng BuildConfig.APPLICATION_ID để tránh sai sót chính tả
            val authority = requireContext().packageName + ".provider"

            photoUri = androidx.core.content.FileProvider.getUriForFile(
                requireContext(),
                authority,
                photoFile
            )

            // 3. Gọi Camera
            val intent = android.content.Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
            intent.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, photoUri)

            // Cấp quyền ghi đè lên mọi thứ (An toàn tuyệt đối)
            intent.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.addFlags(android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)

            cameraLauncher.launch(intent)

        } catch (e: Exception) {
            // Nếu lỗi BuildConfig, hãy thay dòng authority bằng chuỗi cứng: "necom.eduvn.cloudfolder.provider"
            android.widget.Toast.makeText(requireContext(), "Lỗi: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
            e.printStackTrace()
        }
    }
    private fun uploadFile(uri: Uri, folderId: String) {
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
            folderId,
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
        findNavController().navigate(R.id.action_dashboard_to_folderDetail, bundle)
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
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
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
            downloadFileWithDownloadManager(file)
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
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
            ContextCompat.registerReceiver(
                requireContext(),
                downloadReceiver,
                IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                ContextCompat.RECEIVER_EXPORTED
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
    private fun uploadImageToFirebase(uri: android.net.Uri, targetFolderId: String) {
        // Hiện ProgressBar
        binding.progressBar.visibility = android.view.View.VISIBLE

        // Gọi Repo
        repo.uploadFile(requireContext(), targetFolderId, uri,
            onProgress = { percent ->
                // Nếu thích thì log tiến độ: Log.d("Upload", "$percent%")
            },
            onResult = { success, msg ->
                // Ẩn ProgressBar
                binding.progressBar.visibility = android.view.View.GONE

                if (success) {
                    android.widget.Toast.makeText(requireContext(), "Tải ảnh lên thành công!", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    android.widget.Toast.makeText(requireContext(), "Lỗi tải ảnh: $msg", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        )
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

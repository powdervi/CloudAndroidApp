package necom.eduvn.cloudfolder.ui.add
import necom.eduvn.cloudfolder.security.consent

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.upload.UploadInfo
import necom.eduvn.cloudfolder.data.upload.UploadState
import necom.eduvn.cloudfolder.databinding.ItemUploadBinding
import necom.eduvn.cloudfolder.databinding.SheetAddNewBinding
import necom.eduvn.cloudfolder.ui.common.FileVisuals

// Bảng "Thêm mới" (mở từ nút FAB hoặc nút trong trạng thái trống). Bảng vẫn mở trong lúc chọn tệp/chụp ảnh,
// nên người dùng thấy ngay tệp vừa chọn xuất hiện trong hàng đợi tải lên.
@AndroidEntryPoint
class AddNewSheet : BottomSheetDialogFragment() {

    private var _binding: SheetAddNewBinding? = null
    private val binding get() = _binding!!
    private val viewModel: AddNewViewModel by viewModels()

    // Xin quyền thông báo (Android 13+) để báo kết quả upload chạy nền; từ chối thì vẫn upload bình thường.
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { uri ->
            // Giữ quyền đọc lâu dài: upload trong hàng đợi vẫn đọc được tệp sau khi app bị hủy.
            try {
                requireContext().contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
            upload(uri)
        }
    }

    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val photoUri = viewModel.pendingPhotoUri
        viewModel.pendingPhotoUri = null
        if (result.resultCode == Activity.RESULT_OK && photoUri != null) upload(photoUri)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetAddNewBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val folderName = requireArguments().getString(ARG_FOLDER_NAME).orEmpty()
        binding.tvTarget.text = "vào ${folderName.ifEmpty { "Tệp của tôi" }}"
        binding.optionUploadFile.setOnClickListener { pickFiles() }
        binding.optionTakePhoto.setOnClickListener { takePhoto() }
        binding.optionCreateFolder.setOnClickListener { askFolderName() }

        // Mở từ nút trong trạng thái trống: chạy luôn thao tác tương ứng.
        if (savedInstanceState == null) {
            when (requireArguments().getString(ARG_START_ACTION)) {
                START_UPLOAD -> pickFiles()
                START_CAMERA -> takePhoto()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.uploads.collect(::renderUploads) }
                launch {
                    viewModel.events.collect { event ->
                        when (event) {
                            is AddNewEvent.Message ->
                                Toast.makeText(requireContext(), event.text.asString(requireContext()), Toast.LENGTH_SHORT).show()
                            AddNewEvent.FolderCreated -> {
                                Toast.makeText(requireContext(), R.string.folder_created, Toast.LENGTH_SHORT).show()
                                dismiss()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun renderUploads(uploads: List<UploadInfo>) {
        binding.uploadsSection.isVisible = uploads.isNotEmpty()
        binding.tvUploadsHeader.text = "Đang tải lên · ${uploads.size}"
        val container = binding.uploadsContainer
        container.removeAllViews()
        val online = isOnline(requireContext())
        uploads.forEach { upload ->
            val row = ItemUploadBinding.inflate(layoutInflater, container, false)
            bindUploadRow(row, upload, online)
            row.btnCancel.setOnClickListener { viewModel.cancel(upload.id) }
            container.addView(row.root)
        }
    }

    private fun upload(uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (requireContext().contentResolver.getType(uri)?.startsWith("image/") == true) {
            consent("Tự động mô tả ảnh này? Từ chối vẫn tải ảnh.", { viewModel.upload(uri, false) }) {
                viewModel.upload(uri, true)
            }
        } else viewModel.upload(uri, false)
    }

    private fun pickFiles() {
        filePicker.launch(
            arrayOf(
                "application/pdf",
                "application/msword",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/vnd.ms-excel",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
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
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            cameraLauncher.launch(intent)
        } catch (e: Exception) {
            Toast.makeText(requireContext(), "Không mở được camera: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun askFolderName() {
        val input = layoutInflater.inflate(R.layout.dialog_create_folder, null)
        val edtName: TextInputEditText = input.findViewById(R.id.edtFolderName)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.create_folder)
            .setView(input)
            .setPositiveButton("Tạo") { _, _ -> viewModel.createFolder(edtName.text?.toString().orEmpty()) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val ARG_FOLDER_ID = "folderId"
        const val ARG_FOLDER_NAME = "folderName"
        private const val ARG_START_ACTION = "startAction"
        const val START_UPLOAD = "upload"
        const val START_CAMERA = "camera"

        fun show(host: Fragment, folderId: String, folderName: String, startAction: String? = null) {
            AddNewSheet().apply {
                arguments = bundleOf(ARG_FOLDER_ID to folderId, ARG_FOLDER_NAME to folderName, ARG_START_ACTION to startAction)
            }.show(host.childFragmentManager, "add_new")
        }

        fun isOnline(context: Context): Boolean {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }

        // Dòng hàng đợi tải lên: dùng ở bảng "Thêm mới" và trang chủ.
        fun bindUploadRow(row: ItemUploadBinding, upload: UploadInfo, online: Boolean) {
            FileVisuals.bindTile(row.tvType, upload.fileName, null)
            row.tvName.text = upload.fileName
            val running = upload.state == UploadState.RUNNING
            row.progress.setProgressCompat(if (running) upload.progress else 0, false)
            row.tvStatus.text = when {
                running -> "Đang tải lên · ${upload.progress}%"
                online -> "Đang chờ"
                else -> "Đang chờ mạng"
            }
            row.tvStatus.setCompoundDrawablesRelativeWithIntrinsicBounds(
                if (!running && !online) R.drawable.ic_wifi_off_small else 0, 0, 0, 0
            )
        }
    }
}

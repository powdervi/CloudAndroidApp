package necom.eduvn.cloudfolder.ui.detail

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TableRow
import android.widget.TextView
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
import androidx.navigation.fragment.findNavController
import coil.load
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.databinding.FragmentFileDetailBinding
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.ui.common.FileActionsSheet
import necom.eduvn.cloudfolder.ui.common.FileVisuals
import necom.eduvn.cloudfolder.ui.common.Motion
import necom.eduvn.cloudfolder.ui.common.appChrome
import necom.eduvn.cloudfolder.ui.common.showSnackbar
import necom.eduvn.cloudfolder.ui.move.MovePickerDialog
import necom.eduvn.cloudfolder.ui.share.ShareSheet
import necom.eduvn.cloudfolder.util.FormatUtils

// Trang chi tiết tệp (mở từ danh sách, trang chủ, tìm kiếm, tab Chia sẻ).
@AndroidEntryPoint
class FileDetailFragment : Fragment() {

    private var _binding: FragmentFileDetailBinding? = null
    private val binding get() = _binding!!
    private val viewModel: FileDetailViewModel by viewModels()

    // Truyền đúng mimeType cho hộp thoại lưu để không mất phần đuôi tệp khi trùng tên.
    private val saveFileContract = object : ActivityResultContracts.CreateDocument("*/*") {
        override fun createIntent(context: android.content.Context, input: String) =
            super.createIntent(context, input)
                .setType(viewModel.uiState.value.file?.mimeType?.takeIf { it.isNotBlank() } ?: "*/*")
    }
    private val saveFileLauncher = registerForActivityResult(saveFileContract) { uri: Uri? ->
        uri?.let(viewModel::download)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.sharedAxisX(this)
        FileActionsSheet.listen(this, REQUEST_ACTION) { action, _ -> handleAction(action) }
        MovePickerDialog.listen(this, REQUEST_MOVE) { target -> viewModel.move(target) }
        // Đóng bảng chia sẻ -> cập nhật dòng "Chia sẻ với".
        childFragmentManager.addFragmentOnAttachListener { _, fragment ->
            if (fragment is ShareSheet) fragment.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) = viewModel.refreshShares()
            })
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentFileDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val readOnly = viewModel.readOnly
        binding.btnBack.setOnClickListener { findNavController().popBackStack() }
        binding.btnOpen.setOnClickListener { viewModel.openExternally() }
        binding.preview.setOnClickListener { viewModel.openExternally() }
        binding.btnMore.setOnClickListener { showActions() }
        binding.btnMoreBottom.setOnClickListener { showActions() }
        binding.btnDownload.setOnClickListener { currentFile()?.let { saveFileLauncher.launch(it.name) } }
        binding.btnShare.isVisible = !readOnly
        binding.btnAskAi.isVisible = !readOnly
        binding.btnShare.setOnClickListener { currentFile()?.let { ShareSheet.show(this, FileFolderItem.FileItem(it)) } }
        binding.btnAskAi.setOnClickListener { currentFile()?.let { openChat(it, autoSummary = false) } }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.uiState.collect(::render) }
                launch {
                    viewModel.events.collect { event ->
                        when (event) {
                            is FileDetailEvent.Message -> showSnackbar(event.text.asString(requireContext()))
                            FileDetailEvent.Closed -> findNavController().popBackStack()
                            is FileDetailEvent.OpenLocal -> openLocal(java.io.File(event.path), event.mimeType)
                        }
                    }
                }
            }
        }
    }

    private fun currentFile(): CloudFile? = viewModel.uiState.value.file

    private var renderedFileUrl: String? = null

    private fun render(state: FileDetailUiState) {
        if (state.notFound) {
            showSnackbar("Không tìm thấy tệp (có thể đã bị xóa)")
            findNavController().popBackStack()
            return
        }
        val file = state.file ?: return
        binding.content.isVisible = true

        // Ảnh xem trước: ảnh thật, hoặc khối màu theo loại tệp.
        val kind = FileVisuals.kindOf(file.name, file.mimeType)
        binding.tvType.text = if (kind == FileVisuals.Kind.VIDEO) "" else FileVisuals.abbreviation(file.name, file.mimeType)
        FileVisuals.tint(binding.tvType, kind.color)
        binding.tvType.setTextColor(ContextCompat.getColor(requireContext(), kind.onColor))
        binding.imgPlay.isVisible = kind == FileVisuals.Kind.VIDEO
        if (FileVisuals.isImage(file) && renderedFileUrl != file.downloadUrl) {
            renderedFileUrl = file.downloadUrl
            binding.imgPreview.isVisible = true
            binding.imgPreview.load(file.downloadUrl) {
                crossfade(true)
                listener(onError = { _, _ -> _binding?.imgPreview?.isVisible = false })
            }
        }

        binding.tvName.text = file.name
        binding.tvKind.text = "${FileVisuals.kindLabel(file)} · ${FormatUtils.shortSize(file.sizeBytes)}"
        val tag = when {
            viewModel.readOnly -> "Chỉ xem"
            file.sharedWith.isNotEmpty() -> "Đã chia sẻ"
            else -> null
        }
        binding.tvTag.isVisible = tag != null
        binding.tvTag.text = tag

        binding.aiBlock.isVisible = file.imageDescription.isNotBlank()
        binding.tvAiDescription.text = "“${file.imageDescription.trim()}”"

        renderInfo(file, state)
    }

    private fun renderInfo(file: CloudFile, state: FileDetailUiState) {
        val table = binding.infoTable
        table.removeAllViews()
        addInfoRow("Ngày tạo", FormatUtils.formatDateTime(file.createdAt))
        if (!viewModel.readOnly && state.location.isNotEmpty()) {
            val target = state.location.last()
            addInfoRow("Vị trí", state.location.joinToString(" › ") { it.name }, accent = true) {
                if (target.folderId.isEmpty()) {
                    if (!findNavController().popBackStack(R.id.filesFragment, false)) appChrome?.selectTab(R.id.files_graph)
                } else {
                    appChrome?.openFolder(target.folderId, target.name)
                }
            }
        }
        if (file.mimeType.startsWith("image/")) {
            addInfoRow("Chữ trong ảnh", file.extractedText.trim().ifEmpty { "Không phát hiện chữ" })
        }
        if (!viewModel.readOnly) {
            // Người được chia sẻ trực tiếp + số người xem được nhờ thư mục cha đang chia sẻ.
            val inherited = file.sharedWith.size - state.sharedWithEmails.size
            val sharedText = buildList {
                addAll(state.sharedWithEmails)
                if (inherited > 0) add("$inherited người qua thư mục cha")
            }.joinToString("\n").ifEmpty { "Chưa chia sẻ" }
            addInfoRow("Chia sẻ với", sharedText)
        }
    }

    private fun addInfoRow(label: String, value: String, accent: Boolean = false, onClick: (() -> Unit)? = null) {
        val row = TableRow(requireContext()).apply { setPadding(0, dp(5), 0, dp(5)) }
        row.addView(TextView(requireContext()).apply {
            text = label
            setTextAppearance(R.style.TextAppearance_CF_BodyMedium)
            setTextColor(requireContext().getColor(R.color.cf_text2))
            minWidth = dp(110)
            setPadding(0, 0, dp(12), 0)
        })
        row.addView(TextView(requireContext()).apply {
            text = value
            setTextAppearance(R.style.TextAppearance_CF_BodyMedium)
            if (accent) setTextColor(requireContext().getColor(R.color.cf_accent_text))
            maxLines = 6
            onClick?.let { action -> setOnClickListener { action() } }
        })
        binding.infoTable.addView(row)
    }

    private fun showActions() {
        val file = currentFile() ?: return
        FileActionsSheet.show(this, REQUEST_ACTION, FileFolderItem.FileItem(file), readOnly = viewModel.readOnly, showInfo = false)
    }

    private fun handleAction(action: FileActionsSheet.Action) {
        val file = currentFile() ?: return
        when (action) {
            FileActionsSheet.Action.SUMMARIZE -> openChat(file, autoSummary = true)
            FileActionsSheet.Action.ASK_AI -> openChat(file, autoSummary = false)
            FileActionsSheet.Action.RENAME -> showRenameDialog(file)
            FileActionsSheet.Action.DOWNLOAD -> saveFileLauncher.launch(file.name)
            FileActionsSheet.Action.MOVE -> MovePickerDialog.show(this, REQUEST_MOVE, 1, emptyList(), file.folderId)
            FileActionsSheet.Action.SHARE -> ShareSheet.show(this, FileFolderItem.FileItem(file))
            FileActionsSheet.Action.INFO -> Unit
            FileActionsSheet.Action.DELETE -> MaterialAlertDialogBuilder(requireContext())
                .setTitle("Xóa “${file.name}”?")
                .setMessage("Tệp sẽ được chuyển vào thùng rác và giữ trong 30 ngày.")
                .setPositiveButton("Xóa") { _, _ -> viewModel.trash() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun showRenameDialog(file: CloudFile) {
        val input = layoutInflater.inflate(R.layout.dialog_edit_file, null)
        val edtName: TextInputEditText = input.findViewById(R.id.edtFileName)
        edtName.setText(file.name)
        val dot = file.name.lastIndexOf('.')
        if (dot > 0) edtName.setSelection(0, dot) else edtName.selectAll()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Đổi tên")
            .setView(input)
            .setPositiveButton("Lưu") { _, _ -> viewModel.rename(edtName.text?.toString().orEmpty()) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun openChat(file: CloudFile, autoSummary: Boolean) {
        findNavController().navigate(
            R.id.action_global_documentChat,
            bundleOf("fileId" to file.id, "fileName" to file.name, "autoSummary" to autoSummary)
        )
    }

    // Xem bằng ứng dụng khác trên máy (Word, trình xem PDF, ảnh, video...) qua FileProvider (content://)
    // với đúng kiểu tệp. Không đưa link https: app văn phòng không mở được, Android sẽ chuyển sang trình duyệt.
    private fun openLocal(local: java.io.File, mimeType: String) {
        val type = mimeType.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(local.extension.lowercase())
            ?: "*/*"
        val uri = FileProvider.getUriForFile(requireContext(), requireContext().packageName + ".provider", local)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, type)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            showSnackbar("Máy chưa có ứng dụng mở tệp ${local.extension.uppercase()} (vd. Microsoft Word, WPS Office).")
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroyView() {
        super.onDestroyView()
        renderedFileUrl = null
        _binding = null
    }

    private companion object {
        const val REQUEST_ACTION = "detail_action"
        const val REQUEST_MOVE = "detail_move"
    }
}

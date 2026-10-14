package necom.eduvn.cloudfolder.ui.share

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.databinding.ItemPersonBinding
import necom.eduvn.cloudfolder.databinding.SheetShareBinding
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.util.FormatUtils

// Bảng chia sẻ (chỉ xem) cho một thư mục/tệp của mình. Tự lo dữ liệu qua ShareViewModel,
// nên mở được từ bất kỳ màn hình nào bằng ShareSheet.show(...).
@AndroidEntryPoint
class ShareSheet : BottomSheetDialogFragment() {

    private var _binding: SheetShareBinding? = null
    private val binding get() = _binding!!
    private val viewModel: ShareViewModel by viewModels()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetShareBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        // Mở cao hết cỡ ngay, để bàn phím không che ô email.
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.btnSend.setOnClickListener { send() }
        binding.edtEmail.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_SEND) return@setOnEditorActionListener false
            send()
            true
        }
        binding.btnDone.setOnClickListener { dismiss() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.uiState.collect(::render) }
                // Chỉ xóa ô nhập khi chia sẻ được hết; email lỗi được giữ lại để sửa.
                launch { viewModel.failedInput.collect { binding.edtEmail.setText(it) } }
                launch {
                    viewModel.messages.collect {
                        Toast.makeText(requireContext(), it.asString(requireContext()), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun send() {
        viewModel.share(binding.edtEmail.text?.toString().orEmpty())
    }

    private fun render(state: ShareUiState) {
        binding.tvTitle.text = "Chia sẻ “${state.name}”"
        binding.progress.isVisible = state.isBusy
        binding.btnSend.isEnabled = !state.isBusy
        binding.tvPeopleHeader.text = "Đang có quyền xem · ${state.shares.size + state.inheritedViewers}"
        binding.tvInherited.isVisible = state.inheritedViewers > 0
        binding.tvInherited.text = "${state.inheritedViewers} người xem được qua thư mục cha đang chia sẻ"

        val container = binding.peopleContainer
        container.removeAllViews()
        // Chủ sở hữu luôn đứng đầu, không gỡ được.
        container.addView(personRow(state.ownerEmail, "Bạn · Chủ sở hữu", owner = true, onRemove = null))
        state.shares.forEach { share ->
            container.addView(
                personRow(share.sharedWithEmail, "Chỉ xem · từ ${FormatUtils.formatDate(share.createdAt)}", owner = false) {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle("Gỡ chia sẻ")
                        .setMessage("Gỡ quyền xem của ${share.sharedWithEmail}?")
                        .setPositiveButton("Gỡ") { _, _ -> viewModel.unshare(share) }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            )
        }
    }

    private fun personRow(email: String, role: String, owner: Boolean, onRemove: (() -> Unit)?): View {
        val row = ItemPersonBinding.inflate(layoutInflater, binding.peopleContainer, false)
        row.tvAvatar.text = email.firstOrNull()?.uppercase() ?: "?"
        if (owner) {
            row.tvAvatar.backgroundTintList = requireContext().getColorStateList(R.color.cf_accent_fill)
            row.tvAvatar.setTextColor(requireContext().getColor(R.color.cf_accent_text))
        }
        row.tvEmail.text = email
        row.tvRole.text = role
        row.btnRemove.isVisible = onRemove != null
        row.btnRemove.setOnClickListener { onRemove?.invoke() }
        return row.root
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val ARG_RESOURCE_ID = "resourceId"
        const val ARG_IS_FOLDER = "isFolder"

        fun show(host: Fragment, item: FileFolderItem) {
            ShareSheet().apply {
                arguments = bundleOf(
                    ARG_RESOURCE_ID to when (item) {
                        is FileFolderItem.FolderItem -> item.folder.id
                        is FileFolderItem.FileItem -> item.file.id
                    },
                    ARG_IS_FOLDER to (item is FileFolderItem.FolderItem)
                )
            }.show(host.childFragmentManager, "share")
        }
    }
}

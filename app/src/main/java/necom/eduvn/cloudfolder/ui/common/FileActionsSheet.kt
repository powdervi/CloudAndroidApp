package necom.eduvn.cloudfolder.ui.common

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResult
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import necom.eduvn.cloudfolder.databinding.SheetFileActionsBinding
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.util.FormatUtils

// Bảng thao tác cho một tệp/thư mục. Chỉ hiển thị và trả về thao tác được chọn (Fragment Result API);
// màn hình gọi tự thực hiện, nên dùng chung được cho danh sách thư mục, tab Chia sẻ và trang chi tiết.
class FileActionsSheet : BottomSheetDialogFragment() {

    enum class Action { SUMMARIZE, ASK_AI, RENAME, DOWNLOAD, MOVE, SHARE, INFO, DELETE }

    private var _binding: SheetFileActionsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetFileActionsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val args = requireArguments()
        val isFolder = args.getBoolean(ARG_IS_FOLDER)
        val readOnly = args.getBoolean(ARG_READ_ONLY)
        val showInfo = args.getBoolean(ARG_SHOW_INFO, true)

        binding.tvName.text = args.getString(ARG_NAME)
        binding.tvMeta.text = args.getString(ARG_META)
        val tag = args.getString(ARG_TAG)
        binding.tvTag.visibility = if (tag == null) View.GONE else View.VISIBLE
        binding.tvTag.text = tag
        if (isFolder) {
            binding.tvType.visibility = View.GONE
            binding.imgFolder.visibility = View.VISIBLE
        } else {
            FileVisuals.bindTile(binding.tvType, args.getString(ARG_NAME).orEmpty(), args.getString(ARG_MIME))
        }

        // Thư mục: chỉ Đổi tên, Di chuyển, Chia sẻ, Xóa. Mục chỉ xem: không sửa/di chuyển/xóa/chia sẻ.
        binding.aiRow.visibility = if (isFolder || readOnly) View.GONE else View.VISIBLE
        binding.actDownload.visibility = if (isFolder) View.GONE else View.VISIBLE
        binding.actInfo.visibility = if (isFolder || !showInfo) View.GONE else View.VISIBLE
        listOf(binding.actRename, binding.actMove, binding.actShare, binding.actDelete).forEach {
            it.visibility = if (readOnly) View.GONE else View.VISIBLE
        }

        mapOf(
            binding.actSummarize to Action.SUMMARIZE,
            binding.actAskAi to Action.ASK_AI,
            binding.actRename to Action.RENAME,
            binding.actDownload to Action.DOWNLOAD,
            binding.actMove to Action.MOVE,
            binding.actShare to Action.SHARE,
            binding.actInfo to Action.INFO,
            binding.actDelete to Action.DELETE
        ).forEach { (view, action) ->
            view.setOnClickListener {
                setFragmentResult(
                    args.getString(ARG_REQUEST_KEY)!!,
                    bundleOf(RESULT_ACTION to action.name, RESULT_ITEM_KEY to args.getString(ARG_ITEM_KEY))
                )
                dismiss()
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_REQUEST_KEY = "requestKey"
        private const val ARG_ITEM_KEY = "itemKey"
        private const val ARG_NAME = "name"
        private const val ARG_META = "meta"
        private const val ARG_TAG = "tag"
        private const val ARG_MIME = "mime"
        private const val ARG_IS_FOLDER = "isFolder"
        private const val ARG_READ_ONLY = "readOnly"
        private const val ARG_SHOW_INFO = "showInfo"
        private const val RESULT_ACTION = "action"
        private const val RESULT_ITEM_KEY = "itemKey"

        // Mở bảng thao tác cho một mục; kết quả quay về listener đăng ký bằng [listen] với cùng requestKey.
        fun show(
            host: Fragment,
            requestKey: String,
            item: FileFolderItem,
            readOnly: Boolean = false,
            showInfo: Boolean = true
        ) {
            val (name, meta, tag, mime) = when (item) {
                is FileFolderItem.FolderItem -> listOf(
                    item.folder.name,
                    FormatUtils.formatFullDate(item.folder.createdAt),
                    if (item.folder.sharedWith.isNotEmpty() && !readOnly) "Đã chia sẻ" else null,
                    null
                )
                is FileFolderItem.FileItem -> listOf(
                    item.file.name,
                    "${FormatUtils.shortSize(item.file.sizeBytes)} · ${FormatUtils.formatFullDate(item.file.createdAt)}",
                    if (readOnly) "Chỉ xem" else if (item.file.sharedWith.isNotEmpty()) "Đã chia sẻ" else null,
                    item.file.mimeType
                )
            }
            FileActionsSheet().apply {
                arguments = bundleOf(
                    ARG_REQUEST_KEY to requestKey,
                    ARG_ITEM_KEY to item.key,
                    ARG_NAME to name,
                    ARG_META to meta,
                    ARG_TAG to tag,
                    ARG_MIME to mime,
                    ARG_IS_FOLDER to (item is FileFolderItem.FolderItem),
                    ARG_READ_ONLY to readOnly,
                    ARG_SHOW_INFO to showInfo
                )
            }.show(host.childFragmentManager, "file_actions")
        }

        // Nhận thao tác người dùng chọn: (thao tác, key của mục).
        fun listen(host: Fragment, requestKey: String, onAction: (Action, String) -> Unit) {
            host.childFragmentManager.setFragmentResultListener(requestKey, host) { _, result ->
                val action = Action.valueOf(result.getString(RESULT_ACTION) ?: return@setFragmentResultListener)
                onAction(action, result.getString(RESULT_ITEM_KEY).orEmpty())
            }
        }
    }
}

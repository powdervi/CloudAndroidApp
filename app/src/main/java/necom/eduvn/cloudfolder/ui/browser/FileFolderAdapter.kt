package necom.eduvn.cloudfolder.ui.browser

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.databinding.ItemFileBinding
import necom.eduvn.cloudfolder.databinding.ItemFolderBinding
import necom.eduvn.cloudfolder.util.FormatUtils

class FileFolderAdapter(
    private val onFolderClick: (Folder) -> Unit,
    private val onFileClick: (CloudFile) -> Unit,
    private val onFileEdit: (CloudFile) -> Unit,
    private val onFileDelete: (CloudFile) -> Unit,
    private val onFileDownload: (CloudFile) -> Unit,
    private val onFolderEdit: (Folder) -> Unit = {},
    private val onFolderDelete: (Folder) -> Unit = {},
    private val onFileSummarize: (CloudFile) -> Unit = {},
    private val onFileAskAi: (CloudFile) -> Unit = {},
    private val onItemMove: (FileFolderItem) -> Unit,
    private val onItemShare: (FileFolderItem) -> Unit = {},
    // Chế độ chỉ xem (mục được người khác chia sẻ): ẩn nút menu thao tác.
    private val readOnly: Boolean = false,
    // Thay dòng phụ mặc định (ngày tạo / ngày + dung lượng); trả null để giữ mặc định.
    private val subtitleFor: ((FileFolderItem) -> String?)? = null,
    // Bật chế độ chọn nhiều: nhấn giữ để chọn, khi đang chọn thì chạm để chọn/bỏ chọn. null = tắt.
    private val onToggleSelect: ((FileFolderItem) -> Unit)? = null
) : ListAdapter<FileFolderItem, RecyclerView.ViewHolder>(Diff) {

    object Diff : DiffUtil.ItemCallback<FileFolderItem>() {
        override fun areItemsTheSame(oldItem: FileFolderItem, newItem: FileFolderItem): Boolean {
            return when {
                oldItem is FileFolderItem.FolderItem && newItem is FileFolderItem.FolderItem ->
                    oldItem.folder.id == newItem.folder.id
                oldItem is FileFolderItem.FileItem && newItem is FileFolderItem.FileItem ->
                    oldItem.file.id == newItem.file.id
                else -> false
            }
        }

        override fun areContentsTheSame(oldItem: FileFolderItem, newItem: FileFolderItem): Boolean {
            return oldItem == newItem
        }
    }

    private var selectedKeys: Set<String> = emptySet()
    private val isSelecting: Boolean get() = selectedKeys.isNotEmpty()

    // Chỉ vẽ lại trạng thái chọn (payload), không bind lại toàn bộ dòng.
    fun setSelection(keys: Set<String>) {
        if (keys == selectedKeys) return
        selectedKeys = keys
        notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)
    }

    override fun getItemViewType(position: Int): Int {
        return when (getItem(position)) {
            is FileFolderItem.FolderItem -> VIEW_TYPE_FOLDER
            is FileFolderItem.FileItem -> VIEW_TYPE_FILE
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            VIEW_TYPE_FOLDER -> {
                val binding = ItemFolderBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                FolderViewHolder(binding)
            }
            VIEW_TYPE_FILE -> {
                val binding = ItemFileBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                FileViewHolder(binding)
            }
            else -> throw IllegalArgumentException("Unknown view type: $viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is FileFolderItem.FolderItem -> (holder as FolderViewHolder).bind(item.folder)
            is FileFolderItem.FileItem -> (holder as FileViewHolder).bind(item.file)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (PAYLOAD_SELECTION !in payloads) return onBindViewHolder(holder, position)
        val item = getItem(position)
        when (holder) {
            is FolderViewHolder -> holder.bindSelection(item)
            is FileViewHolder -> holder.bindSelection(item)
        }
    }

    private fun bindSelection(root: View, menu: View, item: FileFolderItem) {
        root.isActivated = item.key in selectedKeys
        menu.visibility = if (readOnly || isSelecting) ViewGroup.GONE else ViewGroup.VISIBLE
    }

    private fun bindClicks(root: View, item: FileFolderItem, open: () -> Unit) {
        root.setOnClickListener { if (isSelecting) onToggleSelect?.invoke(item) else open() }
        root.setOnLongClickListener {
            val toggle = onToggleSelect ?: return@setOnLongClickListener false
            toggle(item)
            true
        }
    }

    inner class FolderViewHolder(private val binding: ItemFolderBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bindSelection(item: FileFolderItem) = this@FileFolderAdapter.bindSelection(binding.root, binding.btnMenu, item)

        fun bind(folder: Folder) {
            binding.tvName.text = folder.name
            binding.tvDate.text = subtitleFor?.invoke(FileFolderItem.FolderItem(folder)) ?: FormatUtils.formatDate(folder.createdAt)
            bindSelection(FileFolderItem.FolderItem(folder))
            bindClicks(binding.root, FileFolderItem.FolderItem(folder)) { onFolderClick(folder) }

            binding.btnMenu.setOnClickListener { view ->
                val popup = android.widget.PopupMenu(view.context, view)
                popup.menuInflater.inflate(R.menu.menu_folder, popup.menu)

                // --- THÊM DÒNG NÀY: Chèn nút Di chuyển vào menu ---
                // ID 999, Order 3 (hiện sau nút Xóa)
                popup.menu.add(0, 999, 3, "Di chuyển")
                popup.menu.add(0, MENU_SHARE, 4, "Chia sẻ")
                // ------------------------------------------------

                popup.setOnMenuItemClickListener { menuItem ->
                    when (menuItem.itemId) {
                        R.id.action_edit -> {
                            onFolderEdit(folder)
                            true
                        }
                        R.id.action_delete -> {
                            onFolderDelete(folder)
                            true
                        }
                        // --- THÊM CASE NÀY: Xử lý khi bấm Di chuyển ---
                        999 -> {
                            onItemMove(FileFolderItem.FolderItem(folder))
                            true
                        }
                        MENU_SHARE -> {
                            onItemShare(FileFolderItem.FolderItem(folder))
                            true
                        }
                        // ----------------------------------------------
                        else -> false
                    }
                }
                popup.show()
            }
        }
    }
    inner class FileViewHolder(private val binding: ItemFileBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bindSelection(item: FileFolderItem) = this@FileFolderAdapter.bindSelection(binding.root, binding.btnMenu, item)

        fun bind(file: CloudFile) {
            binding.tvName.text = file.name
            val date = FormatUtils.formatDate(file.createdAt)
            val size = FormatUtils.readableSize(file.sizeBytes)
            binding.tvMeta.text = subtitleFor?.invoke(FileFolderItem.FileItem(file)) ?: "$date | $size"
            bindSelection(FileFolderItem.FileItem(file))

            // Check if file is image or video
            val isImageOrVideo = FormatUtils.isImageOrVideo(file.mimeType)

            if (isImageOrVideo && file.downloadUrl.isNotEmpty()) {
                binding.imgThumbnail.visibility = ViewGroup.VISIBLE
                binding.layoutIcon.visibility = ViewGroup.GONE

                binding.imgThumbnail.load(file.downloadUrl) {
                    crossfade(true)
                    placeholder(R.drawable.ic_document)
                    error(R.drawable.ic_document)
                    listener(
                        onSuccess = { _, _ -> },
                        onError = { _, _ ->
                            binding.imgThumbnail.visibility = ViewGroup.GONE
                            binding.layoutIcon.visibility = ViewGroup.VISIBLE
                            binding.tvBadgeText.text = FormatUtils.iconLabel(file.name, file.mimeType)
                        }
                    )
                }
            } else {
                binding.imgThumbnail.visibility = ViewGroup.GONE
                binding.layoutIcon.visibility = ViewGroup.VISIBLE
                binding.tvBadgeText.text = FormatUtils.iconLabel(file.name, file.mimeType)
            }

            bindClicks(binding.root, FileFolderItem.FileItem(file)) { onFileClick(file) }

            binding.btnMenu.setOnClickListener { view ->
                val popup = android.widget.PopupMenu(view.context, view)
                popup.menuInflater.inflate(R.menu.menu_file, popup.menu)

                // --- THÊM DÒNG NÀY: Chèn nút Di chuyển vào menu ---
                popup.menu.add(0, 999, 4, "Di chuyển")
                popup.menu.add(0, MENU_ASK_AI, 4, "Hỏi AI về tài liệu")
                popup.menu.add(0, MENU_SHARE, 5, "Chia sẻ")
                // ------------------------------------------------

                popup.setOnMenuItemClickListener { menuItem ->
                    when (menuItem.itemId) {
                        R.id.action_edit -> {
                            onFileEdit(file)
                            true
                        }
                        R.id.action_download -> {
                            onFileDownload(file)
                            true
                        }
                        R.id.action_delete -> {
                            onFileDelete(file)
                            true
                        }
                        R.id.action_summarize -> {
                            onFileSummarize(file)
                            true
                        }
                        // --- THÊM CASE NÀY: Xử lý khi bấm Di chuyển ---
                        999 -> {
                            onItemMove(FileFolderItem.FileItem(file))
                            true
                        }
                        MENU_SHARE -> {
                            onItemShare(FileFolderItem.FileItem(file))
                            true
                        }
                        MENU_ASK_AI -> {
                            onFileAskAi(file)
                            true
                        }
                        // ----------------------------------------------
                        else -> false
                    }
                }
                popup.show()
            }
        }
    }

    companion object {
        private const val VIEW_TYPE_FOLDER = 0
        private const val VIEW_TYPE_FILE = 1
        private const val MENU_SHARE = 998
        private const val MENU_ASK_AI = 997
        private const val PAYLOAD_SELECTION = "selection"
    }
}


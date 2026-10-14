package necom.eduvn.cloudfolder.ui.browser

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.databinding.ItemFileBinding
import necom.eduvn.cloudfolder.databinding.ItemFileGridBinding
import necom.eduvn.cloudfolder.databinding.ItemFolderBinding
import necom.eduvn.cloudfolder.databinding.ItemFolderGridBinding
import necom.eduvn.cloudfolder.ui.common.FileVisuals
import necom.eduvn.cloudfolder.util.FormatUtils

// Danh sách thư mục + tệp dùng chung (Tệp, Chia sẻ, kết quả tìm kiếm). Hai chế độ hiển thị:
// danh sách (dòng 64dp) và lưới 2 cột (thư mục là thanh ngắn, tệp là thẻ có ảnh xem trước).
class FileFolderAdapter(
    private val onOpen: (FileFolderItem) -> Unit,
    // Nút ⋮ mở bảng thao tác; null = ẩn nút.
    private val onMenu: ((FileFolderItem) -> Unit)? = null,
    // Bật chế độ chọn nhiều: nhấn giữ để chọn, khi đang chọn thì chạm để chọn/bỏ chọn. null = tắt.
    private val onToggleSelect: ((FileFolderItem) -> Unit)? = null,
    // Dòng phụ tùy biến (ví dụ "Từ: email" ở tab Chia sẻ); null = mặc định.
    private val metaFor: ((FileFolderItem) -> String?)? = null,
    // Nhãn nhỏ cạnh dòng phụ: mặc định "Đã chia sẻ" nếu mục đang được chia sẻ cho người khác.
    private val tagFor: ((FileFolderItem) -> String?)? = null
) : ListAdapter<FileFolderItem, RecyclerView.ViewHolder>(Diff) {

    object Diff : DiffUtil.ItemCallback<FileFolderItem>() {
        override fun areItemsTheSame(oldItem: FileFolderItem, newItem: FileFolderItem) = oldItem.key == newItem.key
        override fun areContentsTheSame(oldItem: FileFolderItem, newItem: FileFolderItem) = oldItem == newItem
    }

    // Số mục trực tiếp trong mỗi thư mục (theo id), để hiện "3 mục · 12/10/2026".
    var folderCounts: Map<String, Int> = emptyMap()
        set(value) {
            if (field == value) return
            field = value
            notifyItemRangeChanged(0, itemCount)
        }

    var gridMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            notifyDataSetChanged()
        }

    private var selectedKeys: Set<String> = emptySet()
    private val isSelecting: Boolean get() = selectedKeys.isNotEmpty()

    // Chỉ vẽ lại trạng thái chọn (payload), không bind lại toàn bộ dòng.
    fun setSelection(keys: Set<String>) {
        if (keys == selectedKeys) return
        val modeChanged = keys.isEmpty() != selectedKeys.isEmpty()
        selectedKeys = keys
        notifyItemRangeChanged(0, itemCount, if (modeChanged) null else PAYLOAD_SELECTION)
    }

    // Lưới 2 cột: mọi mục chiếm 1 ô.
    fun spanSizeLookup() = object : GridLayoutManager.SpanSizeLookup() {
        override fun getSpanSize(position: Int) = 1
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is FileFolderItem.FolderItem -> if (gridMode) TYPE_FOLDER_GRID else TYPE_FOLDER
        is FileFolderItem.FileItem -> if (gridMode) TYPE_FILE_GRID else TYPE_FILE
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_FOLDER -> FolderHolder(ItemFolderBinding.inflate(inflater, parent, false))
            TYPE_FILE -> FileHolder(ItemFileBinding.inflate(inflater, parent, false))
            TYPE_FOLDER_GRID -> FolderGridHolder(ItemFolderGridBinding.inflate(inflater, parent, false))
            else -> FileGridHolder(ItemFileGridBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = getItem(position)
        when (holder) {
            is FolderHolder -> holder.bind((item as FileFolderItem.FolderItem).folder)
            is FileHolder -> holder.bind((item as FileFolderItem.FileItem).file)
            is FolderGridHolder -> holder.bind((item as FileFolderItem.FolderItem).folder)
            is FileGridHolder -> holder.bind((item as FileFolderItem.FileItem).file)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (PAYLOAD_SELECTION !in payloads) return onBindViewHolder(holder, position)
        (holder as? Selectable)?.bindSelection(getItem(position))
    }

    private interface Selectable {
        fun bindSelection(item: FileFolderItem)
    }

    // Nhãn mặc định: mục của mình đang chia sẻ cho người khác.
    private fun tag(item: FileFolderItem): String? = tagFor?.invoke(item) ?: when (item) {
        is FileFolderItem.FolderItem -> "Đã chia sẻ".takeIf { item.folder.sharedWith.isNotEmpty() && tagFor == null }
        is FileFolderItem.FileItem -> "Đã chia sẻ".takeIf { item.file.sharedWith.isNotEmpty() && tagFor == null }
    }

    private fun folderMeta(folder: Folder): String {
        val date = FormatUtils.formatFullDate(folder.createdAt)
        val count = folderCounts[folder.id] ?: return date
        return "$count mục · $date"
    }

    private fun fileMeta(file: CloudFile) =
        "${FormatUtils.shortSize(file.sizeBytes)} · ${FormatUtils.formatFullDate(file.createdAt)}"

    private fun bindClicks(root: View, item: FileFolderItem) {
        root.setOnClickListener { if (isSelecting) onToggleSelect?.invoke(item) else onOpen(item) }
        root.setOnLongClickListener {
            val toggle = onToggleSelect ?: return@setOnLongClickListener false
            toggle(item)
            true
        }
    }

    private fun bindMenu(button: View, item: FileFolderItem) {
        button.visibility = if (onMenu == null || isSelecting) View.GONE else View.VISIBLE
        button.setOnClickListener { onMenu?.invoke(item) }
    }

    // Dòng danh sách: ô chọn hiện khi đang chọn nhiều, dòng được chọn có nền surfaceVariant.
    private fun bindListSelection(root: View, check: android.widget.ImageView, menu: View, item: FileFolderItem) {
        val selected = item.key in selectedKeys
        root.isActivated = selected
        check.visibility = if (isSelecting) View.VISIBLE else View.GONE
        check.setImageResource(if (selected) R.drawable.ic_check_box else R.drawable.ic_check_box_blank)
        ImageViewCompat.setImageTintList(
            check,
            ContextCompat.getColorStateList(check.context, if (selected) R.color.cf_accent else R.color.cf_text2)
        )
        menu.visibility = if (onMenu == null || isSelecting) View.GONE else View.VISIBLE
    }

    private fun bindTag(tagView: android.widget.TextView, item: FileFolderItem) {
        val text = tag(item)
        tagView.visibility = if (text == null) View.GONE else View.VISIBLE
        tagView.text = text
    }

    inner class FolderHolder(private val b: ItemFolderBinding) : RecyclerView.ViewHolder(b.root), Selectable {
        override fun bindSelection(item: FileFolderItem) = bindListSelection(b.root, b.imgCheck, b.btnMenu, item)

        fun bind(folder: Folder) {
            val item = FileFolderItem.FolderItem(folder)
            b.tvName.text = folder.name
            b.tvMeta.text = metaFor?.invoke(item) ?: folderMeta(folder)
            b.imgFolder.setImageResource(if (folder.sharedWith.isNotEmpty()) R.drawable.ic_folder_shared else R.drawable.ic_folder)
            bindTag(b.tvTag, item)
            b.btnRestore.visibility = View.GONE
            bindClicks(b.root, item)
            bindMenu(b.btnMenu, item)
            bindSelection(item)
        }
    }

    inner class FileHolder(private val b: ItemFileBinding) : RecyclerView.ViewHolder(b.root), Selectable {
        override fun bindSelection(item: FileFolderItem) = bindListSelection(b.root, b.imgCheck, b.btnMenu, item)

        fun bind(file: CloudFile) {
            val item = FileFolderItem.FileItem(file)
            b.tvName.text = file.name
            b.tvMeta.text = metaFor?.invoke(item) ?: fileMeta(file)
            FileVisuals.bindPreview(b.imgThumbnail, b.tvType, file)
            bindTag(b.tvTag, item)
            b.btnRestore.visibility = View.GONE
            bindClicks(b.root, item)
            bindMenu(b.btnMenu, item)
            bindSelection(item)
        }
    }

    inner class FolderGridHolder(private val b: ItemFolderGridBinding) : RecyclerView.ViewHolder(b.root), Selectable {
        override fun bindSelection(item: FileFolderItem) {
            val selected = item.key in selectedKeys
            b.card.isChecked = selected
            b.card.strokeWidth = if (selected) b.root.resources.getDimensionPixelSize(R.dimen.cf_selected_stroke) else 0
        }

        fun bind(folder: Folder) {
            val item = FileFolderItem.FolderItem(folder)
            b.tvName.text = folder.name
            b.imgFolder.setImageResource(if (folder.sharedWith.isNotEmpty()) R.drawable.ic_folder_shared else R.drawable.ic_folder)
            bindClicks(b.card, item)
            b.card.setOnLongClickListener {
                onToggleSelect?.invoke(item)
                onToggleSelect != null
            }
            bindSelection(item)
        }
    }

    inner class FileGridHolder(private val b: ItemFileGridBinding) : RecyclerView.ViewHolder(b.root), Selectable {
        override fun bindSelection(item: FileFolderItem) {
            val selected = item.key in selectedKeys
            b.card.isChecked = selected
            b.card.strokeWidth = if (selected) b.root.resources.getDimensionPixelSize(R.dimen.cf_selected_stroke)
            else b.root.resources.getDimensionPixelSize(R.dimen.cf_card_stroke)
            b.btnMenu.visibility = if (onMenu == null || isSelecting) View.GONE else View.VISIBLE
        }

        fun bind(file: CloudFile) {
            val item = FileFolderItem.FileItem(file)
            b.tvName.text = file.name
            b.tvMeta.text = metaFor?.invoke(item) ?: FormatUtils.shortSize(file.sizeBytes)
            val kind = FileVisuals.kindOf(file.name, file.mimeType)
            b.tvType.text = FileVisuals.abbreviation(file.name, file.mimeType)
            b.tvType.setBackgroundColor(ContextCompat.getColor(b.root.context, kind.color))
            b.tvType.setTextColor(ContextCompat.getColor(b.root.context, kind.onColor))
            b.imgPlay.visibility = if (kind == FileVisuals.Kind.VIDEO) View.VISIBLE else View.GONE
            if (kind == FileVisuals.Kind.VIDEO) b.tvType.text = ""
            if (FileVisuals.isImage(file)) {
                b.imgThumbnail.visibility = View.VISIBLE
                b.imgThumbnail.load(file.downloadUrl) {
                    crossfade(true)
                    listener(onError = { _, _ -> b.imgThumbnail.visibility = View.GONE })
                }
            } else {
                b.imgThumbnail.visibility = View.GONE
            }
            bindClicks(b.card, item)
            b.card.setOnLongClickListener {
                onToggleSelect?.invoke(item)
                onToggleSelect != null
            }
            bindMenu(b.btnMenu, item)
            bindSelection(item)
        }
    }

    companion object {
        private const val TYPE_FOLDER = 0
        private const val TYPE_FILE = 1
        private const val TYPE_FOLDER_GRID = 2
        private const val TYPE_FILE_GRID = 3
        private const val PAYLOAD_SELECTION = "selection"
    }
}

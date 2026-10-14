package necom.eduvn.cloudfolder.ui.trash

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.databinding.ItemFileBinding
import necom.eduvn.cloudfolder.databinding.ItemFolderBinding
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.ui.common.FileVisuals
import necom.eduvn.cloudfolder.ui.common.showWithIcons
import java.util.concurrent.TimeUnit

// Danh sách trong Thùng rác: nút khôi phục ngay trên dòng, ⋮ có "Xóa vĩnh viễn".
// Không cho mở/sửa/di chuyển như ở danh sách thư mục.
class TrashAdapter(
    private val onRestoreFolder: (Folder) -> Unit,
    private val onDeleteFolderForever: (Folder) -> Unit,
    private val onRestoreFile: (CloudFile) -> Unit,
    private val onDeleteFileForever: (CloudFile) -> Unit
) : ListAdapter<FileFolderItem, RecyclerView.ViewHolder>(Diff) {

    // Nơi ở cũ của từng dòng (key -> TrashOrigin), do ViewModel tính.
    var origins: Map<String, TrashOrigin> = emptyMap()

    object Diff : DiffUtil.ItemCallback<FileFolderItem>() {
        override fun areItemsTheSame(oldItem: FileFolderItem, newItem: FileFolderItem) = oldItem.key == newItem.key
        override fun areContentsTheSame(oldItem: FileFolderItem, newItem: FileFolderItem) = oldItem == newItem
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is FileFolderItem.FolderItem -> VIEW_TYPE_FOLDER
        is FileFolderItem.FileItem -> VIEW_TYPE_FILE
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_FOLDER) FolderHolder(ItemFolderBinding.inflate(inflater, parent, false))
        else FileHolder(ItemFileBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is FileFolderItem.FolderItem -> (holder as FolderHolder).bind(item.folder)
            is FileFolderItem.FileItem -> (holder as FileHolder).bind(item.file)
        }
    }

    // "Còn 27 ngày · Tệp của tôi › A › B" (hoặc "· “A” cũng đã bị xóa"); dưới 7 ngày chuyển sang màu lỗi.
    private fun bindDaysLeft(meta: TextView, deletedAt: Long, origin: TrashOrigin?) {
        val elapsedDays = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis() - deletedAt).toInt()
        val daysLeft = (FirebaseRepository.TRASH_RETENTION_DAYS - elapsedDays).coerceAtLeast(0)
        val days = if (daysLeft <= 0) meta.context.getString(R.string.expires_today) else "Còn $daysLeft ngày"
        val where = when {
            origin == null -> null
            origin.trashedParent == null -> origin.path
            origin.trashedParent.isEmpty() -> "thư mục cũ không còn"
            else -> "“${origin.trashedParent}” cũng đã bị xóa"
        }
        meta.text = if (where == null) days else "$days · $where"
        meta.setTextColor(ContextCompat.getColor(meta.context, if (daysLeft < 7) R.color.cf_error else R.color.cf_text2))
    }

    private fun showMenu(anchor: View, onRestore: () -> Unit, onDeleteForever: () -> Unit) {
        val popup = PopupMenu(anchor.context, anchor)
        popup.menu.add(0, 1, 0, "Khôi phục").setIcon(R.drawable.ic_restore)
        popup.menu.add(0, 2, 1, "Xóa vĩnh viễn").setIcon(R.drawable.ic_delete_forever)
        popup.setOnMenuItemClickListener {
            if (it.itemId == 1) onRestore() else onDeleteForever()
            true
        }
        popup.showWithIcons()
    }

    inner class FolderHolder(private val b: ItemFolderBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(folder: Folder) {
            b.tvName.text = folder.name
            bindDaysLeft(b.tvMeta, folder.deletedAt, origins[FileFolderItem.FolderItem(folder).key])
            b.tvTag.visibility = View.GONE
            b.root.setOnClickListener(null)
            b.root.isClickable = false
            b.btnRestore.visibility = View.VISIBLE
            b.btnRestore.setOnClickListener { onRestoreFolder(folder) }
            b.btnMenu.setOnClickListener { showMenu(it, { onRestoreFolder(folder) }, { onDeleteFolderForever(folder) }) }
        }
    }

    inner class FileHolder(private val b: ItemFileBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(file: CloudFile) {
            b.tvName.text = file.name
            bindDaysLeft(b.tvMeta, file.deletedAt, origins[FileFolderItem.FileItem(file).key])
            b.tvTag.visibility = View.GONE
            FileVisuals.bindPreview(b.imgThumbnail, b.tvType, file)
            b.root.setOnClickListener(null)
            b.root.isClickable = false
            b.btnRestore.visibility = View.VISIBLE
            b.btnRestore.setOnClickListener { onRestoreFile(file) }
            b.btnMenu.setOnClickListener { showMenu(it, { onRestoreFile(file) }, { onDeleteFileForever(file) }) }
        }
    }

    companion object {
        private const val VIEW_TYPE_FOLDER = 0
        private const val VIEW_TYPE_FILE = 1
    }
}

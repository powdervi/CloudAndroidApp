package necom.eduvn.cloudfolder.ui.trash

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.databinding.ItemFileBinding
import necom.eduvn.cloudfolder.databinding.ItemFolderBinding
import necom.eduvn.cloudfolder.ui.dashboard.FileFolderItem
import necom.eduvn.cloudfolder.util.FormatUtils
import java.util.concurrent.TimeUnit

// Danh sách trong Thùng rác: mỗi mục chỉ có 2 hành động (Khôi phục / Xóa vĩnh viễn),
// không cho mở/sửa/di chuyển như FileFolderAdapter ở màn hình chính.
class TrashAdapter(
    private val onRestoreFolder: (Folder) -> Unit,
    private val onDeleteFolderForever: (Folder) -> Unit,
    private val onRestoreFile: (CloudFile) -> Unit,
    private val onDeleteFileForever: (CloudFile) -> Unit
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

    override fun getItemViewType(position: Int): Int {
        return when (getItem(position)) {
            is FileFolderItem.FolderItem -> VIEW_TYPE_FOLDER
            is FileFolderItem.FileItem -> VIEW_TYPE_FILE
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            VIEW_TYPE_FOLDER -> FolderViewHolder(
                ItemFolderBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
            VIEW_TYPE_FILE -> FileViewHolder(
                ItemFileBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
            else -> throw IllegalArgumentException("Unknown view type: $viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is FileFolderItem.FolderItem -> (holder as FolderViewHolder).bind(item.folder)
            is FileFolderItem.FileItem -> (holder as FileViewHolder).bind(item.file)
        }
    }

    // Hiển thị số ngày còn lại trước khi bị xóa vĩnh viễn, đổi màu theo mức độ khẩn cấp
    // (đỏ: <=3 ngày, cam: <=10 ngày, xanh: còn nhiều thời gian).
    private fun bindDaysLeft(badge: TextView, deletedAt: Long) {
        val elapsedDays = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis() - deletedAt).toInt()
        val daysLeft = (FirebaseRepository.TRASH_RETENTION_DAYS - elapsedDays).coerceAtLeast(0)

        badge.visibility = ViewGroup.VISIBLE
        badge.text = if (daysLeft <= 0) {
            badge.context.getString(R.string.expires_today)
        } else {
            badge.context.getString(R.string.days_left, daysLeft)
        }

        val colorRes = when {
            daysLeft <= 3 -> R.color.error
            daysLeft <= 10 -> R.color.tertiary
            else -> R.color.primary
        }
        badge.background.mutate().setTint(ContextCompat.getColor(badge.context, colorRes))
    }

    private fun showTrashMenu(anchor: android.view.View, onRestore: () -> Unit, onDeleteForever: () -> Unit) {
        val popup = PopupMenu(anchor.context, anchor)
        popup.menuInflater.inflate(R.menu.menu_trash_item, popup.menu)
        popup.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                R.id.action_restore -> {
                    onRestore()
                    true
                }
                R.id.action_delete_forever -> {
                    onDeleteForever()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    inner class FolderViewHolder(private val binding: ItemFolderBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(folder: Folder) {
            binding.tvName.text = folder.name
            binding.tvDate.text = FormatUtils.formatDate(folder.deletedAt)
            bindDaysLeft(binding.tvDaysLeft, folder.deletedAt)
            binding.root.setOnClickListener(null)
            binding.btnMenu.setOnClickListener { view ->
                showTrashMenu(view, { onRestoreFolder(folder) }, { onDeleteFolderForever(folder) })
            }
        }
    }

    inner class FileViewHolder(private val binding: ItemFileBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(file: CloudFile) {
            binding.tvName.text = file.name
            binding.tvMeta.text = FormatUtils.formatDate(file.deletedAt)
            bindDaysLeft(binding.tvDaysLeft, file.deletedAt)
            binding.root.setOnClickListener(null)

            val isImageOrVideo = FormatUtils.isImageOrVideo(file.mimeType)
            if (isImageOrVideo && file.downloadUrl.isNotEmpty()) {
                binding.imgThumbnail.visibility = ViewGroup.VISIBLE
                binding.layoutIcon.visibility = ViewGroup.GONE
                binding.imgThumbnail.load(file.downloadUrl) {
                    crossfade(true)
                    placeholder(R.drawable.ic_document)
                    error(R.drawable.ic_document)
                }
            } else {
                binding.imgThumbnail.visibility = ViewGroup.GONE
                binding.layoutIcon.visibility = ViewGroup.VISIBLE
                binding.tvBadgeText.text = FormatUtils.iconLabel(file.name, file.mimeType)
            }

            binding.btnMenu.setOnClickListener { view ->
                showTrashMenu(view, { onRestoreFile(file) }, { onDeleteFileForever(file) })
            }
        }
    }

    companion object {
        private const val VIEW_TYPE_FOLDER = 0
        private const val VIEW_TYPE_FILE = 1
    }
}

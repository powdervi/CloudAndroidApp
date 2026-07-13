package necom.eduvn.cloudfolder.ui.folder

import android.view.LayoutInflater
import android.view.MenuItem
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.databinding.ItemFileBinding
import necom.eduvn.cloudfolder.util.FormatUtils

class FileAdapter(
    private val onClick: (CloudFile) -> Unit,
    private val onEdit: (CloudFile) -> Unit,
    private val onDelete: (CloudFile) -> Unit,
    private val onDownload: (CloudFile) -> Unit
) : ListAdapter<CloudFile, FileAdapter.FileViewHolder>(Diff) {

    object Diff : DiffUtil.ItemCallback<CloudFile>() {
        override fun areItemsTheSame(oldItem: CloudFile, newItem: CloudFile): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: CloudFile, newItem: CloudFile): Boolean =
            oldItem == newItem
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FileViewHolder {
        val binding = ItemFileBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return FileViewHolder(binding)
    }

    override fun onBindViewHolder(holder: FileViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class FileViewHolder(private val binding: ItemFileBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: CloudFile) {
            binding.tvName.text = item.name
            // Format: "23/11 | 1,87 KB"
            val date = FormatUtils.formatDate(item.createdAt)
            val size = FormatUtils.readableSize(item.sizeBytes)
            binding.tvMeta.text = "$date | $size"
            
            // Check if file is image or video
            val isImageOrVideo = FormatUtils.isImageOrVideo(item.mimeType)
            
            if (isImageOrVideo && item.downloadUrl.isNotEmpty()) {
                // Show thumbnail for images and videos
                binding.imgThumbnail.visibility = ViewGroup.VISIBLE
                binding.layoutIcon.visibility = ViewGroup.GONE
                
                binding.imgThumbnail.load(item.downloadUrl) {
                    crossfade(true)
                    placeholder(R.drawable.ic_document)
                    error(R.drawable.ic_document)
                    listener(
                        onSuccess = { _, _ ->
                            // Thumbnail loaded successfully
                        },
                        onError = { _, _ ->
                            // If thumbnail fails to load, show icon instead
                            binding.imgThumbnail.visibility = ViewGroup.GONE
                            binding.layoutIcon.visibility = ViewGroup.VISIBLE
                            binding.tvBadgeText.text = FormatUtils.iconLabel(item.name, item.mimeType)
                        }
                    )
                }
            } else {
                // Show default icon for other file types
                binding.imgThumbnail.visibility = ViewGroup.GONE
                binding.layoutIcon.visibility = ViewGroup.VISIBLE
                binding.tvBadgeText.text = FormatUtils.iconLabel(item.name, item.mimeType)
            }
            
            binding.root.setOnClickListener { onClick(item) }
            
            binding.btnMenu.setOnClickListener { view ->
                val popup = PopupMenu(view.context, view)
                popup.menuInflater.inflate(R.menu.menu_file, popup.menu)
                popup.setOnMenuItemClickListener { menuItem ->
                    when (menuItem.itemId) {
                        R.id.action_edit -> {
                            onEdit(item)
                            true
                        }
                        R.id.action_download -> {
                            onDownload(item)
                            true
                        }
                        R.id.action_delete -> {
                            onDelete(item)
                            true
                        }
                        else -> false
                    }
                }
                popup.show()
            }
        }
    }
}


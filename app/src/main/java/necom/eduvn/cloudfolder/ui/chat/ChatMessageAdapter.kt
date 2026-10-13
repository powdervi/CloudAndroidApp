package necom.eduvn.cloudfolder.ui.chat

import android.view.LayoutInflater
import android.view.ViewGroup
import com.google.android.material.color.MaterialColors
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.databinding.ItemChatAiBinding
import necom.eduvn.cloudfolder.databinding.ItemChatUserBinding

// Danh sách tin nhắn: câu hỏi của người dùng căn phải, câu trả lời của AI căn trái.
class ChatMessageAdapter : ListAdapter<ChatMessage, RecyclerView.ViewHolder>(Diff) {

    object Diff : DiffUtil.ItemCallback<ChatMessage>() {
        override fun areItemsTheSame(oldItem: ChatMessage, newItem: ChatMessage) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: ChatMessage, newItem: ChatMessage) = oldItem == newItem
    }

    override fun getItemViewType(position: Int) = if (getItem(position).fromUser) VIEW_TYPE_USER else VIEW_TYPE_AI

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_USER) {
            UserViewHolder(ItemChatUserBinding.inflate(inflater, parent, false))
        } else {
            AiViewHolder(ItemChatAiBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val message = getItem(position)
        when (holder) {
            is UserViewHolder -> holder.binding.tvMessage.text = message.text
            is AiViewHolder -> {
                holder.binding.tvMessage.text = message.text
                val attr = if (message.isError) androidx.appcompat.R.attr.colorError else com.google.android.material.R.attr.colorOnSurface
                holder.binding.tvMessage.setTextColor(MaterialColors.getColor(holder.itemView, attr))
            }
        }
    }

    class UserViewHolder(val binding: ItemChatUserBinding) : RecyclerView.ViewHolder(binding.root)
    class AiViewHolder(val binding: ItemChatAiBinding) : RecyclerView.ViewHolder(binding.root)

    private companion object {
        const val VIEW_TYPE_USER = 0
        const val VIEW_TYPE_AI = 1
    }
}

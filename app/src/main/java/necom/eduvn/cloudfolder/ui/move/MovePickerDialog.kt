package necom.eduvn.cloudfolder.ui.move

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResult
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.databinding.DialogMovePickerBinding
import necom.eduvn.cloudfolder.databinding.ItemTreeFolderBinding

// Màn hình toàn trang chọn thư mục đích khi di chuyển. Trả id thư mục đích ("" = Tệp của tôi)
// qua Fragment Result API; màn hình gọi tự thực hiện việc di chuyển.
@AndroidEntryPoint
class MovePickerDialog : DialogFragment() {

    private var _binding: DialogMovePickerBinding? = null
    private val binding get() = _binding!!
    private val viewModel: MovePickerViewModel by viewModels()

    private val adapter = TreeAdapter(
        onSelect = { viewModel.select(it) },
        onToggle = { viewModel.toggleExpanded(it.id) }
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.Theme_CF_FullScreenDialog)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DialogMovePickerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        dialog?.window?.let { WindowCompat.setDecorFitsSystemWindows(it, false) }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { root, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            root.updatePadding(top = bars.top, bottom = bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        val count = requireArguments().getInt(ARG_COUNT, 1)
        binding.tvTitle.text = if (count > 1) "Di chuyển $count mục" else "Di chuyển 1 mục"
        binding.recyclerTree.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerTree.adapter = adapter
        binding.btnClose.setOnClickListener { dismiss() }
        binding.btnNewFolder.setOnClickListener { askNewFolderName() }
        binding.btnMove.setOnClickListener {
            val target = viewModel.uiState.value.selectedId ?: return@setOnClickListener
            setFragmentResult(requireArguments().getString(ARG_REQUEST_KEY)!!, bundleOf(RESULT_TARGET to target))
            dismiss()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collect { state ->
                        adapter.submitList(state.rows)
                        binding.btnMove.isEnabled = state.selectedId != null
                    }
                }
                launch {
                    viewModel.messages.collect {
                        Toast.makeText(requireContext(), it.asString(requireContext()), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun askNewFolderName() {
        val input = layoutInflater.inflate(R.layout.dialog_create_folder, null)
        val edtName: TextInputEditText = input.findViewById(R.id.edtFolderName)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Thư mục mới")
            .setView(input)
            .setPositiveButton("Tạo") { _, _ -> viewModel.createFolder(edtName.text?.toString().orEmpty()) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class TreeAdapter(
        private val onSelect: (TreeRow) -> Unit,
        private val onToggle: (TreeRow) -> Unit
    ) : ListAdapter<TreeRow, TreeAdapter.Holder>(object : DiffUtil.ItemCallback<TreeRow>() {
        override fun areItemsTheSame(oldItem: TreeRow, newItem: TreeRow) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: TreeRow, newItem: TreeRow) = oldItem == newItem
    }) {
        class Holder(val b: ItemTreeFolderBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemTreeFolderBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = getItem(position)
            val b = holder.b
            val density = b.root.resources.displayMetrics.density
            b.root.updatePadding(left = ((8 + 32 * row.depth) * density).toInt())
            b.root.isSelected = row.selected
            // Làm mờ các con (không làm mờ root: animation thêm dòng của RecyclerView sẽ đặt lại alpha của root).
            val alpha = if (row.enabled || row.id.isEmpty()) 1f else 0.45f
            b.tvName.alpha = alpha
            b.imgFolder.alpha = alpha
            b.tvName.text = row.name
            b.imgFolder.setImageResource(if (row.id.isEmpty()) R.drawable.ic_cloud else R.drawable.ic_folder)
            b.imgCheck.visibility = if (row.selected) View.VISIBLE else View.GONE
            b.imgExpand.visibility = if (row.hasChildren) View.VISIBLE else View.INVISIBLE
            b.imgExpand.setImageResource(if (row.expanded) R.drawable.ic_expand_more else R.drawable.ic_chevron_right)
            b.imgExpand.setOnClickListener { onToggle(row) }
            b.root.setOnClickListener { onSelect(row) }
        }
    }

    companion object {
        const val ARG_MOVING_FOLDERS = "movingFolders"
        const val ARG_CURRENT_FOLDER = "currentFolder"
        private const val ARG_COUNT = "count"
        private const val ARG_REQUEST_KEY = "requestKey"
        private const val RESULT_TARGET = "target"

        fun show(host: Fragment, requestKey: String, count: Int, movingFolderIds: List<String>, currentFolderId: String) {
            MovePickerDialog().apply {
                arguments = bundleOf(
                    ARG_REQUEST_KEY to requestKey,
                    ARG_COUNT to count,
                    ARG_MOVING_FOLDERS to movingFolderIds.toTypedArray(),
                    ARG_CURRENT_FOLDER to currentFolderId
                )
            }.show(host.childFragmentManager, "move_picker")
        }

        // Nhận id thư mục đích người dùng chọn.
        fun listen(host: Fragment, requestKey: String, onTarget: (String) -> Unit) {
            host.childFragmentManager.setFragmentResultListener(requestKey, host) { _, result ->
                onTarget(result.getString(RESULT_TARGET) ?: return@setFragmentResultListener)
            }
        }
    }
}

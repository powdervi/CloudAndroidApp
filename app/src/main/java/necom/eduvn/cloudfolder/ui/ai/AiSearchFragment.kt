package necom.eduvn.cloudfolder.ui.ai
import necom.eduvn.cloudfolder.security.consent

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.os.bundleOf
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.databinding.FragmentAiSearchBinding
import necom.eduvn.cloudfolder.databinding.ItemSearchResultBinding
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.ui.common.FileVisuals
import necom.eduvn.cloudfolder.ui.common.Motion
import necom.eduvn.cloudfolder.ui.common.appChrome

// Tìm kiếm + Trợ lý AI (mở từ ô tìm kiếm ở trang chủ). Kết quả tìm thường hiện ngay khi gõ;
// bấm tìm trên bàn phím hoặc chip "Hỏi AI" để Gemini hiểu câu tự nhiên.
@AndroidEntryPoint
class AiSearchFragment : Fragment() {

    private var _binding: FragmentAiSearchBinding? = null
    private val binding get() = _binding!!
    private val viewModel: AiSearchViewModel by viewModels()

    private val adapter = ResultAdapter { open(it.item) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.sharedAxisX(this)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentAiSearchBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.recyclerResults.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerResults.adapter = adapter
        binding.btnBack.setOnClickListener { findNavController().popBackStack() }
        binding.edtQuery.doAfterTextChanged { viewModel.setQuery(it?.toString().orEmpty()) }
        binding.edtQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            askAi()
            true
        }
        binding.chipAskAi.setOnClickListener { askAi() }
        // Chip gợi ý: điền câu hỏi mẫu rồi hỏi AI luôn.
        binding.chipSuggestions.children.filterIsInstance<Chip>().filter { it.id != R.id.chipAskAi }.forEach { chip ->
            chip.setOnClickListener {
                binding.edtQuery.setText(chip.text)
                binding.edtQuery.setSelection(chip.text.length)
                askAi()
            }
        }

        if (savedInstanceState == null) {
            binding.edtQuery.requestFocus()
            binding.edtQuery.post {
                requireContext().getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(_binding?.edtQuery ?: return@post, InputMethodManager.SHOW_IMPLICIT)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect(::render)
            }
        }
    }

    private fun askAi() {
        val query = binding.edtQuery.text?.toString().orEmpty()
        if (query.isBlank()) {
            binding.queryLayout.error = "Nhập câu hỏi, ví dụ: ảnh bãi biển tuần này"
            return
        }
        binding.queryLayout.error = null
        requireContext().getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(binding.edtQuery.windowToken, 0)
        consent("Tìm kiếm với AI") { viewModel.askAi(query) }
    }

    private fun render(state: AiSearchUiState) {
        adapter.submitList(state.results)
        binding.progressAi.isVisible = state.isAsking
        binding.aiSection.isVisible = state.aiFilter != null

        val group = binding.chipConditions
        group.removeAllViews()
        state.conditions.forEach { condition ->
            val chip = layoutInflater.inflate(R.layout.item_condition_chip, group, false) as Chip
            chip.text = condition.label
            chip.setOnCloseIconClickListener { viewModel.removeCondition(condition) }
            group.addView(chip)
        }

        binding.tvStatus.text = when {
            state.error != null -> state.error.asString(requireContext())
            state.isAsking -> "AI đang đọc câu hỏi…"
            state.query.isBlank() && state.aiFilter == null -> ""
            state.results.isEmpty() -> "Không tìm thấy tệp nào khớp"
            else -> "${state.results.size} kết quả"
        }
        binding.tvStatus.setTextColor(requireContext().getColor(if (state.error != null) R.color.cf_error else R.color.cf_text2))
        binding.tvStatus.isVisible = binding.tvStatus.text.isNotEmpty()
        binding.tvTip.isVisible = state.results.isEmpty() && !state.isAsking
    }

    private fun open(item: FileFolderItem) {
        when (item) {
            is FileFolderItem.FolderItem -> appChrome?.openFolder(item.folder.id, item.folder.name)
            is FileFolderItem.FileItem -> findNavController().navigate(
                R.id.action_global_fileDetail,
                bundleOf("fileId" to item.file.id)
            )
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class ResultAdapter(private val onClick: (SearchResult) -> Unit) :
        ListAdapter<SearchResult, ResultAdapter.Holder>(object : DiffUtil.ItemCallback<SearchResult>() {
            override fun areItemsTheSame(oldItem: SearchResult, newItem: SearchResult) = oldItem.item.key == newItem.item.key
            override fun areContentsTheSame(oldItem: SearchResult, newItem: SearchResult) = oldItem == newItem
        }) {
        class Holder(val b: ItemSearchResultBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemSearchResultBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val result = getItem(position)
            val b = holder.b
            b.tvName.text = result.item.name
            b.tvLocation.text = result.location
            b.tvReason.text = result.reason
            when (val item = result.item) {
                is FileFolderItem.FolderItem -> {
                    b.imgFolder.isVisible = true
                    b.tvType.isVisible = false
                    b.imgThumbnail.isVisible = false
                }
                is FileFolderItem.FileItem -> {
                    b.imgFolder.isVisible = false
                    FileVisuals.bindPreview(b.imgThumbnail, b.tvType, item.file)
                }
            }
            b.root.setOnClickListener { onClick(result) }
        }
    }
}

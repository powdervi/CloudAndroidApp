package necom.eduvn.cloudfolder.ui.ai

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.databinding.FragmentAiSearchBinding
import necom.eduvn.cloudfolder.ui.browser.FileFolderAdapter
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.ui.common.Motion
import android.view.inputmethod.EditorInfo
import androidx.core.view.children
import com.google.android.material.chip.Chip

// Màn hình trợ lý tìm kiếm AI; logic gọi Gemini và lọc kết quả nằm ở AiSearchViewModel.
@AndroidEntryPoint
class AiSearchFragment : Fragment() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.sharedAxisX(this)
    }

    private var _binding: FragmentAiSearchBinding? = null
    private val binding get() = _binding!!
    private val viewModel: AiSearchViewModel by viewModels()

    private val adapter = FileFolderAdapter(
        onFolderClick = { folder -> openFolder(folder) },
        onFileClick = { file -> openFile(file) },
        onFileEdit = {},
        onFileDelete = {},
        onFileDownload = {},
        onItemMove = {},
        readOnly = true
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAiSearchBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.recyclerResults.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerResults.adapter = adapter
        binding.btnBack.setOnClickListener { findNavController().popBackStack() }
        binding.btnAsk.setOnClickListener { viewModel.search(binding.edtQuery.text?.toString().orEmpty()) }
        binding.edtQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            binding.btnAsk.performClick()
            true
        }
        // Chip gợi ý: điền câu hỏi mẫu vào ô rồi hỏi luôn.
        binding.chipSuggestions.children.filterIsInstance<Chip>().forEach { chip ->
            chip.setOnClickListener {
                binding.edtQuery.setText(chip.text)
                viewModel.search(chip.text.toString())
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect(::render)
            }
        }
    }

    private fun render(state: AiSearchUiState) {
        binding.progressBar.visibility = if (state.isSearching) View.VISIBLE else View.GONE
        binding.btnAsk.isEnabled = !state.isSearching
        state.status?.let { binding.tvStatus.text = it.asString(requireContext()) }
        val hadResults = adapter.itemCount > 0
        adapter.submitList(state.results) {
            if (!hadResults && state.results.isNotEmpty()) Motion.animateListEntry(binding.recyclerResults)
        }
    }

    private fun openFolder(folder: Folder) {
        val bundle = Bundle().apply {
            putString("folderId", folder.id)
            putString("folderName", folder.name)
        }
        findNavController().navigate(R.id.action_aiSearch_to_folderDetail, bundle)
    }

    private fun openFile(file: CloudFile) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(file.downloadUrl), file.mimeType.ifEmpty { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (ex: Exception) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(file.downloadUrl)))
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

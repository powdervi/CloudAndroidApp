package necom.eduvn.cloudfolder.ui.ai

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.ai.GeminiService
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.databinding.FragmentAiSearchBinding
import necom.eduvn.cloudfolder.ui.dashboard.FileFolderAdapter
import necom.eduvn.cloudfolder.ui.dashboard.FileFolderItem
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

// Trợ lý tìm file bằng ngôn ngữ tự nhiên: Gemini đọc câu hỏi của người dùng và
// chuyển thành bộ lọc có cấu trúc (từ khóa/loại file/khoảng thời gian), sau đó
// app tự lọc trên toàn bộ file/folder của user (không giới hạn theo thư mục hiện tại).
@AndroidEntryPoint
class AiSearchFragment : Fragment() {

    private var _binding: FragmentAiSearchBinding? = null
    private val binding get() = _binding!!
    @Inject lateinit var repo: FirebaseRepository
    @Inject lateinit var gemini: GeminiService

    private val adapter = FileFolderAdapter(
        onFolderClick = { folder -> openFolder(folder) },
        onFileClick = { file -> openFile(file) },
        onFileEdit = {},
        onFileDelete = {},
        onFileDownload = {},
        onItemMove = {}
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
        binding.btnAsk.setOnClickListener { runAiSearch() }
    }

    private fun runAiSearch() {
        val query = binding.edtQuery.text?.toString()?.trim().orEmpty()
        if (query.isEmpty()) return
        if (repo.currentUserId() == null) return

        binding.progressBar.visibility = View.VISIBLE
        binding.tvStatus.text = getString(R.string.ai_searching)
        adapter.submitList(emptyList())
        binding.btnAsk.isEnabled = false

        // Dùng scope của view (không phải của Fragment) để rời màn hình khi Gemini
        // chưa trả lời thì coroutine bị hủy, không chạm vào binding đã null.
        viewLifecycleOwner.lifecycleScope.launch {
            // Gọi Gemini và tải dữ liệu song song thay vì lần lượt.
            val filesDeferred = async { repo.getAllFiles() }
            val foldersDeferred = async { repo.getAllFolders() }
            val filter = gemini.parseSearchQuery(query)
            val files = filesDeferred.await()
            val folders = foldersDeferred.await()

            binding.progressBar.visibility = View.GONE
            binding.btnAsk.isEnabled = true

            val error = filter.exceptionOrNull() ?: files.exceptionOrNull() ?: folders.exceptionOrNull()
            if (error != null) {
                binding.tvStatus.text = error.localizedMessage ?: "Lỗi không xác định"
                return@launch
            }

            val results = applyFilter(files.getOrThrow(), folders.getOrThrow(), filter.getOrThrow())
            adapter.submitList(results)
            binding.tvStatus.text = if (results.isEmpty()) {
                getString(R.string.ai_search_no_result)
            } else {
                getString(R.string.ai_search_result_count, results.size)
            }
        }
    }

    private fun applyFilter(
        files: List<CloudFile>,
        folders: List<Folder>,
        filter: GeminiService.SearchFilter
    ): List<FileFolderItem> {
        val cutoff = filter.daysAgo?.let { System.currentTimeMillis() - it * 24L * 60 * 60 * 1000 }

        val matchedFiles = files.filter { file ->
            val matchesCategory = when (filter.fileCategory) {
                "image" -> file.mimeType.startsWith("image/")
                "pdf" -> file.mimeType.contains("pdf")
                "document" -> file.mimeType.contains("word") ||
                    file.mimeType.contains("document") ||
                    file.mimeType.startsWith("text/")
                else -> true
            }
            val matchesKeyword = filter.keywords.isEmpty() || filter.keywords.any { kw ->
                file.name.contains(kw, ignoreCase = true) || file.extractedText.contains(kw, ignoreCase = true)
            }
            val matchesDate = cutoff == null || file.createdAt >= cutoff
            matchesCategory && matchesKeyword && matchesDate
        }

        // Chỉ khớp folder theo tên khi người dùng không chỉ định rõ loại file cụ thể.
        val matchedFolders = if (filter.fileCategory == "any" && filter.keywords.isNotEmpty()) {
            folders.filter { folder -> filter.keywords.any { kw -> folder.name.contains(kw, ignoreCase = true) } }
        } else {
            emptyList()
        }

        val combined = mutableListOf<FileFolderItem>()
        combined.addAll(matchedFolders.map { FileFolderItem.FolderItem(it) })
        combined.addAll(matchedFiles.map { FileFolderItem.FileItem(it) })
        return combined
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

package necom.eduvn.cloudfolder.ui.trash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.databinding.FragmentTrashBinding
import necom.eduvn.cloudfolder.ui.dashboard.FileFolderItem
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

@AndroidEntryPoint
class TrashFragment : Fragment() {

    private var _binding: FragmentTrashBinding? = null
    private val binding get() = _binding!!
    @Inject lateinit var repo: FirebaseRepository

    private val adapter = TrashAdapter(
        onRestoreFolder = { folder -> runAction(R.string.restored, "Lỗi khôi phục") { repo.restoreFolder(folder) } },
        onDeleteFolderForever = { folder ->
            confirmDeleteForever { runAction(R.string.deleted_forever, "Lỗi xóa") { repo.deleteFolderPermanently(folder) } }
        },
        onRestoreFile = { file -> runAction(R.string.restored, "Lỗi khôi phục") { repo.restoreFile(file) } },
        onDeleteFileForever = { file ->
            confirmDeleteForever { runAction(R.string.deleted_forever, "Lỗi xóa") { repo.deleteFilePermanently(file) } }
        }
    )

    private var trashedFolders: List<Folder> = emptyList()
    private var trashedFiles: List<CloudFile> = emptyList()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTrashBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.recyclerTrash.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerTrash.adapter = adapter
        binding.btnBack.setOnClickListener { findNavController().popBackStack() }
        binding.btnEmptyTrash.setOnClickListener { confirmEmptyTrash() }

        if (repo.currentUserId() == null) {
            findNavController().popBackStack()
            return
        }

        viewLifecycleOwner.lifecycleScope.launch {
            // Dọn ngay các mục đã quá hạn khi người dùng mở màn hình này,
            // để danh sách hiển thị không còn các mục lẽ ra đã bị xóa vĩnh viễn.
            launch { repo.purgeExpiredTrash() }

            // Chỉ lắng nghe Firestore khi màn hình đang hiển thị; tự gỡ listener khi vào nền.
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    repo.observeTrashedFolders()
                        .catch { showError(it) }
                        .collect { folders ->
                            trashedFolders = folders
                            updateList()
                        }
                }
                launch {
                    repo.observeTrashedFiles()
                        .catch { showError(it) }
                        .collect { files ->
                            trashedFiles = files
                            updateList()
                        }
                }
            }
        }
    }

    private fun updateList() {
        val combined = mutableListOf<FileFolderItem>()
        combined.addAll(trashedFolders.map { FileFolderItem.FolderItem(it) })
        combined.addAll(trashedFiles.map { FileFolderItem.FileItem(it) })
        adapter.submitList(combined)
        binding.emptyView.visibility = if (combined.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showError(error: Throwable) {
        Toast.makeText(requireContext(), error.localizedMessage, Toast.LENGTH_LONG).show()
    }

    // Chạy một thao tác trên thùng rác rồi báo kết quả bằng Toast.
    private fun runAction(successMessage: Int, fallbackError: String, action: suspend () -> Result<Unit>) {
        viewLifecycleOwner.lifecycleScope.launch {
            action()
                .onSuccess { Toast.makeText(requireContext(), successMessage, Toast.LENGTH_SHORT).show() }
                .onFailure {
                    Toast.makeText(requireContext(), it.localizedMessage ?: fallbackError, Toast.LENGTH_LONG).show()
                }
        }
    }

    private fun confirmDeleteForever(onConfirmed: () -> Unit) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.delete_forever)
            .setMessage(R.string.delete_forever_confirm)
            .setPositiveButton(R.string.yes) { dialog, _ ->
                onConfirmed()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.no) { dialog, _ -> dialog.dismiss() }
            .show()
    }

    private fun confirmEmptyTrash() {
        if (trashedFolders.isEmpty() && trashedFiles.isEmpty()) return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.empty_trash)
            .setMessage(R.string.empty_trash_confirm)
            .setPositiveButton(R.string.yes) { dialog, _ ->
                runAction(R.string.deleted_forever, "Lỗi xóa") { repo.emptyTrash() }
                dialog.dismiss()
            }
            .setNegativeButton(R.string.no) { dialog, _ -> dialog.dismiss() }
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

package necom.eduvn.cloudfolder.ui.trash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.firestore.ListenerRegistration
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.databinding.FragmentTrashBinding
import necom.eduvn.cloudfolder.ui.dashboard.FileFolderItem
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class TrashFragment : Fragment() {

    private var _binding: FragmentTrashBinding? = null
    private val binding get() = _binding!!
    @Inject lateinit var repo: FirebaseRepository

    private val adapter = TrashAdapter(
        onRestoreFolder = { folder -> restoreFolder(folder) },
        onDeleteFolderForever = { folder -> confirmDeleteForever { repo.deleteFolderPermanently(folder, ::onActionResult) } },
        onRestoreFile = { file -> restoreFile(file) },
        onDeleteFileForever = { file -> confirmDeleteForever { repo.deleteFilePermanently(file, ::onActionResult) } }
    )

    private var folderListener: ListenerRegistration? = null
    private var fileListener: ListenerRegistration? = null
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
    }

    override fun onStart() {
        super.onStart()
        if (repo.currentUserId() == null) {
            findNavController().popBackStack()
            return
        }

        // Dọn ngay các mục đã quá hạn khi người dùng mở màn hình này,
        // để danh sách hiển thị không còn các mục lẽ ra đã bị xóa vĩnh viễn.
        repo.purgeExpiredTrash { _, _ -> }

        folderListener = repo.listenTrashedFolders { folders, error ->
            if (error != null) {
                Toast.makeText(requireContext(), error, Toast.LENGTH_LONG).show()
                return@listenTrashedFolders
            }
            trashedFolders = folders
            updateList()
        }

        fileListener = repo.listenTrashedFiles { files, error ->
            if (error != null) {
                Toast.makeText(requireContext(), error, Toast.LENGTH_LONG).show()
                return@listenTrashedFiles
            }
            trashedFiles = files
            updateList()
        }
    }

    override fun onStop() {
        folderListener?.remove()
        folderListener = null
        fileListener?.remove()
        fileListener = null
        super.onStop()
    }

    private fun updateList() {
        val combined = mutableListOf<FileFolderItem>()
        combined.addAll(trashedFolders.map { FileFolderItem.FolderItem(it) })
        combined.addAll(trashedFiles.map { FileFolderItem.FileItem(it) })
        adapter.submitList(combined)
        binding.emptyView.visibility = if (combined.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun restoreFolder(folder: Folder) {
        repo.restoreFolder(folder) { success, message ->
            if (success) {
                Toast.makeText(requireContext(), R.string.restored, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(requireContext(), message ?: "Lỗi khôi phục", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun restoreFile(file: CloudFile) {
        repo.restoreFile(file) { success, message ->
            if (success) {
                Toast.makeText(requireContext(), R.string.restored, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(requireContext(), message ?: "Lỗi khôi phục", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun onActionResult(success: Boolean, message: String?) {
        if (success) {
            Toast.makeText(requireContext(), R.string.deleted_forever, Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(requireContext(), message ?: "Lỗi xóa", Toast.LENGTH_LONG).show()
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
                repo.emptyTrash(::onActionResult)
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

package necom.eduvn.cloudfolder.ui.profile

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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.CloudRepository
import necom.eduvn.cloudfolder.data.prefs.AppPrefs
import necom.eduvn.cloudfolder.databinding.FragmentProfileBinding
import necom.eduvn.cloudfolder.databinding.ItemSettingRowBinding
import necom.eduvn.cloudfolder.ui.common.Motion
import necom.eduvn.cloudfolder.ui.common.appChrome
import necom.eduvn.cloudfolder.util.FormatUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Tab Tôi. Thống kê / Thùng rác mở trang riêng; Giao diện chọn Sáng / Tối / Theo hệ thống;
// Đăng xuất hỏi xác nhận rồi về màn hình đăng nhập.
@AndroidEntryPoint
class ProfileFragment : Fragment() {

    private var _binding: FragmentProfileBinding? = null
    private val binding get() = _binding!!
    private val viewModel: ProfileViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.fadeThrough(this)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentProfileBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupRow(binding.rowSecurity, R.drawable.ic_lock, "Trung tâm bảo mật") {
            findNavController().navigate(R.id.securityCenter)
        }
        binding.rowSecurity.tvSubtitle.text = "Xác thực, phiên đăng nhập và Vault"
        setupRow(binding.rowStats, R.drawable.ic_pie_chart, "Thống kê") {
            findNavController().navigate(R.id.action_global_statistics)
        }
        setupRow(binding.rowTrash, R.drawable.ic_delete, "Thùng rác") {
            findNavController().navigate(R.id.action_global_trash)
        }
        setupRow(binding.rowTheme, R.drawable.ic_dark_mode, "Giao diện") { chooseTheme() }
        setupRow(binding.rowOffline, R.drawable.ic_cloud_off, "Dữ liệu ngoại tuyến", null)
        binding.rowOffline.imgChevron.visibility = View.GONE
        binding.rowLogout.setOnClickListener { confirmLogout() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect(::render)
            }
        }
    }

    private fun setupRow(row: ItemSettingRowBinding, icon: Int, title: String, onClick: (() -> Unit)?) {
        row.imgIcon.setImageResource(icon)
        row.tvTitle.text = title
        row.root.isClickable = onClick != null
        row.root.setOnClickListener(onClick?.let { action -> View.OnClickListener { action() } })
    }

    private fun render(state: ProfileUiState) {
        binding.tvAvatar.text = state.email.firstOrNull()?.uppercase() ?: "?"
        binding.tvEmail.text = state.email
        val quota = CloudRepository.STORAGE_QUOTA_BYTES
        val permille = (state.usedBytes * 1000 / quota).toInt()
        binding.progressStorage.setProgressCompat(if (state.usedBytes > 0) permille.coerceAtLeast(8) else 0, true)
        binding.tvStorage.text = "${FormatUtils.shortSize(state.usedBytes)} / ${FormatUtils.shortSize(quota)}"

        binding.rowStats.tvSubtitle.text = "${state.fileCount} tệp · ${state.folderCount} thư mục"
        binding.rowTrash.tvSubtitle.text = "${state.trashCount} mục"
        binding.rowTheme.tvSubtitle.text = state.themeMode.label
        binding.rowOffline.tvSubtitle.text = when {
            state.syncStatus?.isOffline == true -> "Đang offline — dùng bản lưu trên máy"
            state.syncStatus?.lastSyncedAt != null ->
                "Đã lưu trên máy · cập nhật lúc " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(state.syncStatus.lastSyncedAt))
            else -> "Tự lưu dữ liệu để xem khi mất mạng"
        }
    }

    private fun chooseTheme() {
        val modes = AppPrefs.ThemeMode.entries
        val current = modes.indexOf(viewModel.uiState.value.themeMode)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Giao diện")
            .setSingleChoiceItems(modes.map { it.label }.toTypedArray(), current) { dialog, which ->
                dialog.dismiss()
                viewModel.setThemeMode(modes[which])
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmLogout() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Đăng xuất?")
            .setMessage("Dữ liệu lưu trên máy sẽ được xóa. Tệp trên cloud vẫn giữ nguyên.")
            .setPositiveButton("Đăng xuất") { _, _ ->
                viewModel.logout()
                binding.rowLogout.isEnabled = false
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

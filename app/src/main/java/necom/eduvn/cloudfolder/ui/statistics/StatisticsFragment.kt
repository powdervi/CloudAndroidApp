package necom.eduvn.cloudfolder.ui.statistics

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.github.mikephil.charting.animation.Easing
import com.github.mikephil.charting.data.PieData
import com.github.mikephil.charting.data.PieDataSet
import com.github.mikephil.charting.data.PieEntry
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.databinding.FragmentStatisticsBinding
import necom.eduvn.cloudfolder.ui.common.Motion
import necom.eduvn.cloudfolder.ui.common.showSnackbar
import necom.eduvn.cloudfolder.util.FormatUtils

// Thống kê dung lượng: số lớn ở trên, biểu đồ tròn (MPAndroidChart, có lỗ giữa) theo số tệp mỗi loại,
// chú giải là danh sách riêng bên dưới (tắt legend của thư viện).
@AndroidEntryPoint
class StatisticsFragment : Fragment() {

    private var _binding: FragmentStatisticsBinding? = null
    private val binding get() = _binding!!
    private val viewModel: StatisticsViewModel by viewModels()

    // Vẽ biểu đồ một lần cho mỗi bộ số liệu, tránh chạy lại animation khi view được dựng lại.
    private var renderedStatistics: Statistics? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.sharedAxisX(this)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentStatisticsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        renderedStatistics = null
        binding.btnBack.setOnClickListener { findNavController().popBackStack() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.uiState.collect(::render) }
                launch { viewModel.errors.collect { showSnackbar(it.asString(requireContext())) } }
            }
        }
    }

    private fun render(state: StatisticsUiState) {
        binding.progressBar.isVisible = state.isLoading
        val stats = state.statistics ?: return
        if (stats == renderedStatistics) return
        renderedStatistics = stats

        val quota = FirebaseRepository.STORAGE_QUOTA_BYTES
        binding.tvTotalSize.text = FormatUtils.shortSize(stats.totalSizeBytes)
        binding.tvQuota.text = "đã dùng trên ${FormatUtils.shortSize(quota)}"
        val permille = (stats.totalSizeBytes * 1000 / quota).toInt()
        binding.progressStorage.setProgressCompat(if (stats.totalSizeBytes > 0) permille.coerceAtLeast(8) else 0, true)
        binding.tvTotalFiles.text = stats.fileCount.toString()
        binding.tvTotalFolders.text = stats.folderCount.toString()
        setupPieChart(stats)
        displayLegend(stats.byType)
    }

    // Màu theo loại tệp (cùng bảng màu với ô loại tệp trong danh sách).
    private fun colorFor(type: String): Int = ContextCompat.getColor(
        requireContext(),
        when (type) {
            "Hình ảnh" -> R.color.type_image
            "Video" -> R.color.type_video
            "PDF" -> R.color.type_pdf
            "Tài liệu" -> R.color.type_doc
            "Văn bản" -> R.color.type_text
            "Nén" -> R.color.type_archive
            else -> R.color.type_other
        }
    )

    // Biểu đồ tròn theo số tệp mỗi loại; giữa vòng ghi tổng số tệp.
    private fun setupPieChart(stats: Statistics) {
        val withFiles = stats.byType.filter { it.fileCount > 0 }
        if (withFiles.isEmpty()) {
            binding.pieChart.isVisible = false
            binding.tvNoData.isVisible = true
            return
        }
        binding.pieChart.isVisible = true
        binding.tvNoData.isVisible = false

        val dataSet = PieDataSet(withFiles.map { PieEntry(it.fileCount.toFloat(), it.type) }, "").apply {
            colors = withFiles.map { colorFor(it.type) }
            setDrawValues(false)
            sliceSpace = 2f
            selectionShift = 6f
        }
        val text = ContextCompat.getColor(requireContext(), R.color.cf_text)
        val text2 = ContextCompat.getColor(requireContext(), R.color.cf_text2)
        binding.pieChart.apply {
            data = PieData(dataSet)
            description.isEnabled = false
            legend.isEnabled = false
            setDrawEntryLabels(false)
            isDrawHoleEnabled = true
            holeRadius = 62f
            transparentCircleRadius = 0f
            setHoleColor(Color.TRANSPARENT)
            setCenterTextTypeface(ResourcesCompat.getFont(requireContext(), R.font.source_serif_semibold))
            centerText = SpannableString("${stats.fileCount}\ntệp").apply {
                val split = indexOf('\n')
                setSpan(RelativeSizeSpan(1.7f), 0, split, 0)
                setSpan(ForegroundColorSpan(text), 0, split, 0)
                setSpan(ForegroundColorSpan(text2), split, length, 0)
            }
            setCenterTextSize(14f)
            isRotationEnabled = false
            animateY(800, Easing.EaseInOutCubic)
            invalidate()
        }
    }

    private fun displayLegend(byType: List<TypeStat>) {
        val container = binding.statsContainer
        container.removeAllViews()
        byType.filter { it.fileCount > 0 }.forEach { stat ->
            val row = LayoutInflater.from(requireContext()).inflate(R.layout.item_stat_detail, container, false)
            row.findViewById<View>(R.id.viewDot).backgroundTintList = ColorStateList.valueOf(colorFor(stat.type))
            row.findViewById<TextView>(R.id.tvType).text = stat.type
            row.findViewById<TextView>(R.id.tvCount).text = "${stat.fileCount} tệp · ${FormatUtils.shortSize(stat.sizeBytes)}"
            container.addView(row)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

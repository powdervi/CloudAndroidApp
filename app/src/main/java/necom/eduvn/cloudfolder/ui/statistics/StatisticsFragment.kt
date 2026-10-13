package necom.eduvn.cloudfolder.ui.statistics

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.github.mikephil.charting.data.PieData
import com.github.mikephil.charting.data.PieDataSet
import com.github.mikephil.charting.data.PieEntry
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.databinding.FragmentStatisticsBinding
import necom.eduvn.cloudfolder.util.FormatUtils
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.ui.common.Motion
import android.content.res.ColorStateList
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import com.github.mikephil.charting.animation.Easing
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator

@AndroidEntryPoint
class StatisticsFragment : Fragment() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.sharedAxisX(this)
    }

    private var _binding: FragmentStatisticsBinding? = null
    private val binding get() = _binding!!
    private val viewModel: StatisticsViewModel by viewModels()

    // Vẽ biểu đồ một lần cho mỗi bộ số liệu, tránh chạy lại animation khi view được dựng lại.
    private var renderedStatistics: Statistics? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentStatisticsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        renderedStatistics = null
        binding.btnBack.setOnClickListener {
            findNavController().popBackStack()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.uiState.collect(::render) }
                launch {
                    viewModel.errors.collect {
                        Toast.makeText(requireContext(), it.asString(requireContext()), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun render(state: StatisticsUiState) {
        binding.progressBar.visibility = if (state.isLoading) View.VISIBLE else View.GONE
        val stats = state.statistics ?: return
        if (stats == renderedStatistics) return
        renderedStatistics = stats

        binding.tvTotalSize.text = FormatUtils.readableSize(stats.totalSizeBytes)
        binding.tvTotalFiles.text = stats.fileCount.toString()
        binding.tvTotalFolders.text = stats.folderCount.toString()
        setupPieChart(stats)
        displayDetailedStats(stats.byType, stats.totalSizeBytes)
    }

    // Màu cố định cho từng loại file, dùng chung cho lát biểu đồ và chấm màu ở danh sách chi tiết.
    private fun colorFor(type: String): Int = ContextCompat.getColor(
        requireContext(),
        when (type) {
            "Hình ảnh" -> R.color.chart_1
            "Video" -> R.color.chart_2
            "PDF" -> R.color.chart_3
            "Tài liệu" -> R.color.chart_4
            "Nén" -> R.color.chart_5
            "Văn bản" -> R.color.chart_6
            else -> R.color.chart_7
        }
    )

    // Biểu đồ donut: lỗ giữa hiện tổng dung lượng, không vẽ nhãn trên lát (đã có danh sách chi tiết bên dưới).
    private fun setupPieChart(stats: Statistics) {
        if (stats.totalSizeBytes == 0L) {
            binding.pieChart.visibility = View.GONE
            binding.tvNoData.visibility = View.VISIBLE
            return
        }
        binding.pieChart.visibility = View.VISIBLE
        binding.tvNoData.visibility = View.GONE

        val entries = stats.byType.map { PieEntry(it.sizeBytes.toFloat() / stats.totalSizeBytes * 100f, it.type) }
        val dataSet = PieDataSet(entries, "").apply {
            colors = stats.byType.map { colorFor(it.type) }
            setDrawValues(false)
            sliceSpace = 3f
            selectionShift = 6f
        }
        val onSurface = MaterialColors.getColor(binding.pieChart, com.google.android.material.R.attr.colorOnSurface)
        val onSurfaceVariant = MaterialColors.getColor(binding.pieChart, com.google.android.material.R.attr.colorOnSurfaceVariant)

        binding.pieChart.apply {
            data = PieData(dataSet)
            description.isEnabled = false
            legend.isEnabled = false
            setDrawEntryLabels(false)
            setUsePercentValues(true)
            isDrawHoleEnabled = true
            holeRadius = 70f
            transparentCircleRadius = 0f
            setHoleColor(Color.TRANSPARENT)
            setCenterTextTypeface(ResourcesCompat.getFont(requireContext(), R.font.be_vietnam_pro_semibold))
            centerText = SpannableString("${FormatUtils.readableSize(stats.totalSizeBytes)}\nđã sử dụng").apply {
                val split = indexOf('\n')
                setSpan(RelativeSizeSpan(1.5f), 0, split, 0)
                setSpan(ForegroundColorSpan(onSurface), 0, split, 0)
                setSpan(ForegroundColorSpan(onSurfaceVariant), split, length, 0)
            }
            setCenterTextSize(13f)
            animateY(900, Easing.EaseInOutCubic)
            invalidate()
        }
    }

    private fun displayDetailedStats(byType: List<TypeStat>, totalSizeBytes: Long) {
        val statsContainer = binding.statsContainer
        statsContainer.removeAllViews()

        byType.forEach { stat ->
            val statView = LayoutInflater.from(requireContext())
                .inflate(R.layout.item_stat_detail, statsContainer, false)
            val color = colorFor(stat.type)
            statView.findViewById<View>(R.id.viewDot).backgroundTintList = ColorStateList.valueOf(color)
            statView.findViewById<TextView>(R.id.tvType).text = stat.type
            statView.findViewById<TextView>(R.id.tvSize).text = FormatUtils.readableSize(stat.sizeBytes)
            statView.findViewById<TextView>(R.id.tvCount).text = "${stat.fileCount} file"
            statView.findViewById<LinearProgressIndicator>(R.id.progressShare).apply {
                setIndicatorColor(color)
                trackColor = ColorUtils.setAlphaComponent(color, 0x33)
                val share = if (totalSizeBytes > 0) (stat.sizeBytes * 1000 / totalSizeBytes).toInt() else 0
                setProgressCompat(share.coerceAtLeast(10), true)
            }
            statsContainer.addView(statView)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

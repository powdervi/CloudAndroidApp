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
import com.github.mikephil.charting.components.Legend
import com.github.mikephil.charting.data.PieData
import com.github.mikephil.charting.data.PieDataSet
import com.github.mikephil.charting.data.PieEntry
import com.github.mikephil.charting.formatter.PercentFormatter
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.databinding.FragmentStatisticsBinding
import necom.eduvn.cloudfolder.util.FormatUtils
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class StatisticsFragment : Fragment() {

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
        displayDetailedStats(stats.byType)
    }

    private fun setupPieChart(stats: Statistics) {
        if (stats.totalSizeBytes == 0L) {
            binding.pieChart.visibility = View.GONE
            binding.tvNoData.visibility = View.VISIBLE
            return
        }

        binding.pieChart.visibility = View.VISIBLE
        binding.tvNoData.visibility = View.GONE

        val colorMap = mapOf(
            "Hình ảnh" to Color.parseColor("#FF6B6B"),
            "Video" to Color.parseColor("#4ECDC4"),
            "PDF" to Color.parseColor("#45B7D1"),
            "Tài liệu" to Color.parseColor("#FFA07A"),
            "Nén" to Color.parseColor("#98D8C8"),
            "Văn bản" to Color.parseColor("#F7DC6F"),
            "Khác" to Color.parseColor("#BB8FCE")
        )

        val entries = stats.byType.map { PieEntry(it.sizeBytes.toFloat() / stats.totalSizeBytes * 100f, it.type) }
        val dataSet = PieDataSet(entries, "")
        dataSet.colors = stats.byType.map { colorMap[it.type] ?: Color.GRAY }
        dataSet.valueTextSize = 12f
        dataSet.valueTextColor = Color.WHITE

        val pieData = PieData(dataSet)
        pieData.setValueFormatter(PercentFormatter(binding.pieChart))

        binding.pieChart.data = pieData
        binding.pieChart.description.isEnabled = false
        binding.pieChart.setEntryLabelTextSize(12f)
        binding.pieChart.setEntryLabelColor(Color.BLACK)
        binding.pieChart.legend.isEnabled = true
        binding.pieChart.legend.orientation = Legend.LegendOrientation.VERTICAL
        binding.pieChart.legend.verticalAlignment = Legend.LegendVerticalAlignment.BOTTOM
        binding.pieChart.legend.horizontalAlignment = Legend.LegendHorizontalAlignment.CENTER
        binding.pieChart.legend.textSize = 12f
        binding.pieChart.setUsePercentValues(true)
        binding.pieChart.animateY(1000)
        binding.pieChart.invalidate()
    }

    private fun displayDetailedStats(byType: List<TypeStat>) {
        val statsContainer = binding.statsContainer
        statsContainer.removeAllViews()

        byType.forEach { stat ->
            val statView = LayoutInflater.from(requireContext())
                .inflate(R.layout.item_stat_detail, statsContainer, false)
            statView.findViewById<TextView>(R.id.tvType).text = stat.type
            statView.findViewById<TextView>(R.id.tvSize).text = FormatUtils.readableSize(stat.sizeBytes)
            statView.findViewById<TextView>(R.id.tvCount).text = "${stat.fileCount} file(s)"
            statsContainer.addView(statView)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

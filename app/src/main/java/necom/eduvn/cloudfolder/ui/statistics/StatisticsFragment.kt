package necom.eduvn.cloudfolder.ui.statistics

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.github.mikephil.charting.charts.PieChart
import com.github.mikephil.charting.components.Legend
import com.github.mikephil.charting.data.PieData
import com.github.mikephil.charting.data.PieDataSet
import com.github.mikephil.charting.data.PieEntry
import com.github.mikephil.charting.formatter.PercentFormatter
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.databinding.FragmentStatisticsBinding
import necom.eduvn.cloudfolder.util.FormatUtils
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

@AndroidEntryPoint
class StatisticsFragment : Fragment() {

    private var _binding: FragmentStatisticsBinding? = null
    private val binding get() = _binding!!
    @Inject lateinit var repo: FirebaseRepository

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

        binding.btnBack.setOnClickListener {
            findNavController().popBackStack()
        }

        loadStatistics()
    }

    private fun loadStatistics() {
        binding.progressBar.visibility = View.VISIBLE

        viewLifecycleOwner.lifecycleScope.launch {
            // Tải file và folder song song.
            val filesDeferred = async { repo.getAllFiles() }
            val folders = repo.getAllFolders()
            val files = filesDeferred.await()
            binding.progressBar.visibility = View.GONE

            // Báo lỗi thay vì hiện "0" dễ gây hiểu nhầm là tài khoản trống.
            val error = files.exceptionOrNull() ?: folders.exceptionOrNull()
            if (error != null) {
                Toast.makeText(requireContext(), error.localizedMessage ?: "Không tải được thống kê", Toast.LENGTH_LONG).show()
                return@launch
            }
            displayStatistics(files.getOrThrow(), folders.getOrThrow())
        }
    }

    private fun displayStatistics(files: List<CloudFile>, folders: List<Folder>) {
        // Calculate total size
        val totalSize = files.sumOf { it.sizeBytes }
        binding.tvTotalSize.text = FormatUtils.readableSize(totalSize)

        // Count files and folders
        binding.tvTotalFiles.text = files.size.toString()
        binding.tvTotalFolders.text = folders.size.toString()

        // Calculate size by file type
        val sizeByType = mutableMapOf<String, Long>()
        files.forEach { file ->
            val type = getFileTypeCategory(file.mimeType)
            sizeByType[type] = sizeByType.getOrDefault(type, 0L) + file.sizeBytes
        }

        // Setup pie chart
        setupPieChart(sizeByType, totalSize)

        // Display detailed statistics
        displayDetailedStats(sizeByType, files)
    }

    private fun getFileTypeCategory(mimeType: String): String {
        return when {
            mimeType.startsWith("image/") -> "Hình ảnh"
            mimeType.startsWith("video/") -> "Video"
            mimeType.contains("pdf") -> "PDF"
            mimeType.contains("word") || mimeType.contains("document") -> "Tài liệu"
            mimeType.contains("zip") || mimeType.contains("rar") -> "Nén"
            mimeType.startsWith("text/") -> "Văn bản"
            else -> "Khác"
        }
    }

    private fun setupPieChart(sizeByType: Map<String, Long>, totalSize: Long) {
        if (totalSize == 0L) {
            binding.pieChart.visibility = View.GONE
            binding.tvNoData.visibility = View.VISIBLE
            return
        }

        binding.pieChart.visibility = View.VISIBLE
        binding.tvNoData.visibility = View.GONE

        val entries = mutableListOf<PieEntry>()
        val colors = mutableListOf<Int>()

        val colorMap = mapOf(
            "Hình ảnh" to Color.parseColor("#FF6B6B"),
            "Video" to Color.parseColor("#4ECDC4"),
            "PDF" to Color.parseColor("#45B7D1"),
            "Tài liệu" to Color.parseColor("#FFA07A"),
            "Nén" to Color.parseColor("#98D8C8"),
            "Văn bản" to Color.parseColor("#F7DC6F"),
            "Khác" to Color.parseColor("#BB8FCE")
        )

        sizeByType.forEach { (type, size) ->
            val percentage = (size.toFloat() / totalSize.toFloat()) * 100f
            entries.add(PieEntry(percentage, type))
            colors.add(colorMap[type] ?: Color.GRAY)
        }

        val dataSet = PieDataSet(entries, "")
        dataSet.colors = colors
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

    private fun displayDetailedStats(sizeByType: Map<String, Long>, files: List<CloudFile>) {
        val statsContainer = binding.statsContainer
        statsContainer.removeAllViews()

        if (sizeByType.isEmpty()) {
            return
        }

        val sortedStats = sizeByType.toList().sortedByDescending { it.second }

        sortedStats.forEach { (type, size) ->
            val statView = LayoutInflater.from(requireContext())
                .inflate(R.layout.item_stat_detail, statsContainer, false)

            val tvType = statView.findViewById<TextView>(R.id.tvType)
            val tvSize = statView.findViewById<TextView>(R.id.tvSize)
            val tvCount = statView.findViewById<TextView>(R.id.tvCount)

            tvType.text = type
            tvSize.text = FormatUtils.readableSize(size)

            val count = files.count { getFileTypeCategory(it.mimeType) == type }
            tvCount.text = "$count file(s)"

            statsContainer.addView(statView)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}


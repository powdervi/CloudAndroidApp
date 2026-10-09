package necom.eduvn.cloudfolder.ui.statistics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.data.FirebaseRepository
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.ui.common.UiText
import javax.inject.Inject

data class TypeStat(val type: String, val sizeBytes: Long, val fileCount: Int)

data class Statistics(
    val totalSizeBytes: Long,
    val fileCount: Int,
    val folderCount: Int,
    // Theo từng loại file, sắp xếp dung lượng giảm dần.
    val byType: List<TypeStat>
)

data class StatisticsUiState(
    val isLoading: Boolean = true,
    val statistics: Statistics? = null
)

@HiltViewModel
class StatisticsViewModel @Inject constructor(
    private val repo: FirebaseRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(StatisticsUiState())
    val uiState: StateFlow<StatisticsUiState> = _uiState.asStateFlow()

    private val _errors = Channel<UiText>(Channel.BUFFERED)
    val errors: Flow<UiText> = _errors.receiveAsFlow()

    init {
        load()
    }

    private fun load() {
        viewModelScope.launch {
            // Tải file và folder song song.
            val filesDeferred = async { repo.getAllFiles() }
            val folders = repo.getAllFolders()
            val files = filesDeferred.await()

            val error = files.exceptionOrNull() ?: folders.exceptionOrNull()
            if (error != null) {
                _uiState.value = StatisticsUiState(isLoading = false)
                _errors.send(UiText.error(error, "Không tải được thống kê"))
                return@launch
            }
            _uiState.value = StatisticsUiState(
                isLoading = false,
                statistics = computeStatistics(files.getOrThrow(), folders.getOrThrow())
            )
        }
    }
}

internal fun computeStatistics(files: List<CloudFile>, folders: List<Folder>): Statistics {
    val byType = files.groupBy { fileTypeCategory(it.mimeType) }
        .map { (type, filesOfType) -> TypeStat(type, filesOfType.sumOf { it.sizeBytes }, filesOfType.size) }
        .sortedByDescending { it.sizeBytes }
    return Statistics(
        totalSizeBytes = files.sumOf { it.sizeBytes },
        fileCount = files.size,
        folderCount = folders.size,
        byType = byType
    )
}

internal fun fileTypeCategory(mimeType: String): String = when {
    mimeType.startsWith("image/") -> "Hình ảnh"
    mimeType.startsWith("video/") -> "Video"
    mimeType.contains("pdf") -> "PDF"
    mimeType.contains("word") || mimeType.contains("document") -> "Tài liệu"
    mimeType.contains("zip") || mimeType.contains("rar") -> "Nén"
    mimeType.startsWith("text/") -> "Văn bản"
    else -> "Khác"
}

package necom.eduvn.cloudfolder.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder

// Bản sao cục bộ (Room) của document trong collection "folders" trên Firestore.
@Entity(tableName = "folders", indices = [Index("ownerId", "parentFolderId")])
data class FolderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
    val ownerId: String,
    val parentFolderId: String,
    val isDeleted: Boolean,
    val deletedAt: Long,
    val sharedWith: List<String>
) {
    fun toModel() = Folder(
        id = id,
        name = name,
        createdAt = createdAt,
        ownerId = ownerId,
        parentFolderId = parentFolderId,
        isDeleted = isDeleted,
        deletedAt = deletedAt,
        sharedWith = sharedWith
    )

    companion object {
        fun from(folder: Folder) = FolderEntity(
            id = folder.id,
            name = folder.name,
            createdAt = folder.createdAt,
            ownerId = folder.ownerId,
            parentFolderId = folder.parentFolderId,
            isDeleted = folder.isDeleted,
            deletedAt = folder.deletedAt,
            sharedWith = folder.sharedWith
        )
    }
}

// Bản sao cục bộ (Room) của document trong collection "files" trên Firestore.
@Entity(tableName = "files", indices = [Index("ownerId", "folderId")])
data class FileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val downloadUrl: String,
    val storagePath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val createdAt: Long,
    val folderId: String,
    val ownerId: String,
    val isDeleted: Boolean,
    val deletedAt: Long,
    val extractedText: String,
    val summary: String,
    val imageDescription: String,
    val sharedWith: List<String>
) {
    fun toModel() = CloudFile(
        id = id,
        name = name,
        downloadUrl = downloadUrl,
        storagePath = storagePath,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        createdAt = createdAt,
        folderId = folderId,
        ownerId = ownerId,
        isDeleted = isDeleted,
        deletedAt = deletedAt,
        extractedText = extractedText,
        summary = summary,
        imageDescription = imageDescription,
        sharedWith = sharedWith
    )

    companion object {
        fun from(file: CloudFile) = FileEntity(
            id = file.id,
            name = file.name,
            downloadUrl = file.downloadUrl,
            storagePath = file.storagePath,
            mimeType = file.mimeType,
            sizeBytes = file.sizeBytes,
            createdAt = file.createdAt,
            folderId = file.folderId,
            ownerId = file.ownerId,
            isDeleted = file.isDeleted,
            deletedAt = file.deletedAt,
            extractedText = file.extractedText,
            summary = file.summary,
            imageDescription = file.imageDescription,
            sharedWith = file.sharedWith
        )
    }
}

// Thời điểm gần nhất dữ liệu của user được server xác nhận (không phải lấy từ cache).
@Entity(tableName = "sync_info")
data class SyncInfoEntity(
    @PrimaryKey val ownerId: String,
    val lastSyncedAt: Long
)

// Room không lưu trực tiếp List<String>: gộp thành một chuỗi, phân cách bằng ký tự không thể có trong uid.
class Converters {
    @TypeConverter
    fun fromList(values: List<String>): String = values.joinToString(SEPARATOR)

    @TypeConverter
    fun toList(value: String): List<String> = if (value.isEmpty()) emptyList() else value.split(SEPARATOR)

    private companion object {
        const val SEPARATOR = "\u001F"
    }
}

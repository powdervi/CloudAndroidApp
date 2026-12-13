package necom.eduvn.cloudfolder.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

// Cache cục bộ của dữ liệu trên backend: UI luôn đọc từ đây, CloudRepository giữ nó
// đồng bộ với server. Chỉ là bản sao nên khi đổi schema có thể xóa đi dựng lại
// (fallbackToDestructiveMigration ở DatabaseModule).
@Database(
    entities = [FolderEntity::class, FileEntity::class, SyncInfoEntity::class],
    // 4: chuyển từ Firebase sang backend REST, bỏ cache cũ của Firestore.
    version = 4,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class CloudFolderDatabase : RoomDatabase() {
    abstract fun dao(): CloudFolderDao
}

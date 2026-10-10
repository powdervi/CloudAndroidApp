package necom.eduvn.cloudfolder.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

// Cache cục bộ của dữ liệu Firestore: UI luôn đọc từ đây, FirebaseRepository giữ nó
// đồng bộ với server. Chỉ là bản sao nên khi đổi schema có thể xóa đi dựng lại
// (fallbackToDestructiveMigration ở DatabaseModule).
@Database(
    entities = [FolderEntity::class, FileEntity::class, SyncInfoEntity::class],
    version = 1,
    exportSchema = false
)
abstract class CloudFolderDatabase : RoomDatabase() {
    abstract fun dao(): CloudFolderDao
}

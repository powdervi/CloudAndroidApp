package necom.eduvn.cloudfolder.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface CloudFolderDao {

    // ============ Folder ============

    @Query(
        "SELECT * FROM folders WHERE ownerId = :ownerId AND parentFolderId = :parentFolderId " +
            "AND isDeleted = 0 ORDER BY createdAt DESC"
    )
    fun observeFolders(ownerId: String, parentFolderId: String): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders WHERE id = :id")
    suspend fun getFolder(id: String): FolderEntity?

    @Query("SELECT * FROM folders WHERE ownerId = :ownerId AND isDeleted = 0")
    suspend fun getAllFolders(ownerId: String): List<FolderEntity>

    @Query("SELECT * FROM folders WHERE ownerId = :ownerId AND isDeleted = 0")
    fun observeAllFolders(ownerId: String): Flow<List<FolderEntity>>

    // Mọi thư mục kể cả đã xóa (Thùng rác dùng để hiện vị trí cũ của từng mục).
    @Query("SELECT * FROM folders WHERE ownerId = :ownerId")
    fun observeEveryFolder(ownerId: String): Flow<List<FolderEntity>>

    // Chỉ các mục người dùng CHỦ ĐỘNG xóa (deletedAt > 0), không gồm con cháu bị kéo theo.
    @Query("SELECT * FROM folders WHERE ownerId = :ownerId AND isDeleted = 1 AND deletedAt > 0 ORDER BY deletedAt DESC")
    fun observeTrashedFolders(ownerId: String): Flow<List<FolderEntity>>

    // Đồng bộ kiểu "thay toàn bộ": GET /sync trả đầy đủ dữ liệu của user,
    // nên xóa bản cũ rồi ghi bản mới trong cùng một transaction (UI không thấy trạng thái nửa vời).
    @Transaction
    suspend fun replaceFolders(ownerId: String, folders: List<FolderEntity>) {
        deleteFolders(ownerId)
        insertFolders(folders)
    }

    @Query("DELETE FROM folders WHERE ownerId = :ownerId")
    suspend fun deleteFolders(ownerId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolders(folders: List<FolderEntity>)

    // ============ File ============

    @Query(
        "SELECT * FROM files WHERE ownerId = :ownerId AND folderId = :folderId " +
            "AND isDeleted = 0 ORDER BY createdAt DESC"
    )
    fun observeFiles(ownerId: String, folderId: String): Flow<List<FileEntity>>

    @Query("SELECT * FROM files WHERE id = :id")
    suspend fun getFile(id: String): FileEntity?

    @Query("SELECT * FROM files WHERE ownerId = :ownerId AND isDeleted = 0")
    suspend fun getAllFiles(ownerId: String): List<FileEntity>

    @Query("SELECT * FROM files WHERE ownerId = :ownerId AND isDeleted = 0 ORDER BY createdAt DESC")
    fun observeAllFiles(ownerId: String): Flow<List<FileEntity>>

    @Query("SELECT * FROM files WHERE ownerId = :ownerId AND isDeleted = 1 AND deletedAt > 0 ORDER BY deletedAt DESC")
    fun observeTrashedFiles(ownerId: String): Flow<List<FileEntity>>

    @Transaction
    suspend fun replaceFiles(ownerId: String, files: List<FileEntity>) {
        deleteFiles(ownerId)
        insertFiles(files)
    }

    @Query("DELETE FROM files WHERE ownerId = :ownerId")
    suspend fun deleteFiles(ownerId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFiles(files: List<FileEntity>)

    // ============ Đồng bộ toàn bộ từ GET /sync ============

    // Thư mục, tệp và thời điểm đồng bộ được thay trong cùng một transaction: UI không bao giờ
    // thấy trạng thái nửa vời (đã có thư mục mới nhưng chưa có tệp của nó).
    @Transaction
    suspend fun replaceAll(ownerId: String, folders: List<FolderEntity>, files: List<FileEntity>, syncedAt: Long) {
        deleteFolders(ownerId)
        insertFolders(folders)
        deleteFiles(ownerId)
        insertFiles(files)
        upsertSyncInfo(SyncInfoEntity(ownerId, syncedAt))
    }

    // ============ Trạng thái đồng bộ ============

    @Query("SELECT lastSyncedAt FROM sync_info WHERE ownerId = :ownerId")
    fun observeLastSyncedAt(ownerId: String): Flow<Long?>

    @Upsert
    suspend fun upsertSyncInfo(info: SyncInfoEntity)

    // ============ Đăng xuất ============

    @Transaction
    suspend fun clearAll() {
        deleteAllFolders()
        deleteAllFiles()
        deleteAllSyncInfo()
    }

    @Query("DELETE FROM folders")
    suspend fun deleteAllFolders()

    @Query("DELETE FROM files")
    suspend fun deleteAllFiles()

    @Query("DELETE FROM sync_info")
    suspend fun deleteAllSyncInfo()
}

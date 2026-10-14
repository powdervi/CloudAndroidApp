package necom.eduvn.cloudfolder.ui.browser

import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder

sealed class FileFolderItem {
    data class FolderItem(val folder: Folder) : FileFolderItem()
    data class FileItem(val file: CloudFile) : FileFolderItem()

    // Khóa duy nhất trong danh sách (dùng cho chế độ chọn nhiều). Folder và file nằm ở hai
    // collection khác nhau nên thêm tiền tố để id không thể trùng nhau.
    val key: String
        get() = when (this) {
            is FolderItem -> "folder:${folder.id}"
            is FileItem -> "file:${file.id}"
        }

    val name: String
        get() = when (this) {
            is FolderItem -> folder.name
            is FileItem -> file.name
        }
}

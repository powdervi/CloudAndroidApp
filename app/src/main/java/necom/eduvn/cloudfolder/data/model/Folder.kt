package necom.eduvn.cloudfolder.data.model

data class Folder(
    val id: String = "",
    val name: String = "",
    val createdAt: Long = 0L,
    val ownerId: String = "",
    val parentFolderId: String = "",
    // JSON của backend dùng đúng tên "isDeleted" (Gson đọc theo tên field).
    val isDeleted: Boolean = false,
    val deletedAt: Long = 0L,
    // uid những người được xem thư mục này (chia sẻ chỉ xem). Chia sẻ một thư mục thì cả
    // cây con có quyền xem; server tự tính trường này (chỉ đọc với app).
    val sharedWith: List<String> = emptyList()
)


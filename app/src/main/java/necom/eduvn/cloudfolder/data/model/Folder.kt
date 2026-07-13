package necom.eduvn.cloudfolder.data.model

import com.google.firebase.firestore.PropertyName

data class Folder(
    val id: String = "",
    val name: String = "",
    val createdAt: Long = 0L,
    val ownerId: String = "",
    val parentFolderId: String = "",
    // Kotlin sinh getter "isDeleted()" cho property này; nếu không ép tên field bằng
    // @PropertyName, Firestore sẽ tự suy ra field là "deleted" (bỏ tiền tố "is") khi
    // đọc/ghi, gây lệch với field "isDeleted" thực tế dùng trong các truy vấn/update.
    @get:PropertyName("isDeleted")
    val isDeleted: Boolean = false,
    val deletedAt: Long = 0L
)


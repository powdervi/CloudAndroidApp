package necom.eduvn.cloudfolder.data.model

// Một lượt chia sẻ "ownerId chia sẻ resourceId cho sharedWithUid" (chỉ xem). id là UUID do server cấp;
// chia sẻ lại cùng người thì server trả lại bản ghi cũ. Tên tài nguyên và email đi kèm để hiển thị ngay.
data class Share(
    val id: String = "",
    val resourceId: String = "",
    val resourceType: String = "",
    val resourceName: String = "",
    val ownerId: String = "",
    val ownerEmail: String = "",
    val sharedWithUid: String = "",
    val sharedWithEmail: String = "",
    val createdAt: Long = 0L
) {
    companion object {
        const val TYPE_FOLDER = "folder"
        const val TYPE_FILE = "file"

        fun idFor(resourceId: String, sharedWithUid: String) = "${resourceId}_$sharedWithUid"
    }
}

// Document trong collection "users": dùng để tìm uid từ email khi chia sẻ
// (Firebase Auth không cho app tra cứu người dùng khác theo email).
data class UserProfile(
    val uid: String = "",
    val email: String = "",
    val createdAt: Long = 0L
)

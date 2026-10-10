package necom.eduvn.cloudfolder.data.model

// Document trong collection "shares": "ownerId chia sẻ resourceId cho sharedWithUid" (chỉ xem).
// Id document = "<resourceId>_<sharedWithUid>" để chia sẻ lại cùng người không tạo bản ghi trùng.
// Tên tài nguyên và email được lưu kèm để màn hình "Được chia sẻ với tôi" hiển thị ngay.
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

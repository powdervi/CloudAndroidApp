package necom.eduvn.cloudfolder.data.model

data class CloudFile(
    val id: String = "",
    val name: String = "",
    val downloadUrl: String = "",
    val storagePath: String = "",
    val mimeType: String = "",
    val sizeBytes: Long = 0L,
    val createdAt: Long = 0L,
    val folderId: String = "",
    val ownerId: String = "",
    // JSON của backend dùng đúng tên "isDeleted" (Gson đọc theo tên field).
    val isDeleted : Boolean = false,
    val deletedAt: Long = 0L,
    // Chữ nhận diện được từ ảnh bằng OCR (ML Kit), rỗng nếu file không phải ảnh
    // hoặc không nhận diện được chữ nào. Dùng để tìm kiếm theo nội dung ảnh.
    val extractedText: String = "",
    // Bản tóm tắt do AI (Gemini) tạo từ extractedText, lưu cache để không phải gọi lại API.
    val summary: String = "",
    // Mô tả nội dung ảnh do Gemini Vision tạo tự động sau khi upload (rỗng nếu không phải ảnh
    // hoặc chưa mô tả được). Giúp tìm kiếm ảnh không có chữ, ví dụ "ảnh chụp bãi biển".
    val imageDescription: String = "",
    // uid những người được xem file này (xem Folder.sharedWith).
    val sharedWith: List<String> = emptyList()
)


package necom.eduvn.cloudfolder.data.remote

import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.data.model.UserProfile

// Body request/response của backend (xem API_CONTRACT.md). Folder, CloudFile, Share, UserProfile
// dùng lại data class trong data/model vì JSON của server có đúng các trường đó.

data class AuthReq(val email: String, val password: String)
data class RefreshReq(val refreshToken: String)
data class AuthRes(
    val accessToken: String,
    val refreshToken: String,
    val tokenType: String,
    val expiresIn: Long,
    val user: UserProfile
)

data class SyncRes(val folders: List<Folder>, val files: List<CloudFile>, val serverTime: Long)

data class CreateFolderReq(val name: String, val parentFolderId: String)
data class RenameReq(val name: String)
data class MoveReq(val folderIds: List<String>, val fileIds: List<String>, val newParentId: String)

data class ShareReq(val resourceId: String, val resourceType: String, val email: String)
data class ChildrenRes(val folders: List<Folder>, val files: List<CloudFile>)

data class RestoreReq(val withParents: Boolean)
data class RestoreRes(val mode: String, val restoredParentNames: List<String>?)

data class AiSearchReq(val query: String)
data class AiSearchRes(val keywords: List<String>?, val fileCategory: String?, val daysAgo: Int?)
data class SummaryRes(val summary: String)
data class DescribeRes(val imageDescription: String)

// Một lượt hội thoại đã qua. role: "user" (người hỏi) hoặc "model" (AI trả lời).
data class ChatTurn(val role: String, val text: String)
data class ChatReq(val question: String, val history: List<ChatTurn>)
data class ChatRes(val answer: String)

data class ErrorRes(val code: String?, val message: String?)

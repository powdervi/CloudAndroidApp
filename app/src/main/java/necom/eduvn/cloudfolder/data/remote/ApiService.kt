package necom.eduvn.cloudfolder.data.remote

import necom.eduvn.cloudfolder.data.SharedEntry
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.data.model.Share
import necom.eduvn.cloudfolder.data.model.UserProfile
import okhttp3.MultipartBody
import okhttp3.RequestBody
import retrofit2.http.*
import retrofit2.http.Header
import retrofit2.http.Multipart
import retrofit2.http.Part
import retrofit2.http.Path

// REST API của backend Spring Boot (base URL = BuildConfig.API_BASE_URL, đã gồm "/api/v1/").
// Bearer token do AuthInterceptor tự gắn; hết hạn thì TokenAuthenticator tự refresh rồi gửi lại.
interface ApiService {

    // ---- Auth ----
    @POST("auth/register")
    suspend fun register(@Body body: AuthReq): AuthRes

    @POST("auth/login")
    suspend fun login(@Body body: AuthReq): retrofit2.Response<com.google.gson.JsonObject>

    @POST("auth/login/mfa")
    suspend fun factor(@Body body: Map<String, String>): AuthRes

    @GET("security/mfa")
    suspend fun mfa(): MfaStatus
    @POST("security/mfa/setup")
    suspend fun enroll(@Body body: Map<String, String>): Enrollment
    @POST("security/mfa/confirm")
    suspend fun confirm(@Body body: Map<String, String>): Codes
    @POST("security/mfa/disable")
    suspend fun disable(@Body body: Map<String, String>)
    @POST("security/mfa/recovery-codes")
    suspend fun regenerate(@Body body: Map<String, String>): Codes

    @GET("security/sessions")
    suspend fun sessions(): List<ActiveSession>
    @DELETE("security/sessions/{id}")
    suspend fun revoke(@Path("id") id: String)
    @GET("security/audit")
    suspend fun audit(@Query("scope") scope: String, @Query("page") page: Int, @Query("size") size: Int = 30): AuditPage

    @GET("vault/status")
    suspend fun vault(): Device
    @POST("vault/setup")
    suspend fun bind(@Body device: Device): Device
    @GET("vault/files")
    suspend fun listVault(@Header("X-Vault-Device") device: String): List<VaultFile>
    @Multipart @POST("vault/files")
    suspend fun store(@Header("X-Vault-Device") device: String,
        @PartMap fields: Map<String, @JvmSuppressWildcards RequestBody>, @Part ciphertext: MultipartBody.Part): VaultFile
    @Streaming @GET("vault/files/{id}/download")
    suspend fun fetch(@Header("X-Vault-Device") device: String, @Path("id") id: String): okhttp3.ResponseBody
    @DELETE("vault/files/{id}")
    suspend fun remove(@Header("X-Vault-Device") device: String, @Path("id") id: String)

    @POST("auth/logout")
    fun logout(@Body body: RefreshReq): retrofit2.Call<Void>

    @GET("auth/me")
    suspend fun me(): UserProfile

    // ---- Đồng bộ ----
    @GET("sync")
    suspend fun sync(): SyncRes

    // ---- Thư mục / tệp ----
    @POST("folders")
    suspend fun createFolder(@Body body: CreateFolderReq): Folder

    @PATCH("folders/{id}/rename")
    suspend fun renameFolder(@Path("id") id: String, @Body body: RenameReq): Folder

    @Multipart
    @POST("files/upload")
    suspend fun upload(
        @Header("Idempotency-Key") idempotencyKey: String,
        @Part file: MultipartBody.Part,
        @Part("folderId") folderId: RequestBody,
        @Part("allowAiDescription") allowAiDescription: RequestBody,
        @Part("extractedText") extractedText: RequestBody
    ): CloudFile

    @GET("files/{id}")
    suspend fun getFile(@Path("id") id: String): CloudFile

    @PATCH("files/{id}/rename")
    suspend fun renameFile(@Path("id") id: String, @Body body: RenameReq): CloudFile

    @POST("resources/move")
    suspend fun move(@Body body: MoveReq)

    // ---- Chia sẻ ----
    @POST("shares")
    suspend fun share(@Body body: ShareReq): Share

    @GET("shares/resource/{resourceId}")
    suspend fun sharesOf(@Path("resourceId") resourceId: String): List<Share>

    @GET("shares/by-me")
    suspend fun sharesByMe(): List<Share>

    @GET("shares/with-me")
    suspend fun sharedWithMe(): List<SharedEntry>

    @GET("shares/folders/{folderId}/children")
    suspend fun sharedChildren(@Path("folderId") folderId: String): ChildrenRes

    @DELETE("shares/{shareId}")
    suspend fun unshare(@Path("shareId") shareId: String)

    // ---- Thùng rác (type = "file" | "folder") ----
    @POST("trash/{type}/{id}")
    suspend fun trash(@Path("type") type: String, @Path("id") id: String)

    @POST("trash/{type}/{id}/restore")
    suspend fun restore(@Path("type") type: String, @Path("id") id: String, @Body body: RestoreReq): RestoreRes

    @DELETE("trash/{type}/{id}")
    suspend fun deletePermanently(@Path("type") type: String, @Path("id") id: String)

    @DELETE("trash")
    suspend fun emptyTrash()

    // ---- AI (server tự đọc nội dung tệp và gọi Gemini) ----
    @Headers("X-AI-Consent: true")
    @POST("ai/search")
    suspend fun aiSearch(@Body body: AiSearchReq): AiSearchRes

    @Headers("X-AI-Consent: true")
    @POST("ai/files/{fileId}/summary")
    suspend fun summarize(@Path("fileId") fileId: String): SummaryRes

    @Headers("X-AI-Consent: true")
    @POST("ai/files/{fileId}/chat")
    suspend fun chat(@Path("fileId") fileId: String, @Body body: ChatReq): ChatRes
}

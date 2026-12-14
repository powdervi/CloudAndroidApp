package necom.eduvn.cloudfolder.data.remote

import com.google.gson.Gson
import necom.eduvn.cloudfolder.security.purgePreviews
import necom.eduvn.cloudfolder.security.trusted
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Route
import java.io.IOException

private fun Request.withToken(token: String): Request =
    newBuilder().header("Authorization", "Bearer $token").build()

// Các endpoint xác thực không cần (và không được gửi kèm) access token.
private fun Request.isAuthEndpoint(): Boolean =
    url.encodedPath.removePrefix(ApiConfig.baseUrl.encodedPath).startsWith("auth/") &&
        !url.encodedPath.endsWith("/auth/me")

// Gắn "Authorization: Bearer <access token>" cho mọi request tới backend đã cấu hình
// (kể cả tải file/ảnh preview qua Coil). Request tới host khác không bao giờ nhận token.
internal class Origin(val sid: String)

class AuthInterceptor(private val sessions: SessionStore, private val context: android.content.Context) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!context.trusted() || !ApiConfig.isBackend(request.url)) throw IOException("Untrusted")
        val session = sessions.current()
        val expected = request.tag(Origin::class.java)
        if (!request.isAuthEndpoint() && (session == null || expected != null && expected.sid != session.sessionId))
            throw IOException("Session changed")
        if (session == null || request.header("Authorization") != null ||
            !ApiConfig.isBackend(request.url) || request.isAuthEndpoint()
        ) {
            return chain.proceed(request)
        }
        val response = chain.proceed(request.withToken(session.accessToken).newBuilder()
            .tag(Origin::class.java, Origin(session.sessionId)).build())
        if (response.code == 403 || response.code == 404) context.purgePreviews(true)
        if (session.sessionId != sessions.current()?.sessionId) {
            response.close()
            throw IOException("Session changed")
        }
        return response
    }
}

// Server trả 401 -> refresh access token một lần rồi gửi lại request.
// Refresh token xoay vòng và chỉ dùng được một lần, nên các request bị 401 cùng lúc phải xếp hàng
// (synchronized): request đến sau thấy token đã được làm mới thì dùng luôn token mới, không refresh lần nữa.
// Chỉ xóa phiên khi server từ chối refresh token (401/400); lỗi mạng thì giữ phiên, không đăng xuất.
class TokenAuthenticator(
    private val sessions: SessionStore,
    private val refreshClient: OkHttpClient
) : Authenticator {

    private val gson = Gson()
    private val lock = sessions.rotation

    override fun authenticate(route: Route?, response: Response): Request? {
        val request = response.request
        if (!ApiConfig.isBackend(request.url) || request.isAuthEndpoint()) return null
        val sentToken = request.header("Authorization")?.removePrefix("Bearer ") ?: return null
        // Đã thử lại một lần với token mới mà vẫn 401: dừng.
        if (response.priorResponse != null) return null

        synchronized(lock) {
            val current = sessions.current() ?: return null
            if (request.tag(Origin::class.java)?.sid != current.sessionId) return null
            if (current.accessToken != sentToken) return request.withToken(current.accessToken)

            if (sessions.pending() || !sessions.markPending()) {
                sessions.ambiguous()
                return null
            }
            val refreshed = try {
                refresh(current.refreshToken)
            } catch (_: Exception) {
                sessions.ambiguous()
                return null
            }
            return when (refreshed) {
                is RefreshOutcome.Success -> {
                    if (refreshed.res.sessionId != current.sessionId || refreshed.res.user.uid != current.uid) return null
                    val updated = sessions.updateTokens(current.refreshToken, refreshed.res.accessToken, refreshed.res.refreshToken)
                    updated?.let { request.withToken(it.accessToken) }
                }
                RefreshOutcome.Rejected -> {
                    sessions.expire(current.refreshToken)
                    null
                }
                RefreshOutcome.Failed -> { sessions.ambiguous(); null }
            }
        }
    }

    private sealed interface RefreshOutcome {
        data class Success(val res: AuthRes) : RefreshOutcome
        data object Rejected : RefreshOutcome
        data object Failed : RefreshOutcome
    }

    private fun refresh(refreshToken: String): RefreshOutcome {
        val body = gson.toJson(RefreshReq(refreshToken)).toRequestBody("application/json".toMediaType())
        val call = refreshClient.newCall(
            Request.Builder().url(ApiConfig.baseUrl.resolve("auth/refresh")!!).post(body).build()
        )
        call.execute().use { res ->
            return when {
                res.isSuccessful -> RefreshOutcome.Success(gson.fromJson(res.body!!.charStream(), AuthRes::class.java))
                res.code == 401 -> RefreshOutcome.Rejected
                else -> RefreshOutcome.Failed
            }
        }
    }
}

package necom.eduvn.cloudfolder.data.remote

import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import necom.eduvn.cloudfolder.BuildConfig
import necom.eduvn.cloudfolder.data.RepositoryException
import necom.eduvn.cloudfolder.data.model.CloudFile
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody
import retrofit2.HttpException
import java.io.IOException
import java.net.SocketTimeoutException

// Địa chỉ backend. Chỉ request tới đúng host:port này mới được gắn JWT.
object ApiConfig {
    val baseUrl: HttpUrl = BuildConfig.API_BASE_URL.toHttpUrl()

    fun isBackend(url: HttpUrl): Boolean =
        url.scheme == baseUrl.scheme && url.host == baseUrl.host && url.port == baseUrl.port

    // downloadUrl của server là đường dẫn tương đối "/api/v1/files/{id}/download": ghép với origin
    // của backend (resolve thay cả path, nên không bị lặp "/api/v1"). URL tuyệt đối giữ nguyên.
    fun absolute(url: String): String =
        if (url.isEmpty()) url else baseUrl.resolve(url)?.toString() ?: url
}

fun CloudFile.withAbsoluteUrl(): CloudFile = copy(downloadUrl = ApiConfig.absolute(downloadUrl))

// Lỗi server trả về dạng {code, message}; message là tiếng Việt, hiển thị thẳng cho người dùng.
class ApiException(val status: Int, val code: String, message: String) : RepositoryException(message)

// Không tới được server (mất mạng, server tắt, quá thời gian chờ). Lỗi tạm thời: có thể thử lại.
class NetworkException(message: String, cause: Throwable) : RepositoryException(message, cause)

private val errorGson = Gson()

fun errorFromBody(status: Int, body: ResponseBody?): ApiException {
    val parsed = try {
        body?.string()?.let { errorGson.fromJson(it, ErrorRes::class.java) }
    } catch (_: Exception) {
        null
    }
    return ApiException(
        status = status,
        code = parsed?.code ?: "HTTP_$status",
        message = parsed?.message?.takeIf { it.isNotBlank() } ?: "Máy chủ báo lỗi ($status)."
    )
}

// Đổi lỗi của Retrofit/OkHttp thành lỗi có thông báo tiếng Việt.
fun Throwable.toAppError(): Throwable = when (this) {
    is RepositoryException -> this
    is HttpException -> errorFromBody(code(), response()?.errorBody())
    is SocketTimeoutException -> NetworkException("Máy chủ phản hồi quá lâu. Vui lòng thử lại.", this)
    is IOException -> NetworkException("Không kết nối được máy chủ. Kiểm tra mạng rồi thử lại.", this)
    else -> this
}

// Giống runCatching nhưng không nuốt CancellationException và đổi lỗi mạng/HTTP sang lỗi dễ hiểu.
suspend inline fun <T> apiResult(crossinline block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e.toAppError())
    }

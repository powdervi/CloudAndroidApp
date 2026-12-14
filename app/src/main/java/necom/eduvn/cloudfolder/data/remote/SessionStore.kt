package necom.eduvn.cloudfolder.data.remote

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

data class Session(
    val sessionId: String,
    val uid: String,
    val email: String,
    val accessToken: String,
    val refreshToken: String
)

// Phiên đăng nhập (access + refresh token). Lưu trong SharedPreferences dưới dạng đã mã hóa
// AES-256-GCM bằng khóa nằm trong Android Keystore (khóa không rời khỏi Keystore, không đọc ra được).
// Giải mã lỗi (ví dụ khóa bị xóa) thì coi như chưa đăng nhập.
@Singleton
class SessionStore @Inject constructor(@ApplicationContext context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val gson = Gson()
    private val _session = MutableStateFlow(load())
    val session: StateFlow<Session?> = _session.asStateFlow()

    // true khi phiên bị server thu hồi (refresh token bị từ chối); đăng nhập lại thì về false.
    private val _expired = MutableStateFlow(false)
    val expired: StateFlow<Boolean> = _expired.asStateFlow()

    val rotation = Any()
    @Synchronized
    fun forgetPersisted() { prefs.edit().remove(KEY_SESSION).commit() }
    private val _needsLogin = MutableStateFlow(pending())
    val needsLogin = _needsLogin.asStateFlow()
    fun ambiguous() { _needsLogin.value = true }

    fun pending() = prefs.getBoolean("refreshPending", false)
    fun markPending() = prefs.edit().putBoolean("refreshPending", true).commit()

    fun current(): Session? = _session.value

    fun currentUid(): String? = _session.value?.uid

    @Synchronized
    fun save(session: Session) {
        _needsLogin.value = false
        _expired.value = false
        prefs.edit().putString(KEY_SESSION, encrypt(gson.toJson(session))).remove("refreshPending").commit()
        _session.value = session
    }

    // Refresh token xoay vòng: chỉ cập nhật nếu vẫn là phiên đã dùng để refresh (người dùng chưa đăng xuất/đổi tài khoản).
    @Synchronized
    fun updateTokens(oldRefreshToken: String, accessToken: String, refreshToken: String): Session? {
        val current = _session.value ?: return null
        if (current.refreshToken != oldRefreshToken) return null
        val updated = current.copy(accessToken = accessToken, refreshToken = refreshToken)
        save(updated)
        return updated
    }

    // Server từ chối refresh token: chỉ xóa nếu đó vẫn là phiên hiện tại.
    @Synchronized
    fun expire(rejectedRefreshToken: String) {
        if (_session.value?.refreshToken == rejectedRefreshToken) {
            clear()
            _expired.value = true
        }
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY_SESSION).remove("refreshPending").commit()
        _needsLogin.value = false
        _session.value = null
    }

    private fun load(): Session? = try {
        prefs.getString(KEY_SESSION, null)?.let { gson.fromJson(decrypt(it), Session::class.java).takeIf { !it.sessionId.isNullOrBlank() } }
    } catch (_: Exception) {
        prefs.edit().remove(KEY_SESSION).apply()
        null
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_SIZE))
        }
        return String(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE), Charsets.UTF_8)
    }

    private companion object {
        const val PREFS = "session"
        const val KEY_SESSION = "session"
        const val KEY_ALIAS = "cloudfolder_session_key"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}

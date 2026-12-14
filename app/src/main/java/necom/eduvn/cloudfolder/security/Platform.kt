package necom.eduvn.cloudfolder.security

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.widget.Toast
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.*
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import necom.eduvn.cloudfolder.BuildConfig
import java.io.File
import java.security.MessageDigest
import javax.crypto.Cipher

fun Context.securityPrefs() = getSharedPreferences("local_security", Context.MODE_PRIVATE)

@Suppress("DEPRECATION")
fun Context.trusted(warn: Boolean = false): Boolean {
    val valid = runCatching {
        val signatures = if (Build.VERSION.SDK_INT >= 28) {
            packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo!!.apkContentsSigners
        } else packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures!!
        val hash = MessageDigest.getInstance("SHA-256").digest(signatures.single().toByteArray())
            .joinToString("") { "%02x".format(it) }
        hash in BuildConfig.CERT_SHA256.lowercase().split(',')
    }.getOrDefault(false)
    val debug = Debug.isDebuggerConnected() || Debug.waitingForDebugger() ||
        applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    val rooted = Build.TAGS?.contains("test-keys") == true ||
        listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/data/adb/magisk").any { File(it).exists() }
    val signals = listOfNotNull(if (debug) "debug" else null, if (rooted) "root" else null,
        if (!valid) "chữ ký không hợp lệ" else null)
    if (signals.isNotEmpty() && warn) {
        val text = "Cảnh báo thiết bị: " + signals.joinToString()
        securityPrefs().edit().putString("warning", "${java.util.Date()} · $text").apply()
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }
    return BuildConfig.DEBUG || (valid && !debug)
}

fun FragmentActivity.authenticate(title: String, operation: Cipher? = null,
                                  success: (Cipher?) -> Unit) {
    val methods = if (operation != null || Build.VERSION.SDK_INT in 28..29) BIOMETRIC_STRONG
        else BIOMETRIC_STRONG or DEVICE_CREDENTIAL
    if (BiometricManager.from(this).canAuthenticate(methods) != BiometricManager.BIOMETRIC_SUCCESS) {
        Toast.makeText(this, "Cần đăng ký sinh trắc học mạnh trên thiết bị hỗ trợ.", Toast.LENGTH_LONG).show()
        return
    }
    val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                if (isFinishing || isDestroyed || !trusted()) return
                val cipher = result.cryptoObject?.cipher
                if (operation == null || cipher === operation) success(cipher)
            }
        })
    val info = BiometricPrompt.PromptInfo.Builder().setTitle(title).setAllowedAuthenticators(methods)
    if (methods == BIOMETRIC_STRONG) info.setNegativeButtonText("Hủy")
    if (operation == null) prompt.authenticate(info.build())
    else prompt.authenticate(info.build(), BiometricPrompt.CryptoObject(operation))
}

fun Context.purgePreviews(all: Boolean) {
    val dir = File(cacheDir, "open")
    dir.listFiles()?.forEach { folder ->
        folder.listFiles()?.forEach {
            if (all || System.currentTimeMillis() - it.lastModified() >= 600_000) {
                runCatching {
                    val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.provider", it)
                    revokeUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                it.delete()
            }
        }
        folder.delete()
    }
}

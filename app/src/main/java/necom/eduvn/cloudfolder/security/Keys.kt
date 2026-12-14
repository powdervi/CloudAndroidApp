package necom.eduvn.cloudfolder.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties.*
import android.util.AtomicFile
import necom.eduvn.cloudfolder.data.remote.VaultCrypto
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private fun key(alias: String, create: Boolean, biometric: Boolean): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    if (store.containsAlias(alias)) return store.getKey(alias, null) as SecretKey
    check(create)
    val spec = KeyGenParameterSpec.Builder(alias, PURPOSE_ENCRYPT or PURPOSE_DECRYPT)
        .setBlockModes(BLOCK_MODE_GCM).setEncryptionPaddings(ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
    if (biometric) {
        spec.setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= 30) spec.setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)
        else @Suppress("DEPRECATION") spec.setUserAuthenticationValidityDurationSeconds(-1)
    }
    return KeyGenerator.getInstance(KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(spec.build())
        generateKey()
    }
}

private fun cipher(key: SecretKey, blob: ByteArray?) = Cipher.getInstance("AES/GCM/NoPadding").apply {
    if (blob == null) init(Cipher.ENCRYPT_MODE, key)
    else {
        require(blob.size == 60)
        init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 0, 12))
    }
    require(iv.size == 12)
}

private fun AtomicFile.save(bytes: ByteArray) {
    val stream = startWrite()
    try {
        stream.write(bytes)
        finishWrite(stream)
        check(readFully().contentEquals(bytes))
    } catch (e: Exception) {
        failWrite(stream)
        throw e
    }
}

class VaultKey(context: Context, private val uid: String, remote: String?) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "vault-${UUID.fromString(uid)}"))
    private val stored = if (file.baseFile.exists()) file.readFully().also { require(it.size == 96) } else null
    val device = stored?.let { String(it, 0, 36, Charsets.US_ASCII) } ?: UUID.randomUUID().toString()
    init {
        require(remote == null || (stored != null && remote == device))
    }
    val operation = cipher(key("cf.vault.$uid", stored == null, true), stored?.copyOfRange(36, 96))

    fun finish(authorized: Cipher): ByteArray {
        check(authorized === operation)
        authorized.updateAAD("CFV1|$uid|master".toByteArray())
        if (stored != null) return authorized.doFinal(stored, 48, 48)
        val master = VaultCrypto.random(32)
        try {
            check(!file.baseFile.exists())
            file.save(device.toByteArray() + authorized.iv + authorized.doFinal(master))
            return master
        } catch (e: Exception) {
            master.fill(0)
            throw e
        }
    }
}

fun cacheKey(context: Context): ByteArray {
    System.loadLibrary("sqlcipher")
    val alias = "cf.room.v2"
    val file = AtomicFile(File(context.noBackupFilesDir, "room-v2.key"))
    if (file.baseFile.exists()) {
        try {
            val blob = file.readFully()
            return cipher(key(alias, false, false), blob).doFinal(blob, 12, 48)
        } catch (_: java.security.GeneralSecurityException) {
            // Only the reproducible Room cache uses this alias.
        } catch (_: IllegalStateException) {
        } catch (_: IllegalArgumentException) {
        }
        KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
    }
    context.deleteDatabase("cloudfolder.db")
    File(context.cacheDir, "open").deleteRecursively()
    File(context.cacheDir, "image_cache").deleteRecursively()
    val raw = VaultCrypto.random(32)
    val wrap = cipher(key(alias, true, false), null)
    file.save(wrap.iv + wrap.doFinal(raw))
    return raw
}

package necom.eduvn.cloudfolder.data.remote

import com.google.gson.Gson
import java.io.InputStream
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class VaultFile(
    val id: String, val cryptoVersion: Int, val contentIv: String, val metadataIv: String,
    val encryptedMetadata: String, val dekIv: String, val wrappedDek: String,
    val ciphertextSize: Long, val createdAt: Long
)
data class Metadata(val name: String, val mimeType: String, val sizeBytes: Long)
class Payload(val file: VaultFile, val bytes: ByteArray)

object VaultCrypto {
    const val LIMIT = 15 * 1024 * 1024
    private val rng = SecureRandom()
    private val gson = Gson()
    fun random(size: Int) = ByteArray(size).also(rng::nextBytes)
    private fun ByteArray.b64() = Base64.getEncoder().encodeToString(this)
    private fun String.bytes() = Base64.getDecoder().decode(this).also { require(it.b64() == this) }

    fun read(input: InputStream, limit: Int): ByteArray {
        val buffer = ByteArray(limit + 1)
        try {
            var n = 0
            while (n <= limit) {
                val count = input.read(buffer, n, buffer.size - n)
                if (count < 0) return buffer.copyOf(n)
                require(count > 0)
                n += count
            }
            error("Too large")
        } finally { buffer.fill(0) }
    }

    private fun crypt(mode: Int, key: ByteArray, iv: ByteArray, aad: String, input: ByteArray): ByteArray {
        require(key.size == 32 && iv.size == 12)
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            updateAAD(aad.toByteArray())
            doFinal(input)
        }
    }

    fun seal(uid: String, master: ByteArray, name: String, mime: String, plain: ByteArray): Payload {
        require(plain.size <= LIMIT)
        val id = UUID.randomUUID().toString()
        val aad = "CFV1|$uid|$id|"
        val dek = random(32)
        val contentIv = random(12)
        val metaIv = random(12)
        val dekIv = random(12)
        val meta = gson.toJson(Metadata(name, mime, plain.size.toLong())).toByteArray()
        try {
            require(meta.size <= 4080)
            val content = crypt(Cipher.ENCRYPT_MODE, dek, contentIv, aad+"content", plain)
            val encrypted = crypt(Cipher.ENCRYPT_MODE, dek, metaIv, aad+"metadata", meta)
            val wrapped = crypt(Cipher.ENCRYPT_MODE, master, dekIv, aad+"dek", dek)
            return Payload(VaultFile(id, 1, contentIv.b64(), metaIv.b64(), encrypted.b64(),
                dekIv.b64(), wrapped.b64(), content.size.toLong(), 0), content)
        } finally { dek.fill(0); meta.fill(0) }
    }

    private fun open(uid: String, master: ByteArray, file: VaultFile, content: ByteArray?): ByteArray {
        require(file.cryptoVersion == 1 && UUID.fromString(file.id).toString() == file.id)
        require(file.ciphertextSize in 16L..(LIMIT+16L))
        val aad = "CFV1|$uid|${file.id}|"
        val wrapped = file.wrappedDek.bytes()
        require(wrapped.size == 48)
        val dek = crypt(Cipher.DECRYPT_MODE, master, file.dekIv.bytes(), aad+"dek", wrapped)
        try {
            if (content != null) {
                require(content.size.toLong() == file.ciphertextSize)
                return crypt(Cipher.DECRYPT_MODE, dek, file.contentIv.bytes(), aad+"content", content)
            }
            val encrypted = file.encryptedMetadata.bytes()
            require(encrypted.size in 16..4096)
            return crypt(Cipher.DECRYPT_MODE, dek, file.metadataIv.bytes(), aad+"metadata", encrypted)
        } finally { dek.fill(0) }
    }

    fun metadata(uid: String, master: ByteArray, file: VaultFile): Metadata {
        val bytes = open(uid, master, file, null)
        try {
            return gson.fromJson(String(bytes, Charsets.UTF_8), Metadata::class.java).also {
                require(it.sizeBytes == file.ciphertextSize - 16)
            }
        } finally { bytes.fill(0) }
    }

    fun decrypt(uid: String, master: ByteArray, file: VaultFile, bytes: ByteArray) =
        open(uid, master, file, bytes)
}

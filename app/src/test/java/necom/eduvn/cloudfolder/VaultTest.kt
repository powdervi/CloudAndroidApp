package necom.eduvn.cloudfolder

import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import necom.eduvn.cloudfolder.data.remote.*
import org.junit.Assert.*
import org.junit.Test

class VaultTest {
    private val uid = UUID.randomUUID().toString()
    private val master = VaultCrypto.random(32)
    private val plain = "kiểm thử".toByteArray()
    private val payload = VaultCrypto.seal(uid, master, "mẫu.txt", "text/plain", plain)
    private val file = payload.file
    private fun decode(value: String) = Base64.getDecoder().decode(value)
    private fun corrupt(value: String) = Base64.getEncoder().encodeToString(
        decode(value).apply { this[0] = (this[0].toInt() xor 1).toByte() })

    @Test fun wireFormat() {
        assertEquals(1, file.cryptoVersion)
        assertEquals(plain.size + 16, payload.bytes.size)
        assertEquals(48, decode(file.wrappedDek).size)
        val ivs = setOf(file.contentIv, file.metadataIv, file.dekIv)
        assertEquals(3, ivs.size)
        ivs.forEach { assertEquals(12, decode(it).size) }
        fun open(k: ByteArray, nonce: String, purpose: String, data: ByteArray) =
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, decode(nonce)))
                updateAAD("CFV1|$uid|${file.id}|$purpose".toByteArray())
                doFinal(data)
            }
        val dek = open(master, file.dekIv, "dek", decode(file.wrappedDek))
        assertEquals(32, dek.size)
        assertArrayEquals(plain, open(dek, file.contentIv, "content", payload.bytes))
        assertTrue(String(open(dek, file.metadataIv, "metadata", decode(file.encryptedMetadata))).contains("mẫu.txt"))
        assertEquals("mẫu.txt", VaultCrypto.metadata(uid, master, file).name)
        assertArrayEquals(plain, VaultCrypto.decrypt(uid, master, file, payload.bytes))
    }

    @Test fun tamperingFailsClosed() {
        fun reject(test: () -> Any) { assertTrue(runCatching(test).isFailure) }
        reject { VaultCrypto.metadata(uid, master, file.copy(encryptedMetadata = corrupt(file.encryptedMetadata))) }
        reject { VaultCrypto.metadata(uid, master, file.copy(wrappedDek = corrupt(file.wrappedDek))) }
        reject { VaultCrypto.metadata(uid, master, file.copy(cryptoVersion = 2)) }
        reject { VaultCrypto.metadata(uid, master, file.copy(id = UUID.randomUUID().toString())) }
        reject { VaultCrypto.metadata(UUID.randomUUID().toString(), master, file) }
        reject { VaultCrypto.metadata(uid, VaultCrypto.random(32), file) }
        reject { VaultCrypto.decrypt(uid, master, file.copy(contentIv = corrupt(file.contentIv)), payload.bytes) }
        reject { VaultCrypto.decrypt(uid, master, file, payload.bytes.apply { this[lastIndex]++ }) }
    }

    @Test fun inputLimit() {
        assertArrayEquals(plain, VaultCrypto.read(plain.inputStream(), plain.size))
        assertTrue(runCatching { VaultCrypto.read(plain.inputStream(), plain.size - 1) }.isFailure)
    }
}

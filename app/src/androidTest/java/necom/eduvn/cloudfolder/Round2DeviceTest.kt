package necom.eduvn.cloudfolder

import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import necom.eduvn.cloudfolder.data.remote.*
import necom.eduvn.cloudfolder.di.DatabaseModule
import necom.eduvn.cloudfolder.di.NetworkModule
import necom.eduvn.cloudfolder.security.VaultKey
import necom.eduvn.cloudfolder.security.authenticate
import okhttp3.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.util.UUID
import javax.net.ssl.*

// Explicit opt-in only. Use a newly registered demo account with a single synthetic Vault file.
class Round2DeviceTest {
    private val args = InstrumentationRegistry.getArguments()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val sessions by lazy { SessionStore(app) }
    private val api by lazy {
        NetworkModule.provideApiService(NetworkModule.provideOkHttpClient(sessions, app), sessions)
    }

    private fun fixture(): Session {
        val tag = args.getString("fixture")
        assumeTrue(tag != null && tag.matches(Regex("r2b[a-z0-9]{6}")))
        val user = checkNotNull(sessions.current())
        check(user.email.startsWith(tag!!) && user.email.endsWith("@demo.test"))
        return user
    }

    @Test fun tls() {
        fixture()
        val host = ApiConfig.baseUrl.host
        val request = Request.Builder().url(ApiConfig.baseUrl.resolve("auth/me")!!).build()
        OkHttpClient().newCall(request).execute().use {
            assertEquals(401, it.code)
            assertNotNull(it.header("X-Request-Id"))
        }
        val system = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        val demo = app.resources.openRawResource(R.raw.cloudfolder_demo_ca).use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
        fun rejected(wrongHost: Boolean): Throwable? {
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setCertificateEntry("root", if (wrongHost) demo else system.getCertificate(system.aliases().nextElement()))
            }
            val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(store)
            }.trustManagers.filterIsInstance<X509TrustManager>().single()
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
            val client = OkHttpClient.Builder().sslSocketFactory(ssl.socketFactory, tm)
                .dns(object : Dns {
                    override fun lookup(hostname: String) = listOf(InetAddress.getByName(host))
                }).build()
            val url = request.url.newBuilder().host(if (wrongHost) "wrong.invalid" else host).build()
            return runCatching {
                client.newCall(request.newBuilder().url(url).build()).execute().close()
            }.exceptionOrNull()
        }
        assertTrue(rejected(false) is SSLHandshakeException)
        assertTrue(rejected(true) is SSLPeerUnverifiedException)
    }

    @Test fun actualCache() = runBlocking {
        val user = fixture()
        val db = DatabaseModule.provideDatabase(app)
        try {
            assertTrue(db.dao().getAllFiles(user.uid).any { it.name == "Receipt.txt" })
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            for (alias in listOf("cf.room.v2", "cf.vault." + user.uid, "cloudfolder_session_key")) {
                assertNull(checkNotNull(ks.getKey(alias, null)).encoded)
            }
            val copy = app.getDatabasePath("round2-" + UUID.randomUUID())
            app.getDatabasePath("cloudfolder.db").copyTo(copy)
            try {
                assertTrue(copy.length() > 0)
                val error = runCatching {
                    SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READONLY).use {
                        it.rawQuery("SELECT count(*) FROM sqlite_master", null).use { rows -> rows.moveToFirst() }
                    }
                }.exceptionOrNull()
                assertTrue(error is android.database.sqlite.SQLiteException)
            } finally { app.deleteDatabase(copy.name) }
        } finally { db.close() }
    }

    @Test fun vaultIntegrity() = runBlocking {
        val uid = fixture().uid
        val device = checkNotNull(api.vault().deviceId)
        val file = api.listVault(device).single()
        val bytes = api.fetch(device, file.id).use { it.bytes() }
        val unlocked = CompletableDeferred<ByteArray>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val key = VaultKey(activity, uid, device)
                activity.authenticate("Round 2B · Vault", key.operation) {
                    unlocked.complete(key.finish(checkNotNull(it)))
                }
            }
            val master = withTimeout(60_000) { unlocked.await() }
            try {
                val meta = VaultCrypto.metadata(uid, master, file)
                assertEquals(args.getString("fixture") + ".txt", meta.name)
                val plain = VaultCrypto.decrypt(uid, master, file, bytes)
                try {
                    val hash = MessageDigest.getInstance("SHA-256").digest(plain).joinToString("") { "%02x".format(it) }
                    assertEquals(args.getString("sha"), hash)
                } finally { plain.fill(0) }
                fun corrupt(s: String): String {
                    val raw = java.util.Base64.getDecoder().decode(s)
                    raw[0]++
                    return java.util.Base64.getEncoder().encodeToString(raw)
                }
                fun rejects(block: () -> Unit) {
                    assertTrue(runCatching(block).exceptionOrNull() is java.security.GeneralSecurityException)
                }
                rejects { VaultCrypto.metadata(uid, master, file.copy(encryptedMetadata = corrupt(file.encryptedMetadata))) }
                rejects { VaultCrypto.metadata(uid, master, file.copy(wrappedDek = corrupt(file.wrappedDek))) }
                rejects { VaultCrypto.metadata(uid, VaultCrypto.random(32), file) }
                rejects { VaultCrypto.metadata(UUID.randomUUID().toString(), master, file) }
                bytes[bytes.lastIndex]++
                rejects { VaultCrypto.decrypt(uid, master, file, bytes) }
            } finally { master.fill(0) }
        }
    }

    @Test fun naturalExpiry() = runBlocking {
        val old = fixture()
        assumeTrue(args.getString("expiry") == "yes")
        val body = java.util.Base64.getUrlDecoder().decode(old.accessToken.split('.')[1])
        val expires = org.json.JSONObject(String(body)).getLong("exp") * 1000L
        delay((expires - System.currentTimeMillis() + 3000L).coerceAtLeast(0))
        val users = List(4) { async { api.me().uid } }.awaitAll()
        assertTrue(users.all { it == old.uid })
        val fresh = checkNotNull(SessionStore(app).current())
        assertTrue(fresh.sessionId == old.sessionId && fresh.accessToken != old.accessToken &&
            fresh.refreshToken != old.refreshToken)
        assertTrue(api.sessions().any { it.id == old.sessionId && it.current })
    }
}

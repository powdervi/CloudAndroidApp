package necom.eduvn.cloudfolder

import androidx.test.platform.app.InstrumentationRegistry
import androidx.room.Room
import java.util.UUID
import necom.eduvn.cloudfolder.data.local.CloudFolderDatabase
import necom.eduvn.cloudfolder.data.remote.*
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

class SecurityDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun encryptedRoomRestart() {
        System.loadLibrary("sqlcipher")
        val name = "fixture-${UUID.randomUUID()}.db"
        val pass = VaultCrypto.random(32)
        fun open() = Room.databaseBuilder(context, CloudFolderDatabase::class.java, name)
            .openHelperFactory(SupportOpenHelperFactory(pass.copyOf())).build()
        try {
            open().let { room ->
                val db = room.openHelper.writableDatabase
                db.execSQL("CREATE TABLE fixture(value TEXT)")
                db.execSQL("INSERT INTO fixture VALUES ('synthetic')")
                room.close()
            }
            val file = context.getDatabasePath(name)
            assertTrue(file.length() > 0)
            assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("SQLite format 3"))
            // Test a copy only. Framework corruption handling can delete its input.
            val copy = context.getDatabasePath("$name.copy")
            file.copyTo(copy)
            try {
                val readable = runCatching {
                    android.database.sqlite.SQLiteDatabase.openDatabase(copy.path, null,
                        android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
                        db.rawQuery("SELECT * FROM fixture", null).use { it.moveToFirst() }
                    }
                }.getOrDefault(false)
                assertFalse(readable)
            } finally { context.deleteDatabase(copy.name) }
            open().let { room ->
                room.openHelper.readableDatabase.query("SELECT value FROM fixture").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("synthetic", it.getString(0))
                }
                room.close()
            }
        } finally {
            pass.fill(0)
            context.deleteDatabase(name)
        }
    }

    @Test fun routesAndPolicy() {
        assertFalse(android.security.NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted)
        Retrofit.Builder().baseUrl(ApiConfig.baseUrl).validateEagerly(true)
            .addConverterFactory(GsonConverterFactory.create()).build().create(ApiService::class.java)
    }
}

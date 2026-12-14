package necom.eduvn.cloudfolder.security

import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import necom.eduvn.cloudfolder.data.remote.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

// SAF leaves the foreground. Keep only the selected URI and opaque id until a fresh prompt.
class VaultPanel(private val ui: SecurityFragment) {
    private val api get() = ui.api
    private val uid get() = ui.uid
    private var master: ByteArray? = null
    private lateinit var device: String
    private var deadline = 0L
    private var timer: Job? = null
    private var showing = false
    private var generation = 0
    private var retry: Payload? = null
    private var exportId: String? = null
    private val pick = ui.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) resume { upload(uri) }
    }
    private val save = ui.registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val id = exportId
        exportId = null
        if (uri != null && id != null) resume {
            val file = api.listVault(device).single { it.id == id }
            download(file, uri)
        }
    }

    fun touch() {
        if (master == null) return
        if (SystemClock.elapsedRealtime() >= deadline) lock()
        else deadline = SystemClock.elapsedRealtime() + 60_000
    }

    fun lock() {
        if (!showing) return
        showing = false
        generation++
        timer?.cancel()
        ui.cancelTask()
        master?.fill(0)
        master = null
        retry = null
        ui.requireContext().purgePreviews(true)
        ui.home()
    }

    private fun key(): ByteArray {
        check(ui.active() && SystemClock.elapsedRealtime() < deadline)
        return checkNotNull(master)
    }

    fun start() {
        showing = true
        ui.page("Secure Vault")
        ui.label("Chỉ một bản cài đặt. Gỡ ứng dụng, mất máy, đổi sinh trắc học hoặc mất khóa có thể khiến dữ liệu mất vĩnh viễn. Không có khôi phục, chia sẻ hoặc AI. Vault khóa khi ra nền hoặc sau 60 giây không hoạt động.")
        ui.button("Tôi hiểu · Thiết lập hoặc mở khóa") { resume { files() } }
        ui.button("Quay lại") { lock() }
    }

    private fun resume(action: suspend () -> Unit) {
        if (!ui.active()) return
        showing = true
        if (master != null) {
            ui.runTask { key(); action() }
            return
        }
        ui.page("Xác thực Vault")
        ui.button("Xác thực lại") { resume(action) }
        ui.button("Hủy") { lock() }
        val ticket = ++generation
        ui.runTask {
            val remote = api.vault().deviceId
            val local = try { VaultKey(ui.requireContext(), uid, remote) }
            catch (_: Exception) {
                ui.label("Không thể sử dụng khóa trên máy này. Cần sinh trắc học mạnh và bản cài đặt gốc. Khóa đã mất không thể khôi phục.")
                return@runTask
            }
            ui.requireActivity().authenticate("Mở khóa Vault", local.operation) { cipher ->
                if (ticket != generation || !ui.active() ||
                    !ui.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@authenticate
                ui.runTask({ lock() }) {
                    master = local.finish(checkNotNull(cipher))
                    device = local.device
                    deadline = SystemClock.elapsedRealtime() + 60_000
                    timer = ui.viewLifecycleOwner.lifecycleScope.launch {
                        while (true) {
                            val remaining = deadline - SystemClock.elapsedRealtime()
                            if (remaining <= 0) { lock(); break }
                            delay(remaining)
                        }
                    }
                    if (remote == null) check(api.bind(Device(device)).deviceId == device)
                    key()
                    action()
                }
            }
        }
    }

    private suspend fun files() {
        val list = api.listVault(device)
        ui.page("Secure Vault")
        ui.button("Khóa ngay") { lock() }
        ui.button("Thêm tệp · tối đa 15 MiB") { pick.launch(arrayOf("*/*")) }
        list.forEach { file ->
            val meta = try { VaultCrypto.metadata(uid, key(), file) }
            catch (_: Exception) {
                ui.label("Không xác minh được siêu dữ liệu.")
                return@forEach
            }
            ui.label("${meta.name} · ${meta.sizeBytes} byte")
            if (meta.mimeType.startsWith("text/") || meta.mimeType.startsWith("image/")) {
                ui.button("Xem trong Vault") { ui.runTask { download(file, null) } }
            }
            ui.button("Xuất bản giải mã") {
                ui.page("Bản sao không còn được Vault bảo vệ")
                ui.label("Bất kỳ ai đọc được nơi lưu đều có thể xem nội dung. Không thể thu hồi.")
                ui.button("Xác nhận xuất") {
                    exportId = file.id
                    save.launch("document")
                }
                back()
            }
            ui.button("Xóa") {
                ui.page("Xóa vĩnh viễn ${meta.name}?")
                ui.label("Vault không có thùng rác.")
                ui.button("Xác nhận xóa vĩnh viễn") {
                    ui.runTask { key(); api.remove(device, file.id); files() }
                }
                back()
            }
        }
    }

    private fun back() {
        ui.button("Danh sách Vault") { ui.runTask { files() } }
        ui.button("Khóa") { lock() }
    }

    private suspend fun upload(uri: Uri) {
        require(uri.scheme == "content")
        val resolver = ui.requireContext().contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "document"
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val masterKey = key()
        val owner = uid
        retry = withContext(Dispatchers.IO) {
            val plain = checkNotNull(resolver.openInputStream(uri)).use { VaultCrypto.read(it, VaultCrypto.LIMIT) }
            try {
                ensureActive()
                VaultCrypto.seal(owner, masterKey, name, mime, plain)
            } finally { plain.fill(0) }
        }
        key()
        ui.page("Tải bản mã")
        ui.button("Thử lại cùng bản mã") { ui.runTask { send() } }
        back()
        send()
    }

    private suspend fun send() {
        key()
        val payload = checkNotNull(retry)
        val f = payload.file
        val fields = mapOf("id" to f.id, "cryptoVersion" to "1", "contentIv" to f.contentIv,
            "metadataIv" to f.metadataIv, "encryptedMetadata" to f.encryptedMetadata,
            "dekIv" to f.dekIv, "wrappedDek" to f.wrappedDek)
            .mapValues { it.value.toRequestBody("text/plain".toMediaType()) }
        val part = MultipartBody.Part.createFormData("ciphertext", "${f.id}.bin",
            payload.bytes.toRequestBody("application/octet-stream".toMediaType()))
        check(api.store(device, fields, part).id == f.id)
        retry = null
        files()
    }

    private suspend fun download(file: VaultFile, destination: Uri?) {
        val meta = VaultCrypto.metadata(uid, key(), file)
        val body = api.fetch(device, file.id)
        val bytes = body.use {
            withContext(Dispatchers.IO) { VaultCrypto.read(it.byteStream(), VaultCrypto.LIMIT + 16) }
        }
        val plain = VaultCrypto.decrypt(uid, key(), file, bytes)
        try {
            key()
            if (destination != null) {
                require(destination.scheme == "content")
                val resolver = ui.requireContext().contentResolver
                withContext(Dispatchers.IO) {
                    checkNotNull(resolver.openOutputStream(destination, "wt")).use { it.write(plain) }
                }
                ui.notifyUser("Đã xuất bản giải mã")
                files()
            } else {
                ui.page(meta.name)
                back()
                if (meta.mimeType.startsWith("text/")) {
                    ui.label(String(plain, 0, minOf(plain.size, 100_000), Charsets.UTF_8))
                    if (plain.size > 100_000) ui.label("Chỉ xem trước 100.000 byte đầu.")
                } else {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(plain, 0, plain.size, options)
                    require(options.outWidth in 1..32768 && options.outHeight in 1..32768)
                    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 2048)
                        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                    options.inJustDecodeBounds = false
                    ui.picture(checkNotNull(BitmapFactory.decodeByteArray(plain, 0, plain.size, options)))
                }
            }
        } finally { plain.fill(0) }
    }
}

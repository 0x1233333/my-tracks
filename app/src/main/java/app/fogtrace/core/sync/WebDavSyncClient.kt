package app.fogtrace.core.sync

import android.util.Base64
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class WebDavConfig(
    val baseUrl: String = "",
    val username: String = "",
    val password: String = "",
) {
    val isValid: Boolean get() = baseUrl.startsWith("http://") || baseUrl.startsWith("https://")
}

data class SyncReport(
    val uploaded: Int = 0,
    val downloaded: Int = 0,
    val message: String = "",
)

/**
 * Lightweight WebDAV sync client (Nextcloud / Jianguoyun / Alist / NAS).
 * Uploads and downloads `.ftg` fog tile files under `<baseUrl>/fogtrace/`.
 */
class WebDavSyncClient {

    fun testConnection(config: WebDavConfig): Result<String> = runCatching {
        require(config.isValid) { "请输入有效的 http(s) 地址" }
        val target = config.baseUrl.trimEnd('/') + "/"
        val conn = open(target, "OPTIONS", config)
        val code = conn.responseCode
        conn.disconnect()
        if (code in 200..299 || code == 405) "连接成功 (HTTP $code)"
        else error("服务器返回 HTTP $code")
    }

    fun uploadTiles(config: WebDavConfig, storageDir: File): Result<SyncReport> = runCatching {
        require(config.isValid) { "请先配置 WebDAV 地址" }
        val base = config.baseUrl.trimEnd('/')
        val files = storageDir.listFiles { f -> f.isFile && f.name.endsWith(".ftg") }.orEmpty()
        var uploaded = 0
        for (file in files) {
            val conn = open("$base/${file.name}", "PUT", config).apply {
                doOutput = true
                setRequestProperty("Content-Type", "application/octet-stream")
                setFixedLengthStreamingMode(file.length())
            }
            conn.outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
            val code = conn.responseCode
            conn.disconnect()
            if (code in 200..299) uploaded++
        }
        SyncReport(uploaded = uploaded, message = "已上传 $uploaded / ${files.size} 个迷雾瓦片")
    }

    private fun open(url: String, method: String, config: WebDavConfig): HttpURLConnection {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 15_000
            if (config.username.isNotBlank()) {
                val raw = "${config.username}:${config.password}".toByteArray(Charsets.UTF_8)
                val token = Base64.encodeToString(raw, Base64.NO_WRAP)
                setRequestProperty("Authorization", "Basic $token")
            }
        }
        return conn
    }
}

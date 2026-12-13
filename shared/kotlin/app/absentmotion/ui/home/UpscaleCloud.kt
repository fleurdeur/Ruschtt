package app.absentmotion.ui.home

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Client for a self-hosted Ruschtt upscale server (see server/upscale):
 * upload the picked video, poll the job, download the upscaled result.
 * The server is the user's own GPU host — URL/token come from settings.
 */
internal object UpscaleCloud {
    /** Reachability check against the server's /health endpoint. */
    suspend fun ping(baseUrl: String, token: String): String = withContext(Dispatchers.IO) {
        val base = baseUrl.trim().trimEnd('/')
        require(base.startsWith("http://") || base.startsWith("https://")) { "bad server url" }
        val conn = (URL("$base/health").openConnection() as HttpURLConnection).apply {
            connectTimeout = 6_000
            readTimeout = 8_000
            if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer ${token.trim()}")
        }
        try {
            val code = conn.responseCode
            check(code in 200..299) { "server HTTP $code" }
            val status = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            check(status.optBoolean("ok", false)) { "bad health reply" }
            if (status.optBoolean("busy", false)) "Server reachable (busy with another job)" else "Server reachable (idle)"
        } finally {
            conn.disconnect()
        }
    }

    suspend fun upscale(
        context: Context,
        uri: Uri,
        baseUrl: String,
        token: String,
        progress: (Float) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val base = baseUrl.trim().trimEnd('/')
        require(base.startsWith("http://") || base.startsWith("https://")) { "bad server url" }
        val input = File(context.cacheDir, "upscale-input-${System.currentTimeMillis()}.mp4")
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                input.outputStream().use { stream.copyTo(it) }
            } ?: error("read failed")

            val upload = connection("$base/jobs", token).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "video/mp4")
                setRequestProperty("X-Filename", input.name)
                setRequestProperty("X-Scale", "4")
            }
            val total = input.length()
            var sent = 0L
            upload.outputStream.use { out ->
                input.inputStream().use { stream ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        sent += read
                        if (total > 0) progress((sent.toFloat() / total * 0.3f).coerceIn(0f, 0.3f))
                    }
                }
            }
            val jobId = JSONObject(readResponse(upload)).optString("id")
            check(jobId.isNotBlank()) { "bad server reply" }

            while (true) {
                ensureActive()
                val status = JSONObject(getText("$base/jobs/$jobId", token))
                when (status.optString("state")) {
                    "done" -> break
                    "failed" -> error(status.optString("error").ifBlank { "server failed" })
                    else -> progress(0.3f + status.optInt("progress").coerceIn(0, 100) / 100f * 0.55f)
                }
                delay(3_000)
            }

            val output = File(context.cacheDir, "upscale-cloud-${System.currentTimeMillis()}.mp4")
            val download = connection("$base/jobs/$jobId/result", token)
            check(download.responseCode in 200..299) { "download HTTP ${download.responseCode}" }
            val length = download.contentLengthLong
            var received = 0L
            download.inputStream.use { stream ->
                output.outputStream().use { out ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        received += read
                        if (length > 0) progress(0.85f + (received.toFloat() / length * 0.15f).coerceIn(0f, 0.15f))
                    }
                }
            }
            download.disconnect()
            output
        } finally {
            input.delete()
        }
    }

    private fun connection(url: String, token: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 300_000
            instanceFollowRedirects = true
            if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer ${token.trim()}")
        }

    private fun readResponse(conn: HttpURLConnection): String {
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        conn.disconnect()
        check(code in 200..299) { "server HTTP $code" }
        return text
    }

    private fun getText(url: String, token: String): String = readResponse(connection(url, token))
}

package app.absentmotion.ai

import app.absentmotion.library.AppSettings
import app.absentmotion.platform.Context
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Discord Rich Presence over two transports, both best-effort no-ops when
 * unavailable:
 *
 *  - Local IPC (this file): the transport the Discord desktop app exposes
 *    to games. Needs only the user's free Discord Application ID — no bot
 *    token, client secret or account password.
 *  - Gateway ([DiscordGateway]): the Discord phone app exposes no local
 *    IPC endpoint to other apps, so on phones presence goes through the
 *    Discord Gateway WebSocket with the OAuth access token obtained by
 *    signing in with Discord in Settings (encrypted on-device), the same
 *    method other Android RPC apps use. Without sign-in it stays silent.
 */
internal object DiscordPresence {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "discord-presence").apply { isDaemon = true } }

    @Volatile private var clientId = ""
    @Volatile private var link: Link? = null
    @Volatile private var lastSentAt = 0L
    @Volatile private var lastText = ""

    private class Link(val input: InputStream, val output: OutputStream, val closeables: List<Closeable>) : Closeable {
        override fun close() = closeables.forEach { runCatching { it.close() } }
    }

    @Volatile private var forceNext = false

    /** Shows [details]/[state] if presence is enabled. Throttled to Discord's
     *  own rate limit and de-duplicated, so editor churn can call freely. */
    fun update(context: Context, details: String, state: String? = null) {
        val settings = runCatching { AppSettings(context.applicationContext) }.getOrNull() ?: return
        if (!settings.discordStatus) {
            clear()
            return
        }
        // The build-embedded Discord app is the effective ID (the Settings
        // field is only a fallback): presence activities must carry it or
        // Discord does not render the activity on the profile.
        val appId = DiscordOAuth.effectiveClientId(settings.discordAppId)
        val oauthPresent = runCatching {
            AgentSecrets.readSlot(context.applicationContext, DiscordOAuth.ACCESS_SLOT).isNotBlank() &&
                DiscordOAuth.presenceScopeGranted(context.applicationContext)
        }.getOrDefault(false)
        val manualPresent = runCatching { DiscordOAuth.manualToken(context.applicationContext).isNotBlank() }.getOrDefault(false)
        if (appId.isBlank() && !oauthPresent && !manualPresent) {
            clear()
            return
        }
        if (settings.discordSessionStart <= 0L) {
            settings.discordSessionStart = System.currentTimeMillis()
        }
        val text = details + "\n" + (state ?: "")
        val now = System.currentTimeMillis()
        val force = forceNext
        forceNext = false
        if (!force && text == lastText && now - lastSentAt < 60_000) return
        // Changed text inside Discord's 15s presence window is forwarded
        // to the gateway, which queues it for a trailing flush — dropping
        // it here lost the update for good (no later call re-sent it).
        lastText = text
        lastSentAt = now
        // Discord activity timestamps are epoch MILLISECONDS (the preview's
        // elapsed clock starts at discordSessionStart) — sending seconds
        // put the start in 1970 and the activity never rendered.
        sessionStartMs = if (settings.discordElapsed) settings.discordSessionStart else 0L
        if (oauthPresent || manualPresent) {
            DiscordGateway.update(context, details, state, sessionStartMs, force, appId)
        }
        if (appId.isNotBlank()) {
            worker.execute { setActivity(appId, details, state) }
        }
    }

    /** Re-reads settings now (toggle / app-id / sign-in change) instead of waiting. */
    fun refresh(context: Context, details: String, state: String? = null) {
        lastText = ""
        lastSentAt = 0
        forceNext = true
        update(context, details, state)
    }

    fun clear() {
        forceNext = false
        DiscordGateway.clear()
        lastText = ""
        worker.execute {
            val current = link ?: return@execute
            runCatching {
                writeFrame(current, 1, JSONObject().put("cmd", "SET_ACTIVITY")
                    .put("args", JSONObject().put("pid", pid()).put("activity", JSONObject.NULL))
                    .put("nonce", UUID.randomUUID().toString()).toString())
            }
            runCatching { current.close() }
            link = null
            clientId = ""
        }
    }

    @Volatile private var sessionStartMs: Long = 0

    private fun setActivity(appId: String, details: String, state: String?) {
        val current = link?.takeIf { clientId == appId } ?: connect(appId)?.also { link = it; clientId = appId } ?: return
        val activity = JSONObject()
            .put("details", details.take(128))
            .put("instance", true)
        if (sessionStartMs > 0) activity.put("timestamps", JSONObject().put("start", sessionStartMs))
        if (!state.isNullOrBlank()) activity.put("state", state.take(128))
        val payload = JSONObject()
            .put("cmd", "SET_ACTIVITY")
            .put("args", JSONObject().put("pid", pid()).put("activity", activity))
            .put("nonce", UUID.randomUUID().toString())
            .toString()
        runCatching { writeFrame(current, 1, payload) }.onFailure {
            runCatching { current.close() }
            if (link === current) link = null
            clientId = ""
        }
    }

    private fun connect(appId: String): Link? {
        // Windows desktop Discord: named pipe discord-ipc-N.
        for (index in 0..9) {
            val pipe = runCatching {
                val file = RandomAccessFile("\\\\.\\pipe\\discord-ipc-$index", "rw")
                Link(
                    java.nio.channels.Channels.newInputStream(file.channel),
                    java.nio.channels.Channels.newOutputStream(file.channel),
                    listOf(file),
                )
            }.getOrNull()
            if (pipe != null && handshake(pipe, appId)) return pipe
            runCatching { pipe?.close() }
        }
        // Unix socket (Linux/macOS desktop, forwarded emulator socket):
        // reached reflectively so desktop JVM builds need no Android classes.
        val local = connectLocalSocket(appId)
        if (local != null) return local
        return null
    }

    private fun connectLocalSocket(appId: String): Link? = runCatching {
        val cls = Class.forName("android.net.LocalSocket")
        val socket = cls.getDeclaredConstructor().newInstance()
        val addressCls = Class.forName("android.net.LocalSocketAddress")
        val namespaces = Class.forName("android.net.LocalSocketAddress\$Namespace").enumConstants
        val abstractNs = namespaces?.firstOrNull { it.toString() == "ABSTRACT" }
        val filesystemNs = namespaces?.firstOrNull { it.toString() == "FILESYSTEM" } ?: return@runCatching null
        // Emulator/forwarded setups listen on the abstract socket; desktop
        // Discord on Linux uses a filesystem socket under XDG_RUNTIME_DIR.
        if (abstractNs != null) {
            runCatching {
                val address = addressCls.getConstructor(String::class.java, abstractNs.javaClass).newInstance("discord-ipc-0", abstractNs)
                val fresh = cls.getDeclaredConstructor().newInstance()
                cls.getMethod("connect", addressCls).invoke(fresh, address)
                val input = cls.getMethod("getInputStream").invoke(fresh) as InputStream
                val output = cls.getMethod("getOutputStream").invoke(fresh) as OutputStream
                val link = Link(input, output, listOf(fresh as Closeable))
                if (handshake(link, appId)) return link
                runCatching { link.close() }
            }
        }
        val candidates = listOf(
            File(System.getenv("XDG_RUNTIME_DIR") ?: "", "discord-ipc-0"),
            File("/tmp", "discord-ipc-0"),
            File("/data/local/tmp", "discord-ipc-0"),
        ).filter { it.exists() }
        for (file in candidates) {
            val address = addressCls.getConstructor(String::class.java, filesystemNs.javaClass).newInstance(file.absolutePath, filesystemNs)
            cls.getMethod("connect", addressCls).invoke(socket, address)
            val input = cls.getMethod("getInputStream").invoke(socket) as InputStream
            val output = cls.getMethod("getOutputStream").invoke(socket) as OutputStream
            val link = Link(input, output, listOf(socket as Closeable))
            if (handshake(link, appId)) return link
            runCatching { link.close() }
        }
        null
    }.getOrNull()

    private fun handshake(link: Link, appId: String): Boolean = runCatching {
        writeFrame(link, 0, JSONObject().put("v", 1).put("client_id", appId).toString())
        readFrame(link) // READY
        true
    }.getOrDefault(false)

    private fun pid(): Int = runCatching {
        Class.forName("java.lang.ProcessHandle").getMethod("current")
            .invoke(null).javaClass.getMethod("pid").invoke(Class.forName("java.lang.ProcessHandle").getMethod("current").invoke(null))
            .let { (it as Number).toInt() }
    }.getOrDefault(1)

    private fun writeFrame(link: Link, opcode: Int, json: String) {
        val body = json.toByteArray(Charsets.UTF_8)
        val header = ByteArray(8)
        putInt(header, 0, opcode)
        putInt(header, 4, body.size)
        link.output.write(header)
        link.output.write(body)
        link.output.flush()
    }

    private fun readFrame(link: Link) {
        val header = ByteArray(8)
        readFully(link.input, header)
        val length = intAt(header, 4).coerceIn(0, 1 shl 20)
        val body = ByteArray(length)
        readFully(link.input, body)
    }

    private fun readFully(stream: InputStream, into: ByteArray) {
        var read = 0
        while (read < into.size) {
            val n = stream.read(into, read, into.size - read)
            check(n >= 0) { "discord ipc closed" }
            read += n
        }
    }

    private fun putInt(bytes: ByteArray, at: Int, value: Int) {
        bytes[at] = value.toByte()
        bytes[at + 1] = (value shr 8).toByte()
        bytes[at + 2] = (value shr 16).toByte()
        bytes[at + 3] = (value shr 24).toByte()
    }

    private fun intAt(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8) or
            ((bytes[at + 2].toInt() and 0xFF) shl 16) or ((bytes[at + 3].toInt() and 0xFF) shl 24)
}

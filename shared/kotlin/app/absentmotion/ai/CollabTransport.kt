package app.absentmotion.ai

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import app.absentmotion.platform.Context
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.X509TrustManager

/** Same Wi-Fi address lookup the MCP server uses for its copy-paste URL. */
internal fun collabLanAddress(): String? = runCatching {
    Collections.list(NetworkInterface.getNetworkInterfaces())
        .filter { it.isUp && !it.isLoopback }
        .flatMap { Collections.list(it.inetAddresses) }
        .firstOrNull { it is InetAddress && !it.isLoopbackAddress && it.isSiteLocalAddress && it !is Inet6Address }
        ?.hostAddress
}.getOrNull()

/**
 * Creates collab room links. Every link handed to a host is unique:
 *
 *  - each token is 40 characters from a 56-symbol alphabet drawn with
 *    rejection sampling from [SecureRandom] (~232 bits, no modulo bias);
 *  - candidate tokens are checked against the SHA-256 hashes of every
 *    room this device has ever issued or joined (kept in memory and in
 *    private preferences) and regenerated on any collision, so this
 *    device never reissues a room code — including across restarts;
 *  - relay links get the same fresh token written into their `room=`
 *    parameter, so reusing a relay template URL never reuses a room.
 */
internal object CollabLinks {
    private const val PREFS = "collab_links"
    private const val KEY_ISSUED_HASHES = "issued_room_hashes"
    private const val TOKEN_CHARS = 40
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
    private val ACCEPT_LIMIT = (256 / ALPHABET.length) * ALPHABET.length

    private val secureRandom = SecureRandom()
    private val lock = Any()
    private val issuedInProcess = mutableSetOf<String>()

    /** A brand-new room token that this device has never issued or joined. */
    fun newUniqueToken(context: Context?): String {
        val appCtx = context?.applicationContext
        var created: String? = null
        synchronized(lock) {
            val issued = loadIssuedHashesLocked(appCtx)
            while (created == null) {
                val token = randomToken()
                val hash = sha256Hex(token)
                if (hash !in issued) {
                    issued += hash
                    issuedInProcess += hash
                    persistIssuedHashesLocked(appCtx, issued)
                    created = token
                }
            }
        }
        return created!!
    }

    /** Records a joined room so a later hosted link can never reuse its code. */
    fun rememberRoom(context: Context?, url: String) {
        val room = roomOf(url) ?: return
        val appCtx = context?.applicationContext
        synchronized(lock) {
            val issued = loadIssuedHashesLocked(appCtx)
            val hash = sha256Hex(room)
            if (issued.add(hash)) {
                issuedInProcess += hash
                persistIssuedHashesLocked(appCtx, issued)
            }
        }
    }

    /** Returns [url] with its `room=` parameter replaced by [token]. */
    fun withRoom(url: String, token: String): String {
        val trimmed = url.trim()
        val fragment = trimmed.substringAfter('#', "")
        val noFragment = if (fragment.isEmpty()) trimmed else trimmed.dropLast(fragment.length + 1)
        val base = noFragment.substringBefore('?')
        val query = noFragment.substringAfter('?', "")
        val kept = query.split('&').filter { it.isNotBlank() && !it.startsWith("room=") }
        val newQuery = (kept + "room=$token").joinToString("&")
        return buildString {
            append(base)
            append('?')
            append(newQuery)
            if (fragment.isNotEmpty()) {
                append('#')
                append(fragment)
            }
        }
    }

    fun roomOf(url: String): String? =
        url.substringAfter("room=", "").substringBefore('&').substringBefore('#')
            .substringBefore(' ').takeIf { it.isNotBlank() }

    private fun randomToken(): String {
        val out = StringBuilder(TOKEN_CHARS)
        val buffer = ByteArray(TOKEN_CHARS * 2)
        while (out.length < TOKEN_CHARS) {
            secureRandom.nextBytes(buffer)
            for (byte in buffer) {
                val value = byte.toInt() and 0xFF
                if (value < ACCEPT_LIMIT) {
                    out.append(ALPHABET[value % ALPHABET.length])
                    if (out.length == TOKEN_CHARS) break
                }
            }
        }
        return out.toString()
    }

    private fun loadIssuedHashesLocked(context: Context?): MutableSet<String> {
        val issued = issuedInProcess.toMutableSet()
        if (context != null) {
            runCatching {
                val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getStringSet(KEY_ISSUED_HASHES, null)
                if (stored != null) issued += stored
            }
        }
        return issued
    }

    private fun persistIssuedHashesLocked(context: Context?, issued: Set<String>) {
        issuedInProcess.clear()
        issuedInProcess += issued
        if (context == null) return
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putStringSet(KEY_ISSUED_HASHES, HashSet(issued))
                .commit()
        }
    }

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}

internal object CollabLan {
    const val PORT = 8767
    private const val MAX_CLIENTS = 32
    private const val MAX_MESSAGES_PER_MINUTE = 4000

    /** LAN invite link. WSS with the certificate fingerprint pinned in the
     *  fragment (never sent over the wire): guests refuse any other cert. */
    fun roomUrl(context: Context?, token: String): String {
        val ip = collabLanAddress() ?: "127.0.0.1"
        val fingerprint = context?.let { runCatching { LocalTls.certificateSha256(it) }.getOrNull() }
        val scheme = if (fingerprint != null) "wss" else "ws"
        val base = "$scheme://$ip:$PORT/collab?room=$token"
        return if (fingerprint != null) "$base#$fingerprint" else base
    }

    fun startServer(context: Context, token: String): Server {
        val tls = runCatching { LocalTls.serverSocket(context, PORT) }.getOrNull()
        return Server(token, tls ?: ServerSocket(PORT))
    }

    class Server(val token: String, private val socket: ServerSocket) : Closeable {
        private val clients = ConcurrentHashMap<String, Client>()
        private val byPeer = ConcurrentHashMap<String, Client>()
        @Volatile private var running = true
        private var acceptThread: Thread? = null

        private class Client(val socket: Socket, val input: InputStream, val output: OutputStream) : Closeable {
            val lock = Any()
            @Volatile var alive = true
            fun send(text: String): Boolean {
                val frame = CollabWire.encodeFrame(CollabWire.OP_TEXT, text.toByteArray(Charsets.UTF_8))
                synchronized(lock) {
                    if (!alive) return false
                    return runCatching {
                        output.write(frame)
                        output.flush()
                        true
                    }.getOrDefault(false)
                }
            }
            override fun close() {
                alive = false
                runCatching { socket.close() }
            }
        }

        fun start(onText: (String) -> Unit, onGone: (String) -> Unit) {
            acceptThread = Thread({
                while (running) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    Thread({ serve(client, onText, onGone) }, "collab-client").apply { isDaemon = true }.start()
                }
            }, "collab-accept").apply { isDaemon = true; start() }
        }

        /** target==null broadcasts to every connected guest. Returns whether
         *  the frame was written somewhere (a broadcast to an empty room
         *  counts as delivered: there is nobody to lose it to, and guests
         *  receive the full scene on join). Callers retry on false instead
         *  of silently dropping patches/media chunks. */
        fun sendTo(target: String?, text: String): Boolean {
            if (target == null) {
                var delivered = clients.isEmpty()
                clients.values.forEach {
                    if (runCatching { it.send(text) }.getOrDefault(false)) delivered = true
                }
                return delivered
            }
            return byPeer[target]?.let { runCatching { it.send(text) }.getOrDefault(false) } ?: false
        }

        val clientCount: Int get() = clients.size

        private fun serve(socket: Socket, onText: (String) -> Unit, onGone: (String) -> Unit) {
            val id = UUID.randomUUID().toString()
            var client: Client? = null
            try {
                if (clients.size >= MAX_CLIENTS) return
                socket.soTimeout = 10_000 // handshake deadline (slow-loris guard)
                val input = socket.getInputStream().buffered()
                val output = socket.getOutputStream().buffered()
                if (!handshake(socket, input, output)) return
                socket.soTimeout = 0
                client = Client(socket, input, output).also { clients[id] = it }
                val buffer = StringBuilder()
                var windowStart = System.currentTimeMillis()
                var windowCount = 0
                while (running) {
                    val (opcode, payload, fin) = CollabWire.readFrameWithFin(input) ?: break
                    val now = System.currentTimeMillis()
                    if (now - windowStart > 60_000) {
                        windowStart = now
                        windowCount = 0
                    }
                    if (++windowCount > MAX_MESSAGES_PER_MINUTE) break
                    when (opcode) {
                        CollabWire.OP_PING -> synchronized(client.lock) {
                            client.output.write(CollabWire.encodeFrame(CollabWire.OP_PONG, payload))
                            client.output.flush()
                        }
                        CollabWire.OP_CLOSE -> break
                        CollabWire.OP_TEXT, CollabWire.OP_CONTINUATION -> {
                            buffer.append(String(payload, Charsets.UTF_8))
                            // Reassembled-message cap: continuation frames
                            // are individually capped at 16 MiB but nothing
                            // bounded their total before.
                            if (buffer.length > 16 * 1024 * 1024) break
                            // Only a FIN frame completes a message. The old
                            // dispatch-on-TEXT truncated any message the
                            // client fragmented (large media chunks and
                            // patches), feeding partial JSON to onText.
                            if (fin) {
                                val text = buffer.toString()
                                buffer.clear()
                                runCatching {
                                    val json = JSONObject(text)
                                    if (json.optString("t") == "hello") byPeer[json.optString("from")] = client
                                }
                                onText(text)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // Peer went away mid-frame; cleanup below.
            } finally {
                clients.remove(id)
                byPeer.values.remove(client)
                client?.close()
                runCatching { socket.close() }
                onGone(id)
            }
        }

        private fun handshake(socket: Socket, input: InputStream, output: OutputStream): Boolean {
            val headerBytes = java.io.ByteArrayOutputStream()
            val line = StringBuilder()
            var header = ""
            while (headerBytes.size() < 16384) {
                val byte = input.read()
                if (byte < 0) return false
                headerBytes.write(byte)
                line.append(byte.toChar())
                if (line.endsWith("\r\n\r\n")) {
                    header = line.toString()
                    break
                }
            }
            if (header.isEmpty()) return false
            fun field(name: String): String = header.lineSequence()
                .firstOrNull { it.startsWith(name, ignoreCase = true) }
                ?.substringAfter(':')?.trim().orEmpty()
            val requestLine = header.lineSequence().firstOrNull().orEmpty()
            val room = requestLine.substringAfter("room=", "").substringBefore(' ').substringBefore('&')
                .let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            val key = field("Sec-WebSocket-Key")
            val roomOk = MessageDigest.isEqual(
                room.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8),
            )
            if (key.isEmpty() || !roomOk) {
                output.write("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\n\r\n".toByteArray())
                output.flush()
                return false
            }
            output.write(CollabWire.handshakeResponse(key).toByteArray())
            output.flush()
            return true
        }

        override fun close() {
            running = false
            runCatching { socket.close() }
            clients.values.forEach { runCatching { it.close() } }
            clients.clear()
            byPeer.clear()
            acceptThread?.interrupt()
        }
    }
}

/**
 * LAN auto-discovery (mDNS/NSD): the host advertises `_ruschttcollab._tcp`
 * with the room token + certificate fingerprint as TXT records; guests see
 * nearby hosts and join by tapping one. Best-effort — paste-link joining
 * always remains available.
 */
internal object CollabDiscovery {
    const val TYPE = "_ruschttcollab._tcp."

    class Advertiser(context: Context, private val name: String, private val token: String, private val fingerprint: String?) : Closeable {
        private val manager = runCatching {
            context.getSystemService(android.net.nsd.NsdManager::class.java)
        }.getOrNull()
        private var registration: android.net.nsd.NsdManager.RegistrationListener? = null

        fun start() {
            val mgr = manager ?: return
            val info = android.net.nsd.NsdServiceInfo().apply {
                serviceName = name
                serviceType = TYPE
                setPort(CollabLan.PORT)
                setAttribute("room", token)
                fingerprint?.let { setAttribute("fp", it) }
            }
            val listener = object : android.net.nsd.NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: android.net.nsd.NsdServiceInfo?) {}
                override fun onRegistrationFailed(serviceInfo: android.net.nsd.NsdServiceInfo?, errorCode: Int) {}
                override fun onServiceUnregistered(serviceInfo: android.net.nsd.NsdServiceInfo?) {}
                override fun onUnregistrationFailed(serviceInfo: android.net.nsd.NsdServiceInfo?, errorCode: Int) {}
            }
            registration = listener
            runCatching { mgr.registerService(info, android.net.nsd.NsdManager.PROTOCOL_DNS_SD, listener) }
        }

        override fun close() {
            val mgr = manager ?: return
            registration?.let { runCatching { mgr.unregisterService(it) } }
            registration = null
        }
    }

    @Suppress("DEPRECATION") // legacy resolveService/host: the API-34 callbacks exclude compat (minSdk 26)
    class Browser(context: Context, private val onFound: (name: String, url: String) -> Unit) : Closeable {
        private val manager = runCatching {
            context.getSystemService(android.net.nsd.NsdManager::class.java)
        }.getOrNull()
        private var listener: android.net.nsd.NsdManager.DiscoveryListener? = null
        private val seen = ConcurrentHashMap<String, Boolean>()

        fun start() {
            val mgr = manager ?: return
            val resolveListener = object : android.net.nsd.NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: android.net.nsd.NsdServiceInfo?, errorCode: Int) {}
                override fun onServiceResolved(serviceInfo: android.net.nsd.NsdServiceInfo?) {
                    val info = serviceInfo ?: return
                    val room = info.attributes?.get("room")?.let { String(it, Charsets.UTF_8) } ?: return
                    val fp = info.attributes?.get("fp")?.let { String(it, Charsets.UTF_8) }
                    val host = info.host?.hostAddress ?: return
                    val scheme = if (fp != null) "wss" else "ws"
                    val url = "$scheme://$host:${info.port}/collab?room=$room" + (fp?.let { "#$it" } ?: "")
                    if (seen.putIfAbsent(info.serviceName, true) == null) onFound(info.serviceName, url)
                }
            }
            val discovery = object : android.net.nsd.NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String?) {}
                override fun onDiscoveryStopped(serviceType: String?) {}
                override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
                override fun onServiceFound(serviceInfo: android.net.nsd.NsdServiceInfo?) {
                    runCatching { mgr.resolveService(serviceInfo, resolveListener) }
                }
                override fun onServiceLost(serviceInfo: android.net.nsd.NsdServiceInfo?) {}
            }
            listener = discovery
            runCatching { mgr.discoverServices(TYPE, android.net.nsd.NsdManager.PROTOCOL_DNS_SD, discovery) }
        }

        override fun close() {
            val mgr = manager ?: return
            listener?.let { runCatching { mgr.stopServiceDiscovery(it) } }
            listener = null
        }
    }
}

/** OkHttp WebSocket client used for guests and for the host's outbound
 *  connection to a relay server. */
internal class CollabWsClient(
    private val onText: (String) -> Unit,
    private val onClosed: (String) -> Unit,
) : Closeable {
    private fun baseClient() = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)

    @Volatile private var http: OkHttpClient? = null
    @Volatile private var socket: WebSocket? = null

    fun connect(url: String) {
        // LAN invite links carry the pinned certificate fingerprint after '#'.
        // It is stripped before connecting (fragments are never sent) and the
        // peer certificate must match it exactly — a MITM on the Wi-Fi cannot
        // impersonate the host. Public relay hosts (real certificates) use
        // normal system trust.
        val fingerprint = url.substringAfter('#', "").trim().lowercase()
        val clean = url.substringBefore('#')
        val host = runCatching { java.net.URI(clean).host ?: "" }.getOrDefault("")
        val pin = fingerprint.matches(Regex("[0-9a-f]{64}")) && isPrivateHost(host)
        val client = (if (pin) pinnedClient(fingerprint) else baseClient()).build()
        http = client
        val request = Request.Builder().url(clean).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                onText(text)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                onClosed("Connection closed")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onClosed(t.message ?: "Connection failed")
            }
        })
    }

    fun send(text: String): Boolean = socket?.send(text) ?: false

    override fun close() {
        socket?.close(1000, "bye")
        socket = null
        http?.dispatcher?.executorService?.shutdownNow()
        http?.connectionPool?.evictAll()
        http = null
    }

    private fun isPrivateHost(host: String): Boolean =
        host == "localhost" || host.endsWith(".local") || host.startsWith("10.") ||
            host.startsWith("192.168.") || host.startsWith("127.") ||
            host.matches(Regex("172\\.(1[6-9]|2[0-9]|3[01])\\..*"))

    private fun pinnedClient(fingerprint: String): OkHttpClient.Builder {
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw java.security.cert.CertificateException("client certs not accepted")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw java.security.cert.CertificateException("no cert")
                leaf.checkValidity()
                val actual = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
                    .joinToString("") { "%02x".format(it) }
                if (!MessageDigest.isEqual(actual.toByteArray(), fingerprint.toByteArray())) {
                    throw java.security.cert.CertificateException("certificate fingerprint mismatch")
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ssl = javax.net.ssl.SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), java.security.SecureRandom())
        }
        return baseClient()
            .sslSocketFactory(ssl.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true } // fingerprint pin is the identity on LAN
    }
}

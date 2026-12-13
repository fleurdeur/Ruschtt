package app.absentmotion.ai

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Discord Rich Presence over the Gateway WebSocket (the transport Android
 * RPC apps use: the phone Discord app exposes no local IPC endpoint to
 * other apps, so presence on a phone goes through the gateway with the
 * OAuth access token from Discord sign-in ([DiscordOAuth]), encrypted
 * on-device by [AgentSecrets], never logged or sent anywhere except
 * Discord. There is deliberately no manual account-token field).
 *
 * Independent implementation of Discord's public gateway protocol,
 * following the wire shape proven by established Android gateway clients
 * (e.g. Kizzy): hello (op 10) -> identify (op 2) -> READY -> presence
 * update (op 3), heartbeats (op 1) at the Hello interval with ACK (op 11)
 * zombie detection, and RESUME (op 6) against the Ready event's
 * `resume_gateway_url`/`session_id` after resumable drops instead of
 * re-identifying every time. [status] mirrors the connection state into
 * Settings so a sign-in that Discord rejects is visible instead of
 * silently never showing; it only claims presence is showing after the
 * presence payload was actually queued on a ready socket.
 */
internal object DiscordGateway {
    // Close codes Discord marks "do not reconnect" (auth failed, invalid
    // shard/version/intents): retrying the same identify only hides the
    // problem, so surface it in Settings instead.
    private val NON_RESUMABLE_CLOSE_CODES = setOf(4004, 4010, 4011, 4012, 4013, 4014)

    private const val GATEWAY_URL = "wss://gateway.discord.gg/?v=10&encoding=json"
    private const val GATEWAY_VERSION_QUERY = "?v=10&encoding=json"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    // Heartbeats, reconnect timers and the trailing presence flush share
    // one thread so their ordering stays simple.
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "discord-gateway").apply { isDaemon = true }
    }
    // Token refresh does blocking HTTP (up to ~30s of timeouts); it must
    // never sit on [scheduler] or it would starve heartbeat tasks and
    // Discord would close the connection as a zombie mid-refresh.
    private val refreshExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "discord-token-refresh").apply { isDaemon = true }
    }

    @Volatile private var socket: WebSocket? = null
    @Volatile private var tokenUsed = ""
    @Volatile private var ready = false
    @Volatile private var stopped = true
    @Volatile private var sequence: Long? = null
    // Session state cached from READY, needed to RESUME after a drop.
    @Volatile private var sessionId: String? = null
    @Volatile private var resumeGatewayUrl: String? = null
    @Volatile private var heartbeat: ScheduledFuture<*>? = null
    @Volatile private var reconnect: ScheduledFuture<*>? = null
    @Volatile private var flush: ScheduledFuture<*>? = null
    @Volatile private var backoffSec = 2L
    @Volatile private var lastText = ""
    @Volatile private var lastWireSentAt = 0L
    @Volatile private var pending: JSONObject? = null
    /** True when the live credential is a directly pasted account token
     *  (Kizzy-style) rather than an OAuth Bearer token. */
    @Volatile private var manualMode = false
    @Volatile private var lastAck = true
    // Bumped on every connect() and stop(). Listener/heartbeat callbacks
    // capture the generation they were created for and ignore themselves
    // once superseded — without this, closing the previous socket (e.g.
    // on a reconnect) fires its onClosed into the *new* connection,
    // nulls its reference and cancels its heartbeat in a loop, so the
    // gateway never reaches READY.
    @Volatile private var generation = 0
    // Bumped on every update()/stop() so a token refresh that finishes
    // after the user toggled presence off cannot resurrect the socket.
    @Volatile private var updateGeneration = 0
    @Volatile private var reconnectScheduledForGen = -1

    /** Human-readable connection state for the Settings Discord preview. */
    var status by mutableStateOf("")
        private set

    private fun updateStatus(text: String) {
        status = text
    }

    private fun resumeEligible(): Boolean =
        !sessionId.isNullOrBlank() && !resumeGatewayUrl.isNullOrBlank() && sequence != null

    private fun clearSession() {
        sessionId = null
        resumeGatewayUrl = null
    }

    /**
     * Shows [details]/[state] through the gateway when the user is signed
     * in with Discord. Identical repeats are de-duplicated; changed text
     * inside Discord's 15s presence rate limit is queued for a trailing
     * flush instead of being dropped; [force] (settings Apply/toggle)
     * bypasses both. Does nothing without an OAuth sign-in — there is no
     * manual account-token path.
     */
    fun update(context: Context, details: String, state: String?, startMs: Long, force: Boolean = false, clientId: String = "") {
        val appCtx = context.applicationContext
        // Direct token sign-in (Kizzy-style) wins over OAuth when present:
        // no developer portal, no scopes, no expiry refresh dance.
        val manualToken = runCatching { DiscordOAuth.manualToken(appCtx) }.getOrDefault("")
        val oauthAccess = if (manualToken.isBlank()) {
            runCatching { AgentSecrets.readSlot(appCtx, DiscordOAuth.ACCESS_SLOT) }.getOrDefault("")
        } else ""
        manualMode = manualToken.isNotBlank()
        if (manualToken.isBlank() && oauthAccess.isBlank()) {
            stop()
            updateStatus("")
            return
        }
        // Automatic scope check (OAuth only): never identify with a token
        // Discord did not grant the presence scope to (Settings offers
        // Reconnect). Direct account tokens need no scopes.
        if (manualToken.isBlank() && !DiscordOAuth.presenceScopeGranted(appCtx)) {
            updateStatus("Missing Discord presence permission — tap Reconnect Discord")
            stop()
            return
        }
        val myUpdate = ++updateGeneration
        val activity = JSONObject()
            .put("name", "Ruschtt")
            .put("type", 0)
        details.take(128).takeIf { it.isNotBlank() }?.let { activity.put("details", it) }
        // The application id ties the activity to the Discord app so
        // Discord renders its icon/name (the social-layer presence model).
        // Always the effective (build-embedded) id — Settings may be blank.
        // Snowflakes are JSON strings on the gateway: sending a bare
        // number makes Discord drop the application attribution.
        DiscordOAuth.effectiveClientId(clientId).trim().takeIf { it.isNotBlank() }
            ?.let { activity.put("application_id", it) }
        if (!state.isNullOrBlank()) activity.put("state", state.take(128))
        // Discord timestamps are epoch milliseconds — the same start the
        // Settings preview counts elapsed from.
        val now = System.currentTimeMillis()
        if (startMs in 1..now) activity.put("timestamps", JSONObject().put("start", startMs))
        // Always keep the newest activity pending first: READY/RESUMED
        // and the trailing flush below all send whatever is latest.
        pending = activity
        val text = details + "\n" + (state ?: "")
        if (!force && text == lastText && ready && lastWireSentAt > 0L && now - lastWireSentAt < 60_000) return
        if (!force && ready && lastWireSentAt > 0L && now - lastWireSentAt < 15_000) {
            // Rate limited: remember the text and flush when the window
            // opens rather than losing this update entirely.
            lastText = text
            scheduleFlush()
            return
        }
        lastText = text
        if (manualToken.isNotBlank()) {
            val resume = resumeEligible() && manualToken == tokenUsed
            if (manualToken != tokenUsed || socket == null) connect(manualToken, resume)
            else if (ready) sendPresenceNow()
            return
        }
        val expiresAt = runCatching {
            AgentSecrets.readSlot(appCtx, DiscordOAuth.EXPIRES_SLOT).toLongOrNull()
        }.getOrNull() ?: 0L
        val fresh = expiresAt == 0L || now + 60_000 < expiresAt
        if (fresh) {
            val wire = "Bearer $oauthAccess"
            // A changed token starts a new session; the same token after
            // a drop resumes the cached one.
            val resume = resumeEligible() && wire == tokenUsed
            if (wire != tokenUsed || socket == null) connect(wire, resume) else if (ready) sendPresenceNow()
        } else {
            // Expired: refresh off the heartbeat thread, then connect. If
            // the refresh fails there is no fallback credential — stay
            // silent (an expired token must never be sent dead), and say
            // so in Settings.
            val effectiveId = DiscordOAuth.effectiveClientId(clientId)
            refreshExecutor.execute {
                // Superseded by a newer update, or presence was turned
                // off / signed out while queued: don't spend a refresh.
                if (myUpdate != updateGeneration) return@execute
                val refreshed = runCatching {
                    DiscordOAuth.validAccessTokenBlocking(appCtx, effectiveId)
                }.getOrNull()
                if (myUpdate != updateGeneration) return@execute
                if (!refreshed.isNullOrBlank()) {
                    val wire = "Bearer $refreshed"
                    if (wire != tokenUsed || socket == null) connect(wire, resume = false)
                    else if (ready) sendPresenceNow()
                } else {
                    updateStatus("Discord sign-in expired — tap Reconnect Discord")
                }
            }
        }
    }

    /** Forgets the activity and closes the gateway connection. */
    fun clear() {
        lastText = ""
        pending = null
        stop(clearPresence = true)
    }

    fun stop() = stop(clearPresence = false)

    private fun stop(clearPresence: Boolean) {
        if (clearPresence) updateStatus("")
        updateGeneration++
        generation++ // orphan the closing socket's callbacks
        stopped = true
        ready = false
        runCatching { heartbeat?.cancel(false) }
        heartbeat = null
        runCatching { reconnect?.cancel(false) }
        reconnect = null
        runCatching { flush?.cancel(false) }
        flush = null
        val ws = socket
        socket = null
        tokenUsed = ""
        lastWireSentAt = 0L
        // Closing with 1000 invalidates the server session, so there is
        // nothing left to resume.
        clearSession()
        sequence = null
        if (ws != null) {
            if (clearPresence) {
                runCatching { ws.send(presencePayload(null)) }
            }
            runCatching { ws.close(1000, "ruschtt") }
        }
    }

    private fun scheduleFlush() {
        if (stopped) return
        val delayMs = (lastWireSentAt + 15_000L - System.currentTimeMillis()).coerceIn(0L, 15_000L)
        runCatching {
            flush?.cancel(false)
            flush = scheduler.schedule({
                if (!stopped && ready) sendPresenceNow()
            }, delayMs, TimeUnit.MILLISECONDS)
        }
    }

    private fun connect(token: String, resume: Boolean) {
        val gen = ++generation
        stopped = false
        tokenUsed = token
        ready = false
        val canResume = resume && resumeEligible()
        if (!canResume) clearSession()
        updateStatus(if (canResume) "Reconnecting to Discord…" else "Connecting to Discord…")
        runCatching { heartbeat?.cancel(false) }
        heartbeat = null
        runCatching { reconnect?.cancel(false) }
        reconnect = null
        runCatching { flush?.cancel(false) }
        flush = null
        val old = socket
        socket = null
        if (old != null) runCatching { old.close(1000, "ruschtt reconnect") }
        val url = if (canResume) {
            resumeGatewayUrl!!.trimEnd('/') + GATEWAY_VERSION_QUERY
        } else {
            GATEWAY_URL
        }
        val request = Request.Builder()
            .url(url)
            .build()
        val ws = runCatching {
            client.newWebSocket(request, object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (webSocket === socket && gen == generation) {
                        handle(webSocket, text, token, gen)
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (webSocket === socket && gen == generation) {
                        onSocketDead(gen, token, response?.code, null)
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (webSocket === socket && gen == generation) {
                        onSocketDead(gen, token, null, code)
                    }
                }
            })
        }.getOrNull()
        socket = ws
        if (ws == null) scheduleReconnect(gen, token, resume = false)
    }

    private fun scheduleReconnect(gen: Int, token: String, resume: Boolean, minDelaySec: Long = 0L) {
        if (stopped || tokenUsed != token || gen != generation) return
        // A zombie heartbeat close and the resulting onClosed both report
        // the same death; only schedule once per generation.
        if (reconnectScheduledForGen == gen) return
        reconnectScheduledForGen = gen
        ready = false
        updateStatus("Reconnecting to Discord…")
        runCatching { heartbeat?.cancel(false) }
        heartbeat = null
        val delay = maxOf(backoffSec, minDelaySec)
        backoffSec = (backoffSec * 2).coerceAtMost(60L)
        runCatching {
            reconnect?.cancel(false)
            reconnect = scheduler.schedule({
                if (reconnectScheduledForGen == gen) reconnectScheduledForGen = -1
                if (!stopped && tokenUsed == token && gen == generation) connect(token, resume)
            }, delay, TimeUnit.SECONDS)
        }
    }

    private fun onSocketDead(gen: Int, token: String, httpCode: Int?, closeCode: Int?) {
        if (gen != generation) return
        socket = null
        ready = false
        runCatching { heartbeat?.cancel(false) }
        heartbeat = null
        // HTTP failure instead of a gateway close: a 401/403 on upgrade
        // means Discord rejected the token itself — retrying hides it.
        if (httpCode == 401 || httpCode == 403) {
            stopped = true
            clearSession()
            sequence = null
            updateStatus(
                if (manualMode) "Discord rejected your token — paste a fresh token"
                else "Discord rejected the sign-in token — tap Reconnect Discord"
            )
            return
        }
        // Non-resumable gateway closes (auth failed, bad intents/version):
        // surface them instead of retrying the same identify forever.
        if (closeCode in NON_RESUMABLE_CLOSE_CODES) {
            stopped = true
            clearSession()
            sequence = null
            updateStatus(
                when (closeCode) {
                    4004 -> if (manualMode) "Discord rejected your token — paste a fresh token"
                        else "Discord rejected the sign-in token — tap Reconnect Discord"
                    4013, 4014 -> "Discord rejected the presence request — tap Reconnect Discord"
                    else -> "Discord closed the presence connection ($closeCode) — tap Reconnect Discord"
                }
            )
            return
        }
        // 4007 (invalid seq on resume) must start a brand-new session.
        if (closeCode == 4007) clearSession()
        val resume = resumeEligible() && closeCode != 4007
        val minDelay = if (httpCode == 429 || closeCode == 4008) 30L else 0L
        scheduleReconnect(gen, token, resume, minDelay)
    }

    private fun handle(webSocket: WebSocket, text: String, token: String, gen: Int) {
        val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
        val op = msg.optInt("op", -1)
        val s = msg.optLong("s", -1L)
        if (s >= 0) sequence = s
        when (op) {
            10 -> { // Hello: heartbeat interval, then resume or identify.
                val interval = msg.optJSONObject("d")?.optLong("heartbeat_interval", 41_250L) ?: 41_250L
                startHeartbeat(webSocket, gen, token, interval)
                if (resumeEligible()) resumeSession(webSocket, token) else identify(webSocket, token)
            }
            0 -> when (msg.optString("t")) {
                "READY" -> {
                    val d = msg.optJSONObject("d")
                    sessionId = d?.optString("session_id")?.takeIf { it.isNotBlank() }
                    resumeGatewayUrl = d?.optString("resume_gateway_url")?.takeIf { it.isNotBlank() }
                    onSessionReady()
                }
                "RESUMED" -> onSessionReady()
                else -> Unit
            }
            1 -> sendHeartbeatNow(webSocket, markPending = false) // Server-requested heartbeat: answer now.
            11 -> lastAck = true // Heartbeat ACK.
            // Server wants us back immediately: close with the resumable
            // 4000 (1000 would invalidate the session) and let onClosed
            // drive a RESUME reconnect.
            7 -> runCatching { webSocket.close(4000, "reconnect") }
            9 -> { // Invalid session: d=true may resume in place, d=false is dead.
                if (msg.optBoolean("d", false) && resumeEligible()) {
                    resumeSession(webSocket, token)
                } else {
                    clearSession()
                    sequence = null
                    runCatching { webSocket.close(4000, "invalid session") }
                }
            }
        }
    }

    private fun onSessionReady() {
        ready = true
        backoffSec = 2L
        reconnectScheduledForGen = -1
        // Only claim success in Settings once the presence payload is
        // actually queued on the ready socket.
        val showing = pending != null && sendPresenceNow()
        updateStatus(
            when {
                showing -> "Showing on your Discord profile"
                pending != null -> "Connected to Discord — presence retrying"
                else -> "Connected to Discord"
            }
        )
    }

    private fun sendHeartbeatNow(webSocket: WebSocket, markPending: Boolean) {
        if (markPending) lastAck = false
        runCatching {
            val payload = JSONObject().put("op", 1)
            val seq = sequence
            if (seq != null) payload.put("d", seq) else payload.put("d", JSONObject.NULL)
            webSocket.send(payload.toString())
        }
    }

    private fun startHeartbeat(webSocket: WebSocket, gen: Int, token: String, intervalMs: Long) {
        runCatching { heartbeat?.cancel(false) }
        // Full Hello interval between heartbeats (Discord tolerates
        // sending early, but the plain interval is the proven cadence).
        val period = intervalMs.coerceAtLeast(5_000L)
        lastAck = true
        heartbeat = scheduler.scheduleWithFixedDelay({
            if (gen != generation || webSocket !== socket) {
                // Superseded heartbeat: connect()/startHeartbeat() cancel
                // this future, so just skip this tick.
                return@scheduleWithFixedDelay
            }
            if (!lastAck) {
                // Zombie connection (missed ACK): terminate with a
                // resumable code (not 1000/1001) and reconnect/resume.
                // onSocketDead is de-duplicated against the onClosed
                // that this close also produces.
                runCatching { webSocket.close(4009, "heartbeat ack missed") }
                onSocketDead(gen, token, null, 4009)
                return@scheduleWithFixedDelay
            }
            sendHeartbeatNow(webSocket, markPending = true)
        }, 400, period, TimeUnit.MILLISECONDS)
    }

    private fun identify(webSocket: WebSocket, token: String) {
        // Minimal shape proven by established Android gateway clients
        // (Kizzy): capabilities 65, no compression, large_threshold 100,
        // and only the os/browser/device connection properties. No
        // intents block — this session sends presence and receives no
        // guild events. The "Bearer " OAuth token selects the
        // social-layer presence session type.
        // Direct account tokens identify exactly like Kizzy's proven shape
        // (desktop-client properties); OAuth Bearer keeps Ruschtt's own.
        val properties = if (manualMode) {
            JSONObject()
                .put("os", "Windows")
                .put("browser", "Discord Client")
                .put("device", "ktor")
        } else {
            JSONObject()
                .put("os", "Android")
                .put("browser", "Ruschtt")
                .put("device", "Ruschtt")
        }
        val payload = JSONObject()
            .put("op", 2)
            .put(
                "d", JSONObject()
                    .put("token", token)
                    .put("capabilities", 65)
                    .put("compress", false)
                    .put("large_threshold", 100)
                    .put("properties", properties),
            )
        runCatching { webSocket.send(payload.toString()) }
    }

    private fun resumeSession(webSocket: WebSocket, token: String) {
        val payload = JSONObject()
            .put("op", 6)
            .put(
                "d", JSONObject()
                    .put("token", token)
                    .put("session_id", sessionId ?: "")
                    .put("seq", sequence ?: 0L),
            )
        runCatching { webSocket.send(payload.toString()) }
    }

    private fun presencePayload(activity: JSONObject?): String {
        val activities = JSONArray()
        if (activity != null) activities.put(activity)
        // Kizzy shape: afk=true with since = session start (ms) — the
        // combination Discord renders most reliably for custom presence.
        val since = activity?.optJSONObject("timestamps")?.optLong("start", 0L)?.takeIf { it > 0 }
            ?: System.currentTimeMillis()
        return JSONObject()
            .put("op", 3)
            .put(
                "d", JSONObject()
                    .put("since", since)
                    .put("activities", activities)
                    .put("status", "online")
                    .put("afk", true),
            )
            .toString()
    }

    /** Queues the latest pending activity; true only if actually sent. */
    private fun sendPresenceNow(): Boolean {
        val ws = socket ?: return false
        if (!ready) return false
        val activity = pending ?: return false
        val ok = runCatching { ws.send(presencePayload(activity)) }.getOrDefault(false)
        if (ok) lastWireSentAt = System.currentTimeMillis()
        return ok
    }
}

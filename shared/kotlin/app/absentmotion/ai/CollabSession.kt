package app.absentmotion.ai

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.absentmotion.model.XmlNode
import app.absentmotion.model.mapMediaUris
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal enum class CollabRole { Editor, Viewer }

internal enum class CollabMode { Off, Hosting, Guest }

internal data class CollabPeer(
    val id: String,
    val name: String,
    val role: CollabRole,
    val frame: Int = 0,
    val selectedId: Long? = null,
    val isHost: Boolean = false,
    val selectedLabel: String = "",
) {
    val color: Int get() = CollabColors[((id.hashCode() and 0x7FFFFFFF) % CollabColors.size)]
}

internal val CollabColors = listOf(0xFF7C6CF0.toInt(), 0xFF3FA7A3.toInt(), 0xFFE2703A.toInt(), 0xFFD6498B.toInt(), 0xFF5E9B47.toInt(), 0xFF3A86C8.toInt(), 0xFFC8A13A.toInt(), 0xFF8B5CF6.toInt())

/**
 * Realtime collab session. The host phone is the authority: it owns the
 * revision counter, enforces Editor/Viewer roles, and re-broadcasts accepted
 * patches. Guests apply only host-accepted patches, so concurrent edits
 * converge on the host order instead of diverging. Everything (layers,
 * effects, keyframes, easing, order) rides inside scene-XML patches; media
 * files transfer by content hash ahead of the patch that references them.
 *
 * Transports are pluggable: the built-in LAN WebSocket server, or any
 * dumb room relay (see server/collab-relay) for internet sessions.
 */
internal object CollabSession {
    var mode by mutableStateOf(CollabMode.Off)
        private set
    var status by mutableStateOf("")
    var roomUrl by mutableStateOf("")
    var selfName by mutableStateOf("")
    var selfRole by mutableStateOf(CollabRole.Editor)
    var peers by mutableStateOf<List<CollabPeer>>(emptyList())
    var rev by mutableStateOf(0L)
        private set

    /** Host project facts from scene.info (title/size/fps/duration). */
    var projectInfo by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    private val selfId = UUID.randomUUID().toString()
    @Volatile private var hostId: String? = null
    @Volatile private var uplink: ((String?, String) -> Boolean)? = null
    /** Apply-chain base: last scene this session has applied or sent, the
     *  input XML for the next remote patch application. May run ahead of
     *  the editor while a remote apply is queued in the panel. */
    @Volatile private var syncBaseXml: String? = null
    /** Editor baseline: last scene known to match the editor's document
     *  (set on local sends and by noteApplied once the panel adopts a
     *  remote scene). Local edits diff against this — never against a
     *  remote scene the editor has not adopted yet, which previously
     *  made the watcher re-emit the just-applied remote state back as a
     *  reverting local edit (the simultaneous-drag jitter). */
    @Volatile private var editorBaseXml: String? = null
    /** Bumped (under syncLock) whenever noteApplied advances the editor
     *  baseline, so an onLocalXml in flight while the panel adopts a
     *  remote scene can tell its diff is now stale and drop it instead
     *  of sending a revert. */
    private val editorGen = AtomicLong(0)
    /** Monotonic per-sender sequence for guest patches. Guest local sends
     *  no longer advance the authoritative [rev] (the host owns it):
     *  previously the guest's optimistic rev equalled the host's
     *  concurrent rev, so the guest dropped the host's patch as
     *  already-seen (rev <= rev) and the sides diverged until a
     *  full-order patch clobbered a layer back and forth. */
    private val sendSeq = AtomicLong(0)
    @Volatile private var stopped = true

    /** Set by the panel: applies a remote scene XML to the editor.
     *  [authoritative] deliveries (welcome/full resync) replace the
     *  editor document wholesale; patch deliveries are rebased onto the
     *  editor's current document by the panel so an in-progress local
     *  drag is not overwritten mid-gesture. */
    @Volatile var onApplyRemote: ((String, Boolean) -> Unit)? = null

    private val peerRoles = ConcurrentHashMap<String, CollabRole>()
    private val peerNames = ConcurrentHashMap<String, String>()
    private val uriToSha = ConcurrentHashMap<String, String>()
    private val ackLatches = ConcurrentHashMap<String, CountDownLatch>()

    private class ReceivingStream(val out: FileOutputStream, val digest: MessageDigest, val from: String) {
        var bytes: Long = 0
    }

    private val receiving = ConcurrentHashMap<String, ReceivingStream>()
    private val receivingLock = Any()

    /** Shas with a media stream currently being sent by this device, so a
     *  need-response and a stamp-offer for the same file cannot interleave
     *  two copies into one receiver stream. */
    private val sendingShas = ConcurrentHashMap.newKeySet<String>()
    private val mediaSizes = ConcurrentHashMap<String, Long>()
    private val mediaExts = ConcurrentHashMap<String, String>()

    /** Serializes revision/base-map mutations: local-edit flushes (IO
     *  threads), patch acceptance and op application (transport threads)
     *  all move [rev], [syncBaseXml] and [editorBaseXml] together, and
     *  must not interleave. */
    private val syncLock = Any()

    /** Media shas already offered to the room this session. Without this,
     *  the host re-sent every project file on every edit (its editor XML
     *  never carries collabSha), truncating in-flight transfers. */
    private val offeredShas = ConcurrentHashMap.newKeySet<String>()

    /** "from@rev" of guest patches the host has accepted, so a duplicate
     *  delivery is dropped instead of being re-applied over newer state. */
    private val seenGuestPatches = ConcurrentHashMap.newKeySet<String>()

    /** Patches/ops buffered until their media arrives, in arrival order.
     *  A single slot lost every patch but the latest while waiting, and
     *  applying only the latest against an older base lost layers that
     *  were added in the dropped intermediate patch. */
    private val pendingPatches = mutableListOf<JSONObject>()
    private val pendingOps = mutableListOf<JSONObject>()

    // --- message authentication (HMAC-SHA256 over the room key) ---
    // Every outbound frame is signed; inbound frames with a bad signature or
    // a replayed nonce are dropped before any dispatch. This holds even on
    // plaintext LAN layouts and through the dumb relay: knowing the room
    // code is required to forge a patch, presence or media chunk.
    @Volatile private var hmacKey: ByteArray? = null
    private val seenNonces = Collections.synchronizedSet(LinkedHashSet<String>())

    private fun deriveKey(material: String): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(("ruschtt-collab-v1:" + material).toByteArray(Charsets.UTF_8))
    }

    private fun sign(text: String): String {
        val key = hmacKey ?: return text
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return text
        val nonce = UUID.randomUUID().toString()
        json.put("nonce", nonce)
        val body = json.toString()
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        val sig = mac.doFinal(body.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        json.put("sig", sig)
        return json.toString()
    }

    private fun verify(text: String): Boolean {
        val key = hmacKey ?: return true
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return false
        val sig = json.optString("sig")
        val nonce = json.optString("nonce")
        if (sig.isEmpty() || nonce.isEmpty()) return false
        val body = JSONObject()
        for (field in json.keys()) {
            if (field != "sig") body.put(field, json.get(field))
        }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        val expected = mac.doFinal(body.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val ok = MessageDigest.isEqual(expected.toByteArray(Charsets.US_ASCII), sig.toByteArray(Charsets.US_ASCII))
        if (!ok) return false
        synchronized(seenNonces) {
            if (!seenNonces.add(nonce)) return false
            if (seenNonces.size > 4096) {
                val iter = seenNonces.iterator()
                repeat(1024) { if (iter.hasNext()) { iter.next(); iter.remove() } }
            }
        }
        return true
    }

    /** Signed uplink used by every send path. Returns false only when the
     *  transport refused the frame (e.g. OkHttp's outgoing queue is full
     *  during a media flood — send() returning false there previously
     *  dropped media chunks silently and the receiver discarded the
     *  whole file on digest mismatch). [patient] sends retry briefly so
     *  the queue can drain; presence passes false so it never stalls the
     *  UI thread it is called from. */
    private fun emit(target: String?, text: String, patient: Boolean = true): Boolean {
        val up = uplink ?: return false
        val signed = sign(text)
        if (!patient) return runCatching { up.invoke(target, signed) }.getOrDefault(false)
        var attempt = 0
        while (attempt < 60) {
            if (runCatching { up.invoke(target, signed) }.getOrDefault(false)) return true
            attempt++
            try {
                Thread.sleep(10)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return false
    }

    private val isHost: Boolean get() = mode == CollabMode.Hosting

    // ---------- lifecycle ----------

    fun startHosting(url: String, name: String, initialXml: String, send: (String?, String) -> Boolean, keyMaterial: String = "") {
        reset()
        mode = CollabMode.Hosting
        stopped = false
        selfName = name
        selfRole = CollabRole.Editor
        hostId = selfId
        roomUrl = url
        uplink = send
        hmacKey = deriveKey(keyMaterial.ifBlank { roomOf(url) })
        syncBaseXml = initialXml
        editorBaseXml = initialXml
        rev = 0
        projectInfo = runCatching { CollabSync.sceneInfo(initialXml) }.getOrDefault(emptyMap())
        peers = listOf(CollabPeer(selfId, name, CollabRole.Editor, isHost = true))
        status = "Hosting — share the room link"
        emit(null, helloJson(host = true))
    }

    fun startGuest(url: String, name: String, send: (String?, String) -> Boolean, keyMaterial: String = "") {
        reset()
        mode = CollabMode.Guest
        stopped = false
        selfName = name
        selfRole = CollabRole.Editor
        roomUrl = url
        uplink = send
        hmacKey = deriveKey(keyMaterial.ifBlank { roomOf(url) })
        status = "Joining…"
        emit(null, helloJson(host = false))
    }

    fun stop() {
        stopped = true
        mode = CollabMode.Off
        uplink = null
        peers = emptyList()
        status = ""
        roomUrl = ""
        rev = 0
        syncBaseXml = null
        editorBaseXml = null
        synchronized(pendingPatches) { pendingPatches.clear() }
        synchronized(pendingOps) { pendingOps.clear() }
        offeredShas.clear()
        sendingShas.clear()
        seenGuestPatches.clear()
        peerRoles.clear()
        peerNames.clear()
    }

    private fun roomOf(url: String): String =
        url.substringAfter("room=", "").substringBefore('&').substringBefore('#').substringBefore(' ')

    private fun reset() {
        synchronized(seenNonces) { seenNonces.clear() }
        hmacKey = null
        peerRoles.clear()
        peerNames.clear()
        ackLatches.clear()
        receiving.values.forEach { runCatching { it.out.close() } }
        receiving.clear()
        sendingShas.clear()
        sendSeq.set(0)
        syncBaseXml = null
        editorBaseXml = null
        mediaExts.clear()
        mediaSizes.clear()
        synchronized(pendingPatches) { pendingPatches.clear() }
        synchronized(pendingOps) { pendingOps.clear() }
        offeredShas.clear()
        seenGuestPatches.clear()
    }

    /** Called by the transports when the socket dies. */
    fun transportClosed(message: String) {
        if (stopped) return
        status = message
    }

    /** The panel reports the scene XML it just applied remotely, so the next
     *  local-change check does not echo it back as a new edit. Advances
     *  BOTH bases: the adopted editor document (possibly a rebase that
     *  preserved in-progress local edits) is the new apply-chain state. */
    fun noteApplied(xml: String) {
        synchronized(syncLock) {
            editorBaseXml = xml
            syncBaseXml = xml
            editorGen.incrementAndGet()
        }
    }

    /** Last scene known to match the editor document (watcher echo guard). */
    fun syncedEditorXml(): String? = synchronized(syncLock) { editorBaseXml }

    /** Rebases the pending remote scene onto the editor's current
     *  document: the diff from the editor baseline to the session's
     *  apply-chain base is merged on top of [current], so layers the
     *  remote changed win (last-writer-wins per layer) while the user's
     *  in-progress local edits to other layers survive the adopt instead
     *  of being overwritten by the older snapshot applied here when the
     *  patch arrived. Media stamping (file IO, possible guest ack wait)
     *  runs outside syncLock. */
    fun rebaseRemoteOnto(context: Context, current: String): String {
        val (base, applied) = synchronized(syncLock) { editorBaseXml to syncBaseXml }
        if (applied == null) return current
        if (base == null || base == applied || current == base) return applied
        val stamped = runCatching { stampMedia(context, current) }.getOrDefault(current)
        synchronized(syncLock) {
            if (stamped == editorBaseXml) return applied
            val patch = CollabSync.diff(base, applied)
            return applyPatchLocal(context, stamped, patch)
        }
    }

    // ---------- local edits ----------

    /** Debounced by the panel. Sends media first (hash-addressed), then the
     *  layer patch. No-op when the scene matches what we last synced. */
    fun onLocalXml(context: Context, xml: String) {
        if (stopped || mode == CollabMode.Off) return
        if (selfRole == CollabRole.Viewer && !isHost) {
            status = "Viewer — ask the host to make you an editor"
            return
        }
        val gen0 = editorGen.get()
        synchronized(syncLock) {
            // Guest before welcome: no authoritative baseline yet, and a
            // stale baseline from a previous session must never be diffed
            // against (reset() now clears both bases on (re)join).
            val base = editorBaseXml ?: return
            if (xml == base) return
        }
        try {
            // Media stamping/offering does file IO (and, for a guest, waits
            // for the host ack), so it stays outside syncLock; the
            // revision/base update below re-reads the base under the lock
            // in case a remote patch landed meanwhile.
            val stamped = stampMedia(context, xml)
            synchronized(syncLock) {
                // The panel adopted a remote scene while we were stamping:
                // [stamped] diffs against the pre-adopt editor state and
                // would send the remote change back as a local revert.
                // Drop it; the watcher re-flushes the fresh editor state,
                // which diffs cleanly against the adopted baseline.
                if (editorGen.get() != gen0) return
                val base = editorBaseXml ?: return
                if (stamped == base) return
                val patch = CollabSync.diff(base, stamped)
                editorBaseXml = stamped
                // Advance the apply chain only when no remote scene is
                // queued ahead of the editor; otherwise syncBaseXml stays
                // the remote state and the panel's rebase merges the two.
                if (syncBaseXml == base) syncBaseXml = stamped
                projectInfo = runCatching { CollabSync.sceneInfo(stamped) }.getOrDefault(projectInfo)
                if (isHost) {
                    rev++
                    val msg = JSONObject()
                        .put("t", "patch")
                        .put("from", selfId)
                        .put("rev", rev)
                        .put("seq", rev)
                        .put("base", rev - 1)
                        .put("via", true)
                        .put("patch", patchJson(patch))
                    emit(null, msg.toString())
                } else {
                    // Guests do NOT advance the authoritative rev: the host
                    // assigns the next one when it accepts (and transforms)
                    // this patch. A per-sender seq carries ordering/dedupe.
                    val seq = sendSeq.incrementAndGet()
                    val msg = JSONObject()
                        .put("t", "patch")
                        .put("from", selfId)
                        .put("rev", seq)
                        .put("seq", seq)
                        .put("base", rev)
                        .put("via", false)
                        .put("patch", patchJson(patch))
                    emit(hostId, msg.toString())
                }
            }
        } catch (e: Exception) {
            status = "Collab sync failed: ${e.message}"
        }
    }

    /** Ensures every media node (top-level or nested in a group) has a
     *  collabSha and its file has been offered to the room. Each sha is
     *  offered once per session — [forceOffer] (a guest just joined)
     *  re-offers so the newcomer receives pre-existing media too. Newly
     *  added media is therefore pushed to already-joined guests from the
     *  ordinary local-edit flush, before the patch that references it. */
    private fun stampMedia(context: Context, xml: String, forceOffer: Boolean = false): String {
        var stamped = xml
        for (media in CollabSync.allMediaNodes(xml)) {
            val uri = media["uri"] ?: continue
            var sha = media["collabSha"] ?: uriToSha[uri]
            var staged: File? = null
            if (sha == null) {
                val copy = stageFromUri(context, uri) ?: continue
                val digest = runCatching { sha256File(copy) }.getOrNull()
                if (digest == null) {
                    copy.delete()
                    continue
                }
                sha = digest
                uriToSha[uri] = digest
                staged = copy
            }
            val knownSha = sha
            var file = findStored(context, knownSha)
            if (file == null) {
                // Store from the copy staged for hashing, or stage once more
                // when the sha came from the node/cache. (The old code used
                // `stageFromUri(...)?.also { renameStored(...) }` here:
                // also{} returns the STAGED tmp, which the rename had just
                // moved/deleted, so sendMedia opened a vanished
                // collab-stage-*.tmp — the exact ENOENT shown to the user —
                // after a wasteful second full copy.)
                val copy = staged ?: stageFromUri(context, uri)
                if (copy != null) {
                    if (staged != null) {
                        file = renameStored(context, copy, knownSha, media)
                        staged = null
                    } else {
                        // Never store/serve content under a sha it does not
                        // hash to (stale node sha vs changed source file).
                        val actual = runCatching { sha256File(copy) }.getOrNull()
                        if (actual == knownSha) {
                            file = renameStored(context, copy, knownSha, media)
                        } else {
                            copy.delete()
                        }
                    }
                }
            }
            staged?.delete()
            if (file != null && uriToSha[knownSha] == null) uriToSha[knownSha] = knownSha
            if (media["collabSha"] == null) {
                stamped = CollabSync.withMediaUris(stamped) { node ->
                    if (node["uri"] == uri && node["collabSha"] == null) node.with("collabSha", knownSha) else null
                }
            }
            if (file != null && (media["collabSha"] == null || forceOffer)) {
                val firstOffer = offeredShas.add(knownSha)
                if ((forceOffer || firstOffer) && !sendMedia(context, file, knownSha, media)) {
                    // Transfer failed (transport refused a chunk / receiver
                    // aborted): unmark so the next local edit retries
                    // instead of guests waiting forever on buffered patches.
                    offeredShas.remove(knownSha)
                }
            }
        }
        return stamped
    }

    private fun sendMedia(context: Context, file: File, sha: String, media: XmlNode): Boolean {
        if (!file.isFile) return false
        val latch = CountDownLatch(1)
        ackLatches[sha] = latch
        val ok = streamMediaFile(
            null, sha, file,
            media["type"] ?: "application/octet-stream",
            media["filename"] ?: file.name,
        )
        if (!isHost) runCatching { latch.await(10, TimeUnit.SECONDS) }
        ackLatches.remove(sha)
        return ok
    }

    /** Streams one already-stored file to [target] (null = whole room) as
     *  mediaBegin/chunk/end. Chunks are 256 KiB of file bytes (about
     *  350 KiB of base64 JSON — well under the relay's 4 MiB message cap
     *  and the LAN frame caps) paced to ~40 chunks/s so a fast local disk
     *  cannot outrun the 4000-messages/minute room/relay rate limits or
     *  OkHttp's outgoing queue, whose send()==false was previously
     *  ignored and silently dropped chunks mid-file (receiver then
     *  discarded the whole transfer on digest mismatch). A chunk the
     *  transport keeps refusing aborts cleanly instead of leaving the
     *  receiver's .part stream dangling open. Runs on the caller's IO /
     *  transport thread; never call from the UI thread. */
    private fun streamMediaFile(target: String?, sha: String, file: File, mime: String, name: String): Boolean {
        if (!file.isFile) return false
        if (!sendingShas.add(sha)) return true // identical transfer already in flight
        fun frame(t: String): JSONObject {
            val json = JSONObject().put("t", t).put("from", selfId).put("sha", sha)
            target?.let { json.put("to", it) }
            return json
        }
        try {
            var sent = emit(
                target,
                frame("mediaBegin").put("size", file.length()).put("mime", mime).put("name", name).toString(),
            )
            if (sent) {
                file.inputStream().use { input ->
                    val buffer = ByteArray(256 * 1024)
                    var lastChunkAt = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n <= 0) break
                        val wait = 25L - (System.currentTimeMillis() - lastChunkAt)
                        if (lastChunkAt > 0L && wait > 0L) Thread.sleep(wait)
                        lastChunkAt = System.currentTimeMillis()
                        val data = Base64.encodeToString(buffer.copyOf(n), Base64.NO_WRAP)
                        var delivered = emit(target, frame("mediaChunk").put("data", data).toString())
                        var tries = 0
                        while (!delivered && tries++ < 8) {
                            Thread.sleep(25)
                            delivered = emit(target, frame("mediaChunk").put("data", data).toString())
                        }
                        if (!delivered) {
                            sent = false
                            break
                        }
                    }
                }
            }
            emit(target, frame(if (sent) "mediaEnd" else "mediaAbort").toString())
            return sent
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return false
        } catch (e: Exception) {
            runCatching { emit(target, frame("mediaAbort").toString()) }
            return false
        } finally {
            sendingShas.remove(sha)
        }
    }

    fun sendPresence(frame: Int, selectedId: Long?, selectedLabel: String = "") {
        if (stopped || mode == CollabMode.Off) return
        // Non-patient: called from the panel's Main-thread watcher; a
        // dropped presence frame is replaced by the next one anyway.
        emit(null, JSONObject().put("t", "presence").put("from", selfId)
            .put("name", selfName).put("role", selfRole.name)
            .put("frame", frame).put("sel", selectedId ?: -1).put("sellabel", selectedLabel).toString(), patient = false)
    }

    /** Guest -> host explicit edit operation. The host applies it to its own
     *  scene (role-checked) and rebroadcasts the resulting patch, so guests
     *  always converge on host state. Ops: layer.add / layer.set /
     *  layer.delete / layer.select / scene.change. */
    fun sendOp(op: String, id: Long = 0, aboveId: Long = -1, xml: String = "", mediaXmls: List<String> = emptyList()) {
        if (stopped || mode == CollabMode.Off) return
        val media = JSONArray()
        mediaXmls.forEach { media.put(it) }
        emit(hostId, JSONObject().put("t", "op").put("from", selfId).put("op", op)
            .put("id", id).put("above", aboveId).put("xml", xml).put("media", media).toString())
    }

    /** Asks the host for the current full scene (guest resync). */
    fun requestResync() {
        if (!isHost) emit(hostId, JSONObject().put("t", "info").put("from", selfId).toString())
    }

    private fun onOp(msg: JSONObject, from: String) {
        if (!isHost || from == hostId) return
        var broadcast: String? = null
        synchronized(syncLock) {
            val role = peerRoles[from] ?: CollabRole.Editor
            val base = syncBaseXml ?: return
            if (role == CollabRole.Viewer) {
                sendFullTo(from)
                return
            }
            val op = msg.optString("op")
            val xml = msg.optString("xml")
            val ctx = contextOrNull()
            if (op == "layer.select") {
                val sel = msg.optLong("id", -1).takeIf { it >= 0 }
                peers = peers.map { if (it.id == from) it.copy(selectedId = sel) else it }
                return
            }
            if (ctx != null) {
                val missing = Regex("collabSha=\"([0-9a-f]{64})\"").findAll(xml).map { it.groupValues[1] }.toList()
                    .firstOrNull { findStored(ctx, it) == null }
                if (missing != null) {
                    bufferPendingOp(msg)
                    emit(from, JSONObject().put("t", "need").put("from", selfId).put("to", from).put("sha", missing).toString())
                    return
                }
            }
            val media = ArrayList<String>()
            msg.optJSONArray("media")?.let { arr -> for (i in 0 until arr.length()) media += arr.optString(i) }
            val applied = runCatching {
                when (op) {
                    "layer.add" -> CollabSync.addLayer(base, xml, msg.optLong("above", -1).takeIf { it >= 0 }, media)
                    "layer.set" -> CollabSync.setLayer(base, xml, media)
                    "layer.delete" -> CollabSync.deleteLayer(base, msg.optLong("id", 0))
                    "scene.change" -> CollabSync.replaceScene(xml)
                    else -> return
                }
            }.getOrNull() ?: return
            val local = applyOpMedia(ctx, applied)
            val patch = CollabSync.diff(base, local)
            rev++
            syncBaseXml = local
            projectInfo = runCatching { CollabSync.sceneInfo(local) }.getOrDefault(projectInfo)
            onApplyRemote?.invoke(local, false)
            broadcast = JSONObject().put("t", "patch").put("from", selfId)
                .put("rev", rev).put("seq", rev).put("base", rev - 1).put("via", true)
                .put("patch", patchJson(patch)).toString()
        }
        // Emitted outside syncLock: patient send retries must not stall
        // patch application on other threads.
        broadcast?.let { emit(null, it) }
    }

    private fun bufferPendingOp(msg: JSONObject) {
        val text = msg.toString()
        synchronized(pendingOps) {
            if (pendingOps.none { it.toString() == text }) pendingOps.add(msg)
        }
    }

    private fun bufferPendingPatch(msg: JSONObject) {
        val text = msg.toString()
        synchronized(pendingPatches) {
            if (pendingPatches.none { it.toString() == text }) pendingPatches.add(msg)
        }
    }

    /** Rewrites foreign media URIs in an applied op scene to local files. */
    private fun applyOpMedia(context: Context?, xml: String): String = remapMedia(context, xml)

    fun setPeerRole(peerId: String, role: CollabRole) {
        if (!isHost) return
        peerRoles[peerId] = role
        broadcastPeers()
        emit(peerId, JSONObject().put("t", "role").put("from", selfId).put("id", peerId).put("role", role.name).toString())
    }

    // ---------- inbound ----------

    fun onText(text: String) {
        if (stopped) return
        if (text.length > 16 * 1024 * 1024) return
        if (!verify(text)) return
        val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
        dispatch(msg)
    }

    /** Handles an already-authenticated message. Buffered patches re-enter
     *  here directly after their media arrives (their nonce was consumed on
     *  first delivery, so they must not go through verify again). */
    private fun dispatch(msg: JSONObject) {
        val from = msg.optString("from")
        if (from == selfId) return
        val to = msg.optString("to", "")
        if (to.isNotEmpty() && to != selfId && msg.optString("t") in setOf("welcome", "need", "mediaBegin", "mediaChunk", "mediaEnd", "mediaAbort", "ack", "full")) return
        when (msg.optString("t")) {
            "hello" -> if (isHost) onHello(from, msg)
            "welcome" -> onWelcome(msg)
            "peers" -> onPeers(msg)
            "patch" -> onPatch(msg, from)
            "op" -> onOp(msg, from)
            "info" -> if (isHost) sendFullTo(from)
            "full" -> onFull(msg)
            "presence" -> onPresence(msg, from)
            "role" -> {
                if (msg.optString("id") == selfId) {
                    selfRole = runCatching { CollabRole.valueOf(msg.optString("role")) }.getOrDefault(CollabRole.Viewer)
                    status = if (selfRole == CollabRole.Viewer) "Viewer — view only" else "Editor"
                }
            }
            // Any peer holding the file serves it: the host asks guests for
            // media they added mid-session exactly like guests ask the host.
            // (Previously only the host answered, so a host/guest waiting on
            // guest-held media deadlocked with its patch buffered forever.)
            "need" -> onNeedMedia(from, msg.optString("sha"))
            "mediaBegin" -> onMediaBegin(msg)
            "mediaChunk" -> onMediaChunk(msg, from)
            "mediaEnd" -> onMediaEnd(msg, from)
            "mediaAbort" -> onMediaAbort(msg, from)
            "ack" -> {
                val ackSha = msg.optString("sha")
                // A not-ok ack means the receiver discarded the transfer:
                // unmark the sha so the next local edit re-offers it
                // instead of the room waiting on a file nobody has.
                if (!msg.optBoolean("ok", true)) offeredShas.remove(ackSha)
                ackLatches[ackSha]?.countDown()
            }
        }
    }

    private fun onHello(from: String, msg: JSONObject) {
        val name = msg.optString("name", "Guest")
        peerNames[from] = name
        peerRoles.putIfAbsent(from, CollabRole.Editor)
        if (msg.optBoolean("host") && from != selfId) return // another host on a relay: ignore
        val base = syncBaseXml ?: return
        // Stamp (and offer) media already in the project so a joining guest
        // actually receives the files, not just foreign content URIs.
        val ctx = contextOrNull()
        val xml = if (ctx != null) {
            // forceOffer: media already offered to earlier guests must be
            // offered again so this joiner receives the files.
            runCatching { stampMedia(ctx, base, forceOffer = true) }.getOrDefault(base)
        } else {
            base
        }
        synchronized(syncLock) {
            if (xml != base) {
                syncBaseXml = xml
                // Only advance the editor baseline when the editor was in
                // sync with the pre-stamp base; if a remote adopt is still
                // queued in the panel, moving the baseline here would make
                // the next local diff revert that pending scene.
                if (editorBaseXml == base) editorBaseXml = xml
            }
        }
        val info = JSONObject()
        for ((k, v) in CollabSync.sceneInfo(xml)) info.put(k, v)
        emit(from, JSONObject().put("t", "welcome").put("from", selfId).put("to", from)
            .put("peerId", from).put("role", peerRoles[from]?.name ?: "Editor")
            .put("rev", rev).put("xml", xml).put("info", info).toString())
        broadcastPeers()
        status = "Hosting — $name joined"
    }

    private fun onWelcome(msg: JSONObject) {
        if (isHost) return
        hostId = msg.optString("from").ifEmpty { hostId }
        selfRole = runCatching { CollabRole.valueOf(msg.optString("role")) }.getOrDefault(CollabRole.Editor)
        synchronized(syncLock) { rev = msg.optLong("rev", 0) }
        msg.optJSONObject("info")?.let { info ->
            val map = LinkedHashMap<String, String>()
            info.keys().forEach { map[it] = info.optString(it) }
            projectInfo = map
        }
        val xml = msg.optString("xml")
        if (xml.isNotEmpty()) {
            adoptRemoteScene(xml)
        }
        status = "Connected as $selfRole"
    }

    private fun onFull(msg: JSONObject) {
        if (isHost) return
        val xml = msg.optString("xml")
        synchronized(syncLock) { rev = msg.optLong("rev", rev) }
        if (xml.isNotEmpty()) {
            // A resync carries the whole host scene, settings included:
            // refresh the displayed project facts from it, not only on hello.
            projectInfo = runCatching { CollabSync.sceneInfo(xml) }.getOrDefault(projectInfo)
            adoptRemoteScene(xml)
        }
    }

    /** Applies a host scene (welcome/resync): remaps media already on this
     *  device to local files, applies, then asks the host for any media
     *  that is still missing (arrivals re-remap the scene in onMediaEnd). */
    private fun adoptRemoteScene(xml: String) {
        val ctx = contextOrNull()
        val remapped = remapMedia(ctx, xml)
        synchronized(syncLock) {
            syncBaseXml = remapped
            onApplyRemote?.invoke(remapped, true)
        }
        val hid = hostId
        if (ctx != null && !hid.isNullOrEmpty()) {
            for (sha in missingShasInXml(ctx, xml)) {
                emit(hid, JSONObject().put("t", "need").put("from", selfId).put("sha", sha).toString())
            }
        }
    }

    private fun onPeers(msg: JSONObject) {
        val list = msg.optJSONArray("list") ?: return
        val out = ArrayList<CollabPeer>()
        for (i in 0 until list.length()) {
            val p = list.optJSONObject(i) ?: continue
            val id = p.optString("id")
            val role = runCatching { CollabRole.valueOf(p.optString("role")) }.getOrDefault(CollabRole.Editor)
            peerRoles[id] = role
            peerNames[id] = p.optString("name")
            if (id == selfId) selfRole = role
            out += CollabPeer(id, p.optString("name").ifEmpty { "Guest" }, role, isHost = p.optBoolean("host"))
        }
        // Keep our own entry (host) first when peers arrived from a guest relay.
        val mine = peers.firstOrNull { it.id == selfId }
        peers = (if (mine != null && out.none { it.id == selfId }) listOf(mine) else emptyList()) + out
    }

    private fun onPresence(msg: JSONObject, from: String) {
        val name = msg.optString("name", peerNames[from] ?: "Guest")
        peerNames[from] = name
        val role = runCatching { CollabRole.valueOf(msg.optString("role")) }.getOrDefault(peerRoles[from] ?: CollabRole.Editor)
        val frame = msg.optInt("frame", 0)
        val sel = msg.optLong("sel", -1).takeIf { it >= 0 }
        val selLabel = msg.optString("sellabel", "")
        peers = peers.map { if (it.id == from) it.copy(name = name, role = role, frame = frame, selectedId = sel, selectedLabel = selLabel) else it }
            .let { if (it.any { p -> p.id == from }) it else it + CollabPeer(from, name, role, frame, sel, selectedLabel = selLabel) }
        if (isHost) {
            // Relay presence to the room (LAN guests only hear the host).
            emit(null, msg.toString())
        }
    }

    private fun onPatch(msg: JSONObject, from: String) {
        val patchRev = msg.optLong("rev", 0)
        val patch = parsePatch(msg.optJSONObject("patch") ?: return) ?: return
        var relayText: String? = null
        synchronized(syncLock) {
            if (isHost) {
                if (from == hostId) return
                val role = peerRoles[from] ?: CollabRole.Editor
                val xml = syncBaseXml ?: return
                if (role == CollabRole.Viewer) {
                    sendFullTo(from)
                    return
                }
                // Guest patches carry a per-sender sequence (seq; legacy
                // guests fall back to their old optimistic rev). Dedupe on
                // it only — never drop a guest patch for revision reasons:
                // a guest edit made while the host also edited is exactly
                // the concurrent case, and the old drop/resync handling
                // (plus the guest dropping the host's same-rev patch) is
                // what made simultaneous drags snap back and forth.
                // Merge-apply makes even a stale-based patch safe: it can
                // only upsert/remove what it names, last-writer-wins.
                val seq = msg.optLong("seq", patchRev)
                val dedupeKey = "$from@$seq"
                if (dedupeKey in seenGuestPatches) return
                if (!mediaReady(contextOrNull(), patch)) {
                    bufferPendingPatch(msg)
                    emit(from, JSONObject().put("t", "need").put("from", selfId).put("to", from).put("sha", firstMissingSha(contextOrNull(), patch) ?: "").toString())
                    return
                }
                if (seenGuestPatches.size > 8192) seenGuestPatches.clear()
                seenGuestPatches.add(dedupeKey)
                val before = xml
                val applied = applyPatchLocal(contextOrNull(), before, patch)
                syncBaseXml = applied
                rev++
                // Relay the HOST's resulting diff, not the guest's patch:
                // the guest patch's order/upserts predate any host edit
                // made concurrently, so relaying it verbatim re-imposed
                // the guest's older scene order on everyone (dropping
                // host-added layers from the room) and never delivered
                // the host's concurrent change to the sending guest.
                val relayPatch = CollabSync.diff(before, applied)
                projectInfo = runCatching { CollabSync.sceneInfo(applied) }.getOrDefault(projectInfo)
                onApplyRemote?.invoke(applied, false)
                relayText = JSONObject().put("t", "patch").put("from", selfId)
                    .put("rev", rev).put("seq", rev).put("base", rev - 1).put("via", true)
                    .put("ackSeq", seq).put("ackFrom", from)
                    .put("patch", patchJson(relayPatch)).toString()
            } else {
                if (!msg.optBoolean("via")) return
                // rev is now purely the last HOST revision applied (guest
                // sends carry their own seq and never advance it), so a
                // host patch concurrent with our own unacked edit has a
                // strictly greater rev and is applied (merge-style), not
                // dropped as already-seen.
                if (patchRev <= rev) return
                val ctx = contextOrNull()
                if (!mediaReady(ctx, patch)) {
                    bufferPendingPatch(msg)
                    emit(hostId, JSONObject().put("t", "need").put("from", selfId).put("sha", firstMissingSha(ctx, patch) ?: "").toString())
                    return
                }
                // Relay acking an older local send than the newest one our
                // editor baseline already contains (the two crossed in
                // flight during a drag): its upserts would revert the
                // newer in-flight edit for a frame — the visible snap-back.
                // The newer send's own relay supersedes it layer-for-layer
                // (host relays are sequential), so skip just this apply
                // while still advancing the host revision.
                if (msg.optString("ackFrom") == selfId && msg.has("ackSeq") && msg.optLong("ackSeq") < sendSeq.get()) {
                    rev = patchRev
                    return
                }
                val xml = syncBaseXml ?: return
                rev = patchRev
                val applied = applyPatchLocal(ctx, xml, patch)
                syncBaseXml = applied
                projectInfo = runCatching { CollabSync.sceneInfo(applied) }.getOrDefault(projectInfo)
                onApplyRemote?.invoke(applied, false)
            }
        }
        // Outside syncLock: patient send retries must not stall applies.
        relayText?.let { emit(null, it) }
    }

    private fun sendFullTo(peerId: String) {
        val xml = syncBaseXml ?: return
        emit(peerId, JSONObject().put("t", "full").put("from", selfId).put("to", peerId)
            .put("rev", rev).put("xml", xml).toString())
    }

    private fun onNeedMedia(from: String, sha: String) {
        val ctx = contextOrNull() ?: return
        if (sha.isEmpty()) return
        val file = findStored(ctx, sha) ?: return
        streamMediaFile(from, sha, file, mimeForExt(file.extension), file.name)
    }

    // ---------- media store ----------

    @Volatile private var appCtx: Context? = null

    fun attachContext(context: Context) {
        appCtx = context.applicationContext
    }

    private fun contextOrNull(): Context? = appCtx

    private fun externalMediaDir(context: Context): File? =
        context.getExternalFilesDir(null)?.let { File(it, "ai") }

    /** Verified-existing directory for stored collab media: external
     *  files/ai (the AiTools.aiFile store, FileProvider-covered) first,
     *  internal files/ai as fallback when external storage is
     *  unavailable or cannot be created. mkdirs() results were previously
     *  ignored (and a null external dir crashed via checkNotNull), so a
     *  failed create surfaced later as a bare ENOENT on file open. */
    private fun mediaDir(context: Context): File {
        val candidates = listOfNotNull(externalMediaDir(context), File(context.filesDir, "ai"))
        for (dir in candidates) {
            if (dir.isDirectory) return dir
            if (dir.mkdirs() && dir.isDirectory) return dir
        }
        return candidates.last()
    }

    /** Existing stored-media dirs to search (read-only; creates nothing,
     *  so findStored on the patch hot path stays off mkdirs). */
    private fun storedMediaDirs(context: Context): List<File> =
        listOfNotNull(externalMediaDir(context), File(context.filesDir, "ai")).filter { it.isDirectory }

    /** Scratch space for staging copies and in-flight .part receives.
     *  cacheDir always exists and is never swept as project media;
     *  staging inside the media store let the orphan-media sweep (and
     *  any other ai/ housekeeping) delete the tmp between copy and
     *  hash/rename. Transfers finalize by moving into mediaDir(). */
    private fun stageDir(context: Context): File {
        val dir = File(context.cacheDir, "collab-stage")
        if (!dir.isDirectory) dir.mkdirs()
        return if (dir.isDirectory) dir else mediaDir(context)
    }

    private fun findStored(context: Context, sha: String): File? {
        // A "$sha.part" file is an in-flight placeholder, not stored media:
        // counting it made mediaReady/remapMedia point layers at a partial
        // file (blank first render, then a glitch when the real file landed).
        for (dir in storedMediaDirs(context)) {
            dir.listFiles()?.firstOrNull {
                it.isFile && it.name.startsWith("$sha.") && !it.name.endsWith(".part")
            }?.let { return it }
        }
        return null
    }

    /** Moves [src] to [dst], copying when rename fails (cacheDir and the
     *  external files dir can be different volumes). The destination is
     *  length-verified before the source is deleted; a failed copy
     *  deletes the partial destination instead of leaving it to be
     *  mistaken for stored media. */
    private fun moveIntoPlace(src: File, dst: File): Boolean {
        if (src.absolutePath == dst.absolutePath) return dst.isFile
        val len = src.length()
        dst.parentFile?.mkdirs()
        if (src.renameTo(dst)) return dst.isFile && dst.length() == len
        val copied = runCatching {
            src.inputStream().use { input -> dst.outputStream().use { output -> input.copyTo(output) } }
            dst.isFile && dst.length() == len
        }.getOrDefault(false)
        if (copied) src.delete() else dst.delete()
        return copied
    }

    /** Sanitized lowercase extension (1–5 alphanumerics) from a file name,
     *  or null when the name carries none. */
    private fun extFromName(name: String?): String? =
        name?.substringAfterLast('/')?.substringAfterLast('\\')?.substringAfterLast('.', "")
            ?.lowercase()?.takeIf { it.length in 1..5 && it.all { c -> c.isLetterOrDigit() } }

    private fun extForMime(mime: String): String = when (mime.lowercase()) {
        "image/png" -> "png"
        "image/jpeg", "image/jpg" -> "jpg"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        "image/avif" -> "avif"
        "image/heic" -> "heic"
        "image/heif" -> "heif"
        "video/mp4" -> "mp4"
        "video/quicktime" -> "mov"
        "video/webm" -> "webm"
        "video/x-matroska" -> "mkv"
        "video/3gpp" -> "3gp"
        "audio/mpeg" -> "mp3"
        "audio/mp4", "audio/x-m4a" -> "m4a"
        "audio/aac" -> "aac"
        "audio/wav", "audio/x-wav" -> "wav"
        "audio/ogg" -> "ogg"
        "audio/flac" -> "flac"
        else -> "bin"
    }

    private fun mimeForExt(ext: String): String = when (ext.lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "avif" -> "image/avif"
        "heic" -> "image/heic"
        "heif" -> "image/heif"
        "mp4" -> "video/mp4"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "3gp" -> "video/3gpp"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "aac" -> "audio/aac"
        "wav" -> "audio/wav"
        "ogg" -> "audio/ogg"
        "flac" -> "audio/flac"
        else -> "application/octet-stream"
    }

    /** Extension for a locally stored file: the sender's filename first,
     *  then the declared mime — never silently ".bin" for a known
     *  image/video/audio type (decoders keying off the suffix then show
     *  a blank layer on the receiving device). */
    private fun extForMedia(media: XmlNode): String =
        extFromName(media["filename"]) ?: extForMime(media["type"] ?: "")

    private fun extForBegin(name: String, mime: String): String =
        extFromName(name) ?: extForMime(mime)

    /** Stores [staged] under its content hash in the media dir and returns
     *  the stored file, or null when the move/copy failed (previously the
     *  renameTo result was ignored and callers handed the nonexistent
     *  target to sendMedia). */
    private fun renameStored(context: Context, staged: File, sha: String, media: XmlNode): File? {
        val target = File(mediaDir(context), "$sha.${extForMedia(media)}")
        if (target.isFile && target.length() > 0L) {
            staged.delete()
            return target
        }
        return if (moveIntoPlace(staged, target)) target else null
    }

    private fun stageFromUri(context: Context, uri: String): File? {
        // Content URIs resolve through the provider; plain paths and file://
        // URIs (common for imported media) go through File directly. The old
        // provider-only path silently failed for those, so their media never
        // reached the other phone.
        val tmp = File(stageDir(context), "collab-stage-${UUID.randomUUID()}.tmp")
        fun copyFrom(input: java.io.InputStream): Boolean = runCatching {
            input.use { tmp.outputStream().use { out -> it.copyTo(out) } }
            tmp.isFile && tmp.length() > 0
        }.getOrDefault(false)
        val opened = runCatching { context.contentResolver.openInputStream(Uri.parse(uri)) }.getOrNull()
        if (opened != null && copyFrom(opened)) return tmp
        tmp.delete()
        val path = runCatching { Uri.parse(uri).path }.getOrNull() ?: uri
        val file = File(path)
        if (file.isFile && runCatching { file.inputStream() }.getOrNull()?.let { copyFrom(it) } == true) return tmp
        tmp.delete()
        return null
    }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun onMediaBegin(msg: JSONObject) {
        val ctx = contextOrNull() ?: return
        val sha = msg.optString("sha")
        if (!sha.matches(Regex("[0-9a-f]{64}"))) return
        val declared = msg.optLong("size", 0)
        if (declared < 0 || declared > 4_000_000_000L) return
        if (findStored(ctx, sha) != null) return
        // First begin wins, atomically: a duplicate/re-offered begin (or a
        // second sender racing the same sha) must not truncate the .part
        // the first transfer is writing, and its chunks must never
        // interleave — the digest check would discard the whole file.
        synchronized(receivingLock) {
            if (receiving.containsKey(sha)) return
            val tmp = File(stageDir(ctx), "$sha.part")
            val out = runCatching { FileOutputStream(tmp) }.getOrNull() ?: return
            mediaSizes[sha] = declared
            mediaExts[sha] = extForBegin(msg.optString("name", "bin"), msg.optString("mime", ""))
            receiving[sha] = ReceivingStream(out, MessageDigest.getInstance("SHA-256"), msg.optString("from"))
        }
    }

    private fun onMediaChunk(msg: JSONObject, from: String) {
        val sha = msg.optString("sha")
        val rec = receiving[sha] ?: return
        if (rec.from.isNotEmpty() && from.isNotEmpty() && rec.from != from) return
        // A malformed chunk drops this chunk (the end-of-transfer digest
        // then fails and the .part is discarded); it must never throw out
        // of dispatch and kill the transport thread/connection.
        val bytes = runCatching { Base64.decode(msg.optString("data"), Base64.NO_WRAP) }.getOrNull() ?: return
        val declared = mediaSizes[sha] ?: 0L
        runCatching {
            synchronized(rec.out) {
                // Refuse bytes past the announced size so a buggy/hostile
                // sender cannot grow the .part unboundedly.
                if (declared <= 0L || rec.bytes + bytes.size <= declared) {
                    rec.out.write(bytes)
                    rec.digest.update(bytes)
                    rec.bytes += bytes.size
                }
            }
        }
    }

    private fun onMediaEnd(msg: JSONObject, from: String) {
        val ctx = contextOrNull() ?: return
        val sha = msg.optString("sha")
        val rec = receiving.remove(sha) ?: run {
            // No stream was open (begin dropped as already-stored, or the
            // sender's begin never landed): ack honestly so the sender
            // unmarks the sha and re-offers when actually missing.
            emit(from, JSONObject().put("t", "ack").put("from", selfId).put("to", from).put("sha", sha)
                .put("ok", findStored(ctx, sha) != null).toString())
            return
        }
        synchronized(rec.out) { runCatching { rec.out.close() } }
        val actual = rec.digest.digest().joinToString("") { "%02x".format(it) }
        // Extension announced at mediaBegin. (Recomputing it from existing
        // files, as before, always missed and stored every transfer as
        // ".bin", breaking decoders/playback that key off the suffix.)
        val ext = mediaExts.remove(sha) ?: findPartExt(ctx, sha)
        val part = File(stageDir(ctx), "$sha.part")
        val expectedSize = mediaSizes.remove(sha) ?: 0L
        var stored = false
        if (actual == sha && part.isFile && (expectedSize <= 0L || part.length() == expectedSize)) {
            val target = File(mediaDir(ctx), "$sha.$ext")
            stored = if (target.isFile && target.length() > 0L) {
                part.delete()
                true
            } else {
                moveIntoPlace(part, target)
            }
        }
        if (!stored) part.delete()
        if (stored) uriToSha[sha] = sha
        emit(from, JSONObject().put("t", "ack").put("from", selfId).put("to", from).put("sha", sha).put("ok", stored).toString())
        // Buffered patches/ops may now have their media. Drain in revision
        // order; any still missing media re-buffers itself in its handler.
        synchronized(syncLock) {
            val patches = synchronized(pendingPatches) {
                pendingPatches.sortedBy { it.optLong("rev", 0) }.also { pendingPatches.clear() }
            }
            patches.forEach { runCatching { dispatch(JSONObject(it.toString())) } }
            val ops = synchronized(pendingOps) {
                pendingOps.toList().also { pendingOps.clear() }
            }
            ops.forEach { runCatching { dispatch(JSONObject(it.toString())) } }
        }
        // Point any already-applied layers at the file that just arrived.
        if (stored) {
            synchronized(syncLock) {
                val current = syncBaseXml
                if (current != null) {
                    val remapped = remapMedia(contextOrNull(), current)
                    if (remapped != current) {
                        syncBaseXml = remapped
                        onApplyRemote?.invoke(remapped, false)
                    }
                }
            }
        }
    }

    /** Sender aborted mid-transfer (transport refused chunks / IO error):
     *  close and discard the .part instead of leaking the open stream,
     *  which previously blocked every later offer of the same sha. */
    private fun onMediaAbort(msg: JSONObject, from: String) {
        val ctx = contextOrNull() ?: return
        val sha = msg.optString("sha")
        receiving.remove(sha)?.let { rec ->
            synchronized(rec.out) { runCatching { rec.out.close() } }
        }
        runCatching { File(stageDir(ctx), "$sha.part").delete() }
        mediaSizes.remove(sha)
        mediaExts.remove(sha)
        emit(from, JSONObject().put("t", "ack").put("from", selfId).put("to", from).put("sha", sha).put("ok", false).toString())
    }

    private fun findPartExt(context: Context, sha: String): String =
        findStored(context, sha)?.extension?.takeIf { it.isNotEmpty() } ?: "bin"

    private fun missingShas(context: Context?, patch: CollabPatch): List<String> {
        if (context == null) return emptyList()
        val out = ArrayList<String>()
        fun walk(node: XmlNode) {
            if (node.name == "media") {
                val sha = node["collabSha"]
                if (sha != null && findStored(context, sha) == null) out += sha
            }
            node.children.forEach(::walk)
        }
        for (upsert in patch.upserts) {
            val node = runCatching { XmlNode.parse(upsert) }.getOrNull() ?: continue
            walk(node)
        }
        return out
    }

    private fun mediaReady(context: Context?, patch: CollabPatch): Boolean = missingShas(context, patch).isEmpty()

    private fun firstMissingSha(context: Context?, patch: CollabPatch): String? = missingShas(context, patch).firstOrNull()

    private fun applyPatchLocal(context: Context?, xml: String, patch: CollabPatch): String =
        remapMedia(context, CollabSync.apply(xml, patch) { it })

    /** Rewrites every media URI backed by a locally stored collab file to
     *  that local file, so previews/thumbnails resolve on this device.
     *
     *  Both halves matter: the <media> declarations AND every layer
     *  reference to them (fillImage/fillVideo/src, facepath uri, ai
     *  original/result). The media library and engine decode straight
     *  from the layer reference URI, so rewriting only the declaration
     *  left received layers pointing at the sender's foreign content URI
     *  — present on the timeline but blank in the preview. */
    private fun remapMedia(context: Context?, xml: String): String {
        if (context == null) return xml
        val localBySha = HashMap<String, String>()
        val oldToLocal = HashMap<String, String>()
        for (node in CollabSync.allMediaNodes(xml)) {
            val sha = node["collabSha"] ?: continue
            val file = findStored(context, sha) ?: continue
            val localUri = localBySha.getOrPut(sha) {
                // aiMedia() goes through FileProvider, whose paths only
                // cover the external files dir; a file in the internal
                // fallback dir would throw there — fall back to a plain
                // file URI the media library/engine resolve directly.
                runCatching {
                    aiMedia(context, file, node["type"] ?: "application/octet-stream", mapOf(
                        "width" to (node["width"] ?: ""), "height" to (node["height"] ?: ""),
                        "orientation" to (node["orientation"] ?: "0"),
                        "duration" to (node["duration"] ?: ""), "fps" to (node["fps"] ?: ""),
                    )).declaration.uri
                }.getOrElse { file.toURI().toString() }
            }
            node["uri"]?.let { oldToLocal[it] = localUri }
        }
        if (oldToLocal.isEmpty()) return xml
        val stamped = CollabSync.withMediaUris(xml) { node ->
            val sha = node["collabSha"] ?: return@withMediaUris null
            val file = findStored(context, sha) ?: return@withMediaUris null
            val localUri = localBySha[sha] ?: return@withMediaUris null
            node.copy(attrs = LinkedHashMap(node.attrs).apply {
                this["uri"] = localUri
                this["filename"] = file.name
                this["size"] = "${file.length()}"
            })
        }
        val root = runCatching { XmlNode.parse(stamped, XmlNode.PROJECT_NODES) }.getOrNull() ?: return stamped
        return root.mapMediaUris { oldToLocal[it] ?: it }.toXml()
    }

    private fun missingShasInXml(context: Context?, xml: String): List<String> {
        if (context == null) return emptyList()
        return CollabSync.allMediaNodes(xml).mapNotNull { it["collabSha"] }
            .filter { findStored(context, it) == null }.distinct()
    }

    // ---------- json helpers ----------

    private fun helloJson(host: Boolean) = JSONObject()
        .put("t", "hello").put("from", selfId).put("name", selfName).put("host", host).toString()

    private fun broadcastPeers() {
        val list = JSONArray()
        for (peer in peers) {
            list.put(JSONObject().put("id", peer.id).put("name", peer.name).put("role", peer.role.name).put("host", peer.isHost))
        }
        emit(null, JSONObject().put("t", "peers").put("from", selfId).put("list", list).toString())
    }

    private fun patchJson(patch: CollabPatch): JSONObject {
        val up = JSONArray(); patch.upserts.forEach { up.put(it) }
        val rm = JSONArray(); patch.removes.forEach { rm.put(it) }
        val order = JSONArray(); patch.order.forEach { order.put(it) }
        val keys = JSONArray(); patch.keys.forEach { keys.put(it) }
        val attrs = JSONObject(); for ((k, v) in patch.rootAttrs) attrs.put(k, v)
        return JSONObject().put("attrs", attrs).put("up", up).put("rm", rm).put("order", order).put("keys", keys)
    }

    private fun parsePatch(json: JSONObject): CollabPatch? {
        val attrs = LinkedHashMap<String, String>()
        val attrsJson = json.optJSONObject("attrs")
        attrsJson?.keys()?.forEach { attrs[it] = attrsJson.optString(it) }
        if (attrs.size > 256) return null
        fun strings(key: String): List<String>? {
            val arr = json.optJSONArray(key) ?: return emptyList()
            if (arr.length() > 20_000) return null
            return List(arr.length()) { arr.optString(it) }
        }
        val upserts = strings("up") ?: return null
        // Bound untrusted patch sizes before any XML parsing happens.
        if (upserts.size > 2_000 || upserts.any { it.length > 8 * 1024 * 1024 }) return null
        // "keys" is absent on patches from older clients: CollabSync.apply
        // then recomputes upsert keys (with its legacy unnamed matching).
        val keys = strings("keys") ?: return null
        if (keys.size > 2_000) return null
        return CollabPatch(
            attrs, upserts, strings("rm") ?: return null, strings("order") ?: return null,
            if (keys.size == upserts.size) keys else emptyList(),
        )
    }
}

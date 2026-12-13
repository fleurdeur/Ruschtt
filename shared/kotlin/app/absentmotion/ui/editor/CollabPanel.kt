package app.absentmotion.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context as AndroidContext
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.absentmotion.R
import app.absentmotion.ai.CollabDiscovery
import app.absentmotion.ai.CollabLan
import app.absentmotion.ai.CollabLinks
import app.absentmotion.ai.CollabMode
import app.absentmotion.ai.CollabRole
import app.absentmotion.ai.CollabSession
import app.absentmotion.ai.CollabWsClient
import app.absentmotion.editor.EditorState
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.snapshotFlow

/**
 * Owns collab transports + sync watchers for as long as a session is live.
 * Lives outside the panel composition so closing the panel (to go edit)
 * never drops the room.
 */
internal object CollabRuntime {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var lanServer: CollabLan.Server? = null
    private var relayClient: CollabWsClient? = null
    private var guestClient: CollabWsClient? = null
    private var advertiser: CollabDiscovery.Advertiser? = null
    var discovered by mutableStateOf<List<Pair<String, String>>>(emptyList())
    private var editJob: Job? = null
    private var presenceJob: Job? = null
    private var activeState: EditorState? = null

    @Volatile private var pendingRemote: Pair<String, Boolean>? = null
    @Volatile private var remoteApplying = false
    private val remoteLock = Any()

    /** Editor XML last sent by the watcher or adopted from a remote
     *  scene, as the panel itself observed it. Current editor XML equal
     *  to this means no local edit happened since, so a remote scene can
     *  be adopted verbatim; divergence means the user is mid-edit, so
     *  the remote diff is rebased onto the live document instead. */
    @Volatile private var lastSyncedEditorXml: String? = null

    fun attach(state: EditorState, context: android.content.Context) {
        // Re-entering the editor with a live session creates a new
        // EditorState: restart the watchers on it, otherwise sync keeps
        // observing (and applying to) the previous, dead instance.
        val newState = activeState !== state
        activeState = state
        val appContext = context.applicationContext
        CollabSession.attachContext(appContext)
        CollabSession.onApplyRemote = { xml, authoritative ->
            // Coalesce bursts (transform drags): apply at most ~20/s, always
            // ending on the latest scene instead of dropping or jumping.
            // The flag check and the pending-scene check below are under
            // the same lock: previously a scene enqueued between the loop
            // reading "nothing pending" and clearing the flag was silently
            // lost until some later patch happened to arrive.
            var start = false
            synchronized(remoteLock) {
                pendingRemote = xml to authoritative
                start = !remoteApplying
                if (start) remoteApplying = true
            }
            if (start) {
                scope.launch {
                    while (true) {
                        var next: Pair<String, Boolean>? = null
                        synchronized(remoteLock) {
                            next = pendingRemote
                            pendingRemote = null
                            if (next == null) remoteApplying = false
                        }
                        val delivery = next ?: break
                        val current = activeState
                        if (current == null) {
                            synchronized(remoteLock) { remoteApplying = false }
                            break
                        }
                        val currentXml = current.project.node.toXml()
                        // Adopt verbatim only when nothing local happened
                        // since the editor was last in sync. Otherwise the
                        // delivered snapshot is stale relative to the live
                        // document (the user is mid-drag): adopting it
                        // wholesale overwrote the drag, which then
                        // re-emitted from the adopted state — the jitter
                        // when both users move layers at once. Rebase the
                        // remote diff onto the live document instead:
                        // remote-changed layers win, local in-progress
                        // edits to other layers survive.
                        val targetXml = if (delivery.second || currentXml == lastSyncedEditorXml) {
                            delivery.first
                        } else {
                            try {
                                withContext(Dispatchers.IO) {
                                    CollabSession.rebaseRemoteOnto(appContext, currentXml)
                                }
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                delivery.first
                            }
                        }
                        runCatching {
                            val parsed = XmlNode.parse(targetXml, XmlNode.PROJECT_NODES)
                            if (current.project.node.toXml() != parsed.toXml()) {
                                // Root replace, not a user edit: remote
                                // settings/layers always land (no lock or
                                // recording diversion), and an open group
                                // is kept when it still exists remotely.
                                current.adoptRemoteRoot(Scene(parsed))
                            }
                            val nowXml = current.project.node.toXml()
                            lastSyncedEditorXml = nowXml
                            CollabSession.noteApplied(nowXml)
                        }
                        kotlinx.coroutines.delay(50)
                    }
                }
            }
        }
        if (newState && CollabSession.mode != CollabMode.Off) {
            startWatchers(state, context)
        }
    }

    /** Re-attaches the runtime to [state] when the editor is re-entered
     *  while a session is still live (see [attach]). */
    fun reattach(state: EditorState, context: android.content.Context) {
        attach(state, context)
    }

    private fun startWatchers(state: EditorState, context: android.content.Context) {
        editJob?.cancel()
        presenceJob?.cancel()
        editJob = scope.launch {
            // Throttle-first (not debounce): during a transform drag the first
            // frames go out immediately every ~80 ms and the latest trailing
            // frame is flushed after, so the other side moves in realtime
            // instead of jumping once at drag end.
            //
            // Every flush re-reads the editor's freshest document instead
            // of sending a captured one: a remote adopt landing while a
            // previous send was in flight used to let the stale captured
            // XML go out afterwards as a "local edit", reverting the
            // remote move — half of the simultaneous-drag jitter. When
            // the fresh document already equals the session's editor
            // baseline (remote just adopted / nothing changed) there is
            // nothing to send at all.
            var lastSentAt = 0L
            var trailing: Job? = null
            suspend fun flush() {
                while (true) {
                    val xml = state.project.node.toXml()
                    if (xml == CollabSession.syncedEditorXml()) {
                        lastSyncedEditorXml = xml
                        return
                    }
                    lastSentAt = System.currentTimeMillis()
                    withContext(Dispatchers.IO) { CollabSession.onLocalXml(context.applicationContext, xml) }
                    lastSyncedEditorXml = xml
                    if (state.project.node.toXml() == xml) return
                    delay(80)
                }
            }
            snapshotFlow { state.project.node }
                .distinctUntilChanged()
                .collect { node ->
                    val xml = node.toXml()
                    if (xml == CollabSession.syncedEditorXml()) {
                        lastSyncedEditorXml = xml
                        return@collect
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastSentAt >= 80) {
                        flush()
                    } else if (trailing?.isActive != true) {
                        trailing = scope.launch {
                            while (true) {
                                val wait = 80 - (System.currentTimeMillis() - lastSentAt)
                                if (wait > 0) delay(wait)
                                if (state.project.node.toXml() == CollabSession.syncedEditorXml()) {
                                    lastSyncedEditorXml = state.project.node.toXml()
                                    break
                                }
                                // flush() itself loops over fresh documents
                                // until the editor is stable, so one paced
                                // flush is enough; looping here would retry
                                // a permanently failing send forever. The
                                // next editor change re-triggers via collect.
                                flush()
                                break
                            }
                        }
                    }
                }
        }
        presenceJob = scope.launch {
            var lastSentAt = 0L
            snapshotFlow { Triple(state.playheadFrame, state.selectedId, state.selectedLayer?.label.orEmpty()) }
                .distinctUntilChanged()
                .collect { (frame, selected, label) ->
                    val now = System.currentTimeMillis()
                    if (now - lastSentAt >= 500) {
                        lastSentAt = now
                        CollabSession.sendPresence(frame, selected, label)
                    }
                }
        }
    }

    /** Hosts on LAN (pinned TLS) and, when [relayUrl] is set, on the relay too. */
    fun host(state: EditorState, context: android.content.Context, name: String, relayUrl: String): String {
        attach(state, context)
        stopTransports()
        // Every host session gets a brand-new, never-before-used room token;
        // the LAN link and the relay link below both carry this session's
        // unique code, so no created link is ever reused.
        val token = CollabLinks.newUniqueToken(context)
        val server = CollabLan.startServer(context, token)
        lanServer = server
        val url = CollabLan.roomUrl(context, token)
        val relay = relayUrl.trim().takeIf { it.isNotBlank() }
            ?.let { CollabLinks.withRoom(it, token) }
        if (relay != null) {
            val client = CollabWsClient(
                onText = { CollabSession.onText(it) },
                onClosed = { msg -> if (CollabSession.mode == CollabMode.Hosting) CollabSession.transportClosed("Relay: $msg") },
            )
            relayClient = client
            client.connect(relay)
        }
        server.start(
            onText = { CollabSession.onText(it) },
            onGone = { CollabSession.transportClosed("A guest left") },
        )
        advertiser = CollabDiscovery.Advertiser(
            context, "Ruschtt · " + name.ifBlank { "Host" }, token,
            runCatching { app.absentmotion.ai.LocalTls.certificateSha256(context) }.getOrNull(),
        ).also { it.start() }
        CollabSession.startHosting(
            url = if (relay != null) "$url\n$relay" else url,
            name = name,
            initialXml = state.project.node.toXml(),
            send = { target, text ->
                var delivered = runCatching { server.sendTo(target, text) }.getOrDefault(false)
                if (relayClient?.send(text) == true) delivered = true
                delivered
            },
            keyMaterial = token,
        )
        startWatchers(state, context)
        state.settings.collabName = name
        return url
    }

    fun join(state: EditorState, context: android.content.Context, name: String, url: String) {
        attach(state, context)
        stopTransports()
        // Never let a later hosted link reuse a code we have joined under.
        CollabLinks.rememberRoom(context, url)
        val client = CollabWsClient(
            onText = { CollabSession.onText(it) },
            onClosed = { msg -> CollabSession.transportClosed("Disconnected: $msg") },
        )
        guestClient = client
        client.connect(url.trim())
        CollabSession.startGuest(
            url = url.trim(),
            name = name,
            send = { _, text -> client.send(text) },
        )
        startWatchers(state, context)
        state.settings.collabName = name
    }

    fun stop() {
        CollabSession.stop()
        stopTransports()
        editJob?.cancel()
        presenceJob?.cancel()
        editJob = null
        presenceJob = null
    }

    private var browser: CollabDiscovery.Browser? = null

    fun discover(context: android.content.Context) {
        discovered = emptyList()
        browser?.close()
        val found = mutableListOf<Pair<String, String>>()
        browser = CollabDiscovery.Browser(context) { name, url ->
            scope.launch {
                if (found.none { it.second == url }) {
                    found += name to url
                    discovered = found.toList()
                }
            }
        }.also { it.start() }
        scope.launch {
            delay(12_000)
            browser?.close()
            browser = null
        }
    }

    private fun stopTransports() {
        runCatching { advertiser?.close() }
        advertiser = null
        runCatching { browser?.close() }
        browser = null
        runCatching { lanServer?.close() }
        runCatching { relayClient?.close() }
        runCatching { guestClient?.close() }
        lanServer = null
        relayClient = null
        guestClient = null
    }

}

private fun copyCollabLink(context: AndroidContext, text: String) {
    if (text.isBlank()) return
    runCatching {
        val manager = context.getSystemService(AndroidContext.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("Ruschtt Collab", text))
    }
}

@Composable
internal fun CollabPanel(state: EditorState) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(state.settings.collabName.ifBlank { "Editor" }) }
    var joinUrl by remember { mutableStateOf("") }
    var relayUrl by remember { mutableStateOf("") }
    var lanUrl by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    val mode = CollabSession.mode
    val live = mode != CollabMode.Off

    // Opening the panel in a re-entered editor (new EditorState, session
    // still live) re-attaches the runtime so watchers observe this state.
    LaunchedEffect(state, mode) {
        if (mode != CollabMode.Off) CollabRuntime.reattach(state, context)
    }

    Dialog({ state.collabOpen = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color(0xB3000000)).clickable { state.collabOpen = false }, Alignment.BottomCenter) {
            Column(
                Modifier.fillMaxWidth().fillMaxHeight(0.92f).clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                    .background(Am.Panel).navigationBarsPadding().imePadding().clickable { }
                    .verticalScroll(rememberScrollState()).padding(18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(34.dp).clip(CircleShape).background(Am.Accent.copy(alpha = 0.14f)), Alignment.Center) {
                        Icon(PanelIcons.Link, null, Modifier.size(20.dp), tint = Am.Accent)
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.collab_title), color = Am.OnDark, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text(
                            when {
                                mode == CollabMode.Hosting -> stringResource(R.string.collab_on)
                                mode == CollabMode.Guest -> CollabSession.status.ifBlank { stringResource(R.string.collab_on) }
                                else -> stringResource(R.string.collab_off)
                            },
                            color = Am.OnDarkDim, fontSize = 10.sp,
                        )
                    }
                    Box(Modifier.size(32.dp).clip(CircleShape).background(Am.Button).clickable { state.collabOpen = false }, Alignment.Center) {
                        Icon(ChromeIcons.CloseThick, null, Modifier.size(16.dp), tint = Am.OnDark)
                    }
                }
                Spacer(Modifier.height(14.dp))
                if (CollabSession.status.isNotBlank() && live) {
                    Text(CollabSession.status, color = Am.Caption, fontSize = 12.sp, lineHeight = 16.sp)
                    Spacer(Modifier.height(10.dp))
                }
                if (live && CollabSession.projectInfo.isNotEmpty()) {
                    val info = CollabSession.projectInfo
                    Text(
                        listOfNotNull(
                            info["title"]?.takeIf { it.isNotBlank() },
                            listOfNotNull(info["width"]?.takeIf { it.isNotBlank() }, info["height"]?.takeIf { it.isNotBlank() }).takeIf { it.isNotEmpty() }?.joinToString("x"),
                            info["fps"]?.takeIf { it.isNotBlank() }?.let { "$it fps" },
                        ).joinToString(" · "),
                        color = Am.HomeMid, fontSize = 12.sp, lineHeight = 16.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                }
                Text(stringResource(R.string.collab_name), color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                CollabField(name, enabled = !live) { name = it }
                Spacer(Modifier.height(14.dp))

                if (!live) {
                    Text("HOST — SAME WI-FI (PINNED TLS)", color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.collab_link_hint), color = Am.Caption, fontSize = 12.sp, lineHeight = 16.sp)
                    Spacer(Modifier.height(10.dp))
                    Text("RELAY LINK (OPTIONAL, FREE INTERNET ROOM)", color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    CollabField(relayUrl, hint = "wss://your-relay.workers.dev/collab?room=auto-unique") { relayUrl = it }
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DialogPill(stringResource(R.string.collab_host), Modifier.weight(1f)) {
                            lanUrl = CollabRuntime.host(state, context, name.ifBlank { "Editor" }, relayUrl)
                            copied = false
                        }
                    }
                    if (lanUrl.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(lanUrl, color = Am.Accent, fontSize = 12.sp, lineHeight = 16.sp)
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("NEARBY HOSTS", color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Box(
                            Modifier.clip(RoundedCornerShape(50)).background(Am.Card)
                                .clickable { CollabRuntime.discover(context) }.padding(horizontal = 14.dp, vertical = 8.dp),
                            Alignment.Center,
                        ) { Text("Refresh", color = Am.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    }
                    for ((deviceName, deviceUrl) in CollabRuntime.discovered) {
                        Box(
                            Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(8.dp)).background(Am.PanelInset)
                                .clickable { joinUrl = deviceUrl; CollabRuntime.join(state, context, name.ifBlank { "Editor" }, deviceUrl) }
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                        ) {
                            Text(deviceName, color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(stringResource(R.string.collab_join), color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    CollabField(joinUrl, hint = stringResource(R.string.collab_join_url)) { joinUrl = it }
                    Spacer(Modifier.height(10.dp))
                    DialogPill(stringResource(R.string.collab_join), Modifier.fillMaxWidth(), enabled = joinUrl.isNotBlank()) {
                        CollabRuntime.join(state, context, name.ifBlank { "Editor" }, joinUrl)
                    }
                } else {
                    val shownUrl = CollabSession.roomUrl.substringAfter('\n', CollabSession.roomUrl)
                    val joinedLinks = listOf(lanUrl, CollabSession.roomUrl).filter { it.isNotBlank() }.distinct()
                    for (link in joinedLinks) {
                        Text(link.substringAfter('\n', link), color = Am.Accent, fontSize = 12.sp, lineHeight = 16.sp)
                    }
                    if (joinedLinks.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        DialogPill(if (copied) "Copied" else "Copy link", Modifier.fillMaxWidth()) {
                            copyCollabLink(context, joinedLinks.joinToString("\n"))
                            copied = true
                        }
                        Text(shownUrl.ifEmpty { "" }, fontSize = 1.sp, color = Color.Transparent)
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(stringResource(R.string.collab_peers), color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    for (peer in CollabSession.peers) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(8.dp))
                                .background(Am.PanelInset).padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(Color(peer.color)))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(peer.name + if (peer.isHost) " (host)" else "", color = Am.OnDark, fontSize = 13.sp, maxLines = 1)
                                Text(
                                    buildString {
                                        append("${peer.role.name} · frame ${peer.frame}")
                                        if (peer.selectedLabel.isNotBlank()) append(" · ${peer.selectedLabel}")
                                    },
                                    color = Am.Caption, fontSize = 11.sp, maxLines = 1,
                                )
                            }
                            if (mode == CollabMode.Hosting && !peer.isHost) {
                                Text(
                                    if (peer.role == CollabRole.Editor) "VIEWER" else "EDITOR",
                                    color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.clickable {
                                        CollabSession.setPeerRole(
                                            peer.id,
                                            if (peer.role == CollabRole.Editor) CollabRole.Viewer else CollabRole.Editor,
                                        )
                                    }.padding(6.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    if (mode == CollabMode.Guest) {
                        DialogPill("Sync project now", Modifier.fillMaxWidth()) {
                            CollabSession.requestResync()
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    DialogPill(stringResource(R.string.collab_stop), Modifier.fillMaxWidth(), primary = false, editor = true) {
                        CollabRuntime.stop()
                        lanUrl = ""
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "Media, effects, keyframes and easing sync live. The host enforces Editor/Viewer roles; viewers' edits are rejected and re-synced.",
                    color = Am.Caption, fontSize = 11.sp, lineHeight = 15.sp,
                )
            }
        }
    }
}

@Composable
private fun CollabField(value: String, hint: String = "", enabled: Boolean = true, onValue: (String) -> Unit) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(8.dp))
            .background(Am.PanelInset).padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        if (value.isEmpty() && hint.isNotEmpty()) {
            Text(hint, color = Am.Caption, fontSize = 13.sp, maxLines = 1)
        }
        BasicTextField(
            value = value,
            onValueChange = onValue,
            enabled = enabled,
            singleLine = true,
            textStyle = TextStyle(color = Am.OnDark, fontSize = 13.sp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            cursorBrush = SolidColor(Am.Accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

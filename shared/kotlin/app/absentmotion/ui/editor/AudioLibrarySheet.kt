package app.absentmotion.ui.editor

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.absentmotion.R
import app.absentmotion.audio.AudioShelf
import app.absentmotion.audio.OnlineAudio
import app.absentmotion.audio.OnlineSound
import app.absentmotion.audio.audioDeclaration
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.addAudio
import app.absentmotion.ui.export.ExportIcons
import app.absentmotion.ui.theme.Am
import app.absentmotion.tools.DownloadProblem
import app.absentmotion.tools.VideoDownloader
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

@Composable
internal fun AudioLibrarySheet(state: EditorState, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("audio-library", Context.MODE_PRIVATE) }
    var shelf by remember { mutableStateOf(AudioShelf.Sfx) }
    var site by remember { mutableStateOf(prefs.getString("site", "").orEmpty()) }
    var loadedSite by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var items by remember { mutableStateOf<List<OnlineSound>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var failureNeedsInstall by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var moreLoading by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf<String?>(null) }
    var ytdlpReady by remember { mutableStateOf(VideoDownloader.installed(context)) }
    var installing by remember { mutableStateOf(false) }
    var installProgress by remember { mutableStateOf(0f) }
    // previewLoading: resolving/preparing (spinner). previewPlayingKey is
    // set only after the player verified it started audible playback —
    // the old previewKey was set before prepareAsync() even returned, so
    // the row showed "playing" for streams that then failed silently.
    var previewLoading by remember { mutableStateOf<String?>(null) }
    var previewPlayingKey by remember { mutableStateOf<String?>(null) }
    var previewError by remember { mutableStateOf<String?>(null) }
    val query = debounced(search)
    val previewPlayer = remember { LibrarySoundPreview(context.applicationContext) }
    val previewJobRef = remember { mutableStateOf<Job?>(null) }
    fun previewFailureText(message: String): String =
        if (message.length > 320) message.take(320).trimEnd() + "…" else message
    fun stopPreview() {
        previewJobRef.value?.cancel()
        previewJobRef.value = null
        previewPlayer.stop()
        previewPlayingKey = null
        previewLoading = null
    }
    fun failureDisplay(e: Exception): String {
        val summary = if (e is DownloadProblem) context.getString(e.text) else context.getString(R.string.audio_library_error)
        val shown = app.absentmotion.i18n.failureText(summary, e)
        return if (shown.length > 320) shown.take(320).trimEnd() + "…" else shown
    }
    fun installEngine(reinstall: Boolean) {
        if (installing) return
        installing = true; installProgress = 0f
        scope.launch {
            try {
                val needsRestart = if (reinstall) {
                    VideoDownloader.reinstallEngine(context) { installProgress = it }
                } else {
                    VideoDownloader.install(context) { installProgress = it }
                    false
                }
                ytdlpReady = VideoDownloader.installed(context)
                if (needsRestart) {
                    failure = context.getString(R.string.downloader_restart); failureNeedsInstall = false
                } else {
                    failure = null; failureNeedsInstall = false; reload++
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, app.absentmotion.i18n.failureText("yt-dlp could not be installed", e), Toast.LENGTH_LONG).show()
                ytdlpReady = VideoDownloader.installed(context)
            } finally { installing = false }
        }
    }
    LaunchedEffect(shelf) { ytdlpReady = VideoDownloader.installed(context) }
    LaunchedEffect(shelf, ytdlpReady) {
        if (shelf == AudioShelf.YtDlp && ytdlpReady) {
            runCatching { VideoDownloader.warmUp(context) }
            // The daily engine refresh the video page already does; an
            // audio-only user otherwise never updates and the shelf rots
            // quietly when YouTube changes its player.
            runCatching { VideoDownloader.updateIfDue(context) }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            previewJobRef.value?.cancel()
            previewJobRef.value = null
            previewPlayer.stop()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { stopPreview() }
    LaunchedEffect(shelf, loadedSite, reload, ytdlpReady) {
        if ((shelf == AudioShelf.Custom || shelf == AudioShelf.YtDlp) && loadedSite.isBlank()) {
            items = emptyList(); loading = false; failure = null; failureNeedsInstall = false
            return@LaunchedEffect
        }
        loading = true; failure = null; failureNeedsInstall = false; moreLoading = false
        previewError = null
        stopPreview()
        var found: List<OnlineSound> = emptyList()
        try {
            found = OnlineAudio.load(shelf, loadedSite, context, 1)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = failureDisplay(e)
            failureNeedsInstall = e is DownloadProblem &&
                (e.text == R.string.downloader_engine_missing || e.text == R.string.downloader_engine_broken || e.text == R.string.downloader_restart)
        }
        items = found
        page = 1
        // yt-dlp search returns one window per page: another page exists
        // only while pages come back full.
        hasMore = when (shelf) {
            AudioShelf.YtDlp -> found.size >= OnlineAudio.PAGE_SIZE
            AudioShelf.Sfx, AudioShelf.Music, AudioShelf.Custom -> found.isNotEmpty()
        }
        if (failure == null && found.isEmpty()) {
            // No exception: not every empty shelf is a failure. A yt-dlp
            // search that ran and found nothing shows "nothing found";
            // the HTML shelves keep their generic unreachable/hint text.
            failure = when (shelf) {
                AudioShelf.Custom -> context.getString(R.string.audio_library_custom_hint)
                AudioShelf.YtDlp -> null
                else -> context.getString(R.string.audio_library_error)
            }
        }
        loading = false
    }
    fun loadMore() {
        if (moreLoading || loading || !hasMore) return
        moreLoading = true
        scope.launch {
            val next = page + 1
            val found = try {
                OnlineAudio.load(shelf, loadedSite, context, next)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                hasMore = false; moreLoading = false
                Toast.makeText(context, failureDisplay(e), Toast.LENGTH_LONG).show()
                return@launch
            }
            val merged = (items + found).distinctBy { it.key }
            hasMore = found.isNotEmpty() && merged.size > items.size
            items = merged
            page = next
            moreLoading = false
        }
    }
    val shown = remember(items, query, shelf) {
        if (shelf == AudioShelf.YtDlp) items else items.filter { matchesSearch(query, it.title, it.artist, it.license) }
    }
    fun loadYtdlp() {
        val text = search.trim()
        if (text.isBlank()) return
        // Raw query or link; OnlineAudio/VideoDownloader turns it into one
        // flat paged search (ytsearch<page end>:...) on demand.
        loadedSite = text
        reload++
    }
    fun previewSound(sound: OnlineSound) {
        // Tap-again on the row that is preparing or verified-playing stops
        // it (player released, focus abandoned, job cancelled). Tapping a
        // different row replaces whatever was playing/preparing.
        if (previewPlayingKey == sound.key || previewLoading == sound.key) {
            previewError = null
            stopPreview()
            return
        }
        stopPreview()
        previewError = null
        previewLoading = sound.key
        val job = scope.launch {
            suspend fun tryPlay(source: String, headers: Map<String, String>): String {
                val result = withTimeoutOrNull(15_000) {
                    previewPlayer.play(
                        source, headers,
                        onCompleted = { if (previewPlayingKey == sound.key) previewPlayingKey = null },
                        onPlaybackError = { message ->
                            if (previewPlayingKey == sound.key) previewPlayingKey = null
                            previewError = previewFailureText(message)
                            Toast.makeText(context, previewFailureText(message), Toast.LENGTH_LONG).show()
                        },
                    )
                }
                // "" means started-and-verified; null is the prepare timeout
                // (neither OnPrepared nor OnError arrived — a stalled CDN
                // response used to leave the row showing "playing" forever).
                return result ?: "Audio preview timed out while preparing"
            }
            var firstError: String? = null
            try {
                // Direct AAC stream when available (playback starts while
                // it buffers, with the resolver's headers), the cached
                // download when there is one, otherwise the smallest
                // format, downloaded once and cached for import.
                val source = OnlineAudio.previewSource(context, sound)
                ensureActive()
                var error = tryPlay(source.uri, source.headers)
                if (error.isNotEmpty()) {
                    firstError = error
                    // Fall back to the downloaded copy through yt-dlp /
                    // the UA-authenticated download path. If the failed
                    // source already was that cached file, drop it first
                    // so download() refetches instead of replaying the
                    // same unplayable bytes.
                    if (source.uri.startsWith("file:")) OnlineAudio.forgetCached(context, sound)
                    val file = OnlineAudio.download(context, sound)
                    currentCoroutineContext().ensureActive()
                    error = tryPlay(Uri.fromFile(file).toString(), emptyMap())
                    if (error.isNotEmpty()) {
                        val combined = previewFailureText("$firstError; downloaded preview also failed: $error")
                        previewError = combined
                        previewPlayingKey = null
                        Toast.makeText(context, combined, Toast.LENGTH_LONG).show()
                        return@launch
                    }
                }
                // Only now — prepared, started and verified audible — may
                // the row claim to be playing.
                previewPlayingKey = sound.key
                previewError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val detail = failureDisplay(e)
                val combined = previewFailureText(
                    if (firstError != null) "$firstError; download failed: $detail" else detail,
                )
                previewError = combined
                previewPlayingKey = null
                Toast.makeText(context, combined, Toast.LENGTH_LONG).show()
            } finally {
                if (previewLoading == sound.key) previewLoading = null
                val self = currentCoroutineContext()[Job]
                if (previewJobRef.value === self) previewJobRef.value = null
            }
        }
        previewJobRef.value = job
    }
    fun add(sound: OnlineSound) {
        if (adding != null) return
        adding = sound.key
        scope.launch {
            try {
                val file = OnlineAudio.download(context, sound)
                val media = audioDeclaration(context, Uri.fromFile(file))
                if (media == null || media.duration <= 0) {
                    Toast.makeText(context, context.getString(R.string.audio_library_add_failed), Toast.LENGTH_LONG).show()
                } else {
                    state.addAudio(media)
                    Toast.makeText(context, context.getString(R.string.audio_library_added), Toast.LENGTH_SHORT).show()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, app.absentmotion.i18n.failureText(context.getString(R.string.audio_library_add_failed), e), Toast.LENGTH_LONG).show()
            } finally {
                adding = null
            }
        }
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Am.Panel).systemBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clickable(onClick = onClose), Alignment.Center) {
                    Icon(ExportIcons.Back, stringResource(R.string.action_close), Modifier.size(24.dp), tint = Am.OnDark)
                }
                Text(stringResource(R.string.audio_library_title), Modifier.weight(1f), color = Am.OnDark, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                if (loading) CircularProgressIndicator(Modifier.padding(end = 16.dp).size(18.dp), color = Am.Accent, strokeWidth = 2.dp)
            }
            Row(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 6.dp)) {
                ShelfTab(stringResource(R.string.audio_library_sfx), shelf == AudioShelf.Sfx, Modifier.weight(1f)) { shelf = AudioShelf.Sfx; search = "" }
                ShelfTab(stringResource(R.string.audio_library_music), shelf == AudioShelf.Music, Modifier.weight(1f)) { shelf = AudioShelf.Music; search = "" }
                ShelfTab(stringResource(R.string.audio_library_custom), shelf == AudioShelf.Custom, Modifier.weight(1f)) { shelf = AudioShelf.Custom; search = "" }
                ShelfTab("yt-dlp", shelf == AudioShelf.YtDlp, Modifier.weight(1f)) { shelf = AudioShelf.YtDlp; search = ""; loadedSite = "" }
            }
            if (shelf == AudioShelf.Custom) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)) {
                    Text(stringResource(R.string.audio_library_custom_hint), color = Am.OnDarkDim, fontSize = 12.sp, lineHeight = 17.sp)
                    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(20.dp)).background(Am.Field).padding(horizontal = 14.dp), Alignment.CenterStart) {
                            BasicTextField(
                                value = site, onValueChange = { site = it }, singleLine = true,
                                textStyle = TextStyle(color = Am.OnDark, fontSize = 13.sp, fontWeight = FontWeight.Normal),
                                cursorBrush = SolidColor(Am.Accent),
                                decorationBox = { inner ->
                                    if (site.isBlank()) Text(stringResource(R.string.audio_library_site), color = Am.OnDarkDim, fontSize = 13.sp)
                                    inner()
                                },
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier.height(40.dp).clip(RoundedCornerShape(20.dp)).background(Am.Accent)
                                .clickable { prefs.edit().putString("site", site).apply(); loadedSite = site; reload++ }.padding(horizontal = 16.dp),
                            Alignment.Center,
                        ) { Text(stringResource(R.string.audio_library_use_site), color = Am.OnAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
            if (shelf == AudioShelf.YtDlp && !ytdlpReady) {
                Column(Modifier.fillMaxWidth().padding(14.dp).clip(RoundedCornerShape(12.dp)).background(Am.Card).padding(12.dp)) {
                    Text("yt-dlp add-on", color = Am.OnDark, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text("Downloads the one-time Python + yt-dlp dependency into app storage. No account or external app is required.", Modifier.padding(top = 4.dp), color = Am.OnDarkDim, fontSize = 11.sp, lineHeight = 15.sp)
                    if (installing) {
                        Spacer(Modifier.height(8.dp))
                        Box(Modifier.fillMaxWidth().height(3.dp).background(Am.Well)) { Box(Modifier.fillMaxWidth(installProgress.coerceIn(0f, 1f)).height(3.dp).background(Am.Accent)) }
                    }
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp).height(36.dp).clip(RoundedCornerShape(18.dp)).background(Am.Accent).clickable(enabled = !installing) {
                        installEngine(reinstall = false)
                    }, Alignment.Center) { Text(if (installing) "Installing…" else "Download yt-dlp", color = Am.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                SearchField(
                    search, { search = it }, Modifier.weight(1f).height(38.dp),
                    hint = if (shelf == AudioShelf.YtDlp) "Search YouTube or paste a link" else stringResource(R.string.audio_library_search, ""),
                )
                if (shelf == AudioShelf.YtDlp) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier.height(38.dp).clip(RoundedCornerShape(19.dp)).background(Am.Accent)
                            .clickable(enabled = search.isNotBlank() && ytdlpReady) { loadYtdlp() }.padding(horizontal = 14.dp),
                        Alignment.Center,
                    ) { Text("Search", color = Am.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                }
            }
            if (previewError != null) {
                val text = previewError.orEmpty()
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp)
                        .clip(RoundedCornerShape(8.dp)).background(Am.Card)
                        .clickable { previewError = null }.padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text(text, color = Am.OnDark, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
            when {
                loading && items.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Text(stringResource(R.string.audio_library_load), color = Am.OnDarkDim, fontSize = 14.sp)
                }
                failure != null && items.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
                    val text = failure.orEmpty()
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text,
                            color = Am.OnDarkDim, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (shelf == AudioShelf.Sfx || shelf == AudioShelf.Music || loadedSite.isNotBlank()) {
                                Box(
                                    Modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).background(Am.Well)
                                        .clickable(enabled = !loading) { failure = null; reload++ }.padding(horizontal = 16.dp),
                                    Alignment.Center,
                                ) { Text("Retry", color = Am.OnDark, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                            }
                            if (failureNeedsInstall) {
                                Box(
                                    Modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).background(Am.Accent)
                                        .clickable(enabled = !installing) { installEngine(reinstall = true) }.padding(horizontal = 16.dp),
                                    Alignment.Center,
                                ) { Text(if (installing) "Installing…" else "Download yt-dlp", color = Am.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                            }
                        }
                        if (installing) {
                            Spacer(Modifier.height(10.dp))
                            Box(Modifier.width(180.dp).height(3.dp).background(Am.Well)) { Box(Modifier.fillMaxWidth(installProgress.coerceIn(0f, 1f)).height(3.dp).background(Am.Accent)) }
                        }
                    }
                }
                shown.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
                    Text(stringResource(R.string.audio_library_empty), color = Am.OnDarkDim, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    itemsIndexed(shown.distinctBy { it.key }, key = { index, sound -> "$index:${sound.key}" }) { _, sound ->
                        val playing = previewPlayingKey == sound.key
                        val loadingPreview = previewLoading == sound.key
                        // Always tappable: tapping a preparing row cancels it.
                        Row(Modifier.fillMaxWidth().height(62.dp).clickable { previewSound(sound) }.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(42.dp).clip(CircleShape).background(if (playing) Am.Accent else Am.Well), Alignment.Center) {
                                if (loadingPreview) CircularProgressIndicator(Modifier.size(17.dp), color = Am.Accent, strokeWidth = 2.dp)
                                else Icon(if (playing) ChromeIcons.Pause else ChromeIcons.Play, null, Modifier.size(17.dp), tint = if (playing) Am.OnAccent else Am.OnDark)
                            }
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(sound.title, color = if (playing) Am.Accent else Am.OnDark, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    listOf(sound.artist, sound.license).filter { it.isNotBlank() }.joinToString(" · "),
                                    color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box(Modifier.size(52.dp).clickable(enabled = adding == null) { add(sound) }, Alignment.Center) {
                                if (adding == sound.key) CircularProgressIndicator(Modifier.size(18.dp), color = Am.Accent, strokeWidth = 2.dp)
                                else Icon(ChromeIcons.Plus, stringResource(R.string.audiotab_add), Modifier.size(20.dp), tint = Am.OnDark)
                            }
                        }
                    }
                    if (hasMore && !loading) item(key = "load-more") {
                        Box(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp).height(44.dp)
                                .clip(RoundedCornerShape(22.dp)).background(Am.Well)
                                .clickable(enabled = !moreLoading) { loadMore() },
                            Alignment.Center,
                        ) {
                            if (moreLoading) CircularProgressIndicator(Modifier.size(18.dp), color = Am.Accent, strokeWidth = 2.dp)
                            else Text("Load more", color = Am.OnDark, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Preview player for this sheet only (the shared SoundPreview in
 * AudioTab.kt sets no audio attributes/focus/headers and swallows
 * MediaPlayer errors, which made direct yt-dlp streams fail silently).
 * [play] returns "" only after OnPrepared + start() + isPlaying verify
 * playback actually started; every other outcome is an error string the
 * caller surfaces and falls back from.
 */
private class LibrarySoundPreview(private val context: Context) {
    private var player: MediaPlayer? = null
    private var focusRequest: AudioFocusRequest? = null
    private var audioManager: AudioManager? = null
    private var generation = 0
    private var startedGeneration = -1
    private var onCompleted: (() -> Unit)? = null
    private var onPlaybackError: ((String) -> Unit)? = null

    fun stop() {
        generation++
        startedGeneration = -1
        onCompleted = null
        onPlaybackError = null
        releasePlayer()
        abandonFocus()
    }

    suspend fun play(
        source: String,
        headers: Map<String, String>,
        onCompleted: () -> Unit,
        onPlaybackError: (String) -> Unit,
    ): String = suspendCancellableCoroutine { cont ->
        stop()
        val gen = ++generation
        this.onCompleted = onCompleted
        this.onPlaybackError = onPlaybackError
        startedGeneration = -1

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        // Explicit USAGE_MEDIA + transient focus: without attributes the
        // player inherits whatever stream/route the last player left, and
        // without focus another app (or the editor preview) can hold
        // sound output while this row claimed to be playing.
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        audioManager = manager
        if (manager != null) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener(
                    object : AudioManager.OnAudioFocusChangeListener {
                        override fun onAudioFocusChange(change: Int) {
                            if (gen != this@LibrarySoundPreview.generation) return
                            if (change == AudioManager.AUDIOFOCUS_LOSS ||
                                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
                            ) {
                                val message = "Audio preview stopped: another app took sound output (audio focus lost)"
                                if (cont.isActive) {
                                    this@LibrarySoundPreview.fail(gen, cont, message)
                                } else if (this@LibrarySoundPreview.startedGeneration == gen) {
                                    val callback = this@LibrarySoundPreview.onPlaybackError
                                    this@LibrarySoundPreview.stop()
                                    callback?.invoke(message)
                                }
                            }
                        }
                    },
                    Handler(Looper.getMainLooper()),
                )
                .build()
            focusRequest = request
            val granted = runCatching { manager.requestAudioFocus(request) }
                .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!granted) {
                this@LibrarySoundPreview.onCompleted = null
                this@LibrarySoundPreview.onPlaybackError = null
                abandonFocus()
                if (cont.isActive) cont.resume("Audio preview failed: sound output is busy in another app (audio focus denied)")
                return@suspendCancellableCoroutine
            }
        }

        val mp = MediaPlayer()
        player = mp
        try {
            mp.setAudioAttributes(attributes)
            mp.setVolume(1f, 1f)
            mp.setOnPreparedListener { prepared ->
                if (gen != generation) return@setOnPreparedListener
                try {
                    val tracks = runCatching { prepared.trackInfo }.getOrNull()
                    if (!tracks.isNullOrEmpty() && tracks.none { it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO }) {
                        fail(gen, cont, "Audio preview failed: stream has no audio track")
                        return@setOnPreparedListener
                    }
                    prepared.start()
                    if (!prepared.isPlaying) {
                        fail(gen, cont, "Audio preview failed: player prepared but did not start")
                        return@setOnPreparedListener
                    }
                    startedGeneration = gen
                    Log.i("AMAudioPreview", "preview started, duration=${prepared.duration} ms")
                    if (cont.isActive) cont.resume("")
                } catch (e: Exception) {
                    fail(gen, cont, "Audio preview failed: player start failed (${e.message ?: e.javaClass.simpleName})")
                }
            }
            mp.setOnErrorListener { _, what, extra ->
                if (gen != generation) return@setOnErrorListener true
                val message = describePlayerError(what, extra)
                Log.w("AMAudioPreview", "$message")
                if (cont.isActive) {
                    fail(gen, cont, message)
                } else if (startedGeneration == gen) {
                    val callback = onPlaybackError
                    stop()
                    callback.invoke(message)
                }
                true
            }
            mp.setOnCompletionListener {
                if (gen != generation) return@setOnCompletionListener
                val callback = onCompleted
                stop()
                callback.invoke()
            }
            mp.setOnInfoListener { _, what, extra ->
                Log.i("AMAudioPreview", "preview info what=$what extra=$extra")
                false
            }
            val uri = Uri.parse(source)
            if (headers.isNotEmpty() && (uri.scheme == "http" || uri.scheme == "https")) {
                mp.setDataSource(context, uri, headers)
            } else {
                mp.setDataSource(context, uri)
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            if (gen == generation) {
                releasePlayer()
                abandonFocus()
            }
            if (cont.isActive) {
                cont.resume("Audio preview failed: cannot open audio (${e.message ?: e.javaClass.simpleName})")
            }
        }
        cont.invokeOnCancellation {
            if (gen == generation) stop()
        }
    }

    private fun fail(gen: Int, cont: CancellableContinuation<String>, message: String) {
        if (gen != generation) return
        if (cont.isActive) cont.resume(message)
    }

    private fun describePlayerError(what: Int, extra: Int): String {
        val whatText = when (what) {
            MediaPlayer.MEDIA_ERROR_SERVER_DIED -> "server died"
            MediaPlayer.MEDIA_ERROR_UNKNOWN -> "unknown error"
            else -> "error $what"
        }
        val extraText = when (extra) {
            MediaPlayer.MEDIA_ERROR_IO -> "I/O or HTTP failure (an expired or 403 direct stream is common)"
            MediaPlayer.MEDIA_ERROR_MALFORMED -> "malformed media"
            MediaPlayer.MEDIA_ERROR_UNSUPPORTED -> "unsupported format"
            MediaPlayer.MEDIA_ERROR_TIMED_OUT -> "timed out"
            MediaPlayer.MEDIA_ERROR_NOT_VALID_FOR_PROGRESSIVE_PLAYBACK -> "not valid for progressive playback"
            MediaPlayer.MEDIA_ERROR_SERVER_DIED -> "server died"
            else -> "detail $extra"
        }
        return "Audio preview failed: $whatText, $extraText (what=$what, extra=$extra)"
    }

    private fun releasePlayer() {
        val old = player
        player = null
        if (old != null) runCatching { old.release() }
    }

    private fun abandonFocus() {
        val request = focusRequest
        focusRequest = null
        val manager = audioManager
        audioManager = null
        if (request != null && manager != null) runCatching { manager.abandonAudioFocusRequest(request) }
    }
}

@Composable
private fun ShelfTab(label: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.fillMaxWidth().fillMaxHeight().clickable(onClick = onClick), Alignment.Center) {
        Text(label, color = if (active) Am.Accent else Am.OnDarkDim, fontSize = 13.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth(0.6f).height(2.dp).background(if (active) Am.Accent else Color.Transparent))
    }
}


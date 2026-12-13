package app.absentmotion.ui.home

import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.absentmotion.R
import app.absentmotion.tools.SaveMode
import app.absentmotion.tools.VideoDownloader
import app.absentmotion.ui.editor.TextIcons
import app.absentmotion.ui.export.ExportIcons
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.withUiFont
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal data class TikTokItem(
    val id: String,
    val url: String,
    val title: String,
    val author: String,
    val cover: String? = null,
    /** Declared (search page / video page) or probed values; null until known.
     *  Cards render instantly without them and update in place when filled. */
    val durationSec: Int? = null,
    val fps: Float? = null,
    val bitrateKbps: Int? = null,
    /** Video-page `createTime` (unix seconds) when a harvest/probe read it;
     *  null for bare search/mirror cards until then. Date filters hide
     *  nulls (counted in the UI note); "All" always shows them. */
    val createTimeSec: Long? = null,
)

/** Merges a later copy of the same video (new source batch / probe result)
 *  into the displayed one: richer title/cover win, known meta is kept. */
private fun mergeTikTokItem(old: TikTokItem, new: TikTokItem): TikTokItem {
    fun realTitle(t: String) = t.isNotBlank() && !t.startsWith("TikTok ·")
    val title = when {
        old.title == new.title -> old.title
        !realTitle(old.title) && realTitle(new.title) -> new.title
        !realTitle(new.title) -> old.title
        else -> if (new.title.length > old.title.length) new.title else old.title
    }
    return old.copy(
        title = title,
        cover = new.cover ?: old.cover,
        durationSec = new.durationSec ?: old.durationSec,
        fps = new.fps ?: old.fps,
        bitrateKbps = new.bitrateKbps ?: old.bitrateKbps,
        createTimeSec = old.createTimeSec ?: new.createTimeSec,
    )
}

internal fun formatClockSec(sec: Int): String =
    if (sec < 0) "--:--" else "%d:%02d".format(sec / 60, sec % 60)

/** One-line card chip, e.g. "60 fps · 0:32 · 2.4 Mb/s". Null when the video
 *  carries no known meta yet (the card itself never waits for this). */
internal fun cardMetaLabel(item: TikTokItem): String? {
    val parts = mutableListOf<String>()
    item.fps?.takeIf { it > 0f }?.let { parts += "%.0f fps".format(it) }
    item.durationSec?.takeIf { it > 0 }?.let { parts += formatClockSec(it) }
    item.bitrateKbps?.takeIf { it > 0 }?.let { kbps ->
        parts += if (kbps >= 1000) "%.1f Mb/s".format(kbps / 1000.0) else "$kbps kb/s"
    }
    return parts.joinToString(" · ").takeIf { it.isNotBlank() }
}

/** Date-filter chips. [windowSec] null = All (no filtering, unknown-date
 *  items stay visible). Any other chip keeps only items whose known
 *  create time falls inside the window; unknown-date items are hidden
 *  but counted in the UI note (see TikTokScreen). Order never changes:
 *  filtering only drops items, it never sorts/reshuffles. */
private enum class DateFilter(val label: String, val windowSec: Long?) {
    Day("Recently added · 24h", 24L * 3_600L),
    Week("Last week", 7L * 86_400L),
    Month("Last month", 30L * 86_400L),
    Year("Last year", 365L * 86_400L),
    All("All", null),
}

private fun dateFilterMatches(item: TikTokItem, filter: DateFilter, nowSec: Long): Boolean {
    val window = filter.windowSec ?: return true
    val created = item.createTimeSec ?: return false
    return created >= nowSec - window
}

/** Short relative age for a card whose create time is known. */
internal fun relativeDateLabel(createTimeSec: Long, nowSec: Long): String {
    val diff = (nowSec - createTimeSec).coerceAtLeast(0L)
    return when {
        diff < 60L -> "just now"
        diff < 3_600L -> "${diff / 60} min ago"
        diff < 86_400L -> "${diff / 3_600}h ago"
        diff < 7L * 86_400L -> "${diff / 86_400} days ago"
        diff < 30L * 86_400L -> "${diff / (7L * 86_400L)}w ago"
        diff < 365L * 86_400L -> "${diff / (30L * 86_400L)} mo ago"
        else -> "${diff / (365L * 86_400L)}y ago"
    }
}

/** First plausible `createTime` (unix seconds, or ms normalised down)
 *  in a video page. TikTok's itemStruct carries it as a quoted string. */
internal fun parseCreateTimeSec(page: String): Long? {
    val raw = Regex(""""(?:createTime|create_time)"\s*:\s*"?(\d{10,16})""").find(page)
        ?.groupValues?.getOrNull(1)?.toLongOrNull() ?: return null
    val sec = if (raw >= 100_000_000_000L) raw / 1_000L else raw
    return sec.takeIf { it in 1_000_000_000L..4_102_444_800L }
}

/** Caption candidates from a video page: every `"desc":"…"` JSON string
 *  (the itemStruct one is the full caption; truncated oEmbed/search
 *  summaries are NOT used here) plus meta/og descriptions. Longest
 *  first, de-duplicated, capped — callers scan all of them for links. */
internal fun extractDescCandidates(page: String): List<String> {
    val out = mutableListOf<String>()
    Regex(""""desc"\s*:\s*"((?:[^"\\]|\\.)*)"""").findAll(page).forEach { match ->
        val raw = match.groupValues[1]
        val decoded = runCatching { JSONObject("{\"d\":\"$raw\"}").optString("d") }
            .getOrDefault(raw)
        if (decoded.isNotBlank()) out += decoded
    }
    Regex("""<meta[^>]+(?:name|property)\s*=\s*"(?:description|og:description)"[^>]*\bcontent\s*=\s*"([^"]*)""")
        .findAll(page).forEach { match ->
            val value = match.groupValues[1].replace("&quot;", "\"").replace("&amp;", "&").trim()
            if (value.isNotBlank()) out += value
        }
    Regex("""<meta[^>]+content\s*=\s*"([^"]*)"[^>]*(?:name|property)\s*=\s*"(?:description|og:description)""")
        .findAll(page).forEach { match ->
            val value = match.groupValues[1].replace("&quot;", "\"").replace("&amp;", "&").trim()
            if (value.isNotBlank()) out += value
        }
    return out.distinct().sortedByDescending { it.length }.take(3)
}

/** Bounded parallelism for per-card probing (fps/frame) across the whole
 *  screen: at most two probes touch the network/decoders at once, however
 *  fast the user scrolls. Waiters are cancelled with their card. */
private val cardProbeGate = Semaphore(2)

/** Creator + engagement counts shown in the preview overlay. */
private data class TikTokInfo(
    val author: String,
    val avatar: String? = null,
    val likes: Long = 0,
    val comments: Long = 0,
    val shares: Long = 0,
    val plays: Long = 0,
    val createTimeSec: Long? = null,
)

internal fun compactCount(value: Long): String = when {
    value <= 0L -> "0"
    value < 1_000L -> value.toString()
    value < 10_000L -> "%.1fK".format(value / 1_000.0).trimEnd('0').trimEnd('.')
    value < 1_000_000L -> "${value / 1_000}K"
    value < 10_000_000L -> "%.1fM".format(value / 1_000_000.0).trimEnd('0').trimEnd('.')
    else -> "${value / 1_000_000}M"
}

private fun parseSearchSummary(raw: String?): Pair<List<TikTokItem>, Boolean>? {
    if (raw.isNullOrBlank() || raw == "null") return null
    val text = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull() ?: return null
    if (text.isBlank()) return null
    val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
    val arr = root.optJSONArray("items") ?: return null
    val out = (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val url = o.optString("url").substringBefore("?")
        val id = Regex("""/video/(\d+)""").find(url)?.groupValues?.get(1) ?: return@mapNotNull null
        val author = url.substringAfter("@", "").substringBefore("/")
        val title = o.optString("text").lines().firstOrNull { it.isNotBlank() }?.trim()?.take(140)
            ?: "TikTok · @$author"
        TikTokItem(
            id, url, title, "@$author",
            o.optString("cover").takeIf { it.startsWith("http") },
            durationSec = o.optInt("dur").takeIf { it > 0 },
            // Web-search scrape may carry an approximate age (see
            // TIKTOK_SEARCH_JS); exact createTime arrives via harvest.
            createTimeSec = (o.optLong("ct", 0L).takeIf { it > 0 }
                ?: o.optLong("createTime", 0L).takeIf { it > 0 })?.let { raw ->
                (if (raw >= 100_000_000_000L) raw / 1_000L else raw).takeIf { it >= 1_000_000_000L }
            },
        )
    }.distinctBy { it.id }
    return out to root.optBoolean("verify")
}

private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36"

// Time budgets (ms). First paint is a TARGET only (streaming batches
// paint the grid the moment any source answers, usually <10s): it is
// NOT a failure deadline and must never cancel a slower source that may
// be the only one to succeed. A search succeeds if ANY source returns
// items within TOTAL_SEARCH_BUDGET_MS; a visible TikTok verification
// extends the empty-grid wait to VERIFY_SEARCH_BUDGET_MS (the user is
// solving it). Once results paint, the settling indicator shows only
// briefly (SETTLING_VISIBLE_MS) while sources keep merging late batches
// silently in the background.
private const val TOTAL_SEARCH_BUDGET_MS = 30_000L
private const val VERIFY_SEARCH_BUDGET_MS = 60_000L
private const val SETTLING_VISIBLE_MS = 6_000L
private const val WEB_SEARCH_BUDGET_MS = 25_000L
private const val HARVEST_ITEM_BUDGET_MS = 16_000L
private const val HARVEST_CAP_PER_PAGE = 24
private const val HARVEST_PARALLEL = 2
// Background comment paging after first paint (never blocks the grid):
// up to 6 API pages (~300 comments vs the old 2), each with short socket
// timeouts, and a hard internal deadline so a partial result is RETURNED
// instead of being discarded by the caller's outer timeout.
private const val HARVEST_COMMENT_PAGES = 6
private const val HARVEST_COMMENT_BUDGET_MS = 11_000L

/** Quick-search seeds ("Popular" chips shown before typing). These are
 *  search TERMS users actually type (mirrored by TikTok's own suggestion
 *  service) — tapping one runs a normal search; they are never results. */
private val TikTokSearchSeeds = listOf(
    "alight motion preset",
    "xml alight motion",
    "mlbb alight motion",
    "alight motion xml",
    "alight motion preset link",
)

/** Link action pill with a real Material/Home icon and a >=36dp touch
 *  target (the old text-only 24dp pill was easy to miss/tap-through). */
@Composable
private fun LinkPill(label: String, color: Color, icon: ImageVector? = null, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(color).clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(16.dp), tint = Color.White)
                Spacer(Modifier.width(6.dp))
            }
            Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun TikTokCard(
    item: TikTokItem,
    harvestedLinks: List<String> = emptyList(),
    knownPlayUrl: String? = null,
    onMeta: (TikTokItem) -> Unit = {},
    onOpen: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    // Lazy, bounded, strictly budgeted probe: the card paints immediately
    // with whatever meta it already declares, then a background probe (max
    // 2 at a time screen-wide, 8s per card, cancelled when the card leaves
    // the grid) fills in real fps/duration/bitrate — and a grabbed frame
    // for cover-less results — updating this card in place via onMeta.
    var thumbFile by remember(item.id, item.cover) { mutableStateOf<File?>(null) }
    LaunchedEffect(item.id, knownPlayUrl) {
        if (item.fps != null && item.durationSec != null && item.bitrateKbps != null &&
            (item.cover != null || thumbFile != null)
        ) return@LaunchedEffect
        // The background link harvest often supplies a play URL for free;
        // give it a brief head start so the card probe doesn't re-fetch
        // the same video page the harvest just read.
        if (knownPlayUrl == null) delay(2_000)
        val probe = withTimeoutOrNull(8_000) {
            TikTokWeb.probeCard(item, knownPlayUrl, context.cacheDir)
        } ?: return@LaunchedEffect
        if (probe.thumb != null) thumbFile = probe.thumb
        if (probe.fps != null || probe.durationSec != null || probe.bitrateKbps != null) {
            onMeta(
                item.copy(
                    fps = probe.fps ?: item.fps,
                    durationSec = probe.durationSec ?: item.durationSec,
                    bitrateKbps = probe.bitrateKbps ?: item.bitrateKbps,
                ),
            )
        }
    }
    // Title links are instant; harvested caption/comment links are merged
    // in by the parent as the background scan completes (badges appear
    // in place, never blocking the list).
    val links = remember(item.id, item.title, harvestedLinks) {
        (scanLinks(item.title) + harvestedLinks).distinct()
    }
    val drive = remember(item.id, links) { driveLinksOf(links).firstOrNull() }
    val alight = remember(item.id, links) { alightLinksOf(links).firstOrNull() }
    val audioFile = remember(item.id, links) { audioFileLinksOf(links).firstOrNull() }
    val metaLabel = remember(item.id, item.fps, item.durationSec, item.bitrateKbps) { cardMetaLabel(item) }
    Column {
        Box(
            Modifier.fillMaxWidth().aspectRatio(9f / 16f).clip(RoundedCornerShape(14.dp))
                .background(Am.HomeBg).clickable { onOpen() },
        ) {
            // Placeholder layer: visible until (and unless) the cover
            // image or a probed frame actually arrives, so cards never
            // sit blank or pop layout while thumbnails load.
            Box(Modifier.fillMaxSize().background(Am.HomeBg), Alignment.Center) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(30.dp), tint = Am.HomeAccent)
            }
            when {
                item.cover != null -> coil3.compose.AsyncImage(item.cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                thumbFile != null -> coil3.compose.AsyncImage(thumbFile, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            if (metaLabel != null) {
                Box(
                    Modifier.align(Alignment.TopStart).padding(6.dp)
                        .clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                ) {
                    Text(metaLabel, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(96.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.68f)))),
            )
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(10.dp)) {
                Text(item.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(item.author, color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
                item.createTimeSec?.let { created ->
                    Text(
                        relativeDateLabel(created, System.currentTimeMillis() / 1_000L),
                        color = Color.White.copy(alpha = 0.65f), fontSize = 10.sp, maxLines = 1,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }
        }
        if (drive != null || alight != null || audioFile != null) {
            Row(
                Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (drive != null) LinkPill("Drive", Color(0xFF2E9E63), HomeIcons.Link) { uriHandler.openUri(drive) }
                if (alight != null) LinkPill("Alight", Am.Accent, HomeIcons.ImportFile) { uriHandler.openUri(alight) }
                if (audioFile != null) LinkPill("Audio", Am.Navy, HomeIcons.Audio) { uriHandler.openUri(audioFile) }
            }
        }
    }
}

/** Links mentioned in a description or comment, de-duplicated in order.
 *  Creators often type bare domains without a scheme ("drive.google.com/…",
 *  "www.alight.link/…"), so those are picked up and normalized too. */
internal fun scanLinks(text: String): List<String> {
    fun clean(value: String) = value.trim().trimEnd('.', ',', ')', ']', '}', '"', '\'')
    val found = mutableListOf<Pair<Int, String>>()
    Regex("""https?://[^\s<>"')\]}]+""").findAll(text).forEach { found += it.range.first to clean(it.value) }
    val knownHosts = listOf(
        "drive.google.com", "drive.usercontent.google.com", "alightcreative.com",
        "alight.link", "dropbox.com", "bit.ly", "tinyurl.com", "t.co", "cutt.ly", "is.gd", "rb.gy",
        "vt.tiktok.com", "vm.tiktok.com", "tiny.cc",
    )
    Regex("""(?:www\.)?[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+(?:/[^\s<>"')\]}]*)?""").findAll(text).forEach { match ->
        val value = clean(match.value)
        val host = value.substringBefore('/').lowercase()
        val known = knownHosts.any { host == it || host.endsWith(".$it") }
        if (known || host.startsWith("www.") || '/' in value) {
            found += match.range.first to if (value.startsWith("http")) value else "https://$value"
        }
    }
    return found.sortedBy { it.first }.map { it.second }.filter { it.length > 12 }.distinct().toList()
}

internal fun driveLinksOf(links: List<String>): List<String> =
    links.filter { it.contains("drive.google.com", true) || it.contains("drive.usercontent.google.com", true) }

internal fun alightLinksOf(links: List<String>): List<String> =
    links.filter { it.contains("alightcreative.com", true) || it.contains("alight.link", true) || it.contains("/alight", true) }

/** Importer-candidate classification, shared by the cards, the preview
 *  buttons and [TikTokWeb.xml] so every surface agrees: Drive/Dropbox
 *  file links, direct .xml files, Drive `/file/d/` shares and Alight
 *  preset links are exactly what the XML importer tries to download. */
internal fun isXmlCandidate(link: String): Boolean {
    val lower = link.lowercase()
    val path = lower.substringBefore('?')
    return lower.contains("drive.google.com") || lower.contains("drive.usercontent.google.com") ||
        lower.contains("dropbox.com") || path.endsWith(".xml") || lower.contains("/file/d/") ||
        lower.contains("alightcreative.com") || lower.contains("alight.link")
}

internal fun xmlLinksOf(links: List<String>): List<String> = links.filter(::isXmlCandidate)

/** Direct audio-file links (.mp3/.m4a/…) mentioned in caption/comments. */
internal fun audioFileLinksOf(links: List<String>): List<String> =
    links.filter { Regex("""\.(mp3|m4a|wav|ogg|opus|flac)(\?.*)?$""", RegexOption.IGNORE_CASE).containsMatchIn(it.substringBefore('#')) }

/** Extracts the playable address from a loaded TikTok player page. */
internal const val TIKTOK_PLAY_JS =
    """(function(){try{var s=document.getElementById('__UNIVERSAL_DATA_FOR_REHYDRATION__')||document.getElementById('SIGI_STATE');if(!s)return '';var r=JSON.parse(s.textContent);function f(n){if(!n||typeof n!=='object')return null;if(n.itemStruct)return n.itemStruct;for(var k in n){var x=f(n[k]);if(x)return x;}return null;}var v=(f(r)||{}).video||{};if(typeof v.playAddr==='string'&&v.playAddr)return v.playAddr;var bi=v.bitrateInfo||[];for(var i=0;i<bi.length;i++){var p=bi[i].PlayAddr;if(p&&p.UrlList&&p.UrlList[0])return p.UrlList[0];}var pa=v.playAddr||v.PlayAddr;if(pa&&pa.UrlList&&pa.UrlList[0])return pa.UrlList[0];return '';}catch(e){return '';}})()"""

internal fun parsePlayArg(raw: String?): String? {
    if (raw.isNullOrBlank() || raw == "null") return null
    val text = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull() ?: return null
    return text.takeIf { it.startsWith("http") }
}

/** Reads TikTok's own search results from the rendered search page DOM. */
internal const val TIKTOK_SEARCH_JS =
    """(function(){try{var a=document.querySelectorAll('a[href*="/video/"]');var seen={},out=[];for(var i=0;i<a.length&&out.length<48;i++){var h=(a[i].href||'').split('?')[0];if(!h||seen[h])continue;seen[h]=1;var holder=a[i];for(var j=0;j<6&&holder;j++){if(holder.innerText&&holder.innerText.trim().length>12)break;holder=holder.parentElement;}var img=a[i].querySelector('img')||(holder?holder.querySelector('img'):null);var tx=(holder?holder.innerText:'');var dm=tx.match(/(\d{1,2}):(\d{2})/);var dur=dm?(+dm[1])*60+(+dm[2]):0;var rm=tx.match(/(\d+)\s*(second|minute|hour|day|week|month|year)s?\s*ago/i);var ct=0;if(rm){var nn=+rm[1],uu=rm[2].toLowerCase();var mult=uu=='minute'?60:uu=='hour'?3600:uu=='day'?86400:uu=='week'?604800:uu=='month'?2592000:uu=='year'?31536000:1;ct=Math.floor(Date.now()/1000)-nn*mult;}out.push({url:h,cover:img?(img.src||''):'' ,text:tx.slice(0,240),dur:dur,ct:ct});}var t=(document.body&&document.body.innerText||'').slice(0,3000);var verify=/verify|captcha|Please wait|drag the slider|Security check/i.test(t)&&out.length===0;return JSON.stringify({items:out,verify:verify});}catch(e){return '';}})()"""

/** TikTok search field with a WORKING IME action: the shared
 *  SearchField's onSearch only clears focus (SearchField.kt:107), which
 *  is why the keyboard Go/Search key did nothing here. This field wires
 *  Search/Go/Send to [onSubmit] and hides the keyboard on submit. */
@Composable
private fun TikTokSearchField(
    text: String,
    onChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "",
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val submit = {
        keyboard?.hide()
        onSubmit()
    }
    Row(
        modifier.clip(RoundedCornerShape(10.dp)).background(Am.Card).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(TextIcons.Search, null, Modifier.size(18.dp), tint = Am.HomeDim)
        BasicTextField(
            value = text,
            onValueChange = onChange,
            modifier = Modifier.weight(1f).padding(start = 8.dp),
            textStyle = TextStyle(color = Am.Navy, fontSize = 15.sp).withUiFont(),
            singleLine = true,
            cursorBrush = SolidColor(Am.Navy),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = { submit() },
                onGo = { submit() },
                onSend = { submit() },
            ),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) {
                        Text(hint, color = Am.HomeDim, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    inner()
                }
            },
        )
        if (text.isNotEmpty()) {
            Box(Modifier.size(36.dp).clickable { onChange("") }, Alignment.Center) {
                Icon(HomeIcons.Close, "Clear search", Modifier.size(18.dp), tint = Am.Navy)
            }
        }
    }
}

@Composable
internal fun TikTokScreen(onClose: () -> Unit, onImportXml: (Uri) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<TikTokItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var moreLoading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var searchProgress by remember { mutableFloatStateOf(0f) }
    var searchStartedAt by remember { mutableLongStateOf(0L) }
    var etaText by remember { mutableStateOf("") }
    var settling by remember { mutableStateOf(false) }
    LaunchedEffect(loading, moreLoading, settling) {
        while (loading || moreLoading || settling) {
            val elapsed = System.currentTimeMillis() - searchStartedAt
            val p = searchProgress
            etaText = when {
                searchStartedAt <= 0L -> ""
                p <= 0.02f -> "Estimating…"
                elapsed <= 0 -> ""
                else -> {
                    val remaining = (elapsed * (1f - p) / p).toLong() / 1000
                    if (remaining < 60) "${remaining}s left" else "${remaining / 60}m ${remaining % 60}s left"
                }
            }
            delay(250)
        }
        etaText = ""
    }
    // Preview pager snapshot: opening a card captures the CURRENT
    // (filtered) result list + index, so swiping pages through exactly
    // those results and closing scrolls the grid to the same card.
    var previewOpen by remember { mutableStateOf(false) }
    var previewItems by remember { mutableStateOf<List<TikTokItem>>(emptyList()) }
    var previewIndex by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf<String?>(null) }
    var dateFilter by remember { mutableStateOf(DateFilter.All) }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var lastSubmittedQuery by remember { mutableStateOf("") }
    val gridState = rememberLazyGridState()
    // Filtered view of the results: same order, unknown-date items kept
    // only under All (hidden+counted under a date chip — see UI note).
    val filteredItems = remember(items, dateFilter) {
        val nowSec = System.currentTimeMillis() / 1_000L
        items.filter { dateFilterMatches(it, dateFilter, nowSec) }
    }
    val unknownDateCount = remember(items) { items.count { it.createTimeSec == null } }

    // Realtime suggestions: >=2 chars, ~300ms debounce (the key change
    // cancels/restarts this effect), 3s bounded fetch, TikTok's own
    // suggestion service, cached in TikTokWeb. Never blocks/substitutes
    // a real search: submitting hides them and sets lastSubmittedQuery.
    LaunchedEffect(query) {
        val q = query.trim()
        if (q.length < 2 || q.equals(lastSubmittedQuery, ignoreCase = true)) {
            suggestions = emptyList()
            return@LaunchedEffect
        }
        delay(300)
        val fetched = withTimeoutOrNull(3_000) { TikTokWeb.suggestions(q) } ?: emptyList()
        suggestions = fetched
            .filter { !it.equals(q, ignoreCase = true) }
            .distinctBy { it.lowercase() }
            .take(8)
    }
    // Streaming/progressive state: first results paint as soon as any
    // source answers; `settling` keeps a subtle progress line afterwards
    // while the remaining sources/merges finish in the background.
    var timedOut by remember { mutableStateOf(false) }
    var searchFailureReason by remember { mutableStateOf<String?>(null) }
    var searchGen by remember { mutableIntStateOf(0) }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var loadMoreJob by remember { mutableStateOf<Job?>(null) }
    var harvestedLinks by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    var playUrls by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var scanActive by remember { mutableStateOf(false) }
    var scannedCount by remember { mutableIntStateOf(0) }
    var scanTotal by remember { mutableIntStateOf(0) }
    var scanCommentsChecked by remember { mutableIntStateOf(0) }
    // Serializes every items/map mutation (streaming callbacks arrive on
    // IO threads); harvest bookkeeping lives here too, off snapshot state.
    val mergeLock = remember { Any() }
    val harvestJobs = remember { mutableListOf<Job>() }
    val harvestQueued = remember { mutableSetOf<String>() }
    var harvestTaken by remember { mutableIntStateOf(0) }

    fun bumpProgress(fraction: Float) {
        synchronized(mergeLock) {
            if (fraction > searchProgress) searchProgress = fraction.coerceIn(0f, 1f)
        }
    }

    /** Merges a streamed batch into the grid in place (insertion order,
     *  existing cards keep their identity); returns newly appeared items. */
    fun mergeIntoItems(batch: List<TikTokItem>, onlyExisting: Boolean = false): List<TikTokItem> {
        if (batch.isEmpty()) return emptyList()
        val added = mutableListOf<TikTokItem>()
        synchronized(mergeLock) {
            val byId = LinkedHashMap<String, TikTokItem>()
            items.forEach { byId[it.id] = it }
            var changed = false
            for (raw in batch) {
                val old = byId[raw.id]
                when {
                    old == null && !onlyExisting -> {
                        byId[raw.id] = raw; added += raw; changed = true
                    }
                    old != null -> {
                        val merged = mergeTikTokItem(old, raw)
                        if (merged != old) { byId[raw.id] = merged; changed = true }
                    }
                }
            }
            if (changed) items = byId.values.toList()
        }
        return added
    }

    /** Background caption+comment link hunt, started only after results
     *  paint: two items at a time, badges land in place. Capped per page
     *  (then reset by Load more) so a 60-result search doesn't fan out
     *  into 60 page+comment fetches at once. [forceRefreshAllowance]
     *  (date-filter tap) resets the cap once so unknown-date items get
     *  a bounded background pass to learn their create time. */
    fun scheduleLinkHarvest(fresh: List<TikTokItem>, gen: Int, forceRefreshAllowance: Boolean = false) {
        if (forceRefreshAllowance) synchronized(mergeLock) { harvestTaken = 0 }
        val toHarvest = mutableListOf<TikTokItem>()
        synchronized(mergeLock) {
            for (item in fresh) {
                if (harvestTaken >= HARVEST_CAP_PER_PAGE) break
                if (harvestQueued.add(item.id)) { toHarvest += item; harvestTaken++ }
            }
            if (toHarvest.isNotEmpty()) scanTotal += toHarvest.size
        }
        if (toHarvest.isEmpty()) return
        scanActive = true
        val job = scope.launch {
            try {
                toHarvest.chunked(HARVEST_PARALLEL).forEach { chunk ->
                    coroutineScope {
                        chunk.map { item ->
                            async {
                                val outcome = withTimeoutOrNull(HARVEST_ITEM_BUDGET_MS) {
                                    TikTokWeb.harvestItem(item)
                                }
                                if (gen == searchGen) {
                                    synchronized(mergeLock) {
                                        harvestedLinks = harvestedLinks + (item.id to (outcome?.links ?: emptyList()))
                                        outcome?.playUrl?.takeIf { it.isNotBlank() }?.let { play ->
                                            playUrls = playUrls + (item.id to play)
                                        }
                                        scannedCount++
                                        scanCommentsChecked += outcome?.commentsChecked ?: 0
                                    }
                                    if (outcome != null &&
                                        (outcome.durationSec != null || outcome.declaredFps != null || outcome.bitrateKbps != null || outcome.createTimeSec != null)
                                    ) {
                                        mergeIntoItems(
                                            listOf(
                                                item.copy(
                                                    durationSec = outcome.durationSec ?: item.durationSec,
                                                    fps = outcome.declaredFps ?: item.fps,
                                                    bitrateKbps = outcome.bitrateKbps ?: item.bitrateKbps,
                                                    createTimeSec = outcome.createTimeSec ?: item.createTimeSec,
                                                ),
                                            ),
                                            onlyExisting = true,
                                        )
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                }
            } finally {
                coroutineContext[Job]?.let { self -> synchronized(harvestJobs) { harvestJobs.remove(self) } }
                if (synchronized(harvestJobs) { harvestJobs.isEmpty() } && gen == searchGen) {
                    scanActive = false
                }
            }
        }
        synchronized(harvestJobs) { harvestJobs += job }
    }

    fun cancelBackgroundWork() {
        searchJob?.cancel(); searchJob = null
        loadMoreJob?.cancel(); loadMoreJob = null
        synchronized(harvestJobs) {
            harvestJobs.forEach { it.cancel() }
            harvestJobs.clear()
        }
        synchronized(mergeLock) { harvestQueued.clear() }
        scanActive = false
    }

    /** Preview scans report their links back so the grid badge appears
     *  and re-opening the same video shows the Alight/Drive actions
     *  instantly instead of rescanning from zero. */
    fun recordPreviewLinks(itemId: String, links: List<String>) {
        if (links.isEmpty()) return
        synchronized(mergeLock) {
            val merged = ((harvestedLinks[itemId] ?: emptyList()) + links).distinct()
            if (merged.size != (harvestedLinks[itemId]?.size ?: 0)) {
                harvestedLinks = harvestedLinks + (itemId to merged)
            }
        }
    }

    /** Date-chip tap: switch filter, and (background only, bounded by
     *  the harvest cap) learn create times for unknown-date items so
     *  known ones can join the filtered grid as they are found. */
    fun selectDateFilter(filter: DateFilter) {
        dateFilter = filter
        if (filter == DateFilter.All) return
        val unknown = items.filter { it.createTimeSec == null }
        if (unknown.isNotEmpty()) scheduleLinkHarvest(unknown, searchGen, forceRefreshAllowance = true)
    }

    // TikTok's own search, read from the rendered search page in a browser:
    // created on demand only (software layer, never over the resting UI),
    // shown as an overlay only when TikTok asks for verification.
    val webViewRef = remember { object { @Volatile var view: WebView? = null } }
    var searchWebUrl by remember { mutableStateOf<String?>(null) }
    var searchVisible by remember { mutableStateOf(false) }
    var scrapeCallback by remember { mutableStateOf<((List<TikTokItem>) -> Unit)?>(null) }

    LaunchedEffect(searchWebUrl) {
        val url = searchWebUrl ?: return@LaunchedEffect
        var view = webViewRef.view
        var waits = 0
        while (view == null && waits < 15) {
            delay(200)
            view = webViewRef.view
            waits++
        }
        if (view == null) {
            runCatching { scrapeCallback?.invoke(emptyList()) }
            return@LaunchedEffect
        }
        runCatching { view.loadUrl(url) }
        var found: List<TikTokItem> = emptyList()
        // Deadline-based polling, NOT a fixed attempt count: the old
        // 16 attempts burned in ~8s on an about:blank/still-loading page
        // (evaluateJavascript returns empty pre-hydration), so a slow
        // load lost the race before TikTok's DOM existed. Only scrape
        // once the document is parsed (readyState interactive/complete);
        // polls before that just wait. A visible verification extends
        // the deadline so the user can solve it and results still land.
        val loadStartedAt = System.currentTimeMillis()
        var poll = 0
        while (found.isEmpty()) {
            if (poll > 0) delay(600)
            poll++
            val pollBudgetMs = if (searchVisible) VERIFY_SEARCH_BUDGET_MS else WEB_SEARCH_BUDGET_MS
            if (System.currentTimeMillis() - loadStartedAt > pollBudgetMs) break
            val progressFraction = ((System.currentTimeMillis() - loadStartedAt).toFloat() / pollBudgetMs).coerceIn(0f, 1f)
            bumpProgress(0.05f + 0.55f * progressFraction)
            val readyState = withTimeoutOrNull(3_000) {
                runCatching {
                    suspendCancellableCoroutine<String?> { cont ->
                        view.evaluateJavascript("document.readyState") { value ->
                            if (!cont.isCancelled) cont.resume(value)
                        }
                    }
                }.getOrNull()
            }?.trim('"')
            if (readyState != null && readyState != "complete" && readyState != "interactive") {
                continue
            }
            val raw = withTimeoutOrNull(3_000) {
                runCatching {
                    suspendCancellableCoroutine<String?> { cont ->
                        view.evaluateJavascript(TIKTOK_SEARCH_JS) { value ->
                            if (!cont.isCancelled) cont.resume(value)
                        }
                    }
                }.getOrNull()
            }
            val parsed = parseSearchSummary(raw)
            if (parsed != null) {
                if (parsed.first.isNotEmpty()) {
                    found = parsed.first
                } else if (parsed.second) {
                    searchVisible = true
                }
            }
        }
        runCatching { scrapeCallback?.invoke(found) }
    }

    suspend fun searchViaWeb(query: String, gen: Int): List<TikTokItem> {
        val result = try {
            // Wait loop instead of a fixed withTimeoutOrNull: the budget
            // extends while a verification is actually on screen, so a
            // user solving it is not cut off mid-solve (old behaviour:
            // hard 12s cap cancelled the source the search depended on).
            val completed = CompletableDeferred<List<TikTokItem>>()
            scrapeCallback = { found ->
                if (!completed.isCompleted) completed.complete(found)
            }
            searchWebUrl = "https://www.tiktok.com/search?q=" + URLEncoder.encode(query.trim(), "UTF-8")
            val webStartedAt = System.currentTimeMillis()
            while (!completed.isCompleted) {
                val budgetMs = if (searchVisible) VERIFY_SEARCH_BUDGET_MS else WEB_SEARCH_BUDGET_MS
                val remainingMs = webStartedAt + budgetMs - System.currentTimeMillis()
                if (remainingMs <= 0L) break
                withTimeoutOrNull(minOf(remainingMs, 500L)) { completed.await() }
            }
            if (completed.isCompleted) completed.await() else emptyList()
        } finally {
            // Cleanup must run even when this search was cancelled
            // (timeout, Retry, or a newer search superseding it).
            withContext(NonCancellable + Dispatchers.Main) {
                if (gen == searchGen) {
                    searchWebUrl = null
                    scrapeCallback = null
                    searchVisible = false
                }
            }
        }
        return result
    }

    /** Single entry point for streamed batches (either source, any thread). */
    fun appendStream(batch: List<TikTokItem>, gen: Int) {
        if (gen != searchGen || batch.isEmpty()) return
        val added = mergeIntoItems(batch)
        if (added.isNotEmpty()) {
            hasMore = true
            // Any arrival paints immediately — including a late batch
            // from a source that outlived its budget — so never leave
            // the failure/loading branches covering a non-empty grid.
            // Finalisation deliberately does NOT bump searchGen, so a
            // blocking mirror thread finishing after the search job
            // already settled still merges here instead of being dropped.
            failed = false
            loading = false
            scheduleLinkHarvest(added, gen)
        }
    }

    /** [submitText] lets suggestion/seed taps search their exact term
     *  without depending on snapshot timing of the query state. */
    fun search(submitText: String? = null) {
        val q = (submitText ?: query).trim()
        if (q.isBlank()) return
        query = q
        lastSubmittedQuery = q
        suggestions = emptyList()
        cancelBackgroundWork()
        searchGen++
        val gen = searchGen
        loading = true; moreLoading = false; settling = false
        failed = false; timedOut = false; searchFailureReason = null; notice = null; page = 1; hasMore = false
        // A new search starts from All (no reshuffle; a stale date chip
        // would otherwise hide the fresh, mostly-undated results).
        dateFilter = DateFilter.All
        previewOpen = false; previewItems = emptyList(); previewIndex = 0
        items = emptyList()
        harvestedLinks = emptyMap(); playUrls = emptyMap()
        scannedCount = 0; scanTotal = 0; scanCommentsChecked = 0
        synchronized(mergeLock) { harvestTaken = 0 }
        searchProgress = 0f
        searchStartedAt = System.currentTimeMillis()
        val startedAt = searchStartedAt
        searchJob = scope.launch {
            // A pasted video link is a one-item search, no fan-out needed.
            val directUrl = Regex("""https?://(?:www\.|m\.)?tiktok\.com/@[\w.\-]+/video/\d+""").find(q)?.value
            if (directUrl != null) {
                val single = runCatching { TikTokWeb.item(directUrl, metadata = false) }.getOrNull()
                if (single != null) appendStream(listOf(single), gen)
                if (gen != searchGen) return@launch
                if (single == null) {
                    searchFailureReason = "Couldn't read that TikTok link — the page was blocked or unavailable. Tap Search above to try again."
                }
                searchProgress = 1f; loading = false; failed = items.isEmpty(); timedOut = false; hasMore = false
                return@launch
            }
            // Both sources stream into the grid as batches land; nothing
            // waits for "every source done" before first paint.
            var webFailure: String? = null
            var engineFailure: String? = null
            val web = async {
                runCatching { searchViaWeb(q, gen) }
                    .onFailure { webFailure = (it as? kotlinx.coroutines.CancellationException)?.let { null } ?: it.message?.takeIf { msg -> msg.isNotBlank() } }
                    .getOrDefault(emptyList())
                    .also { if (it.isNotEmpty()) appendStream(it, gen) }
            }
            val engine = async {
                runCatching {
                    TikTokWeb.searchStreaming(
                        q, 1,
                        extras = context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).getBoolean("extras", true),
                        onProgress = { fraction -> if (gen == searchGen) bumpProgress(0.05f + 0.9f * fraction) },
                    ) { batch -> appendStream(batch, gen) }
                }.onFailure { engineFailure = (it as? kotlinx.coroutines.CancellationException)?.let { null } ?: it.message?.takeIf { msg -> msg.isNotBlank() } }
                    .getOrDefault(emptyList())
            }
            // Unified wait: first paint is a TARGET (batches paint the
            // grid via appendStream the instant any source answers, well
            // under the ~9s first-paint target when a source is fast), never a
            // cancellation point. The search only fails after BOTH sources
            // have finished or the generous total budget expires — so a
            // slow-but-eventually-successful source is never killed by a
            // deadline the fast source already beat differently (the old
            // 9s first-paint break + 14s settle cap was the main source of
            // "sometimes works" flakiness). A visible verification
            // extends the empty-grid deadline (user is solving it).
            // Once results exist the grid is interactive and the settling
            // indicator is shown only briefly; sources keep merging late
            // batches silently until they finish or the total budget hits.
            var firstPaintAt = 0L
            while (gen == searchGen && (engine.isActive || web.isActive)) {
                val now = System.currentTimeMillis()
                if (items.isNotEmpty()) {
                    if (firstPaintAt == 0L) {
                        firstPaintAt = now
                        bumpProgress(0.85f)
                    }
                    loading = false
                    settling = now - firstPaintAt < SETTLING_VISIBLE_MS && (engine.isActive || web.isActive)
                }
                val deadlineMs = if (searchVisible && items.isEmpty()) VERIFY_SEARCH_BUDGET_MS else TOTAL_SEARCH_BUDGET_MS
                if (now - startedAt >= deadlineMs) break
                delay(100)
            }
            if (gen != searchGen) return@launch
            loading = false
            settling = false
            if (gen != searchGen) return@launch
            // Peculiar/unknown queries: mirrors are literal, so relax the
            // query (strip quotes/symbols, drop a leading @, append the
            // platform name) and retry before declaring no matches.
            if (items.isEmpty() && System.currentTimeMillis() - startedAt < TOTAL_SEARCH_BUDGET_MS) {
                val variants = listOfNotNull(
                    q.trim('"', '\'').takeIf { it.isNotBlank() && it != q },
                    (q + " tiktok").takeIf { !q.lowercase().contains("tiktok") },
                    q.replace(Regex("[^\\p{L}\\p{N} ]+"), " ").trim().replace(Regex("\\s+"), " ")
                        .takeIf { it.isNotBlank() && it.length > 1 && it != q },
                    q.removePrefix("@").takeIf { q.startsWith("@") && q.length > 2 },
                ).distinct().take(3)
                for (variant in variants) {
                    if (gen != searchGen) return@launch
                    if (System.currentTimeMillis() - startedAt >= TOTAL_SEARCH_BUDGET_MS + 15_000L) break
                    runCatching {
                        TikTokWeb.searchStreaming(
                            variant, 1,
                            extras = context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).getBoolean("extras", true),
                            mirrorBudgetMs = 8_000,
                            enrichBudgetMs = 4_000,
                        ) { batch -> appendStream(batch, gen) }
                    }
                    if (items.isNotEmpty()) {
                        notice = "Showing results for \u2018$variant\u2019"
                        break
                    }
                }
            }
            if (gen != searchGen) return@launch
            web.cancel(); engine.cancel()
            searchProgress = 1f
            settling = false
            loading = false
            failed = items.isEmpty()
            timedOut = failed && System.currentTimeMillis() - startedAt >= TOTAL_SEARCH_BUDGET_MS
            if (failed) {
                // Real, retryable reason in place (the canonical retry is
                // the Search button above — see declutter notes): say
                // which sources were tried instead of a bare "empty".
                val engineReason = engineFailure ?: "DuckDuckGo/Bing returned no TikTok video links"
                val webReason = when {
                    webFailure != null -> "TikTok web search failed ($webFailure)"
                    searchVisible -> "TikTok verification wasn't completed"
                    else -> "TikTok web search returned no results in time"
                }
                searchFailureReason = "No results found. $engineReason; $webReason. Tap Search above to try again."
            }
            hasMore = items.isNotEmpty() && page < 12
        }
    }
    fun loadMore() {
        if (moreLoading || loading || !hasMore) return
        val gen = searchGen
        val q = query.trim()
        moreLoading = true
        searchProgress = 0f
        searchStartedAt = System.currentTimeMillis()
        // Fresh background-harvest allowance for the appended page.
        synchronized(mergeLock) { harvestTaken = 0 }
        loadMoreJob = scope.launch {
            // Keep paging until a page actually adds new videos (engine
            // offsets often repeat the same top results; stopping at the
            // first duplicate page made Load more look broken). The page
            // counter always advances, so retries reach further results.
            // Batches append into the existing grid as they arrive —
            // current results are never cleared or re-blocked.
            var next = page
            var pageItems: List<TikTokItem> = emptyList()
            var tries = 0
            // Advance until a page actually returns results (even if all
            // are duplicates already on screen — the NEXT click then goes
            // further). Only three consecutive empty pages count as the
            // true end of this search.
            while (pageItems.isEmpty() && tries < 3 && next < 12) {
                next++
                tries++
                pageItems = runCatching {
                    TikTokWeb.searchStreaming(
                        q, next,
                        extras = context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).getBoolean("extras", true),
                        onProgress = { fraction -> if (gen == searchGen) bumpProgress(fraction) },
                        mirrorBudgetMs = 8_000,
                        enrichBudgetMs = 4_000,
                    ) { batch -> appendStream(batch, gen) }
                }.getOrDefault(emptyList())
            }
            if (gen != searchGen) return@launch
            page = next
            hasMore = pageItems.isNotEmpty() && next < 12
            searchProgress = 1f
            moreLoading = false
        }
    }
    fun importXml(item: TikTokItem, extraLinks: List<String> = emptyList()) {
        scope.launch {
            val xml = runCatching { TikTokWeb.xml(item.url, extraLinks) }.getOrNull()
            if (xml == null) notice = context.getString(R.string.tiktok_no_xml)
            else {
                val file = File(context.cacheDir, "tiktok-${item.id}.xml")
                file.writeText(xml)
                onImportXml(Uri.fromFile(file))
            }
        }
    }
    fun importAudio(item: TikTokItem) {
        scope.launch {
            try {
                val saved = if (VideoDownloader.available && VideoDownloader.installed(context)) {
                    runCatching {
                        val info = VideoDownloader.check(context, item.url)
                        VideoDownloader.download(context, item.url, info, SaveMode.AudioOnly, 0) {}
                    }.getOrElse { emptyList() }
                } else emptyList()
                val result = if (saved.isNotEmpty()) saved else {
                    val direct = TikTokWeb.playUrl(item)
                    if (direct == null) emptyList() else listOfNotNull(VideoDownloader.directAudio(context, direct, item.title))
                }
                notice = if (result.isEmpty()) context.getString(R.string.tiktok_audio_failed) else context.getString(R.string.tiktok_audio_saved)
            } catch (e: Exception) {
                notice = app.absentmotion.i18n.failureText(context.getString(R.string.tiktok_audio_failed), e)
            }
        }
    }

    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Am.HomeBg).navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(54.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clickable(onClick = onClose), Alignment.Center) {
                    androidx.compose.material3.Icon(ExportIcons.Back, stringResource(R.string.action_close), Modifier.size(24.dp), tint = Am.Navy)
                }
                Text("TikTok · Alight Motion", Modifier.weight(1f), color = Am.Navy, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            TikTokSearchField(query, { query = it }, onSubmit = { search() },
                Modifier.padding(horizontal = 14.dp).fillMaxWidth().height(44.dp),
                hint = stringResource(R.string.tiktok_search))
            // Popular-search seeds (before typing) / live TikTok suggestions.
            if (query.isBlank()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(TextIcons.Recent, null, Modifier.size(16.dp), tint = Am.HomeDim)
                    Text("Popular:", color = Am.HomeDim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    TikTokSearchSeeds.forEach { seed ->
                        Box(
                            Modifier.clip(RoundedCornerShape(50)).background(Am.Card)
                                .clickable { query = seed; search(seed) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(seed, color = Am.Navy, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                }
            } else if (suggestions.isNotEmpty() && !query.trim().equals(lastSubmittedQuery, ignoreCase = true)) {
                Column(
                    Modifier.padding(horizontal = 14.dp, vertical = 4.dp).fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp)).background(Am.Card)
                        .heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                ) {
                    suggestions.forEach { suggestion ->
                        Row(
                            Modifier.fillMaxWidth().clickable { query = suggestion; search(suggestion) }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(TextIcons.Search, null, Modifier.size(16.dp), tint = Am.HomeDim)
                            Spacer(Modifier.width(10.dp))
                            Text(suggestion, color = Am.Navy, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                // Canonical (only) visible search/retry affordance on this
                // surface: enabled while loading too, where tapping it
                // cancels the hung search and restarts it (search() bumps
                // the generation). This replaces the old progress-row and
                // empty-state Retry pills that duplicated this action.
                Box(Modifier.height(44.dp).weight(1f).clip(RoundedCornerShape(22.dp)).background(Am.Navy).clickable { search() }, Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(TextIcons.Search, null, Modifier.size(18.dp), tint = Am.OnNavy)
                        Spacer(Modifier.width(8.dp))
                        Text(if (loading) stringResource(R.string.tiktok_searching) else stringResource(R.string.tiktok_search_button), color = Am.OnNavy, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (items.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(TextIcons.Recent, null, Modifier.size(16.dp), tint = Am.HomeDim)
                    DateFilter.entries.forEach { filter ->
                        val selected = dateFilter == filter
                        Box(
                            Modifier.clip(RoundedCornerShape(50))
                                .background(if (selected) Am.Navy else Am.Card)
                                .clickable { selectDateFilter(filter) }
                                .padding(horizontal = 13.dp, vertical = 9.dp),
                        ) {
                            Text(
                                filter.label,
                                color = if (selected) Am.OnNavy else Am.Navy,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (dateFilter != DateFilter.All) {
                    Text(
                        "${items.size - filteredItems.size} hidden by date · $unknownDateCount without a known date" +
                            if (scanActive) " · scanning for dates…" else "",
                        Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                        color = Am.HomeDim, fontSize = 11.sp,
                    )
                }
            }
            if (loading || moreLoading || settling) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { searchProgress.coerceIn(0f, 1f) },
                        Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = Am.Accent,
                        trackColor = Am.Card,
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${(searchProgress.coerceIn(0f, 1f) * 100).toInt()}%", color = Am.HomeMid, fontSize = 11.sp)
                        if (settling && items.isNotEmpty()) {
                            Text("  ·  Showing first results, loading more…", color = Am.HomeMid, fontSize = 11.sp)
                        }
                        Spacer(Modifier.weight(1f))
                        if (etaText.isNotBlank()) Text(etaText, color = Am.HomeMid, fontSize = 11.sp)
                        // No Retry pill here: the Search button above is the
                        // one canonical restart affordance (also while loading).
                    }
                }
            }
            if (scanActive && items.isNotEmpty()) {
                val foundLinks = harvestedLinks.values.sumOf { it.size }
                Text(
                    "Scanning captions and comments for Drive/Alight/XML links… " +
                        "$scannedCount/$scanTotal videos · $scanCommentsChecked comments checked · $foundLinks links found",
                    Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    color = Am.HomeDim, fontSize = 11.sp,
                )
            }
            if (searchWebUrl != null) {
                if (searchVisible) {
                    Text(
                        "TikTok is asking for verification — solve it here; results will load automatically.",
                        Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
                Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
                    AndroidView(
                        factory = { ctx ->
                            runCatching {
                                WebView(ctx).apply {
                                    setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
                                    setBackgroundColor(android.graphics.Color.WHITE)
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.userAgentString = UA
                                    webViewClient = WebViewClient()
                                    webViewRef.view = this
                                }
                            }.getOrDefault(android.view.View(ctx))
                        },
                        onRelease = { view ->
                            if (view is WebView) view.destroy()
                            if (webViewRef.view === view) webViewRef.view = null
                        },
                        modifier = if (searchVisible) {
                            Modifier.fillMaxWidth().height(300.dp).clip(RoundedCornerShape(16.dp))
                        } else {
                            Modifier.size(1.dp)
                        },
                    )
                }
            }
            notice?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = Am.HomeAccent, fontSize = 12.sp, lineHeight = 16.sp) }
            when {
                failed -> Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    // Real failure reason (which sources failed and why) in
                    // place of a bare "empty"; retry is the Search button
                    // above — the one canonical affordance, no duplicate pill.
                    Text(
                        searchFailureReason ?: stringResource(R.string.tiktok_empty),
                        color = Am.HomeDim, fontSize = 14.sp,
                    )
                    if (timedOut) {
                        Text(
                            "This took too long — check your connection and try again.",
                            Modifier.padding(top = 6.dp), color = Am.HomeDim, fontSize = 12.sp,
                        )
                    }
                }
                items.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
                    Text(
                        if (loading || settling) "Searching TikTok…" else stringResource(R.string.tiktok_hint),
                        color = Am.HomeDim, fontSize = 14.sp,
                    )
                }
                filteredItems.isEmpty() -> Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(TextIcons.Recent, null, Modifier.size(36.dp), tint = Am.HomeDim)
                    Text(
                        "No videos in this date range",
                        Modifier.padding(top = 12.dp), color = Am.HomeInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "${items.size - filteredItems.size} hidden by date · $unknownDateCount without a known date yet" +
                            if (scanActive) " · still scanning… dates appear as videos are checked." else ".",
                        Modifier.padding(top = 6.dp), color = Am.HomeDim, fontSize = 12.sp,
                    )
                    // No "Show all" button: the All date chip above already
                    // does exactly this and is the canonical affordance.
                    Text(
                        "Tap All above to show every result.",
                        Modifier.padding(top = 14.dp), color = Am.Navy, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    )
                }
                else -> LazyVerticalGrid(
                    GridCells.Fixed(2), state = gridState, modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    itemsIndexed(filteredItems, key = { _, item -> item.id }) { index, item ->
                        TikTokCard(
                            item,
                            harvestedLinks = harvestedLinks[item.id] ?: emptyList(),
                            knownPlayUrl = playUrls[item.id],
                            onMeta = { updated -> mergeIntoItems(listOf(updated), onlyExisting = true) },
                        ) {
                            previewItems = filteredItems
                            previewIndex = index
                            previewOpen = true
                        }
                    }
                    if (!hasMore && !moreLoading && page > 1 && items.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "tiktok-end") {
                            Text(
                                "No more results for this search",
                                color = Am.HomeMid, fontSize = 12.sp,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                    }
                    if (hasMore) item(span = { GridItemSpan(maxLineSpan) }, key = "tiktok-load-more") {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 10.dp).height(48.dp).clip(RoundedCornerShape(24.dp)).background(Am.Card)
                                .clickable(enabled = !moreLoading) { loadMore() },
                            Alignment.Center,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(HomeIcons.ChevronDown, null, Modifier.size(18.dp), tint = Am.HomeAccent)
                                Spacer(Modifier.width(7.dp))
                                Text(if (moreLoading) "Loading…" else "Load more", color = Am.HomeAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
    if (previewOpen && previewItems.isNotEmpty()) {
        TikTokPlayerPager(
            items = previewItems,
            initialIndex = previewIndex,
            initialLinksById = harvestedLinks,
            knownPlayUrls = playUrls,
            onClosePager = {
                previewOpen = false
                // Return the grid to the card last watched in the pager.
                val currentId = previewItems.getOrNull(previewIndex)?.id
                val gridIndex = currentId?.let { id -> filteredItems.indexOfFirst { it.id == id } } ?: -1
                if (gridIndex >= 0) scope.launch { runCatching { gridState.scrollToItem(gridIndex) } }
            },
            onPageChanged = { previewIndex = it },
            onXml = { item, links -> importXml(item, links) },
            onAudio = { item -> importAudio(item) },
            onLinksFound = { itemId, links -> recordPreviewLinks(itemId, links) },
            onMeta = { updated -> mergeIntoItems(listOf(updated), onlyExisting = true) },
        )
    }
}

@Composable
private fun TikTokOverlay(info: TikTokInfo, title: String, url: String) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 96.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (info.avatar != null) {
                coil3.compose.AsyncImage(
                    info.avatar, null,
                    Modifier.size(48.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                )
            } else {
                Box(Modifier.size(48.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)), Alignment.Center) {
                    Icon(Icons.Filled.Person, null, Modifier.size(26.dp), tint = Color.White)
                }
            }
            TikTokRailButton(Icons.Filled.Favorite, compactCount(info.likes))
            TikTokRailButton(M3ChatBubble, compactCount(info.comments))
            TikTokRailButton(Icons.Filled.Share, compactCount(info.shares), onClick = {
                val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_TEXT, url)
                }
                context.startActivity(android.content.Intent.createChooser(intent, null))
            })
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 12.dp, end = 92.dp, bottom = 14.dp)) {
            Text("@" + info.author.removePrefix("@"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(title, color = Color.White.copy(alpha = 0.92f), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            if (info.plays > 0) {
                Row(
                    Modifier.padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(Icons.Filled.PlayArrow, null, Modifier.size(12.dp), tint = Color.White.copy(alpha = 0.75f))
                    Text(compactCount(info.plays), color = Color.White.copy(alpha = 0.75f), fontSize = 11.sp)
                }
            }
        }
    }
}

/** Rail affordance: clickable ONLY when [onClick] is supplied (Share).
 *  Likes/comments pass no action and render as plain counts — they used
 *  to be `clickable {}` dead buttons that rippled and did nothing. */
@Composable
private fun TikTokRailButton(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClick: (() -> Unit)? = null) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f)),
            Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(26.dp), tint = Color.White)
        }
        Text(text, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 2.dp))
    }
}

/** Scrollable preview: a vertical pager through the current search
 *  results (snapshot taken when a card was tapped). Swipe up/down or
 *  use the header chevrons; only the settled page plays audio, and
 *  closing reports the last page so the grid scrolls back to it.
 *  Grid-harvested links/play URLs are passed in so a video whose
 *  caption/comments were already scanned shows its Alight/Drive
 *  actions immediately, before any re-scan. */
@Composable
private fun TikTokPlayerPager(
    items: List<TikTokItem>,
    initialIndex: Int,
    initialLinksById: Map<String, List<String>>,
    knownPlayUrls: Map<String, String>,
    onClosePager: () -> Unit,
    onPageChanged: (Int) -> Unit,
    onXml: (TikTokItem, List<String>) -> Unit,
    onAudio: (TikTokItem) -> Unit,
    onLinksFound: (String, List<String>) -> Unit,
    onMeta: (TikTokItem) -> Unit,
) {
    if (items.isEmpty()) return
    val pagerState = rememberPagerState(initialIndex.coerceIn(0, items.lastIndex)) { items.size }
    val pagerScope = rememberCoroutineScope()
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { onPageChanged(it) }
    }
    Dialog(onClosePager, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).navigationBarsPadding()) {
            val current = pagerState.currentPage.coerceIn(0, items.lastIndex)
            Row(Modifier.fillMaxWidth().height(56.dp).background(Am.HomeBg), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clickable(onClick = onClosePager), Alignment.Center) {
                    Icon(HomeIcons.Close, "Close preview", Modifier.size(24.dp), tint = Am.Navy)
                }
                Column(Modifier.weight(1f)) {
                    Text(items[current].title, color = Am.Navy, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${current + 1} / ${items.size}", color = Am.HomeDim, fontSize = 11.sp)
                }
                Box(
                    Modifier.size(44.dp).clickable(enabled = current > 0) {
                        pagerScope.launch { pagerState.animateScrollToPage((current - 1).coerceAtLeast(0)) }
                    },
                    Alignment.Center,
                ) {
                    Icon(HomeIcons.ChevronUp, "Previous video", Modifier.size(24.dp), tint = if (current > 0) Am.Navy else Am.HomeDim)
                }
                Box(
                    Modifier.size(44.dp).clickable(enabled = current < items.lastIndex) {
                        pagerScope.launch { pagerState.animateScrollToPage((current + 1).coerceAtMost(items.lastIndex)) }
                    },
                    Alignment.Center,
                ) {
                    Icon(HomeIcons.ChevronDown, "Next video", Modifier.size(24.dp), tint = if (current < items.lastIndex) Am.Navy else Am.HomeDim)
                }
            }
            VerticalPager(
                state = pagerState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                // Pre-compose/prepare the neighbouring page so swiping lands
                // on a ready surface (cover or first frame) instead of a
                // black page still building its player. The neighbour is
                // released once it is more than one page away.
                beyondViewportPageCount = 1,
            ) { page ->
                val pageItem = items[page]
                TikTokPlayerPage(
                    pageItem,
                    // Only the SETTLED page (and not mid-swipe) may play:
                    // currentPage flips early during a swipe, which let two
                    // pages fight over playback/surfaces. While scrolling,
                    // incoming pages show their cover/first frame paused.
                    isActive = page == pagerState.settledPage && !pagerState.isScrollInProgress,
                    initialLinks = initialLinksById[pageItem.id] ?: emptyList(),
                    knownPlayUrl = knownPlayUrls[pageItem.id],
                    onXml = { links -> onXml(pageItem, links) },
                    onAudio = { onAudio(pageItem) },
                    onLinksFound = { links -> onLinksFound(pageItem.id, links) },
                    onMeta = onMeta,
                )
            }
        }
    }
}

@Composable
private fun TikTokPlayerPage(
    item: TikTokItem,
    isActive: Boolean = true,
    initialLinks: List<String> = emptyList(),
    knownPlayUrl: String? = null,
    onXml: (List<String>) -> Unit,
    onAudio: () -> Unit,
    onLinksFound: (List<String>) -> Unit = {},
    onMeta: (TikTokItem) -> Unit = {},
) {
    val context = LocalContext.current
    var direct by remember(item.id) { mutableStateOf<String?>(knownPlayUrl?.takeIf { it.startsWith("http") }) }
    var failed by remember(item.id) { mutableStateOf(false) }
    var loading by remember(item.id) { mutableStateOf(knownPlayUrl == null) }
    val fallbackWeb = remember(item.id) { arrayOfNulls<WebView>(1) }
    var playing by remember(item.id) { mutableStateOf(false) }
    var buffering by remember(item.id) { mutableStateOf(true) }
    var info by remember(item.id) { mutableStateOf<TikTokInfo?>(null) }
    var localFile by remember(item.id) { mutableStateOf<File?>(null) }
    var triedFile by remember(item.id) { mutableStateOf(false) }
    var hasFrame by remember(item.id) { mutableStateOf(false) }
    var verifying by remember(item.id) { mutableStateOf(false) }
    var webReady by remember(item.id) { mutableStateOf(false) }
    val playerScope = rememberCoroutineScope()
    LaunchedEffect(item.id) {
        info = runCatching { TikTokWeb.itemInfo(item) }.getOrNull()
        // The info page fetch also yields createTime: feed it back so
        // the grid/date filter learns this video's date for free.
        info?.createTimeSec?.let { created -> onMeta(item.copy(createTimeSec = created)) }
    }
    LaunchedEffect(item.id) {
        if (direct == null) {
            direct = runCatching { TikTokWeb.playUrl(item) }.getOrNull()
            failed = direct == null
        }
        loading = false
    }
    // Custom viewer: ExoPlayer with TikTok's referer/UA headers (the CDN
    // refuses bare requests), tap to play/pause, buffering + error states.
    // Players are built PAUSED (playWhenReady = false): neighbours composed
    // for the swipe lookahead must prepare silently — building them with
    // playWhenReady = true briefly blasted audio from the off-screen page
    // before the isActive effect could pause it. The settled-page effect
    // below is the only thing that starts playback.
    val player = remember(item.id, direct, localFile) {
        val file = localFile
        val url = direct
        if (file == null && url == null) return@remember null
        runCatching {
            val mediaItem = if (file != null) {
                androidx.media3.common.MediaItem.fromUri(Uri.fromFile(file))
            } else {
                val dataSource = androidx.media3.datasource.DefaultHttpDataSource.Factory()
                    .setUserAgent(UA)
                    .setAllowCrossProtocolRedirects(true)
                    .setDefaultRequestProperties(mapOf("Referer" to "https://www.tiktok.com/"))
                val source = androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(dataSource)
                    .createMediaSource(androidx.media3.common.MediaItem.fromUri(Uri.parse(url!!)))
                return@runCatching androidx.media3.exoplayer.ExoPlayer.Builder(context).build().apply {
                    setMediaSource(source)
                    repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
                    playWhenReady = false
                    prepare()
                }
            }
            androidx.media3.exoplayer.ExoPlayer.Builder(context).build().apply {
                setMediaItem(mediaItem)
                repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
                playWhenReady = false
                prepare()
            }
        }.getOrNull()
    }
    fun fallbackToFile() {
        val url = direct
        if (localFile == null && !triedFile && url != null) {
            triedFile = true
            playerScope.launch(Dispatchers.IO) {
                val dest = File(context.cacheDir, "tiktok-${item.id}.mp4")
                val ok = runCatching {
                    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 20_000
                        readTimeout = 60_000
                        setRequestProperty("User-Agent", UA)
                        setRequestProperty("Referer", "https://www.tiktok.com/")
                        instanceFollowRedirects = true
                    }
                    check(conn.responseCode in 200..299)
                    conn.inputStream.use { input -> dest.outputStream().use { input.copyTo(it) } }
                    dest.length() > 0
                }.getOrDefault(false)
                withContext(Dispatchers.Main) {
                    if (ok) {
                        localFile = dest
                        failed = false
                    } else {
                        failed = true
                    }
                }
            }
        } else {
            failed = true
        }
    }
    LaunchedEffect(player) { hasFrame = false }
    // First frame already rendered for THIS player instance: re-activating a
    // prepared page does not fire onRenderedFirstFrame again, so resetting
    // hasFrame on every re-activation used to leave the video invisible at
    // alpha 0 while its audio played. Only hide until the very first frame.
    var renderedOnce by remember(item.id, player) { mutableStateOf(false) }
    // Named listener so it can be REMOVED on dispose (the old anonymous
    // listener was never removed): a disposed page's player must not keep
    // writing state, and its surface must be freed cleanly.
    val playerListener = remember(player) {
        object : androidx.media3.common.Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onRenderedFirstFrame() { hasFrame = true; renderedOnce = true }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == androidx.media3.common.Player.STATE_BUFFERING
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                // Stream refused/expired: download once with headers and play the file.
                fallbackToFile()
            }
        }
    }
    LaunchedEffect(player) { player?.addListener(playerListener) }
    // Only the settled pager page may play sound; neighbours (and every
    // page mid-swipe) stay paused. On becoming the settled page the stale
    // frame flag is dropped so the COVER shows until this page's surface
    // renders its first frame — the old code kept hasFrame = true from a
    // previous attachment, so a fresh/reattached SurfaceView sat at
    // alpha = 1 showing black until (if) a frame was redrawn.
    LaunchedEffect(player, isActive) {
        val p = player ?: return@LaunchedEffect
        if (isActive) {
            if (!renderedOnce) hasFrame = false
            p.play()
        } else {
            p.pause()
        }
    }
    // Black-screen watchdog: READY but no first frame after 7s (e.g. an
    // undecodable HEVC-10 stream) falls into the same file/WebView chain.
    LaunchedEffect(player, hasFrame) {
        if (player == null || hasFrame) return@LaunchedEffect
        delay(7_000)
        if (!hasFrame && player.playbackState == androidx.media3.common.Player.STATE_READY) {
            fallbackToFile()
        }
    }
    DisposableEffect(player) {
        onDispose {
            runCatching {
                player?.removeListener(playerListener)
                player?.release()
            }
        }
    }
    // When the direct page fetch was walled, read the play address out of
    // the loaded player page instead (handling any verification en route).
    LaunchedEffect(item.id, direct, failed) {
        if (direct != null && !failed) return@LaunchedEffect
        var view = fallbackWeb[0]
        var waits = 0
        while (view == null && waits < 25) {
            delay(200)
            view = fallbackWeb[0]
            waits++
        }
        val web = view ?: return@LaunchedEffect
        var attempts = 0
        while (attempts < 12 && direct == null) {
            delay(2_500)
            val raw = runCatching {
                suspendCancellableCoroutine<String?> { cont ->
                    web.evaluateJavascript(TIKTOK_PLAY_JS) { value -> cont.resume(value) }
                }
            }.getOrNull()
            val url = parsePlayArg(raw)
            if (!url.isNullOrBlank()) {
                direct = url
                failed = false
                verifying = false
                break
            }
            // Same verification wall Check-a-video handles: surface it so the
            // user can solve it in the visible WebView instead of a dead end.
            val check = runCatching {
                suspendCancellableCoroutine<Boolean> { cont ->
                    web.evaluateJavascript(
                        "(function(){var t=(document.body&&document.body.innerText||'');return /verify|captcha|Please wait|drag the slider|Security check/i.test(t);})()",
                    ) { value -> cont.resume(value == "true") }
                }
            }.getOrDefault(false)
            if (check) verifying = true
            attempts++
        }
    }
    val uriHandler = LocalUriHandler.current
    var commentLinks by remember(item.id) { mutableStateOf<List<String>>(emptyList()) }
    var harvestedLinks by remember(item.id) { mutableStateOf<List<String>>(emptyList()) }
    var descLinks by remember(item.id) { mutableStateOf<List<String>>(emptyList()) }
    var harvest by remember(item.id) { mutableStateOf(false) }
    var linkScanDone by remember(item.id) { mutableStateOf(false) }
    var scanProgress by remember(item.id) { mutableStateOf(0.05f) }
    var scanStartedAt by remember(item.id) { mutableStateOf(0L) }
    var scanStatus by remember(item.id) { mutableStateOf("Scanning description and comments for project links…") }
    var scanCommentsChecked by remember(item.id) { mutableIntStateOf(0) }
    var scanRestart by remember(item.id) { mutableIntStateOf(0) }
    val harvestWeb = remember(item.id) { arrayOfNulls<WebView>(1) }
    // Caption (full video-page desc) and comments are fetched
    // CONCURRENTLY (previously sequential: a slow caption fetch delayed
    // every comment by up to its full timeout), comments are paged
    // deeper with short timeouts, and short links are resolved BEFORE
    // classification. Principled order: page desc texts -> scan ->
    // resolve -> classify (drive/alight/xml/audio).
    LaunchedEffect(item.id, scanRestart) {
        scanStartedAt = System.currentTimeMillis()
        scanProgress = 0.12f
        scanStatus = "Reading the full caption…"
        linkScanDone = false
        harvest = false
        commentLinks = emptyList()
        harvestedLinks = emptyList()
        descLinks = emptyList()
        scanCommentsChecked = 0
        runCatching {
            coroutineScope {
                val descDeferred = async { TikTokWeb.description(item.url) }
                val commentsDeferred = async {
                    TikTokWeb.commentLinks(item.id) { checked ->
                        scanCommentsChecked = checked
                        scanStatus = "Scanning comments… $checked checked"
                    }
                }
                val fullDesc = descDeferred.await()
                val rawDescLinks = scanLinks(item.title + "\n" + fullDesc)
                descLinks = withContext(Dispatchers.IO) {
                    TikTokWeb.resolveShortLinks(rawDescLinks, timeoutMs = 3_000, maxResolve = 4)
                }
                scanProgress = 0.4f
                scanStatus = "Scanning comments… $scanCommentsChecked checked"
                commentLinks = commentsDeferred.await()
            }
        }
        scanProgress = 0.45f
        // TikTok's comment API is frequently blocked without a browser
        // session; fall back to harvesting the rendered page's comments.
        if (commentLinks.isEmpty()) {
            scanStatus = "Comment API gave nothing — reading comments on the page…"
            harvest = true
        } else {
            linkScanDone = true
            scanProgress = 1f
            scanStatus = "Checked the caption and $scanCommentsChecked comments"
        }
    }
    val titleLinks = remember(item.title) { scanLinks(item.title) }
    // Grid-harvested links (initialLinks) come FIRST so the Alight/
    // Drive actions show instantly when the background scan already
    // found them; this page's own scan then merges in behind them.
    val allLinks = remember(item.id, initialLinks, titleLinks, descLinks, commentLinks, harvestedLinks) {
        (initialLinks + descLinks + titleLinks + commentLinks + harvestedLinks).distinct()
    }
    LaunchedEffect(allLinks) {
        if (allLinks.isNotEmpty()) onLinksFound(allLinks)
    }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                // Immediate placeholder under everything: swiping must show
                // this (or the cover / first frame above it) at once, never
                // a bare black page while the player/WebView warms up.
                Box(Modifier.fillMaxSize().background(Am.HomeBg), Alignment.Center) {
                    Icon(Icons.Filled.PlayArrow, null, Modifier.size(40.dp), tint = Am.HomeAccent)
                }
                if (item.cover != null) coil3.compose.AsyncImage(item.cover, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                if (player != null && !failed) {
                    // A real TextureView, NOT PlayerView: PlayerView's default
                    // surface is a SurfaceView, which punches a separate window
                    // layer that ignores the pager's graphicsLayer/clip - during
                    // swipes it lagged/leaked as a stuck BLACK rectangle over
                    // the page. A TextureView is drawn in the Compose layer: it
                    // moves and clips with the pager, honours the alpha gate
                    // below (cover visible until first frame), and keeps its
                    // last frame when paused.
                    androidx.compose.runtime.key(player) {
                        AndroidView(
                            factory = { ctx ->
                                android.view.TextureView(ctx).apply {
                                    surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                                        override fun onSurfaceTextureAvailable(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
                                            player.setVideoTextureView(this@apply)
                                        }
                                        override fun onSurfaceTextureSizeChanged(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {}
                                        override fun onSurfaceTextureDestroyed(surface: android.graphics.SurfaceTexture): Boolean {
                                            player.clearVideoTextureView(this@apply)
                                            return true
                                        }
                                        override fun onSurfaceTextureUpdated(surface: android.graphics.SurfaceTexture) {}
                                    }
                                }
                            },
                            // Transparent until a real frame renders, so the
                            // cover or placeholder shows instead of black.
                            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (hasFrame) 1f else 0f }.clickable {
                                if (player.isPlaying) player.pause() else player.play()
                            },
                        )
                    }
                    if (buffering) {
                        androidx.compose.material3.CircularProgressIndicator(color = Am.Accent)
                    } else if (!playing) {
                        Box(
                            Modifier.size(64.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)),
                            Alignment.Center,
                        ) { Icon(Icons.Filled.PlayArrow, null, Modifier.size(34.dp), tint = Color.White) }
                    }
                }
                info?.let { TikTokOverlay(it, item.title, item.url) }
                if (failed && player != null) {
                    Box(
                        Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp)
                            .clip(RoundedCornerShape(50)).background(Am.Accent)
                            .clickable {
                                triedFile = false
                                localFile = null
                                hasFrame = false
                                verifying = false
                                failed = false
                                loading = true
                                playerScope.launch {
                                    direct = withContext(Dispatchers.IO) { runCatching { TikTokWeb.playUrl(item) }.getOrNull() }
                                    failed = direct == null
                                    loading = false
                                }
                            }.padding(horizontal = 18.dp, vertical = 10.dp),
                        Alignment.Center,
                    ) { Text("Retry", color = Am.OnAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                }
                if (player == null || failed) {
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                fallbackWeb[0] = this
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.mediaPlaybackRequiresUserGesture = false
                                settings.userAgentString = UA
                                // Transparent until the page finishes: the cover /
                                // placeholder underneath shows while TikTok's
                                // player page loads instead of a black fill.
                                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                webViewClient = object : WebViewClient() {
                                    override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                                        runCatching { view.destroy() }
                                        return true
                                    }
                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        webReady = true
                                        view?.evaluateJavascript(
                                            "(function(){var t=(document.body&&document.body.innerText||'');return /verify|captcha|Please wait|drag the slider|Security check/i.test(t);})()",
                                        ) { value -> if (value == "true") verifying = true }
                                    }
                                }
                                loadUrl("https://www.tiktok.com/player/v1/${item.id}?autoplay=1&loop=1&music_info=1&description=1")
                            }
                        },
                        // Hidden (alpha 0) until the player page has actually
                        // loaded, so the cover/placeholder fills the swipe-in
                        // instead of this WebView's black background.
                        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (webReady) 1f else 0f },
                    )
                }
                if (verifying) {
                    Box(
                        Modifier.align(Alignment.TopCenter).padding(top = 10.dp)
                            .clip(RoundedCornerShape(50)).background(Am.Accent)
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        Alignment.Center,
                    ) { Text("TikTok verification — solve it in the player", color = Am.OnAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                }
                if (loading) androidx.compose.material3.CircularProgressIndicator(color = Am.Accent)
            }
            if (harvest) {
                // Hidden page load: scroll the comments and harvest their text
                // for links (used when TikTok blocks the comments API).
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            harvestWeb[0] = this
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.userAgentString = UA
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (view == null) return
                                    playerScope.launch {
                                        runCatching {
                                            withTimeoutOrNull(45_000) {
                                                // Open the comments panel first (logged-out pages
                                                // keep it collapsed, so nothing renders to harvest).
                                                withContext(Dispatchers.Main) {
                                                    view.evaluateJavascript(
                                                        "(function(){try{var b=document.querySelector('[data-e2e=\"comment-icon\"]');if(b)b.click();}catch(e){}return 'ok';})()",
                                                    ) {}
                                                }
                                                delay(1200)
                                                for (step in 0 until 10) {
                                                    withContext(Dispatchers.Main) {
                                                        view.evaluateJavascript(
                                                            "(function(){try{var c=document.querySelector('[data-e2e=\"comment-list\"]');if(c){c.scrollTop+=1500;if(c.parentElement)c.parentElement.scrollTop+=1500;}window.scrollBy(0,1500);return 'ok';}catch(e){return 'err';}})()",
                                                        ) {}
                                                        scanProgress = 0.45f + 0.5f * ((step + 1) / 10f)
                                                        scanStatus = "Reading comments on the page… scroll ${step + 1}/10"
                                                    }
                                                    delay(900)
                                                }
                                                val found = withContext(Dispatchers.Main) {
                                                    suspendCancellableCoroutine<List<String>> { cont ->
                                                        view.evaluateJavascript(
                                                            "(function(){try{var els=document.querySelectorAll('[data-e2e=\"comment-level-1\"],[data-e2e=\"comment-level-2\"]');var out=[];els.forEach(function(e){var t=e.innerText||'';if(t)out.push(t);});if(out.length===0){out.push((document.body&&document.body.innerText||'').slice(0,30000));}return JSON.stringify(out);}catch(e){return '[]';}})()",
                                                        ) { value ->
                                                            val links = runCatching {
                                                                val inner = JSONTokener(value ?: "[]").nextValue() as? String ?: "[]"
                                                                val arr = JSONArray(inner)
                                                                scanCommentsChecked = arr.length()
                                                                (0 until arr.length()).flatMap { scanLinks(arr.optString(it)) }
                                                            }.getOrDefault(emptyList())
                                                            cont.resume(links.distinct())
                                                        }
                                                    }
                                                }
                                                val resolved = withContext(Dispatchers.IO) {
                                                    TikTokWeb.resolveShortLinks(found, timeoutMs = 3_000, maxResolve = 6)
                                                }
                                                withContext(Dispatchers.Main) {
                                                    harvestedLinks = resolved
                                                    linkScanDone = true
                                                    scanProgress = 1f
                                                    scanStatus = "Checked the caption and $scanCommentsChecked comments on the page"
                                                }
                                            }
                                        }
                                        harvest = false
                                        runCatching { harvestWeb[0]?.destroy() }
                                        harvestWeb[0] = null
                                    }
                                }
                            }
                            loadUrl(item.url)
                        }
                    },
                    modifier = Modifier.size(1.dp).graphicsLayer { alpha = 0f },
                )
            }
            val drives = driveLinksOf(allLinks)
            val alights = alightLinksOf(allLinks)
            val xmlCandidates = xmlLinksOf(allLinks)
            val audioFiles = audioFileLinksOf(allLinks)
            val otherLink = allLinks.firstOrNull {
                it !in drives && it !in alights && it !in xmlCandidates && it !in audioFiles
            }
            if (drives.isNotEmpty() || alights.isNotEmpty() || xmlCandidates.isNotEmpty() || audioFiles.isNotEmpty() || otherLink != null) {
                Column(
                    Modifier.fillMaxWidth().background(Am.HomeBg).padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (alights.isNotEmpty()) {
                        // PRIMARY Alight action: full-width, icon, >=48dp —
                        // the old 24dp text pill here opened the link in a
                        // browser and was effectively untappable. Tapping
                        // imports via the XML importer (Alight candidates
                        // first, then every other harvested link).
                        Row(
                            Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(24.dp)).background(Am.Accent)
                                .clickable { onXml((alights + xmlCandidates + allLinks).distinct()) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(HomeIcons.ImportFile, null, Modifier.size(20.dp), tint = Am.OnAccent)
                            Spacer(Modifier.width(9.dp))
                            Text("Import Alight preset", color = Am.OnAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // External-open pills only, one per distinct link kind.
                        // (The old "Import XML" pill here duplicated BOTH the
                        // full-width Import Alight button above and the fixed
                        // Import XML button below — all three called onXml.)
                        drives.firstOrNull()?.let { url -> LinkPill("Open Drive", Color(0xFF2E9E63), HomeIcons.Link) { uriHandler.openUri(url) } }
                        alights.firstOrNull()?.let { url -> LinkPill("Open Alight link", Am.Accent, HomeIcons.Link) { uriHandler.openUri(url) } }
                        audioFiles.firstOrNull()?.let { url -> LinkPill("Open audio file", Am.Navy, HomeIcons.Audio) { uriHandler.openUri(url) } }
                        otherLink?.let { url -> LinkPill("Link", Am.Navy, HomeIcons.Link) { uriHandler.openUri(url) } }
                    }
                }
            } else {
                val elapsedSec = if (scanStartedAt > 0) (System.currentTimeMillis() - scanStartedAt) / 1000.0 else 0.0
                val etaSec = if (!linkScanDone && scanProgress > 0.05f && scanStartedAt > 0) {
                    (elapsedSec * (1f - scanProgress) / scanProgress).toInt()
                } else 0
                Row(
                    Modifier.fillMaxWidth().background(Am.HomeBg).padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (linkScanDone) {
                                "No Drive/Alight/XML links found (caption + $scanCommentsChecked comments checked)"
                            } else {
                                scanStatus
                            },
                            color = Am.HomeMid, fontSize = 12.sp,
                        )
                        if (!linkScanDone) {
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { scanProgress.coerceIn(0f, 1f) },
                                Modifier.fillMaxWidth().padding(top = 6.dp).height(4.dp).clip(RoundedCornerShape(2.dp)),
                                color = Am.Accent,
                                trackColor = Am.Card,
                            )
                            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                                Text("${(scanProgress.coerceIn(0f, 1f) * 100).toInt()}%", color = Am.HomeMid, fontSize = 11.sp)
                                Spacer(Modifier.weight(1f))
                                if (etaSec > 0) Text("~${etaSec}s left", color = Am.HomeMid, fontSize = 11.sp)
                            }
                        }
                    }
                    if (linkScanDone) {
                        Spacer(Modifier.width(8.dp))
                        LinkPill("Retry scan", Am.Accent, Icons.Filled.Refresh) {
                            // Rerun the whole bounded scan (caption +
                            // comments) via the keyed effect above.
                            scanRestart++
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().background(Am.HomeBg).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // One canonical XML-import affordance per state: when an
                // Alight link was found, the full-width "Import Alight
                // preset" above is it (this button would be a same-action
                // duplicate calling the same onXml). Otherwise this fixed
                // button is the import action (it also works with no
                // harvested links — TikTokWeb.xml scans page/comments).
                if (alights.isEmpty()) {
                    Box(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(24.dp)).background(Am.Navy).clickable { onXml(allLinks) }, Alignment.Center) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(ExportIcons.Xml, null, Modifier.size(18.dp), tint = Am.OnNavy)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.tiktok_import_xml), color = Am.OnNavy, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Box(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(24.dp)).background(Am.Card).clickable(onClick = onAudio), Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(HomeIcons.Audio, null, Modifier.size(18.dp), tint = Am.HomeInk)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.tiktok_import_audio), color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
    }
    DisposableEffect(item.id) {
        onDispose {
            runCatching { fallbackWeb[0]?.destroy() }
            fallbackWeb[0] = null
            runCatching { harvestWeb[0]?.destroy() }
            harvestWeb[0] = null
        }
    }
}

private object TikTokWeb {
    private val gate = Mutex()
    private var lastRequest = 0L
    private val cache = HashMap<String, Pair<Long, List<TikTokItem>>>()
    private val suggestionCache = HashMap<String, Pair<Long, List<String>>>()
    private const val MAX_STREAM_RESULTS = 60

    /** Blocking (collect-all) search kept for compatibility; the screen
     *  uses [searchStreaming] so results paint as each source answers. */
    suspend fun search(query: String, page: Int = 1, onProgress: (Float) -> Unit = {}): List<TikTokItem> =
        searchStreaming(query, page, onProgress)

    /**
     * TikTok's own search suggestions, best-effort and cached (10 min).
     * The signed web endpoint the search page uses
     * (`/api/search/suggested_general/list/`) answers
     * `{"status_msg":"url doesn't match"}` to unsigned requests
     * (verified live), so the primary source is TikTok's mobile
     * suggestion service (`aweme/v1/search/sug`, `sug_list[].content`,
     * also verified live, no signature needed); the web endpoint is
     * tried as a fallback and parsed generically. Callers bound the
     * whole thing with a timeout — suggestions never block a search.
     */
    suspend fun suggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext emptyList()
        val key = trimmed.lowercase()
        synchronized(suggestionCache) {
            suggestionCache[key]?.takeIf { System.currentTimeMillis() - it.first < 600_000 }?.let {
                return@withContext it.second
            }
        }
        val enc = URLEncoder.encode(trimmed, "UTF-8")
        var out = parseSuggestions(
            fetch("https://api16-normal-c-useast1a.tiktokv.com/aweme/v1/search/sug/?keyword=$enc&count=10&aid=1233", 2_000, 2_500),
        )
        if (out.isEmpty()) {
            out = parseSuggestions(
                fetch(
                    "https://www.tiktok.com/api/search/suggested_general/list/?aid=1988&app_name=tiktok_web" +
                        "&device_platform=web_pc&browser_language=en&cookie_enabled=true&count=10&offset=0" +
                        "&from_page=search&search_keyword=$enc",
                    2_000, 2_500,
                ),
            )
        }
        out = out.filter { it.isNotBlank() && !it.equals(trimmed, ignoreCase = true) }
            .distinctBy { it.lowercase() }
            .take(10)
        if (out.isNotEmpty()) {
            synchronized(suggestionCache) { suggestionCache[key] = System.currentTimeMillis() to out }
        }
        out
    }

    /** Parses both suggestion shapes: mobile `sug_list[].content` and
     *  the web endpoint's nested `data`/`suggest` objects. */
    private fun parseSuggestions(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val sugList = root.optJSONArray("sug_list")
        if (sugList != null) {
            return (0 until sugList.length()).mapNotNull { i ->
                val o = sugList.optJSONObject(i) ?: return@mapNotNull null
                o.optString("content").takeIf { it.isNotBlank() }
                    ?: o.optJSONObject("word_record")?.optString("words_content")?.takeIf { it.isNotBlank() }
            }
        }
        val out = mutableListOf<String>()
        fun collect(node: Any?, depth: Int) {
            if (depth > 6 || out.size >= 16) return
            when (node) {
                is JSONObject -> {
                    for (field in listOf("content", "words_content", "word", "keyword", "text", "suggest")) {
                        val value = node.optString(field).takeIf { it.isNotBlank() }
                        if (value != null) { out += value; break }
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k in listOf("content", "words_content", "word", "keyword", "text", "suggest")) continue
                        collect(node.opt(k), depth + 1)
                    }
                }
                is JSONArray -> for (i in 0 until node.length()) collect(node.opt(i), depth + 1)
            }
        }
        collect(root, 0)
        return out
    }

    /**
     * Streaming search: every mirror batch is emitted via [onBatch] the
     * moment it lands (bare cards first), then oEmbed enrichment emits
     * again as each cover/title arrives. Neither phase can hold the
     * caller past its budget ([mirrorBudgetMs] / [enrichBudgetMs]), and
     * mirror/probe fetches use short socket timeouts so a hung mirror
     * dies in seconds instead of the old 20s+25s. Returns the merged
     * result (also what was emitted, de-duplicated, capped per page).
     */
    suspend fun searchStreaming(
        query: String,
        page: Int = 1,
        onProgress: (Float) -> Unit = {},
        mirrorBudgetMs: Long = 12_000,
        enrichBudgetMs: Long = 6_000,
        extras: Boolean = true,
        onBatch: (List<TikTokItem>) -> Unit = {},
    ): List<TikTokItem> = withContext(Dispatchers.IO) {
        val key = query.trim()
        if (key.isEmpty()) return@withContext emptyList()
        val cacheKey = "$key#$page"
        // Cache reads/writes are synchronised (plain HashMap touched from
        // many IO threads was a race/corruption hazard) and expired
        // entries are evicted instead of lingering.
        val cached = synchronized(cache) {
            val hit = cache[cacheKey]
            if (hit != null && System.currentTimeMillis() - hit.first >= 10 * 60_000) {
                cache.remove(cacheKey); null
            } else {
                hit
            }
        }?.second
        if (cached != null) {
            onBatch(cached)
            onProgress(1f)
            return@withContext cached
        }
        val sync = Any()
        val links = LinkedHashSet<String>()
        val emitted = LinkedHashMap<String, TikTokItem>()
        fun emit(rawItems: List<TikTokItem>) {
            val toSend = mutableListOf<TikTokItem>()
            synchronized(sync) {
                for (raw in rawItems) {
                    val old = emitted[raw.id]
                    when {
                        old == null -> {
                            if (emitted.size < MAX_STREAM_RESULTS) {
                                emitted[raw.id] = raw; toSend += raw
                            }
                        }
                        else -> {
                            val merged = mergeTikTokItem(old, raw)
                            if (merged != old) { emitted[raw.id] = merged; toSend += merged }
                        }
                    }
                }
            }
            if (toSend.isNotEmpty()) runCatching { onBatch(toSend) }
        }
        fun collectLinks(html: String): List<String> {
            val decoded = runCatching { URLDecoder.decode(html, "UTF-8") }.getOrDefault(html).replace("&amp;", "&")
            val out = LinkedHashSet<String>()
            Regex("""(?:https?:)?//(?:www\.)?tiktok\.com/@[A-Za-z0-9._-]+/video/\d+""").findAll(decoded).forEach { match ->
                val link = match.value
                out += if (link.startsWith("//")) "https:$link" else if (link.startsWith("http")) link else "https://$link"
            }
            Regex("""/@[A-Za-z0-9._-]+/video/\d+""").findAll(decoded).forEach { out += "https://www.tiktok.com" + it.value }
            return out.toList()
        }
        val quoted = URLEncoder.encode("site:tiktok.com $key", "UTF-8")
        val start = (page - 1) * 120
        val bing = URLEncoder.encode("site:tiktok.com $key", "UTF-8")
        val firstBase = (page - 1) * 40
        // Fetch the mirrors concurrently: eight sequential round trips was
        // the slowest part of the tool.
        // TikTok's tag pages are server-rendered and carry real video links,
        // so they keep search alive even when the JS search page is behind a
        // wall and the engines throttle us.
        val tagSlug = key.lowercase(java.util.Locale.US).replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-')
        val urls = listOf(start, start + 30, start + 60, start + 90).map { offset ->
            "https://html.duckduckgo.com/html/?q=$quoted&s=$offset"
        } + listOf(firstBase + 1, firstBase + 11, firstBase + 21, firstBase + 31).map { first ->
            "https://www.bing.com/search?q=$bing&first=$first"
        } + (if (extras) listOf(
            // Verified live 2026-12-11: DuckDuckGo HTML and Brave both return
            // real /video/<id> links for site:tiktok.com queries; Bing and
            // TikTok's own search page often render none when logged out.
            "https://search.brave.com/search?q=$bing",
            "https://lite.duckduckgo.com/lite/?q=$quoted",
        ) else emptyList()) + listOf("https://www.tiktok.com/search?q=" + URLEncoder.encode(key, "UTF-8") + "&offset=" + ((page - 1) * 30)) +
            listOfNotNull(tagSlug.takeIf { it.isNotBlank() }?.let { "https://www.tiktok.com/tag/$it" })
        var doneCount = 0
        // Each mirror emits its bare cards as soon as it answers; the
        // slowest mirror can no longer delay the others ( previously all
        // nine were awaited, then collected, then returned).
        val mirrorCompleted = withTimeoutOrNull(mirrorBudgetMs) {
            coroutineScope {
                urls.map { url ->
                    async {
                        try {
                            val html = fetch(url, connectMs = 3_000, readMs = 5_000)
                            if (html != null) {
                                val foundLinks = collectLinks(html)
                                synchronized(sync) { links.addAll(foundLinks) }
                                val bare = foundLinks.mapNotNull { link -> runCatching { item(link, metadata = false) }.getOrNull() }
                                if (bare.isNotEmpty()) emit(bare)
                            }
                        } finally {
                            synchronized(sync) {
                                doneCount++
                                onProgress(0.65f * doneCount / urls.size.toFloat())
                            }
                        }
                    }
                }.awaitAll()
            }
        } != null
        // Metadata (oEmbed covers/titles) fetched in parallel batches —
        // 24 sequential round trips dominated search time.
        val capped = synchronized(sync) { links.toList() }.take(80)
        var metaDone = 0
        val metaGate = Semaphore(6)
        // Enrichment emits per item as covers/titles arrive (cards update
        // in place, stable keys) and is capped: it must never hold the
        // returned result — let alone first paint — hostage.
        val enrichCompleted = if (capped.isNotEmpty() && enrichBudgetMs > 0) {
            withTimeoutOrNull(enrichBudgetMs) {
                coroutineScope {
                    capped.mapIndexed { index, link ->
                        async {
                            if (index < 24) {
                                val found = runCatching {
                                    metaGate.withPermit { item(link, metadata = true, connectMs = 3_000, readMs = 5_000) }
                                }.getOrNull()
                                if (found != null) emit(listOf(found))
                            }
                            synchronized(sync) {
                                metaDone++
                                onProgress(0.65f + 0.35f * metaDone / capped.size.coerceAtLeast(1))
                            }
                        }
                    }.awaitAll()
                }
            } != null
        } else {
            true
        }
        val result = synchronized(sync) { emitted.values.toList() }
        // Cache ONLY complete, non-empty pages. The old code cached any
        // non-empty result — including a partial page whose remaining
        // mirrors were cut off by the timeout, or a bot-walled page that
        // yielded a couple of junk links — and served that truncated
        // list for 10 minutes, poisoning every retry of the same query.
        // Empty pages were already skipped; partial/timed-out pages now
        // are too (their items still paint this once, uncached, so an
        // in-place retry re-fetches every source).
        if (result.isNotEmpty() && mirrorCompleted && enrichCompleted) {
            synchronized(cache) { cache[cacheKey] = System.currentTimeMillis() to result }
        }
        onProgress(1f)
        result
    }

    /** Creator + counts for the preview overlay (oEmbed author + page stats). */
    suspend fun itemInfo(item: TikTokItem): TikTokInfo? = withContext(Dispatchers.IO) {
        fun count(html: String, key: String): Long =
            Regex(""""$key"\s*:\s*"?(\d+)"?""").find(html)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val page = unescape(fetch(item.url) ?: return@withContext null)
        val oembed = runCatching {
            fetch("https://www.tiktok.com/oembed?url=" + URLEncoder.encode(item.url, "UTF-8"))?.let { JSONObject(it) }
        }.getOrNull()
        val author = oembed?.optString("author_name")?.takeIf { it.isNotBlank() }
            ?: item.author.substringAfter("@").ifBlank { item.author }
        val avatar = Regex(""""avatarThumb"\s*:\s*\{\s*"urlList"\s*:\s*\["(https:[^"]+)""")
            .find(page)?.groupValues?.get(1)?.takeIf { it.startsWith("http") }
        TikTokInfo(
            author = author,
            avatar = avatar,
            likes = count(page, "diggCount"),
            comments = count(page, "commentCount"),
            shares = count(page, "shareCount"),
            plays = count(page, "playCount"),
            createTimeSec = parseCreateTimeSec(page),
        )
    }

    suspend fun playUrl(item: TikTokItem, connectMs: Int = 20_000, readMs: Int = 25_000): String? = withContext(Dispatchers.IO) {
        val html = fetch(item.url, connectMs, readMs) ?: return@withContext null
        extractPlayUrl(unescape(html))
    }

    private fun extractPlayUrl(decoded: String): String? {
        val patterns = listOf(
            Regex("""(?:playAddr|downloadAddr|play_addr)"\s*:\s*\{[^}]*?"url_list"\s*:\s*\["(https:[^"]+)"""),
            Regex("""(?:playAddr|downloadAddr|play_addr)"\s*:\s*"(https:[^"]+)"""),
            Regex("""https://[^"']*(?:aweme|video)[^"']*\.mp4[^"']*"""),
        )
        return patterns.asSequence().mapNotNull { match -> match.find(decoded)?.let { it.groupValues.getOrNull(1)?.takeIf(String::isNotBlank) ?: it.value } }
            .firstOrNull { it.startsWith("http") }
    }

    /** Links mentioned in the video's comments (top-level, best effort).
     *  Bounded by default (6 pages, short socket timeouts, partial
     *  results kept) so the preview scan finishes in seconds, and with
     *  [onChecked] reporting how many comment texts were examined. */
    suspend fun commentLinks(
        videoId: String,
        maxPages: Int = HARVEST_COMMENT_PAGES,
        connectMs: Int = 2_500,
        readMs: Int = 4_000,
        resolveTimeoutMs: Int = 3_000,
        maxResolve: Int = 6,
        onChecked: (Int) -> Unit = {},
    ): List<String> = withContext(Dispatchers.IO) {
        val texts = commentTextsBlocking(videoId, maxPages, connectMs, readMs, onProgressTexts = onChecked)
        resolveShortLinks(texts.flatMap(::scanLinks), timeoutMs = resolveTimeoutMs, maxResolve = maxResolve).distinct()
    }

    /** Follows shortener redirects (bit.ly, vt/vm.tiktok.com & friends)
     *  so pinned project links hidden behind them are classified as
     *  Drive/Alight/XML before any classifier sees them. Redirects are
     *  followed MANUALLY (HttpURLConnection will not cross http<->https
     *  hops, which is how several shorteners bounce). [timeoutMs] bounds
     *  each hop; [maxResolve] caps how many shorteners are followed
     *  (0 = unlimited); [deadlineEpochMs] (>0) stops resolving entirely
     *  so callers keep their partial harvest instead of timing out. */
    fun resolveShortLinks(
        links: List<String>,
        timeoutMs: Int = 8_000,
        maxResolve: Int = 0,
        deadlineEpochMs: Long = 0L,
    ): List<String> {
        val shorteners = setOf(
            "bit.ly", "tinyurl.com", "t.co", "cutt.ly", "is.gd", "shorturl.at", "rb.gy",
            "vt.tiktok.com", "vm.tiktok.com", "tiny.cc",
        )
        fun isShortener(link: String): Boolean {
            val host = link.substringAfter("://", link).substringBefore('/').lowercase()
            return host in shorteners || shorteners.any { host.endsWith(".$it") }
        }
        fun followRedirects(start: String): String? {
            var current = start
            var hops = 0
            while (hops < 5) {
                val conn = runCatching {
                    (URL(current).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false
                        connectTimeout = timeoutMs
                        readTimeout = timeoutMs
                        setRequestProperty("User-Agent", UA)
                        setRequestProperty("Accept", "*/*")
                    }
                }.getOrNull() ?: return null
                try {
                    val code = conn.responseCode
                    val location = conn.getHeaderField("Location")
                    if (code in 300..399 && !location.isNullOrBlank()) {
                        current = URL(URL(current), location).toString()
                        hops++
                        continue
                    }
                    return current
                } catch (_: Exception) {
                    return null
                } finally {
                    runCatching { conn.disconnect() }
                }
            }
            return current
        }
        var resolvedCount = 0
        return links.flatMap { link ->
            if (!isShortener(link)) return@flatMap listOf(link)
            if (maxResolve > 0 && resolvedCount >= maxResolve) return@flatMap listOf(link)
            if (deadlineEpochMs > 0 && System.currentTimeMillis() > deadlineEpochMs) return@flatMap listOf(link)
            resolvedCount++
            val resolved = followRedirects(link)
            listOfNotNull(link, resolved?.takeIf { it != link })
        }.distinct()
    }

    /** Comment texts (creators pin XML/Drive links here, not in the description). */
    suspend fun commentTexts(videoId: String): List<String> = withContext(Dispatchers.IO) {
        commentTextsBlocking(videoId)
    }

    /** Full caption text from the video page: every `desc` candidate on
     *  the page (itemStruct full caption first) plus meta/og
     *  descriptions. Previously only the FIRST `"desc"` match of a
     *  default-timeout (20s/25s) fetch was read — when that fetch was
     *  walled/slow the caption silently fell back to the truncated
     *  search-summary title and caption links vanished. Short timeouts
     *  here; oEmbed title only as a last-resort fallback. */
    suspend fun description(url: String): String = withContext(Dispatchers.IO) {
        runCatching {
            val page = unescape(fetch(url, connectMs = 5_000, readMs = 8_000) ?: return@withContext "")
            val candidates = extractDescCandidates(page)
            if (candidates.isNotEmpty()) {
                candidates.joinToString("\n")
            } else {
                val oembedTitle = runCatching {
                    fetch("https://www.tiktok.com/oembed?url=" + URLEncoder.encode(url, "UTF-8"), 3_000, 5_000)
                        ?.let { JSONObject(it) }?.optString("title")
                }.getOrNull().orEmpty()
                oembedTitle
            }
        }.getOrDefault("")
    }

    internal data class HarvestOutcome(
        val links: List<String>,
        val durationSec: Int? = null,
        val bitrateKbps: Int? = null,
        val declaredFps: Float? = null,
        val playUrl: String? = null,
        val createTimeSec: Long? = null,
        val commentsChecked: Int = 0,
    )

    internal data class CardProbe(
        val fps: Float? = null,
        val durationSec: Int? = null,
        val bitrateKbps: Int? = null,
        val thumb: File? = null,
    )

    /**
     * One bounded background pass per card, run only after results paint:
     * a single short-timeout page fetch yields FULL caption links
     * (every desc candidate, not just the first/stale summary),
     * createTime, declared duration/bitrate/fps and the play URL the
     * card probe can reuse; comments are paged deeper (6 pages) with
     * short socket timeouts under an internal deadline — so a slow
     * comment API returns what it has instead of the caller discarding
     * the WHOLE outcome at its outer timeout (the old 2-page/9s cut
     * lost caption links and playUrl together). Short links are
     * resolved (deadline-bounded) before classification.
     */
    suspend fun harvestItem(item: TikTokItem): HarvestOutcome = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val page = fetch(item.url, connectMs = 4_000, readMs = 6_000)?.let(::unescape).orEmpty()
        val desc = extractDescCandidates(page).joinToString("\n")
        val durationSec = Regex(""""duration"\s*:\s*(\d+)""").find(page)
            ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..3_600 }
        val rawBitrate = Regex(""""(?:Bitrate|bitrate)"\s*:\s*(\d+)""").find(page)
            ?.groupValues?.get(1)?.toIntOrNull()
        val bitrateKbps = rawBitrate?.let { if (it > 10_000) it / 1000 else it }?.takeIf { it > 0 }
        val declaredFps = Regex(""""[Ff]rame[Rr]ate"\s*:\s*([0-9]+(?:\.[0-9]+)?)""").find(page)
            ?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it > 0f }
        val commentTexts = commentTextsBlocking(
            item.id,
            maxPages = HARVEST_COMMENT_PAGES,
            connectMs = 2_500,
            readMs = 4_000,
            deadlineEpochMs = startedAt + HARVEST_COMMENT_BUDGET_MS,
        )
        val commentLinks = commentTexts.flatMap(::scanLinks)
        val links = resolveShortLinks(
            (scanLinks(item.title + "\n" + desc) + commentLinks).distinct(),
            timeoutMs = 2_500,
            maxResolve = 6,
            deadlineEpochMs = startedAt + HARVEST_ITEM_BUDGET_MS - 1_000L,
        )
        HarvestOutcome(
            links = links.distinct(),
            durationSec = durationSec,
            bitrateKbps = bitrateKbps,
            declaredFps = declaredFps,
            playUrl = extractPlayUrl(page),
            createTimeSec = parseCreateTimeSec(page),
            commentsChecked = commentTexts.size,
        )
    }

    /** Sampled real fps over the first ~1s / 120 frames (card budget). */
    private fun countCardFps(extractor: MediaExtractor, trackIndex: Int): Double {
        var counted = 0.0
        runCatching {
            extractor.selectTrack(trackIndex)
            var firstTs = -1L
            var lastTs = 0L
            var count = 0
            while (count < 120) {
                val ts = extractor.sampleTime
                if (ts < 0) break
                if (firstTs < 0L) firstTs = ts
                if (ts - firstTs > 1_000_000L) break
                count++
                lastTs = ts
                if (!extractor.advance()) break
            }
            if (count > 2 && lastTs > firstTs) {
                counted = (count - 1) * 1_000_000.0 / (lastTs - firstTs)
            }
        }
        return counted
    }

    /**
     * Lazy per-card probe (fps/duration/bitrate, plus a grabbed frame for
     * cover-less cards). Runs under [cardProbeGate] (2 at a time); the
     * caller applies the hard per-item timeout. Never called during
     * composition, so scrolling never pays for it synchronously.
     */
    suspend fun probeCard(item: TikTokItem, knownPlayUrl: String?, cacheDir: File): CardProbe? = withContext(Dispatchers.IO) {
        cardProbeGate.withPermit {
            val play = knownPlayUrl?.takeIf { it.startsWith("http") }
                ?: playUrl(item, connectMs = 4_000, readMs = 6_000)
                ?: return@withPermit null
            var fps: Float? = null
            var durationSec: Int? = null
            var bitrateKbps: Int? = null
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(play, mapOf("User-Agent" to UA, "Referer" to "https://www.tiktok.com/"))
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (!mime.startsWith("video")) continue
                    val declared = runCatching { format.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(0f)
                    val counted = countCardFps(extractor, i)
                    fps = (if (counted > 0.0) counted.toFloat() else declared).takeIf { it > 0f }
                    durationSec = runCatching { format.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)
                        .takeIf { it > 0 }?.let { (it / 1_000_000L).toInt() }
                    bitrateKbps = runCatching { format.getInteger(MediaFormat.KEY_BIT_RATE) }.getOrDefault(0)
                        .takeIf { it > 0 }?.let { if (it > 10_000) it / 1000 else it }
                    break
                }
            } catch (_: Exception) {
            } finally {
                runCatching { extractor.release() }
            }
            var thumb: File? = null
            if (item.cover == null) {
                thumb = runCatching {
                    val cached = File(cacheDir, "tiktok-thumb-${item.id}.jpg")
                    if (cached.exists() && cached.length() > 0) {
                        cached
                    } else {
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(play, mapOf("User-Agent" to UA, "Referer" to "https://www.tiktok.com/"))
                            if (durationSec == null) {
                                durationSec = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                    ?.toLongOrNull()?.takeIf { it > 0 }?.let { (it / 1000).toInt() }
                            }
                            val frame = retriever.getFrameAtTime(500_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            if (frame == null) {
                                null
                            } else {
                                cached.outputStream().use { frame.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
                                frame.recycle()
                                cached
                            }
                        } finally {
                            retriever.release()
                        }
                    }
                }.getOrNull()
            }
            if (fps == null && durationSec == null && bitrateKbps == null && thumb == null) null
            else CardProbe(fps = fps, durationSec = durationSec, bitrateKbps = bitrateKbps, thumb = thumb)
        }
    }

    private fun commentTextsBlocking(
        videoId: String,
        maxPages: Int = 10,
        connectMs: Int = 20_000,
        readMs: Int = 25_000,
        deadlineEpochMs: Long = 0L,
        onProgressTexts: (Int) -> Unit = {},
    ): List<String> {
        val texts = ArrayList<String>()
        var cursor = 0L
        repeat(maxPages) {
            if (deadlineEpochMs > 0 && System.currentTimeMillis() > deadlineEpochMs) return texts
            val body = fetch(
                "https://www.tiktok.com/api/comment/list/?aweme_id=$videoId&cursor=$cursor&count=50&aid=1988&app_language=en&app_name=tiktok_web&device_platform=web_pc",
                connectMs, readMs,
            ) ?: return texts
            val json = runCatching { JSONObject(body) }.getOrNull() ?: return texts
            // A walled/blocked API page (status_code != 0, no comments
            // array) ends paging with what we have — never spins on.
            val arr = json.optJSONArray("comments") ?: return texts
            if (arr.length() == 0) return texts
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.optString("text")?.takeIf { it.isNotBlank() }?.let(texts::add)
            }
            onProgressTexts(texts.size)
            val next = json.optLong("cursor", -1L)
            if (next <= cursor) return texts
            cursor = next
        }
        return texts
    }

    internal suspend fun item(url: String, metadata: Boolean = true, connectMs: Int = 20_000, readMs: Int = 25_000): TikTokItem? {
        val id = Regex("""/video/(\d+)""").find(url)?.groupValues?.get(1) ?: return null
        val author = url.substringAfter("@", "").substringBefore("/")
        var title = "TikTok · @$author".trim()
        var cover: String? = null
        if (metadata) runCatching {
            fetch("https://www.tiktok.com/oembed?url=" + URLEncoder.encode(url, "UTF-8"), connectMs, readMs)?.let { JSONObject(it) }.let { json ->
                title = json?.optString("title").orEmpty().ifBlank { title }
                cover = json?.optString("thumbnail_url").orEmpty().takeIf { it.startsWith("http") }
            }
        }
        return TikTokItem(id, url, title, "@$author", cover)
    }

    suspend fun xml(url: String, extraLinks: List<String> = emptyList()): String? = withContext(Dispatchers.IO) {
        val (oembed, page) = kotlinx.coroutines.coroutineScope {
            val a = async { fetch("https://www.tiktok.com/oembed?url=" + URLEncoder.encode(url, "UTF-8")) }
            val b = async { fetch(url) }
            a.await() to b.await()
        }
        val text = unescape(listOfNotNull(oembed, page).joinToString(" "))
        xmlIn(text)?.let { return@withContext it }
        fun xmlCandidates(source: String): List<String> =
            Regex("""https?://[^\s"'<>]+""").findAll(source).map { it.value.trimEnd('.', ',', ')', ']', '}') }
                // Same classification the cards/preview use (isXmlCandidate).
                .filter(::isXmlCandidate).distinct().take(8).toList()
        suspend fun tryCandidates(candidates: List<String>): String? {
            if (candidates.isEmpty()) return null
            // Candidate downloads in parallel (bounded): sequential fetches
            // across up to 8 links was most of the import wait.
            val gate = Semaphore(4)
            return kotlinx.coroutines.coroutineScope {
                candidates.map { candidate ->
                    async {
                        gate.withPermit {
                            val direct = driveDirect(candidate) ?: candidate.replace("?dl=0", "?dl=1")
                            val bytes = fetchBytes(direct) ?: return@withPermit null
                            xmlIn(bytes.toString(Charsets.UTF_8)) ?: xmlIn(zipText(bytes))
                        }
                    }
                }.awaitAll().firstOrNull { it != null }
            }
        }
        tryCandidates(xmlCandidates(text))?.let { return@withContext it }
        // Creators usually pin the XML/Drive link in the comments, not the
        // description: scan comment texts (and any links the player already
        // harvested from the rendered page) before giving up.
        val videoId = Regex("""/video/(\d+)""").find(url)?.groupValues?.get(1)
        val comments = if (videoId != null) {
            runCatching { commentTexts(videoId) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        xmlIn(comments.joinToString("\n"))?.let { return@withContext it }
        tryCandidates(resolveShortLinks((extraLinks + comments.flatMap(::scanLinks)).distinct()).filter(::isXmlCandidate))?.let { return@withContext it }
        tryCandidates(extraLinks)?.let { return@withContext it }
        null
    }

    private fun xmlIn(text: String): String? {
        val clean = unescape(text)
        return Regex("""<scene[\s\S]*?</scene>""").find(clean)?.value
            ?: Regex("""<project[\s\S]*?</project>""").find(clean)?.value
            ?: Regex("""(?:scene|project)"\s*:\s*"(<[a-zA-Z][\s\S]*?</(?:scene|project)>)""").find(clean)?.groupValues?.get(1)?.let(::unescape)
    }

    private fun driveDirect(url: String): String? {
        val id = Regex("""/file/d/([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)
            ?: Regex("""[?&]id=([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)
            ?: return null
        return "https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t"
    }

    private fun zipText(bytes: ByteArray): String {
        if (bytes.size < 4 || bytes[0] != 'P'.code.toByte() || bytes[1] != 'K'.code.toByte()) return ""
        return runCatching {
            java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory || !entry.name.endsWith(".xml", true)) continue
                    val data = zip.readNBytes(16 shl 20)
                    val text = data.toString(Charsets.UTF_8)
                    if (text.contains("<scene", true) || text.contains("<project", true)) return@use text
                }
                ""
            }
        }.getOrDefault("")
    }

    private fun fetchBytes(url: String): ByteArray? {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "application/xml,application/zip,text/xml,application/octet-stream,*/*")
            instanceFollowRedirects = true
        }
        return try {
            if (c.responseCode !in 200..299) null else c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0
                while (total < (16 shl 20)) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        } finally {
            c.disconnect()
        }
    }

    private fun unescape(value: String): String = value
        .replace("\\u002F", "/")
        .replace("\\u002f", "/")
        .replace("\\/", "/")
        .replace("\\u003C", "<")
        .replace("\\u003c", "<")
        .replace("\\u003E", ">")
        .replace("\\u003e", ">")
        .replace("\\u0026", "&")
        .replace("\\u0022", "\"")
        .replace("\\u0027", "'")
        .replace("\\n", "\n")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")

    private fun fetch(url: String, connectMs: Int = 20_000, readMs: Int = 25_000): String? {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectMs
            readTimeout = readMs
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept-Language", "en")
            setRequestProperty("Referer", "https://www.tiktok.com/")
            instanceFollowRedirects = true
        }
        return try {
            if (c.responseCode !in 200..299) null else c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (_: Exception) {
            null
        } finally {
            c.disconnect()
        }
    }
}

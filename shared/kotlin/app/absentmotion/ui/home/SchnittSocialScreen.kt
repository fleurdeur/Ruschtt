package app.absentmotion.ui.home

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.absentmotion.R
import app.absentmotion.engine.EngineThread
import app.absentmotion.platform.Context
import app.absentmotion.social.SchnittAnnouncement
import app.absentmotion.social.SchnittAsset
import app.absentmotion.social.SchnittAuthApi
import app.absentmotion.social.SchnittComment
import app.absentmotion.social.SchnittCommunityApi
import app.absentmotion.social.SchnittJson
import app.absentmotion.social.SchnittMe
import app.absentmotion.social.SchnittNotice
import app.absentmotion.social.SchnittPost
import app.absentmotion.social.SchnittProfile
import app.absentmotion.social.SchnittServices
import app.absentmotion.social.SchnittSession
import app.absentmotion.social.SchnittSocialException
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.enterFade
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Material 3 chat_bubble glyph (filled), defined inline: the extended
 *  icons artifact is not worth its size for a handful of glyphs. */
internal val M3ChatBubble: androidx.compose.ui.graphics.vector.ImageVector by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder(
        name = "ChatBubble",
        defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f,
    ).addPath(
        androidx.compose.ui.graphics.vector.PathData {
            moveTo(20f, 2f)
            lineTo(4f, 2f)
            curveTo(2.9f, 2f, 2f, 2.9f, 2f, 4f)
            lineTo(2f, 22f)
            lineTo(6f, 18f)
            lineTo(20f, 18f)
            curveTo(21.1f, 18f, 22f, 17.1f, 22f, 16f)
            lineTo(22f, 4f)
            curveTo(22f, 2.9f, 21.1f, 2f, 20f, 2f)
            close()
        },
        fill = androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.Black),
    ).build()
}

/** Material pause glyph (filled): two vertical bars. */
internal val M3Pause: androidx.compose.ui.graphics.vector.ImageVector by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder(
        name = "Pause",
        defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f,
    ).addPath(
        androidx.compose.ui.graphics.vector.PathData {
            moveTo(6f, 19f)
            lineTo(6f, 5f)
            lineTo(10f, 5f)
            lineTo(10f, 19f)
            close()
            moveTo(14f, 5f)
            lineTo(18f, 5f)
            lineTo(18f, 19f)
            lineTo(14f, 19f)
            close()
        },
        fill = androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.Black),
    ).build()
}

// ---------------------------------------------------------------- hub

@Composable
fun SchnittCommunityHub(modifier: Modifier = Modifier, engine: (() -> EngineThread)? = null, onTheme: ((String) -> Unit)? = null, onImportFile: (Uri) -> Unit) {
    // One community screen: the social feed (posts, profiles, activity).
    SchnittSocialScreen(modifier, engine, onTheme) { file -> onImportFile(Uri.fromFile(file)) }
}

// ---------------------------------------------------------------- helpers

private fun toast(context: Context, text: String) {
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}

internal fun socialErrorText(context: Context, e: Throwable): String {
    val code = (e as? SchnittSocialException)?.code ?: return when (e) {
        is java.net.SocketTimeoutException -> "The server took too long to respond. Check your connection and try again."
        is java.net.UnknownHostException, is java.net.ConnectException -> "Couldn't reach the community server. Check your internet connection."
        else -> e.message?.takeIf { it.isNotBlank() } ?: "community_unavailable"
    }
    return when (code) {
        "unauthorized", "invalid_login" -> context.getStringSafe(R.string.social_session_expired)
        "profile_required" -> context.getStringSafe(R.string.social_profile_required)
        "username_taken" -> "That username is taken."
        "invalid_profile" -> context.getStringSafe(R.string.social_username_hint)
        "rate_limited" -> "Too fast — wait a moment and try again."
        "file_too_large" -> context.getStringSafe(R.string.social_media_limits) + " " + context.getStringSafe(R.string.social_file_limits)
        "email_taken" -> "That email already has an account. Sign in instead."
        "invalid_credentials" -> "Check your email and password (6+ characters)."
        "invalid_body" -> "Write something first (up to 1000 characters)."
        "invalid_file" -> "That file can't be used here."
        "google_not_configured" -> context.getStringSafe(R.string.social_google_setup)
        "invalid_token", "token_expired" -> "Google sign-in failed. Try again."
        "token_check_failed" -> "Couldn't verify sign-in with the server. Try again in a moment."
        "server_error" -> "The community server had a problem. Try again in a moment."
        "mail_unavailable" -> "The reset email couldn't be sent right now. Try again later."
        "invalid_code" -> "That code is wrong or expired. Request a new code."
        "confirm_required" -> "Please confirm to continue."
        "not_found" -> "Couldn't find that. It may have been removed."
        else -> "Couldn't reach the community server. Try again later."
    }
}

private fun Context.getStringSafe(id: Int): String = runCatching { getString(id) }.getOrDefault("")

internal fun formatWhen(ms: Long): String =
    runCatching { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.getDefault()).format(Date(ms)) }.getOrDefault("")

private fun badgeColor(verification: String): Color? = when (verification) {
    "blue" -> Color(0xFF2196F3)
    "green" -> Color(0xFF34C759)
    "gold" -> Color(0xFFFFC107)
    else -> null
}

@Composable
private fun VerificationBadge(verification: String) {
    val color = badgeColor(verification) ?: return
    Box(Modifier.size(16.dp).clip(CircleShape).background(color), Alignment.Center) {
        Icon(Icons.Filled.Check, null, Modifier.size(11.dp), tint = Color.White)
    }
}

/** Staff checkmark plus award icon badges shown at the end of a name. */
@Composable
private fun ProfileBadges(profile: SchnittProfile) {
    if (!profile.staff && profile.badges.isEmpty() && profile.customBadge == null) return
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (profile.staff) {
            Box(Modifier.size(16.dp).clip(CircleShape).background(Color(0xFF116149)), Alignment.Center) {
                Icon(Icons.Filled.Check, null, Modifier.size(11.dp), tint = Color.White)
            }
        }
        profile.badges.forEach { key ->
            val pair = when (key) {
                "donator" -> HomeIcons.Heart to Color(0xFFE5484D)
                "creator" -> HomeIcons.Video to Color(0xFFFF9500)
                "partner" -> Icons.Filled.Person to Color(0xFF2196F3)
                else -> null
            }
            if (pair != null) {
                val (icon, tint) = pair
                Box(Modifier.size(18.dp).clip(CircleShape).background(tint.copy(alpha = 0.16f)), Alignment.Center) {
                    Icon(icon, null, Modifier.size(12.dp), tint = tint)
                }
            }
        }
        profile.customBadge?.let { badge ->
            val bitmap = rememberSocialBitmap(badge, maxSide = 96)
            if (bitmap != null) Image(bitmap, null, Modifier.size(18.dp))
        }
    }
}

private fun socialCacheDir(context: Context): File = File(context.cacheDir, "ruschtt-social").apply { mkdirs() }

private fun decodeSampled(file: File, maxSide: Int): android.graphics.Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeFile(file.absolutePath, options)
}

@Composable
private fun rememberSocialBitmap(asset: SchnittAsset?, videoThumb: Boolean = false, maxSide: Int = 1080): androidx.compose.ui.graphics.ImageBitmap? {
    val context = LocalContext.current
    val token = SchnittSession.token
    var state by remember(asset?.id, videoThumb, token) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(asset?.id, videoThumb, token, maxSide) {
        val a = asset ?: return@LaunchedEffect
        state = withContext(Dispatchers.IO) {
            runCatching {
                val dir = socialCacheDir(context)
                val file = File(dir, "asset-${a.id}")
                if (!file.exists() || file.length() == 0L) {
                    val api = SchnittCommunityApi(token)
                    if (a.isMedia) api.downloadMediaToFile(a.id, file, if (a.kind == "video") SchnittServices.VIDEO_MAX_BYTES else SchnittServices.IMAGE_MAX_BYTES)
                    else api.downloadAsset(a.id, file, SchnittServices.PROJECT_MAX_BYTES)
                }
                if (videoThumb) {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(file.absolutePath)
                        val frame = retriever.getFrameAtTime(0) ?: retriever.getFrameAtTime(1_000_000)
                        frame?.let { val s = 720f / maxOf(it.width, it.height).coerceAtLeast(1); if (s < 1f) android.graphics.Bitmap.createScaledBitmap(it, (it.width * s).toInt().coerceAtLeast(1), (it.height * s).toInt().coerceAtLeast(1), true) else it }
                    } finally {
                        runCatching { retriever.release() }
                    }
                } else {
                    decodeSampled(file, maxSide)
                }
            }.getOrNull()?.asImageBitmap()
        }
    }
    return state
}

@Composable
private fun Avatar(profile: SchnittProfile?, size: androidx.compose.ui.unit.Dp = 44.dp, onClick: (() -> Unit)? = null) {
    val bitmap = rememberSocialBitmap(profile?.avatar, maxSide = 256)
    val shown = if (onClick != null) Modifier.clickable { onClick() } else Modifier
    Box(
        shown.size(size).clip(CircleShape).background(Am.Card)
            .then(if (bitmap == null) Modifier.border(1.dp, Am.HomeLine, CircleShape) else Modifier),
        Alignment.Center,
    ) {
        if (bitmap != null) Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(
            (profile?.name?.firstOrNull() ?: profile?.username?.firstOrNull() ?: '?').uppercaseChar().toString(),
            color = Am.Accent, fontSize = (size.value * 0.42f).sp, fontWeight = FontWeight.Bold,
        )
    }
}

private fun announcementPrefs(context: Context) = context.getSharedPreferences("ruschtt.avisos", Context.MODE_PRIVATE)

/** Returns (idToken, errorDetail); exactly one is non-null. */
private suspend fun googleIdToken(activity: Activity): Pair<String?, String?> = withContext(Dispatchers.Main) {
    runCatching {
        val manager = androidx.credentials.CredentialManager.create(activity)
        val option = com.google.android.libraries.identity.googleid.GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(SchnittServices.GOOGLE_WEB_CLIENT_ID)
            .build()
        val request = androidx.credentials.GetCredentialRequest.Builder()
            .addCredentialOption(option)
            .build()
        val response = manager.getCredential(activity, request)
        val credential = response.credential
        if (credential.type == com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.createFrom(credential.data).idToken
        } else null
    }.fold(
        { token -> token to null },
        { e ->
            android.util.Log.w("SchnittSocial", "Google sign-in failed", e)
            null to ((e.javaClass.simpleName + ": " + (e.message ?: "")).trim().take(220))
        },
    )
}

// ---------------------------------------------------------------- main screen

// Returning to the feed should not wait on the network. The last page of each
// tab is kept for the session and painted at once, while one background
// refresh appends anything newer (the worker now materialises the feed, so
// that check is cheap); re-entering within a minute skips it entirely.
private class SessionFeed(val at: Long, val items: List<SchnittPost>, val next: String?)
private val sessionFeeds = HashMap<String, SessionFeed>()
private const val FEED_REUSE_MS = 60_000L

private fun feedCacheKey(tab: String, sort: String, tag: String?) = "${SchnittSession.token}|$tab|$sort|${tag.orEmpty()}"

@Composable
internal fun SchnittSocialScreen(modifier: Modifier = Modifier, engine: (() -> EngineThread)? = null, onTheme: ((String) -> Unit)? = null, onImportFile: (File) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var me by remember { mutableStateOf<SchnittMe?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var feedTab by remember { mutableStateOf("foryou") }
    var sort by remember { mutableStateOf("newest") }
    val items = remember { mutableStateListOf<SchnittPost>() }
    var cursor by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var unread by remember { mutableIntStateOf(0) }
    var accountOpen by remember { mutableStateOf(false) }
    var notificationsOpen by remember { mutableStateOf(false) }
    var profileId by remember { mutableStateOf<String?>(null) }
    var commentsPost by remember { mutableStateOf<SchnittPost?>(null) }
    var searchOpen by remember { mutableStateOf(false) }
    var announcements by remember { mutableStateOf<List<SchnittAnnouncement>>(emptyList()) }
    var popupAnnouncement by remember { mutableStateOf<SchnittAnnouncement?>(null) }
    var feedTag by remember { mutableStateOf<String?>(null) }
    var composerOpen by remember { mutableStateOf(false) }
    var adminOpen by remember { mutableStateOf(false) }

    fun api(): SchnittCommunityApi = SchnittCommunityApi(SchnittSession.token)
    fun refreshUnread() {
        if (!SchnittSession.signedIn) { unread = 0; return }
        scope.launch(Dispatchers.IO) { runCatching { unread = api().unreadSummary() } }
    }
    fun loadMe() {
        scope.launch(Dispatchers.IO) {
            runCatching {
                if (SchnittSession.signedIn && !SchnittAuthApi.sessionValid(SchnittSession.token)) {
                    withContext(Dispatchers.Main) { SchnittSession.clear(context) }
                    null
                } else if (SchnittSession.signedIn) api().me()
                else null
            }.onSuccess { me = it }
        }
    }
    fun loadFeed(reset: Boolean) {
        val cacheKey = feedCacheKey(feedTab, sort, feedTag)
        if (reset) {
            val cached = sessionFeeds[cacheKey]
            if (cached != null) {
                items.clear(); items.addAll(cached.items)
                cursor = cached.next; loading = false
                if (System.currentTimeMillis() - cached.at < FEED_REUSE_MS) return
            } else { loading = true; cursor = null }
        }
        else if (cursor == null || loadingMore) return
        else loadingMore = true
        scope.launch(Dispatchers.IO) {
            runCatching {
                api().feed(
                    tab = feedTab,
                    sort = sort,
                    category = if (feedTab == "official") "announcement" else "",
                    userId = null,
                    cursor = if (reset) null else cursor,
                    tag = feedTag,
                )
            }.onSuccess { (posts, next) ->
                withContext(Dispatchers.Main) {
                    if (reset) { items.clear() }
                    val known = items.mapTo(HashSet()) { it.id }
                    items.addAll(posts.filter { it.id !in known })
                    cursor = next
                    loading = false; loadingMore = false
                    if (reset) {
                        if (sessionFeeds.size > 8) sessionFeeds.clear()
                        sessionFeeds[cacheKey] = SessionFeed(System.currentTimeMillis(), items.toList(), next)
                    }
                }
            }.onFailure { e ->
                withContext(Dispatchers.Main) {
                    loading = false; loadingMore = false
                    toast(context, socialErrorText(context, e))
                }
            }
        }
    }

    fun loadAnnouncements() {
        scope.launch(Dispatchers.IO) {
            val found = runCatching { SchnittCommunityApi.announcements() }.getOrDefault(emptyList())
            val prefs = announcementPrefs(context)
            val dismissed = prefs.getStringSet("dismissed", emptySet()).orEmpty()
            val seen = prefs.getStringSet("popupSeen", emptySet()).orEmpty()
            withContext(Dispatchers.Main) {
                announcements = found.filter { it.id !in dismissed }
                popupAnnouncement = found.firstOrNull { it.popup && it.id !in seen && it.id !in dismissed }
            }
        }
    }
    LaunchedEffect(Unit) {
        SchnittSession.load(context)
        loadMe()
        loadAnnouncements()
        refreshUnread()
    }
    LaunchedEffect(feedTab, sort, SchnittSession.token, feedTag) { if (feedTab != "presets") loadFeed(true) }

    Column(modifier.background(Am.HomeBg)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.social_feed), color = Am.HomeInk, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (me?.canVerify == true) {
                Text(
                    "Admin", color = Am.Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Am.Card).clickable { adminOpen = true }.padding(horizontal = 12.dp, vertical = 8.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(stringResource(R.string.social_search_people), color = Am.HomeMid, fontSize = 13.sp,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { searchOpen = true }.padding(horizontal = 10.dp, vertical = 8.dp))
            Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable { notificationsOpen = true }.padding(horizontal = 10.dp, vertical = 8.dp)) {
                Text(stringResource(R.string.social_activity), color = Am.HomeMid, fontSize = 13.sp)
                if (unread > 0) Box(
                    Modifier.align(Alignment.TopEnd).size(18.dp).clip(CircleShape).background(Color(0xFFE5484D)),
                    Alignment.Center,
                ) { Text("$unread", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
            }
            Box(Modifier.padding(start = 4.dp)) {
                Avatar(me?.profile, 36.dp) { accountOpen = true }
            }
        }

        // Announcement banner (broadcast avisos, dismissible).
        val banner = announcements.firstOrNull()
        if (banner != null) {
            val bg = when (banner.level) {
                "problema", "problem" -> Color(0x33E5484D)
                "atencao", "attention" -> Color(0x33FFC107)
                else -> Am.Card
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp)).background(bg)
                    .then(if (banner.link != null) Modifier.clickable {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(banner.link))) }
                    } else Modifier)
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Notifications, null, Modifier.size(20.dp), tint = Am.Accent)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(banner.text, color = Am.HomeInk, fontSize = 14.sp)
                    if (banner.time > 0) {
                        Text(formatWhen(banner.time), color = Am.HomeMid, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                Text("✕", color = Am.HomeMid, fontSize = 14.sp, modifier = Modifier.clickable {
                    val prefs = announcementPrefs(context)
                    val next = prefs.getStringSet("dismissed", emptySet()).orEmpty().toMutableSet().also { it.add(banner.id) }
                    prefs.edit().putStringSet("dismissed", next).apply()
                    announcements = announcements.filter { it.id != banner.id }
                }.padding(6.dp))
            }
        }

        // Feed tabs
        val showOfficial = me?.feedFilters?.contains("announcement") == true
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            SocialTabChip(stringResource(R.string.social_tab_for_you), feedTab == "foryou") { feedTab = "foryou" }
            SocialTabChip(stringResource(R.string.social_tab_following), feedTab == "following") { feedTab = "following" }
            if (showOfficial) SocialTabChip(stringResource(R.string.social_tab_official), feedTab == "official") { feedTab = "official" }
            SocialTabChip(stringResource(R.string.social_presets), feedTab == "presets") { feedTab = "presets" }
            Spacer(Modifier.width(8.dp))
            var sortOpen by remember { mutableStateOf(false) }
            Box {
                Text(
                    stringResource(when (sort) { "popular" -> R.string.social_sort_popular; "oldest" -> R.string.social_sort_oldest; else -> R.string.social_sort_newest }),
                    color = Am.HomeMid, fontSize = 13.sp, softWrap = false, maxLines = 1,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { sortOpen = true }.padding(horizontal = 10.dp, vertical = 8.dp),
                )
                androidx.compose.material3.DropdownMenu(sortOpen, { sortOpen = false }, containerColor = Am.Card) {
                    CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Am.HomeInk) {
                        for ((key, res) in listOf("newest" to R.string.social_sort_newest, "popular" to R.string.social_sort_popular, "oldest" to R.string.social_sort_oldest)) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(res), color = Am.HomeInk) },
                                onClick = { sort = key; sortOpen = false },
                            )
                        }
                    }
                }
            }
        }

        if (!feedTag.isNullOrBlank() && feedTab != "presets") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(Am.Accent)
                        .clickable { feedTag = null }.padding(horizontal = 12.dp, vertical = 6.dp),
                    Alignment.Center,
                ) { Text("#$feedTag  ✕", color = Am.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }

        Box(Modifier.fillMaxSize()) {
            if (feedTab == "presets") {
                CommunityTab(Modifier.fillMaxSize(), engine, onTheme) { onImportFile(it) }
            } else if (loading) {
                Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(color = Am.Accent) }
            } else if (items.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
                    Text(
                        stringResource(if (feedTab == "official") R.string.social_empty_official else R.string.social_empty_feed),
                        color = Am.HomeMid, fontSize = 14.sp,
                    )
                }
            } else {
                LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(items, key = { it.id }) { post ->
                        PostCard(
                            post = post,
                            mine = me?.profile?.id == post.author?.id,
                            staff = me?.canVerify == true,
                            onLike = { liked ->
                                scope.launch(Dispatchers.IO) {
                                    runCatching { api().likePost(post.id, liked) }
                                        .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
                                }
                            },
                            onComments = { commentsPost = post },
                            onProfile = { profileId = it },
                            onImportFile = onImportFile,
                            onDeleted = {
                                items.removeAll { it.id == post.id }
                            },
                            onOpenPost = { commentsPost = post },
                            onTag = { feedTag = it },
                            onPinned = { loadFeed(true) },
                            onEdited = { loadFeed(true) },
                        )
                        if (post.id == items.lastOrNull()?.id && cursor != null) {
                            LaunchedEffect(post.id) { loadFeed(false) }
                        }
                    }
                    if (loadingMore) item(key = "more") {
                        Box(Modifier.fillMaxWidth().padding(16.dp), Alignment.Center) { CircularProgressIndicator(color = Am.Accent, modifier = Modifier.size(24.dp)) }
                    }
                    item(key = "feed-end") { Spacer(Modifier.height(88.dp)) }
                }
            }
            if (feedTab != "presets") {
                Box(
                    Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 18.dp)
                        .size(58.dp).clip(CircleShape).background(Am.Accent)
                        .clickable {
                            if (!SchnittSession.signedIn) accountOpen = true
                            else if (me?.profile == null) {
                                toast(context, context.getStringSafe(R.string.social_profile_required))
                                accountOpen = true
                            } else composerOpen = true
                        },
                    Alignment.Center,
                ) { Icon(Icons.Filled.Add, null, Modifier.size(30.dp), tint = Am.OnAccent) }
            }
        }
    }

    if (accountOpen) {
        AccountDialog(
            me = me,
            onClose = { accountOpen = false; loadMe(); refreshUnread() },
            onOpenProfile = { profileId = it },
            onSignedOut = { me = null; loadFeed(true) },
        )
    }
    if (composerOpen) {
        PostComposerDialog(
            canAnnounce = me?.canVerify == true,
            onClose = { composerOpen = false },
            onPublish = { text, mediaFile, mediaKind, assetFile, assetKind, category, tags ->
                composerOpen = false
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        val client = api()
                        var mediaId: String? = null
                        var assetId: String? = null
                        mediaFile?.let { mediaId = client.uploadMedia(it, mediaKind ?: "image").id }
                        assetFile?.let { assetId = client.uploadAsset(it, assetKind ?: "project").id }
                        client.createPost(text, mediaId, assetId, category, tags)
                    }.onSuccess { created ->
                        withContext(Dispatchers.Main) {
                            if (feedTab == "foryou" || feedTab == "official" || feedTab == "following") items.add(0, created)
                            toast(context, if (created.status == "pending") "Sent for review — it appears once approved." else "Posted")
                        }
                    }.onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
                }
            },
        )
    }
    if (adminOpen && me?.canVerify == true) {
        SchnittAdminPanel(onClose = { adminOpen = false; loadMe(); loadAnnouncements() })
    }
    if (notificationsOpen) {
        NotificationsDialog(
            onClose = { notificationsOpen = false; refreshUnread() },
            onOpenPost = { id ->
                notificationsOpen = false
                scope.launch(Dispatchers.IO) {
                    runCatching { api().post(id) }.onSuccess { post ->
                        withContext(Dispatchers.Main) { commentsPost = post }
                    }
                }
            },
        )
    }
    profileId?.let { id ->
        ProfileDialog(
            profileId = id,
            mine = me?.profile?.id == id,
            canVerify = me?.canVerify == true,
            onClose = { profileId = null; loadMe() },
            onOpenProfile = { profileId = it },
            onImportFile = onImportFile,
        )
    }
    commentsPost?.let { post ->
        CommentsSheet(
            post = post,
            myProfileId = me?.profile?.id,
            onClose = { commentsPost = null; loadFeed(true) },
            onProfile = { profileId = it },
            onImportFile = onImportFile,
        )
    }
    if (searchOpen) {
        SearchPeopleDialog(
            onClose = { searchOpen = false },
            onOpenProfile = { searchOpen = false; profileId = it },
        )
    }
    popupAnnouncement?.let { notice ->
        fun markSeen() {
            val prefs = announcementPrefs(context)
            val seen = prefs.getStringSet("popupSeen", emptySet()).orEmpty().toMutableSet().also { it.add(notice.id) }
            prefs.edit().putStringSet("popupSeen", seen).apply()
            popupAnnouncement = null
        }
        // Themed to match the app (green Am panels, readable ink) instead of
        // the stock Material dialog surface.
        AlertDialog(
            onDismissRequest = { markSeen() },
            icon = {
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(Am.Accent.copy(alpha = 0.16f)),
                    Alignment.Center,
                ) {
                    Icon(Icons.Outlined.Notifications, null, Modifier.size(22.dp), tint = Am.Accent)
                }
            },
            title = {
                Text(
                    stringResource(R.string.social_announcements),
                    color = Am.HomeInk, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column {
                    Text(notice.text, color = Am.HomeInk, fontSize = 14.sp, lineHeight = 20.sp)
                    if (notice.time > 0) {
                        Text(formatWhen(notice.time), color = Am.HomeMid, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            },
            dismissButton = {
                Text(
                    stringResource(R.string.action_close),
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { markSeen() }.padding(horizontal = 12.dp, vertical = 8.dp),
                    color = Am.HomeMid, fontWeight = FontWeight.SemiBold,
                )
            },
            confirmButton = {
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(Am.Accent).clickable {
                        notice.link?.let { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } }
                        markSeen()
                    }.padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.social_open), color = Am.OnAccent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            },
            containerColor = Am.Card,
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 0.dp,
            titleContentColor = Am.HomeInk,
            textContentColor = Am.HomeInk,
            iconContentColor = Am.Accent,
        )
    }
}

@Composable
private fun SocialPill(
    label: String,
    fill: Color,
    ink: Color,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    Box(
        modifier.heightIn(min = 38.dp).clip(RoundedCornerShape(50)).background(fill)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        Alignment.Center,
    ) {
        Text(
            label,
            color = ink, fontSize = 13.sp, lineHeight = 16.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = if (busy) Modifier.alpha(0f) else Modifier,
        )
        if (busy) CircularProgressIndicator(Modifier.size(16.dp), color = ink, strokeWidth = 2.dp)
    }
}

@Composable
private fun SocialTabChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(if (selected) Am.Accent else Am.Card)
            .clickable { onClick() }.padding(horizontal = 14.dp, vertical = 8.dp),
        Alignment.Center,
    ) {
        Text(label, color = if (selected) Am.OnAccent else Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, softWrap = false, maxLines = 1)
    }
}

// ---------------------------------------------------------------- composer

@Composable
private fun rememberLocalPreview(file: File?, video: Boolean): androidx.compose.ui.graphics.ImageBitmap? {
    var state by remember(file) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(file, video) {
        val f = file ?: run { state = null; return@LaunchedEffect }
        state = withContext(Dispatchers.IO) {
            runCatching {
                if (video) {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(f.absolutePath)
                        val frame = retriever.getFrameAtTime(0) ?: retriever.getFrameAtTime(1_000_000)
                        frame?.let { val s = 900f / maxOf(it.width, it.height).coerceAtLeast(1); if (s < 1f) android.graphics.Bitmap.createScaledBitmap(it, (it.width * s).toInt().coerceAtLeast(1), (it.height * s).toInt().coerceAtLeast(1), true) else it }
                    } finally {
                        runCatching { retriever.release() }
                    }
                } else {
                    decodeSampled(f, 1080)
                }
            }.getOrNull()?.asImageBitmap()
        }
    }
    return state
}

@Composable
private fun PostComposerDialog(
    canAnnounce: Boolean,
    onClose: () -> Unit,
    onPublish: (text: String, mediaFile: File?, mediaKind: String?, assetFile: File?, assetKind: String?, category: String, tags: List<String>) -> Unit,
) {
    val context = LocalContext.current
    // TextFieldValue (not String) so markdown helpers can wrap the exact
    // selection and restore the cursor where the user was typing.
    var textField by remember { mutableStateOf(TextFieldValue("")) }
    val text = textField.text
    var tagsText by remember { mutableStateOf("") }
    var mediaFile by remember { mutableStateOf<File?>(null) }
    var mediaKind by remember { mutableStateOf<String?>(null) }
    var assetFile by remember { mutableStateOf<File?>(null) }
    var assetKind by remember { mutableStateOf<String?>(null) }
    var category by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun copyPicked(uri: Uri, prefix: String): File? {
        val resolver = context.contentResolver ?: return null
        val name = runCatching {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "$prefix-file"
        val dir = socialCacheDir(context)
        val dest = File(dir, name.take(80).ifBlank { "$prefix-file" })
        return runCatching {
            resolver.openInputStream(uri)?.use { input -> dest.outputStream().use { input.copyTo(it) } }
            if (dest.length() > 0) dest else null
        }.getOrNull()
    }

    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val picked = copyPicked(uri, "media")
            val mime = context.contentResolver?.getType(uri).orEmpty()
            mediaKind = if (mime.startsWith("video")) "video" else "image"
            mediaFile = picked
        }
    }
    val projectPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            assetKind = "project"
            assetFile = copyPicked(uri, "project")
        }
    }
    val presetPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            assetKind = "preset"
            assetFile = copyPicked(uri, "preset")
        }
    }
    val preview = rememberLocalPreview(mediaFile, mediaKind == "video")
    val tags = tagsText.split(Regex("[\\s,]+")).map { it.trim().removePrefix("#").lowercase() }.filter { it.isNotBlank() }.distinct().take(8)
    val publishEnabled = text.isNotBlank() && !busy

    // Markdown helpers: wrap the selection (or insert a placeholder) and
    // keep the cursor after the insertion, like a real editor toolbar.
    fun wrapSelection(open: String, close: String = open, placeholder: String = "") {
        val value = textField
        val start = value.selection.min
        val end = value.selection.max
        val selected = value.text.substring(start, end).ifBlank { placeholder }
        val inserted = open + selected + close
        val next = value.text.replaceRange(start, end, inserted)
        textField = TextFieldValue(next, TextRange(start + inserted.length))
    }

    fun prefixLine(prefix: String) {
        val value = textField
        val at = value.selection.min
        val lineStart = if (at == 0) 0 else value.text.lastIndexOf('\n', at - 1) + 1
        val next = value.text.replaceRange(lineStart, lineStart, prefix)
        textField = TextFieldValue(next, TextRange(at + prefix.length))
    }

    fun insertTemplate(body: String) {
        val value = textField
        val at = value.selection.min
        val glue = if (at > 0 && !value.text[at - 1].isWhitespace()) "\n\n" else ""
        val next = if (value.text.isBlank()) body else value.text.replaceRange(at, at, glue + body)
        textField = TextFieldValue(next, TextRange(next.length))
    }

    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxSize().background(Am.HomeBg).verticalScroll(rememberScrollState()).padding(20.dp)
                .enterFade(24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("✕", color = Am.HomeInk, fontSize = 18.sp, modifier = Modifier.clickable { onClose() }.padding(8.dp))
                Text(stringResource(R.string.social_new_post), color = Am.HomeInk, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(start = 4.dp))
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(if (publishEnabled) Am.Accent else Am.Card.copy(alpha = 0.55f))
                        .clickable(enabled = publishEnabled) {
                            busy = true
                            onPublish(text.trim(), mediaFile, mediaKind, assetFile, assetKind, category, tags)
                        }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    Alignment.Center,
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(16.dp), color = Am.OnAccent, strokeWidth = 2.dp)
                    else Text(stringResource(R.string.social_post_button), color = Am.OnAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold, softWrap = false, maxLines = 1)
                }
            }
            Spacer(Modifier.height(18.dp))

            // Media zone
            Box(
                Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(18.dp)).background(Am.Card)
                    .border(1.5.dp, Am.HomeLine, RoundedCornerShape(18.dp))
                    .clickable { mediaPicker.launch(arrayOf("image/*", "video/*")) },
                Alignment.Center,
            ) {
                val picked = mediaFile
                if (picked == null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(56.dp).clip(CircleShape).background(Am.Accent.copy(alpha = 0.16f)), Alignment.Center) {
                            Icon(Icons.Filled.Add, null, Modifier.size(28.dp), tint = Am.Accent)
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(stringResource(R.string.social_add_media), color = Am.HomeInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.social_media_limits), color = Am.HomeMid, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp, start = 16.dp, end = 16.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                } else if (preview != null) {
                    Image(preview, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    if (mediaKind == "video") Text("▶", color = Color.White, fontSize = 40.sp)
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(if (mediaKind == "video") HomeIcons.Video else HomeIcons.ImageConvert, null, Modifier.size(36.dp), tint = Am.Accent)
                        Text(picked.name, color = Am.HomeMid, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp, start = 16.dp, end = 16.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (picked != null) {
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(10.dp).size(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f))
                            .clickable { mediaFile = null; mediaKind = null },
                        Alignment.Center,
                    ) { Text("✕", color = Color.White, fontSize = 14.sp) }
                }
            }

            Spacer(Modifier.height(16.dp))
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Am.Card).padding(14.dp)) {
                BasicTextField(
                    value = textField,
                    onValueChange = { textField = it },
                    textStyle = TextStyle(color = Am.HomeInk, fontSize = 16.sp, lineHeight = 22.sp),
                    cursorBrush = SolidColor(Am.Accent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
                    decorationBox = { inner ->
                        if (text.isEmpty()) Text(stringResource(R.string.social_create_post), color = Am.HomeMid, fontSize = 16.sp)
                        inner()
                    },
                )
            }
            // Markdown hints: formatting buttons that wrap the selection,
            // then starter templates for common post kinds.
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Markdown", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                MarkdownTool("B", "Bold", bold = true) { wrapSelection("**", "**", "bold text") }
                MarkdownTool("I", "Italic", italic = true) { wrapSelection("*", "*", "italic text") }
                MarkdownTool("H", "Heading") { prefixLine("## ") }
                MarkdownTool("•", "List item") { prefixLine("- ") }
                MarkdownTool("❝", "Quote") { prefixLine("> ") }
                MarkdownTool("</>", "Inline code") { wrapSelection("`", "`", "code") }
                MarkdownTool("🔗", "Link") { wrapSelection("[", "](https://)", "link text") }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.social_templates), color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                TemplateChip(stringResource(R.string.social_template_review)) {
                    insertTemplate("## Review\n\n**What I liked**\n- \n\n**What could be better**\n- \n\n**Verdict:** \n")
                }
                TemplateChip(stringResource(R.string.social_template_tutorial)) {
                    insertTemplate("## Tutorial\n\n**What you'll make:** \n\n### Steps\n1. \n2. \n\n**Tip:** \n")
                }
                TemplateChip(stringResource(R.string.social_template_showcase)) {
                    insertTemplate("## Showcase\n\n**Made with:** Ruschtt\n\n- Settings: \n- Time spent: \n")
                }
                TemplateChip(stringResource(R.string.social_template_question)) {
                    insertTemplate("## Question\n\n\n\n**What I tried:** \n")
                }
            }

            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Am.Card).padding(horizontal = 14.dp, vertical = 12.dp)) {
                BasicTextField(
                    value = tagsText,
                    onValueChange = { tagsText = it },
                    textStyle = TextStyle(color = Am.HomeInk, fontSize = 14.sp),
                    cursorBrush = SolidColor(Am.Accent),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    decorationBox = { inner ->
                        if (tagsText.isEmpty()) Text(stringResource(R.string.social_tags_hint), color = Am.HomeMid, fontSize = 14.sp)
                        inner()
                    },
                )
            }
            if (tags.isNotEmpty()) {
                Text(tags.joinToString(" ") { "#$it" }, color = Am.Accent, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }

            Spacer(Modifier.height(18.dp))
            Text(stringResource(R.string.social_attach_file).uppercase(), color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AttachTile(
                    icon = HomeIcons.Folder,
                    label = stringResource(R.string.social_category_project),
                    selected = assetKind == "project" && assetFile != null,
                    modifier = Modifier.weight(1f),
                ) { projectPicker.launch(arrayOf("*/*")) }
                AttachTile(
                    icon = Icons.Filled.Star,
                    label = stringResource(R.string.social_category_preset),
                    selected = assetKind == "preset" && assetFile != null,
                    modifier = Modifier.weight(1f),
                ) { presetPicker.launch(arrayOf("application/json", "text/*", "*/*")) }
            }
            assetFile?.let { file ->
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(HomeIcons.Download, null, Modifier.size(15.dp), tint = Am.HomeMid)
                    Spacer(Modifier.width(6.dp))
                    Text(file.name, color = Am.HomeMid, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text("✕", color = Am.HomeMid, fontSize = 13.sp, modifier = Modifier.clickable { assetFile = null; assetKind = null }.padding(6.dp))
                }
            }

            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val options = buildList {
                    add("" to context.getStringSafe(R.string.social_category_text))
                    add("showcase" to context.getStringSafe(R.string.social_category_showcase))
                    if (assetKind == "project") add("project" to context.getStringSafe(R.string.social_category_project))
                    if (assetKind == "preset") add("preset" to context.getStringSafe(R.string.social_category_preset))
                    if (canAnnounce) add("announcement" to context.getStringSafe(R.string.social_create_announcement))
                }
                for ((value, label) in options) {
                    SocialTabChip(label, category == value) { category = value }
                }
            }
            Text(
                stringResource(R.string.social_file_limits),
                color = Am.HomeMid, fontSize = 11.sp, modifier = Modifier.padding(top = 10.dp),
            )
            Spacer(Modifier.height(18.dp))
            Box(
                Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(50))
                    .background(if (publishEnabled) Am.Accent else Am.Card.copy(alpha = 0.55f))
                    .clickable(enabled = publishEnabled) {
                        busy = true
                        onPublish(text.trim(), mediaFile, mediaKind, assetFile, assetKind, category, tags)
                    },
                Alignment.Center,
            ) {
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = Am.OnAccent, strokeWidth = 2.dp)
                else Text(stringResource(R.string.social_post_button), color = Am.OnAccent, fontSize = 16.sp, fontWeight = FontWeight.Bold, softWrap = false, maxLines = 1)
            }
        }
    }
}

@Composable
private fun AttachTile(label: String, selected: Boolean, modifier: Modifier = Modifier, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Column(
        modifier.height(72.dp).clip(RoundedCornerShape(16.dp)).background(Am.Card)
            .then(if (selected) Modifier.border(2.dp, Am.Accent, RoundedCornerShape(16.dp)) else Modifier.border(1.dp, Am.HomeLine, RoundedCornerShape(16.dp)))
            .clickable { onClick() }.padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = if (selected) Am.Accent else Am.HomeMid)
        Text(label, color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 3.dp))
    }
}
/** One markdown formatting button (B, I, H, •, ❝, </>, link). */
@Composable
private fun MarkdownTool(label: String, description: String, bold: Boolean = false, italic: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)).background(Am.HomeBg)
            .clickable { onClick() }.semantics { contentDescription = description },
        Alignment.Center,
    ) {
        Text(
            label, color = Am.HomeInk, fontSize = 13.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold,
            fontStyle = if (italic) androidx.compose.ui.text.font.FontStyle.Italic else androidx.compose.ui.text.font.FontStyle.Normal,
            maxLines = 1,
        )
    }
}

/** Starter-template pill for the post composer. */
@Composable
private fun TemplateChip(label: String, onClick: () -> Unit) {
    Text(
        label,
        Modifier.clip(RoundedCornerShape(50)).background(Am.Card)
            .border(1.dp, Am.HomeLine, RoundedCornerShape(50))
            .clickable { onClick() }.padding(horizontal = 12.dp, vertical = 7.dp),
        color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
    )
}

// ---------------------------------------------------------------- post card

@Composable
private fun PostCard(
    post: SchnittPost,
    mine: Boolean,
    staff: Boolean = false,
    onLike: (Boolean) -> Unit,
    onComments: () -> Unit,
    onProfile: (String) -> Unit,
    onImportFile: (File) -> Unit,
    onDeleted: () -> Unit,
    onOpenPost: () -> Unit,
    onTag: (String) -> Unit = {},
    onPinned: () -> Unit = {},
    onEdited: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var liked by remember(post.id) { mutableStateOf(post.liked) }
    var likeCount by remember(post.id) { mutableIntStateOf(post.likes) }
    var menuOpen by remember { mutableStateOf(false) }
    var reportOpen by remember { mutableStateOf(false) }
    var editOpen by remember { mutableStateOf(false) }
    var videoOpen by remember { mutableStateOf(false) }
    val mediaBitmap = rememberSocialBitmap(post.media, videoThumb = post.media?.kind == "video")

    fun share() {
        val text = buildString {
            append("@").append(post.author?.username ?: post.author?.name ?: "ruschtt")
            append("\n\n").append(post.body)
            post.media?.let { append("\n\n").append(SchnittCommunityApi(SchnittSession.token).mediaUrl(it.id)) }
            post.asset?.let { append("\n\n").append(SchnittCommunityApi(SchnittSession.token).assetUrl(it.id)) }
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(intent, null))
    }

    fun downloadAssetFile() {
        val asset = post.asset ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val dest = File(socialCacheDir(context), "download-${asset.id}-${asset.name.take(60)}")
                dest.parentFile?.mkdirs()
                val max = if (asset.kind == "preset") SchnittServices.PRESET_MAX_BYTES else SchnittServices.PROJECT_MAX_BYTES
                SchnittCommunityApi(SchnittSession.token).downloadAsset(asset.id, dest, max)
                dest
            }.onSuccess { file -> withContext(Dispatchers.Main) { onImportFile(file) } }
                .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
        }
    }

    fun saveMediaToGallery() {
        val media = post.media ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val dir = socialCacheDir(context)
                val file = File(dir, "save-${media.id}")
                if (!file.exists() || file.length() == 0L) {
                    SchnittCommunityApi(SchnittSession.token).downloadMediaToFile(media.id, file)
                }
                val isVideo = media.kind == "video"
                val mime = when {
                    media.kind == "image" && media.name.lowercase().endsWith(".png") -> "image/png"
                    isVideo -> "video/mp4"
                    else -> "image/jpeg"
                }
                val display = media.name.takeIf { it.isNotBlank() } ?: ("ruschtt-" + media.id.take(8) + if (isVideo) ".mp4" else ".jpg")
                val saved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, display)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, if (isVideo) "Movies/Ruschtt" else "Pictures/Ruschtt")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val uri = context.contentResolver?.insert(
                        if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        values,
                    )
                    if (uri != null) {
                        context.contentResolver?.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                        values.clear()
                        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                        context.contentResolver?.update(uri, values, null, null)
                        true
                    } else false
                } else {
                    val base = if (isVideo) android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES)
                    else android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_PICTURES)
                    val targetDir = File(base, "Ruschtt").apply { mkdirs() }
                    file.copyTo(File(targetDir, display), overwrite = true)
                    true
                }
                if (!saved) throw SchnittSocialException("invalid_file")
            }.onSuccess { withContext(Dispatchers.Main) { toast(context, "Saved") } }
                .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
        }
    }

    val heartScale by animateFloatAsState(if (liked) 1.18f else 1f, spring(dampingRatio = 0.45f, stiffness = 500f), label = "heart")
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Am.Card)
            .enterFade(6.dp)
            .clickable { onOpenPost() }
            .padding(14.dp),
    ) {
        if (post.pinned) {
            Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.clip(RoundedCornerShape(50)).background(Am.Accent.copy(alpha = 0.16f)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                    Text(stringResource(R.string.social_pinned), color = Am.Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(post.author, 42.dp) { post.author?.id?.let(onProfile) }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(post.author?.name?.takeIf { it.isNotBlank() } ?: post.author?.username ?: "Ruschtt", color = Am.HomeInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clickable(enabled = post.author != null) { post.author?.id?.let(onProfile) })
                    post.author?.verification?.let { VerificationBadge(it) }
                    post.author?.let { ProfileBadges(it) }
                    if (post.status == "pending") {
                        Box(Modifier.clip(RoundedCornerShape(50)).background(Am.HomeBg).padding(horizontal = 8.dp, vertical = 3.dp)) {
                            Text(stringResource(R.string.social_post_pending), color = Am.HomeMid, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                }
                Text(
                    "@${post.author?.username ?: ""} · ${formatWhen(post.createdAt)}" + if (post.category.isNotBlank()) " · ${post.category}" else "",
                    color = Am.HomeMid, fontSize = 12.sp, maxLines = 1,
                )
            }
            Box {
                Icon(HomeIcons.More, null, Modifier.size(20.dp).clickable { menuOpen = true }.padding(horizontal = 4.dp, vertical = 4.dp), tint = Am.HomeMid)
                androidx.compose.material3.DropdownMenu(menuOpen, { menuOpen = false }, containerColor = Am.Card) {
                  CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Am.HomeInk) {
                    androidx.compose.material3.DropdownMenuItem(text = { Text("Share", color = Am.HomeInk) }, onClick = { menuOpen = false; share() })
                    if (post.media != null) androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.social_save_to_gallery), color = Am.HomeInk) },
                        onClick = { menuOpen = false; saveMediaToGallery() },
                    )
                    if (post.asset != null) androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.social_download), color = Am.HomeInk) },
                        onClick = { menuOpen = false; downloadAssetFile() },
                    )
                    if (staff) androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.social_edit_post), color = Am.HomeInk) },
                        onClick = { menuOpen = false; editOpen = true },
                    )
                    if (staff && post.status == "published") androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(if (post.pinned) R.string.social_unpin else R.string.social_pin), color = Am.HomeInk) },
                        onClick = {
                            menuOpen = false
                            scope.launch(Dispatchers.IO) {
                                runCatching { SchnittCommunityApi(SchnittSession.token).setPostPinned(post.id, !post.pinned) }
                                    .onSuccess { withContext(Dispatchers.Main) { onPinned() } }
                                    .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
                            }
                        },
                    )
                    if (mine) androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.social_delete_post), color = Color(0xFFE5484D)) },
                        onClick = {
                            menuOpen = false
                            scope.launch(Dispatchers.IO) {
                                runCatching { SchnittCommunityApi(SchnittSession.token).deletePost(post.id) }
                                    .onSuccess { withContext(Dispatchers.Main) { onDeleted() } }
                                    .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
                            }
                        },
                    )
                    if (staff && !mine) androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.social_remove_post), color = Color(0xFFE5484D)) },
                        onClick = {
                            menuOpen = false
                            scope.launch(Dispatchers.IO) {
                                runCatching { SchnittCommunityApi(SchnittSession.token).deletePost(post.id) }
                                    .onSuccess { withContext(Dispatchers.Main) { onDeleted() } }
                                    .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
                            }
                        },
                    )
                    if (!mine) androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.social_report), color = Am.HomeInk) },
                        onClick = { menuOpen = false; reportOpen = true },
                    )
                  }
                }
            }
        }
        if (post.body.isNotBlank()) {
            Box(Modifier.padding(top = 10.dp)) {
                SocialMarkdown(post.body, Am.HomeInk, 15)
            }
        }
        if (post.tags.isNotEmpty()) {
            androidx.compose.foundation.layout.FlowRow(
                Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (tag in post.tags) {
                    Text(
                        "#$tag", color = Am.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(Am.HomeBg).clickable { onTag(tag) }.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }
        post.media?.let { media ->
            Box(
                Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(8.dp)).background(Am.HomeBg)
                    .then(if (media.kind == "video") Modifier.clickable { videoOpen = true } else Modifier),
                Alignment.Center,
            ) {
                if (mediaBitmap != null) {
                    Image(mediaBitmap, null, Modifier.fillMaxWidth().height(240.dp), contentScale = ContentScale.Crop)
                    if (media.kind == "video") Icon(Icons.Filled.PlayArrow, null, Modifier.size(52.dp), tint = Color.White)
                } else {
                    Box(Modifier.fillMaxWidth().height(160.dp), Alignment.Center) {
                        if (media.kind == "video") Icon(Icons.Filled.PlayArrow, null, Modifier.size(34.dp), tint = Am.Accent)
                        else CircularProgressIndicator(color = Am.Accent, modifier = Modifier.size(26.dp))
                    }
                }
            }
        }
        post.asset?.let { asset ->
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(8.dp)).background(Am.HomeBg).clickable { downloadAssetFile() }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(HomeIcons.Download, null, Modifier.size(20.dp), tint = Am.Accent)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(asset.name.ifBlank { "file" }, color = Am.HomeInk, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${asset.kind} · ${asset.bytes / 1024} KB", color = Am.HomeMid, fontSize = 12.sp)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                    if (!SchnittSession.signedIn) { toast(context, context.getStringSafe(R.string.social_sign_in_first)); return@clickable }
                    liked = !liked
                    likeCount += if (liked) 1 else -1
                    onLike(!liked)
                }.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, null, Modifier.size(19.dp).graphicsLayer { scaleX = heartScale; scaleY = heartScale }, tint = if (liked) Color(0xFFE5484D) else Am.HomeMid)
                Text("$likeCount", color = if (liked) Color(0xFFE5484D) else Am.HomeMid, fontSize = 14.sp)
            }
            Row(
                Modifier.clip(RoundedCornerShape(8.dp)).clickable { onComments() }.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(M3ChatBubble, null, Modifier.size(18.dp), tint = Am.HomeMid)
                Text("${post.comments}", color = Am.HomeMid, fontSize = 14.sp)
            }
            Row(
                Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(17.dp), tint = Am.HomeMid)
                Text("${post.views}", color = Am.HomeMid, fontSize = 14.sp)
            }
            Row(
                Modifier.clip(RoundedCornerShape(8.dp)).clickable { share() }.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(Icons.Filled.Share, null, Modifier.size(17.dp), tint = Am.HomeMid)
                Text("Share", color = Am.HomeMid, fontSize = 13.sp)
            }
            if (false) Text(
                "💬 " + post.comments,
                color = Am.HomeMid, fontSize = 14.sp,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onComments() }.padding(horizontal = 10.dp, vertical = 8.dp),
            )
            Spacer(Modifier.weight(1f))
        }
    }

    if (reportOpen) {
        ReportDialog(kind = "post", id = post.id) { reportOpen = false }
    }
    if (editOpen) {
        EditPostDialog(post, onClose = { editOpen = false }) { editOpen = false; onEdited() }
    }
    if (videoOpen) {
        post.media?.let { media ->
            VideoDialog(media) { videoOpen = false }
        }
    }
}

@Composable
private fun VideoDialog(media: SchnittAsset, onClose: () -> Unit) {
    val context = LocalContext.current
    var file by remember(media.id) { mutableStateOf<File?>(null) }
    LaunchedEffect(media.id) {
        file = withContext(Dispatchers.IO) {
            runCatching {
                val target = File(socialCacheDir(context), "video-${media.id}.mp4")
                if (!target.exists() || target.length() == 0L) {
                    SchnittCommunityApi(SchnittSession.token).downloadMediaToFile(media.id, target)
                }
                target
            }.getOrNull()
        }
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("✕", color = Color.White, fontSize = 18.sp, modifier = Modifier.clickable { onClose() }.padding(10.dp))
                Text(media.name, color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp))
            }
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                val f = file
                if (f == null) CircularProgressIndicator(color = Am.Accent)
                else AndroidView(
                    factory = { ctx ->
                        android.widget.VideoView(ctx).apply {
                            setVideoURI(Uri.fromFile(f))
                            setOnPreparedListener { start() }
                            setOnCompletionListener { /* keep last frame */ }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@Composable
private fun ReportDialog(kind: String, id: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reasons = listOf("spam", "nudity", "violence", "hate", "harassment", "illegal", "copyright", "other")
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.social_report)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (reason in reasons) {
                    Text(
                        reason.replaceFirstChar { it.uppercaseChar() },
                        color = Am.HomeInk, fontSize = 15.sp,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable {
                            scope.launch(Dispatchers.IO) {
                                runCatching { SchnittCommunityApi(SchnittSession.token).report(kind, id, reason) }
                                    .onSuccess { withContext(Dispatchers.Main) { toast(context, "Reported. Thank you."); onClose() } }
                                    .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
                            }
                        }.padding(10.dp),
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { Text("Cancel", modifier = Modifier.clickable { onClose() }.padding(10.dp), color = Am.HomeMid) },
    )
}

// ---------------------------------------------------------------- comments

@Composable
private fun EditPostDialog(post: SchnittPost, onClose: () -> Unit, onSaved: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember(post.id) { mutableStateOf(post.body) }
    var tagsText by remember(post.id) { mutableStateOf(post.tags.joinToString(" ") { "#" + it }) }
    var busy by remember { mutableStateOf(false) }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Am.HomeBg).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).clickable { onClose() }, Alignment.Center) {
                    Icon(HomeIcons.Close, null, Modifier.size(20.dp), tint = Am.HomeInk)
                }
                Text(stringResource(R.string.social_edit_post), color = Am.HomeInk, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
            }
            Spacer(Modifier.height(14.dp))
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Am.Card).padding(14.dp)) {
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    textStyle = TextStyle(color = Am.HomeInk, fontSize = 16.sp, lineHeight = 22.sp),
                    cursorBrush = SolidColor(Am.Accent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Am.Card).padding(horizontal = 14.dp, vertical = 12.dp)) {
                BasicTextField(
                    value = tagsText,
                    onValueChange = { tagsText = it },
                    textStyle = TextStyle(color = Am.HomeInk, fontSize = 14.sp),
                    cursorBrush = SolidColor(Am.Accent),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    decorationBox = { inner ->
                        if (tagsText.isEmpty()) Text(stringResource(R.string.social_tags_hint), color = Am.HomeMid, fontSize = 14.sp)
                        inner()
                    },
                )
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SocialPill(stringResource(R.string.social_save_changes), Am.Accent, Am.OnAccent, Modifier.weight(1f), busy = busy) {
                    if (busy || text.isBlank()) return@SocialPill
                    busy = true
                    val tags = tagsText.split(Regex("[\\s,]+")).map { it.trim().removePrefix("#").lowercase() }.filter { it.isNotBlank() }.distinct()
                    scope.launch(Dispatchers.IO) {
                        runCatching { SchnittCommunityApi(SchnittSession.token).editPost(post.id, text.trim(), tags) }
                            .onSuccess { withContext(Dispatchers.Main) { onSaved() } }
                            .onFailure { e ->
                                withContext(Dispatchers.Main) {
                                    busy = false
                                    toast(context, socialErrorText(context, e))
                                }
                            }
                    }
                }
                SocialPill("Cancel", Am.Card, Am.HomeInk, Modifier.weight(1f)) { if (!busy) onClose() }
            }
        }
    }
}

@Composable
private fun CommentsSheet(post: SchnittPost, myProfileId: String?, onClose: () -> Unit, onProfile: (String) -> Unit, onImportFile: (File) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val comments = remember { mutableStateListOf<SchnittComment>() }
    var cursor by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    var replyTo by remember { mutableStateOf<SchnittComment?>(null) }
    var loading by remember { mutableStateOf(true) }

    fun load(reset: Boolean) {
        scope.launch(Dispatchers.IO) {
            runCatching { SchnittCommunityApi(SchnittSession.token).comments(post.id, if (reset) null else cursor) }
                .onSuccess { (list, next) ->
                    withContext(Dispatchers.Main) {
                        if (reset) comments.clear()
                        comments.addAll(list)
                        cursor = next
                        loading = false
                    }
                }
                .onFailure { e -> withContext(Dispatchers.Main) { loading = false; toast(context, socialErrorText(context, e)) } }
        }
    }
    LaunchedEffect(post.id) { load(true) }

    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Am.HomeBg)) {
            // Header stays put under the status bar; only the composer below
            // rides the keyboard (imePadding), so the post never slides away.
            Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("✕", color = Am.HomeInk, fontSize = 18.sp, modifier = Modifier.clickable { onClose() }.padding(8.dp))
                    Text(stringResource(R.string.social_comment_hint).removeSuffix("…"), color = Am.HomeInk, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
                }
            }
            if (loading && comments.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), Alignment.Center) { CircularProgressIndicator(color = Am.Accent) }
            } else {
                LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item(key = "original-post") {
                        PostCard(
                            post = post,
                            mine = myProfileId != null && myProfileId == post.author?.id,
                            onLike = { liked ->
                                scope.launch(Dispatchers.IO) {
                                    runCatching { SchnittCommunityApi(SchnittSession.token).likePost(post.id, liked) }
                                        .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
                                }
                            },
                            onComments = {},
                            onProfile = { onClose(); onProfile(it) },
                            onImportFile = onImportFile,
                            onDeleted = { onClose() },
                            onOpenPost = {},
                        )
                    }
                    items(comments, key = { it.id }) { comment ->
                        var menu by remember(comment.id) { mutableStateOf(false) }
                        var liked by remember(comment.id) { mutableStateOf(comment.liked) }
                        var likeCount by remember(comment.id) { mutableIntStateOf(comment.likes) }
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Am.Card).padding(12.dp), verticalAlignment = Alignment.Top) {
                            Avatar(comment.author, 38.dp) { comment.author?.id?.let(onProfile) }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(comment.author?.name?.takeIf { it.isNotBlank() } ?: comment.author?.username ?: "", color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    comment.author?.verification?.let { VerificationBadge(it) }
                                    comment.author?.let { ProfileBadges(it) }
                                    Text("@" + (comment.author?.username ?: "") + " · " + formatWhen(comment.createdAt), color = Am.HomeMid, fontSize = 11.sp)
                                }
                                if (comment.replyName != null) {
                                    Text("Replying to @${comment.replyName}", color = Am.Accent, fontSize = 11.sp)
                                }
                                Box(Modifier.padding(top = 3.dp)) {
                                    SocialMarkdown(comment.body, Am.HomeInk, 14)
                                }
                                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Row(
                                        Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                                            if (!SchnittSession.signedIn) {
                                                toast(context, context.getStringSafe(R.string.social_sign_in_first))
                                            } else {
                                                val was = liked
                                                liked = !was
                                                likeCount += if (liked) 1 else -1
                                                scope.launch(Dispatchers.IO) {
                                                    runCatching { SchnittCommunityApi(SchnittSession.token).likeComment(comment.id, was) }
                                                        .onFailure { e ->
                                                            withContext(Dispatchers.Main) {
                                                                liked = was
                                                                likeCount += if (was) 1 else -1
                                                                toast(context, socialErrorText(context, e))
                                                            }
                                                        }
                                                }
                                            }
                                        }.padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, null,
                                            Modifier.size(16.dp),
                                            tint = if (liked) Color(0xFFE5484D) else Am.HomeMid,
                                        )
                                        Text("$likeCount", color = if (liked) Color(0xFFE5484D) else Am.HomeMid, fontSize = 12.sp)
                                    }
                                    Row(
                                        Modifier.clip(RoundedCornerShape(8.dp)).clickable { replyTo = comment }.padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(M3ChatBubble, null, Modifier.size(14.dp), tint = Am.HomeMid)
                                        Text(stringResource(R.string.social_reply), color = Am.HomeMid, fontSize = 12.sp)
                                    }
                                }
                            }
                            Box {
                                Text("•••", color = Am.HomeMid, fontSize = 15.sp, modifier = Modifier.clickable { menu = true }.padding(6.dp))
                                androidx.compose.material3.DropdownMenu(menu, { menu = false }, containerColor = Am.Card) {
                                  CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Am.HomeInk) {
                                    if (comment.author?.id == myProfileId) {
                                        androidx.compose.material3.DropdownMenuItem(
                                            text = { Text(stringResource(R.string.social_delete_comment), color = Color(0xFFE5484D)) },
                                            onClick = {
                                                menu = false
                                                scope.launch(Dispatchers.IO) {
                                                    runCatching { SchnittCommunityApi(SchnittSession.token).deleteComment(comment.id) }
                                                        .onSuccess { withContext(Dispatchers.Main) { comments.removeAll { it.id == comment.id } } }
                                                        .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
                                                }
                                            },
                                        )
                                    } else {
                                        androidx.compose.material3.DropdownMenuItem(
                                            text = { Text(stringResource(R.string.social_report), color = Am.HomeInk) },
                                            onClick = { menu = false },
                                        )
                                    }
                                  }
                                }
                            }
                        }
                    }
                    if (cursor != null) item(key = "more-comments") {
                        Text("Load more", color = Am.Accent, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().clickable { load(false) }.padding(12.dp))
                    }
                }
            }
          Column(Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
            replyTo?.let { target ->
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Replying to @${target.author?.username ?: ""}", color = Am.Accent, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text("✕", color = Am.HomeMid, fontSize = 14.sp, modifier = Modifier.clickable { replyTo = null }.padding(8.dp))
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(Am.Card).padding(horizontal = 12.dp, vertical = 10.dp)) {
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        textStyle = TextStyle(color = Am.HomeInk, fontSize = 14.sp),
                        cursorBrush = SolidColor(Am.Accent),
                        modifier = Modifier.fillMaxWidth(),
                        decorationBox = { inner ->
                            if (text.isEmpty()) Text(stringResource(R.string.social_comment_hint), color = Am.HomeMid, fontSize = 14.sp)
                            inner()
                        },
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(Am.Accent).clickable(enabled = text.isNotBlank()) {
                        val saved = text.trim()
                        val target = replyTo
                        text = ""
                        scope.launch(Dispatchers.IO) {
                            runCatching { SchnittCommunityApi(SchnittSession.token).addComment(post.id, saved, target?.id) }
                                .onSuccess { withContext(Dispatchers.Main) { replyTo = null; load(true) } }
                                .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
                        }
                    }.padding(horizontal = 16.dp, vertical = 12.dp),
                    Alignment.Center,
                ) { Text(stringResource(R.string.social_post_button), color = Am.OnAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
            }
          }
        }
    }
}

// ---------------------------------------------------------------- profile

@Composable
private fun ProfileDialog(
    profileId: String,
    mine: Boolean,
    canVerify: Boolean,
    onClose: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onImportFile: (File) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var profile by remember(profileId) { mutableStateOf<SchnittProfile?>(null) }
    val posts = remember { mutableStateListOf<SchnittPost>() }
    var listKind by remember { mutableStateOf<String?>(null) }
    var commentsPost by remember { mutableStateOf<SchnittPost?>(null) }
    var editing by remember { mutableStateOf(false) }

    fun load() {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val client = SchnittCommunityApi(SchnittSession.token)
                val p = client.profile(profileId)
                val (feed, _) = client.feed("foryou", "newest", "", profileId, null)
                p to feed
            }.onSuccess { (p, feed) ->
                withContext(Dispatchers.Main) {
                    profile = p
                    posts.clear(); posts.addAll(feed)
                }
            }.onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
        }
    }
    LaunchedEffect(profileId) { load() }

    val current = profile
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Am.HomeBg).verticalScroll(rememberScrollState()).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("✕", color = Am.HomeInk, fontSize = 18.sp, modifier = Modifier.clickable { onClose() }.padding(8.dp))
                Text(current?.username?.let { "@$it" } ?: "", color = Am.HomeInk, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
            if (current == null) {
                Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) { CircularProgressIndicator(color = Am.Accent) }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Avatar(current, 72.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(current.name.takeIf { it.isNotBlank() } ?: current.username, color = Am.HomeInk, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            VerificationBadge(current.verification)
                            ProfileBadges(current)
                        }
                        Text("@" + current.username, color = Am.HomeMid, fontSize = 14.sp)
                    }
                }
                if (current.bio.isNotBlank()) {
                    Text(current.bio, color = Am.HomeInk, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
                }
                Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    StatItem(current.posts, stringResource(R.string.social_posts_count)) { }
                    StatItem(current.followers, stringResource(R.string.social_followers)) { listKind = "followers" }
                    StatItem(current.following, stringResource(R.string.social_following_count)) { listKind = "following" }
                }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (mine) {
                        SocialPill(stringResource(R.string.social_edit_profile), Am.Accent, Am.OnAccent, Modifier.weight(1f, fill = false)) { editing = !editing }
                    } else {
                        SocialPill(
                            stringResource(if (current.followed) R.string.social_tab_following else R.string.social_follow),
                            if (current.followed) Am.Card else Am.Accent,
                            if (current.followed) Am.HomeInk else Am.OnAccent,
                            Modifier.weight(1f, fill = false),
                        ) {
                            scope.launch(Dispatchers.IO) {
                                runCatching { SchnittCommunityApi(SchnittSession.token).follow(current.id, current.followed) }
                                    .onSuccess { updated -> withContext(Dispatchers.Main) { profile = updated } }
                                    .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
                            }
                        }
                        Text(
                            stringResource(if (current.blocked) R.string.social_unblock else R.string.social_block),
                            color = Am.HomeMid, fontSize = 13.sp,
                            modifier = Modifier.clickable {
                                scope.launch(Dispatchers.IO) {
                                    runCatching { SchnittCommunityApi(SchnittSession.token).block(current.id, current.blocked) }
                                        .onSuccess { withContext(Dispatchers.Main) { load() } }
                                        .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
                                }
                            }.padding(10.dp),
                        )
                    }
                }
                if (canVerify && !mine) {
                    Text("Verification badge", color = Am.HomeMid, fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp))
                    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (badge in listOf("", "blue", "green", "gold")) {
                            SocialTabChip(badge.ifBlank { "None" }, current.verification == badge) {
                                scope.launch(Dispatchers.IO) {
                                    runCatching { SchnittCommunityApi(SchnittSession.token).setVerification(current.id, badge) }
                                        .onSuccess { withContext(Dispatchers.Main) { load() } }
                                        .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
                                }
                            }
                        }
                    }
                }
                if (editing && mine) {
                    ProfileEditForm(current) {
                        editing = false
                        load()
                    }
                }
                Spacer(Modifier.height(16.dp))
                for (post in posts) {
                    PostCard(
                        post = post,
                        mine = mine,
                        staff = canVerify,
                        onLike = { liked ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { SchnittCommunityApi(SchnittSession.token).likePost(post.id, liked) }
                            }
                        },
                        onComments = { commentsPost = post },
                        onProfile = onOpenProfile,
                        onImportFile = onImportFile,
                        onDeleted = { posts.removeAll { it.id == post.id } },
                        onPinned = { load() },
                        onEdited = { load() },
                        onOpenPost = { commentsPost = post },
                    )
                    Spacer(Modifier.height(12.dp))
                }
                if (posts.isEmpty()) {
                    Text(stringResource(R.string.social_empty_feed), color = Am.HomeMid, fontSize = 14.sp, modifier = Modifier.padding(24.dp))
                }
            }
        }
    }
    listKind?.let { kind ->
        ProfileListDialog(current?.id ?: profileId, kind, onClose = { listKind = null }) { listKind = null; onOpenProfile(it) }
    }
    commentsPost?.let { post ->
        CommentsSheet(post, if (mine) profileId else null, onClose = { commentsPost = null; load() }, onProfile = onOpenProfile, onImportFile = onImportFile)
    }
}

@Composable
private fun StatItem(count: Int, label: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { onClick() }.padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text("$count", color = Am.HomeInk, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Am.HomeMid, fontSize = 12.sp)
    }
}

@Composable
private fun ProfileListDialog(profileId: String, kind: String, onClose: () -> Unit, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val people = remember { mutableStateListOf<SchnittProfile>() }
    var cursor by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    fun loadMore() {
        scope.launch(Dispatchers.IO) {
            runCatching { SchnittCommunityApi(SchnittSession.token).profileList(profileId, kind, cursor) }
                .onSuccess { (list, next) ->
                    withContext(Dispatchers.Main) {
                        people.addAll(list); cursor = next; loading = false
                    }
                }
                .onFailure { e ->
                    withContext(Dispatchers.Main) {
                        loading = false
                        toast(context, socialErrorText(context, e))
                    }
                }
        }
    }
    LaunchedEffect(profileId, kind) { loadMore() }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Am.HomeBg).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).clickable { onClose() }, Alignment.Center) {
                    Icon(HomeIcons.Close, null, Modifier.size(20.dp), tint = Am.HomeInk)
                }
                Text(
                    stringResource(if (kind == "followers") R.string.social_followers else R.string.social_following_count),
                    color = Am.HomeInk, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            if (loading && people.isEmpty()) {
                Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(color = Am.Accent) }
            } else {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(people, key = { it.id }) { person ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Am.Card)
                                .clickable { onOpen(person.id) }.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(person, 44.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(person.name.takeIf { it.isNotBlank() } ?: person.username, color = Am.HomeInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    VerificationBadge(person.verification)
                                    ProfileBadges(person)
                                }
                                Text("@" + person.username, color = Am.HomeMid, fontSize = 13.sp, maxLines = 1)
                            }
                            SocialPill(
                                stringResource(if (person.followed) R.string.social_tab_following else R.string.social_follow),
                                if (person.followed) Am.HomeBg else Am.Accent,
                                if (person.followed) Am.HomeInk else Am.OnAccent,
                            ) {
                                scope.launch(Dispatchers.IO) {
                                    runCatching { SchnittCommunityApi(SchnittSession.token).follow(person.id, person.followed) }
                                        .onSuccess { updated ->
                                            withContext(Dispatchers.Main) {
                                                val at = people.indexOfFirst { it.id == person.id }
                                                if (at >= 0) people[at] = updated
                                            }
                                        }
                                        .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
                                }
                            }
                        }
                    }
                    if (cursor != null) item(key = "more-people") {
                        Text("Load more", color = Am.Accent, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().clickable { loadMore() }.padding(12.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileEditForm(current: SchnittProfile, onSaved: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var username by remember(current.id) { mutableStateOf(current.username) }
    var name by remember(current.id) { mutableStateOf(current.name) }
    var bio by remember(current.id) { mutableStateOf(current.bio) }
    var avatarFile by remember { mutableStateOf<File?>(null) }
    var busy by remember { mutableStateOf(false) }
    val avatarBitmap = produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, avatarFile) {
        val f = avatarFile
        value = if (f == null) null else withContext(Dispatchers.IO) { runCatching { decodeSampled(f, 384) }.getOrNull()?.asImageBitmap() }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val dest = File(socialCacheDir(context), "avatar-pick.jpg")
                    context.contentResolver?.openInputStream(uri)?.use { input -> dest.outputStream().use { input.copyTo(it) } }
                    dest
                }.onSuccess { avatarFile = it }
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(14.dp)).background(Am.Card).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (avatarBitmap.value != null) {
                Image(avatarBitmap.value!!, null, Modifier.size(56.dp).clip(CircleShape), contentScale = ContentScale.Crop)
            } else {
                Avatar(current, 56.dp)
            }
            Spacer(Modifier.width(12.dp))
            SocialPill("Avatar", Am.HomeBg, Am.HomeInk) { picker.launch(arrayOf("image/*")) }
        }
        SocialField(stringResource(R.string.social_username), username) { username = it }
        Text(stringResource(R.string.social_username_hint), color = Am.HomeMid, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
        SocialField(stringResource(R.string.social_display_name), name) { name = it }
        SocialField(stringResource(R.string.social_bio), bio) { bio = it }
        Spacer(Modifier.height(12.dp))
        SocialPill(stringResource(R.string.social_save_button), Am.Accent, Am.OnAccent, Modifier.fillMaxWidth(), busy = busy) {
            if (busy) return@SocialPill
            busy = true
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val client = SchnittCommunityApi(SchnittSession.token)
                    var avatarId: String? = current.avatar?.id
                    avatarFile?.let { file ->
                        val small = File(socialCacheDir(context), "avatar-small.jpg")
                        val bmp = decodeSampled(file, 384)
                        if (bmp != null) {
                            small.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
                            avatarId = client.uploadAsset(small, "avatar").id
                        } else {
                            // Formats BitmapFactory can't decode here (some HEIC/WebP):
                            // upload the picked file as-is; the server enforces 512 KB.
                            avatarId = client.uploadAsset(file, "avatar").id
                        }
                    }
                    client.saveProfile(username.trim().lowercase(), name.trim(), bio.trim(), avatarId)
                }.onSuccess {
                    withContext(Dispatchers.Main) { busy = false; toast(context, "Saved"); onSaved() }
                }.onFailure { e ->
                    withContext(Dispatchers.Main) { busy = false; toast(context, socialErrorText(context, e)) }
                }
            }
        }
    }
}

@Composable
private fun SocialField(label: String, value: String, password: Boolean = false, onChange: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Text(label, color = Am.HomeMid, fontSize = 12.sp)
        Spacer(Modifier.height(4.dp))
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Am.HomeBg).padding(horizontal = 12.dp, vertical = 12.dp)) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                textStyle = TextStyle(color = Am.HomeInk, fontSize = 15.sp),
                cursorBrush = SolidColor(Am.Accent),
                visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        }
    }
}

// ---------------------------------------------------------------- notifications + search

@Composable
private fun NotificationsDialog(onClose: () -> Unit, onOpenPost: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val notices = remember { mutableStateListOf<SchnittNotice>() }
    var cursor by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    fun load(reset: Boolean) {
        scope.launch(Dispatchers.IO) {
            runCatching { SchnittCommunityApi(SchnittSession.token).notifications(if (reset) null else cursor) }
                .onSuccess { (list, next, _) ->
                    withContext(Dispatchers.Main) {
                        if (reset) notices.clear()
                        notices.addAll(list)
                        cursor = next
                        loading = false
                        val through = list.maxOfOrNull { it.createdAt } ?: 0L
                        if (through > 0 && reset) {
                            scope.launch(Dispatchers.IO) { runCatching { SchnittCommunityApi(SchnittSession.token).markNotificationsRead(through) } }
                        }
                    }
                }
                .onFailure { e -> withContext(Dispatchers.Main) { loading = false; toast(context, socialErrorText(context, e)) } }
        }
    }
    LaunchedEffect(Unit) { load(true) }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Am.HomeBg).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("✕", color = Am.HomeInk, fontSize = 18.sp, modifier = Modifier.clickable { onClose() }.padding(8.dp))
                Text(stringResource(R.string.social_activity), color = Am.HomeInk, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
            if (loading && notices.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), Alignment.Center) { CircularProgressIndicator(color = Am.Accent) }
            } else {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(notices, key = { it.id }) { notice ->
                        val label = when (notice.kind) {
                            "reply" -> stringResource(R.string.social_someone_replied, notice.name)
                            "announcement" -> stringResource(R.string.social_announcement_from)
                            "post_approved" -> stringResource(R.string.social_post_approved)
                            else -> stringResource(R.string.social_someone_commented, notice.name)
                        }
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(if (notice.unread) Am.Card else Color.Transparent)
                                .clickable { onOpenPost(notice.postId) }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (notice.unread) Box(Modifier.size(9.dp).clip(CircleShape).background(Color(0xFFE5484D)))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(label, color = Am.HomeInk, fontSize = 14.sp)
                                Text(formatWhen(notice.createdAt), color = Am.HomeMid, fontSize = 12.sp)
                            }
                        }
                    }
                    if (cursor != null) item(key = "more-notices") {
                        Text("Load more", color = Am.Accent, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().clickable { load(false) }.padding(12.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchPeopleDialog(onClose: () -> Unit, onOpenProfile: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    val results = remember { mutableStateListOf<SchnittProfile>() }
    var searched by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        if (!SchnittSession.signedIn || query.trim().length < 2) { results.clear(); searched = false; return@LaunchedEffect }
        kotlinx.coroutines.delay(350)
        // The API is a blocking HTTP client: it MUST run off the main
        // thread or Android throws NetworkOnMainThreadException and the
        // search silently never returns anything.
        val outcome = withContext(Dispatchers.IO) {
            runCatching { SchnittCommunityApi(SchnittSession.token).searchProfiles(query) }
        }
        outcome
            .onSuccess { list -> results.clear(); results.addAll(list); searched = true }
            .onFailure { e -> toast(context, socialErrorText(context, e)) }
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Am.HomeBg).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("✕", color = Am.HomeInk, fontSize = 18.sp, modifier = Modifier.clickable { onClose() }.padding(8.dp))
                Box(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(Am.Card).padding(horizontal = 12.dp, vertical = 10.dp)) {
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        textStyle = TextStyle(color = Am.HomeInk, fontSize = 15.sp),
                        cursorBrush = SolidColor(Am.Accent),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        decorationBox = { inner ->
                            if (query.isEmpty()) Text(stringResource(R.string.social_search_people), color = Am.HomeMid, fontSize = 15.sp)
                            inner()
                        },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            if (!SchnittSession.signedIn) {
                Text(
                    stringResource(R.string.social_search_signin),
                    color = Am.HomeMid, fontSize = 14.sp, lineHeight = 19.sp,
                    modifier = Modifier.padding(16.dp),
                )
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(results, key = { it.id }) { person ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Am.Card).clickable { onOpenProfile(person.id) }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(person, 44.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(person.name.takeIf { it.isNotBlank() } ?: person.username, color = Am.HomeInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                VerificationBadge(person.verification)
                                ProfileBadges(person)
                            }
                            Text("@" + person.username, color = Am.HomeMid, fontSize = 13.sp)
                        }
                    }
                }
                if (searched && results.isEmpty()) item(key = "none") {
                    Text(stringResource(R.string.social_empty_feed), color = Am.HomeMid, fontSize = 14.sp, modifier = Modifier.padding(16.dp))
                }
            }
        }
    }
}

// ---------------------------------------------------------------- account

@Composable
private fun AccountDialog(me: SchnittMe?, onClose: () -> Unit, onOpenProfile: (String) -> Unit, onSignedOut: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var signupMode by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf(SchnittSession.email) }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var resetOpen by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }

    fun finishAuth(token: String, mail: String) {
        SchnittSession.save(context, token, mail)
        busy = false
        onClose()
    }

    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxSize().background(Am.HomeBg).verticalScroll(rememberScrollState()).padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("✕", color = Am.HomeInk, fontSize = 18.sp, modifier = Modifier.clickable { onClose() }.padding(8.dp))
                Text(stringResource(R.string.social_account), color = Am.HomeInk, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            }
            if (!SchnittSession.signedIn) {
                Text(
                    stringResource(if (signupMode) R.string.social_create_account else R.string.social_welcome_back),
                    color = Am.HomeInk, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp),
                )
                if (SchnittServices.GOOGLE_WEB_CLIENT_ID.isNotBlank()) {
                    Spacer(Modifier.height(14.dp))
                    SocialPill(stringResource(R.string.social_continue_google), Am.Card, Am.HomeInk, Modifier.fillMaxWidth()) {
                        if (busy) return@SocialPill
                        val activity = context as? Activity
                        if (activity == null) { toast(context, context.getStringSafe(R.string.social_google_setup)); return@SocialPill }
                        busy = true
                        scope.launch {
                            val (idToken, detail) = googleIdToken(activity)
                            if (idToken.isNullOrBlank()) {
                                busy = false
                                error = detail?.takeIf { it.isNotBlank() } ?: "Google sign-in was cancelled."
                                return@launch
                            }
                            runCatching { withContext(Dispatchers.IO) { SchnittAuthApi.firebase(idToken) } }
                                .onSuccess { (token, mail) -> finishAuth(token, mail.ifBlank { email }) }
                                .onFailure { e -> busy = false; error = socialErrorText(context, e) }
                        }
                    }
                }
                SocialField(stringResource(R.string.social_email), email) { email = it }
                SocialField(stringResource(R.string.social_password), password, password = true) { password = it }
                if (error.isNotBlank()) Text(error, color = Color(0xFFE5484D), fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
                Spacer(Modifier.height(16.dp))
                SocialPill(stringResource(if (signupMode) R.string.social_sign_up else R.string.social_sign_in), Am.Accent, Am.OnAccent, Modifier.fillMaxWidth(), busy = busy) {
                    if (busy) return@SocialPill
                    busy = true
                    error = ""
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            if (signupMode) SchnittAuthApi.signup(email, password) else SchnittAuthApi.login(email, password)
                        }.onSuccess { (token, mail) -> withContext(Dispatchers.Main) { finishAuth(token, mail) } }
                            .onFailure { e -> withContext(Dispatchers.Main) { busy = false; error = socialErrorText(context, e) } }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        stringResource(if (signupMode) R.string.social_sign_in else R.string.social_sign_up),
                        color = Am.Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { signupMode = !signupMode; error = "" }.padding(8.dp),
                    )
                    Text(
                        stringResource(R.string.social_forgot_password),
                        color = Am.HomeMid, fontSize = 14.sp,
                        modifier = Modifier.clickable { resetOpen = !resetOpen }.padding(8.dp),
                    )
                }
                if (resetOpen) {
                    PasswordResetForm(email) { email = it }
                }
            } else {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(me?.profile, 56.dp) { me?.profile?.id?.let(onOpenProfile) }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(stringResource(R.string.social_signed_in_as, SchnittSession.email), color = Am.HomeInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        me?.profile?.let { p ->
                            Text("@" + p.username, color = Am.HomeMid, fontSize = 13.sp)
                        } ?: Text(stringResource(R.string.social_profile_required), color = Color(0xFFE8A13A), fontSize = 13.sp)
                    }
                }
                me?.profile?.let { p ->
                    ProfileEditForm(p) { onClose() }
                } ?: run {
                    var username by remember { mutableStateOf("") }
                    var name by remember { mutableStateOf("") }
                    SocialField(stringResource(R.string.social_username), username) { username = it }
                    Text(stringResource(R.string.social_username_hint), color = Am.HomeMid, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                    SocialField(stringResource(R.string.social_display_name), name) { name = it }
                    Spacer(Modifier.height(12.dp))
                    SocialPill(stringResource(R.string.social_edit_profile), Am.Accent, Am.OnAccent, Modifier.fillMaxWidth(), busy = busy) {
                        if (busy) return@SocialPill
                        busy = true
                        scope.launch(Dispatchers.IO) {
                            runCatching { SchnittCommunityApi(SchnittSession.token).saveProfile(username.trim().lowercase(), name.trim(), "", null) }
                                .onSuccess { withContext(Dispatchers.Main) { busy = false; onClose() } }
                                .onFailure { e -> withContext(Dispatchers.Main) { busy = false; toast(context, socialErrorText(context, e)) } }
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
                SocialPill(stringResource(R.string.social_sign_out), Am.Card, Am.HomeInk, Modifier.fillMaxWidth()) {
                    scope.launch(Dispatchers.IO) { SchnittAuthApi.logout(SchnittSession.token) }
                    SchnittSession.clear(context)
                    onSignedOut()
                    onClose()
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.social_delete_account),
                    color = Color(0xFFE5484D), fontSize = 14.sp,
                    modifier = Modifier.clickable { showDelete = true }.padding(10.dp),
                )
            }
        }
    }
    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text(stringResource(R.string.social_delete_account)) },
            text = { Text(stringResource(R.string.social_delete_account_body)) },
            confirmButton = {
                Text("Delete", color = Color(0xFFE5484D), fontWeight = FontWeight.Bold, modifier = Modifier.clickable {
                    showDelete = false
                    scope.launch(Dispatchers.IO) {
                        runCatching { SchnittAuthApi.deleteAccount(SchnittSession.token) }
                            .onSuccess { withContext(Dispatchers.Main) { SchnittSession.clear(context); onSignedOut(); onClose() } }
                            .onFailure { e -> withContext(Dispatchers.Main) { toast(context, socialErrorText(context, e)) } }
                    }
                }.padding(10.dp))
            },
            dismissButton = { Text("Cancel", modifier = Modifier.clickable { showDelete = false }.padding(10.dp), color = Am.HomeMid) },
        )
    }
}

@Composable
private fun PasswordResetForm(emailState: String, onEmail: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var email by remember(emailState) { mutableStateOf(emailState) }
    var code by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        SocialField(stringResource(R.string.social_email), email) { email = it; onEmail(it) }
        Spacer(Modifier.height(8.dp))
        SocialPill("Send reset code", Am.Card, Am.HomeInk, Modifier.fillMaxWidth()) {
            scope.launch(Dispatchers.IO) {
                runCatching { SchnittAuthApi.requestPasswordReset(email) }
                    .onSuccess { sent ->
                        withContext(Dispatchers.Main) {
                            note = if (sent) "Code sent. Check your email." else "Reset emails aren't available on the server right now."
                        }
                    }
                    .onFailure { e -> withContext(Dispatchers.Main) { note = socialErrorText(context, e) } }
            }
        }
        SocialField(stringResource(R.string.social_reset_code), code) { code = it }
        SocialField(stringResource(R.string.social_new_password), newPassword, password = true) { newPassword = it }
        if (note.isNotBlank()) Text(note, color = Am.HomeMid, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(10.dp))
        SocialPill(stringResource(R.string.social_new_password), Am.Accent, Am.OnAccent, Modifier.fillMaxWidth()) {
            scope.launch(Dispatchers.IO) {
                runCatching { SchnittAuthApi.confirmPasswordReset(email, code.trim(), newPassword) }
                    .onSuccess { withContext(Dispatchers.Main) { toast(context, "Password changed. Sign in again."); note = "Password changed — sign in with your new password." } }
                    .onFailure { e -> withContext(Dispatchers.Main) { note = socialErrorText(context, e) } }
            }
        }
    }
}


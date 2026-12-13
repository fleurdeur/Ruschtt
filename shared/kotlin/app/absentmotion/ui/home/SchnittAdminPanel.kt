package app.absentmotion.ui.home

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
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
import app.absentmotion.R
import app.absentmotion.social.SchnittAdminSummary
import app.absentmotion.social.SchnittCommunityApi
import app.absentmotion.social.SchnittPendingPreset
import app.absentmotion.social.SchnittPost
import app.absentmotion.social.SchnittProfile
import app.absentmotion.social.SchnittReport
import app.absentmotion.social.SchnittSession
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Motion
import app.absentmotion.ui.theme.enterFade
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Staff-only community control room: overview counts, announcement
 * broadcasts, preset moderation and the report queue. Authorisation is
 * enforced on the server for the signed-in staff account; nothing about
 * it is exposed in release notes.
 */
@Composable
internal fun SchnittAdminPanel(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    var summary by remember { mutableStateOf(SchnittAdminSummary()) }
    val reports = remember { mutableStateListOf<SchnittReport>() }
    val pending = remember { mutableStateListOf<SchnittPendingPreset>() }
    val pendingPosts = remember { mutableStateListOf<SchnittPost>() }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf("") }

    fun api() = SchnittCommunityApi(SchnittSession.token)
    fun load() {
        loading = true
        scope.launch(Dispatchers.IO) {
            runCatching {
                val (rep, sum) = api().adminOverview()
                val pend = runCatching { api().pendingPresets() }.getOrDefault(emptyList())
                val postsPend = runCatching { api().pendingPosts() }.getOrDefault(emptyList())
                Triple(rep, sum, pend) to postsPend
            }.onSuccess { (triple, postsPend) ->
                val (rep, sum, pend) = triple
                withContext(Dispatchers.Main) {
                    summary = sum
                    reports.clear(); reports.addAll(rep)
                    pending.clear(); pending.addAll(pend)
                    pendingPosts.clear(); pendingPosts.addAll(postsPend)
                    loading = false
                }
            }.onFailure { e ->
                withContext(Dispatchers.Main) {
                    loading = false
                    loadError = socialErrorText(context, e)
                }
            }
        }
    }
    LaunchedEffect(Unit) { load() }

    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Am.HomeBg)) {
            // Gradient header
            Box(
                Modifier.fillMaxWidth().background(Brush.horizontalGradient(listOf(Color(0xFF0B3D2E), Color(0xFF116149), Am.Accent)))
                    .padding(horizontal = 20.dp, vertical = 18.dp),
            ) {
                Column(Modifier.enterFade(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.2f)).padding(horizontal = 10.dp, vertical = 4.dp)) {
                            Text("STAFF", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(SchnittSession.email, color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (loading) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        } else {
                            Box(Modifier.size(34.dp).clickable { load() }, Alignment.Center) {
                                Icon(Icons.Filled.Refresh, null, Modifier.size(20.dp), tint = Color.White)
                            }
                            Spacer(Modifier.width(4.dp))
                        }
                        Box(Modifier.size(34.dp).clickable { onClose() }, Alignment.Center) {
                            Icon(Icons.Filled.Close, null, Modifier.size(20.dp), tint = Color.White)
                        }
                    }
                    Text(stringResource(R.string.admin_title), color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
                    Text(stringResource(R.string.admin_subtitle), color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
                }
            }
            // Tabs
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val labels = listOf(R.string.admin_overview, R.string.admin_announcements, R.string.admin_presets, R.string.admin_posts_tab, R.string.admin_badges_tab, R.string.admin_reports)
                val counts = listOf(0, 0, pending.size, pendingPosts.size, 0, reports.size)
                labels.forEachIndexed { index, res ->
                    val selected = tab == index
                    val bg by animateColorAsState(if (selected) Am.Accent else Am.Card, tween(220, easing = Motion.EaseOut), label = "adminTab")
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(bg)
                            .clickable { tab = index }.padding(horizontal = 14.dp, vertical = 9.dp),
                        Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(res), color = if (selected) Am.OnAccent else Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            if (counts[index] > 0) {
                                Spacer(Modifier.width(6.dp))
                                Box(
                                    Modifier.size(18.dp).clip(CircleShape).background(Color(0xFFE5484D)),
                                    Alignment.Center,
                                ) {
                                    Text("${counts[index]}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
            if (loading) {
                Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(color = Am.Accent) }
            } else if (loadError.isNotBlank()) {
                Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(loadError, color = Am.HomeMid, fontSize = 14.sp)
                        Spacer(Modifier.height(12.dp))
                        Text("Retry", color = Am.Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { loadError = ""; load() }.padding(10.dp))
                    }
                }
            } else {
                AnimatedContent(
                    tab,
                    transitionSpec = {
                        val forward = targetState > initialState
                        (slideInHorizontally(tween(300, easing = Motion.EaseOut)) { if (forward) it / 3 else -it / 3 } + fadeIn(tween(180))) togetherWith
                            (slideOutHorizontally(tween(300, easing = Motion.EaseOut)) { if (forward) -it / 3 else it / 3 } + fadeOut(tween(160)))
                    },
                    label = "ruschttAdminTabs",
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp)) {
                        when (page) {
                            0 -> AdminOverview(summary)
                            1 -> AdminAnnounceCard()
                            2 -> AdminPresets(pending, onChanged = { load() })
                            3 -> AdminPosts(pendingPosts, onChanged = { load() })
                            4 -> AdminBadges(onChanged = { load() })
                            else -> AdminReports(reports, onChanged = { load() })
                        }
                        Spacer(Modifier.height(32.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun CountUp(value: Int) {
    val anim = remember(value) { Animatable(0f) }
    LaunchedEffect(value) { anim.animateTo(value.toFloat(), tween(700, easing = Motion.EaseOut)) }
    Text("${anim.value.toInt()}", color = Am.HomeInk, fontSize = 30.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun AdminOverview(summary: SchnittAdminSummary) {
    val cards = listOf(
        Triple(summary.posts, stringResource(R.string.admin_stat_posts), Icons.AutoMirrored.Filled.List),
        Triple(summary.profiles, stringResource(R.string.admin_stat_profiles), Icons.Filled.Person),
        Triple(summary.reports, stringResource(R.string.admin_stat_reports), Icons.Filled.Warning),
        Triple(summary.pendingPresets, stringResource(R.string.admin_stat_pending), Icons.Filled.Refresh),
        Triple(summary.pendingPosts, stringResource(R.string.admin_pending_posts), Icons.Filled.PlayArrow),
    )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        cards.chunked(2).forEachIndexed { rowIndex, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEachIndexed { colIndex, (value, label, glyph) ->
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).background(Am.Card)
                            .border(1.dp, Am.HomeLine.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
                            .padding(16.dp).enterFade(14.dp, delayMs = (rowIndex * 2 + colIndex) * 70),
                    ) {
                        Icon(glyph, null, Modifier.size(22.dp), tint = Am.Accent)
                        Spacer(Modifier.height(8.dp))
                        CountUp(value)
                        Text(label, color = Am.HomeMid, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Text(stringResource(R.string.admin_overview_note), color = Am.HomeMid, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun AdminAnnounceCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var link by remember { mutableStateOf("") }
    var level by remember { mutableStateOf("info") }
    var popup by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Am.Card).padding(16.dp).enterFade(14.dp),
    ) {
        Text(stringResource(R.string.admin_announce_title), color = Am.HomeInk, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Am.HomeBg).padding(12.dp)) {
            BasicTextField(
                value = text,
                onValueChange = { text = it; sent = false },
                textStyle = TextStyle(color = Am.HomeInk, fontSize = 15.sp, lineHeight = 21.sp),
                cursorBrush = SolidColor(Am.Accent),
                modifier = Modifier.fillMaxWidth().heightIn(min = 84.dp),
                decorationBox = { inner ->
                    if (text.isEmpty()) Text(stringResource(R.string.admin_announce_hint), color = Am.HomeMid, fontSize = 15.sp)
                    inner()
                },
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for ((value, res) in listOf("info" to R.string.admin_level_info, "atencao" to R.string.admin_level_attention, "problema" to R.string.admin_level_problem)) {
                val selected = level == value
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(if (selected) Am.Accent else Am.HomeBg)
                        .clickable { level = value }.padding(horizontal = 14.dp, vertical = 8.dp),
                    Alignment.Center,
                ) { Text(stringResource(res), color = if (selected) Am.OnAccent else Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
        Box(Modifier.padding(top = 4.dp)) {
            SwitchRow(stringResource(R.string.admin_popup), popup, enabled = true) { popup = it }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Am.HomeBg).padding(horizontal = 12.dp, vertical = 11.dp)) {
            BasicTextField(
                value = link,
                onValueChange = { link = it },
                textStyle = TextStyle(color = Am.HomeInk, fontSize = 14.sp),
                cursorBrush = SolidColor(Am.Accent),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                decorationBox = { inner ->
                    if (link.isEmpty()) Text(stringResource(R.string.admin_link_hint), color = Am.HomeMid, fontSize = 14.sp)
                    inner()
                },
            )
        }
        Spacer(Modifier.height(14.dp))
        val enabled = text.isNotBlank() && !busy
        Box(
            Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(50))
                .background(if (sent) Color(0xFF2E9E63) else if (enabled) Am.Accent else Am.Card.copy(alpha = 0.55f))
                .clickable(enabled = enabled) {
                    busy = true
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            val item = JSONObject()
                                .put("id", "a${System.currentTimeMillis()}")
                                .put("texto", text.trim())
                                .put("nivel", level)
                                .put("popup", popup)
                                // When the announcement was made: shown in
                                // the banner and popup so readers know its age.
                                .put("time", System.currentTimeMillis())
                            link.trim().takeIf { it.startsWith("http") }?.let { item.put("link", it) }
                            SchnittCommunityApi(SchnittSession.token).publishAviso(listOf(item))
                        }.onSuccess {
                            withContext(Dispatchers.Main) {
                                busy = false; sent = true; text = ""; link = ""
                                Toast.makeText(context, "Announcement sent", Toast.LENGTH_SHORT).show()
                            }
                        }.onFailure { e ->
                            withContext(Dispatchers.Main) {
                                busy = false
                                Toast.makeText(context, socialErrorText(context, e), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                },
            Alignment.Center,
        ) {
            when {
                busy -> CircularProgressIndicator(Modifier.size(18.dp), color = Am.OnAccent, strokeWidth = 2.dp)
                sent -> Text("✓ Sent", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                else -> Text(stringResource(R.string.admin_publish), color = Am.OnAccent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun AdminEmpty(mark: String, tint: Color, text: String) {
    Column(
        Modifier.fillMaxWidth().padding(top = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(56.dp).clip(CircleShape).background(Am.Card).border(1.dp, Am.HomeLine.copy(alpha = 0.5f), CircleShape),
            Alignment.Center,
        ) {
            Text(mark, color = tint, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(12.dp))
        Text(text, color = Am.HomeMid, fontSize = 14.sp)
    }
}

@Composable
private fun AdminPresets(pending: List<SchnittPendingPreset>, onChanged: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    if (pending.isEmpty()) {
        AdminEmpty("✓", Color(0xFF2E9E63), stringResource(R.string.admin_no_pending))
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        pending.forEachIndexed { index, item ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Am.Card).padding(14.dp)
                    .enterFade(12.dp, delayMs = index.coerceAtMost(6) * 50),
            ) {
                Text(item.title.ifBlank { "Preset" }, color = Am.HomeInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${item.author} · ${item.type} · ${item.size / 1024} KB" + if (item.created.isNotBlank()) " · ${item.created.take(10)}" else "",
                    color = Am.HomeMid, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF2E9E63)).clickable {
                            scope.launch(Dispatchers.IO) {
                                runCatching { SchnittCommunityApi(SchnittSession.token).approvePreset(item.id) }
                                    .onSuccess { withContext(Dispatchers.Main) { Toast.makeText(context, "Approved", Toast.LENGTH_SHORT).show(); onChanged() } }
                                    .onFailure { e -> withContext(Dispatchers.Main) { Toast.makeText(context, socialErrorText(context, e), Toast.LENGTH_SHORT).show() } }
                            }
                        }.padding(horizontal = 18.dp, vertical = 9.dp),
                        Alignment.Center,
                    ) { Text(stringResource(R.string.admin_approve), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(Am.HomeBg).border(1.dp, Color(0xFFE5484D).copy(alpha = 0.5f), RoundedCornerShape(50)).clickable {
                            scope.launch(Dispatchers.IO) {
                                runCatching { SchnittCommunityApi(SchnittSession.token).rejectPreset(item.id) }
                                    .onSuccess { withContext(Dispatchers.Main) { Toast.makeText(context, "Rejected", Toast.LENGTH_SHORT).show(); onChanged() } }
                                    .onFailure { e -> withContext(Dispatchers.Main) { Toast.makeText(context, socialErrorText(context, e), Toast.LENGTH_SHORT).show() } }
                            }
                        }.padding(horizontal = 18.dp, vertical = 9.dp),
                        Alignment.Center,
                    ) { Text(stringResource(R.string.admin_reject), color = Color(0xFFE5484D), fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

@Composable
private fun AdminPosts(pending: List<SchnittPost>, onChanged: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    if (pending.isEmpty()) {
        AdminEmpty("✓", Color(0xFF2E9E63), stringResource(R.string.admin_no_pending_posts))
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        pending.forEachIndexed { index, post ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Am.Card).padding(14.dp)
                    .enterFade(12.dp, delayMs = index.coerceAtMost(6) * 50),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        post.author?.name?.takeIf { it.isNotBlank() } ?: post.author?.username ?: "Ruschtt",
                        color = Am.HomeInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(formatWhen(post.createdAt), color = Am.HomeMid, fontSize = 11.sp)
                }
                Text("@${post.author?.username ?: ""}", color = Am.HomeMid, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                if (post.body.isNotBlank()) {
                    Text(post.body, color = Am.HomeInk, fontSize = 14.sp, maxLines = 6, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                }
                val meta = buildString {
                    post.media?.let { append(if (it.kind == "video") "Video" else "Photo") }
                    post.asset?.let { if (isNotEmpty()) append(" · "); append(it.name.ifBlank { "file" }); append(" · "); append("${it.bytes / 1024} KB") }
                    if (post.tags.isNotEmpty()) { if (isNotEmpty()) append(" · "); append(post.tags.joinToString(" ") { "#$it" }) }
                    if (post.category.isNotBlank()) { if (isNotEmpty()) append(" · "); append(post.category) }
                }
                if (meta.isNotBlank()) {
                    Text(meta, color = Am.HomeMid, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF2E9E63)).clickable {
                            scope.launch(Dispatchers.IO) {
                                runCatching { SchnittCommunityApi(SchnittSession.token).approvePost(post.id) }
                                    .onSuccess { withContext(Dispatchers.Main) { Toast.makeText(context, "Approved", Toast.LENGTH_SHORT).show(); onChanged() } }
                                    .onFailure { e -> withContext(Dispatchers.Main) { Toast.makeText(context, socialErrorText(context, e), Toast.LENGTH_SHORT).show() } }
                            }
                        }.padding(horizontal = 18.dp, vertical = 9.dp),
                        Alignment.Center,
                    ) { Text(stringResource(R.string.admin_approve), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(Am.HomeBg).border(1.dp, Color(0xFFE5484D).copy(alpha = 0.5f), RoundedCornerShape(50)).clickable {
                            scope.launch(Dispatchers.IO) {
                                runCatching { SchnittCommunityApi(SchnittSession.token).deletePost(post.id) }
                                    .onSuccess { withContext(Dispatchers.Main) { Toast.makeText(context, "Post removed", Toast.LENGTH_SHORT).show(); onChanged() } }
                                    .onFailure { e -> withContext(Dispatchers.Main) { Toast.makeText(context, socialErrorText(context, e), Toast.LENGTH_SHORT).show() } }
                            }
                        }.padding(horizontal = 18.dp, vertical = 9.dp),
                        Alignment.Center,
                    ) { Text(stringResource(R.string.admin_remove), color = Color(0xFFE5484D), fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

@Composable
private fun AdminBadges(onChanged: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    val results = remember { mutableStateListOf<SchnittProfile>() }
    var searched by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<SchnittProfile?>(null) }
    val chosenKeys = remember { mutableStateListOf<String>() }
    var customId by remember { mutableStateOf<String?>(null) }
    var customFile by remember { mutableStateOf<java.io.File?>(null) }
    val badgeOptions = listOf(
        "donator" to R.string.admin_badge_donator,
        "creator" to R.string.admin_badge_creator,
        "partner" to R.string.admin_badge_partner,
    )
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            runCatching {
                val file = java.io.File(context.cacheDir, "badge-${System.currentTimeMillis()}.png")
                context.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } }
                    ?: throw IllegalStateException("read failed")
                val asset = SchnittCommunityApi(SchnittSession.token).uploadAsset(file, "badge")
                file to asset
            }.onSuccess { (file, asset) ->
                withContext(Dispatchers.Main) {
                    customFile = file
                    customId = asset.id
                    Toast.makeText(context, "Badge uploaded", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { e -> withContext(Dispatchers.Main) { Toast.makeText(context, socialErrorText(context, e), Toast.LENGTH_SHORT).show() } }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(Am.Card).padding(horizontal = 12.dp, vertical = 11.dp),
            ) {
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    textStyle = TextStyle(color = Am.HomeInk, fontSize = 14.sp),
                    cursorBrush = SolidColor(Am.Accent),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    decorationBox = { inner ->
                        if (query.isEmpty()) Text(stringResource(R.string.admin_badges_search_hint), color = Am.HomeMid, fontSize = 14.sp)
                        inner()
                    },
                )
            }
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(Am.Accent).clickable {
                    scope.launch(Dispatchers.IO) {
                        runCatching { SchnittCommunityApi(SchnittSession.token).adminSearchProfiles(query.trim()) }
                            .onSuccess { list ->
                                withContext(Dispatchers.Main) {
                                    results.clear(); results.addAll(list); searched = true
                                }
                            }
                            .onFailure { e -> withContext(Dispatchers.Main) { Toast.makeText(context, socialErrorText(context, e), Toast.LENGTH_SHORT).show() } }
                    }
                }.padding(horizontal = 16.dp, vertical = 10.dp),
                Alignment.Center,
            ) { Text("Search", color = Am.OnAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
        }
        if (searched && results.isEmpty()) {
            Text(stringResource(R.string.admin_badges_none), color = Am.HomeMid, fontSize = 14.sp)
        }
        results.forEach { person ->
            val isSelected = selected?.id == person.id
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (isSelected) Am.Card else Am.Card.copy(alpha = 0.65f))
                    .border(if (isSelected) 1.dp else 0.dp, if (isSelected) Am.Accent else Color.Transparent, RoundedCornerShape(14.dp))
                    .clickable {
                        selected = person
                        chosenKeys.clear(); chosenKeys.addAll(person.badges)
                        customId = person.customBadge?.id
                        customFile = null
                    }.padding(12.dp),
            ) {
                Text(
                    (person.name.takeIf { it.isNotBlank() } ?: person.username) + "  @" + person.username,
                    color = Am.HomeInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val current = buildString {
                    if (person.staff) append("Staff")
                    person.badges.forEach { b -> if (isNotEmpty()) append(" · "); append(b) }
                    if (person.customBadge != null) { if (isNotEmpty()) append(" · "); append("custom") }
                }
                if (current.isNotBlank()) {
                    Text(current, color = Am.HomeMid, fontSize = 12.sp, modifier = Modifier.padding(top = 3.dp))
                }
            }
        }
        selected?.let { person ->
            Text(
                stringResource(R.string.admin_badges_tab) + ": @" + person.username,
                color = Am.HomeInk, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                badgeOptions.forEach { (key, labelRes) ->
                    val on = key in chosenKeys
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(if (on) Am.Accent else Am.Card).clickable {
                            if (on) chosenKeys.remove(key) else chosenKeys.add(key)
                        }.padding(horizontal = 14.dp, vertical = 9.dp),
                        Alignment.Center,
                    ) {
                        Text(
                            stringResource(labelRes), color = if (on) Am.OnAccent else Am.HomeInk,
                            fontSize = 13.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold,
                        )
                    }
                }
            }
            Text(stringResource(R.string.admin_badge_custom), color = Am.HomeMid, fontSize = 12.sp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val previewFile = customFile
                val previewId = customId
                Box(Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(Am.Card), Alignment.Center) {
                    when {
                        previewFile != null -> coil3.compose.AsyncImage(previewFile, null, Modifier.size(32.dp))
                        previewId != null -> coil3.compose.AsyncImage(
                            SchnittCommunityApi(SchnittSession.token).assetUrl(previewId), null, Modifier.size(32.dp),
                        )
                        else -> Text("—", color = Am.HomeMid, fontSize = 14.sp)
                    }
                }
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(Am.Card).clickable { picker.launch("image/png") }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    Alignment.Center,
                ) { Text(stringResource(R.string.admin_badge_pick), color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                if (previewId != null || previewFile != null) {
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(Am.Card).clickable { customId = null; customFile = null }
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                        Alignment.Center,
                    ) { Text(stringResource(R.string.admin_remove), color = Color(0xFFE5484D), fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
            Box(
                Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(50)).background(Am.Accent).clickable {
                    scope.launch(Dispatchers.IO) {
                        runCatching { SchnittCommunityApi(SchnittSession.token).setProfileBadges(person.id, chosenKeys.toList(), customId) }
                            .onSuccess { updated ->
                                withContext(Dispatchers.Main) {
                                    if (updated != null) {
                                        selected = updated
                                        chosenKeys.clear(); chosenKeys.addAll(updated.badges)
                                        customId = updated.customBadge?.id
                                    }
                                    Toast.makeText(context, "Badges saved", Toast.LENGTH_SHORT).show()
                                    onChanged()
                                }
                            }
                            .onFailure { e -> withContext(Dispatchers.Main) { Toast.makeText(context, socialErrorText(context, e), Toast.LENGTH_SHORT).show() } }
                    }
                },
                Alignment.Center,
            ) { Text(stringResource(R.string.admin_badges_save), color = Am.OnAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
        } ?: Text(stringResource(R.string.admin_badges_pick_profile), color = Am.HomeMid, fontSize = 13.sp)
    }
}

@Composable
private fun AdminReports(reports: List<SchnittReport>, onChanged: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hidden = remember { mutableStateListOf<String>() }
    val visible = reports.filter { it.id !in hidden }
    if (visible.isEmpty()) {
        AdminEmpty("✓", Color(0xFF2E9E63), stringResource(R.string.admin_no_reports))
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        visible.forEachIndexed { index, report ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Am.Card).padding(14.dp)
                    .enterFade(12.dp, delayMs = index.coerceAtMost(6) * 50),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFFE5484D)))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        report.reason.replaceFirstChar { it.uppercaseChar() },
                        color = Color(0xFFE5484D), fontSize = 14.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${report.kind} · ${formatWhen(report.createdAt)}",
                        color = Am.HomeMid, fontSize = 12.sp, maxLines = 1, softWrap = false,
                    )
                }
                if (report.details.isNotBlank()) {
                    Text(report.details, color = Am.HomeInk, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                }
                Text("Target ${report.target.take(13)}…", color = Am.HomeMid, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (report.kind == "post" || report.kind == "comment") {
                        Box(
                            Modifier.clip(RoundedCornerShape(50)).background(Color(0xFFE5484D)).clickable {
                                scope.launch(Dispatchers.IO) {
                                    runCatching {
                                        val api = SchnittCommunityApi(SchnittSession.token)
                                        if (report.kind == "post") api.deletePost(report.target) else api.deleteComment(report.target)
                                    }.onSuccess { withContext(Dispatchers.Main) { Toast.makeText(context, "Content removed", Toast.LENGTH_SHORT).show(); onChanged() } }
                                        .onFailure { e -> withContext(Dispatchers.Main) { Toast.makeText(context, socialErrorText(context, e), Toast.LENGTH_SHORT).show() } }
                                }
                            }.padding(horizontal = 16.dp, vertical = 9.dp),
                            Alignment.Center,
                        ) { Text(stringResource(R.string.admin_delete_content), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                    }
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(Am.HomeBg).clickable { hidden.add(report.id) }.padding(horizontal = 16.dp, vertical = 9.dp),
                        Alignment.Center,
                    ) { Text(stringResource(R.string.admin_dismiss), color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

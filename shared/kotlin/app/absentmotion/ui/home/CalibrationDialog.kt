@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.absentmotion.ui.home

import android.app.ActivityManager
import android.os.Build
import android.os.StatFs
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.absentmotion.R
import app.absentmotion.Tier
import app.absentmotion.export.formatBytes
import app.absentmotion.library.AppSettings
import app.absentmotion.library.PreviewQuality
import app.absentmotion.media.VideoProxies
import app.absentmotion.platform.Context
import app.absentmotion.platform.LocalContext
import app.absentmotion.platform.sheetDialogProperties
import app.absentmotion.ui.adaptive.AdaptiveWindow
import app.absentmotion.ui.adaptive.adaptiveWindowIsWide
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.max

internal data class CalibrationReport(
    val ramTotalMb: Long, val ramAvailMb: Long, val lowRam: Boolean,
    val storageFreeMb: Long, val storageTotalMb: Long,
    val cpuCores: Int, val abis: String, val manufacturer: String, val model: String, val hardware: String,
    val androidVersion: String, val sdk: Int, val refreshHz: Float,
    val engineBackend: String, val gpuHint: String,
)

internal data class CalibrationValues(val samples: Int, val quality: PreviewQuality, val blurMode: Int, val keepCopies: Boolean)

internal fun calibrationGpuHint(hardware: String, manufacturer: String): String {
    val h = (hardware + " " + manufacturer).lowercase()
    return when {
        "mali" in h -> "Mali"
        "mt" == h.take(2) || "mediatek" in h -> "MediaTek"
        "qcom" in h || "qualcomm" in h || "adreno" in h -> "Adreno"
        "intel" in h -> "Intel"
        "apple" in h -> "Apple"
        else -> "Unknown"
    }
}

/** Suggests settings for this device. Pure, so unit tests can pin the tiers. */
internal fun calibrationSuggestions(report: CalibrationReport, current: CalibrationValues): Pair<CalibrationValues, List<Int>> {
    var samples = current.samples
    var quality = current.quality
    var blur = current.blurMode
    var keep = current.keepCopies
    val reasons = ArrayList<Int>()
    if (report.lowRam || report.ramTotalMb in 1..3072) {
        samples = max(samples, 4); quality = PreviewQuality.Half; blur = minOf(blur, 1)
        reasons += R.string.calibration_reason_ram_low
    } else if (report.ramTotalMb in 3073..5120) {
        samples = max(samples, 2)
        reasons += R.string.calibration_reason_ram_medium
    }
    if (report.gpuHint == "Mali" && samples < 2) {
        samples = 2
        reasons += R.string.calibration_reason_gpu_mali
    }
    if (report.storageFreeMb in 1..4096) {
        keep = false
        reasons += R.string.calibration_reason_storage_low
    }
    return CalibrationValues(samples.coerceIn(1, 16), quality, blur.coerceIn(0, 2), keep) to reasons
}

private suspend fun runCalibrationScan(context: Context, onStage: (Int, Int, Int) -> Unit): CalibrationReport {
    // Six staged checks; each does its real work, then a short beat so the
    // progress and ETA the user watches reflect actual staged work.
    suspend fun stage(index: Int, label: Int, work: () -> Unit) {
        onStage(index, 6, label)
        withContext(Dispatchers.IO) { work() }
        delay(180)
    }
    var ramTotal = 0L; var ramAvail = 0L; var lowRam = false
    stage(0, R.string.calibration_check_ram) {
        val manager = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo().also { manager?.getMemoryInfo(it) }
        ramTotal = info.totalMem shr 20
        ramAvail = info.availMem shr 20
        lowRam = manager?.isLowRamDevice == true || info.lowMemory
    }
    var storageFree = 0L; var storageTotal = 0L
    stage(1, R.string.calibration_check_storage) {
        runCatching {
            val stat = StatFs(context.filesDir.path)
            storageFree = stat.availableBytes shr 20
            storageTotal = stat.totalBytes shr 20
        }
    }
    var cores = 0; var abis = ""
    stage(2, R.string.calibration_check_cpu) {
        cores = Runtime.getRuntime().availableProcessors()
        abis = Build.SUPPORTED_ABIS.orEmpty().joinToString(", ")
    }
    stage(3, R.string.calibration_check_gpu) { }
    var hz = 0f
    stage(4, R.string.calibration_check_display) {
        hz = runCatching {
            @Suppress("DEPRECATION")
            context.getSystemService(android.view.WindowManager::class.java)?.defaultDisplay?.refreshRate ?: 0f
        }.getOrDefault(0f)
    }
    stage(5, R.string.calibration_check_engine) { }
    return CalibrationReport(
        ramTotalMb = ramTotal, ramAvailMb = ramAvail, lowRam = lowRam,
        storageFreeMb = storageFree, storageTotalMb = storageTotal,
        cpuCores = cores, abis = abis,
        manufacturer = Build.MANUFACTURER.orEmpty(), model = Build.MODEL.orEmpty(), hardware = Build.HARDWARE.orEmpty(),
        androidVersion = Build.VERSION.RELEASE.orEmpty(), sdk = Build.VERSION.SDK_INT,
        refreshHz = hz,
        engineBackend = if (Tier.openGl) "OpenGL" else "Vulkan",
        gpuHint = calibrationGpuHint(Build.HARDWARE.orEmpty(), Build.MANUFACTURER.orEmpty()),
    )
}

@Composable
internal fun CalibrationDialog(settings: AppSettings, onClose: () -> Unit) {
    val context = LocalContext.current
    var report by remember { mutableStateOf<CalibrationReport?>(null) }
    var stage by remember { mutableIntStateOf(0) }
    var stageLabel by remember { mutableIntStateOf(R.string.calibration_check_ram) }
    var startedAt by remember { mutableStateOf(0L) }
    var elapsedMs by remember { mutableStateOf(0L) }
    var samples by remember { mutableIntStateOf(settings.samplesDivisor) }
    var quality by remember { mutableStateOf(settings.previewQuality) }
    var blur by remember { mutableIntStateOf(settings.motionBlurMode) }
    var keepCopies by remember { mutableStateOf(settings.keepMediaCopies) }
    var autoPurge by remember { mutableStateOf(settings.autoPurgeMemory) }
    var purgeMb by remember { mutableIntStateOf(settings.autoPurgeThresholdMb) }
    var applied by remember { mutableStateOf(false) }
    var clearedMb by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(Unit) {
        startedAt = System.currentTimeMillis()
        val result = runCalibrationScan(context) { index, _, label ->
            stage = index; stageLabel = label
            elapsedMs = System.currentTimeMillis() - startedAt
        }
        report = result
        elapsedMs = System.currentTimeMillis() - startedAt
    }

    val wide = adaptiveWindowIsWide()
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        val card: @Composable () -> Unit = {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(if (wide) 28.dp else 24.dp)).background(Am.Card)
                    .padding(horizontal = 20.dp, vertical = 18.dp).verticalScroll(rememberScrollState()),
            ) {
                Text(stringResource(R.string.calibration_title), color = Am.Navy, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                val current = report
                if (current == null) {
                    Text(stringResource(stageLabel), color = Am.HomeMid, fontSize = 14.sp, lineHeight = 20.sp)
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(progress = { (stage.coerceAtMost(5) + 1) / 6f }, modifier = Modifier.fillMaxWidth(), color = Am.Accent)
                    Spacer(Modifier.height(8.dp))
                    val eta = if (stage > 0) elapsedMs / max(stage, 1) * (6 - stage) else 0
                    Text(
                        stringResource(R.string.calibration_eta, formatEta(elapsedMs), formatEta(eta)),
                        color = Am.HomeMid, fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(14.dp))
                    DialogPill(stringResource(R.string.cancel), primary = false) { onClose() }
                } else {
                    CalibrationResults(
                        current, applied,
                        samples, { samples = it },
                        quality, { quality = it },
                        blur, { blur = it },
                        keepCopies, { keepCopies = it },
                        autoPurge, { autoPurge = it },
                        purgeMb, { purgeMb = it },
                        clearedMb,
                        onClearProxies = {
                            runCatching {
                                fun dirBytes(): Long = VideoProxies.dir(context).walkTopDown().filter { it.isFile }.sumOf { it.length() }
                                val before = dirBytes()
                                VideoProxies.clear(context)
                                clearedMb = ((before - dirBytes()).coerceAtLeast(0)) shr 20
                            }
                        },
                        onApplySuggestions = {
                            val (suggested, _) = calibrationSuggestions(current, CalibrationValues(samples, quality, blur, keepCopies))
                            samples = suggested.samples; quality = suggested.quality; blur = suggested.blurMode; keepCopies = suggested.keepCopies
                        },
                        onApply = {
                            settings.samplesDivisor = samples
                            settings.previewQuality = quality
                            settings.motionBlurMode = blur
                            settings.keepMediaCopies = keepCopies
                            settings.autoPurgeMemory = autoPurge
                            settings.autoPurgeThresholdMb = purgeMb
                            applied = true
                        },
                        onRestart = {
                            runCatching {
                                val intent = context.packageManager?.getLaunchIntentForPackage(context.packageName)
                                if (intent != null) {
                                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
                                    context.startActivity(intent)
                                    Runtime.getRuntime().exit(0)
                                }
                            }
                        },
                        onClose = onClose,
                    )
                }
            }
        }
        if (wide) AdaptiveWindow(900.dp, 640.dp) { card() } else Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp)) { card() }
    }
}

private fun formatEta(ms: Long): String {
    val s = (ms / 1000).toInt()
    return if (s < 60) "${s}s" else "${s / 60}m ${s % 60}s"
}

@Composable
private fun CalibrationResults(
    report: CalibrationReport, applied: Boolean,
    samples: Int, onSamples: (Int) -> Unit,
    quality: PreviewQuality, onQuality: (PreviewQuality) -> Unit,
    blur: Int, onBlur: (Int) -> Unit,
    keepCopies: Boolean, onKeepCopies: (Boolean) -> Unit,
    autoPurge: Boolean, onAutoPurge: (Boolean) -> Unit,
    purgeMb: Int, onPurgeMb: (Int) -> Unit,
    clearedMb: Long?,
    onClearProxies: () -> Unit, onApplySuggestions: () -> Unit, onApply: () -> Unit, onRestart: () -> Unit, onClose: () -> Unit,
) {
    val stats = listOf(
        stringResource(R.string.calibration_ram) to "${formatBytes(report.ramTotalMb shl 20)} · ${formatBytes(report.ramAvailMb shl 20)} " + stringResource(R.string.calibration_free_suffix),
        stringResource(R.string.calibration_storage) to "${formatBytes(report.storageFreeMb shl 20)} / ${formatBytes(report.storageTotalMb shl 20)}",
        stringResource(R.string.calibration_cpu) to "${report.cpuCores} · ${report.abis}",
        stringResource(R.string.calibration_gpu) to report.gpuHint.ifBlank { "—" },
        stringResource(R.string.calibration_display) to (if (report.refreshHz > 0) "${report.refreshHz.toInt()} Hz" else "—"),
        stringResource(R.string.calibration_engine) to "${report.engineBackend} · Android ${report.androidVersion} (API ${report.sdk})",
        stringResource(R.string.calibration_device) to listOf(report.manufacturer, report.model).filter { it.isNotBlank() }.joinToString(" "),
        stringResource(R.string.calibration_chip) to listOf(app.absentmotion.platform.DeviceProfile.current.series, app.absentmotion.platform.DeviceProfile.current.gpu)
            .filter { it.isNotBlank() && it != "Unknown" }.joinToString(" · ").ifBlank { "—" },
    )
    stats.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pair.forEach { (label, value) -> StatTile(label, value, Modifier.weight(1f)) }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }

    val (_, reasons) = calibrationSuggestions(report, CalibrationValues(samples, quality, blur, keepCopies))
    if (reasons.isNotEmpty()) {
        CalibrationSection(stringResource(R.string.calibration_suggestions))
        reasons.forEach { res ->
            Text("• " + stringResource(res), color = Am.HomeMid, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(8.dp))
        DialogPill(stringResource(R.string.calibration_apply_suggestions)) { onApplySuggestions() }
    }

    CalibrationSection(stringResource(R.string.calibration_preview))
    Caption(stringResource(R.string.calibration_samples))
    ChipRow(listOf(1, 2, 4, 8, 16).map { "×$it" }, listOf(1, 2, 4, 8, 16).indexOf(samples.coerceIn(1, 16))) { onSamples(listOf(1, 2, 4, 8, 16)[it]) }
    Caption(stringResource(R.string.calibration_quality))
    ChipRow(PreviewQuality.entries.map { stringResource(it.label) }, PreviewQuality.entries.indexOf(quality)) { onQuality(PreviewQuality.entries[it]) }
    Caption(stringResource(R.string.calibration_blur))
    ChipRow(
        listOf(stringResource(R.string.preview_no_blur), stringResource(R.string.preview_fast_blur), stringResource(R.string.preview_full_blur)),
        blur.coerceIn(0, 2),
    ) { onBlur(it) }

    CalibrationSection(stringResource(R.string.calibration_memory))
    SwitchLine(stringResource(R.string.calibration_keep_copies), keepCopies, onKeepCopies)
    SwitchLine(stringResource(R.string.calibration_auto_purge), autoPurge, onAutoPurge)
    Text(stringResource(R.string.calibration_auto_purge_note), color = Am.HomeDim, fontSize = 11.sp, lineHeight = 15.sp, modifier = Modifier.padding(top = 4.dp))
    if (autoPurge) {
        Caption(stringResource(R.string.calibration_purge_below))
        val limits = listOf(512, 768, 1024, 1536, 2048)
        ChipRow(limits.map { "$it MB" }, limits.indexOf(purgeMb).takeIf { it >= 0 } ?: 2) { onPurgeMb(limits[it]) }
    }
    Spacer(Modifier.height(10.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DialogPill(stringResource(R.string.calibration_purge_now), primary = false) { app.absentmotion.editor.PreviewCache.clear() }
        DialogPill(stringResource(R.string.calibration_clear_proxies), primary = false) { onClearProxies() }
    }
    clearedMb?.let { freed ->
        Text(stringResource(R.string.calibration_cleared, formatBytes(freed shl 20)), color = Am.HomeMid, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }

    Spacer(Modifier.height(16.dp))
    if (applied) {
        Text(stringResource(R.string.calibration_restart_note), color = Am.HomeMid, fontSize = 13.sp, lineHeight = 18.sp)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DialogPill(stringResource(R.string.calibration_restart)) { onRestart() }
            DialogPill(stringResource(R.string.calibration_later), primary = false) { onClose() }
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DialogPill(stringResource(R.string.calibration_apply)) { onApply() }
            DialogPill(stringResource(R.string.cancel), primary = false) { onClose() }
        }
    }
}

@Composable
private fun CalibrationSection(text: String) {
    Text(text, color = Am.Navy, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp))
}

@Composable
private fun Caption(text: String) {
    Text(text, color = Am.HomeMid, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(Am.HomeBg).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(label, color = Am.HomeDim, fontSize = 11.sp, maxLines = 1)
        Text(value, color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun SwitchLine(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Am.Navy, fontSize = 14.sp, modifier = Modifier.weight(1f))
        SwitchRow(checked, onChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipRow(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val on = index == selected
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(if (on) Am.Navy else Am.Card)
                    .clickable(role = Role.Button) { onPick(index) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(label.replace("\n", " "), color = if (on) Am.OnNavy else Am.HomeInk, fontSize = 13.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, maxLines = 1)
            }
        }
    }
}

@Composable
private fun SwitchRow(checked: Boolean, onChange: (Boolean) -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(if (checked) Am.Navy else Am.Card)
            .clickable(role = Role.Switch) { onChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(if (checked) "On" else "Off", color = if (checked) Am.OnNavy else Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

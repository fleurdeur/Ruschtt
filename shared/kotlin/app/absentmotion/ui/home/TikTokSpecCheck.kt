package app.absentmotion.ui.home

import java.util.Locale

/**
 * 1:1 checker against TikTok's current upload/delivery requirements.
 * The spec table lives in [tikTokSpecCheck] only, so requirement changes
 * are one-place edits; measured traits (encoder tag, ftyp, layout, aspects)
 * additionally track the server consensus profile in TikTokUploadScreen.
 */
internal data class TikSpecResult(
    val name: String,
    val ok: Boolean,
    val hard: Boolean,
    val measured: String,
    val required: String,
)

/** Spec revision the checker encodes; bump when requirements are re-derived. */
internal const val TIKTOK_SPEC_REVISION = "2026-12"

internal fun tikTokSpecCheck(
    p: TikProbeFull,
    fileBytes: Long,
    moovFirst: Boolean,
    expectMoovFirst: Boolean,
    portraitLimit: Int,
    transcoded: Boolean,
): List<TikSpecResult> {
    val out = ArrayList<TikSpecResult>()
    fun add(name: String, ok: Boolean, hard: Boolean, measured: String, required: String) {
        out += TikSpecResult(name, ok, hard, measured, required)
    }
    if (expectMoovFirst) {
        add("Container faststart", moovFirst, true, if (moovFirst) "moov first" else "moov last", "moov before mdat")
    } else {
        add("Container faststart", true, false, if (moovFirst) "moov first" else "moov last", "either (served both ways)")
    }
    val hevcOk = isHevcPassthroughShaped(p.mime, p.width, p.height, p.fps, p.rotation)
    add(
        "Video codec", p.mime == "video/avc" || hevcOk, true,
        p.mime.ifBlank { "unknown" }, "H.264 (HEVC originals pass through)",
    )
    val high = android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
    add(
        "H.264 profile", if (transcoded) p.videoProfile == high else p.videoProfile == high || p.videoProfile == 0,
        transcoded, if (p.videoProfile == 0) "unknown" else p.videoProfile.toString(), "High ($high)",
    )
    add(
        "Even dimensions", p.width % 2 == 0 && p.height % 2 == 0, true,
        "${p.width}x${p.height}", "even width/height",
    )
    val overPortrait = p.height > p.width && p.height > portraitLimit
    val overLandscape = p.width >= p.height && p.width > 7680
    add(
        "Resolution limit", !overPortrait && !overLandscape, true,
        "${p.width}x${p.height}", "portrait <= $portraitLimit, landscape <= 7680",
    )
    val fpsLimit = if (transcoded) 60.5 else 120.5
    add(
        "Frame rate", p.fps > 0.0 && p.fps <= fpsLimit, true,
        if (p.fps > 0.0) "%.1f fps".format(Locale.US, p.fps) else "unknown", "<= ${fpsLimit.toInt()} fps",
    )
    val kbps = bitrateKbpsOf(fileBytes, p.durationMs)
    val density = if (p.width > 0 && p.height > 0 && p.fps > 0.0 && kbps > 0) {
        kbps * 1000.0 / (p.width.toDouble() * p.height * p.fps)
    } else {
        0.0
    }
    val hd = maxOf(p.width, p.height) >= 720
    add(
        "Bitrate density", !hd || density >= 0.07, hd,
        if (kbps > 0) "$kbps kbps (${"%.3f".format(Locale.US, density)} bppf)" else "unknown",
        ">= 0.07 bppf at HD+ (ladder ~0.18)",
    )
    add(
        "Bitrate headroom", !hd || density >= 0.12, false,
        if (kbps > 0) "$kbps kbps" else "unknown", ">= 0.12 bppf recommended",
    )
    val gapLimit = if (transcoded) 2.5 else 5.0
    add(
        "Keyframe interval", p.keyGapSec > 0.0 && p.keyGapSec <= gapLimit, transcoded,
        if (p.keyGapSec > 0.0) "%.2fs".format(Locale.US, p.keyGapSec) else "unmeasured",
        "<= ${gapLimit}s",
    )
    if (p.audioMime.isBlank()) {
        add("Audio track", true, false, "none", "optional")
    } else {
        add(
            "Audio codec", p.audioMime.startsWith("audio/mp4a") || p.audioMime == "audio/mpeg", true,
            p.audioMime, "AAC or MP3",
        )
        add(
            "Audio sample rate", p.audioSampleRate == 0 || p.audioSampleRate == 44100 || p.audioSampleRate == 48000, false,
            if (p.audioSampleRate > 0) "${p.audioSampleRate} Hz" else "unknown", "44.1/48 kHz preferred",
        )
        add(
            "Audio channels", p.audioChannels == 0 || p.audioChannels in 1..2, false,
            if (p.audioChannels > 0) p.audioChannels.toString() else "unknown", "1-2 channels",
        )
        if (p.audioBitrateKbps > 0) {
            add(
                "Audio bitrate", p.audioBitrateKbps >= 96, false,
                "${p.audioBitrateKbps} kbps", ">= 96 kbps",
            )
        }
    }
    add(
        "Color metadata", p.colorStandard != 0, false,
        if (p.colorStandard == 0) "unspecified" else "standard=${p.colorStandard}", "BT.709 preferred",
    )
    add(
        "Readable media", p.durationMs > 0 && fileBytes > 0 && p.width > 0, true,
        "${p.width}x${p.height} · ${p.durationMs} ms", "valid video",
    )
    return out
}

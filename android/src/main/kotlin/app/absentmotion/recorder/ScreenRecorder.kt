package app.absentmotion.recorder

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.compose.ui.graphics.Color
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.view.Gravity
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.absentmotion.library.AppSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Recording size: the app content scaled so its short side matches the
 *  chosen tier (0 = native content size). Always even dimensions for H.264. */
internal fun recorderSize(contentW: Int, contentH: Int, tierShortSide: Int): Pair<Int, Int> {
    fun even(v: Float) = ((v / 2).toInt().coerceAtLeast(8)) * 2
    if (contentW <= 0 || contentH <= 0) return 720 to 1280
    if (tierShortSide <= 0) return even(contentW.toFloat()) to even(contentH.toFloat())
    val short = minOf(contentW, contentH)
    val scale = if (tierShortSide >= short) 1f else tierShortSide.toFloat() / short
    return even(contentW * scale) to even(contentH * scale)
}

/** Consent result + content metrics handed from the settings screen to the service.
 *  The [MediaProjection] itself is only created inside the service, after the
 *  media-projection foreground service is running — Android 14+ requires that
 *  order and throws a SecurityException from getMediaProjection otherwise. */
object ScreenRecorderHolder {
    @Volatile var consentData: Intent? = null
    @Volatile var resultCode: Int = 0
    @Volatile var contentWidth = 0
    @Volatile var contentHeight = 0
    @Volatile var densityDpi = 0
}

object ScreenRecorderState {
    val recording = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
}

class ScreenRecorderService : Service() {
    private var recorder: MediaRecorder? = null
    private var display: VirtualDisplay? = null
    private var callback: MediaProjection.Callback? = null
    private var projection: MediaProjection? = null
    private var uri: Uri? = null
    private var fd: ParcelFileDescriptor? = null
    private var prepared = false
    private var recordingNow = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Screen recording", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopRecording()
                stopSelf()
            }
            ACTION_BEGIN -> if (prepared && !recordingNow) beginRecording()
            else -> if (!prepared) prepare()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (_: Exception) {
            try { startForeground(NOTIF_ID, notification) } catch (_: Exception) { }
        }
    }

    /** Runs the foreground service first, then creates the projection from the
     *  consent result. Creating the projection before the service runs is what
     *  crashed on Android 14+ (and some Android 13 OEM builds). */
    private fun prepare() {
        val data = ScreenRecorderHolder.consentData
        if (data == null || ScreenRecorderHolder.resultCode == 0) {
            stopSelf()
            return
        }
        startForegroundCompat(buildNotification(recording = false))
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        val proj = try {
            manager?.getMediaProjection(ScreenRecorderHolder.resultCode, data)
        } catch (e: SecurityException) {
            ScreenRecorderState.message.value = "Screen recording permission was rejected by the system."
            null
        } catch (e: Exception) {
            ScreenRecorderState.message.value = "Couldn't start screen recording: ${e.message ?: e.javaClass.simpleName}"
            null
        }
        if (proj == null) {
            cleanupSession()
            stopSelf()
            return
        }
        projection = proj
        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                stopRecording()
                stopSelf()
            }
        }
        callback = cb
        try { proj.registerCallback(cb, Handler(Looper.getMainLooper())) } catch (_: Exception) { }
        prepared = true
    }

    private fun beginRecording() {
        val proj = projection ?: run { stopSelf(); return }
        val settings = AppSettings(applicationContext)
        val lowRam = (getSystemService(ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
        val tier = settings.recorderResolution.takeUnless { lowRam && it > 720 } ?: 720
        val bitrate = (settings.recorderBitrateMbps.coerceIn(1, 25) * 1_000_000).let { if (lowRam) minOf(it, 8_000_000) else it }
        val wantAudio = settings.recorderAudio &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (settings.recorderAudio && !wantAudio) {
            ScreenRecorderState.message.value = "Microphone permission missing — recording without audio."
        }
        val base = recorderSize(ScreenRecorderHolder.contentWidth, ScreenRecorderHolder.contentHeight, tier)
        val candidates = linkedSetOf(
            base,
            clampMax(base.first, base.second, 1920),
            recorderSize(ScreenRecorderHolder.contentWidth, ScreenRecorderHolder.contentHeight, 720),
            720 to 1280,
        )
        var lastError: Exception? = null
        for ((w, h) in candidates) {
            try {
                startEncoder(proj, settings, w, h, bitrate, wantAudio)
                recordingNow = true
                ScreenRecorderState.recording.value = true
                if (!wantAudio || true) { /* message already set for mic case */ }
                if (wantAudio) ScreenRecorderState.message.value = null
                try {
                    getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, buildNotification(recording = true))
                } catch (_: Exception) { }
                return
            } catch (e: Exception) {
                lastError = e
                releaseEncoder(deleteFile = true)
            }
        }
        ScreenRecorderState.message.value = "Couldn't start recording: ${lastError?.message ?: lastError?.javaClass?.simpleName ?: "encoder failed"}"
        cleanupSession()
        stopSelf()
    }

    private fun clampMax(w: Int, h: Int, maxDim: Int): Pair<Int, Int> {
        val longest = maxOf(w, h)
        if (longest <= maxDim) return w to h
        val scale = maxDim.toFloat() / longest
        fun even(v: Float) = ((v / 2).toInt().coerceAtLeast(8)) * 2
        return even(w * scale) to even(h * scale)
    }

    private fun startEncoder(proj: MediaProjection, settings: AppSettings, w: Int, h: Int, bitrate: Int, audio: Boolean) {
        val values = ContentValues().apply {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            put(MediaStore.Video.Media.DISPLAY_NAME, "screen-recording-$stamp.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Ruschtt")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val outUri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("media store insert failed")
        uri = outUri
        val descriptor = contentResolver.openFileDescriptor(outUri, "w")
            ?: throw IllegalStateException("media store fd failed")
        fd = descriptor
        val rec = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        recorder = rec
        if (audio) rec.setAudioSource(MediaRecorder.AudioSource.MIC)
        rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        rec.setOutputFile(descriptor.fileDescriptor)
        rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        rec.setVideoSize(w, h)
        rec.setVideoFrameRate(settings.recorderFps.coerceIn(1, 120))
        rec.setVideoEncodingBitRate(bitrate)
        if (audio) {
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioSamplingRate(44100)
            rec.setAudioEncodingBitRate(128_000)
        }
        rec.prepare()
        val dpi = ScreenRecorderHolder.densityDpi.takeIf { it > 0 } ?: resources.displayMetrics.densityDpi
        // OWN_CONTENT_ONLY mirrors just this app's windows, so the system
        // status bar and navigation buttons never enter the recording.
        display = try {
            proj.createVirtualDisplay(
                "ruschtt-recorder", w, h, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
                rec.surface, null, null,
            )
        } catch (_: Exception) {
            proj.createVirtualDisplay(
                "ruschtt-recorder", w, h, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                rec.surface, null, null,
            )
        }
        rec.start()
    }

    private fun releaseEncoder(deleteFile: Boolean) {
        try { recorder?.stop() } catch (_: Exception) { }
        try { display?.release() } catch (_: Exception) { }
        try { recorder?.release() } catch (_: Exception) { }
        recorder = null
        display = null
        try { fd?.close() } catch (_: Exception) { }
        fd = null
        val outUri = uri
        uri = null
        if (outUri != null) {
            try {
                if (deleteFile) {
                    contentResolver.delete(outUri, null, null)
                } else if (Build.VERSION.SDK_INT >= 29) {
                    val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                    contentResolver.update(outUri, done, null, null)
                }
            } catch (_: Exception) { }
        }
    }

    private fun cleanupSession() {
        prepared = false
        recordingNow = false
        ScreenRecorderState.recording.value = false
        val proj = projection
        projection = null
        try { callback?.let { proj?.unregisterCallback(it) } } catch (_: Exception) { }
        callback = null
        try { proj?.stop() } catch (_: Exception) { }
        ScreenRecorderHolder.consentData = null
        ScreenRecorderHolder.resultCode = 0
    }

    private fun stopRecording() {
        val wasRecording = recordingNow
        releaseEncoder(deleteFile = !wasRecording)
        if (wasRecording) ScreenRecorderState.message.value = "Saved to Movies/Ruschtt"
        cleanupSession()
    }

    private fun buildNotification(recording: Boolean): Notification {
        val stopIntent = PendingIntent.getService(
            this, 7,
            Intent(this, ScreenRecorderService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(if (recording) "Ruschtt is recording" else "Screen recording")
            .setContentText(if (recording) "Screen recording in progress" else "Recording starts in a moment…")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }

    override fun onDestroy() {
        stopRecording()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "app.absentmotion.recorder.START"
        const val ACTION_BEGIN = "app.absentmotion.recorder.BEGIN"
        const val ACTION_STOP = "app.absentmotion.recorder.STOP"
        private const val CHANNEL_ID = "screen-recorder"
        private const val NOTIF_ID = 4217

        /** Starts the foreground service (and, with it, the projection). Call
         *  this as soon as consent is granted, before the countdown ends. */
        fun prepare(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, ScreenRecorderService::class.java).setAction(ACTION_START))
            } catch (_: Exception) { }
        }

        fun begin(context: Context) {
            try {
                context.startService(Intent(context, ScreenRecorderService::class.java).setAction(ACTION_BEGIN))
            } catch (_: Exception) { }
        }

        fun stop(context: Context) {
            try {
                context.startService(Intent(context, ScreenRecorderService::class.java).setAction(ACTION_STOP))
            } catch (_: Exception) { }
        }
    }
}

/** Five-second countdown overlay shown just before recording begins. The
 *  foreground service (and projection) is started the moment it appears; the
 *  encoder only starts when the countdown reaches zero. */
class RecorderCountdownActivity : ComponentActivity() {
    private var launched = false

    override fun onDestroy() {
        // Back-press (or any exit before the countdown finished) must not
        // leave the prepared foreground service running with no recording.
        if (!launched) ScreenRecorderService.stop(this)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Touch-through countdown: the window wraps its content at the top of
        // the screen and never consumes touches, so the editor behind stays
        // fully clickable while the five seconds run out. Back still cancels
        // (onDestroy stops the prepared service before recording starts).
        // Bars hidden from the countdown window onward, so the mirror never
        // picks them up when the encoder starts (see MainActivity).
        runCatching {
            val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        window.attributes = window.attributes.apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (56 * resources.displayMetrics.density).toInt()
            width = WindowManager.LayoutParams.WRAP_CONTENT
            height = WindowManager.LayoutParams.WRAP_CONTENT
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        ScreenRecorderService.prepare(this)
        setContent {
            var left by remember { mutableIntStateOf(5) }
            LaunchedEffect(Unit) {
                val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80) }.getOrNull()
                while (left > 0) {
                    runCatching { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 180) }
                    runCatching {
                        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
                            (getSystemService(VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager)?.defaultVibrator
                        } else {
                            @Suppress("DEPRECATION") getSystemService(VIBRATOR_SERVICE) as? Vibrator
                        }
                        if (Build.VERSION.SDK_INT >= 26) {
                            vibrator?.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
                        } else {
                            @Suppress("DEPRECATION") vibrator?.vibrate(60)
                        }
                    }
                    delay(1000)
                    left--
                }
                runCatching { tone?.release() }
                launched = true
                ScreenRecorderService.begin(this@RecorderCountdownActivity)
                finish()
            }
            Box(
                Modifier.clip(RoundedCornerShape(22.dp)).background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 30.dp, vertical = 16.dp),
                Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("$left", color = Color.White, fontSize = 64.sp, fontWeight = FontWeight.Bold)
                    Text("Recording starts…", color = Color.White, fontSize = 17.sp)
                    Spacer(Modifier.height(4.dp))
                    Text("Press Back to cancel", color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp)
                }
            }
        }
    }
}

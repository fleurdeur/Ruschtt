package app.absentmotion.recorder

import android.app.Activity
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import app.absentmotion.media.FrameSinkSpec
import app.absentmotion.media.MediaEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Robot
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.io.File
import kotlin.math.roundToInt

/**
 * Desktop stand-ins for the Android screen recorder. Recording itself is
 * Android-only (MediaProjection); the holder/state mirror the real API so
 * shared settings code compiles and simply never records here.
 */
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

class RecorderCountdownActivity : Activity()

class ScreenRecorderService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        fun stop(context: Context) {}
    }
}

/** Desktop screen recorder: Robot frame capture into the FFamp encoder. */
object DesktopScreenRecorder {
    val recording = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    fun start(context: Context): Boolean {
        if (recording.value) return false
        val dir = File(context.filesDir, "screen-records").apply { mkdirs() }
        val file = File(dir, "screen-${System.currentTimeMillis()}.mp4")
        job = scope.launch {
            try {
                val robot = Robot()
                val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration.bounds
                val scale = minOf(1.0, 1920.0 / maxOf(screen.width, 1))
                val w = even(screen.width * scale)
                val h = even(screen.height * scale)
                val sink = MediaEngine.current.frameSink(
                    file,
                    FrameSinkSpec(w, h, "rgba", "30", null, null, null, null, null),
                )
                val stream = sink.output.buffered(1 shl 20)
                recording.value = true
                message.value = null
                try {
                    while (isActive && recording.value) {
                        val t0 = System.nanoTime()
                        val shot = robot.createScreenCapture(Rectangle(screen.x, screen.y, screen.width, screen.height))
                        stream.write(rgbaBytes(shot, w, h, scale))
                        val wait = 33L - (System.nanoTime() - t0) / 1_000_000
                        if (wait > 0) delay(wait)
                    }
                } finally {
                    runCatching { stream.flush() }
                    runCatching { sink.finish() }
                    runCatching { sink.close() }
                    recording.value = false
                    message.value = if (file.length() > 0) "Saved screen-records/${file.name}" else "Recording failed"
                }
            } catch (e: Exception) {
                recording.value = false
                message.value = "Recording failed: ${e.message}"
            }
        }
        return true
    }

    fun stop() {
        recording.value = false
    }

    private fun even(v: Double): Int = maxOf(2, (v / 2).roundToInt() * 2)

    private fun rgbaBytes(src: BufferedImage, w: Int, h: Int, scale: Double): ByteArray {
        val img = if (scale < 1.0) {
            BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).also { out ->
                val g = out.createGraphics()
                g.drawImage(src, 0, 0, w, h, null)
                g.dispose()
            }
        } else {
            src
        }
        val data = (img.raster.dataBuffer as DataBufferInt).data
        val out = ByteArray(w * h * 4)
        for (i in data.indices) {
            val c = data[i]
            out[i * 4] = ((c shr 16) and 0xFF).toByte()
            out[i * 4 + 1] = ((c shr 8) and 0xFF).toByte()
            out[i * 4 + 2] = (c and 0xFF).toByte()
            out[i * 4 + 3] = ((c ushr 24) and 0xFF).toByte()
        }
        return out
    }
}

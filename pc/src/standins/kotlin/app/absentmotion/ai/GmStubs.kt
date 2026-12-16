package app.absentmotion.ai

import android.content.Context
import android.graphics.Bitmap
import app.absentmotion.platform.Context as PlatformContext
import java.io.Closeable
import java.io.File

/**
 * Desktop placeholders: the GM upscale and face-mesh models run through
 * TensorFlow Lite, which has no desktop runtime here. open() stays null so
 * enhancement falls back to the downloadable AiNet models, and face guides
 * fall back to the built-in heuristic detector.
 */
class GmUpscale private constructor() : Closeable {
    fun upscale(source: IntArray, width: Int, height: Int): IntArray = source

    override fun close() {}

    companion object {
        fun assetName(mode: EnhanceMode): String? = when (mode) {
            EnhanceMode.GmAnime -> "goldmotion/gm_anime_x4.tflite"
            EnhanceMode.GmSoul -> "goldmotion/gm_soul_x4.tflite"
            else -> null
        }

        fun installedFile(context: Context, mode: EnhanceMode): File? =
            assetName(mode)?.let { File(File(context.applicationContext.filesDir, "goldmotion"), it.substringAfterLast('/')) }

        fun isInstalled(context: Context, mode: EnhanceMode): Boolean = false

        fun ensureInstalled(context: Context, mode: EnhanceMode): File? = null

        fun open(context: Context, mode: EnhanceMode): GmUpscale? = null
    }
}

internal object FaceLandmarks {
    fun detect(context: PlatformContext, bitmap: Bitmap): FaceGuide? = null
}

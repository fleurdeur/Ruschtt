package app.absentmotion.ai

import android.graphics.Bitmap
import app.absentmotion.platform.Context
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max

/**
 * MediaPipe face mesh through the bundled LiteRT model. It returns iris, chin,
 * forehead and cheek positions, so hair and blink guides follow the actual
 * face instead of fixed proportions of the frame.
 */
internal object FaceLandmarks {
    private const val SIDE = 192
    private const val ASSET = "models/face/face_landmarks_detector.tflite"

    @Volatile private var interpreter: Interpreter? = null

    private fun runtime(context: Context): Interpreter? = synchronized(this) {
        interpreter ?: runCatching {
            val bytes = context.assets.open(ASSET).use { it.readBytes() }
            val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
            buffer.put(bytes).rewind()
            Interpreter(buffer, Interpreter.Options().setNumThreads(2))
        }.getOrNull().also { interpreter = it }
    }

    fun detect(context: Context, bitmap: Bitmap): FaceGuide? {
        if (bitmap.width < 16 || bitmap.height < 16) return null
        val engine = runtime(context) ?: return null
        val scale = SIDE.toFloat() / max(bitmap.width, bitmap.height)
        val drawWidth = max(1, (bitmap.width * scale).toInt())
        val drawHeight = max(1, (bitmap.height * scale).toInt())
        val left = (SIDE - drawWidth) / 2
        val top = (SIDE - drawHeight) / 2
        val scaled = Bitmap.createScaledBitmap(bitmap, drawWidth, drawHeight, true)
        val pixels = IntArray(drawWidth * drawHeight)
        scaled.getPixels(pixels, 0, drawWidth, 0, 0, drawWidth, drawHeight)
        if (scaled !== bitmap) scaled.recycle()
        val input = Array(1) { Array(SIDE) { Array(SIDE) { FloatArray(3) } } }
        for (y in 0 until drawHeight) {
            val row = input[0][y + top]
            for (x in 0 until drawWidth) {
                val c = pixels[y * drawWidth + x]
                val out = row[x + left]
                out[0] = ((c shr 16) and 0xFF) / 255f
                out[1] = ((c shr 8) and 0xFF) / 255f
                out[2] = (c and 0xFF) / 255f
            }
        }
        val outIndex = (0 until engine.outputTensorCount).firstOrNull {
            engine.getOutputTensor(it).shape().lastOrNull() == 1434
        } ?: return null
        val output = Array(1) { Array(1) { Array(1) { FloatArray(1434) } } }
        return runCatching {
            engine.runForMultipleInputsOutputs(arrayOf(input), mapOf(outIndex to output))
            val points = output[0][0][0]
            fun px(index: Int): Float = (points[index * 3] - left) / drawWidth
            fun py(index: Int): Float = (points[index * 3 + 1] - top) / drawHeight
            val eyeLeftX = px(468); val eyeLeftY = py(468)
            val eyeRightX = px(473); val eyeRightY = py(473)
            val foreheadY = py(10)
            val chinY = py(152)
            val faceLeft = px(234)
            val faceRight = px(454)
            val centreX = (eyeLeftX + eyeRightX) / 2f
            val centreY = (eyeLeftY + eyeRightY) / 2f
            val spacing = abs(eyeRightX - eyeLeftX)
            val faceWidth = abs(faceRight - faceLeft)
            val faceCentre = (faceLeft + faceRight) / 2f
            val sane = centreX in 0.02f..0.98f && centreY in 0.02f..0.98f &&
                spacing in 0.03f..0.55f && faceWidth in 0.08f..0.95f &&
                chinY > foreheadY + 0.08f && abs(eyeLeftY - eyeRightY) < 0.08f &&
                abs(centreX - faceCentre) < faceWidth * 0.3f
            if (!sane) null else {
                // Real-face evidence: a mesh that passes sanity AND lands on
                // photo proportions (eye spacing ~43% of face width, eye line
                // mid-face) is a real face; drawn faces rarely pass both.
                val faceH = (chinY - foreheadY).coerceAtLeast(0.001f)
                val ratio = spacing / faceWidth.coerceAtLeast(0.001f)
                val eyeLevel = ((centreY - foreheadY) / faceH).coerceIn(0f, 1f)
                val confidence = (1f - abs(ratio - FaceReferences.RealEyeSpacingRatio) * 1.8f - abs(eyeLevel - FaceReferences.RealEyeLevel) * 1.1f).coerceIn(0.35f, 1f)
                FaceGuide(
                    centreX = centreX, centreY = centreY, eyeSpacing = spacing,
                    foreheadY = foreheadY, chinY = chinY, faceLeft = faceLeft, faceRight = faceRight,
                    kind = FaceKind.Real, confidence = confidence,
                    hairRootX = centreX, hairRootY = (foreheadY - faceH * 0.05f).coerceIn(0f, 1f),
                    hairTipX = centreX, hairTipY = (chinY + faceH * 0.9f).coerceIn(0f, 1f),
                    hairWidth = (faceWidth * 1.35f).coerceIn(0.02f, 1f),
                )
            }
        }.getOrNull()
    }
}
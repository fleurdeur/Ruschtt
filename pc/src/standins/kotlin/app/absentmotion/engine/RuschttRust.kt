package app.absentmotion.engine

/**
 * Desktop stand-in for the Android `RuschttRust` JNI bridge (android/src).
 * The Rust core ships for PC as `ruschtt_core.dll` (see buildRuschttCorePc),
 * but the desktop engine path stays on the C++ implementations for now:
 * every entry point reports unavailable and shared callers
 * (`audio/FxRack.kt`, `model/SpeedCurve.kt`) fall back exactly as they do
 * when `libruschtt_core.so` is absent on Android.
 */
object RuschttRust {
    val available: Boolean = false
    val version: String? = null

    @JvmStatic
    fun ease(easing: String, us: FloatArray): FloatArray? = null

    @JvmStatic
    fun easeOne(easing: String, u: Float): Float = Float.NaN

    @JvmStatic
    fun curveHeight(speed: Float): Float = Float.NaN

    @JvmStatic
    fun curveSpeed(height: Float): Float = Float.NaN

    @JvmStatic
    fun speedTicks(): FloatArray? = null

    @JvmStatic
    fun blipTimes(text: String, speed: Float, pause: Float, every: Int): FloatArray? = null

    fun audioCreate(kinds: IntArray, rate: Int, maxBlock: Int): Long = 0L

    fun audioSet(handle: Long, values: FloatArray): Boolean = false

    fun audioProcess(handle: Long, data: FloatArray, frames: Int) = Unit

    fun audioReset(handle: Long) = Unit

    fun audioLatency(handle: Long): Int = 0

    fun audioDestroy(handle: Long) = Unit
}

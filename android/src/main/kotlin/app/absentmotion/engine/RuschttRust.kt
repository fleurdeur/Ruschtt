package app.absentmotion.engine

/**
 * JNI entry to the Ruschtt Rust core (`libruschtt_core.so`, built from
 * `rust/ruschtt-core` — see `rust/MAP.md`). Loading is best-effort: if the
 * Rust library is absent (host unit tests, partial builds) [available] is
 * false and callers fall back to the C++ `amengine` implementation, which
 * stays in the tree as reference (skill end-state: scaffold, until lift).
 */
object RuschttRust {
    val available: Boolean = try {
        System.loadLibrary("ruschtt_core")
        true
    } catch (_: Throwable) {
        false
    }

    val version: String? = if (available) {
        try {
            nativeVersion()
        } catch (_: Throwable) {
            null
        }
    } else {
        null
    }

    @JvmStatic
    fun ease(easing: String, us: FloatArray): FloatArray? =
        if (!available) null else runCatching { nativeEase(easing, us) }.getOrNull()

    @JvmStatic
    fun curveHeight(speed: Float): Float = if (available) nativeCurveHeight(speed) else Float.NaN

    @JvmStatic
    fun curveSpeed(height: Float): Float = if (available) nativeCurveSpeed(height) else Float.NaN

    @JvmStatic
    fun speedTicks(): FloatArray? = if (available) runCatching { nativeSpeedTicks() }.getOrNull() else null

    @JvmStatic private external fun nativeEase(easing: String, us: FloatArray): FloatArray
    @JvmStatic private external fun nativeEaseOne(easing: String, u: Float): Float
    @JvmStatic private external fun nativeCurveHeight(speed: Float): Float
    @JvmStatic private external fun nativeCurveSpeed(height: Float): Float
    @JvmStatic private external fun nativeSpeedTicks(): FloatArray
    @JvmStatic private external fun nativeVersion(): String
}

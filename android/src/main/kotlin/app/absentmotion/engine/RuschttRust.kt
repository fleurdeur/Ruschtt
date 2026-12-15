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


    /** Single-sample easing without array allocation; NaN when unavailable. */
    @JvmStatic
    fun easeOne(easing: String, u: Float): Float =
        if (!available) Float.NaN else runCatching { nativeEaseOne(easing, u) }.getOrDefault(Float.NaN)

    @JvmStatic
    fun curveHeight(speed: Float): Float = if (available) nativeCurveHeight(speed) else Float.NaN

    @JvmStatic
    fun curveSpeed(height: Float): Float = if (available) nativeCurveSpeed(height) else Float.NaN

    @JvmStatic
    fun speedTicks(): FloatArray? = if (available) runCatching { nativeSpeedTicks() }.getOrNull() else null

    // Text animation timing (port of shared/cpp/textanim.cpp).
    @JvmStatic
    fun blipTimes(text: String, speed: Float, pause: Float, every: Int): FloatArray? =
        if (!available) null else runCatching { nativeBlipTimes(text, speed, pause, every) }.getOrNull()

    @JvmStatic private external fun nativeBlipTimes(text: String, speed: Float, pause: Float, every: Int): FloatArray

    // Audio DSP rack (port of shared/cpp/audio_dsp.cpp + audio_fx_jni.cpp).
    // Handles are opaque longs owned by the Rust side until audioDestroy.
    fun audioCreate(kinds: IntArray, rate: Int, maxBlock: Int): Long =
        if (!available) 0L else runCatching { nativeAudioCreate(kinds, rate, maxBlock) }.getOrDefault(0L)

    fun audioSet(handle: Long, values: FloatArray): Boolean =
        available && runCatching { nativeAudioSet(handle, values) }.getOrDefault(false)

    fun audioProcess(handle: Long, data: FloatArray, frames: Int) {
        if (available) runCatching { nativeAudioProcess(handle, data, frames) }
    }

    fun audioReset(handle: Long) {
        if (available) runCatching { nativeAudioReset(handle) }
    }

    fun audioLatency(handle: Long): Int =
        if (!available) 0 else runCatching { nativeAudioLatency(handle) }.getOrDefault(0)

    fun audioDestroy(handle: Long) {
        if (available && handle != 0L) runCatching { nativeAudioDestroy(handle) }
    }

    @JvmStatic private external fun nativeAudioCreate(kinds: IntArray, rate: Int, maxBlock: Int): Long
    @JvmStatic private external fun nativeAudioSet(handle: Long, values: FloatArray): Boolean
    @JvmStatic private external fun nativeAudioProcess(handle: Long, data: FloatArray, frames: Int)
    @JvmStatic private external fun nativeAudioReset(handle: Long)
    @JvmStatic private external fun nativeAudioLatency(handle: Long): Int
    @JvmStatic private external fun nativeAudioDestroy(handle: Long)

    @JvmStatic private external fun nativeEase(easing: String, us: FloatArray): FloatArray
    @JvmStatic private external fun nativeEaseOne(easing: String, u: Float): Float
    @JvmStatic private external fun nativeCurveHeight(speed: Float): Float
    @JvmStatic private external fun nativeCurveSpeed(height: Float): Float
    @JvmStatic private external fun nativeSpeedTicks(): FloatArray
    @JvmStatic private external fun nativeVersion(): String
}

package app.absentmotion.compat

import android.content.Context

/**
 * Desktop placeholder: the Aurea bridge loads a proprietary Android library
 * through DexClassLoader, which does not exist on the JVM.
 */
object AureaBackend {
    val available: Boolean get() = false

    fun ensure(context: Context): Boolean = false

    fun report(data: ByteArray, name: String, timeMs: Long = 0L): String? = null
}

package android.content

/** Desktop stand-in for android.content.ContextWrapper. */
open class ContextWrapper(private val base: Context?) : Context() {
    open val baseContext: Context? get() = base
    override val applicationContext: Context get() = base ?: this
    override fun getSystemService(name: String): Any? = base?.getSystemService(name) ?: super.getSystemService(name)
}

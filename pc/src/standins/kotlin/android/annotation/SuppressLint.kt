package android.annotation

/** Desktop stand-in for Android's lint suppression annotation (no-op). */
@Retention(AnnotationRetention.SOURCE)
annotation class SuppressLint(vararg val value: String)

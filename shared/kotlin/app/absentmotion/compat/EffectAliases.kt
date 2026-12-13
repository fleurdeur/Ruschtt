package app.absentmotion.compat

/** Property names written by earlier Ruschtt releases for built-in effects. The
 *  current definitions use the AbsentMotion names again, so projects saved by
 *  those releases are brought back to the names the engine reads. Names that
 *  the curated foreign-effect migration already converts are left to it. */
internal object EffectAliases {
    fun target(key: String, name: String): String? = when (key) {
        "innerblur" -> if (name == "iter") "iterations" else null
        else -> null
    }
}
package android.content

/** Desktop stand-in for android.content.ContentValues. */
class ContentValues {
    private val map = LinkedHashMap<String, Any?>()

    fun put(key: String, value: String?) { map[key] = value }
    fun put(key: String, value: Int?) { map[key] = value }
    fun put(key: String, value: Long?) { map[key] = value }
    fun put(key: String, value: Float?) { map[key] = value }
    fun put(key: String, value: ByteArray?) { map[key] = value }
    fun getAsString(key: String): String? = map[key] as? String
    fun containsKey(key: String): Boolean = map.containsKey(key)
    fun size(): Int = map.size
    fun keySet(): Set<String> = map.keys
    fun remove(key: String) { map.remove(key) }
    fun clear() { map.clear() }
    override fun toString(): String = map.toString()
}

/** Desktop stand-in for android.content.ClipboardManager (in-memory). */
class ClipboardManager {
    // Shared code reads the property (`primaryClip.itemCount`) and writes
    // through setPrimaryClip(); the val supplies only the getter, so the
    // explicit setter does not clash with a generated one.
    private var clip: ClipData? = null

    val primaryClip: ClipData? get() = clip

    fun setPrimaryClip(value: ClipData) { clip = value }
    fun hasPrimaryClip(): Boolean = clip != null

    companion object {
        @JvmField val Desktop = ClipboardManager()
    }
}

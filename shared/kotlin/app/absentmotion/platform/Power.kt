package app.absentmotion.platform

/**
 * A partial CPU wake lock for a long job, held until the caller releases it.
 * Null where the platform has none (desktop/iOS stand-ins), so callers can
 * always treat it as optional.
 */
internal fun android.content.Context.cpuWakeLock(tag: String): android.os.PowerManager.WakeLock? = runCatching {
    getSystemService(android.os.PowerManager::class.java)?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, tag)?.apply {
        setReferenceCounted(false)
        acquire(6 * 60 * 60 * 1000L)
    }
}.getOrNull()

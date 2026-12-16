package androidx.media3.common

open class Player {
    interface Listener {
        fun onIsPlayingChanged(isPlaying: Boolean) {}
        fun onRenderedFirstFrame() {}
        fun onPlaybackStateChanged(state: Int) {}
        fun onPlayerError(error: PlaybackException) {}
    }

    open fun addListener(listener: Listener) {}
    open fun removeListener(listener: Listener) {}
    open val playbackState: Int get() = STATE_IDLE
    open val isPlaying: Boolean get() = false
    open fun play() {}
    open fun pause() {}
    open fun release() {}

    companion object {
        const val STATE_IDLE = 1
        const val STATE_BUFFERING = 2
        const val STATE_READY = 3
        const val STATE_ENDED = 4
        const val REPEAT_MODE_OFF = 0
        const val REPEAT_MODE_ONE = 1
        const val REPEAT_MODE_ALL = 2
    }
}

class PlaybackException(message: String? = null, cause: Throwable? = null) : Exception(message, cause)

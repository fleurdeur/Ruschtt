package androidx.media3.exoplayer

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.view.TextureView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.source.ProgressiveMediaSource

/**
 * Desktop ExoPlayer backed by the desktop MediaPlayer: audio plays through
 * the speakers, video frames have no surface on desktop (the cover stays
 * visible in the shared UI, which is also what the AndroidView-less layout
 * shows), so onRenderedFirstFrame is deliberately never fired.
 */
class ExoPlayer private constructor() : Player() {
    class Builder(private val context: Context) {
        fun build(): ExoPlayer = ExoPlayer()
    }

    private val mp = MediaPlayer()
    private val listeners = mutableListOf<Listener>()
    private var prepared = false
    private var wantedUri: Uri? = null

    var repeatMode: Int = REPEAT_MODE_OFF
        set(value) {
            field = value
            mp.isLooping = value == REPEAT_MODE_ONE
        }

    var playWhenReady: Boolean = false
        set(value) {
            field = value
            if (prepared) {
                if (value) mp.start() else mp.pause()
            }
        }

    override val playbackState: Int get() = if (prepared) STATE_READY else STATE_IDLE
    override val isPlaying: Boolean get() = mp.isPlaying

    init {
        mp.setOnPreparedListener {
            prepared = true
            listeners.forEach { it.onPlaybackStateChanged(STATE_READY) }
            if (playWhenReady) mp.start()
        }
        mp.setOnCompletionListener {
            listeners.forEach { it.onPlaybackStateChanged(STATE_ENDED) }
        }
    }

    override fun addListener(listener: Listener) {
        listeners += listener
    }

    override fun removeListener(listener: Listener) {
        listeners -= listener
    }

    override fun play() {
        playWhenReady = true
        listeners.forEach { it.onIsPlayingChanged(true) }
    }

    override fun pause() {
        playWhenReady = false
        if (prepared) mp.pause()
        listeners.forEach { it.onIsPlayingChanged(false) }
    }

    override fun release() {
        runCatching { mp.release() }
    }

    fun setMediaItem(item: MediaItem) {
        load(item.uri)
    }

    fun setMediaSource(source: ProgressiveMediaSource) {
        load(source.item.uri)
    }

    fun setVideoTextureView(textureView: TextureView?) {}
    fun clearVideoTextureView(textureView: TextureView?) {}

    fun prepare() {
        val uri = wantedUri ?: return
        runCatching {
            val path = uri.toFile()?.absolutePath ?: uri.toString()
            mp.setDataSource(path)
            mp.prepareAsync()
        }.onFailure { e ->
            listeners.forEach { it.onPlayerError(androidx.media3.common.PlaybackException(e.message, e)) }
        }
    }

    private fun load(uri: Uri) {
        wantedUri = uri
        prepared = false
    }
}

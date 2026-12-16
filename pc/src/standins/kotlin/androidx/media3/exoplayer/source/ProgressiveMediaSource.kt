package androidx.media3.exoplayer.source

import androidx.media3.common.MediaItem

class ProgressiveMediaSource(val item: MediaItem) {
    class Factory(private val dataSourceFactory: Any) {
        fun createMediaSource(item: MediaItem): ProgressiveMediaSource = ProgressiveMediaSource(item)
    }
}

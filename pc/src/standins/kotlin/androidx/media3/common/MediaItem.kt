package androidx.media3.common

import android.net.Uri

class MediaItem(val uri: Uri) {
    companion object {
        @JvmStatic fun fromUri(uri: Uri): MediaItem = MediaItem(uri)
    }
}

object MimeTypes {
    const val VIDEO_H264 = "video/avc"
    const val AUDIO_AAC = "audio/mp4a-latm"
}

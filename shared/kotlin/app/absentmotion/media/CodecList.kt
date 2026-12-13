package app.absentmotion.media

import android.media.MediaCodecList

/** Building a MediaCodecList enumerates every codec; keep one shared instance. */
internal object CodecList {
    val regular: MediaCodecList by lazy { MediaCodecList(MediaCodecList.REGULAR_CODECS) }
}

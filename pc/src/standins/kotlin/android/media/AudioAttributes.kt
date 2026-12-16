package android.media

class AudioAttributes private constructor() {
    class Builder {
        fun setUsage(usage: Int): Builder = this
        fun setContentType(contentType: Int): Builder = this
        fun build(): AudioAttributes = AudioAttributes()
    }

    companion object {
        const val USAGE_MEDIA = 1
        const val USAGE_ALARM = 4
        const val USAGE_NOTIFICATION = 5
        const val CONTENT_TYPE_MUSIC = 2
        const val CONTENT_TYPE_SPEECH = 1
        const val CONTENT_TYPE_MOVIE = 3
        const val CONTENT_TYPE_SONIFICATION = 4
    }
}

package androidx.media3.datasource

class DefaultHttpDataSource {
    class Factory {
        fun setUserAgent(userAgent: String): Factory = this
        fun setAllowCrossProtocolRedirects(allowCrossProtocolRedirects: Boolean): Factory = this
        fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): Factory = this
        fun createDataSource(): DefaultHttpDataSource = DefaultHttpDataSource()
    }
}

package android.util

import java.util.Base64 as JBase64

/** Desktop stand-in for android.util.Base64 backed by java.util.Base64. */
object Base64 {
    const val DEFAULT = 0
    const val NO_PADDING = 1
    const val NO_WRAP = 2
    const val URL_SAFE = 8

    private fun decoder(flags: Int): JBase64.Decoder = if (flags and URL_SAFE != 0) JBase64.getUrlDecoder() else JBase64.getDecoder()

    private fun encoder(flags: Int): JBase64.Encoder {
        var e = if (flags and URL_SAFE != 0) JBase64.getUrlEncoder() else JBase64.getEncoder()
        if (flags and NO_PADDING != 0) e = e.withoutPadding()
        return e
    }

    @JvmStatic
    fun decode(str: String, flags: Int): ByteArray {
        var s = str.filterNot { it == '\n' || it == '\r' }
        if (flags and NO_PADDING != 0 || s.length % 4 != 0) {
            s = s.trimEnd('=')
            while (s.length % 4 != 0) s += "="
        }
        return decoder(flags).decode(s)
    }

    @JvmStatic
    fun decode(input: ByteArray, flags: Int): ByteArray = decode(String(input, Charsets.US_ASCII), flags)

    @JvmStatic
    fun encodeToString(input: ByteArray, flags: Int): String = encoder(flags).encodeToString(input)

    @JvmStatic
    fun encode(input: ByteArray, flags: Int): ByteArray = encoder(flags).encode(input)
}

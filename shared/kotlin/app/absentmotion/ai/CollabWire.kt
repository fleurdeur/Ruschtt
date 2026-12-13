package app.absentmotion.ai

import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64

/** Minimal RFC 6455 framing for the LAN collab server (the app already ships
 *  OkHttp for the client side; a server needs raw sockets). Payloads stay
 *  small JSON text frames; fragmentation is not produced by our clients and
 *  continuation frames are reassembled here. */
internal object CollabWire {
    const val OP_CONTINUATION = 0
    const val OP_TEXT = 1
    const val OP_CLOSE = 8
    const val OP_PING = 9
    const val OP_PONG = 10
    private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    private const val MAX_FRAME = 16 * 1024 * 1024

    fun acceptKey(clientKey: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest((clientKey + GUID).toByteArray(Charsets.US_ASCII))
        return Base64.getEncoder().encodeToString(digest)
    }

    /** Server-to-client frame (never masked). */
    fun encodeFrame(opcode: Int, payload: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(payload.size + 14)
        out.write(0x80 or opcode)
        when {
            payload.size < 126 -> out.write(payload.size)
            payload.size <= 0xFFFF -> {
                out.write(126)
                out.write(payload.size ushr 8)
                out.write(payload.size)
            }
            else -> {
                out.write(127)
                val len = payload.size.toLong()
                for (shift in 56 downTo 0 step 8) out.write(((len ushr shift) and 0xFF).toInt())
            }
        }
        out.write(payload)
        return out.toByteArray()
    }

    /** Reads one client frame, unmasking when present. Returns opcode to
     *  payload, or null on clean EOF before a header. */
    fun readFrame(stream: InputStream): Pair<Int, ByteArray>? =
        readFrameWithFin(stream)?.let { (opcode, payload, _) -> opcode to payload }

    /** As [readFrame], also returning the FIN bit so callers can reassemble
     *  fragmented messages instead of dispatching the first fragment as a
     *  complete (truncated) message. */
    fun readFrameWithFin(stream: InputStream): Triple<Int, ByteArray, Boolean>? {
        val first = stream.read()
        if (first < 0) return null
        val second = readByte(stream)
        val masked = second and 0x80 != 0
        var length = (second and 0x7F).toLong()
        if (length == 126L) length = (readByte(stream) shl 8 or readByte(stream)).toLong()
        if (length == 127L) {
            length = 0
            repeat(8) { length = length shl 8 or readByte(stream).toLong() }
        }
        check(length in 0..MAX_FRAME) { "collab frame too large" }
        val mask = if (masked) ByteArray(4).also { readFully(stream, it) } else null
        val payload = ByteArray(length.toInt())
        var read = 0
        while (read < payload.size) {
            val n = stream.read(payload, read, payload.size - read)
            check(n > 0) { "collab frame truncated" }
            read += n
        }
        if (mask != null) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        return Triple(first and 0x0F, payload, first and 0x80 != 0)
    }

    /** Client-to-server frame with a fixed-ish mask; used by tests and any
     *  raw-socket client path. Real clients (OkHttp) mask themselves. */
    fun encodeMaskedFrame(opcode: Int, payload: ByteArray, mask: ByteArray = byteArrayOf(0x12, 0x34, 0x56, 0x78)): ByteArray {
        require(mask.size == 4)
        val out = java.io.ByteArrayOutputStream(payload.size + 18)
        out.write(0x80 or opcode)
        when {
            payload.size < 126 -> out.write(0x80 or payload.size)
            payload.size <= 0xFFFF -> {
                out.write(0x80 or 126)
                out.write(payload.size ushr 8)
                out.write(payload.size)
            }
            else -> {
                out.write(0x80 or 127)
                val len = payload.size.toLong()
                for (shift in 56 downTo 0 step 8) out.write(((len ushr shift) and 0xFF).toInt())
            }
        }
        out.write(mask)
        for (i in payload.indices) out.write(payload[i].toInt() xor mask[i % 4].toInt())
        return out.toByteArray()
    }

    fun handshakeResponse(clientKey: String): String =
        "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: ${acceptKey(clientKey)}\r\n\r\n"

    private fun readByte(stream: InputStream): Int {
        val value = stream.read()
        check(value >= 0) { "collab frame truncated" }
        return value
    }

    private fun readFully(stream: InputStream, into: ByteArray) {
        var read = 0
        while (read < into.size) {
            val n = stream.read(into, read, into.size - read)
            check(n > 0) { "collab frame truncated" }
            read += n
        }
    }
}

package com.airyoke.link

/** 每条流独享缓冲区。帧头选择长度，保留拆包和坏包之后的有效字节。 */
class TelemetryStreamDecoder {
    private val pending = ByteArray(Protocol.MAX_TELEMETRY_SIZE)
    private var count = 0

    fun feed(bytes: ByteArray, length: Int, receive: (Protocol.Telemetry) -> Unit) {
        require(length in 0..bytes.size)
        for (i in 0 until length) {
            pending[count++] = bytes[i]
            while (count >= Protocol.TELEMETRY_SIZE) {
                val dual = pending[0] == Protocol.MAGIC.toByte() &&
                    pending[1] == (Protocol.MAGIC ushr 8).toByte() &&
                    pending[2].toInt() == Protocol.DUAL_VERSION
                val size = if (dual) Protocol.MAX_TELEMETRY_SIZE else Protocol.TELEMETRY_SIZE
                if (count < size) break
                val decoded = Protocol.decodeTelemetry(pending, size)
                val consumed = if (decoded != null) size else 1
                if (count > consumed) pending.copyInto(pending, 0, consumed, count)
                count -= consumed
                if (decoded != null) receive(decoded)
            }
        }
    }
}

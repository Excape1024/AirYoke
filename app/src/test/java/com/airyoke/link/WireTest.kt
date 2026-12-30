package com.airyoke.link

import org.junit.Assert.*
import org.junit.Test
import java.security.SecureRandom

class WireTest {
    private val seal = LinkSeal(ByteArray(32).also(SecureRandom()::nextBytes))
    private val plain = Protocol.State(999, 0x85, -2205, 32767, 703, 14599, 0, 0, 1234567, 18)
    private val reply = Protocol.Telemetry(99, 200f, 250f, 82f, 0f, 0f, -300f,
        true, 1, false, 95, .7f, 0f, false, aoa = Float.fromBits(0xffc00000.toInt()))

    @Test fun 检验通道代次和控制值且保留协议八() {
        val signed = seal.sign(plain, 4, 1, 7, 910)
        val bytes = ByteArray(Protocol.MAX_STATE_SIZE + 7)
        assertEquals(88, Protocol.encodeState(signed, bytes, 7))
        assertEquals(9, bytes[9].toInt())
        for (cut in 7 until bytes.size) assertNull(Protocol.decodeState(bytes, cut, 7))
        val state = Protocol.decodeState(bytes, bytes.size, 7)!!
        assertEquals(signed, state)
        assertTrue(seal.verify(state))
        assertFalse(seal.verify(plain))
        assertFalse(seal.verify(state.copy(seq = 998)))
        assertFalse(seal.verify(state.copy(throttle = 0)))
        val proof = state.proof!!
        assertFalse(seal.verify(state.copy(proof = proof.copy(generation = 8))))
        assertFalse(seal.verify(state.copy(proof = proof.copy(route = 2))))
        assertFalse(seal.verify(state.copy(proof = proof.copy(echo = 0))))
        assertFalse(seal.verify(state.copy(proof = proof.copy(kind = 2))))
        assertFalse(LinkSeal(ByteArray(32)).verify(state))
        assertEquals(46, Protocol.encodeState(plain, bytes))
        assertEquals(8, bytes[2].toInt())
        assertEquals(plain, Protocol.decodeState(bytes, 46))
    }

    @Test fun 带符号的非数值与混合拆包验证() {
        val signed = seal.sign(reply, 4, 1, 8, 333)
        val bytes = ByteArray(Protocol.MAX_TELEMETRY_SIZE)
        assertEquals(164, Protocol.encodeTelemetry(signed, bytes))
        val echo = Protocol.decodeTelemetry(bytes, bytes.size)!!
        assertEquals(reply.aoa.toRawBits(), echo.aoa.toRawBits())
        assertTrue(seal.verify(echo))
        assertFalse(seal.verify(echo.copy(ackSession = 11)))
        val legacy = ByteArray(Protocol.TELEMETRY_SIZE)
        Protocol.encodeTelemetry(reply, legacy)
        for (cut in 1 until bytes.size) {
            val decoder = TelemetryStreamDecoder()
            val list = mutableListOf<Protocol.Telemetry>()
            decoder.feed(bytes, cut, list::add)
            assertTrue(list.isEmpty())
            val rest = bytes.copyOfRange(cut, bytes.size) + legacy + bytes
            decoder.feed(rest, rest.size, list::add)
            assertEquals(listOf(signed, reply, signed), list)
        }
        val bad = bytes.clone().apply { this[23] = 0x7f }
        val stream = byteArrayOf(0, 7) + bad + legacy + bytes
        val decoded = mutableListOf<Protocol.Telemetry>()
        TelemetryStreamDecoder().feed(stream, stream.size, decoded::add)
        assertEquals(listOf(reply, signed), decoded)
    }
}

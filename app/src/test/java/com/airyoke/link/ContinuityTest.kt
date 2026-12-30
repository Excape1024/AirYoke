package com.airyoke.link

import org.junit.Assert.*
import org.junit.Test

class ContinuityTest {
    private val d = DualSession(ByteArray(32) { (it + 1).toByte() })
    private val base = Protocol.State(1, 0x82, 0, 0, 0, 0, 0, 0, 0, 9)
    private val t = Protocol.Telemetry(1, 0f, 0f, 0f, 0f, 0f, 0f, false, 0, false, 0, .6f, 0f, false, ackSession = 9)

    private fun beat(i: Int, sent: Long, rtt: Int = 10, warm: Boolean = false): Protocol.Telemetry {
        d.standby.sending(i, sent)
        val reply = d.seal.sign(t.copy(seq = i, ackSeq = i, echoTimestampMs = sent.toInt()),
            if (warm) Continuity.WARMING else Continuity.BEAT, 2, 0, i)
        assertTrue(d.standby.accept(reply, sent + rtt))
        return reply
    }

    @Test fun 双端都确认且连续三帧才允许切换() {
        for (i in 1..4) beat(i, i*50L, warm = true)
        assertFalse(d.standby.ready(212))
        val last = beat(5, 250)
        assertTrue(d.standby.ready(262))
        assertFalse(d.standby.accept(last, 263))
        assertFalse(d.standby.ready(371))
        assertFalse(d.standby.stable(262))
        beat(6, 500)
        assertFalse(d.standby.ready(510))
    }

    @Test fun 恢复稳定五秒并验证代次与回执() {
        d.confirmed(t)
        for (i in 0..100) beat(i + 2, i*50L)
        assertFalse(d.standby.stable(5009))
        assertTrue(d.standby.stable(5010))
        d.switch(5010)
        val state = base.copy(flags = 0x84, throttle = 12345)
        val claim = d.protect(state, LinkManager.Channel.ADB_REVERSE_TCP)
        assertEquals(Continuity.CLAIM, claim.proof!!.kind)
        assertEquals(1, claim.proof!!.generation)
        assertEquals(102, claim.proof!!.echo)
        assertFalse(d.standby.ready(5010))
        d.confirmed(t.copy(seq = 107))
        val next = d.protect(state, LinkManager.Channel.ADB_REVERSE_TCP)
        assertEquals(Continuity.CONTROL, next.proof!!.kind)
        assertEquals(107, next.proof!!.echo)
        assertTrue(d.seal.verify(next))
    }

    @Test(expected = IllegalStateException::class)
    fun 禁止在非蓝牙链路分发会话密钥() {
        d.protect(base, LinkManager.Channel.ADB_REVERSE_TCP)
    }

    @Test fun 迟到回包不能延长备用状态() {
        for (i in 0..4) beat(i, i*50L)
        assertTrue(d.standby.ready(211))
        d.standby.sending(5, 250)
        assertFalse(d.standby.accept(t.copy(seq = 5, ackSeq = 5, echoTimestampMs = 250), 401))
        assertFalse(d.standby.ready(401))
        assertEquals(210L, d.standby.lastReply)
    }
}

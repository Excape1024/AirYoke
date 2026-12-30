package com.airyoke.link

import org.junit.Assert.*
import org.junit.Test

class LinkHealthTest {
    private val h = LinkHealth(9, 0)
    private fun send(n: Int, at: Long, flags: Int = 0, idle: Boolean = false) {
        h.sending(Protocol.State(n, flags, 0, 0, 0, 0, 0, 0, at.toInt(), 9), at, idle)
    }
    private fun reply(n: Int, stamp: Long, down: Int = n) = Protocol.Telemetry(
        down, 0f, 0f, 0f, 0f, 0f, 0f, false, 0, false, 0, 0f, 0f, false,
        ackSession = 9, ackSeq = n, echoTimestampMs = stamp.toInt())
    private fun start() {
        send(0, 0, Protocol.FLAG_LINK_PROBE)
        assertTrue(h.accept(reply(0, 0), 10))
    }
    @Test fun 新遥测不能替代上行进展() {
        start()
        for (i in 1..13) assertTrue(h.accept(reply(0, 0, i), i * 20L))
        assertEquals(10L, h.lastProgress)
        assertEquals(260L, h.lastTelemetry)
        assertEquals(LinkHealth.Action.RELEASE, h.action(290, true, -1))
        assertEquals(LinkHealth.Action.RENEW, h.action(570, true, -1))
    }
    @Test fun 新会话拒绝错号错时间及其他会话() {
        send(1, 10, Protocol.FLAG_LINK_PROBE)
        assertFalse(h.accept(reply(1, 10).copy(ackSession = 8), 11))
        assertFalse(h.accept(reply(2, 10), 12))
        assertFalse(h.accept(reply(1, 11), 12))
        assertFalse(h.accept(reply(1, 10), 211))
        assertEquals(LinkHealth.Phase.PROBING, h.phase)
    }
    @Test fun 暂停前迟到的确认不能恢复操纵() {
        start()
        send(1, 270)
        assertEquals(LinkHealth.Action.RELEASE, h.action(290, true, -1))
        assertFalse(h.accept(reply(1, 270), 300))
        send(2, 310, Protocol.FLAG_RELEASE)
        assertTrue(h.accept(reply(2, 310), 325))
        assertEquals(15, h.rtt)
        assertEquals(LinkHealth.Action.KEEP, h.action(570, true, -1))
    }
    @Test fun 空闲心跳丢一帧仍能维持连接() {
        start()
        send(1, 20, idle = true)
        send(2, 220, idle = true)
        assertEquals(LinkHealth.Action.KEEP, h.action(420, true, -1))
        assertTrue(h.accept(reply(2, 220), 420))
    }
    @Test fun 重复乱序回包不覆盖新反馈() {
        start()
        send(1, 20); send(2, 30)
        assertTrue(h.accept(reply(2, 30), 38))
        assertFalse(h.accept(reply(2, 30), 40))
        assertFalse(h.accept(reply(1, 20, 3), 42))
        assertEquals(38, h.lastProgress)
    }
    @Test fun 回绕后仍识别新的回包() {
        val n = Int.MAX_VALUE
        send(n, 30, Protocol.FLAG_LINK_PROBE)
        assertTrue(h.accept(reply(n, 30), 35))
        send(Int.MIN_VALUE, 45)
        assertTrue(h.accept(reply(Int.MIN_VALUE, 45), 50))
    }
    @Test fun 断开的套接字立即重开而写入短暂停顿可恢复() {
        start()
        assertEquals(LinkHealth.Action.KEEP, h.action(230, true, 10))
        assertEquals(LinkHealth.Action.REOPEN, h.action(230, false, -1))
        assertEquals(LinkHealth.Action.REOPEN, h.action(660, true, 10))
    }
    @Test fun 握手预留旧会话退出时间但不无限等待() {
        assertEquals(LinkHealth.Action.KEEP, h.action(510, true, -1))
        assertEquals(LinkHealth.Action.REOPEN, h.action(1800, true, -1))
    }
    @Test fun 仅在累计未确认且超时时减少重复发送() {
        start()
        for (i in 1..7) send(i, i*10L)
        assertEquals(10, h.interval(72))
        assertEquals(20, h.interval(90))
        for (i in 8..13) send(i, 90L + (i-8)*10)
        assertEquals(40, h.interval(140))
        send(14, 145)
        assertTrue(h.accept(reply(14, 145), 152))
        assertEquals(10, h.interval(153))
    }
    @Test fun 重试退避有上限并在稳定后恢复() {
        val retry = RetrySchedule()
        for (step in listOf(200L,400L,800L,1600L,3200L,3200L)) {
            retry.failed(800)
            assertEquals(800 + step, retry.next)
        }
        retry.healthy()
        retry.failed(1000)
        assertEquals(1200L, retry.next)
    }
    @Test fun 诊断窗口淘汰旧数据并使用最邻近秩() {
        val w = SampleWindow()
        assertEquals("等待测量", w.summary())
        repeat(100) { w.add(it + 1) }
        assertEquals("50 / 95 / 99 毫秒", w.summary())
        repeat(512) { w.add(7) }
        assertEquals("7 / 7 / 7 毫秒", w.summary())
    }
    @Test fun 新握手与物理重连分别计数() {
        val m = LinkMetrics()
        m.confirmed(12)
        m.interrupted(30, "暂停", false); m.confirmed(32)
        assertEquals(0, m.reconnects)
        m.interrupted(50, "断线", true); m.interrupted(60, "重试", true)
        m.confirmed(100); m.confirmed(120)
        assertEquals(1, m.reconnects)
        assertTrue(m.describe(120, h).contains("50 毫秒"))
    }
    @Test fun ADB减量不延长断流保护也不能恢复旧确认() {
        start()
        for (i in 1..7) send(i, i*10L)
        assertEquals(20, h.adbInterval(80))
        for (i in 8..13) send(i, i*10L)
        assertEquals(40, h.adbInterval(130))
        assertEquals(LinkHealth.Action.KEEP, h.action(289, true, -1))
        assertEquals(LinkHealth.Action.RELEASE, h.action(290, true, -1))
        assertEquals(10, h.adbInterval(291))
        assertFalse(h.accept(reply(13, 130), 292))
        send(14, 296, Protocol.FLAG_RELEASE)
        assertTrue(h.accept(reply(14, 296), 310))
        assertEquals(10, h.adbInterval(311))
    }

    @Test fun ADB持续高延迟减量并在快速确认后分级恢复() {
        start()
        for (i in 1..13) send(i, i*10L)
        assertTrue(h.accept(reply(1, 10), 135))
        assertEquals(10, h.interval(135))
        assertEquals(40, h.adbInterval(135))
        for (i in 11..16) {
            val now = i*10L + 30
            send(i+3, now)
            assertTrue(h.accept(reply(i, i*10L), now))
            val expected = when (i) { in 11..12 -> 40; in 13..15 -> 20; else -> 10 }
            assertEquals(expected, h.adbInterval(now))
        }
    }

    @Test fun 空闲心跳和备用探测不能触发刚开始操纵时的误切换() {
        start()
        send(1, 20, idle = true)
        assertTrue(h.accept(reply(1, 20), 25))
        // 2 至 14 为备用探测，全局序号跳跃，主通道一直空闲。
        send(15, 125, Protocol.FLAG_THROTTLE_ENGAGED)
        assertEquals(1, h.pending())
        assertEquals(10, h.adbInterval(126))
        assertFalse(h.stalled(126))
        assertFalse(h.stalled(204))
        assertTrue(h.stalled(205))
        assertTrue(h.accept(reply(15, 125), 206))
        assertEquals(0, h.pending())
        assertFalse(h.stalled(310))
    }
}

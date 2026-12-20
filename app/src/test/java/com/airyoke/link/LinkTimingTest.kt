package com.airyoke.link

import org.junit.Assert.*
import org.junit.Test

class LinkTimingTest {
    private val policy = SendPolicy()
    private fun axes(time: Int, sample: Int) = Protocol.State(1, Protocol.FLAG_YOKE_ENABLED,
        0, 0, 0, 0, 0, 0, time, session = 123, sampleAgeMs = time - sample)

    @Test fun 连续操纵固定周期不累加轻微调度误差() {
        policy.sent(axes(100, 90), 100)
        policy.sent(axes(111, 101), 111)
        assertTrue(policy.due(axes(120, 110), 120))
        policy.sent(axes(161, 150), 161)
        assertFalse(policy.due(axes(162, 150), 162))
    }

    @Test fun 传感器新帧可稍微提前但不连续突发() {
        policy.sent(axes(100, 80), 100)
        assertFalse(policy.due(axes(107, 90), 107))
        assertTrue(policy.due(axes(108, 90), 108))
        policy.sent(axes(108, 90), 108)
        assertFalse(policy.due(axes(110, 100), 110))
    }

    @Test fun 旧样本最多多等四毫秒且不影响释放() {
        policy.sent(axes(100, 90), 100)
        assertEquals(4L, policy.waitMs(axes(110, 90), 110))
        assertTrue(policy.due(axes(114, 90), 114))
        assertTrue(policy.due(axes(103, 90).copy(flags = Protocol.FLAG_RELEASE), 103))
    }

    @Test fun 连续提前唤醒不能累积成超频() {
        policy.sent(axes(100, 80), 100)
        policy.sent(axes(108, 90), 108)
        assertFalse(policy.due(axes(116, 100), 116))
        assertTrue(policy.due(axes(118, 100), 118))
    }

    @Test fun 模拟传感器批量到达不产生补帧风暴() {
        var sent = 0
        var lastSent = -50
        var sample = 80
        for (t in 100..60_099) {
            // 以十毫秒为间隔采样，交付时刻在相邻几个周期内抖动。
            val measured = t / 10 * 10 - 10
            if (t % 10 >= (measured / 10 * 7) % 9) sample = measured
            val state = axes(t, sample)
            if (!policy.due(state, t.toLong())) continue
            assertTrue(t - lastSent >= 8)
            policy.sent(state, t.toLong())
            lastSent = t
            sent++
        }
        assertTrue("每分钟实际发送 $sent 帧", sent in 5999..6001)
    }

    @Test fun 蓝牙积压时重要操作仍然立即唤醒() {
        policy.sent(axes(100, 80), 100)
        val state = axes(102, 90)
        assertEquals(38L, policy.waitMs(state, 102, 40))
        for (next in listOf(state.copy(buttons = 0x100), state.copy(rudder = 2),
            state.copy(command = 1, commandId = 4), state.copy(flags = Protocol.FLAG_LINK_PROBE),
            state.copy(flags = Protocol.FLAG_RELEASE), state.copy(buttons = Protocol.BUTTON_AP_DISCONNECT))) {
            assertEquals(0L, policy.waitMs(next, 102, 40))
        }
    }

    @Test fun 新传感器样本到达后不依赖界面心跳() {
        var count = 0
        var repeated = 0
        var lastSample = -1
        var lastSent = -50
        for (time in 100..60_099) {
            val sample = time / 10 * 10 - 10
            val state = axes(time, sample)
            if (!policy.due(state, time.toLong())) continue
            assertTrue(time - lastSent >= 8)
            if (sample == lastSample) repeated++
            lastSample = sample
            lastSent = time
            count++
            policy.sent(state, time.toLong())
        }
        assertEquals(6000, count)
        assertEquals(0, repeated)
    }

    @Test fun 停用体感后恢复空闲保活周期() {
        val idle = axes(10, 0).copy(flags = 0)
        policy.sent(idle, 10)
        assertTrue(policy.idle(idle))
        assertFalse(policy.idle(idle.copy(buttons = 0x100)))
        assertFalse(policy.idle(idle.copy(flags = Protocol.FLAG_RELEASE)))
        assertEquals(180L, policy.waitMs(idle.copy(timestampMs = 30), 30))
    }
}

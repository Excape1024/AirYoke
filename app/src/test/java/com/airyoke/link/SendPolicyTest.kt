package com.airyoke.link

import org.junit.Assert.*
import org.junit.Test

class SendPolicyTest {
    private fun state(flags: Int = 0) = Protocol.State(1, flags, 0, 0, 0, 0, 0, 0, 0)
    @Test fun `关闭操纵后不再维持高频更新`() {
        val policy = SendPolicy(); val idle = state()
        policy.sent(idle, 1000)
        assertFalse(policy.due(idle, 1199)); assertTrue(policy.due(idle, 1200))
    }
    @Test fun `压盘高频更新且不补发旧帧`() {
        val policy = SendPolicy(); val active = state(Protocol.FLAG_YOKE_ENABLED)
        policy.sent(active, 1000)
        assertFalse(policy.due(active, 1009)); assertTrue(policy.due(active, 1010))
        policy.sent(active, 1500); assertFalse(policy.due(active, 1501))
    }
    @Test fun `刹车释放和油门交还不等待周期`() {
        val policy = SendPolicy(); val active = state(Protocol.FLAG_THROTTLE_ENGAGED).copy(buttons = 0x100)
        policy.sent(active, 1000)
        assertTrue(policy.due(active.copy(buttons = 0), 1001))
        assertTrue(policy.due(active.copy(flags = 0), 1001))
    }
    @Test fun `辅助操作等待不超过四十毫秒`() {
        val policy = SendPolicy(); val idle = state(); policy.sent(idle, 1000)
        val command = idle.copy(buttons = 0x4000, aux = 1024)
        assertFalse(policy.due(command, 1039)); assertTrue(policy.due(command, 1040))
    }
    @Test fun `会话采样年龄与确认字段完整往返`() {
        val original = state().copy(session = 123456, sampleAgeMs = 25, controlAgeMs = 30, requestId = 44)
        val bytes = ByteArray(Protocol.STATE_SIZE); Protocol.encodeState(original, bytes)
        assertEquals(original, Protocol.decodeState(bytes, bytes.size))
        val view = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(123456, view.getInt(24)); assertEquals(25, view.getShort(28).toInt())
        assertEquals(30, view.getShort(30).toInt()); assertEquals(44, view.getInt(32))
    }
    @Test fun ADB积压时放慢连续轴但立即交还或响应手动变化() {
        val policy = SendPolicy()
        val active = state(Protocol.FLAG_THROTTLE_ENGAGED).copy(buttons = 0x100)
        policy.sent(active, 1000)
        assertEquals(39L, policy.waitMs(active, 1001, 40))
        for (changed in listOf(active.copy(flags = Protocol.FLAG_RELEASE),
                active.copy(flags = 0), active.copy(buttons = 0), active.copy(throttle = 100),
                active.copy(command = 1), active.copy(rudder = 500)))
            assertEquals(0L, policy.waitMs(changed, 1001, 40))
        policy.sent(state(), 1100)
        assertEquals(199L, policy.waitMs(state(), 1101, 40))
    }
}

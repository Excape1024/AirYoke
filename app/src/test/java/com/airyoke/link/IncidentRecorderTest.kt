package com.airyoke.link

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class IncidentRecorderTest {
    @get:Rule val temp = TemporaryFolder()

    private val state = Protocol.State(1, 0x84, 0, 0, 0, 16384, 0, 0, 420,
        session = 1789243991, controlAgeMs = 7)
    private val telemetry = Protocol.Telemetry(21, 120f, 900f, 5f, 2f, 1f, -240f, true, 2, false,
        100, .48f, 0f, false, systemFlags = 1, aircraft = 4, engineFlags = 7, throttlePos2 = .52f,
        n1Left = 66f, n1Right = 67f, engineAgeMs = 20, ackSession = state.session, ackSeq = 3)
    private fun waitFor(recorder: IncidentRecorder) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (recorder.pendingWrites > 0 && System.nanoTime() < deadline) Thread.sleep(5)
        assertEquals(0, recorder.pendingWrites)
    }
    private fun File.files(ext: String) = listFiles()!!.filter { it.extension == ext }

    @Test fun 只保留前后三十秒与十五秒并合并多次触发() {
        val dir = temp.newFolder()
        val recorder = IncidentRecorder(dir)
        for (now in 0L..51_000L step 10L) {
            if (now == 35_000L) recorder.trigger(now, "主通道断开")
            if (now == 35_120L) recorder.trigger(now, "蓝牙接替")
            if (now == 35_130L) repeat(100) { recorder.trigger(now, "紧随事件") }
            recorder.sample(now, if (now < 35_120L) "ADB_REVERSE_TCP" else "BLUETOOTH",
                state.copy(seq = now.toInt(), timestampMs = now.toInt()), telemetry.copy(seq = now.toInt()), 14, 1)
        }
        recorder.close()
        waitFor(recorder)
        assertEquals(0, recorder.droppedReports)
        val rows = dir.files("csv").single().readLines()
        val fields = rows.first().split(',')
        assertEquals(2252, rows.size)
        assertEquals("-30000", rows[1].substringBefore(','))
        assertEquals("15000", rows.last().substringBefore(','))
        val row = fields.zip(rows[1501].split(',')).toMap()
        assertEquals("35000", row["seq"])
        assertEquals("35000", row["timestamp_ms"])
        assertEquals("3", row["ack_seq"])
        assertEquals("48.0", row["lever_left_pct"])
        assertEquals("ADB", row["channel"])
        assertTrue(row["throttle_target_pct"]!!.toFloat() in 50f..51f)
        assertEquals("67.0", row["n1_right_pct"])
        assertEquals("900.0", row["altitude_ft"])
        assertTrue(rows.none { it.contains(state.session.toString()) })
        val report = dir.files("txt").single().readText()
        assertTrue(report.contains("120 毫秒  蓝牙接替"))
        assertTrue(report.contains("38 次触发"))
        assertTrue(report.contains("UTC"))
    }

    @Test fun 停顿后及时封存并在关闭时清空旧记录() {
        val dir = temp.newFolder()
        val recorder = IncidentRecorder(dir)
        recorder.sample(0, "ADB", state, telemetry)
        recorder.trigger(30_000, "通信中断")
        recorder.sample(65_000, "NONE", null, null)
        recorder.close()
        waitFor(recorder)
        assertEquals(2, dir.files("csv").single().readLines().size)
        recorder.sample(65_030, "蓝牙", state, telemetry)
        recorder.trigger(65_040, "提前结束")
        recorder.close()
        recorder.close()
        waitFor(recorder)
        assertEquals(2, dir.files("txt").size)
        assertEquals(1, dir.files("txt").count { it.readText().contains("退出时提前保存") })
        assertTrue(dir.files("csv").all { it.readLines().size == 2 })
    }

    @Test fun 不泄漏设备地址也不将过期遥测写成零() {
        val dir = temp.newFolder()
        val recorder = IncidentRecorder(dir)
        recorder.sample(0, "=cmd", state, telemetry)
        recorder.sample(480, "192.0.2.10", state.copy(flags = Protocol.FLAG_LINK_PROBE), telemetry)
        recorder.trigger(480, "192.0.2.10\n错误")
        recorder.close()
        waitFor(recorder)
        val rows = dir.files("csv").single().readLines()
        val row = rows.first().split(',').zip(rows.last().split(',')).toMap()
        assertEquals("未知", row["channel"])
        assertEquals("", row["throttle_target_pct"])
        assertEquals("", row["lever_right_pct"])
        assertEquals("", row["n1_left_pct"])
        assertTrue(dir.listFiles()!!.none { it.readText().contains("192.0.2.10") || it.readText().contains("=cmd") })
    }

    @Test fun 存储不可用时丢弃报告且后续事件可恢复() {
        val dir = temp.newFile()
        val recorder = IncidentRecorder(dir)
        recorder.trigger(20, "故障")
        recorder.close()
        waitFor(recorder)
        assertEquals(1, recorder.droppedReports)
        assertTrue(dir.delete())
        recorder.trigger(25, "恢复后")
        recorder.close()
        waitFor(recorder)
        assertTrue(dir.files("txt").single().readText().contains("恢复后"))
        val disabled = IncidentRecorder(null)
        disabled.sample(0, "NONE", null, null)
        disabled.trigger(0, "停用")
        disabled.close()
        assertEquals(0, disabled.pendingWrites)
    }

    @Test fun 仅清理自己的旧报告并同时限制容量与对数() {
        val dir = temp.newFolder()
        val keep = File(dir, "AirYoke-Phone-note.csv").apply { writeText("保留") }
        for (id in 1..24) {
            val stem = "AirYoke-Phone-20261215T180000000Z-" + id.toString().padStart(8, '0')
            File(dir, "$stem.txt").apply { writeText("test"); setLastModified(1000L * id) }
            File(dir, "$stem.csv").apply {
                if (id == 24) java.io.RandomAccessFile(this, "rw").use { it.setLength(17L * 1024 * 1024) }
                else writeText("test")
                setLastModified(1000L * id)
            }
        }
        val recorder = IncidentRecorder(dir)
        recorder.trigger(0, "新报告")
        recorder.close()
        waitFor(recorder)
        assertEquals(20, dir.files("txt").size)
        assertTrue(dir.files("txt").all { File(dir, it.nameWithoutExtension + ".csv").isFile })
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= 16L * 1024 * 1024)
        assertEquals("保留", keep.readText())
    }
}

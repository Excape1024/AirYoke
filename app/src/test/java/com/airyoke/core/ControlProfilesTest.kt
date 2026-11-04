package com.airyoke.core

import org.junit.Assert.*
import org.junit.Test

class ControlProfilesTest {
    private class MemoryStorage : ProfileStorage {
        val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(values: Map<String, String>) { this.values.putAll(values) }
    }
    @Test fun `标准保留当前手感 三档输出逐渐增强且保留反转`() {
        assertEquals(AxisMapping(inverted = true), AxisPreset.STANDARD.mapping(true))
        val outputs = AxisPreset.entries.map { it.mapping(false).apply(8f) }
        assertTrue(outputs[0] < outputs[1] && outputs[1] < outputs[2])
        AxisPreset.entries.forEach { assertTrue(it.mapping(true).inverted) }
    }
    @Test fun `所有预设单调有界并达到满舵`() {
        AxisPreset.entries.forEach { preset ->
            val mapping = preset.mapping(false)
            var previous = -1f
            for (step in -180..180) {
                val output = mapping.apply(step / 2f)
                assertTrue(output in -1f..1f && output >= previous)
                previous = output
            }
            assertEquals(1f, mapping.apply(preset.angle), .0001f)
            assertEquals(0f, mapping.apply(preset.deadzone), .0001f)
        }
    }
    @Test fun `非法持久化参数恢复有效范围`() {
        val storage = MemoryStorage()
        storage.values["1.hand.aileron"] = "NaN,Infinity,-4,true"
        val axis = ControlProfiles(storage, ControlProfile()).load(ProfileKey(1, "hand")).aileron
        assertEquals(2f, axis.deadzoneDeg, 0f)
        assertEquals(25f, axis.maxAngleDeg, 0f)
        assertEquals(0f, axis.expo, 0f)
        assertTrue(axis.apply(12f).isFinite())
    }
    @Test fun `旧版反转配置迁移且两轴独立保存`() {
        val storage = MemoryStorage()
        val legacy = ControlProfile(AxisMapping(inverted = false), AxisMapping(inverted = true))
        val repository = ControlProfiles(storage, legacy)
        val draft = ProfileDraft(repository, 1)
        assertEquals(legacy, draft.profile)
        draft.profile = draft.profile.copy(aileron = AxisPreset.QUICK.mapping(false))
        draft.save()
        val restored = ProfileDraft(ControlProfiles(storage, legacy), 1)
        assertEquals(AxisPreset.QUICK.mapping(false), restored.profile.aileron)
        assertEquals(legacy.elevator, restored.profile.elevator)
    }
    @Test fun `机模和握持互不覆盖 重启恢复选择`() {
        val storage = MemoryStorage()
        val repository = ControlProfiles(storage, ControlProfile())
        val draft = ProfileDraft(repository, 1)
        val soft = ControlProfile(AxisPreset.SOFT.mapping(true), AxisPreset.QUICK.mapping(false))
        draft.profile = soft
        draft.selectGrip("stand")
        assertEquals(ControlProfile(), draft.profile)
        draft.profile = soft.copy(elevator = AxisPreset.SOFT.mapping(false))
        draft.selectAircraft(2)
        assertEquals(ControlProfile(), draft.profile)
        draft.save()
        val first = ProfileDraft(repository, 1)
        assertEquals("stand", first.key.grip)
        assertEquals(AxisPreset.SOFT.mapping(false), first.profile.elevator)
        first.selectGrip("hand")
        assertEquals(soft, first.profile)
    }
    @Test fun `取消草稿不写入 新增配置和切换保留草稿`() {
        val storage = MemoryStorage()
        val repository = ControlProfiles(storage, ControlProfile())
        val draft = ProfileDraft(repository, 1)
        draft.profile = ControlProfile(aileron = AxisPreset.SOFT.mapping(true))
        assertTrue(draft.addGrip("沙发握持"))
        assertFalse(draft.addGrip("沙发握持"))
        assertFalse(draft.addGrip("\n"))
        draft.selectGrip("hand")
        assertEquals(AxisPreset.SOFT.mapping(true), draft.profile.aileron)
        assertTrue(storage.values.isEmpty())
        draft.save()
        assertTrue(repository.grips().any { it.name == "沙发握持" })
    }
    @Test fun `自定义数值和预设识别一致`() {
        assertEquals(AxisPreset.STANDARD, AxisPreset.matching(AxisMapping(inverted = false)))
        assertNull(AxisPreset.matching(AxisMapping(expo = .37f)))
        val axis = AxisMapping(-5f, 2f, 2f).validated()
        assertEquals(0f, axis.deadzoneDeg, 0f)
        assertEquals(10f, axis.maxAngleDeg, 0f)
        assertEquals(1f, axis.expo, 0f)
    }
}

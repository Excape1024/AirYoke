package com.airyoke.core

/** 三套手感预设；方向反转独立保存，选择预设不会改变方向。 */
enum class AxisPreset(val title: String, val angle: Float, val deadzone: Float, val curve: Float) {
    SOFT("柔和", 35f, 3f, .6f), STANDARD("标准", 25f, 2f, .3f), QUICK("灵敏", 15f, 1f, .15f);
    fun mapping(inverted: Boolean) = AxisMapping(deadzone, angle, curve, inverted)
    companion object {
        fun matching(mapping: AxisMapping) = entries.firstOrNull { it.mapping(mapping.inverted) == mapping }
    }
}

/** 参数范围保证死区始终小于满舵角。 */
fun AxisMapping.validated() = copy(
    deadzoneDeg = if (deadzoneDeg.isFinite()) deadzoneDeg.coerceIn(0f, 5f) else 2f,
    maxAngleDeg = if (maxAngleDeg.isFinite()) maxAngleDeg.coerceIn(10f, 45f) else 25f,
    expo = if (expo.isFinite()) expo.coerceIn(0f, 1f) else .3f,
)

data class ControlProfile(
    val aileron: AxisMapping = AxisMapping(inverted = true),
    val elevator: AxisMapping = AxisMapping(inverted = true),
)
data class GripProfile(val id: String, val name: String)
data class ProfileKey(val aircraft: Int, val grip: String)

/** 一次写入提交整个草稿，取消设置不触碰持久化数据。 */
interface ProfileStorage {
    fun read(key: String): String?
    fun write(values: Map<String, String>)
}

class ControlProfiles(private val storage: ProfileStorage, private val legacy: ControlProfile) {
    fun grips(): List<GripProfile> {
        val builtins = listOf(GripProfile("hand", "横握"), GripProfile("stand", "支架"))
        val custom = storage.read("grips").orEmpty().lineSequence().mapNotNull {
            val parts = it.split('\t')
            if (parts.size == 2 && parts[0].matches(Regex("[a-zA-Z0-9-]+")) &&
                parts[1].isNotBlank() && parts[1].length <= 24) GripProfile(parts[0], parts[1]) else null
        }
        return (builtins + custom).distinctBy { it.id }
    }
    fun selected(aircraft: Int): String = storage.read("selected.$aircraft")
        ?.takeIf { id -> grips().any { it.id == id } } ?: "hand"

    fun load(key: ProfileKey): ControlProfile {
        fun axis(name: String, fallback: AxisMapping): AxisMapping {
            val fields = storage.read("${key.aircraft}.${key.grip}.$name")?.split(',') ?: return fallback.validated()
            if (fields.size != 4) return fallback.validated()
            return AxisMapping(
                fields[0].toFloatOrNull() ?: fallback.deadzoneDeg,
                fields[1].toFloatOrNull() ?: fallback.maxAngleDeg,
                fields[2].toFloatOrNull() ?: fallback.expo,
                fields[3].toBooleanStrictOrNull() ?: fallback.inverted,
            ).validated()
        }
        return ControlProfile(axis("aileron", legacy.aileron), axis("elevator", legacy.elevator))
    }

    fun save(grips: List<GripProfile>, profiles: Map<ProfileKey, ControlProfile>, selections: Map<Int, String>) {
        require(grips.distinctBy { it.id }.size == grips.size) { "握持配置编号重复" }
        require(grips.all { it.id.matches(Regex("[a-zA-Z0-9-]+")) && it.name.isNotBlank() &&
            it.name.length <= 24 && it.name.none { ch -> ch == '\t' || ch == '\n' || ch == '\r' } }) { "握持配置名称无效" }
        require(selections.values.all { id -> grips.any { it.id == id } }) { "握持配置不存在" }
        require(profiles.keys.all { key -> grips.any { it.id == key.grip } }) { "握持配置不存在" }
        val values = mutableMapOf("grips" to grips.filter { it.id != "hand" && it.id != "stand" }
            .joinToString("\n") { "${it.id}\t${it.name}" })
        selections.forEach { (aircraft, grip) -> values["selected.$aircraft"] = grip }
        profiles.forEach { (key, profile) ->
            fun put(name: String, input: AxisMapping) {
                val axis = input.validated()
                values["${key.aircraft}.${key.grip}.$name"] =
                    "${axis.deadzoneDeg},${axis.maxAngleDeg},${axis.expo},${axis.inverted}"
            }
            put("aileron", profile.aileron); put("elevator", profile.elevator)
        }
        storage.write(values)
    }
}

/** 所有设置先进入草稿；切换机模、握持方式也不会丢失当前修改。 */
class ProfileDraft(private val repository: ControlProfiles, aircraft: Int) {
    val grips = repository.grips().toMutableList()
    private val profiles = mutableMapOf<ProfileKey, ControlProfile>()
    private val selections = mutableMapOf<Int, String>()
    var key = ProfileKey(aircraft, repository.selected(aircraft))
        private set
    var profile: ControlProfile
        get() = profiles.getOrPut(key) { repository.load(key) }
        set(value) { profiles[key] = value }
    fun selectAircraft(aircraft: Int) {
        key = ProfileKey(aircraft, selections[aircraft] ?: repository.selected(aircraft))
    }
    fun selectGrip(id: String) {
        require(grips.any { it.id == id }) { "握持配置不存在" }
        key = key.copy(grip = id)
        selections[key.aircraft] = id
    }
    fun addGrip(name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > 24 || clean.any { it == '\t' || it == '\n' || it == '\r' } ||
            grips.any { it.name == clean }) return false
        val grip = GripProfile(java.util.UUID.randomUUID().toString(), clean)
        grips.add(grip); selectGrip(grip.id)
        return true
    }
    fun save() {
        selections[key.aircraft] = key.grip
        repository.save(grips, profiles, selections)
    }
}

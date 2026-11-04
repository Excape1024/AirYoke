package com.airyoke.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.os.Handler
import android.os.HandlerThread
import android.util.Log

/**
 * 采集手机姿态，输出旋转矩阵。
 *
 * ## 为什么用 [Sensor.TYPE_GAME_ROTATION_VECTOR] 而不是 [Sensor.TYPE_ROTATION_VECTOR]
 *
 * |                  | 融合来源        | 磁干扰 | 偏航漂移 | 俯仰/滚转 |
 * |------------------|-----------------|--------|----------|-----------|
 * | ROTATION_VECTOR  | 陀螺+加速度+磁力计 | 敏感   | 无       | 准        |
 * | GAME_ROTATION_VECTOR | 陀螺+加速度   | 免疫   | 有       | 一样准    |
 *
 * 本 App **只使用俯仰和滚转**（方向舵与油门走屏幕滑条），而这两个角由重力确定，
 * 与磁力计无关。于是游戏版严格更优：完全免疫室内磁干扰，而它唯一的缺点（偏航漂移）
 * 恰好是我们不用的那个量。
 *
 * ## 传感器速率
 *
 * 独立线程请求 100Hz，并关闭批处理；实际速率取决于传感器与系统调度。
 * 回调附带硬件样本时间，发送端可拒绝过期姿态，不用重复旧样本伪装高频采样。
 */
class AttitudeProvider(
    context: Context,
    /** 收到新的旋转矩阵时回调。**注意：数组会被复用，回调内必须立即消费或自行复制。** */
    private val onRotationMatrix: (FloatArray, Long) -> Unit,
) : SensorEventListener {

    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    private val sensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    /** 实际选中的传感器类型，用于在界面上如实显示来源。 */
    val sensorType: Int? get() = sensor?.type

    val isAvailable: Boolean get() = sensor != null

    /** 复用的旋转矩阵缓冲，避免每帧分配。回调出去的就是它。 */
    private val rotationMatrix = FloatArray(9)

    // ---- 实际采样率统计：用来发现"麦克风隐私开关强制限速"这类问题 ----

    private var sampleCount = 0
    private var windowStartMs = 0L
    @Volatile
    var measuredHz: Float = 0f
        private set

    /** 是否已注册。重复注册会让同一份事件被投递多次。 */
    private var registered = false
    private var worker: HandlerThread? = null

    fun start() {
        if (registered) return

        val target = sensor ?: run {
            Log.w(TAG, "设备没有旋转矢量传感器，无法采集姿态")
            return
        }
        val thread = HandlerThread("attitude-sampling").also { it.start() }
        worker = thread
        // 请求 100Hz，实际频率以统计为准；零批处理延迟。
        registered = sensorManager.registerListener(this, target, 10_000, 0, Handler(thread.looper))
        if (!registered) { thread.quitSafely(); worker = null; Log.e(TAG, "姿态传感器注册失败") }
        sampleCount = 0
        windowStartMs = SystemClock.elapsedRealtime()
    }

    fun stop() {
        if (!registered) return
        sensorManager.unregisterListener(this)
        registered = false
        worker?.quitSafely(); worker = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
        onRotationMatrix(rotationMatrix, event.timestamp / 1_000_000)
        updateRateStats()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // 精度变化不影响俯仰/滚转：这两个角靠重力定，不依赖磁力计。
    }

    private fun updateRateStats() {
        val now = SystemClock.elapsedRealtime()
        sampleCount++
        val elapsed = now - windowStartMs
        if (elapsed >= RATE_WINDOW_MS) {
            measuredHz = sampleCount * 1000f / elapsed
            sampleCount = 0
            windowStartMs = now
        }
    }

    private companion object {
        const val TAG = "AttitudeProvider"
        const val RATE_WINDOW_MS = 1000L
    }
}

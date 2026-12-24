package com.restim.mobile.sensor

import com.restim.mobile.math.Clock
import com.restim.mobile.math.clip
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * 传给传感器节点的驱动参数，对应原版 SensorsWidget.process 中的参数字典：
 * 三相/A-B：{'volume', 'alpha', 'beta'}；四相：{'volume', 'e1'..'e4'}。
 */
class SensorParameters(
    var volume: Double,
    val includePosition: Boolean = false,
    val includeElectrodes: Boolean = false,
) {
    var alpha: Double = 0.0
    var beta: Double = 0.0
    val e: DoubleArray = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
}

/** 传感器节点基类，对应原版 SensorNodeInterface 与各节点 widget。 */
abstract class SensorNode(val id: String) {
    @Volatile
    var enabled: Boolean = false

    open fun onImu(data: ImuData) {}
    open fun onAs5311(data: As5311Data) {}
    open fun onPressure(data: PressureData, dt: Double) {}

    abstract fun process(params: SensorParameters)
}

/** 通用“阈值/阈值范围/音量变化%”映射，返回 [0,1] 的音量修正系数。 */
private fun volumeAdjustment(
    value: Double,
    threshold: Double,
    range: Double,
    volumeChangePercent: Double,
): Double {
    val xp = doubleArrayOf(threshold, threshold + range)
    val yp = if (volumeChangePercent >= 0.0) {
        doubleArrayOf(1.0 - volumeChangePercent / 100.0, 1.0)
    } else {
        doubleArrayOf(1.0, 1.0 + volumeChangePercent / 100.0)
    }
    return clip(numpyInterp(value, xp, yp), 0.0, 1.0)
}

/** IMU：髋部推顶（原版 IMUHipThrustNode，位移 -> alpha 偏移，速度/位置 -> 音量修正）。 */
class ImuHipThrustNode : SensorNode("imu_hipthrust") {
    @Volatile var position: Double = 0.020
    @Volatile var alpha: Double = 0.2
    @Volatile var positionVolume: Double = 0.0
    @Volatile var velocity: Double = 0.2
    @Volatile var velocityVolume: Double = 0.0

    private val filter = ImuForwardPositionFilter(LSM6DSOX_SAMPLERATE_HZ)

    val forwardPosition: Double get() = filter.forwardPosition
    val forwardVelocity: Double get() = filter.forwardVelocity

    override fun onImu(data: ImuData) {
        if (!enabled) return
        filter.update(data)
    }

    override fun process(params: SensorParameters) {
        val velocityAmp = velocity
        val velAdjust = clip(
            numpyInterp(
                abs(filter.forwardVelocity),
                doubleArrayOf(0.0, velocityAmp),
                if (velocityVolume >= 0.0) {
                    doubleArrayOf(1.0 - velocityVolume / 100.0, 1.0)
                } else {
                    doubleArrayOf(1.0, 1.0 + velocityVolume / 100.0)
                },
            ),
            0.0,
            1.0,
        )
        params.volume *= velAdjust

        val posAmp = position
        if (posAmp != 0.0 && positionVolume != 0.0) {
            val yp = if (positionVolume >= 0.0) {
                doubleArrayOf(1.0 - 2.0 * positionVolume / 100.0, 1.0)
            } else {
                doubleArrayOf(1.0, 1.0 + 2.0 * positionVolume / 100.0)
            }
            val adjustment = clip(
                numpyInterp(filter.forwardPosition, doubleArrayOf(-posAmp, posAmp), yp),
                0.0,
                1.0,
            )
            params.volume *= adjustment
        }

        if (alpha != 0.0 && posAmp != 0.0) {
            val diff = clip(filter.forwardPosition / posAmp, -1.0, 1.0)
            val change = diff * alpha
            if (params.includePosition) {
                params.alpha += change
            }
            if (params.includeElectrodes) {
                params.e[3] += change
            }
        }
    }
}

/** IMU：陀螺仪抖动/旋转 -> 音量修正（原版 IMUVelocityNode）。 */
class ImuVelocityNode : SensorNode("imu_velocity") {
    @Volatile var threshold: Double = 10.0
    @Volatile var range: Double = 30.0
    @Volatile var volumeChange: Double = 5.0
    @Volatile var decay: Double = 0.5

    @Volatile var value: Double = 0.0
        private set
    private var lastUpdate: Double = Clock.now()

    override fun onImu(data: ImuData) {
        if (!enabled) return
        val now = Clock.now()
        var dt = now - lastUpdate
        if (dt < 0.0) dt = 0.0
        val alpha = if (decay > 0.0) exp(-dt / decay) else 1.0
        lastUpdate = now

        var newValue = abs(data.gyrX) + abs(data.gyrY) + abs(data.gyrZ)
        newValue = newValue / PI * 180.0
        value += (newValue - value) * (1.0 - alpha)
    }

    override fun process(params: SensorParameters) {
        params.volume *= volumeAdjustment(value, threshold, range, volumeChange)
    }
}

/** AS5311：绝对位置（带峰值包络衰减）-> 音量修正（原版 AS5311AbsoluteSensorNode）。 */
class As5311AbsoluteNode : SensorNode("as5311_absolute") {
    @Volatile var threshold: Double = 0.006
    @Volatile var range: Double = 0.001
    @Volatile var volumeChange: Double = -5.0
    @Volatile var decay: Double = 4.0

    @Volatile var position: Double = 0.0
        private set
    @Volatile var decayedPosition: Double = 0.0
        private set
    private var lastUpdate: Double = Clock.now()

    override fun onAs5311(data: As5311Data) {
        if (!enabled) return
        val now = Clock.now()
        var dt = now - lastUpdate
        if (dt < 0.0) dt = 0.0
        val alpha = if (decay > 0.0) exp(-dt / decay) else 1.0
        lastUpdate = now

        position = data.x
        decayedPosition = max(decayedPosition, position)
        decayedPosition += (position - decayedPosition) * (1.0 - alpha)
    }

    override fun process(params: SensorParameters) {
        params.volume *= volumeAdjustment(decayedPosition, threshold, range, volumeChange)
    }
}

/** AS5311：高通滤波后的位置变化 -> 音量修正（原版 AS5311HighPassNode，截止 0.1Hz@50Hz）。 */
class As5311HighPassNode : SensorNode("as5311_highpass") {
    @Volatile var threshold: Double = 0.0001
    @Volatile var range: Double = 0.001
    @Volatile var volumeChange: Double = 5.0
    @Volatile var absolute: Boolean = false

    @Volatile var positionFiltered: Double = 0.0
        private set
    private val filter = HighPass(0.1, 50.0)

    override fun onAs5311(data: As5311Data) {
        if (!enabled) return
        var value = filter.update(data.x)
        if (absolute) value = abs(value)
        positionFiltered = value
    }

    override fun process(params: SensorParameters) {
        params.volume *= volumeAdjustment(positionFiltered, threshold, range, volumeChange)
    }
}

/** AS5311：速度（位置差分）-> 音量修正（原版 AS5311VelocitySensorNode）。 */
class As5311VelocityNode : SensorNode("as5311_velocity") {
    @Volatile var threshold: Double = 0.006
    @Volatile var range: Double = 0.001
    @Volatile var volumeChange: Double = 5.0
    @Volatile var decay: Double = 0.5
    @Volatile var absolute: Boolean = false

    @Volatile var velocity: Double = 0.0
        private set
    private var lastPosition: Double = 0.0
    private var lastUpdate: Double = Clock.now()

    override fun onAs5311(data: As5311Data) {
        if (!enabled) return
        val now = Clock.now()
        var dt = now - lastUpdate
        if (dt < 0.0) dt = 0.0
        val alpha = if (decay > 0.0) exp(-dt / decay) else 1.0
        lastUpdate = now

        var velo = (data.x - lastPosition) / max(0.001, dt)
        lastPosition = data.x
        if (absolute) velo = abs(velo)
        velocity += (velo - velocity) * (1.0 - alpha)
    }

    override fun process(params: SensorParameters) {
        params.volume *= volumeAdjustment(velocity, threshold, range, volumeChange)
    }
}

/** 压力：绝对值 -> 音量修正（原版 PressureAbsoluteSensorNode）。 */
class PressureAbsoluteNode : SensorNode("pressure_absolute") {
    @Volatile var threshold: Double = 100000.0
    @Volatile var range: Double = 10000.0
    @Volatile var volumeChange: Double = 0.0

    @Volatile var pressure: Double = 0.0
        private set

    override fun onPressure(data: PressureData, dt: Double) {
        if (!enabled) return
        pressure = data.pressure
    }

    override fun process(params: SensorParameters) {
        params.volume *= volumeAdjustment(pressure, threshold, range, volumeChange)
    }
}

/** 压力：Edge-o-Matic 3000 depletion 模式 -> 音量修正（原版 PressureDepletionSensorNode）。 */
class PressureDepletionNode : SensorNode("pressure_depletion") {
    @Volatile var arousalThreshold: Double = 1300.0
    @Volatile var rampTime: Double = 30.0
    @Volatile var startVolume: Double = 70.0

    private val eom = EomController()

    val outputSpeed: Double get() = eom.speed
    val arousal: Double get() = eom.arousal

    override fun onPressure(data: PressureData, dt: Double) {
        if (!enabled) return
        eom.minSpeed = startVolume / 100.0
        eom.rampTime = rampTime
        // 原版节点写入了不存在的 sensitivity_threshold 属性，导致阈值不生效；此处修正为真实阈值。
        eom.arousalThreshold = arousalThreshold
        eom.update(data.pressure, dt)
    }

    override fun process(params: SensorParameters) {
        params.volume *= clip(eom.speed, 0.0, 1.0)
    }
}

/**
 * 传感器管理器：持有全部节点，负责数据分发、节点处理顺序与抑制逻辑。
 * 所有方法都在引擎线程上调用。
 */
class SensorManager {
    val hipThrust = ImuHipThrustNode()
    val imuVelocity = ImuVelocityNode()
    val as5311Absolute = As5311AbsoluteNode()
    val as5311HighPass = As5311HighPassNode()
    val as5311Velocity = As5311VelocityNode()
    val pressureAbsolute = PressureAbsoluteNode()
    val pressureDepletion = PressureDepletionNode()

    /** 节点处理顺序与原版树结构一致。 */
    val nodes: List<SensorNode> = listOf(
        hipThrust,
        imuVelocity,
        as5311Absolute,
        as5311HighPass,
        as5311Velocity,
        pressureAbsolute,
        pressureDepletion,
    )

    @Volatile
    var lastPressurePa: Double = 0.0
        private set

    fun onImu(data: ImuData) {
        for (node in nodes) node.onImu(data)
    }

    fun onAs5311(data: As5311Data) {
        for (node in nodes) node.onAs5311(data)
    }

    fun onPressure(data: PressureData, dt: Double = 1.0 / 50.0) {
        lastPressurePa = data.pressure
        for (node in nodes) node.onPressure(data, dt)
    }

    fun reset() {
        lastPressurePa = 0.0
    }

    /**
     * 按原版 SensorsWidget.process 处理参数字典：
     * 依次执行已启用节点，并按 sensor suppression 缩减音量下调的幅度。
     */
    fun process(params: SensorParameters, suppressionIn: Double) {
        val suppression = clip(suppressionIn, 0.0, 1.0)
        for (node in nodes) {
            if (!node.enabled) continue
            if (suppression > 0.0) {
                val volumeBefore = params.volume
                node.process(params)
                if (volumeBefore > 0.0) {
                    val adjustment = params.volume / volumeBefore
                    val suppressedAdjustment = adjustment + (1.0 - adjustment) * suppression
                    params.volume = volumeBefore * suppressedAdjustment
                }
            } else {
                node.process(params)
            }
        }
    }

    fun live(suppression: Double): SensorLive = SensorLive(
        imuPosition = hipThrust.forwardPosition,
        imuVelocity = hipThrust.forwardVelocity,
        imuGyroDps = imuVelocity.value,
        as5311Position = as5311Absolute.position,
        as5311Decayed = as5311Absolute.decayedPosition,
        as5311HighPass = as5311HighPass.positionFiltered,
        as5311Velocity = as5311Velocity.velocity,
        pressurePa = lastPressurePa,
        eomSpeedPercent = pressureDepletion.outputSpeed * 100.0,
        eomArousalPa = pressureDepletion.arousal,
        suppression = clip(suppression, 0.0, 1.0),
    )
}

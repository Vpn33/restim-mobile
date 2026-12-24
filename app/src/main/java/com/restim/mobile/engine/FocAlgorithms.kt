package com.restim.mobile.engine

import com.restim.mobile.math.Clock
import com.restim.mobile.math.Limits
import com.restim.mobile.math.PulseFrequencyCalibration
import com.restim.mobile.math.TauCalibration
import com.restim.mobile.math.ThreePhasePosition
import com.restim.mobile.math.burstGapFrequencyToPulseFrequency
import com.restim.mobile.math.clip
import com.restim.mobile.math.udLrToIntensityRatio
import com.restim.mobile.proto.AxisType
import com.restim.mobile.sensor.SensorManager
import com.restim.mobile.sensor.SensorParameters
import kotlin.math.log10
import kotlin.math.pow

/** 远程生成算法接口（原版 RemoteGenerationAlgorithm）。 */
interface FocAlgorithm {
    fun outputs(): Int
    fun parameterDict(): Map<Int, Double>
}

private fun baseVolume(axes: EngineAxes, t: Double): Double {
    return clip(axes.masterVolume.lastValue(), 0.0, 1.0) *
        clip(axes.apiVolume.interpolate(t), 0.0, 1.0) *
        clip(axes.inactivityVolume.lastValue(), 0.0, 1.0) *
        clip(axes.externalVolume.interpolate(t), 0.0, 1.0)
}

private fun maxCarrierFrequency(config: DeviceConfig): Double =
    clip(Limits.CARRIER_FREQUENCY_FOC_MAX, config.minFrequency, config.maxFrequency)

private fun minCarrierFrequency(config: DeviceConfig): Double =
    clip(Limits.CARRIER_FREQUENCY_FOC_MIN, config.minFrequency, config.maxFrequency)

/** 计算最终脉冲频率（对应原版 3/4 相算法中的 burst-gap 处理）。 */
private fun effectivePulseFrequency(
    axes: EngineAxes,
    carrierFrequency: Double,
    pulseFrequencyInput: Double,
    pulseWidthInput: Double,
): Double {
    val pulseFrequency = clip(pulseFrequencyInput, Limits.PULSE_FREQUENCY_MIN, Limits.PULSE_FREQUENCY_MAX)
    val pulseWidth = clip(pulseWidthInput, Limits.PULSE_WIDTH_MIN, Limits.PULSE_WIDTH_MAX)
    val pulseWidthInS = clip(pulseWidth / carrierFrequency, Double.NEGATIVE_INFINITY, Limits.PULSE_DURATION_MAX)
    val pauseWidthInS = if (axes.enableBurstGap.lastValue() > 0.5) {
        clip(1.0 / pulseFrequency, Limits.INTER_PULSE_INTERVAL_MIN, Limits.INTER_PULSE_INTERVAL_MAX)
    } else {
        clip(
            1.0 / pulseFrequency - pulseWidthInS,
            Limits.INTER_PULSE_INTERVAL_MIN,
            Limits.INTER_PULSE_INTERVAL_MAX,
        )
    }
    return 1.0 / (pulseWidthInS + pauseWidthInS)
}

/** 三相校准 -> 发往设备的 dB 强度与中心降低比例。 */
private fun threePhaseCalibration(axes: EngineAxes, t: Double): DoubleArray {
    val ud = axes.calNeutral.interpolate(t)
    val lr = axes.calRight.interpolate(t)
    val intensities = udLrToIntensityRatio(ud, lr)
    val out = DoubleArray(4)
    for (i in 0..2) {
        out[i] = if (intensities[i] > 0.0) 10.0 * log10(intensities[i]) else 0.0
    }
    out[3] = 1.0 - 10.0.pow(axes.calCenter.interpolate(t) / 10.0)
    return out
}

/** FOC-Stim 三相脉冲算法（原版 device/focstim/threephase_algorithm.py）。 */
class ThreePhaseFocAlgorithm(
    private val axes: EngineAxes,
    private val config: DeviceConfig,
    private val sensors: SensorManager? = null,
) : FocAlgorithm {
    private val position = axes.threePhasePosition()

    override fun outputs(): Int = 3

    override fun parameterDict(): Map<Int, Double> {
        val t = Clock.now()
        var volume = baseVolume(axes, t)

        val maximumFrequency = maxCarrierFrequency(config)
        val minimumFrequency = minCarrierFrequency(config)
        val tau = axes.tau.lastValue() * 1e-6

        val carrierFrequency = clip(
            axes.carrierFrequency.interpolate(t), minimumFrequency, maximumFrequency
        )
        val carrierCalibration = TauCalibration.deratingFactor(maximumFrequency, carrierFrequency, tau)
        volume *= clip(carrierCalibration, 0.0, 1.0)

        val pulseFrequency = effectivePulseFrequency(
            axes,
            carrierFrequency,
            axes.pulseFrequency.interpolate(t),
            axes.pulseWidth.interpolate(t),
        )

        if (axes.enablePulseFreqAdjust.lastValue() > 0.5) {
            volume *= clip(PulseFrequencyCalibration.scale(pulseFrequency), 0.0, 1.0)
        }

        // 与原版 threephase_algorithm.py 一致：先让传感器修改原始位置与音量，再做位置变换
        var alpha = axes.alpha.interpolate(t)
        var beta = axes.beta.interpolate(t)
        val sensorManager = sensors
        if (sensorManager != null) {
            val sp = SensorParameters(volume, includePosition = true)
            sp.alpha = alpha
            sp.beta = beta
            sensorManager.process(sp, clip(axes.sensorSuppression.lastValue(), 0.0, 1.0))
            // 安全限制：传感器只允许降低音量
            volume = clip(sp.volume, 0.0, volume)
            alpha = sp.alpha
            beta = sp.beta
        }
        val transformed = position.transformPosition(alpha, beta)
        alpha = transformed.first
        beta = transformed.second
        // live control 模式下没有媒体同步，视为始终播放（与原版 internal media sync 一致）
        val calib = threePhaseCalibration(axes, t)

        return linkedMapOf(
            AxisType.AXIS_POSITION_ALPHA to alpha,
            AxisType.AXIS_POSITION_BETA to beta,
            AxisType.AXIS_WAVEFORM_AMPLITUDE_AMPS to volume * config.waveformAmplitudeAmps,
            AxisType.AXIS_CARRIER_FREQUENCY_HZ to carrierFrequency,
            AxisType.AXIS_PULSE_FREQUENCY_HZ to pulseFrequency,
            AxisType.AXIS_PULSE_WIDTH_IN_CYCLES to clip(
                axes.pulseWidth.interpolate(t), Limits.PULSE_WIDTH_MIN, Limits.PULSE_WIDTH_MAX
            ),
            AxisType.AXIS_PULSE_RISE_TIME_CYCLES to axes.pulseRiseTime.interpolate(t),
            AxisType.AXIS_PULSE_INTERVAL_RANDOM_PERCENT to axes.pulseIntervalRandom.interpolate(t),
            AxisType.AXIS_CALIBRATION_3_A to calib[0],
            AxisType.AXIS_CALIBRATION_3_B to calib[1],
            AxisType.AXIS_CALIBRATION_3_C to calib[2],
            AxisType.AXIS_CALIBRATION_3_REDUCTION_IN_CENTER to calib[3],
        )
    }
}

/** FOC-Stim 四相（独立电极）算法（原版 device/focstim/fourphase_algorithm.py）。 */
class FourPhaseFocAlgorithm(
    private val axes: EngineAxes,
    private val config: DeviceConfig,
    private val sensors: SensorManager? = null,
) : FocAlgorithm {

    override fun outputs(): Int = 4

    override fun parameterDict(): Map<Int, Double> {
        val t = Clock.now()
        var volume = baseVolume(axes, t)

        val maximumFrequency = maxCarrierFrequency(config)
        val minimumFrequency = minCarrierFrequency(config)
        val tau = axes.tau.lastValue() * 1e-6

        val carrierFrequency = clip(
            axes.carrierFrequency.interpolate(t), minimumFrequency, maximumFrequency
        )
        val carrierCalibration = TauCalibration.deratingFactor(maximumFrequency, carrierFrequency, tau)
        volume *= clip(carrierCalibration, 0.0, 1.0)

        val pulseFrequency = effectivePulseFrequency(
            axes,
            carrierFrequency,
            axes.pulseFrequency.interpolate(t),
            axes.pulseWidth.interpolate(t),
        )

        if (axes.enablePulseFreqAdjust.lastValue() > 0.5) {
            volume *= clip(PulseFrequencyCalibration.scale(pulseFrequency), 0.0, 1.0)
        }

        var a = clip(axes.intensityA.interpolate(t), 0.0, 1.0)
        var b = clip(axes.intensityB.interpolate(t), 0.0, 1.0)
        var c = clip(axes.intensityC.interpolate(t), 0.0, 1.0)
        var d = clip(axes.intensityD.interpolate(t), 0.0, 1.0)

        val sensorManager = sensors
        if (sensorManager != null) {
            val sp = SensorParameters(volume, includeElectrodes = true)
            sp.e[0] = a
            sp.e[1] = b
            sp.e[2] = c
            sp.e[3] = d
            sensorManager.process(sp, clip(axes.sensorSuppression.lastValue(), 0.0, 1.0))
            volume = clip(sp.volume, 0.0, volume)
            a = sp.e[0]
            b = sp.e[1]
            c = sp.e[2]
            d = sp.e[3]
        }

        return linkedMapOf(
            AxisType.AXIS_ELECTRODE_1_POWER to a,
            AxisType.AXIS_ELECTRODE_2_POWER to b,
            AxisType.AXIS_ELECTRODE_3_POWER to c,
            AxisType.AXIS_ELECTRODE_4_POWER to d,
            AxisType.AXIS_WAVEFORM_AMPLITUDE_AMPS to volume * config.waveformAmplitudeAmps,
            AxisType.AXIS_CARRIER_FREQUENCY_HZ to carrierFrequency,
            AxisType.AXIS_PULSE_FREQUENCY_HZ to pulseFrequency,
            // 原版四相算法此处使用的是未裁剪的脉冲宽度插值
            AxisType.AXIS_PULSE_WIDTH_IN_CYCLES to axes.pulseWidth.interpolate(t),
            AxisType.AXIS_PULSE_RISE_TIME_CYCLES to axes.pulseRiseTime.interpolate(t),
            AxisType.AXIS_PULSE_INTERVAL_RANDOM_PERCENT to axes.pulseIntervalRandom.interpolate(t),
            AxisType.AXIS_CALIBRATION_4_A to axes.cal4A.interpolate(t),
            AxisType.AXIS_CALIBRATION_4_B to axes.cal4B.interpolate(t),
            AxisType.AXIS_CALIBRATION_4_C to axes.cal4C.interpolate(t),
            AxisType.AXIS_CALIBRATION_4_D to axes.cal4D.interpolate(t),
            AxisType.AXIS_CALIBRATION_4_REDUCTION_IN_CENTER to axes.cal4CenterReduction.interpolate(t),
        )
    }
}

/**
 * FOC-Stim 三相 A/B 测试算法（原版 device/focstim/threephase_ab_algorithm.py）。
 *
 * 说明：原版此处引用了不存在的枚举（AXIS_CALIBRATION_3_CENTER/UP/LEFT）并对浮点数重复调用
 * interpolate，实际无法运行。本移植保留其波形参数与 A/B 交替逻辑，校准轴改用与三相算法一致
 * 的 AXIS_CALIBRATION_3_A/B/C 与 REDUCTION_IN_CENTER，使其可正常工作。
 */
class ABTestFocAlgorithm(
    private val axes: EngineAxes,
    private val config: DeviceConfig,
    private val onWaveformChanged: (Boolean) -> Unit,
    private val sensors: SensorManager? = null,
) : FocAlgorithm {
    var isACycle: Boolean = true
        private set
    private var secondsGenerated = 0.0
    private var lastUpdateTime = Clock.now()
    private val position = axes.threePhasePosition()

    override fun outputs(): Int = 3

    override fun parameterDict(): Map<Int, Double> {
        val t = Clock.now()
        val dt = t - lastUpdateTime
        lastUpdateTime = t
        secondsGenerated += dt

        if (isACycle) {
            val target = axes.abATrainDuration.lastValue()
            if (secondsGenerated >= target) {
                isACycle = false
                secondsGenerated = 0.0
                onWaveformChanged(false)
            }
        } else {
            val target = axes.abBTrainDuration.lastValue()
            if (secondsGenerated >= target) {
                isACycle = true
                secondsGenerated = 0.0
                onWaveformChanged(true)
            }
        }

        var volume = baseVolume(axes, t)

        val maximumFrequency = maxCarrierFrequency(config)
        val minimumFrequency = minCarrierFrequency(config)
        val tau = axes.tau.lastValue() * 1e-6

        var carrierFrequency: Double
        var pulseFrequencyInput: Double
        var pulseWidthInput: Double
        var pulseIntervalRandom: Double
        var pulseRiseTime: Double
        if (isACycle) {
            volume *= clip(axes.abAVolume.lastValue(), 0.0, 1.0)
            carrierFrequency = clip(axes.abACarrier.interpolate(t), minimumFrequency, maximumFrequency)
            pulseFrequencyInput = axes.abAPulseFrequency.interpolate(t)
            pulseWidthInput = axes.abAPulseWidth.interpolate(t)
            pulseIntervalRandom = axes.abAPulseIntervalRandom.interpolate(t)
            pulseRiseTime = axes.abAPulseRiseTime.interpolate(t)
        } else {
            volume *= clip(axes.abBVolume.lastValue(), 0.0, 1.0)
            carrierFrequency = clip(axes.abBCarrier.interpolate(t), minimumFrequency, maximumFrequency)
            pulseFrequencyInput = axes.abBPulseFrequency.interpolate(t)
            pulseWidthInput = axes.abBPulseWidth.interpolate(t)
            pulseIntervalRandom = axes.abBPulseIntervalRandom.interpolate(t)
            pulseRiseTime = axes.abBPulseRiseTime.interpolate(t)
        }

        val pulseFrequencyClipped = clip(
            pulseFrequencyInput, Limits.PULSE_FREQUENCY_MIN, Limits.PULSE_FREQUENCY_MAX
        )
        val pulseWidth = clip(pulseWidthInput, Limits.PULSE_WIDTH_MIN, Limits.PULSE_WIDTH_MAX)

        val pulseWidthInS = clip(pulseWidth / carrierFrequency, Double.NEGATIVE_INFINITY, Limits.PULSE_DURATION_MAX)
        val pauseWidthInS = if (axes.enableBurstGap.lastValue() > 0.5) {
            clip(1.0 / pulseFrequencyClipped, Limits.INTER_PULSE_INTERVAL_MIN, Limits.INTER_PULSE_INTERVAL_MAX)
        } else {
            clip(
                1.0 / pulseFrequencyClipped - pulseWidthInS,
                Limits.INTER_PULSE_INTERVAL_MIN,
                Limits.INTER_PULSE_INTERVAL_MAX,
            )
        }
        var pulseFrequency = 1.0 / (pulseWidthInS + pauseWidthInS)

        val carrierCalibration = TauCalibration.deratingFactor(maximumFrequency, carrierFrequency, tau)
        volume *= clip(carrierCalibration, 0.0, 1.0)

        if (axes.enableBurstGap.lastValue() > 0.5) {
            pulseFrequency = burstGapFrequencyToPulseFrequency(carrierFrequency, pulseFrequency, pulseWidth)
        }

        if (axes.enablePulseFreqAdjust.lastValue() > 0.5) {
            volume *= clip(PulseFrequencyCalibration.scale(pulseFrequency), 0.0, 1.0)
        }

        var alpha = axes.alpha.interpolate(t)
        var beta = axes.beta.interpolate(t)
        val sensorManager = sensors
        if (sensorManager != null) {
            val sp = SensorParameters(volume, includePosition = true)
            sp.alpha = alpha
            sp.beta = beta
            sensorManager.process(sp, clip(axes.sensorSuppression.lastValue(), 0.0, 1.0))
            volume = clip(sp.volume, 0.0, volume)
            alpha = sp.alpha
            beta = sp.beta
        }
        val transformed = position.transformPosition(alpha, beta)
        alpha = transformed.first
        beta = transformed.second
        val calib = threePhaseCalibration(axes, t)

        return linkedMapOf(
            AxisType.AXIS_POSITION_ALPHA to alpha,
            AxisType.AXIS_POSITION_BETA to beta,
            AxisType.AXIS_WAVEFORM_AMPLITUDE_AMPS to volume * config.waveformAmplitudeAmps,
            AxisType.AXIS_CARRIER_FREQUENCY_HZ to carrierFrequency,
            AxisType.AXIS_PULSE_FREQUENCY_HZ to pulseFrequency,
            AxisType.AXIS_PULSE_WIDTH_IN_CYCLES to pulseWidth,
            AxisType.AXIS_PULSE_RISE_TIME_CYCLES to pulseRiseTime,
            AxisType.AXIS_PULSE_INTERVAL_RANDOM_PERCENT to pulseIntervalRandom,
            AxisType.AXIS_CALIBRATION_3_A to calib[0],
            AxisType.AXIS_CALIBRATION_3_B to calib[1],
            AxisType.AXIS_CALIBRATION_3_C to calib[2],
            AxisType.AXIS_CALIBRATION_3_REDUCTION_IN_CENTER to calib[3],
        )
    }
}

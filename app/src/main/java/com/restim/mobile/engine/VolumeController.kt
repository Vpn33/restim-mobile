package com.restim.mobile.engine

import com.restim.mobile.math.Clock
import com.restim.mobile.math.clip
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

/** 音量显示快照。 */
data class VolumeDisplay(
    val masterPercent: Double,
    val effectivePercent: Int,
    val apiPercent: Int,
    val inactivityPercent: Int,
    val externalPercent: Int,
)

/**
 * 音量控制逻辑，移植自 qt_ui/volume_control_widget.py：
 * - 音量渐变（指数增长 + 余数累加）
 * - 暂停时降低音量（基于监控轴是否变化）
 * - 缓慢启动（开始播放后从 0 线性升至 1）
 * 每 100ms 由引擎线程调用一次 timeout()。
 */
class VolumeController(
    private val axes: EngineAxes,
    initialMasterPercent: Double,
    @Volatile var rampEnabled: Boolean,
    @Volatile var rampTargetPercent: Double,
    @Volatile var rampRatePerMin: Double,
    @Volatile var inactivityThreshold: Double,
    @Volatile var inactivityRampTime: Double,
    @Volatile var inactivityReducePercent: Double,
    @Volatile var slowStartTime: Double,
) {
    @Volatile
    var masterVolumePercent: Double = initialMasterPercent
        private set

    @Volatile
    var playing: Boolean = false
        private set

    private var remainder = 0.0
    private var lastAxisUpdateTime = Clock.now()
    private var lastAxisValues: DoubleArray? = null
    private var inactivityMultiplier = 1.0
    private var slowStartMultiplier = 0.0

    init {
        axes.masterVolume.add(clip(initialMasterPercent / 100.0, 0.0, 1.0))
    }

    /** 用户或渐变修改主音量（百分比 0..100），对应原版 doubleSpinBox_volume.setValue + refresh_master_volume。 */
    fun setMasterVolumePercent(value: Double) {
        val v = round(clip(value, 0.0, 100.0) * 100.0) / 100.0
        masterVolumePercent = v
        axes.masterVolume.add(clip(v / 100.0, 0.0, 1.0))
    }

    /** 与主窗口 _set_playstate 对应。 */
    fun setPlayState(newPlaying: Boolean) {
        if (newPlaying) {
            if (!playing) {
                slowStartMultiplier = 0.0
                playing = true
            }
        } else {
            slowStartMultiplier = 0.0
            playing = false
        }
    }

    /** 每 100ms 执行一次，dt 为距上次调用的秒数。 */
    fun timeout(dt: Double) {
        val d = max(0.0, dt)
        timeoutRamp(d)
        timeoutInactivity(d)
    }

    private fun timeoutRamp(dt: Double) {
        if (!rampEnabled) {
            remainder = 0.0
            return
        }
        val ratePerSecond = rampRatePerMin / 60.0
        var change = masterVolumePercent * ratePerSecond * dt / 100.0
        val value = masterVolumePercent
        val target = rampTargetPercent

        if (target >= value) {
            change += remainder
            change = min(change, target - value)
        } else {
            change *= -1.0
            change += remainder
            change = max(change, target - value)
        }

        setMasterVolumePercent(value + change) // 内部会做 0..100 与两位小数限制
        remainder = change - (masterVolumePercent - value)
    }

    private fun timeoutInactivity(dt: Double) {
        val now = Clock.now()
        val axisValues = doubleArrayOf(
            axes.alpha.interpolate(now),
            axes.beta.interpolate(now),
            axes.intensityA.interpolate(now),
            axes.intensityB.interpolate(now),
            axes.intensityC.interpolate(now),
            axes.intensityD.interpolate(now),
        )
        val prev = lastAxisValues
        if (prev == null || !axisValues.contentEquals(prev)) {
            lastAxisUpdateTime = now
        }
        lastAxisValues = axisValues

        val active = lastAxisUpdateTime >= (now - inactivityThreshold)
        val inactivityDy = if (inactivityRampTime == 0.0) {
            1.0
        } else {
            inactivityReducePercent / 100.0 / inactivityRampTime
        }
        val lower = 1.0 - inactivityReducePercent / 100.0
        if (active) {
            inactivityMultiplier = clip(inactivityMultiplier + inactivityDy * dt, lower, 1.0)
        } else {
            inactivityMultiplier = clip(inactivityMultiplier - inactivityDy * dt, lower, 1.0)
        }

        val slowStartDy = if (slowStartTime == 0.0) 100.0 else 1.0 / slowStartTime
        if (playing) {
            slowStartMultiplier = clip(slowStartMultiplier + slowStartDy * dt, 0.0, 1.0)
        } else {
            slowStartMultiplier = 0.0
        }

        // 原版：axis_inactivity_volume.add(inactivity_multiplier * slow_start_multiplier)
        axes.inactivityVolume.add(inactivityMultiplier * slowStartMultiplier)
    }

    /** 计算界面音量显示（对应原版 timeout 中的显示部分）。 */
    fun display(): VolumeDisplay {
        val now = Clock.now()
        val master = axes.masterVolume.lastValue()
        val inactivityVolume = if (playing) inactivityMultiplier * slowStartMultiplier else inactivityMultiplier
        val apiVolume = axes.apiVolume.interpolate(now - 0.05)
        val externalVolume = axes.externalVolume.interpolate(now - 0.05)
        val effective = (master * apiVolume * inactivityVolume * externalVolume * 100.0).toInt()
        return VolumeDisplay(
            masterPercent = masterVolumePercent,
            effectivePercent = effective,
            apiPercent = (apiVolume * 100.0).roundToInt(),
            inactivityPercent = (inactivityVolume * 100.0).roundToInt(),
            externalPercent = (externalVolume * 100.0).roundToInt(),
        )
    }
}

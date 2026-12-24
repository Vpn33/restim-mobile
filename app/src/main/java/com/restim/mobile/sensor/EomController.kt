package com.restim.mobile.sensor

import com.restim.mobile.math.clip
import kotlin.math.exp
import kotlin.math.ln

/**
 * Edge-o-Matic 3000 的 depletion（消耗）模式控制器，
 * 移植自原版 stim_math/sensors/eom.py。
 *
 * arousal 表示最近挤压的累积量（单位 Pa），随时间快速衰减；
 * 当 arousal 超过阈值时视为一次 edge，输出速度回落到最小值。
 */
class EomController {
    var arousal: Double = 0.0
    private val arousalTimeConstant: Double = ln(0.99) * 50.0
    var arousalThreshold: Double = 1300.0
    var peakThreshold: Double = 100.0

    private var previousPressure: Double = 0.0
    private var valleyPressure: Double = 1e6

    var baseSpeed: Double = 0.0
    var speed: Double = 0.0
    var minSpeed: Double = 0.0
    var maxSpeed: Double = 1.0
    var rampTime: Double = 30.0

    fun update(pressure: Double, dt: Double = 1.0 / 50.0) {
        updateArousal(dt, pressure)
        if (arousal >= arousalThreshold) {
            stop()
        }
        updateSpeed(dt, arousal)
    }

    private fun updateArousal(dt: Double, pressure: Double) {
        arousal *= exp(arousalTimeConstant * dt)
        if (pressure < previousPressure) {
            val peakSize = previousPressure - valleyPressure
            if (peakSize > peakThreshold) {
                arousal += peakSize
                valleyPressure = previousPressure
            }
            if (pressure < valleyPressure) {
                valleyPressure = pressure
            }
        }
        previousPressure = pressure
    }

    private fun updateSpeed(dt: Double, arousal: Double) {
        val dy = if (rampTime != 0.0) (maxSpeed - minSpeed) / rampTime else 0.0
        baseSpeed = clip(baseSpeed + dy * dt, minSpeed, maxSpeed)
        val alterPerc = arousal / arousalThreshold
        speed = numpyInterp(alterPerc, doubleArrayOf(0.0, 1.0), doubleArrayOf(baseSpeed, minSpeed))
        speed = clip(speed, minSpeed, maxSpeed)
    }

    private fun stop() {
        baseSpeed = minSpeed
        speed = minSpeed
    }
}

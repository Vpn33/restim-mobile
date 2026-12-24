package com.restim.mobile.sensor

import kotlin.math.tan

/**
 * 一阶 Butterworth 高通滤波器，移植自原版 stim_math/sensors/filters.py 的 HighPass。
 */
class HighPass(bandlimit: Double, sampleRate: Double) {
    private val b0: Double
    private val b1: Double
    private val a1: Double
    private var zi = 0.0

    init {
        val k = tan(Math.PI * bandlimit / sampleRate)
        val alpha = (1.0 - k) / (1.0 + k)
        b0 = (1.0 + alpha) / 2.0
        b1 = -(1.0 + alpha) / 2.0
        a1 = -alpha
    }

    fun update(data: Double): Double {
        val out = b0 * data + zi
        zi = b1 * data - a1 * out
        return out
    }
}

/**
 * 与 numpy.interp 一致的线性插值：x 超出范围时钳制到端点值。
 */
fun numpyInterp(x: Double, xp: DoubleArray, fp: DoubleArray): Double {
    if (xp.isEmpty()) return 0.0
    if (xp.size == 1) return fp[0]
    if (x <= xp[0]) return fp[0]
    if (x >= xp[xp.size - 1]) return fp[xp.size - 1]
    for (i in 0 until xp.size - 1) {
        if (x >= xp[i] && x <= xp[i + 1]) {
            val denom = xp[i + 1] - xp[i]
            if (denom == 0.0) return fp[i + 1]
            return fp[i] + (fp[i + 1] - fp[i]) * (x - xp[i]) / denom
        }
    }
    return fp[fp.size - 1]
}

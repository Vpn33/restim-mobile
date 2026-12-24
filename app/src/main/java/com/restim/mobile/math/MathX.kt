package com.restim.mobile.math

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 与原版 stim_math/limits.py 对应的数值限制。
 */
object Limits {
    const val MODULATION_FREQUENCY_MIN = 0.0
    const val MODULATION_FREQUENCY_MAX = 100.0

    const val PULSE_FREQUENCY_MIN = 1.0
    const val PULSE_FREQUENCY_MAX = 200.0

    const val PULSE_WIDTH_MIN = 3.0
    const val PULSE_WIDTH_MAX = 20.0

    const val PULSE_RISE_TIME_MIN = 2.0
    const val PULSE_RISE_TIME_MAX = 100.0

    const val PULSE_DURATION_MIN = 0.0
    const val PULSE_DURATION_MAX = 0.035

    const val INTER_PULSE_INTERVAL_MIN = 0.005
    const val INTER_PULSE_INTERVAL_MAX = 1.0

    const val CARRIER_FREQUENCY_FOC_MIN = 300.0
    const val CARRIER_FREQUENCY_FOC_MAX = 2000.0

    const val WAVEFORM_AMPLITUDE_FOC_MIN = 0.01
    const val WAVEFORM_AMPLITUDE_FOC_MAX = 0.20
}

/** 复数值，主要用于皮肤电阻数据显示（原版 Python complex）。 */
data class ComplexNumber(val re: Double, val im: Double)

/** 与 numpy.clip 行为一致的标量裁剪（先取下界，再取上界）。 */
fun clip(value: Double, minValue: Double, maxValue: Double): Double {
    return min(max(value, minValue), maxValue)
}

/** 向量长度。 */
fun norm2(x: Double, y: Double): Double = sqrt(x * x + y * y)

/** 与 numpy 默认 float 打印无关的通用四舍五入（用于图案中的取整判断）。 */
fun pyInt(value: Double): Int = value.toInt()

/** Python 正模运算（与 % 对正除数行为一致）。 */
fun pyMod(value: Double, modulus: Double): Double {
    return value - kotlin.math.floor(value / modulus) * modulus
}

/** 3x3 矩阵常用工具。 */
object Mat3 {
    fun identity(): Array<DoubleArray> = arrayOf(
        doubleArrayOf(1.0, 0.0, 0.0),
        doubleArrayOf(0.0, 1.0, 0.0),
        doubleArrayOf(0.0, 0.0, 1.0),
    )

    fun mul(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> {
        val out = Array(3) { DoubleArray(3) }
        for (i in 0..2) for (j in 0..2) {
            var s = 0.0
            for (k in 0..2) s += a[i][k] * b[k][j]
            out[i][j] = s
        }
        return out
    }

    fun mulVec(m: Array<DoubleArray>, x: Double, y: Double): Pair<Double, Double> {
        val nx = m[0][0] * x + m[0][1] * y + m[0][2]
        val ny = m[1][0] * x + m[1][1] * y + m[1][2]
        return nx to ny
    }

    /** 行列式。 */
    fun det(m: Array<DoubleArray>): Double {
        return m[0][0] * (m[1][1] * m[2][2] - m[1][2] * m[2][1]) -
            m[0][1] * (m[1][0] * m[2][2] - m[1][2] * m[2][0]) +
            m[0][2] * (m[1][0] * m[2][1] - m[1][1] * m[2][0])
    }

    /** 通用 3x3 求逆，奇异时返回 null（对应原版捕获 LinAlgError）。 */
    fun invert(m: Array<DoubleArray>): Array<DoubleArray>? {
        val d = det(m)
        if (abs(d) < 1e-12) return null
        val inv = Array(3) { DoubleArray(3) }
        inv[0][0] = (m[1][1] * m[2][2] - m[1][2] * m[2][1]) / d
        inv[0][1] = (m[0][2] * m[2][1] - m[0][1] * m[2][2]) / d
        inv[0][2] = (m[0][1] * m[1][2] - m[0][2] * m[1][1]) / d
        inv[1][0] = (m[1][2] * m[2][0] - m[1][0] * m[2][2]) / d
        inv[1][1] = (m[0][0] * m[2][2] - m[0][2] * m[2][0]) / d
        inv[1][2] = (m[0][2] * m[1][0] - m[0][0] * m[1][2]) / d
        inv[2][0] = (m[1][0] * m[2][1] - m[1][1] * m[2][0]) / d
        inv[2][1] = (m[0][1] * m[2][0] - m[0][0] * m[2][1]) / d
        inv[2][2] = (m[0][0] * m[1][1] - m[0][1] * m[1][0]) / d
        return inv
    }
}

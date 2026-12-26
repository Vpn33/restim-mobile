package com.restim.mobile.funscript

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 移植自 restim stim_math/transforms.py 与 transforms_4.py 的坐标变换。
 * 用于 funscript 的 AB↔E123 与 ABC↔E1234 互相转换。
 */
object FunscriptTransforms {
    private val SQRT3_OVER_2 = sqrt(3.0) / 2.0

    // transforms_4.py 常量
    private val COEF_2 = sqrt(8.0) / 3.0
    private val COEF_3 = sqrt(2.0) / sqrt(3.0)
    private val AB_TRANSFORM_4 = arrayOf(
        doubleArrayOf(1.0, 0.0, 0.0),
        doubleArrayOf(-1.0 / 3.0, COEF_2, 0.0),
        doubleArrayOf(-1.0 / 3.0, -COEF_2 / 2.0, COEF_3),
        doubleArrayOf(-1.0 / 3.0, -COEF_2 / 2.0, -COEF_3),
    )

    private fun halfAngleToFull(a: Double, b: Double): Pair<Double, Double> {
        val theta = atan2(b, a) / 2.0
        val r = hypot(a, b)
        return cos(theta) * r to sin(theta) * r
    }

    private fun fullAngleToHalf(a: Double, b: Double): Pair<Double, Double> {
        val theta = atan2(b, a) * 2.0
        val r = hypot(a, b)
        return cos(theta) * r to sin(theta) * r
    }

    /** alpha/beta (-1..1) -> e1,e2,e3 (0..1)，对应 transforms.ab_to_e123。 */
    fun abToE123(aIn: Double, bIn: Double): DoubleArray {
        val (a, b) = halfAngleToFull(aIn, bIn)
        val e = doubleArrayOf(
            a,
            -0.5 * a + SQRT3_OVER_2 * b,
            -0.5 * a - SQRT3_OVER_2 * b,
        )
        return normalizeE(e, 1.5)
    }

    /** e1,e2,e3 (0..1) -> alpha,beta (-1..1)，对应 transforms.e123_to_ab。 */
    fun e123ToAb(e1: Double, e2: Double, e3: Double): Pair<Double, Double> {
        val e = doubleArrayOf(e1, e2, e3)
        val minIndex = argMinAbs(e)
        val z = e[minIndex]
        for (i in e.indices) e[i] -= z
        when (minIndex) {
            0 -> e[2] = -e[2]
            1 -> e[0] = -e[0]
            2 -> e[1] = -e[1]
        }
        val a = e[0] - 0.5 * e[1] - 0.5 * e[2]
        val b = SQRT3_OVER_2 * e[1] - SQRT3_OVER_2 * e[2]
        return fullAngleToHalf(a, b)
    }

    /** alpha,beta,gamma (-1..1) -> e1..e4 (0..1)，对应 transforms_4.abc_to_e1234。 */
    fun abcToE1234(a: Double, b: Double, c: Double): DoubleArray {
        val e = DoubleArray(4)
        for (i in 0..3) {
            e[i] = AB_TRANSFORM_4[i][0] * a + AB_TRANSFORM_4[i][1] * b + AB_TRANSFORM_4[i][2] * c
        }
        return normalizeE(e, 4.0 / 3.0)
    }

    /**
     * e1..e4 (0..1) 序列 -> alpha,beta,gamma (-1..1) 序列，
     * 对应 transforms_4.e1234_to_abc 的逐帧计算 + 相邻帧方向连续性（cumprod）处理。
     */
    fun e1234ToAbcSeries(
        e1: DoubleArray, e2: DoubleArray, e3: DoubleArray, e4: DoubleArray,
    ): Array<DoubleArray> {
        val n = e1.size
        val rawA = DoubleArray(n)
        val rawB = DoubleArray(n)
        val rawC = DoubleArray(n)
        for (i in 0 until n) {
            val e = doubleArrayOf(e1[i], e2[i], e3[i], e4[i])
            val minIndex = argMinAbs(e)
            val minVal = e[minIndex]
            for (k in e.indices) e[k] -= minVal
            val maxIndex = argMaxAbs(e)
            e[maxIndex] = -e[maxIndex]
            rawA[i] = e[0] - e[1] / 3.0 - e[2] / 3.0 - e[3] / 3.0
            rawB[i] = COEF_2 * e[1] - (COEF_2 / 2.0) * e[2] - (COEF_2 / 2.0) * e[3]
            rawC[i] = COEF_3 * e[2] - COEF_3 * e[3]
        }
        // numpy: z = sign(sum(q[:, :-1] * q[:, 1:], axis=0)); invert = cumprod(z); q[:, 1:] *= invert
        val a = rawA.copyOf()
        val b = rawB.copyOf()
        val c = rawC.copyOf()
        var scale = 1.0
        for (i in 1 until n) {
            val dot = rawA[i - 1] * rawA[i] + rawB[i - 1] * rawB[i] + rawC[i - 1] * rawC[i]
            scale *= if (dot >= 0.0) 1.0 else -1.0
            a[i] *= scale
            b[i] *= scale
            c[i] *= scale
        }
        return arrayOf(a, b, c)
    }

    private fun normalizeE(e: DoubleArray, divisor: Double): DoubleArray {
        val minIndex = argMinAbs(e)
        val z = e[minIndex]
        for (i in e.indices) e[i] -= z
        for (i in e.indices) e[i] /= divisor
        for (i in e.indices) e[i] = abs(e[i])
        return e
    }

    private fun argMinAbs(e: DoubleArray): Int {
        var idx = 0
        for (i in 1 until e.size) {
            if (abs(e[i]) < abs(e[idx])) idx = i
        }
        return idx
    }

    private fun argMaxAbs(e: DoubleArray): Int {
        var idx = 0
        for (i in 1 until e.size) {
            if (abs(e[i]) > abs(e[idx])) idx = i
        }
        return idx
    }
}

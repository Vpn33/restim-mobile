package com.restim.mobile.math

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

const val SQRT3 = 1.7320508075688772

/** 三相位置参数：alpha / beta 轴（原版 ThreephasePositionParams）。 */
class ThreePhasePositionParams(val alpha: Axis, val beta: Axis)

/** 三相位置变换参数（原版 ThreephasePositionTransformParams）。 */
class ThreePhasePositionTransformParams(
    val transformEnabled: Axis,
    val transformRotationDegrees: Axis,
    val transformMirror: Axis,
    val transformTopLimit: Axis,
    val transformBottomLimit: Axis,
    val transformLeftLimit: Axis,
    val transformRightLimit: Axis,
    val mapToEdgeEnabled: Axis,
    val mapToEdgeStart: Axis,
    val mapToEdgeLength: Axis,
    val mapToEdgeInvert: Axis,
)

/** 原版 stim_math/transforms.py 中的矩阵常量。 */
object ThreePhaseMatrices {
    val potentialToChannel = arrayOf(
        doubleArrayOf(1.0, -1.0, 0.0),
        doubleArrayOf(1.0, 0.0, -1.0),
        doubleArrayOf(1.0, 1.0, 1.0),
    )
    val potentialToChannelInv: Array<DoubleArray> = Mat3.invert(potentialToChannel)!!
    val abTransform = arrayOf(
        doubleArrayOf(1.0, 0.0, 1.0),
        doubleArrayOf(-0.5, SQRT3 / 2.0, 1.0),
        doubleArrayOf(-0.5, -SQRT3 / 2.0, 1.0),
    )
    val abTransformInv: Array<DoubleArray> = Mat3.invert(abTransform)!!
}

/** 原版 ThreePhaseCoordinateTransform（缩放/旋转/镜像/限制范围）。 */
class ThreePhaseCoordinateTransform(
    rotation: Double,
    mirror: Boolean,
    top: Double,
    bottom: Double,
    left: Double,
    right: Double,
) {
    val matrix: Array<DoubleArray>

    init {
        val mirrorMatrix = Mat3.identity()
        if (mirror) mirrorMatrix[1][1] = -1.0
        var rotationRad = Math.toRadians(rotation)
        rotationRad *= -1.0
        val c = cos(rotationRad)
        val s = sin(rotationRad)
        val rotationMatrix = arrayOf(
            doubleArrayOf(c, -s, 0.0),
            doubleArrayOf(s, c, 0.0),
            doubleArrayOf(0.0, 0.0, 1.0),
        )
        val alphaCenter = (top + bottom) / 2.0
        val betaCenter = -(left + right) / 2.0
        val alphaScale = (top - bottom) / 2.0
        val betaScale = (right - left) / 2.0
        val limitsMatrix = arrayOf(
            doubleArrayOf(alphaScale, 0.0, alphaCenter),
            doubleArrayOf(0.0, betaScale, betaCenter),
            doubleArrayOf(0.0, 0.0, 1.0),
        )
        matrix = Mat3.mul(Mat3.mul(limitsMatrix, rotationMatrix), mirrorMatrix)
    }

    fun transform(alpha: Double, beta: Double): Pair<Double, Double> {
        return Mat3.mulVec(matrix, alpha, beta)
    }

    private val isMirror: Boolean = mirror

    fun inverseTransform(alpha: Double, beta: Double): Pair<Double, Double> {
        val inv = Mat3.invert(matrix)
        val m = if (inv != null) {
            inv
        } else {
            // 与 Python 版本一致：奇异时退回单位矩阵（镜像时保留 y 翻转）
            val fallback = Mat3.identity()
            if (isMirror) fallback[1][1] = -1.0
            fallback
        }
        return Mat3.mulVec(m, alpha, beta)
    }
}

/** 原版 ThreePhaseCoordinateTransformMapToEdge：把位置投射到圆弧边缘。 */
class ThreePhaseCoordinateTransformMapToEdge(
    startInput: Double,
    length: Double,
    invert: Boolean,
) {
    private val start: Double
    private val end: Double

    init {
        var s = startInput
        var e = startInput + length
        if (invert) {
            val tmp = s; s = e; e = tmp
        }
        start = s
        end = e
    }

    fun transform(alpha: Double, beta: Double): Pair<Double, Double> {
        val angle = start + (alpha * -0.5 + 0.5) * (end - start)
        return cos(Math.toRadians(-angle)) to sin(Math.toRadians(-angle))
    }

    fun inverseTransform(alpha: Double, beta: Double): Pair<Double, Double> = alpha to beta
}

/** 统一封装显示/运算中使用的三相位置变换。 */
class ThreePhaseTransform(val transform: ThreePhaseCoordinateTransform?, val mapToEdge: ThreePhaseCoordinateTransformMapToEdge?) {
    fun apply(alpha: Double, beta: Double): Pair<Double, Double> {
        return when {
            transform != null -> transform.transform(alpha, beta)
            mapToEdge != null -> mapToEdge.transform(alpha, beta)
            else -> alpha to beta
        }
    }

    fun applyInverse(alpha: Double, beta: Double): Pair<Double, Double> {
        return when {
            transform != null -> transform.inverseTransform(alpha, beta)
            mapToEdge != null -> mapToEdge.inverseTransform(alpha, beta)
            else -> alpha to beta
        }
    }

    fun borderVisible(): Boolean = transform != null
    fun arcVisible(): Boolean = mapToEdge != null
    fun arrowVisible(): Boolean = transform != null
}

/** 原版 ThreePhasePosition：归一化 + 可选变换。 */
class ThreePhasePosition(
    val positionParams: ThreePhasePositionParams,
    val transformParams: ThreePhasePositionTransformParams,
) {
    fun getPosition(t: Double): Pair<Double, Double> {
        return transformPosition(positionParams.alpha.interpolate(t), positionParams.beta.interpolate(t))
    }

    fun transformPosition(alphaIn: Double, betaIn: Double): Pair<Double, Double> {
        var alpha = alphaIn
        var beta = betaIn
        var norm = max(norm2(alpha, beta), 1.0)
        alpha /= norm
        beta /= norm

        if (transformParams.transformEnabled.asBool()) {
            val tr = ThreePhaseCoordinateTransform(
                transformParams.transformRotationDegrees.lastValue(),
                transformParams.transformMirror.asBool(),
                transformParams.transformTopLimit.lastValue(),
                transformParams.transformBottomLimit.lastValue(),
                transformParams.transformLeftLimit.lastValue(),
                transformParams.transformRightLimit.lastValue(),
            )
            val p = tr.transform(alpha, beta)
            alpha = p.first; beta = p.second
            norm = max(norm2(alpha, beta), 1.0)
            alpha /= norm; beta /= norm
        }
        if (transformParams.mapToEdgeEnabled.asBool()) {
            val tr = ThreePhaseCoordinateTransformMapToEdge(
                transformParams.mapToEdgeStart.lastValue(),
                transformParams.mapToEdgeLength.lastValue(),
                transformParams.mapToEdgeInvert.asBool(),
            )
            val p = tr.transform(alpha, beta)
            alpha = p.first; beta = p.second
            norm = max(norm2(alpha, beta), 1.0)
            alpha /= norm; beta /= norm
        }
        return alpha to beta
    }
}

/** 原版 ThreePhaseSignalGenerator（用于 Details 面板的幅度/相位计算）。 */
object ThreePhaseSignalGenerator {

    /** 返回 t11, t12, t21, t22。原版此处使用 float32 计算，这里保持一致。 */
    fun projectOnAbCoefs(alphaIn: Double, betaIn: Double): DoubleArray {
        var alpha = alphaIn.toFloat()
        var beta = betaIn.toFloat()
        var r = kotlin.math.sqrt(alpha * alpha + beta * beta)
        if (r > 1.0f) {
            alpha /= r
            beta /= r
            r = 1.0f
        }
        val t11 = (2.0f - r + alpha) / 2.0f
        val t12 = -beta / 2.0f
        val t21 = t12
        val t22 = (2.0f - r - alpha) / 2.0f
        return doubleArrayOf(t11.toDouble(), t12.toDouble(), t21.toDouble(), t22.toDouble())
    }

    private fun addSine(a: Double, b: Double, phase: Double): Double {
        return sqrt(a * a + b * b + 2.0 * a * b * cos(phase))
    }

    private fun findPhase(a: Double, b: Double, phase: Double): Double {
        return atan2(b * sin(phase), a + b * cos(phase))
    }

    /** 返回 [L, R, center, |phase_L - phase_R|]。 */
    fun channelAmplitude(alpha: Double, beta: Double): DoubleArray {
        val c = projectOnAbCoefs(alpha, beta)
        val squeeze = arrayOf(doubleArrayOf(c[0], c[1]), doubleArrayOf(c[2], c[3]))
        val p = arrayOf(
            doubleArrayOf(1.0, -1.0, 0.0),
            doubleArrayOf(1.0, 0.0, -1.0),
            doubleArrayOf(0.0, 1.0, -1.0),
        )
        val ab = arrayOf(
            doubleArrayOf(1.0 / SQRT3, 0.0),
            doubleArrayOf(-0.5 / SQRT3, (SQRT3 / 2.0) / SQRT3),
            doubleArrayOf(-0.5 / SQRT3, (-SQRT3 / 2.0) / SQRT3),
        )
        // T = P @ ab @ squeeze, 3x2
        val t = Array(3) { DoubleArray(2) }
        for (i in 0..2) for (j in 0..1) {
            var s = 0.0
            for (k in 0..2) for (l in 0..1) {
                s += p[i][k] * ab[k][l] * squeeze[l][j]
            }
            t[i][j] = s
        }
        val l = addSine(t[0][0], t[0][1], Math.PI / 2)
        val r = addSine(t[1][0], t[1][1], Math.PI / 2)
        val center = addSine(t[2][0], t[2][1], Math.PI / 2)
        val phaseL = findPhase(t[0][0], t[0][1], Math.PI / 2)
        val phaseR = findPhase(t[1][0], t[1][1], Math.PI / 2)
        return doubleArrayOf(l, r, center, abs(phaseL - phaseR))
    }

    /** 返回三个电极 [N, L, R] 的相对幅度（已按 1/sqrt(3) 归一化）。 */
    fun electrodeAmplitude(alpha: Double, beta: Double): DoubleArray {
        val c = projectOnAbCoefs(alpha, beta)
        val squeeze = arrayOf(doubleArrayOf(c[0], c[1]), doubleArrayOf(c[2], c[3]))
        val ab = arrayOf(
            doubleArrayOf(1.0 / SQRT3, 0.0),
            doubleArrayOf(-0.5 / SQRT3, (SQRT3 / 2.0) / SQRT3),
            doubleArrayOf(-0.5 / SQRT3, (-SQRT3 / 2.0) / SQRT3),
        )
        val t = Array(3) { DoubleArray(2) }
        for (i in 0..2) for (j in 0..1) {
            t[i][j] = ab[i][0] * squeeze[0][j] + ab[i][1] * squeeze[1][j]
        }
        // 幅度 = sqrt(coef_cos^2 + coef_sin^2)
        val out = DoubleArray(3)
        val scale = 1.0 / (SQRT3 / 3.0)
        for (i in 0..2) out[i] = sqrt(t[i][0] * t[i][0] + t[i][1] * t[i][1]) * scale
        return out
    }
}

/** 校准辅助：任意方向缩放矩阵。 */
fun scaleInArbitraryDirection(a: Double, b: Double, scale: Double): Array<DoubleArray> {
    val s = scale - 1.0
    return arrayOf(
        doubleArrayOf(1.0 + s * a * a, s * a * b, 0.0),
        doubleArrayOf(s * a * b, 1.0 + s * b * b, 0.0),
        doubleArrayOf(0.0, 0.0, 1.0),
    )
}

/** 返回 a, b, scale。 */
fun inverseScaleInArbitraryDirection(matrix: Array<DoubleArray>): DoubleArray {
    val s = matrix[0][0] + matrix[1][1] - 2.0
    val scale = s + 1.0
    if (s == 0.0) return doubleArrayOf(0.0, 0.0, 1.0)
    val a = sqrt(abs((matrix[0][0] - 1.0) / s))
    var b = sqrt(abs((matrix[1][1] - 1.0) / s))
    if (matrix[0][1] <= 0.0) b = -b
    return doubleArrayOf(a, b, scale)
}

/**
 * 原版 ThreePhaseHardwareCalibration：把 up/down、left/right 校准（dB）转换为 AB 空间变换矩阵。
 */
class ThreePhaseHardwareCalibration(val upDown: Double, val leftRight: Double) {

    fun generateTransformInAb(): Array<DoubleArray> {
        if (upDown == 0.0 && leftRight == 0.0) return Mat3.identity()
        val theta = atan2(leftRight, upDown) / 2.0
        val norm = sqrt(upDown * upDown + leftRight * leftRight)
        val ratio = 10.0.pow(norm / 10.0)
        return scaleInArbitraryDirection(sin(-theta), cos(theta), 1.0 / ratio)
    }
}

/** 由电极强度比计算校准矩阵（Modern 界面用），对应原版 calibration_matrix_from_electrode_intensities。 */
fun calibrationMatrixFromElectrodeIntensities(aIn: Double, bIn: Double, cIn: Double): Array<DoubleArray> {
    var a = aIn
    var b = bIn
    var c = cIn

    fun splitPoint(m: Double, aa: Double, bb: Double): Pair<ComplexNumber, ComplexNumber> {
        val mNormalized = if (abs(m) > 0.001) m / abs(m) else 1.0
        val cc = max(0.0001, abs(m))
        val rational = (aa * aa - bb * bb + cc * cc) / (2.0 * cc)
        val imaginary = sqrt(max(aa * aa - rational * rational, 0.0))
        val p = ComplexNumber(rational * mNormalized, imaginary * mNormalized)
        val q = ComplexNumber(m - p.re, -p.im)
        return p to q
    }

    val maximum = maxOf(a, b, c)
    a /= maximum; b /= maximum; c /= maximum
    val maxIndex = when {
        a >= b && a >= c -> 0
        b >= a && b >= c -> 1
        else -> 2
    }
    // 修正三角不等式（原版保证最小+中间 >= 最大）
    if (maxIndex == 0 && b + c < a) {
        val offset = (a - (b + c)) / 2.0; b += offset; c += offset
    } else if (maxIndex == 1 && a + c < b) {
        val offset = (b - (a + c)) / 2.0; a += offset; c += offset
    } else if (maxIndex == 2 && a + b < c) {
        val offset = (c - (a + b)) / 2.0; a += offset; b += offset
    }

    val ab = arrayOf(
        doubleArrayOf(1.0, 0.0),
        doubleArrayOf(-0.5, -SQRT3 / 2.0),
        doubleArrayOf(-0.5, SQRT3 / 2.0),
    )
    val (complexB, complexC) = splitPoint(-a, b, c)
    val ab2 = arrayOf(
        doubleArrayOf(a, 0.0),
        doubleArrayOf(complexB.re, complexB.im),
        doubleArrayOf(complexC.re, complexC.im),
    )

    // 2x2 最小二乘：X = (ab^T ab)^-1 ab^T ab2
    var ata00 = 0.0; var ata01 = 0.0; var ata11 = 0.0
    var atb00 = 0.0; var atb01 = 0.0; var atb10 = 0.0; var atb11 = 0.0
    for (i in 0..2) {
        val x = ab[i][0]; val y = ab[i][1]
        ata00 += x * x; ata01 += x * y; ata11 += y * y
        atb00 += x * ab2[i][0]; atb01 += x * ab2[i][1]
        atb10 += y * ab2[i][0]; atb11 += y * ab2[i][1]
    }
    val det = ata00 * ata11 - ata01 * ata01
    val c00 = if (abs(det) < 1e-12) 0.0 else (ata11 * atb00 - ata01 * atb10) / det
    val c01 = if (abs(det) < 1e-12) 0.0 else (ata11 * atb01 - ata01 * atb11) / det
    val c10 = if (abs(det) < 1e-12) 0.0 else (-ata01 * atb00 + ata00 * atb10) / det
    val c11 = if (abs(det) < 1e-12) 0.0 else (-ata01 * atb01 + ata00 * atb11) / det

    // 旋转使矩阵对称
    val q = atan2(c01 - c10, c00 + c11)
    val cq = cos(q); val sq = sin(q)
    val r00 = c00 * cq + c01 * sq
    val r01 = -c00 * sq + c01 * cq
    val r10 = c10 * cq + c11 * sq
    val r11 = -c10 * sq + c11 * cq

    // 最大特征值归一化
    val tr = r00 + r11
    val d = r00 * r11 - r01 * r10
    val disc = tr * tr - 4.0 * d
    val largest = if (disc >= 0.0) {
        max((tr + sqrt(disc)) / 2.0, (tr - sqrt(disc)) / 2.0)
    } else {
        tr / 2.0
    }
    val scale = if (abs(largest) < 1e-12) 1.0 else largest
    val out = Mat3.identity()
    out[0][0] = r00 / scale; out[0][1] = r01 / scale
    out[1][0] = r10 / scale; out[1][1] = r11 / scale
    return out
}

/** 校准矩阵转 up/down、left/right（dB）。 */
fun calibrationMatrixToUdLr(calib: Array<DoubleArray>): Pair<Double, Double> {
    val inv = inverseScaleInArbitraryDirection(calib)
    val a = inv[0]; val b = inv[1]; val scale = inv[2]
    val ratio = 1.0 / max(scale, 0.001)
    var theta = -atan2(a, -b)
    val norm = log10(ratio) * 10.0
    theta *= 2.0
    val ud = cos(theta) * norm
    val lr = -sin(theta) * norm
    return ud to lr
}

/** 电极强度比 -> ud/lr。 */
fun intensityRatioToUdLr(a: Double, b: Double, c: Double): Pair<Double, Double> {
    val calib = calibrationMatrixFromElectrodeIntensities(a, b, c)
    return calibrationMatrixToUdLr(calib)
}

/** ud/lr -> 三个电极强度比（归一化到最大值为 1），对应原版 ud_lr_to_intensity_ratio。 */
fun udLrToIntensityRatio(ud: Double, lr: Double): DoubleArray {
    val hw = ThreePhaseHardwareCalibration(ud, lr)
    val calib = hw.generateTransformInAb()
    val ab = arrayOf(
        doubleArrayOf(1.0, 0.0, 0.0),
        doubleArrayOf(-0.5, SQRT3 / 2.0, 0.0),
        doubleArrayOf(-0.5, -SQRT3 / 2.0, 1.0),
    )
    val intensities = DoubleArray(3)
    for (i in 0..2) {
        val z0 = ab[i][0] * calib[0][0] + ab[i][1] * calib[1][0]
        val z1 = ab[i][0] * calib[0][1] + ab[i][1] * calib[1][1]
        intensities[i] = sqrt(z0 * z0 + z1 * z1)
    }
    val maximum = maxOf(intensities[0], intensities[1], intensities[2])
    if (maximum > 0.0) for (i in 0..2) intensities[i] /= maximum
    return intensities
}

/** 中心衰减 dB <-> 降低百分比。 */
fun centerCalibToReduction(calibDb: Double): Double {
    val power = 10.0.pow(calibDb / 10.0)
    return (1.0 - power) * 100.0
}

fun centerReductionToCalib(reductionPercent: Double): Double {
    val power = 1.0 - reductionPercent / 100.0
    return log10(power) * 10.0
}

/** 原版 PulseFrequencyCalibration。 */
object PulseFrequencyCalibration {
    fun normalizedIntensity(pulseFrequencyIn: Double): Double {
        val pf = clip(pulseFrequencyIn, 0.0, 175.0)
        return 0.9115 + 0.00203 * pf - 0.00000576 * pf * pf
    }

    fun scale(pulseFrequency: Double): Double {
        return normalizedIntensity(0.0) / normalizedIntensity(pulseFrequency)
    }
}

/** 原版 TauCalibration：随载波频率调节强度。 */
object TauCalibration {
    fun deratingFactor(maxFrequency: Double, frequency: Double, tau: Double): Double {
        return (frequency * tau + 0.5) / (maxFrequency * tau + 0.5)
    }
}

/** 原版 burst_gap.py 中的换算函数。 */
fun burstGapFrequencyToPulseFrequency(carrierFrequency: Double, burstGapFrequency: Double, pulseWidth: Double): Double {
    val activeDuration = pulseWidth / max(carrierFrequency, 1.0)
    val gapDuration = 1.0 / max(burstGapFrequency, 0.1)
    val duration = max(activeDuration + gapDuration, 0.001)
    return 1.0 / duration
}

fun pulseFrequencyToBurstGapFrequency(carrierFrequency: Double, pulseFrequency: Double, pulseWidth: Double): Double {
    val duration = 1.0 / max(pulseFrequency, 0.1)
    val activeDuration = pulseWidth / max(carrierFrequency, 1.0)
    val gapDuration = max(duration - activeDuration, 0.001)
    return 1.0 / gapDuration
}

/** 原版 transforms_4.py: constrain_4p_amplitudes。 */
fun constrain4pAmplitudes(aIn: Double, bIn: Double, cIn: Double, dIn: Double): DoubleArray {
    var a = clip(aIn, 0.0, 1.0)
    var b = clip(bIn, 0.0, 1.0)
    var c = clip(cIn, 0.0, 1.0)
    var d = clip(dIn, 0.0, 1.0)

    val sA = min(-a + b + c + d, 0.0) / -3.0
    val sB = min(a - b + c + d, 0.0) / -3.0
    val sC = min(a + b - c + d, 0.0) / -3.0
    val sD = min(a + b + c - d, 0.0) / -3.0

    a += sB + sC + sD
    b += sA + sC + sD
    c += sA + sB + sD
    d += sA + sB + sC

    var vec = doubleArrayOf(a, b, c, d)
    val maximum = vec.max()
    if (maximum < 1.0) {
        val toAdd = 1.0 - maximum
        val idx = when {
            vec[0] == maximum -> 0
            vec[1] == maximum -> 1
            vec[2] == maximum -> 2
            vec[3] == maximum -> 3
            else -> -1
        }
        if (idx >= 0) {
            vec = doubleArrayOf(vec[0] + toAdd, vec[1] + toAdd, vec[2] + toAdd, vec[3] + toAdd)
            vec[idx] = 1.0
        }
    }
    return vec
}

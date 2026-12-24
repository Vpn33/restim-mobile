package com.restim.mobile.sensor

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private const val GRAVITY_MAGNITUDE = 9.80

private fun norm3(x: Double, y: Double, z: Double): Double = sqrt(x * x + y * y + z * z)

private fun normalizeQuat(q: DoubleArray): DoubleArray {
    val n = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
    if (n == 0.0) return doubleArrayOf(1.0, 0.0, 0.0, 0.0)
    return doubleArrayOf(q[0] / n, q[1] / n, q[2] / n, q[3] / n)
}

/** 四元数乘法 p ⊗ q（标量在前），与 ahrs Quaternion.product 一致。 */
private fun quatProduct(p: DoubleArray, q: DoubleArray): DoubleArray {
    val pw = p[0]; val px = p[1]; val py = p[2]; val pz = p[3]
    val qw = q[0]; val qx = q[1]; val qy = q[2]; val qz = q[3]
    return doubleArrayOf(
        pw * qw - px * qx - py * qy - pz * qz,
        pw * qx + px * qw + py * qz - pz * qy,
        pw * qy - px * qz + py * qw + pz * qx,
        pw * qz + px * qy - py * qx + pz * qw,
    )
}

/** 用四元数旋转三维向量（ahrs Quaternion.rotate 使用 to_DCM @ a）。 */
private fun quatRotate(qIn: DoubleArray, v: DoubleArray): DoubleArray {
    val q = normalizeQuat(qIn)
    val w = q[0]; val x = q[1]; val y = q[2]; val z = q[3]
    val r00 = 1.0 - 2.0 * (y * y + z * z)
    val r01 = 2.0 * (x * y - w * z)
    val r02 = 2.0 * (x * z + w * y)
    val r10 = 2.0 * (x * y + w * z)
    val r11 = 1.0 - 2.0 * (x * x + z * z)
    val r12 = 2.0 * (y * z - w * x)
    val r20 = 2.0 * (x * z - w * y)
    val r21 = 2.0 * (w * x + y * z)
    val r22 = 1.0 - 2.0 * (x * x + y * y)
    return doubleArrayOf(
        r00 * v[0] + r01 * v[1] + r02 * v[2],
        r10 * v[0] + r11 * v[1] + r12 * v[2],
        r20 * v[0] + r21 * v[1] + r22 * v[2],
    )
}

/** 由重力加速度求初始姿态四元数（ahrs.common.orientation.acc2q）。 */
private fun acc2q(acc: DoubleArray): DoubleArray {
    val n = norm3(acc[0], acc[1], acc[2])
    if (n <= 0.0) return doubleArrayOf(1.0, 0.0, 0.0, 0.0)
    val ax = acc[0] / n
    val ay = acc[1] / n
    val az = acc[2] / n
    val ex = atan2(ay, az)
    val ey = atan2(-ax, sqrt(ay * ay + az * az))
    val cx2 = cos(ex / 2.0)
    val sx2 = sin(ex / 2.0)
    val cy2 = cos(ey / 2.0)
    val sy2 = sin(ey / 2.0)
    return normalizeQuat(doubleArrayOf(cx2 * cy2, sx2 * cy2, cx2 * sy2, -sx2 * sy2))
}

/**
 * Madgwick IMU 姿态滤波，移植自 ahrs.filters.Madgwick（gain 默认 0.033，IMU 模式）。
 */
class MadgwickFilter(private val gain: Double = 0.033) {

    fun updateImu(qIn: DoubleArray, gyr: DoubleArray, acc: DoubleArray, dt: Double): DoubleArray {
        val q = normalizeQuat(qIn.copyOf())
        if (norm3(gyr[0], gyr[1], gyr[2]) == 0.0) return q

        val prod = quatProduct(q, doubleArrayOf(0.0, gyr[0], gyr[1], gyr[2]))
        val qDot = doubleArrayOf(0.5 * prod[0], 0.5 * prod[1], 0.5 * prod[2], 0.5 * prod[3])

        val aNorm = norm3(acc[0], acc[1], acc[2])
        if (aNorm > 0.0) {
            val ax = acc[0] / aNorm
            val ay = acc[1] / aNorm
            val az = acc[2] / aNorm
            val qw = q[0]; val qx = q[1]; val qy = q[2]; val qz = q[3]
            val f0 = 2.0 * (qx * qz - qw * qy) - ax
            val f1 = 2.0 * (qw * qx + qy * qz) - ay
            val f2 = 2.0 * (0.5 - qx * qx - qy * qy) - az
            if (norm3(f0, f1, f2) > 0.0) {
                // 目标函数雅可比矩阵 J 转置后乘以 f
                val g0 = -2.0 * qy * f0 + 2.0 * qx * f1
                val g1 = 2.0 * qz * f0 + 2.0 * qw * f1 - 4.0 * qx * f2
                val g2 = -2.0 * qw * f0 + 2.0 * qz * f1 - 4.0 * qy * f2
                val g3 = 2.0 * qx * f0 + 2.0 * qy * f1
                val gn = sqrt(g0 * g0 + g1 * g1 + g2 * g2 + g3 * g3)
                if (gn > 0.0) {
                    qDot[0] -= gain * g0 / gn
                    qDot[1] -= gain * g1 / gn
                    qDot[2] -= gain * g2 / gn
                    qDot[3] -= gain * g3 / gn
                }
            }
        }
        return normalizeQuat(
            doubleArrayOf(
                q[0] + qDot[0] * dt,
                q[1] + qDot[1] * dt,
                q[2] + qDot[2] * dt,
                q[3] + qDot[3] * dt,
            )
        )
    }
}

/**
 * IMU 前向位移/速度估计，移植自 stim_math/sensors/imu.py 的 IMUForwardPositionFilter：
 * Madgwick 姿态估计 -> 去重力 -> 三级高通滤波积分 -> 投影到前向向量。
 */
class ImuForwardPositionFilter(private val sampleRate: Double) {
    private var q: DoubleArray? = null
    private val madgwick = MadgwickFilter()
    private val velocity = DoubleArray(3)
    private val position = DoubleArray(3)
    private val accFilters = Array(3) { HighPass(0.5, sampleRate) }
    private val velocityFilters = Array(3) { HighPass(0.5, sampleRate) }
    private val positionFilters = Array(3) { HighPass(0.5, sampleRate) }
    private val forwardVector = doubleArrayOf(0.0, 0.0, 1.0)

    var forwardVelocity: Double = 0.0
        private set
    var forwardPosition: Double = 0.0
        private set

    fun reset() {
        q = null
        velocity.fill(0.0)
        position.fill(0.0)
        forwardVector[0] = 0.0
        forwardVector[1] = 0.0
        forwardVector[2] = 1.0
        forwardVelocity = 0.0
        forwardPosition = 0.0
    }

    fun update(data: ImuData) {
        val gyr = doubleArrayOf(data.gyrX, data.gyrY, data.gyrZ)
        val acc = doubleArrayOf(data.accX, data.accY, data.accZ)
        val dt = 1.0 / data.sampleRate

        if (q == null) {
            q = acc2q(acc)
        }
        val qNow = madgwick.updateImu(q!!, gyr, acc, dt)
        q = qNow

        // 旋转到世界坐标系并去除重力
        val rotatedAcc = quatRotate(qNow, acc)
        val accNoGravity = doubleArrayOf(
            rotatedAcc[0],
            rotatedAcc[1],
            rotatedAcc[2] - GRAVITY_MAGNITUDE,
        )
        val accF = DoubleArray(3) { accFilters[it].update(accNoGravity[it]) }
        for (i in 0..2) velocity[i] += accF[i] * dt
        val velF = DoubleArray(3) { velocityFilters[it].update(velocity[it]) }
        for (i in 0..2) position[i] += velF[i] * dt
        val posF = DoubleArray(3) { positionFilters[it].update(position[it]) }

        // 前向向量：缓慢跟随当前姿态下的设备前方 (-Z)，并归一化。
        // 原版此处的低通增量符号写反（forward - target），这里按语义修正为向 target 靠近。
        val target = quatRotate(qNow, doubleArrayOf(0.0, 0.0, -1.0))
        for (i in 0..2) forwardVector[i] += 0.01 * (target[i] - forwardVector[i])
        val fn = norm3(forwardVector[0], forwardVector[1], forwardVector[2])
        if (fn > 0.0) {
            forwardVector[0] /= fn
            forwardVector[1] /= fn
            forwardVector[2] /= fn
        }

        forwardVelocity = velF[0] * forwardVector[0] + velF[1] * forwardVector[1] + velF[2] * forwardVector[2]
        forwardPosition = posF[0] * forwardVector[0] + posF[1] * forwardVector[1] + posF[2] * forwardVector[2]
    }
}

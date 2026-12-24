package com.restim.mobile.sensor

/** FOC-Stim LSM6DSOX 采样率（原版硬编码）。 */
const val LSM6DSOX_SAMPLERATE_HZ = 104.0

/** IMU 六轴样本：加速度 m/s²，角速度 rad/s。 */
data class ImuData(
    val sampleRate: Double,
    val accX: Double,
    val accY: Double,
    val accZ: Double,
    val gyrX: Double,
    val gyrY: Double,
    val gyrZ: Double,
)

/** AS5311 磁编码器位置（米）。 */
data class As5311Data(val x: Double)

/** 压力传感器读数（帕斯卡）。 */
data class PressureData(val pressure: Double)

/**
 * 解析灵猫（Civet）0xD0 气压消息，返回帕斯卡；非气压消息返回 null。
 * 消息头为 0xD0，下标 9、10 为小端 int16 气压值，单位 0.01 kPa（即该值 * 10 Pa）。
 */
fun parseCivetPressurePa(data: ByteArray): Double? {
    if (data.size < 11) return null
    if ((data[0].toInt() and 0xFF) != 0xD0) return null
    val raw = ((data[9].toInt() and 0xFF) or ((data[10].toInt() and 0xFF) shl 8)).toShort().toInt()
    return raw / 100.0 * 1000.0
}

/** 压力传感器数据来源（对应原版 SensorCategoryPressure 的来源单选）。 */
object PressureSource {
    const val DEVICE = 0
    const val CIVET = 1
}

/** 传感器实时数值，随界面快照下发。 */
data class SensorLive(
    val imuPosition: Double,
    val imuVelocity: Double,
    val imuGyroDps: Double,
    val as5311Position: Double,
    val as5311Decayed: Double,
    val as5311HighPass: Double,
    val as5311Velocity: Double,
    val pressurePa: Double,
    val eomSpeedPercent: Double,
    val eomArousalPa: Double,
    val suppression: Double,
)

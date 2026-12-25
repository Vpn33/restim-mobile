package com.restim.mobile.proto

import java.io.ByteArrayOutputStream

/** 与原版 constants_pb2.py 的 AxisType 枚举完全一致的数值。 */
object AxisType {
    const val AXIS_UNKNOWN = 0
    const val AXIS_POSITION_ALPHA = 1
    const val AXIS_POSITION_BETA = 2
    const val AXIS_POSITION_GAMMA = 3
    const val AXIS_WAVEFORM_AMPLITUDE_AMPS = 11
    const val AXIS_CARRIER_FREQUENCY_HZ = 20
    const val AXIS_PULSE_WIDTH_IN_CYCLES = 21
    const val AXIS_PULSE_RISE_TIME_CYCLES = 22
    const val AXIS_PULSE_FREQUENCY_HZ = 23
    const val AXIS_PULSE_INTERVAL_RANDOM_PERCENT = 24
    const val AXIS_CALIBRATION_3_A = 33
    const val AXIS_CALIBRATION_3_B = 34
    const val AXIS_CALIBRATION_3_C = 35
    const val AXIS_CALIBRATION_3_REDUCTION_IN_CENTER = 36
    const val AXIS_CALIBRATION_4_CENTER = 40
    const val AXIS_CALIBRATION_4_A = 41
    const val AXIS_CALIBRATION_4_B = 42
    const val AXIS_CALIBRATION_4_C = 43
    const val AXIS_CALIBRATION_4_D = 44
    const val AXIS_CALIBRATION_4_REDUCTION_IN_CENTER = 45
    const val AXIS_ELECTRODE_1_POWER = 50
    const val AXIS_ELECTRODE_2_POWER = 51
    const val AXIS_ELECTRODE_3_POWER = 52
    const val AXIS_ELECTRODE_4_POWER = 53
}

/** 输出模式枚举（constants_pb2.py OutputMode）。 */
object OutputMode {
    const val OUTPUT_UNKNOWN = 0
    const val OUTPUT_THREEPHASE = 2
    const val OUTPUT_FOURPHASE = 3
    const val OUTPUT_FOURPHASE_INDIVIDUAL_ELECTRODES = 4
}

/** RPC 请求字段号（与 proto/focstim/focstim_rpc.proto 一致）。 */
object RpcField {
    const val REQUEST_WIFI_PARAMETERS_SET = 507
    const val REQUEST_WIFI_IP_GET = 508
}

/** 手写 protobuf 线格式读取结果。 */
sealed class WireValue {
    class Var(val value: Long) : WireValue()
    class F32(val value: Float) : WireValue()
    class F64(val value: Double) : WireValue()
    class Bytes(val value: ByteArray) : WireValue()
}

/** 解析后的 protobuf 消息：字段号 -> 值列表。 */
class ProtoMessage(private val fields: Map<Int, List<WireValue>>) {
    fun has(field: Int): Boolean = fields.containsKey(field)

    fun varint(field: Int): Long? {
        return (fields[field]?.lastOrNull() as? WireValue.Var)?.value
    }

    fun int(field: Int, default: Int = 0): Int = (varint(field) ?: default.toLong()).toInt()

    fun float(field: Int, default: Float = 0f): Float {
        return when (val v = fields[field]?.lastOrNull()) {
            is WireValue.F32 -> v.value
            is WireValue.F64 -> v.value.toFloat()
            is WireValue.Var -> v.value.toFloat()
            else -> default
        }
    }

    fun double(field: Int, default: Double = 0.0): Double {
        return when (val v = fields[field]?.lastOrNull()) {
            is WireValue.F32 -> v.value.toDouble()
            is WireValue.F64 -> v.value
            is WireValue.Var -> v.value.toDouble()
            else -> default
        }
    }

    fun bool(field: Int): Boolean = (varint(field) ?: 0L) != 0L

    fun bytes(field: Int): ByteArray? = (fields[field]?.lastOrNull() as? WireValue.Bytes)?.value

    fun message(field: Int): ProtoMessage? = bytes(field)?.let { parseProto(it) }

    fun string(field: Int): String? = bytes(field)?.toString(Charsets.UTF_8)
}

private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int> {
    var i = start
    var shift = 0
    var result = 0L
    while (true) {
        val b = data[i].toInt() and 0xFF
        i++
        result = result or ((b and 0x7F).toLong() shl shift)
        if ((b and 0x80) == 0) break
        shift += 7
        if (shift > 63) break
    }
    return result to i
}

/** 极简 protobuf 解码（仅支持本项目用到的线类型）。 */
fun parseProto(data: ByteArray): ProtoMessage {
    val map = HashMap<Int, ArrayList<WireValue>>()
    var i = 0
    while (i < data.size) {
        val (key, nextI) = readVarint(data, i)
        i = nextI
        val field = (key ushr 3).toInt()
        val wireType = (key and 7L).toInt()
        if (wireType != 0 && wireType != 1 && wireType != 2 && wireType != 5) break
        val value: WireValue = when (wireType) {
            0 -> {
                val (v, ni) = readVarint(data, i)
                i = ni
                WireValue.Var(v)
            }
            1 -> {
                var bits = 0L
                for (k in 0 until 8) {
                    bits = bits or ((data[i + k].toLong() and 0xFF) shl (8 * k))
                }
                i += 8
                WireValue.F64(Double.fromBits(bits))
            }
            2 -> {
                val (lenL, ni) = readVarint(data, i)
                i = ni
                val len = lenL.toInt()
                val bytes = data.copyOfRange(i, i + len)
                i += len
                WireValue.Bytes(bytes)
            }
            else -> {
                var bits = 0
                for (k in 0 until 4) {
                    bits = bits or ((data[i + k].toInt() and 0xFF) shl (8 * k))
                }
                i += 4
                WireValue.F32(Float.fromBits(bits))
            }
        }
        map.getOrPut(field) { ArrayList() }.add(value)
    }
    return ProtoMessage(map)
}

/** 极简 protobuf 编码器。 */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    private fun writeVarint(value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                break
            }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
    }

    private fun tag(field: Int, wireType: Int) {
        writeVarint(((field.toLong() shl 3) or wireType.toLong()))
    }

    fun varint(field: Int, value: Long): ProtoWriter {
        tag(field, 0)
        writeVarint(value)
        return this
    }

    fun bool(field: Int, value: Boolean): ProtoWriter = varint(field, if (value) 1L else 0L)

    fun float(field: Int, value: Float): ProtoWriter {
        tag(field, 5)
        val bits = value.toRawBits()
        for (k in 0 until 4) out.write((bits ushr (8 * k)) and 0xFF)
        return this
    }

    fun bytes(field: Int, value: ByteArray): ProtoWriter {
        tag(field, 2)
        writeVarint(value.size.toLong())
        out.write(value)
        return this
    }

    fun message(field: Int, body: ByteArray): ProtoWriter = bytes(field, body)

    fun string(field: Int, value: String): ProtoWriter = bytes(field, value.toByteArray(Charsets.UTF_8))

    fun toByteArray(): ByteArray = out.toByteArray()
}

// ---------------- FOC-Stim RPC 消息解析 ----------------

data class FirmwareVersion(val major: Int, val minor: Int, val revision: Int, val branch: String)
data class ResponseFirmwareVersion(val board: Int, val stm32: FirmwareVersion?)
data class Capabilities(
    val threephase: Boolean,
    val fourphase: Boolean,
    val battery: Boolean,
    val deviceVolume: Boolean,
    val maximumWaveformAmplitudeAmps: Float,
    val lsm6dsox: Boolean,
)
data class ImuSensitivity(val accSensitivity: Float, val gyrSensitivity: Float)
data class ParsedResponse(
    val id: Int,
    val hasError: Boolean,
    val errorCode: Int,
    val firmware: ResponseFirmwareVersion?,
    val capabilities: Capabilities?,
    val hasSignalStart: Boolean,
    val imuStart: ImuSensitivity?,
    val hasAxisMoveTo: Boolean,
    /** ResponseWifiParametersSet（字段 507）是否出现。 */
    val hasWifiParametersSet: Boolean = false,
    /** ResponseWifiIPGet（字段 508）返回的设备 IP（大端 uint32）；未获取到为 0。 */
    val wifiIp: Int? = null,
)

data class ParsedRpcMessage(
    val response: ParsedResponse?,
    val notification: ParsedNotification?,
)

sealed class ParsedNotification {
    object Boot : ParsedNotification()
    data class DeviceVolume(val volume: Float, val locked: Boolean) : ParsedNotification()
    data class SignalStats(
        val actualPulseFrequency: Float,
        val vDrive: Float,
        val transformerUtilization: Float,
        val voltageUtilization: Float,
    ) : ParsedNotification()
    data class SkinResistance(
        val resistanceA: Float, val reluctanceA: Float,
        val resistanceB: Float, val reluctanceB: Float,
        val resistanceC: Float, val reluctanceC: Float,
        val resistanceD: Float, val reluctanceD: Float,
    ) : ParsedNotification()
    data class Battery(val batteryVoltage: Float, val batterySoc: Float) : ParsedNotification()
    data class Lsm6dsox(
        val accX: Int, val accY: Int, val accZ: Int,
        val gyrX: Int, val gyrY: Int, val gyrZ: Int,
    ) : ParsedNotification()
    data class Pressure(val pressure: Float) : ParsedNotification()
    data class DebugAs5311(val raw: Int, val tracked: Int, val flags: Int) : ParsedNotification()
    data class DebugString(val message: String) : ParsedNotification()
    data class Other(val kind: Int) : ParsedNotification()
}

fun parseRpcMessage(data: ByteArray): ParsedRpcMessage? {
    val rpc = parseProto(data)
    val responseBytes = rpc.bytes(4)
    val notificationBytes = rpc.bytes(5)
    return ParsedRpcMessage(
        response = responseBytes?.let { parseResponse(it) },
        notification = notificationBytes?.let { parseNotification(it) },
    )
}

private fun parseResponse(data: ByteArray): ParsedResponse {
    val msg = parseProto(data)
    val id = msg.int(1)
    val error = msg.message(3)
    val fwMsg = msg.message(500)
    var firmware: ResponseFirmwareVersion? = null
    if (fwMsg != null) {
        val stm = fwMsg.message(3)
        val fw = if (stm != null) {
            FirmwareVersion(
                major = stm.int(1),
                minor = stm.int(2),
                revision = stm.int(3),
                branch = stm.string(4) ?: "",
            )
        } else null
        firmware = ResponseFirmwareVersion(board = fwMsg.int(1), stm32 = fw)
    }
    val capsMsg = msg.message(501)
    val caps = capsMsg?.let {
        Capabilities(
            threephase = it.bool(1),
            fourphase = it.bool(2),
            battery = it.bool(3),
            deviceVolume = it.bool(4),
            maximumWaveformAmplitudeAmps = it.float(5),
            lsm6dsox = it.bool(6),
        )
    }
    val imuMsg = msg.message(600)
    val imu = imuMsg?.let { ImuSensitivity(accSensitivity = it.float(1), gyrSensitivity = it.float(2)) }
    val wifiIpMsg = msg.message(RpcField.REQUEST_WIFI_IP_GET)
    return ParsedResponse(
        id = id,
        hasError = error != null,
        errorCode = error?.int(1) ?: 0,
        firmware = firmware,
        capabilities = caps,
        hasSignalStart = msg.has(502),
        imuStart = imu,
        hasAxisMoveTo = msg.has(5),
        hasWifiParametersSet = msg.has(RpcField.REQUEST_WIFI_PARAMETERS_SET),
        wifiIp = wifiIpMsg?.varint(1)?.toInt() ?: if (wifiIpMsg != null) 0 else null,
    )
}

private fun parseNotification(data: ByteArray): ParsedNotification {
    val n = parseProto(data)
    return when {
        n.has(1) -> ParsedNotification.Boot
        n.has(2) -> {
            val m = n.message(2)!!
            ParsedNotification.DeviceVolume(volume = m.float(1), locked = m.bool(2))
        }
        n.has(11) -> parseSkinResistance(n.message(11)!!)
        n.has(6) -> {
            val m = n.message(6)!!
            ParsedNotification.SignalStats(
                actualPulseFrequency = m.float(1),
                vDrive = m.float(2),
                transformerUtilization = m.float(3),
                voltageUtilization = m.float(4),
            )
        }
        n.has(7) -> {
            val m = n.message(7)!!
            ParsedNotification.Battery(batteryVoltage = m.float(1), batterySoc = m.float(3))
        }
        n.has(8) -> {
            val m = n.message(8)!!
            ParsedNotification.Lsm6dsox(
                accX = m.varint(1)?.toInt() ?: 0,
                accY = m.varint(2)?.toInt() ?: 0,
                accZ = m.varint(3)?.toInt() ?: 0,
                gyrX = m.varint(4)?.toInt() ?: 0,
                gyrY = m.varint(5)?.toInt() ?: 0,
                gyrZ = m.varint(6)?.toInt() ?: 0,
            )
        }
        n.has(9) -> {
            val m = n.message(9)!!
            ParsedNotification.Pressure(pressure = m.float(1))
        }
        n.has(1000) -> ParsedNotification.DebugString(n.message(1000)?.string(1) ?: "")
        n.has(1001) -> {
            val m = n.message(1001)!!
            ParsedNotification.DebugAs5311(
                raw = m.varint(1)?.toInt() ?: 0,
                tracked = m.varint(2)?.toInt() ?: 0,
                flags = m.varint(3)?.toInt() ?: 0,
            )
        }
        n.has(3) -> ParsedNotification.Other(3)
        n.has(4) -> ParsedNotification.Other(4)
        n.has(5) -> ParsedNotification.Other(5)
        n.has(8) -> ParsedNotification.Other(8)
        n.has(9) -> ParsedNotification.Other(9)
        n.has(10) -> ParsedNotification.Other(10)
        n.has(1001) -> ParsedNotification.Other(1001)
        n.has(1002) -> ParsedNotification.Other(1002)
        n.has(1003) -> ParsedNotification.Other(1003)
        else -> ParsedNotification.Other(0)
    }
}

private fun parseSkinResistance(m: ProtoMessage): ParsedNotification.SkinResistance {
    return ParsedNotification.SkinResistance(
        resistanceA = m.float(1), reluctanceA = m.float(2),
        resistanceB = m.float(3), reluctanceB = m.float(4),
        resistanceC = m.float(5), reluctanceC = m.float(6),
        resistanceD = m.float(7), reluctanceD = m.float(8),
    )
}

/** 构造 RpcMessage { request = ... } 的字节。 */
fun buildRequestMessage(id: Int, field: Int, body: ByteArray): ByteArray {
    val request = ProtoWriter().varint(1, id.toLong()).message(field, body).toByteArray()
    return ProtoWriter().message(2, request).toByteArray()
}

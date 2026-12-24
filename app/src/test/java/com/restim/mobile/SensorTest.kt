package com.restim.mobile

import com.restim.mobile.math.clip
import com.restim.mobile.proto.ParsedNotification
import com.restim.mobile.proto.ProtoWriter
import com.restim.mobile.proto.parseRpcMessage
import com.restim.mobile.sensor.As5311AbsoluteNode
import com.restim.mobile.sensor.EomController
import com.restim.mobile.sensor.HighPass
import com.restim.mobile.sensor.MadgwickFilter
import com.restim.mobile.sensor.PressureAbsoluteNode
import com.restim.mobile.sensor.PressureData
import com.restim.mobile.sensor.SensorManager
import com.restim.mobile.sensor.SensorParameters
import com.restim.mobile.sensor.parseCivetPressurePa
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 传感器数学与逻辑对照测试：参考值由原版 Python 公式（filters.py / eom.py / ahrs Madgwick）计算得到。
 */
class SensorTest {

    @Test
    fun highPassMatchesPython() {
        val hp = HighPass(0.5, 104.0)
        val expected = doubleArrayOf(
            0.98511981, 0.95580226, 0.92735721, 0.8997587, 0.87298153,
            0.84700126, 0.82179417, 0.79733726, 0.77360819, 0.75058531,
            -0.25687221, -0.24922759, -0.24181048, -0.23461411, -0.2276319,
        )
        val actual = DoubleArray(15) { i -> hp.update(if (i < 10) 1.0 else 0.0) }
        for (i in expected.indices) {
            assertEquals("step $i", expected[i], actual[i], 1e-7)
        }
    }

    @Test
    fun madgwickMatchesAhrsReference() {
        // acc2q([0.5, 0.2, 9.7]) -> q；再以 gyr=[0.1,0.2,0.3] 更新一帧
        val q0 = doubleArrayOf(
            0.9996155097718965, 0.010304219505078245, -0.02574073189432978, 0.00026534017236393983,
        )
        val filter = MadgwickFilter()
        val q1 = filter.updateImu(
            q0,
            doubleArrayOf(0.1, 0.2, 0.3),
            doubleArrayOf(0.5, 0.2, 9.7),
            1.0 / 104.0,
        )
        val expected = doubleArrayOf(
            0.9996417867312433, 0.0106472065380718, -0.02449379863379226, 0.0017288846666684,
        )
        for (i in expected.indices) {
            assertEquals("q[$i]", expected[i], q1[i], 1e-7)
        }
        // 陀螺仪为零时姿态保持不变
        val q2 = filter.updateImu(q1, doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.5, 0.2, 9.7), 1.0 / 104.0)
        assertArrayEquals(q1, q2, 1e-9)
    }

    @Test
    fun eomMatchesPythonReference() {
        val eom = EomController()
        eom.minSpeed = 0.7
        eom.rampTime = 30.0
        val pressures = doubleArrayOf(0.0, 100.0, 500.0, 1500.0, 2000.0, 1800.0, 1800.0, 1200.0, 400.0, 400.0, 3000.0, 200.0)
        val expectedArousal = doubleArrayOf(
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 2600.0,
        )
        val expectedSpeed = doubleArrayOf(
            0.7, 0.7002, 0.7004, 0.7006, 0.7008, 0.701, 0.7012, 0.7014, 0.7016, 0.7018, 0.702, 0.7,
        )
        for (i in pressures.indices) {
            eom.update(pressures[i])
            assertEquals("arousal $i", expectedArousal[i], eom.arousal, 1e-6)
            assertEquals("speed $i", expectedSpeed[i], eom.speed, 1e-7)
        }
    }

    @Test
    fun civetPressureParsing() {
        // 0xD0 消息：下标 9/10 为小端 int16（0.01 kPa）
        val msg = ByteArray(17)
        msg[0] = 0xD0.toByte()
        msg[1] = 0x01
        msg[9] = 0x16
        msg[10] = 0x03
        assertEquals(7900.0, parseCivetPressurePa(msg)!!, 1e-9)

        msg[9] = 0xA8.toByte()
        msg[10] = 0x06
        assertEquals(17040.0, parseCivetPressurePa(msg)!!, 1e-9)

        // 负数（小端 0xFF9C = -100 -> -1000 Pa）
        msg[9] = 0x9C.toByte()
        msg[10] = 0xFF.toByte()
        assertEquals(-1000.0, parseCivetPressurePa(msg)!!, 1e-9)

        // 非 0xD0 消息忽略
        msg[0] = 0x66
        assertNull(parseCivetPressurePa(msg))
        assertNull(parseCivetPressurePa(ByteArray(5)))
    }

    @Test
    fun pressureAbsoluteAndSuppressionMatchOriginal() {
        val manager = SensorManager()
        val node = manager.pressureAbsolute
        node.enabled = true
        node.threshold = 0.0
        node.range = 1000.0
        node.volumeChange = -50.0 // 超过阈值时音量减半
        manager.onPressure(PressureData(1000.0))

        val noSuppression = SensorParameters(1.0)
        manager.process(noSuppression, 0.0)
        assertEquals(0.5, noSuppression.volume, 1e-9)

        val halfSuppression = SensorParameters(1.0)
        manager.process(halfSuppression, 0.5)
        assertEquals(0.75, halfSuppression.volume, 1e-9)

        val fullSuppression = SensorParameters(1.0)
        manager.process(fullSuppression, 1.0)
        assertEquals(1.0, fullSuppression.volume, 1e-9)

        // 节点未启用时不产生影响
        node.enabled = false
        val disabled = SensorParameters(1.0)
        manager.process(disabled, 0.0)
        assertEquals(1.0, disabled.volume, 1e-9)
    }

    @Test
    fun protoSensorNotificationsParse() {
        // NotificationLSM6DSOX（字段 8）：int32 原始计数，包含负数
        val imuBody = ProtoWriter()
            .varint(1, -5L)
            .varint(2, 10L)
            .varint(3, 16128L)
            .varint(4, -100L)
            .varint(5, 200L)
            .varint(6, -300L)
            .toByteArray()
        val imuMsg = ProtoWriter().message(8, imuBody).toByteArray()
        val imuRpc = parseRpcMessage(ProtoWriter().message(5, imuMsg).toByteArray())
        val imu = imuRpc?.notification as ParsedNotification.Lsm6dsox
        assertEquals(-5, imu.accX)
        assertEquals(10, imu.accY)
        assertEquals(16128, imu.accZ)
        assertEquals(-100, imu.gyrX)
        assertEquals(200, imu.gyrY)
        assertEquals(-300, imu.gyrZ)

        // NotificationPressure（字段 9）：float 压力值 Pa
        val pressureMsg = ProtoWriter()
            .message(9, ProtoWriter().float(1, 7850.5f).toByteArray())
            .toByteArray()
        val pressure = parseRpcMessage(ProtoWriter().message(5, pressureMsg).toByteArray())
            ?.notification as ParsedNotification.Pressure
        assertEquals(7850.5f, pressure.pressure, 0.001f)

        // NotificationDebugAS5311（字段 1001）：tracked=2048 -> 1mm
        val asBody = ProtoWriter().varint(1, 123L).varint(2, 2048L).varint(3, 0L).toByteArray()
        val asMsg = ProtoWriter().message(1001, asBody).toByteArray()
        val asNotif = parseRpcMessage(ProtoWriter().message(5, asMsg).toByteArray())
            ?.notification as ParsedNotification.DebugAs5311
        assertEquals(123, asNotif.raw)
        assertEquals(2048, asNotif.tracked)
        assertEquals(0, asNotif.flags)
        assertEquals(0.001, asNotif.tracked * (2000.0 / 4096.0) * 1e-6, 1e-12)

        // Response（字段 600）中的 IMU 灵敏度
        val sensBody = ProtoWriter().float(1, 0.122f).float(2, 17.5f).toByteArray()
        val resp = ProtoWriter().varint(1, 7L).message(600, sensBody).toByteArray()
        val rpc = parseRpcMessage(ProtoWriter().message(4, resp).toByteArray())
        val sens = rpc?.response?.imuStart
        assertEquals(0.122f, sens!!.accSensitivity, 1e-6f)
        assertEquals(17.5f, sens.gyrSensitivity, 1e-6f)
    }

    @Test
    fun as5311AbsoluteEnvelopeDecay() {
        val node = As5311AbsoluteNode()
        node.enabled = true
        node.threshold = 0.01
        node.range = 0.01
        node.volumeChange = -100.0
        // 手动验证纯处理逻辑：decayedPosition 为 0 时不衰减音量（端点钳制到 yp[0] = 1）
        val p0 = SensorParameters(1.0)
        node.process(p0)
        assertEquals(1.0, p0.volume, 1e-9)
        // 处理逻辑与 clip 边界
        assertEquals(1.0, clip(1.5, 0.0, 1.0), 0.0)
    }
}

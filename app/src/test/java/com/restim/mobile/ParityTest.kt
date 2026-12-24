package com.restim.mobile

import com.restim.mobile.engine.DeviceConfig
import com.restim.mobile.engine.DeviceMode
import com.restim.mobile.engine.EngineAxes
import com.restim.mobile.engine.FourPhaseFocAlgorithm
import com.restim.mobile.engine.ThreePhaseFocAlgorithm
import com.restim.mobile.math.Clock
import com.restim.mobile.math.ConstantAxis
import com.restim.mobile.math.PulseFrequencyCalibration
import com.restim.mobile.math.TauCalibration
import com.restim.mobile.math.TemporalAxis
import com.restim.mobile.math.ThreePhaseCoordinateTransform
import com.restim.mobile.math.ThreePhaseCoordinateTransformMapToEdge
import com.restim.mobile.math.ThreePhaseSignalGenerator
import com.restim.mobile.math.constrain4pAmplitudes
import com.restim.mobile.math.intensityRatioToUdLr
import com.restim.mobile.math.udLrToIntensityRatio
import com.restim.mobile.pattern.MousePattern4
import com.restim.mobile.pattern.createFourPhasePatterns
import com.restim.mobile.pattern.createThreePhasePatterns
import com.restim.mobile.proto.AxisType
import com.restim.mobile.proto.Hdlc
import com.restim.mobile.proto.ParsedNotification
import com.restim.mobile.proto.ProtoWriter
import com.restim.mobile.proto.buildRequestMessage
import com.restim.mobile.proto.parseRpcMessage
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 与 restim-master 原版 Python 实现的逐项数值对比测试。 */
class ParityTest {

    @After
    fun tearDown() {
        Clock.testTime = null
    }

    private fun hexToBytes(s: String): ByteArray {
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            out[i] = s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun bytesToHex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    @Test
    fun hdlcMatchesOriginal() {
        for (case in TestVectors.hdlc) {
            val payload = hexToBytes(case.payloadHex)
            val frame = Hdlc.encode(payload)
            assertEquals(case.frameHex, bytesToHex(frame))
            // 逐字节喂入解析器，验证分片处理
            val reader = Hdlc()
            val frames = ArrayList<ByteArray>()
            for (b in frame) frames.addAll(reader.parse(byteArrayOf(b)))
            assertEquals(1, frames.size)
            assertArrayEquals(payload, frames[0])
        }
    }

    @Test
    fun requestEncodingMatchesOriginal() {
        val lsmBody = ProtoWriter().float(1, 104f).float(2, 4f).float(3, 500f).toByteArray()
        val actual = mapOf(
            "firmware" to buildRequestMessage(7, 500, ByteArray(0)),
            "caps" to buildRequestMessage(8, 501, ByteArray(0)),
            "lsm_start" to buildRequestMessage(9, 600, lsmBody),
            "signal_start_3" to buildRequestMessage(10, 502, ProtoWriter().varint(1, 2).toByteArray()),
            "signal_start_4" to buildRequestMessage(11, 502, ProtoWriter().varint(1, 4).toByteArray()),
            "signal_stop" to buildRequestMessage(12, 503, ByteArray(0)),
            "axis_move" to buildRequestMessage(
                13, 5,
                ProtoWriter()
                    .varint(1, AxisType.AXIS_PULSE_FREQUENCY_HZ.toLong())
                    .float(3, 46.666668f)
                    .varint(4, 30)
                    .toByteArray()
            ),
        )
        for ((key, bytes) in actual) {
            assertEquals("request $key", TestVectors.requests[key], bytesToHex(bytes))
        }
    }

    @Test
    fun responsesParseOriginalBytes() {
        val fw = parseRpcMessage(hexToBytes(TestVectors.responses["firmware"]!!))!!.response!!
        assertEquals(101, fw.id)
        val f = fw.firmware!!
        assertEquals(2, f.board)
        assertEquals(2, f.stm32!!.major)
        assertEquals(0, f.stm32!!.minor)
        assertEquals("main", f.stm32!!.branch)

        val capsResp = parseRpcMessage(hexToBytes(TestVectors.responses["caps"]!!))!!.response!!
        val caps = capsResp.capabilities!!
        assertEquals(102, capsResp.id)
        assertTrue(caps.threephase && caps.fourphase && caps.battery && caps.deviceVolume && caps.lsm6dsox)
        assertEquals(0.2f, caps.maximumWaveformAmplitudeAmps, 1e-6f)

        val lsm = parseRpcMessage(hexToBytes(TestVectors.responses["lsm"]!!))!!.response!!
        assertEquals(103, lsm.id)
        assertEquals(0.001f, lsm.imuStart!!.accSensitivity, 1e-6f)
        assertEquals(0.002f, lsm.imuStart!!.gyrSensitivity, 1e-6f)

        val start = parseRpcMessage(hexToBytes(TestVectors.responses["signal_start"]!!))!!.response!!
        assertEquals(104, start.id)
        assertTrue(start.hasSignalStart)
        assertEquals(false, start.hasError)

        val axis = parseRpcMessage(hexToBytes(TestVectors.responses["axis"]!!))!!.response!!
        assertEquals(106, axis.id)
        assertTrue(axis.hasAxisMoveTo)

        val err = parseRpcMessage(hexToBytes(TestVectors.responses["error"]!!))!!.response!!
        assertEquals(105, err.id)
        assertTrue(err.hasError)
        assertEquals(4, err.errorCode)
    }

    @Test
    fun notificationsParseOriginalBytes() {
        val boot = parseRpcMessage(hexToBytes(TestVectors.notifications["boot"]!!))!!.notification
        assertTrue(boot is ParsedNotification.Boot)

        val vol = parseRpcMessage(hexToBytes(TestVectors.notifications["device_volume"]!!))!!.notification
            as ParsedNotification.DeviceVolume
        assertEquals(0.44f, vol.volume, 1e-6f)
        assertTrue(vol.locked)

        val stats = parseRpcMessage(hexToBytes(TestVectors.notifications["signal_stats"]!!))!!.notification
            as ParsedNotification.SignalStats
        assertEquals(46.6f, stats.actualPulseFrequency, 1e-4f)
        assertEquals(0.25f, stats.transformerUtilization, 1e-6f)
        assertEquals(0.4f, stats.voltageUtilization, 1e-6f)

        val skin = parseRpcMessage(hexToBytes(TestVectors.notifications["skin"]!!))!!.notification
            as ParsedNotification.SkinResistance
        assertEquals(294f, skin.resistanceA, 1e-6f)
        assertEquals(-32f, skin.reluctanceA, 1e-6f)
        assertEquals(123f, skin.resistanceB, 1e-6f)
        assertEquals(-4f, skin.reluctanceB, 1e-6f)
        assertEquals(5f, skin.resistanceC, 1e-6f)
        assertEquals(6f, skin.reluctanceC, 1e-6f)
        assertEquals(7f, skin.resistanceD, 1e-6f)
        assertEquals(8f, skin.reluctanceD, 1e-6f)

        val bat = parseRpcMessage(hexToBytes(TestVectors.notifications["battery"]!!))!!.notification
            as ParsedNotification.Battery
        assertEquals(0.44f, bat.batterySoc, 1e-6f)

        val debug = parseRpcMessage(hexToBytes(TestVectors.notifications["debug_string"]!!))!!.notification
            as ParsedNotification.DebugString
        assertEquals("hello debug", debug.message)
    }

    @Test
    fun calibrationMathMatchesOriginal() {
        for (c in TestVectors.udLrToIntensity) {
            val out = udLrToIntensityRatio(c.ud, c.lr)
            for (i in 0..2) assertEquals("udlr[$i]", c.out[i], out[i], 1e-9)
        }
        for (c in TestVectors.intensityToUdLr) {
            val (ud, lr) = intensityRatioToUdLr(c.a, c.b, c.c)
            assertEquals("ud", c.ud, ud, 1e-6)
            assertEquals("lr", c.lr, lr, 1e-6)
        }
        val tr = ThreePhaseCoordinateTransform(30.0, true, 0.9, -0.7, -0.8, 0.85)
        val fwd = tr.transform(0.4, -0.3)
        assertEquals(TestVectors.transformFwd[0], fwd.first, 1e-9)
        assertEquals(TestVectors.transformFwd[1], fwd.second, 1e-9)
        val inv = tr.inverseTransform(fwd.first, fwd.second)
        assertEquals(TestVectors.transformInv[0], inv.first, 1e-9)
        assertEquals(TestVectors.transformInv[1], inv.second, 1e-9)

        val edge = ThreePhaseCoordinateTransformMapToEdge(15.0, 180.0, true)
        val e = edge.transform(0.25, -0.5)
        assertEquals(TestVectors.mapToEdge[0], e.first, 1e-9)
        assertEquals(TestVectors.mapToEdge[1], e.second, 1e-9)

        for (c in TestVectors.constrain4p) {
            val out = constrain4pAmplitudes(c.input[0], c.input[1], c.input[2], c.input[3])
            for (i in 0..3) assertEquals("constrain[$i]", c.output[i], out[i], 1e-12)
        }
        for ((input, expected) in TestVectors.pfCalibration) {
            assertEquals("pf $input", expected, PulseFrequencyCalibration.scale(input), 1e-12)
        }
        assertEquals(
            "tau derating",
            TestVectors.tauDerating,
            TauCalibration.deratingFactor(1000.0, 700.0, 355e-6),
            1e-12,
        )
        for ((ab, expected) in TestVectors.channelAmp) {
            val actual = ThreePhaseSignalGenerator.channelAmplitude(ab[0], ab[1])
            for (i in 0..3) assertEquals("channel[$i]", expected[i], actual[i], 1e-7)
        }
    }

    private val axisIds = mapOf(
        "AXIS_POSITION_ALPHA" to AxisType.AXIS_POSITION_ALPHA,
        "AXIS_POSITION_BETA" to AxisType.AXIS_POSITION_BETA,
        "AXIS_WAVEFORM_AMPLITUDE_AMPS" to AxisType.AXIS_WAVEFORM_AMPLITUDE_AMPS,
        "AXIS_CARRIER_FREQUENCY_HZ" to AxisType.AXIS_CARRIER_FREQUENCY_HZ,
        "AXIS_PULSE_WIDTH_IN_CYCLES" to AxisType.AXIS_PULSE_WIDTH_IN_CYCLES,
        "AXIS_PULSE_RISE_TIME_CYCLES" to AxisType.AXIS_PULSE_RISE_TIME_CYCLES,
        "AXIS_PULSE_FREQUENCY_HZ" to AxisType.AXIS_PULSE_FREQUENCY_HZ,
        "AXIS_PULSE_INTERVAL_RANDOM_PERCENT" to AxisType.AXIS_PULSE_INTERVAL_RANDOM_PERCENT,
        "AXIS_CALIBRATION_3_A" to AxisType.AXIS_CALIBRATION_3_A,
        "AXIS_CALIBRATION_3_B" to AxisType.AXIS_CALIBRATION_3_B,
        "AXIS_CALIBRATION_3_C" to AxisType.AXIS_CALIBRATION_3_C,
        "AXIS_CALIBRATION_3_REDUCTION_IN_CENTER" to AxisType.AXIS_CALIBRATION_3_REDUCTION_IN_CENTER,
        "AXIS_CALIBRATION_4_A" to AxisType.AXIS_CALIBRATION_4_A,
        "AXIS_CALIBRATION_4_B" to AxisType.AXIS_CALIBRATION_4_B,
        "AXIS_CALIBRATION_4_C" to AxisType.AXIS_CALIBRATION_4_C,
        "AXIS_CALIBRATION_4_D" to AxisType.AXIS_CALIBRATION_4_D,
        "AXIS_CALIBRATION_4_REDUCTION_IN_CENTER" to AxisType.AXIS_CALIBRATION_4_REDUCTION_IN_CENTER,
        "AXIS_ELECTRODE_1_POWER" to AxisType.AXIS_ELECTRODE_1_POWER,
        "AXIS_ELECTRODE_2_POWER" to AxisType.AXIS_ELECTRODE_2_POWER,
        "AXIS_ELECTRODE_3_POWER" to AxisType.AXIS_ELECTRODE_3_POWER,
        "AXIS_ELECTRODE_4_POWER" to AxisType.AXIS_ELECTRODE_4_POWER,
    )

    private fun assertParams(expected: Map<String, Double>, actual: Map<Int, Double>) {
        assertEquals("param count", expected.size, actual.size)
        for ((name, exp) in expected) {
            val id = axisIds[name] ?: error("unknown axis $name")
            val value = actual[id] ?: error("missing axis $name")
            assertEquals(name, exp, value, 1e-9)
        }
    }

    @Test
    fun threePhaseAlgorithmMatchesOriginal() {
        for (burst in listOf(true, false)) {
            for (adjust in listOf(true, false)) {
                val axes = EngineAxes()
                Clock.testTime = 100.0
                axes.alpha.add(0.3)
                axes.beta.add(-0.2)
                axes.calNeutral.add(1.5)
                axes.calRight.add(-0.8)
                axes.calCenter.add(-2.5)
                axes.masterVolume.add(0.25)
                axes.apiVolume.add(1.0)
                axes.inactivityVolume.add(0.8)
                axes.externalVolume.add(0.9)
                axes.transformEnabled.set(1.0)
                axes.transformRotation.set(30.0)
                axes.transformMirror.set(1.0)
                axes.transformTop.set(0.9)
                axes.transformBottom.set(-0.7)
                axes.transformLeft.set(-0.8)
                axes.transformRight.set(0.85)
                axes.mapToEdgeEnabled.set(0.0)
                axes.carrierFrequency.set(1234.0)
                axes.pulseFrequency.set(50.0)
                axes.pulseWidth.set(7.5)
                axes.pulseIntervalRandom.set(0.2)
                axes.pulseRiseTime.set(12.0)
                axes.tau.set(355.0)
                axes.enablePulseFreqAdjust.set(if (adjust) 1.0 else 0.0)
                axes.enableBurstGap.set(if (burst) 1.0 else 0.0)
                Clock.testTime = 200.0

                val alg = ThreePhaseFocAlgorithm(
                    axes, DeviceConfig(DeviceMode.THREE_PHASE, 500.0, 1800.0, 0.15)
                )
                val key = "burst${if (burst) 1 else 0}_adj${if (adjust) 1 else 0}"
                assertParams(TestVectors.alg3[key]!!, alg.parameterDict())
            }
        }
    }

    @Test
    fun fourPhaseAlgorithmMatchesOriginal() {
        val axes = EngineAxes()
        Clock.testTime = 100.0
        axes.intensityA.add(0.3)
        axes.intensityB.add(0.6)
        axes.intensityC.add(0.1)
        axes.intensityD.add(0.9)
        axes.masterVolume.add(0.25)
        axes.apiVolume.add(1.0)
        axes.inactivityVolume.add(0.8)
        axes.externalVolume.add(0.9)
        axes.cal4A.set(0.5)
        axes.cal4B.set(-1.0)
        axes.cal4C.set(-2.0)
        axes.cal4D.set(-3.0)
        axes.cal4CenterReduction.set(0.12)
        axes.carrierFrequency.set(800.0)
        axes.pulseFrequency.set(80.0)
        axes.pulseWidth.set(4.5)
        axes.pulseIntervalRandom.set(0.15)
        axes.pulseRiseTime.set(6.0)
        axes.tau.set(400.0)
        axes.enablePulseFreqAdjust.set(1.0)
        axes.enableBurstGap.set(1.0)
        Clock.testTime = 200.0

        val alg = FourPhaseFocAlgorithm(
            axes, DeviceConfig(DeviceMode.FOUR_PHASE, 500.0, 1800.0, 0.15)
        )
        assertParams(TestVectors.alg4, alg.parameterDict())
    }

    @Test
    fun threePhasePatternsMatchOriginal() {
        val patterns = createThreePhasePatterns(null, null)
        assertEquals(
            listOf(
                "Mouse", "Circle", "Butterfly Curve", "Deep Throb", "Figure 8", "Jerky Stroke",
                "Lightning Strike", "Micro Circles", "Orbiting Circles", "Random Walk", "Rose Curve",
                "Spirograph", "Tremor Circle", "Tri-Phase panning (ᴒ)", "Tri-Phase panning (∧)",
                "Vertical Oscillation", "W Shape",
            ),
            patterns.map { it.name },
        )
        val byName = patterns.associateBy { it.name }
        for ((name, expected) in TestVectors.patterns3) {
            val pattern = byName[name] ?: error("missing pattern $name")
            var result = DoubleArray(2)
            repeat(5) { result = pattern.update(1.0 / 60.0) }
            assertEquals("$name alpha", expected[0], result[0], 1e-9)
            assertEquals("$name beta", expected[1], result[1], 1e-9)
        }
    }

    @Test
    fun fourPhasePatternsMatchOriginal() {
        val mouse = MousePattern4(ConstantAxis(0.0), ConstantAxis(0.0), ConstantAxis(0.0), ConstantAxis(0.0))
        val patterns = createFourPhasePatterns(mouse)
        assertEquals(23, patterns.size)
        assertEquals("mouse", patterns[0].name)
        val byName = patterns.associateBy { it.name }
        for ((name, expected) in TestVectors.patterns4) {
            val pattern = byName[name] ?: error("missing pattern $name")
            var result = DoubleArray(4)
            repeat(5) { result = pattern.update(1.0 / 60.0) }
            for (i in 0..3) assertEquals("$name [$i]", expected[i], result[i], 1e-9)
        }
    }

    @Test
    fun temporalAxisSmoothingMatchesShortMemoryTimeline() {
        val axis = TemporalAxis(0.0)
        Clock.testTime = 100.0
        axis.add(1.0)
        assertEquals(0.0, axis.interpolate(100.0), 1e-12)
        assertEquals(0.5, axis.interpolate(100.0 + 1.0 / 60.0), 1e-12)
        assertEquals(1.0, axis.interpolate(100.0 + 1.0 / 30.0), 1e-12)
        assertEquals(1.0, axis.lastValue(), 1e-12)
        // 在过渡完成前再次改值，会剥离未来数据并追加新段
        Clock.testTime = 100.0 + 1.0 / 60.0
        axis.add(0.0)
        assertEquals(0.0, axis.lastValue(), 1e-12)
        assertEquals(0.5, axis.interpolate(100.0 + 1.0 / 60.0), 1e-12)
        assertEquals(0.0, axis.interpolate(100.0 + 1.0 / 20.0), 1e-12)
    }
}

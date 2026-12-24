package com.restim.mobile

/** 由原版 Python 代码生成的参考测试数据（见验证脚本），用于逐项对比移植结果。 */
object TestVectors {
    data class HdlcCase(val payloadHex: String, val frameHex: String)
    val hdlc = listOf(
        HdlcCase("68656c6c6f", "7e68656c6c6fbd347e"),
        HdlcCase("7e7d00ff", "7e7d5e7d5d00ff06787e"),
        HdlcCase("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d", "7e000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d0a047e"),
    )

    val requests = mapOf(
        "firmware" to "12050807a21f00",
        "caps" to "12050808aa1f00",
        "lsm_start" to "12140809c2250f0d0000d04215000080401d0000fa43",
        "signal_start_3" to "1207080ab21f020802",
        "signal_start_4" to "1207080bb21f020804",
        "signal_stop" to "1205080cba1f00",
        "axis_move" to "120d080d2a0908171dabaa3a42201e",
    )
    val responses = mapOf(
        "firmware" to "22110865a21f0c08021a08080222046d61696e",
        "caps" to "22140866aa1f0f08011001180120012dcdcc4c3e3001",
        "lsm" to "220f0867c2250a0d6f12833a156f12033b",
        "signal_start" to "22050868b21f00",
        "axis" to "2204086a2a00",
        "error" to "220608691a020804",
    )
    val notifications = mapOf(
        "boot" to "2a020a00",
        "device_volume" to "2a0912070dae47e13e1001",
        "signal_stats" to "2a1632140d66663a4215000020411d0000803e25cdcccc3e",
        "skin" to "2a2a5a280d0000934315000000c21d0000f64225000080c02d0000a040350000c0403d0000e0404500000041",
        "battery" to "2a183a160dcdcc6c4015000000401dae47e13e20012d0000f041",
        "debug_string" to "2a10c23e0d0a0b68656c6c6f206465627567",
    )

    // ud_lr -> intensity [a,b,c]
    data class UdLrCase(val ud: Double, val lr: Double, val out: DoubleArray)
    val udLrToIntensity = listOf(
        UdLrCase(0.0, 0.0, doubleArrayOf(1.0, 0.9999999999999999, 0.9999999999999999)),
        UdLrCase(3.2, -1.7, doubleArrayOf(1.0, 0.780265303107033, 0.5125253907716883)),
        UdLrCase(-2.0, 4.0, doubleArrayOf(0.6074170986867936, 0.5689012017970848, 1.0)),
        UdLrCase(0.5, 0.5, doubleArrayOf(1.0, 0.8704261151489353, 0.9669851437938963)),
    )
    // intensity -> ud, lr
    data class IntToUdLrCase(val a: Double, val b: Double, val c: Double, val ud: Double, val lr: Double)
    val intensityToUdLr = listOf(
        IntToUdLrCase(1.0, 1.0, 1.0, 1.928654933106574e-15, -4.723842180977437e-31),
        IntToUdLrCase(0.8, 0.5, 0.2, 27.313432835820894, -12.408722203478526),
        IntToUdLrCase(10.0, 3.0, 1.0, 29.21052631578947, -6.837042661456118),
        IntToUdLrCase(0.99, 0.01, 0.5, 25.470381084140357, 15.85117306159595),
    )
    val transformFwd = doubleArrayOf(0.49712812921102045, 0.024341287436648623)
    val transformInv = doubleArrayOf(0.39999999999999997, -0.3)
    val mapToEdge = doubleArrayOf(-0.6087614290087207, -0.7933533402912352)
    class ConstrainCase(val input: DoubleArray, val output: DoubleArray)
    val constrain4p = listOf(
        ConstrainCase(doubleArrayOf(0.9, 1.0, 0.88, 0.0), doubleArrayOf(0.9, 1.0, 0.88, 0.0)),
        ConstrainCase(doubleArrayOf(0.0, 0.0, 0.0, 0.0), doubleArrayOf(1.0, 1.0, 1.0, 1.0)),
        ConstrainCase(doubleArrayOf(1.0, 0.0, 0.0, 0.0), doubleArrayOf(1.0, 0.3333333333333333, 0.3333333333333333, 0.3333333333333333)),
        ConstrainCase(doubleArrayOf(1.0, 1.0, 0.0, 0.0), doubleArrayOf(1.0, 1.0, 0.0, 0.0)),
        ConstrainCase(doubleArrayOf(0.2, 0.3, 0.4, 0.5), doubleArrayOf(0.7, 0.8, 0.9, 1.0)),
    )
    val pfCalibration = mapOf(
        0.0 to 1.0,
        50.0 to 0.9127778890446626,
        120.0 to 0.8501561339954259,
        180.0 to 0.8359701013436053,
    )
    const val tauDerating = 0.875438596491228
    val channelAmp = listOf(
        doubleArrayOf(0.4, -0.3) to doubleArrayOf(0.7616720189718815, 0.9848125261558368, 0.5700877256187519, 0.6153815409766313),
        doubleArrayOf(0.0, 0.0) to doubleArrayOf(1.0000000000000002, 1.0000000000000002, 1.0, 1.0471975511965976),
        doubleArrayOf(1.0, 0.0) to doubleArrayOf(0.8660254037844388, 0.8660254037844388, 0.0, 0.0),
    )

    val alg3 = mapOf(
        "burst1_adj1" to mapOf("AXIS_POSITION_ALPHA" to 0.3878460969082653, "AXIS_POSITION_BETA" to -0.005855808375567567, "AXIS_WAVEFORM_AMPLITUDE_AMPS" to 0.020664205547056617, "AXIS_CARRIER_FREQUENCY_HZ" to 1234.0, "AXIS_PULSE_FREQUENCY_HZ" to 38.346799254195155, "AXIS_PULSE_WIDTH_IN_CYCLES" to 7.5, "AXIS_PULSE_RISE_TIME_CYCLES" to 12.0, "AXIS_PULSE_INTERVAL_RANDOM_PERCENT" to 0.2, "AXIS_CALIBRATION_3_A" to 0.0, "AXIS_CALIBRATION_3_B" to -0.6446270149048052, "AXIS_CALIBRATION_3_C" to -1.442699536591518, "AXIS_CALIBRATION_3_REDUCTION_IN_CENTER" to 0.4376586748096509),
        "burst1_adj0" to mapOf("AXIS_POSITION_ALPHA" to 0.3878460969082653, "AXIS_POSITION_BETA" to -0.005855808375567567, "AXIS_WAVEFORM_AMPLITUDE_AMPS" to 0.022236953467954346, "AXIS_CARRIER_FREQUENCY_HZ" to 1234.0, "AXIS_PULSE_FREQUENCY_HZ" to 38.346799254195155, "AXIS_PULSE_WIDTH_IN_CYCLES" to 7.5, "AXIS_PULSE_RISE_TIME_CYCLES" to 12.0, "AXIS_PULSE_INTERVAL_RANDOM_PERCENT" to 0.2, "AXIS_CALIBRATION_3_A" to 0.0, "AXIS_CALIBRATION_3_B" to -0.6446270149048052, "AXIS_CALIBRATION_3_C" to -1.442699536591518, "AXIS_CALIBRATION_3_REDUCTION_IN_CENTER" to 0.4376586748096509),
        "burst0_adj1" to mapOf("AXIS_POSITION_ALPHA" to 0.3878460969082653, "AXIS_POSITION_BETA" to -0.005855808375567567, "AXIS_WAVEFORM_AMPLITUDE_AMPS" to 0.020297399445263757, "AXIS_CARRIER_FREQUENCY_HZ" to 1234.0, "AXIS_PULSE_FREQUENCY_HZ" to 50.0, "AXIS_PULSE_WIDTH_IN_CYCLES" to 7.5, "AXIS_PULSE_RISE_TIME_CYCLES" to 12.0, "AXIS_PULSE_INTERVAL_RANDOM_PERCENT" to 0.2, "AXIS_CALIBRATION_3_A" to 0.0, "AXIS_CALIBRATION_3_B" to -0.6446270149048052, "AXIS_CALIBRATION_3_C" to -1.442699536591518, "AXIS_CALIBRATION_3_REDUCTION_IN_CENTER" to 0.4376586748096509),
        "burst0_adj0" to mapOf("AXIS_POSITION_ALPHA" to 0.3878460969082653, "AXIS_POSITION_BETA" to -0.005855808375567567, "AXIS_WAVEFORM_AMPLITUDE_AMPS" to 0.022236953467954346, "AXIS_CARRIER_FREQUENCY_HZ" to 1234.0, "AXIS_PULSE_FREQUENCY_HZ" to 50.0, "AXIS_PULSE_WIDTH_IN_CYCLES" to 7.5, "AXIS_PULSE_RISE_TIME_CYCLES" to 12.0, "AXIS_PULSE_INTERVAL_RANDOM_PERCENT" to 0.2, "AXIS_CALIBRATION_3_A" to 0.0, "AXIS_CALIBRATION_3_B" to -0.6446270149048052, "AXIS_CALIBRATION_3_C" to -1.442699536591518, "AXIS_CALIBRATION_3_REDUCTION_IN_CENTER" to 0.4376586748096509),
    )
    val alg4 = mapOf(
        "AXIS_ELECTRODE_1_POWER" to 0.3, "AXIS_ELECTRODE_2_POWER" to 0.6, "AXIS_ELECTRODE_3_POWER" to 0.1, "AXIS_ELECTRODE_4_POWER" to 0.9, "AXIS_WAVEFORM_AMPLITUDE_AMPS" to 0.016443372785746913, "AXIS_CARRIER_FREQUENCY_HZ" to 800.0, "AXIS_PULSE_FREQUENCY_HZ" to 55.172413793103445, "AXIS_PULSE_WIDTH_IN_CYCLES" to 4.5, "AXIS_PULSE_RISE_TIME_CYCLES" to 6.0, "AXIS_PULSE_INTERVAL_RANDOM_PERCENT" to 0.15, "AXIS_CALIBRATION_4_A" to 0.5, "AXIS_CALIBRATION_4_B" to -1.0, "AXIS_CALIBRATION_4_C" to -2.0, "AXIS_CALIBRATION_4_D" to -3.0, "AXIS_CALIBRATION_4_REDUCTION_IN_CENTER" to 0.12
    )

    val patterns3 = mapOf(
        "Circle" to doubleArrayOf(0.9965297867005595, 0.08323691620031025),
        "Butterfly Curve" to doubleArrayOf(0.004646387228129515, 0.11144875284881166),
        "Deep Throb" to doubleArrayOf(-0.200845191464392, 0.0038327892278116767),
        "Figure 8" to doubleArrayOf(0.08323691620031025, 0.08294806634670751),
        "Jerky Stroke" to doubleArrayOf(-0.20440165631397533, 0.08821098175930794),
        "Lightning Strike" to doubleArrayOf(0.0066617294923392995, 0.04993751301974832),
        "Micro Circles" to doubleArrayOf(0.1373254699896258, 0.5271739655250617),
        "Orbiting Circles" to doubleArrayOf(0.21646921548642897, 0.15650089597299624),
        "Tri-Phase panning (ᴒ)" to doubleArrayOf(0.8566429232826178, 0.5159097808627114),
        "Tri-Phase panning (∧)" to doubleArrayOf(0.6117714323462189, 0.22414386804201336),
        "Random Walk" to doubleArrayOf(0.020270653416681664, 0.02624226428935701),
        "Rose Curve" to doubleArrayOf(0.9112697541025553, 0.07611542090402539),
        "Spirograph" to doubleArrayOf(0.565897750533093, 0.01768704290109523),
        "Tremor Circle" to doubleArrayOf(0.6247197484408169, 0.008097335475022005),
        "Vertical Oscillation" to doubleArrayOf(0.25881904510252074, 0.10000000000000007),
        "W Shape" to doubleArrayOf(0.8938967046054032, 0.05305164769729844),
    )
    val patterns4 = mapOf(
        "seq A→B→C→D" to doubleArrayOf(0.9720833333333333, 0.35791666666666666, 0.33, 0.33),
        "A <-> B" to doubleArrayOf(1.0, 0.35791666666666666, 0.31625000000000003, 0.31625000000000003),
    )
}

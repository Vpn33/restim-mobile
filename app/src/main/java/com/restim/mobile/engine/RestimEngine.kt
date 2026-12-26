package com.restim.mobile.engine

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import com.restim.mobile.R
import com.restim.mobile.RestimService
import com.restim.mobile.ble.BleFocStimLink
import com.restim.mobile.device.BleTransportAdapter
import com.restim.mobile.device.DeviceSessionMode
import com.restim.mobile.device.FocStimDevice
import com.restim.mobile.device.FocStimListener
import com.restim.mobile.device.TcpTransport
import com.restim.mobile.math.Clock
import com.restim.mobile.math.ComplexNumber
import com.restim.mobile.math.ThreePhaseCoordinateTransform
import com.restim.mobile.math.ThreePhaseCoordinateTransformMapToEdge
import com.restim.mobile.math.ThreePhaseSignalGenerator
import com.restim.mobile.math.asBool
import com.restim.mobile.math.clip
import com.restim.mobile.math.constrain4pAmplitudes
import com.restim.mobile.math.norm2
import com.restim.mobile.funscript.Funscript
import com.restim.mobile.funscript.FunscriptConvertService
import com.restim.mobile.funscript.FunscriptFileInfo
import com.restim.mobile.funscript.FunscriptFileStore
import com.restim.mobile.funscript.FunscriptPlayback
import com.restim.mobile.funscript.FunscriptRole
import com.restim.mobile.funscript.LoadedFunscript
import com.restim.mobile.funscript.MissingFunscriptException
import com.restim.mobile.pattern.CustomFourPhasePattern
import com.restim.mobile.pattern.FourPhasePointCatalog
import com.restim.mobile.proto.OutputMode
import com.restim.mobile.sensor.As5311Data
import com.restim.mobile.sensor.CivetBleSensor
import com.restim.mobile.sensor.ImuData
import com.restim.mobile.sensor.PressureData
import com.restim.mobile.sensor.PressureSource
import com.restim.mobile.sensor.SensorManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Restim 移动端核心引擎：
 * - 持有全部轴、音量控制、图案控制
 * - 在独立 HandlerThread 上以 ~60Hz 运行图案更新、参数下发、音量控制、界面快照推送
 * - 负责 FOC-Stim 连接生命周期与设置持久化
 */
class RestimEngine(context: Context) {
    private val appContext: Context = context.applicationContext
    val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val engineThread = HandlerThread("restim-engine").apply { start() }
    private val engineHandler = Handler(engineThread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())

    val axes = EngineAxes()
    var config: DeviceConfig
        private set
    @Volatile
    var ip: String = ""
        private set
    @Volatile
    var velocity: Double = 1.0
        private set

    val volume: VolumeController
    val motion3: ThreePhaseMotion
    val motion4: FourPhaseMotion
    val sensors = SensorManager()
    val funscriptPlayback = FunscriptPlayback()

    @Volatile
    private var funscriptFileInfos: List<FunscriptFileInfo> = emptyList()
    @Volatile
    private var funscriptMessage: String = ""
    private var pendingFunscriptPlay: Boolean = false

    /** 压力传感器来源：PressureSource.DEVICE（FOC-Stim）或 PressureSource.CIVET（灵猫 BLE）。 */
    @Volatile
    var pressureSource: Int = PressureSource.DEVICE
        private set

    @Volatile
    private var civetState: Int = CivetBleSensor.STATE_DISABLED
    @Volatile
    private var civetBattery: Int? = null
    private var civet: CivetBleSensor? = null

    // ---------------- 连接方式与 BLE / WiFi 配置 ----------------

    /** 当前连接方式：ConnectionMode.WIFI 或 ConnectionMode.BLE（持久化）。 */
    @Volatile
    var connectionMode: Int = ConnectionMode.WIFI
        private set

    /** 设备无响应后的重试/重连超时时间（秒），默认 10 秒；0 表示不重试。 */
    @Volatile
    var deviceTimeoutSeconds: Double = 10.0
        private set

    // ---------------- 图案播放设置 ----------------

    /** 图案播放类型：固定 / 列表循环 / 随机（持久化）。 */
    @Volatile
    var patternPlayMode: Int = PatternPlayMode.FIXED
        private set
    /** 播放时间类型：固定 / 随机（持久化）。 */
    @Volatile
    var patternDurationType: Int = PatternDurationType.FIXED
        private set
    /** 固定播放时间（秒，1..3600，持久化）。 */
    @Volatile
    var patternDurationFixed: Double = 30.0
        private set
    /** 随机播放时间最小值（秒，1..3600，持久化）。 */
    @Volatile
    var patternDurationMin: Double = 10.0
        private set
    /** 随机播放时间最大值（秒，1..3600，持久化）。 */
    @Volatile
    var patternDurationMax: Double = 60.0
        private set
    /** 三相随机模式中未勾选（不参与随机）的图案名称（持久化）。 */
    @Volatile
    private var excludedRandomPatterns3: Set<String> = emptySet()
    /** 四相随机模式中未勾选（不参与随机）的图案名称（持久化）。 */
    @Volatile
    private var excludedRandomPatterns4: Set<String> = emptySet()

    /** 已选择的蓝牙设备地址/名称（持久化）。 */
    @Volatile
    var bleDeviceAddress: String? = null
        private set
    @Volatile
    var bleDeviceName: String? = null
        private set

    /** 用户保存的四相自定义图案队列（持久化）。 */
    @Volatile
    var customFourPhasePatterns: List<CustomFourPhasePattern> = emptyList()
        private set

    @Volatile
    private var bleState: Int = BleFocStimLink.STATE_DISCONNECTED
    @Volatile
    private var bleScanning: Boolean = false
    private val bleLink: BleFocStimLink by lazy { BleFocStimLink(appContext, engineHandler, bleLinkListener) }
    private var bleSessionAdapter: BleTransportAdapter? = null
    /** 蓝牙空闲控制会话（仅握手并保持连接，用于下发 WiFi 配置）。 */
    private var controlDevice: FocStimDevice? = null

    @Volatile
    private var wifiStatusText: String = ""
    @Volatile
    private var wifiIpText: String? = null
    @Volatile
    private var wifiMessage: String = ""
    private var wifiPollToken = 0
    private var wifiPollRemaining = 0
    /** 上次成功下发的 WiFi SSID（仅保存名称，不保存密码）。 */
    @Volatile
    var lastWifiSsid: String = ""
        private set

    // WiFi 扫描相关
    @Volatile
    private var wifiScanning: Boolean = false
    @Volatile
    private var wifiScanDevices: List<WifiScanResult> = emptyList()
    private val wifiWorkManagerName = "wifi_scan_channel"

    // 设备信息
    @Volatile
    private var firmwareVersion: com.restim.mobile.proto.FirmwareVersion? = null
    @Volatile
    private var capabilities: com.restim.mobile.proto.Capabilities? = null
    @Volatile
    private var imuSensitivity: com.restim.mobile.proto.ImuSensitivity? = null

    private val listeners = CopyOnWriteArrayList<EngineListener>()

    @Volatile
    private var state: EngineState = EngineState.IDLE
    @Volatile
    private var errorDetail: String? = null
    private var device: FocStimDevice? = null
    private var algorithm: FocAlgorithm? = null
    @Volatile
    private var abIsA: Boolean = true

    // 设备统计
    private var deviceVolumePercent: Int? = null
    private var batteryPercent: Int? = null
    private var transformer = 0.0
    private var transformerMax = 0.0
    private var voltage = 0.0
    private var voltageMax = 0.0
    private var resistanceA = ComplexNumber(0.0, 0.0)
    private var resistanceB = ComplexNumber(0.0, 0.0)
    private var resistanceC = ComplexNumber(0.0, 0.0)
    private var resistanceD = ComplexNumber(0.0, 0.0)

    private var lastTick = Clock.now()
    private var volumeAccum = 0.0
    private var snapshotAccum = 0.0
    private var saveToken = 0

    /** 主线程待处理的快照投递标记，避免主线程繁忙时堆积大量过期快照。 */
    private val snapshotPending = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile
    private var pendingSnapshot: UiSnapshot? = null

    private fun pf(key: String, def: Double): Double = prefs.getFloat(key, def.toFloat()).toDouble()
    private fun pi(key: String, def: Int): Int = prefs.getInt(key, def)
    private fun pb(key: String, def: Boolean): Boolean = prefs.getBoolean(key, def)

    init {
        // 读取设备配置
        val mode = when (pi("device_mode", 0)) {
            1 -> DeviceMode.FOUR_PHASE
            2 -> DeviceMode.AB_TEST
            else -> DeviceMode.THREE_PHASE
        }
        config = DeviceConfig(
            mode = mode,
            minFrequency = pf("device_config_min_freq", 500.0),
            maxFrequency = pf("device_config_max_freq", 1000.0),
            waveformAmplitudeAmps = pf("device_config_waveform_amplitude_amps", 0.120),
        )
        ip = prefs.getString("focstim_ip", "") ?: ""
        connectionMode = if (pi("connection_mode", ConnectionMode.WIFI) == ConnectionMode.BLE) {
            ConnectionMode.BLE
        } else {
            ConnectionMode.WIFI
        }
        bleDeviceAddress = prefs.getString("ble_device_address", null)
        bleDeviceName = prefs.getString("ble_device_name", null)
        lastWifiSsid = prefs.getString("wifi_last_ssid", "") ?: ""
        deviceTimeoutSeconds = clip(pf("device_timeout_seconds", 10.0), 0.0, 120.0)

        // 图案播放设置
        patternPlayMode = pi("pattern_play_mode", PatternPlayMode.FIXED).coerceIn(0, 2)
        patternDurationType = pi("pattern_duration_type", PatternDurationType.FIXED).coerceIn(0, 1)
        patternDurationFixed = clip(pf("pattern_duration_fixed", 30.0), 1.0, 3600.0)
        var durMin = clip(pf("pattern_duration_min", 10.0), 1.0, 3600.0)
        var durMax = clip(pf("pattern_duration_max", 60.0), 1.0, 3600.0)
        if (durMin > durMax) {
            val t = durMin
            durMin = durMax
            durMax = t
        }
        patternDurationMin = durMin
        patternDurationMax = durMax

        // 脉冲设置
        axes.carrierFrequency.set(pf("pulse_carrier_frequency", 700.0))
        axes.pulseFrequency.set(pf("pulse_frequency", 70.0))
        axes.pulseWidth.set(pf("pulse_width", 5.0))
        axes.pulseIntervalRandom.set(pf("pulse_interval_random", 10.0) / 100.0)
        axes.pulseRiseTime.set(pf("pulse_rise_time", 10.0))
        // 与桌面 refresh_device_type -> set_safety_limits 一致：启动时将载波轴夹紧到安全范围
        axes.carrierFrequency.set(
            clip(axes.carrierFrequency.lastValue(), config.minFrequency, config.maxFrequency)
        )

        // 强度归一化设置
        axes.tau.set(pf("tau_us", 355.0))
        axes.enablePulseFreqAdjust.set(if (pb("pulse_frequency_calibration_enable", true)) 1.0 else 0.0)
        axes.enableBurstGap.set(if (pb("burst_gap_enable", true)) 1.0 else 0.0)
        // A/B 载波初始值同样夹紧到安全范围（对应 ABTestWidget.set_safety_limits）
        axes.abACarrier.set(clip(axes.abACarrier.lastValue(), config.minFrequency, config.maxFrequency))
        axes.abBCarrier.set(clip(axes.abBCarrier.lastValue(), config.minFrequency, config.maxFrequency))

        // 三相校准
        axes.calNeutral.add(pf("threephase_calibration_neutral", 0.0))
        axes.calRight.add(pf("threephase_calibration_right", 0.0))
        // 原版界面的中心衰减输入框保留 1 位小数，启动时会按 0.1% 取整后再写回轴
        val centerReduction = Math.round(
            com.restim.mobile.math.centerCalibToReduction(pf("threephase_calibration_center", -0.604)) * 10.0
        ) / 10.0
        axes.calCenter.add(com.restim.mobile.math.centerReductionToCalib(centerReduction))

        // 三相位置变换
        val transformGlobalEnabled = pb("threephase_transform_enabled", false)
        val transformType = pi("threephase_transform_combobox_selection", 0)
        axes.transformEnabled.set(if (transformGlobalEnabled && transformType == 0) 1.0 else 0.0)
        axes.mapToEdgeEnabled.set(if (transformGlobalEnabled && transformType == 1) 1.0 else 0.0)
        axes.transformRotation.set(pf("threephase_transform_rotate", 0.0))
        axes.transformMirror.set(if (pb("threephase_transform_mirror", false)) 1.0 else 0.0)
        axes.transformTop.set(pf("threephase_transform_limit_top", 1.0))
        axes.transformBottom.set(pf("threephase_transform_limit_bottom", -1.0))
        axes.transformLeft.set(pf("threephase_transform_limit_left", -1.0))
        axes.transformRight.set(pf("threephase_transform_limit_right", 1.0))
        axes.mapToEdgeStart.set(pf("threephase_map_to_edge_start", 0.0))
        axes.mapToEdgeLength.set(pf("threephase_map_to_edge_length", 200.0))
        axes.mapToEdgeInvert.set(if (pb("threephase_map_to_edge_invert", false)) 1.0 else 0.0)

        // 四相校准（首次加载时与原版控件一致做最大值归一化）
        val rawCal = doubleArrayOf(
            pf("fourphase_calibration_a", 0.0),
            pf("fourphase_calibration_b", 0.0),
            pf("fourphase_calibration_c", 0.0),
            pf("fourphase_calibration_d", 0.0),
        )
        val maxCal = rawCal.max()
        axes.cal4A.set(rawCal[0] - maxCal)
        axes.cal4B.set(rawCal[1] - maxCal)
        axes.cal4C.set(rawCal[2] - maxCal)
        axes.cal4D.set(rawCal[3] - maxCal)
        axes.cal4CenterReduction.set(pf("fourphase_calibration_center_reduction", 0.07))

        volume = VolumeController(
            axes = axes,
            initialMasterPercent = pf("volume_default_level", 10.0),
            rampEnabled = false,
            rampTargetPercent = pf("volume_ramp_target", 1.0) * 100.0,
            rampRatePerMin = pf("volume_ramp_increment_rate", 1.0),
            inactivityThreshold = pf("volume_inactivity_threshold", 2.0),
            inactivityRampTime = pf("volume_inactivity_time", 3.0),
            inactivityReducePercent = pf("volume_inactivity_volume", 0.0),
            slowStartTime = pf("volume_slow_start_time", 1.0),
        )
        motion3 = ThreePhaseMotion(axes)
        motion4 = FourPhaseMotion(axes)
        motion3.funscriptProvider = { now -> funscriptPlayback.sampleThreePhase(now) }
        motion4.funscriptProvider = { now -> funscriptPlayback.sampleFourPhase(now) }
        funscriptPlayback.loop = pb("funscript_loop", false)
        loadCustomFourPhasePatterns()
        loadRandomPatternSelection()
        applyPatternPlayback()

        loadSensors()
    }

    private fun loadSensors() {
        // 传感器节点参数与启用状态（原版未持久化启用状态，这里一并保存便于移动端使用）
        sensors.hipThrust.apply {
            position = pf("sensor_imu_hipthrust_position", 0.020)
            alpha = pf("sensor_imu_hipthrust_alpha", 0.2)
            positionVolume = pf("sensor_imu_hipthrust_position_volume", 0.0)
            velocity = pf("sensor_imu_hipthrust_velocity", 0.2)
            velocityVolume = pf("sensor_imu_hipthrust_velocity_volume", 0.0)
            enabled = pb("sensor_imu_hipthrust_enabled", false)
        }
        sensors.imuVelocity.apply {
            threshold = pf("sensor_imu_velocity_threshold", 10.0)
            range = pf("sensor_imu_velocity_range", 30.0)
            volumeChange = pf("sensor_imu_velocity_volume", 5.0)
            decay = pf("sensor_imu_velocity_decay", 0.5)
            enabled = pb("sensor_imu_velocity_enabled", false)
        }
        sensors.as5311Absolute.apply {
            threshold = pf("sensor_as5311_absolute_threshold", 0.006)
            range = pf("sensor_as5311_absolute_range", 0.001)
            volumeChange = pf("sensor_as5311_absolute_volume", -5.0)
            decay = pf("sensor_as5311_absolute_decay", 4.0)
            enabled = pb("sensor_as5311_absolute_enabled", false)
        }
        sensors.as5311HighPass.apply {
            threshold = pf("sensor_as5311_highpass_threshold", 0.0001)
            range = pf("sensor_as5311_highpass_range", 0.001)
            volumeChange = pf("sensor_as5311_highpass_volume", 5.0)
            absolute = pb("sensor_as5311_highpass_absolute", false)
            enabled = pb("sensor_as5311_highpass_enabled", false)
        }
        sensors.as5311Velocity.apply {
            threshold = pf("sensor_as5311_velocity_threshold", 0.006)
            range = pf("sensor_as5311_velocity_range", 0.001)
            volumeChange = pf("sensor_as5311_velocity_volume", 5.0)
            decay = pf("sensor_as5311_velocity_decay", 0.5)
            absolute = pb("sensor_as5311_velocity_absolute", false)
            enabled = pb("sensor_as5311_velocity_enabled", false)
        }
        sensors.pressureAbsolute.apply {
            threshold = pf("sensor_pressure_absolute_threshold", 100000.0)
            range = pf("sensor_pressure_absolute_range", 10000.0)
            volumeChange = pf("sensor_pressure_absolute_volume", 0.0)
            enabled = pb("sensor_pressure_absolute_enabled", false)
        }
        sensors.pressureDepletion.apply {
            arousalThreshold = pf("sensor_pressure_depletion_threshold", 1300.0)
            rampTime = pf("sensor_pressure_depletion_ramp_time", 30.0)
            startVolume = pf("sensor_pressure_depletion_start_volume", 70.0)
            enabled = pb("sensor_pressure_depletion_enabled", false)
        }
        axes.sensorSuppression.add(pf("sensor_suppression", 0.0))
        pressureSource = pi("sensor_pressure_source", PressureSource.DEVICE)
    }

    // ---------------- 监听与线程 ----------------

    fun addListener(listener: EngineListener) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: EngineListener) {
        listeners.remove(listener)
    }

    fun runOnEngine(block: () -> Unit) {
        engineHandler.post(block)
    }

    /** 在引擎线程执行修改并延时保存设置。 */
    fun update(block: () -> Unit) {
        engineHandler.post {
            block()
            saveSoon()
        }
    }

    fun requestSnapshotNow() {
        engineHandler.post { publishSnapshot() }
    }

    /** 立刻触发一次配置变更回调（用于界面重建）。 */
    fun notifyConfigChanged() {
        mainHandler.post { for (l in listeners) l.onConfigChanged() }
    }

    // ---------------- 周期任务 ----------------

    private val tickRunnable = object : Runnable {
        override fun run() {
            try {
                tick()
            } catch (_: Throwable) {
                // 保证周期循环不中断
            }
            engineHandler.postDelayed(this, 16)
        }
    }

    init {
        engineHandler.post(tickRunnable)
    }

    private fun tick() {
        val now = Clock.now()
        var dt = now - lastTick
        lastTick = now
        if (dt < 0.0) dt = 0.0

        if (funscriptPlayback.advance(now)) {
            // Funscript 非循环播放结束：停止设备输出
            funscriptMessage = appContext.getString(R.string.funscript_finished)
            stopStimulationInternal()
        }

        if (config.mode == DeviceMode.FOUR_PHASE) {
            motion4.update()
            if (state == EngineState.RUNNING) motion4.tickPlayback(dt)
        } else {
            motion3.update()
            if (state == EngineState.RUNNING) motion3.tickPlayback(dt)
        }

        volumeAccum += dt
        if (volumeAccum >= 0.1) {
            volume.timeout(volumeAccum)
            volumeAccum = 0.0
        }

        device?.tick(now)

        snapshotAccum += dt
        if (snapshotAccum >= 0.033) {
            snapshotAccum = 0.0
            publishSnapshot()
        }
    }

    // ---------------- 设备控制 ----------------

    fun start() {
        engineHandler.post { startStimulationInternal() }
    }

    private fun startStimulationInternal() {
        if (state != EngineState.IDLE) return
        if (connectionMode == ConnectionMode.BLE) {
            startBleStimulationInternal()
        } else {
            startWifiStimulationInternal()
        }
    }

    private fun outputModeForConfig(): Int =
        if (config.mode == DeviceMode.FOUR_PHASE) OutputMode.OUTPUT_FOURPHASE_INDIVIDUAL_ELECTRODES
        else OutputMode.OUTPUT_THREEPHASE

    private fun startWifiStimulationInternal() {
        val host = ip.trim()
        if (host.isEmpty()) return
        errorDetail = null
        state = EngineState.CONNECTING
        RestimService.start(appContext)
        Log.i(TAG, "starting WiFi stimulation to $host")
        volume.setPlayState(true)
        val algo = createAlgorithm()
        algorithm = algo
        val dev = FocStimDevice(
            transportFactory = { TcpTransport(host, 55533, engineHandler) },
            outputMode = outputModeForConfig(),
            sessionMode = DeviceSessionMode.STIMULATION,
            handler = engineHandler,
            paramsProvider = { algo.parameterDict() },
            listener = deviceListener,
            timeoutSecondsProvider = { deviceTimeoutSeconds },
        )
        device = dev
        dev.start()
        publishSnapshot()
    }

    private fun startBleStimulationInternal() {
        val address = bleDeviceAddress
        if (address.isNullOrEmpty()) {
            errorDetail = appContext.getString(R.string.ble_no_device)
            publishSnapshot()
            return
        }
        stopControlSession()
        errorDetail = null
        state = EngineState.CONNECTING
        RestimService.start(appContext)
        Log.i(TAG, "starting BLE stimulation to $address")
        volume.setPlayState(true)
        val algo = createAlgorithm()
        algorithm = algo
        val dev = FocStimDevice(
            transportFactory = {
                val adapter = BleTransportAdapter(bleLink, address)
                bleSessionAdapter = adapter
                adapter
            },
            outputMode = outputModeForConfig(),
            sessionMode = DeviceSessionMode.STIMULATION,
            handler = engineHandler,
            paramsProvider = { algo.parameterDict() },
            listener = deviceListener,
            timeoutSecondsProvider = { deviceTimeoutSeconds },
        )
        device = dev
        dev.start()
        publishSnapshot()
    }

    fun stop() {
        engineHandler.post { stopStimulationInternal() }
    }

    private fun stopStimulationInternal() {
        val dev = device
        if (dev != null) {
            dev.stop(null)
        } else {
            state = EngineState.IDLE
            errorDetail = null
            volume.setPlayState(false)
            pendingFunscriptPlay = false
            funscriptPlayback.stop()
            RestimService.stop(appContext)
            publishSnapshot()
        }
    }

    // ---------------- 蓝牙连接与 WiFi 配置 ----------------

    private fun applyPatternPlayback() {
        motion3.configurePlayback(
            patternPlayMode, patternDurationType,
            patternDurationFixed, patternDurationMin, patternDurationMax,
        )
        motion4.configurePlayback(
            patternPlayMode, patternDurationType,
            patternDurationFixed, patternDurationMin, patternDurationMax,
        )
    }

    fun setPatternPlayMode(mode: Int) {
        engineHandler.post {
            patternPlayMode = mode.coerceIn(0, 2)
            applyPatternPlayback()
            saveSoon()
            publishSnapshot()
        }
    }

    fun setPatternDurationType(type: Int) {
        engineHandler.post {
            patternDurationType = type.coerceIn(0, 1)
            applyPatternPlayback()
            saveSoon()
        }
    }

    fun setPatternDurationFixed(seconds: Double) {
        engineHandler.post {
            patternDurationFixed = clip(seconds, 1.0, 3600.0)
            applyPatternPlayback()
            saveSoon()
        }
    }

    fun setPatternDurationMin(seconds: Double) {
        engineHandler.post {
            patternDurationMin = clip(seconds, 1.0, patternDurationMax)
            applyPatternPlayback()
            saveSoon()
        }
    }

    fun setPatternDurationMax(seconds: Double) {
        engineHandler.post {
            patternDurationMax = clip(seconds, patternDurationMin, 3600.0)
            applyPatternPlayback()
            saveSoon()
        }
    }

    fun setDeviceTimeoutSeconds(seconds: Double) {
        engineHandler.post {
            deviceTimeoutSeconds = clip(seconds, 0.0, 120.0)
            saveSoon()
        }
    }

    // ---------------- Funscript 播放与转换 ----------------

    /** 读取并加载用户选择的 funscript 文件（可为 1D / alpha+beta / e1..e4 等）。 */
    fun loadFunscripts(uris: List<Uri>) {
        if (uris.isEmpty()) return
        engineHandler.post {
            val wasActive = funscriptPlayback.isActive
            val loaded = ArrayList<LoadedFunscript>()
            val failed = ArrayList<String>()
            for (uri in uris) {
                val name = FunscriptFileStore.displayName(appContext, uri)
                val text = FunscriptFileStore.readText(appContext, uri)
                if (text == null) {
                    failed.add(name)
                    continue
                }
                try {
                    val script = Funscript.parse(text)
                    loaded.add(LoadedFunscript(name, FunscriptRole.fromFileName(name), script))
                } catch (e: Exception) {
                    Log.w(TAG, "funscript parse failed: $name (${e.message})")
                    failed.add(name)
                }
            }
            if (loaded.isEmpty()) {
                funscriptMessage = appContext.getString(
                    R.string.funscript_load_failed_fmt, failed.joinToString(", ")
                )
                publishSnapshot()
                return@post
            }
            if (wasActive) stopStimulationInternal()
            funscriptPlayback.setFiles(loaded)
            funscriptFileInfos = funscriptPlayback.fileInfos()
            funscriptMessage = if (failed.isEmpty()) {
                appContext.getString(R.string.funscript_loaded_fmt, loaded.size)
            } else {
                appContext.getString(
                    R.string.funscript_loaded_partial_fmt, loaded.size, failed.joinToString(", ")
                )
            }
            Log.i(TAG, "loaded funscript files: " +
                loaded.joinToString { "${it.fileName}[${it.role}] pts=${it.script.pointCount}" })
            publishSnapshot()
        }
    }

    /** Web 接口（howl-faptap）加载远程 funscript。 */
    fun loadRemoteFunscript(title: String, script: Funscript) {
        engineHandler.post {
            val wasActive = funscriptPlayback.isActive
            if (wasActive) stopStimulationInternal()
            val safeTitle = title.trim().ifEmpty { "funscript" }
            val fileName = if (safeTitle.lowercase().endsWith(".funscript")) {
                safeTitle
            } else {
                "$safeTitle.funscript"
            }
            funscriptPlayback.setFiles(listOf(LoadedFunscript(fileName, "", script)))
            funscriptFileInfos = funscriptPlayback.fileInfos()
            funscriptMessage = appContext.getString(R.string.funscript_web_loaded_fmt, safeTitle)
            Log.i(TAG, "loaded web funscript '$safeTitle' points=${script.pointCount}")
            publishSnapshot()
        }
    }

    fun clearFunscripts() {
        engineHandler.post {
            val wasActive = funscriptPlayback.isActive
            funscriptPlayback.clear()
            funscriptFileInfos = emptyList()
            funscriptMessage = ""
            if (wasActive) {
                stopStimulationInternal()
            } else {
                publishSnapshot()
            }
        }
    }

    fun setFunscriptLoop(loop: Boolean) {
        engineHandler.post {
            funscriptPlayback.loop = loop
            prefs.edit().putBoolean("funscript_loop", loop).apply()
            publishSnapshot()
        }
    }

    /** 播放 Funscript：设备未运行时会自动启动设备，握手完成后开始时间轴。 */
    fun playFunscript() {
        engineHandler.post {
            if (!funscriptPlayback.hasLoaded()) {
                funscriptMessage = appContext.getString(R.string.funscript_no_files)
                publishSnapshot()
                return@post
            }
            if (funscriptPlayback.playing) return@post
            val fourPhase = config.mode == DeviceMode.FOUR_PHASE
            if (!funscriptPlayback.canPlay(fourPhase)) {
                funscriptMessage = appContext.getString(
                    R.string.funscript_no_playable_fmt,
                    if (fourPhase) "e1/e2/e3/e4 或 alpha+beta" else "alpha+beta 或 1D .funscript",
                )
                publishSnapshot()
                return@post
            }
            funscriptMessage = ""
            if (funscriptPlayback.paused) {
                funscriptPlayback.resume(Clock.now())
                volume.setPlayState(true)
                publishSnapshot()
                return@post
            }
            if (state == EngineState.IDLE) {
                if (connectionMode == ConnectionMode.WIFI && ip.trim().isEmpty()) {
                    val err = appContext.getString(R.string.ip_empty)
                    errorDetail = err
                    funscriptMessage = err
                    publishSnapshot()
                    return@post
                }
                if (connectionMode == ConnectionMode.BLE && bleDeviceAddress.isNullOrEmpty()) {
                    val err = appContext.getString(R.string.ble_no_device)
                    errorDetail = err
                    funscriptMessage = err
                    publishSnapshot()
                    return@post
                }
                pendingFunscriptPlay = true
                startStimulationInternal()
            } else if (state == EngineState.RUNNING) {
                funscriptPlayback.play(Clock.now())
                volume.setPlayState(true)
                publishSnapshot()
            } else {
                // 正在连接/启动，等设备进入 RUNNING 后自动开始播放
                pendingFunscriptPlay = true
                publishSnapshot()
            }
        }
    }

    /** 暂停 Funscript：保持设备连接，但把输出音量降为 0（与 restim 媒体暂停一致）。 */
    fun pauseFunscript() {
        engineHandler.post {
            if (!funscriptPlayback.playing) return@post
            funscriptPlayback.pause(Clock.now())
            volume.setPlayState(false)
            publishSnapshot()
        }
    }

    /** 停止 Funscript 并停止设备输出，时间轴复位到开头。 */
    fun stopFunscript() {
        engineHandler.post {
            val wasActive = funscriptPlayback.isActive
            funscriptPlayback.stop()
            if (wasActive) {
                stopStimulationInternal()
            } else {
                publishSnapshot()
            }
        }
    }

    fun seekFunscript(seconds: Double) {
        engineHandler.post {
            if (!funscriptPlayback.hasLoaded()) return@post
            funscriptPlayback.seek(seconds, Clock.now())
            publishSnapshot()
        }
    }

    /** 将当前已加载的 funscript 文件另存到用户选择的 SAF 目录。 */
    fun saveLoadedFunscripts(treeUri: Uri) {
        engineHandler.post {
            val files = funscriptPlayback.loadedFiles()
            if (files.isEmpty()) {
                funscriptMessage = appContext.getString(R.string.funscript_no_files)
                publishSnapshot()
                return@post
            }
            try {
                val unsafe = Regex("[\\\\/:*?\"<>|]")
                val outputs = files.map { f ->
                    val safeName = f.fileName.replace(unsafe, "_").ifEmpty { "funscript.funscript" }
                    val fileName = if (safeName.lowercase().endsWith(".funscript")) safeName else "$safeName.funscript"
                    fileName to Funscript.toJson(f.script)
                }
                val written = FunscriptFileStore.writeFilesToTree(appContext, treeUri, outputs)
                funscriptMessage = appContext.getString(
                    R.string.funscript_save_ok_fmt, written.joinToString(", ")
                )
                Log.i(TAG, "saved loaded funscripts: ${written.joinToString(", ")}")
            } catch (e: Exception) {
                Log.w(TAG, "save loaded funscripts failed: ${e.message}")
                funscriptMessage = appContext.getString(
                    R.string.funscript_save_failed_fmt, e.message ?: e.javaClass.simpleName
                )
            }
            publishSnapshot()
        }
    }

    /** 使用已加载的 funscript 按模式转换，并写入用户选择的 SAF 目录。 */
    fun convertFunscripts(mode: Int, randomDirectionChangeProbability: Double, treeUri: Uri) {
        engineHandler.post {
            try {
                val outputs = FunscriptConvertService.convert(
                    mode, randomDirectionChangeProbability, funscriptPlayback.loadedFiles()
                )
                val texts = outputs.map { it.fileName to Funscript.toJson(it.funscript) }
                val written = FunscriptFileStore.writeFilesToTree(appContext, treeUri, texts)
                funscriptMessage = appContext.getString(
                    R.string.funscript_convert_ok_fmt, written.joinToString(", ")
                )
                Log.i(TAG, "funscript conversion mode=$mode wrote: ${written.joinToString(", ")}")
            } catch (e: MissingFunscriptException) {
                funscriptMessage = appContext.getString(
                    R.string.funscript_convert_missing_fmt, e.roles.joinToString(", ")
                )
            } catch (e: Exception) {
                Log.w(TAG, "funscript conversion failed: ${e.message}")
                funscriptMessage = appContext.getString(
                    R.string.funscript_convert_failed_fmt, e.message ?: e.javaClass.simpleName
                )
            }
            publishSnapshot()
        }
    }

    // ---------------- 随机模式图案选择 ----------------

    /** 当前模式下可参与随机播放的候选图案名称（不包含索引 0 的鼠标/触控图案）。 */
    fun currentRandomPatternNames(): List<String> {
        val names: List<String> = if (config.mode == DeviceMode.FOUR_PHASE) {
            motion4.patterns.map { it.name }
        } else {
            motion3.patterns.map { it.name }
        }
        return if (names.size <= 1) emptyList() else names.drop(1)
    }

    fun isRandomPatternEnabled(patternName: String): Boolean {
        val excluded = if (config.mode == DeviceMode.FOUR_PHASE) {
            excludedRandomPatterns4
        } else {
            excludedRandomPatterns3
        }
        return patternName !in excluded
    }

    /** 勾选/取消某个图案是否参与随机播放。 */
    fun setRandomPatternEnabled(patternName: String, enabled: Boolean) {
        engineHandler.post {
            val four = config.mode == DeviceMode.FOUR_PHASE
            val current = if (four) excludedRandomPatterns4 else excludedRandomPatterns3
            val next = if (enabled) current - patternName else current + patternName
            if (four) excludedRandomPatterns4 = next else excludedRandomPatterns3 = next
            applyRandomPatternSelection()
            saveSoon()
        }
    }

    /** 批量勾选/取消若干图案是否参与随机播放。 */
    fun setRandomPatternsEnabled(patternNames: Collection<String>, enabled: Boolean) {
        engineHandler.post {
            val four = config.mode == DeviceMode.FOUR_PHASE
            val current = if (four) excludedRandomPatterns4 else excludedRandomPatterns3
            val names = patternNames.toSet()
            val next = if (enabled) current - names else current + names
            if (four) excludedRandomPatterns4 = next else excludedRandomPatterns3 = next
            applyRandomPatternSelection()
            saveSoon()
        }
    }

    private fun loadRandomPatternSelection() {
        excludedRandomPatterns3 = prefs.getStringSet("random_patterns_excluded_3", emptySet())
            ?.toSet() ?: emptySet()
        excludedRandomPatterns4 = prefs.getStringSet("random_patterns_excluded_4", emptySet())
            ?.toSet() ?: emptySet()
        pruneRandomExcludedNames()
        applyRandomPatternSelection()
    }

    /** 清理已不存在的图案名称（例如被删除的自定义图案）。 */
    private fun pruneRandomExcludedNames() {
        val names3 = motion3.patterns.map { it.name }.toSet()
        val names4 = motion4.patterns.map { it.name }.toSet()
        excludedRandomPatterns3 = excludedRandomPatterns3.filter { it in names3 }.toSet()
        excludedRandomPatterns4 = excludedRandomPatterns4.filter { it in names4 }.toSet()
    }

    /** 根据已排除的名称重新计算三相/四相随机可选索引，默认未排除的图案全部参与随机。 */
    private fun applyRandomPatternSelection() {
        val selected3 = HashSet<String>()
        for (i in 1 until motion3.patterns.size) {
            val name = motion3.patterns[i].name
            if (name !in excludedRandomPatterns3) selected3.add(name)
        }
        motion3.setRandomPatternSelection(selected3)
        val selected4 = HashSet<String>()
        for (i in 1 until motion4.patterns.size) {
            val name = motion4.patterns[i].name
            if (name !in excludedRandomPatterns4) selected4.add(name)
        }
        motion4.setRandomPatternSelection(selected4)
    }

    // ---------------- 四相自定义图案队列 ----------------

    /**
     * 保存或更新一个自定义四相图案。
     * originalName 为 null 表示新建；否则替换同名旧图案（允许改名）。
     * 回调在主线程执行，error 为 null 表示成功。
     */
    fun saveCustomFourPhasePattern(
        originalName: String?,
        nameIn: String,
        points: List<String>,
        onResult: (String?) -> Unit,
    ) {
        engineHandler.post {
            val name = nameIn.trim()
            if (name.isEmpty()) {
                val err = appContext.getString(R.string.custom_pattern_name_empty)
                mainHandler.post { onResult(err) }
                return@post
            }
            if (points.isEmpty() || points.any { FourPhasePointCatalog.vector(it) == null }) {
                val err = appContext.getString(R.string.custom_pattern_seq_empty)
                mainHandler.post { onResult(err) }
                return@post
            }
            val list = customFourPhasePatterns.toMutableList()
            val existingIndex = if (originalName != null) {
                list.indexOfFirst { it.name == originalName }
            } else {
                -1
            }
            val collisionIndex = list.indexOfFirst { it.name == name }
            if (collisionIndex >= 0 && collisionIndex != existingIndex) {
                val err = appContext.getString(R.string.custom_pattern_name_exists)
                mainHandler.post { onResult(err) }
                return@post
            }
            val item = CustomFourPhasePattern(name, points.toList())
            if (existingIndex >= 0) {
                list[existingIndex] = item
            } else {
                list.add(item)
            }
            applyCustomFourPhasePatterns(list)
            Log.i(TAG, "saved custom four-phase pattern '$name' points=${points.joinToString("→")}")
            mainHandler.post { onResult(null) }
        }
    }

    /** 删除指定名称的自定义四相图案。回调在主线程执行。 */
    fun deleteCustomFourPhasePattern(name: String, onResult: (String?) -> Unit) {
        engineHandler.post {
            val list = customFourPhasePatterns.toMutableList()
            if (!list.removeAll { it.name == name }) {
                mainHandler.post { onResult(appContext.getString(R.string.custom_pattern_not_found)) }
                return@post
            }
            applyCustomFourPhasePatterns(list)
            Log.i(TAG, "deleted custom four-phase pattern '$name'")
            mainHandler.post { onResult(null) }
        }
    }

    private fun applyCustomFourPhasePatterns(list: List<CustomFourPhasePattern>) {
        customFourPhasePatterns = list
        motion4.setCustomPatterns(list.map { it.name to it.points })
        pruneRandomExcludedNames()
        applyRandomPatternSelection()
        saveAll()
        publishSnapshot()
    }

    private fun loadCustomFourPhasePatterns() {
        val raw = prefs.getString("fourphase_custom_patterns", null) ?: return
        val list = ArrayList<CustomFourPhasePattern>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                if (name.isEmpty() || list.any { it.name == name }) continue
                val ptsArr = obj.optJSONArray("points") ?: continue
                val pts = ArrayList<String>()
                var valid = true
                for (j in 0 until ptsArr.length()) {
                    val key = ptsArr.optString(j, "")
                    if (FourPhasePointCatalog.vector(key) == null) {
                        valid = false
                        break
                    }
                    pts.add(key)
                }
                if (valid && pts.isNotEmpty()) {
                    list.add(CustomFourPhasePattern(name, pts))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "failed to parse custom four-phase patterns: ${e.message}")
        }
        customFourPhasePatterns = list
        motion4.setCustomPatterns(list.map { it.name to it.points })
    }

    fun setConnectionMode(mode: Int) {
        engineHandler.post {
            if (mode != ConnectionMode.WIFI && mode != ConnectionMode.BLE) return@post
            if (connectionMode == mode) return@post
            if (state != EngineState.IDLE) return@post
            connectionMode = mode
            if (mode == ConnectionMode.WIFI) {
                stopControlSession()
                stopWifiPolling()
                bleLink.disconnect()
                // 切换到 WiFi 模式时，如果有从蓝牙读取的 IP，应用到配置中
                if (wifiIpText != null && wifiIpText!!.isNotEmpty()) {
                    ip = wifiIpText!!
                    saveSoon()
                    mainHandler.post { for (l in listeners) l.onConfigChanged() }
                }
            } else {
                startControlSessionIfNeeded()
            }
            saveSoon()
            publishSnapshot()
        }
    }

    fun startBleScan() {
        engineHandler.post {
            if (state != EngineState.IDLE) return@post
            bleLink.startScan()
            publishSnapshot()
        }
    }

    fun stopBleScan() {
        engineHandler.post { bleLink.stopScan() }
    }

    fun connectBle(address: String, name: String) {
        engineHandler.post {
            if (state != EngineState.IDLE) return@post
            val sameDevice = address == bleDeviceAddress && bleLink.isConnected
            bleDeviceAddress = address
            bleDeviceName = name
            if (sameDevice) {
                startControlSessionIfNeeded()
                saveSoon()
                requestWifiIp()
                publishSnapshot()
                return@post
            }
            stopControlSession()
            stopWifiPolling()
            wifiStatusText = ""
            wifiIpText = null
            wifiMessage = ""
            bleLink.stopScan()
            bleLink.connect(address)
            saveSoon()
            publishSnapshot()
        }
    }

    fun disconnectBle() {
        engineHandler.post {
            if (state != EngineState.IDLE) return@post
            stopControlSession()
            stopWifiPolling()
            // 断开蓝牙前，如果已读取到设备 IP，保存到配置中
            if (wifiIpText != null && wifiIpText!!.isNotEmpty()) {
                ip = wifiIpText!!
                saveSoon()
                mainHandler.post { for (l in listeners) l.onConfigChanged() }
            }
            bleLink.disconnect()
            // 清空状态显示，但配置中的 IP 已保存
            wifiStatusText = ""
            wifiIpText = null
            publishSnapshot()
        }
    }

    private fun stopControlSession() {
        val ctrl = controlDevice
        if (ctrl == null) return
        controlDevice = null
        if (device == null) bleSessionAdapter = null
        ctrl.stop(null)
    }

    private fun startControlSessionIfNeeded() {
        if (connectionMode != ConnectionMode.BLE) return
        if (state != EngineState.IDLE) return
        if (device != null || controlDevice != null) return
        if (!bleLink.isConnected) return
        val adapter = BleTransportAdapter(bleLink)
        bleSessionAdapter = adapter
        val dev = FocStimDevice(
            transportFactory = { adapter },
            outputMode = OutputMode.OUTPUT_UNKNOWN,
            sessionMode = DeviceSessionMode.CONTROL,
            handler = engineHandler,
            paramsProvider = { emptyMap() },
            listener = controlListener,
        )
        controlDevice = dev
        dev.start()
    }

    private val bleLinkListener = object : BleFocStimLink.Listener {
        override fun onStateChanged(state: Int) {
            bleState = state
            publishSnapshot()
        }

        override fun onScanStateChanged(scanning: Boolean) {
            bleScanning = scanning
            publishSnapshot()
        }

        override fun onConnected() {
            bleState = BleFocStimLink.STATE_CONNECTED
            val adapter = bleSessionAdapter
            if (adapter != null) {
                adapter.onLinkConnected()
            } else if (state == EngineState.IDLE && connectionMode == ConnectionMode.BLE) {
                startControlSessionIfNeeded()
            }
            engineHandler.postDelayed({
                if (bleLink.isConnected) bleLink.readWifiStatus()
            }, 600)
            publishSnapshot()
        }

        override fun onDisconnected(reason: String?) {
            bleState = BleFocStimLink.STATE_DISCONNECTED
            stopWifiPolling()
            wifiStatusText = ""
            wifiIpText = null
            val adapter = bleSessionAdapter
            adapter?.onLinkClosed(reason)
            publishSnapshot()
        }

        override fun onWifiStatus(text: String) {
            if (text == wifiStatusText) return
            wifiStatusText = text
            if (text.contains("已连接") || text.contains("失败") || text.contains("未找到")) {
                stopWifiPolling()
            }
            publishSnapshot()
        }
    }

    private val controlListener = object : FocStimListener {
        override fun onConnected() {}
        override fun onRunning() {}
        override fun onStopped(reason: String?) {
            if (controlDevice == null) return
            controlDevice = null
            if (device == null) bleSessionAdapter = null
            publishSnapshot()
        }

        override fun onDeviceVolume(volume: Float) {}
        override fun onSignalStats(transformer: Float, voltage: Float) {}
        override fun onSkinResistance(a: ComplexNumber, b: ComplexNumber, c: ComplexNumber, d: ComplexNumber) {}
        override fun onBattery(soc: Float) {}
        override fun onDebug(message: String) {
            Log.w(TAG, "control device message: $message")
        }
        override fun onFirmwareVersion(major: Int, minor: Int, revision: Int, branch: String) {
            handleFirmwareVersion(major, minor, revision, branch)
        }

        override fun onCapabilities(threePhase: Boolean, fourPhase: Boolean, battery: Boolean, deviceVolume: Boolean, lsm6dsox: Boolean) {
            handleCapabilities(threePhase, fourPhase, battery, deviceVolume, lsm6dsox)
        }

        override fun onImuSensitivity(accSensitivity: Float, gyrSensitivity: Float) {
            handleImuSensitivity(accSensitivity, gyrSensitivity)
        }
    }

    private fun handleFirmwareVersion(major: Int, minor: Int, revision: Int, branch: String) {
        firmwareVersion = com.restim.mobile.proto.FirmwareVersion(major, minor, revision, branch)
    }

    private fun handleCapabilities(
        threePhase: Boolean,
        fourPhase: Boolean,
        battery: Boolean,
        deviceVolume: Boolean,
        lsm6dsox: Boolean,
    ) {
        capabilities = com.restim.mobile.proto.Capabilities(
            threephase = threePhase,
            fourphase = fourPhase,
            battery = battery,
            deviceVolume = deviceVolume,
            maximumWaveformAmplitudeAmps = 0.2f,
            lsm6dsox = lsm6dsox,
        )
    }

    private fun handleImuSensitivity(accSensitivity: Float, gyrSensitivity: Float) {
        imuSensitivity = com.restim.mobile.proto.ImuSensitivity(
            accSensitivity = accSensitivity,
            gyrSensitivity = gyrSensitivity,
        )
    }

    fun setWifiCredentials(ssidIn: String, passwordIn: String) {
        engineHandler.post {
            val ssid = ssidIn.trim()
            val password = passwordIn
            if (ssid.isEmpty()) {
                wifiMessage = appContext.getString(R.string.wifi_ssid_empty)
                publishSnapshot()
                return@post
            }
            if (ssid.toByteArray(Charsets.UTF_8).size > 32) {
                wifiMessage = appContext.getString(R.string.wifi_ssid_too_long)
                publishSnapshot()
                return@post
            }
            if (password.toByteArray(Charsets.UTF_8).size > 64) {
                wifiMessage = appContext.getString(R.string.wifi_password_too_long)
                publishSnapshot()
                return@post
            }
            val dev = activeRpcDevice()
            if (dev == null) {
                wifiMessage = appContext.getString(R.string.wifi_not_connected)
                publishSnapshot()
                return@post
            }
            lastWifiSsid = ssid
            wifiMessage = appContext.getString(R.string.wifi_sending)
            publishSnapshot()
            dev.requestWifiSet(ssid, password) { ok, err ->
                wifiMessage = if (ok) {
                    appContext.getString(R.string.wifi_send_ok)
                    // 下发成功后立即尝试读取设备 IP 并保存
                    engineHandler.post {
                        val ipDev = activeRpcDevice()
                        if (ipDev != null) {
                            wifiMessage = appContext.getString(R.string.wifi_reading_ip)
                            publishSnapshot()
                            ipDev.requestWifiIp { deviceIp, readErr ->
                                if (readErr == null && deviceIp != null && deviceIp != 0) {
                                    val savedIp = formatIp(deviceIp)
                                    this.ip = savedIp
                                    saveSoon()
                                    mainHandler.post { for (l in listeners) l.onConfigChanged() }
                                }
                                if (readErr != null) {
                                    wifiMessage = appContext.getString(R.string.wifi_ip_read_failed_fmt, readErr)
                                } else if (deviceIp == null || deviceIp == 0) {
                                    wifiMessage = appContext.getString(R.string.wifi_ip_none)
                                } else {
                                    wifiMessage = appContext.getString(R.string.wifi_ip_read_ok)
                                }
                                publishSnapshot()
                            }
                        }
                    }
                    ""
                } else {
                    appContext.getString(R.string.wifi_send_failed_fmt, err ?: "")
                }
                if (ok) startWifiStatusPolling()
                saveSoon()
                publishSnapshot()
            }
        }
    }

    fun requestWifiIp() {
        engineHandler.post {
            val dev = activeRpcDevice()
            if (dev == null) {
                wifiMessage = appContext.getString(R.string.wifi_not_connected)
                publishSnapshot()
                return@post
            }
            wifiMessage = appContext.getString(R.string.wifi_reading_ip)
            publishSnapshot()
            dev.requestWifiIp { ip, err ->
                if (err != null) {
                    wifiMessage = appContext.getString(R.string.wifi_ip_read_failed_fmt, err)
                } else if (ip == null || ip == 0) {
                    wifiIpText = null
                    wifiMessage = appContext.getString(R.string.wifi_ip_none)
                } else {
                    val text = formatIp(ip)
                    this.ip = text
                    wifiIpText = text
                    wifiMessage = appContext.getString(R.string.wifi_ip_read_ok)
                    saveSoon()
                }
                publishSnapshot()
            }
        }
    }

    fun refreshWifiStatus() {
        engineHandler.post {
            if (bleLink.isConnected) bleLink.readWifiStatus()
        }
    }

    private fun activeRpcDevice(): FocStimDevice? = device ?: controlDevice

    private fun formatIp(ip: Int): String {
        val a = (ip ushr 24) and 0xFF
        val b = (ip ushr 16) and 0xFF
        val c = (ip ushr 8) and 0xFF
        val d = ip and 0xFF
        return "$a.$b.$c.$d"
    }

    private fun startWifiStatusPolling() {
        wifiPollToken++
        val token = wifiPollToken
        wifiPollRemaining = 20
        scheduleWifiPoll(token)
    }

    private fun scheduleWifiPoll(token: Int) {
        if (token != wifiPollToken) return
        if (wifiPollRemaining <= 0) return
        wifiPollRemaining--
        if (bleLink.isConnected) bleLink.readWifiStatus()
        engineHandler.postDelayed({
            if (token == wifiPollToken) scheduleWifiPoll(token)
        }, 1500)
    }

    fun stopWifiPolling() {
        wifiPollToken++
        wifiPollRemaining = 0
    }

    // ---------------- WiFi 扫描 ----------------

    /** 开始扫描附近 WiFi 网络 */
    fun startWifiScan() {
        engineHandler.post {
            if (state != EngineState.IDLE) return@post
            if (wifiScanning) return@post
            
            wifiScanning = true
            wifiScanDevices = emptyList()
            
            val manager = appContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
            
            // 监听扫描结果广播（不需要 connectionInfo）
            val scanReceiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: android.content.Intent?) {
                    if (intent?.action == android.net.wifi.WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) {
                        try {
                            val results = manager.scanResults ?: return
                            
                            // 过滤并转换结果（只显示信号强度 >= -75dBm 的网络）
                            val newDevices = mutableListOf<WifiScanResult>()
                            for (result in results) {
                                if (result.level > -75) {
                                    try {
                                        val ssidVal = result.SSID ?: ""
                                        val bssidVal = result.BSSID ?: ""
                                        newDevices.add(WifiScanResult(
                                            ssid = if (ssidVal.isEmpty()) "未知网络" else ssidVal.removeSurrounding("\""),
                                            bssid = bssidVal,
                                            rssi = result.level,
                                            frequency = result.frequency
                                        ))
                                    } catch (e: Exception) {
                                        // 跳过无法访问的字段
                                    }
                                }
                            }
                            
                            // 按信号强度排序，最多显示 20 个
                            wifiScanDevices = newDevices.sortedByDescending { it.rssi }.take(20)
                            publishSnapshot()
                        } catch (e: Exception) {}
                    }
                }
            }
            
            try {
                val intentFilter = android.content.IntentFilter(android.net.wifi.WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
                appContext.registerReceiver(scanReceiver, intentFilter)
                
                // 扫描完成后取消注册（超时或手动停止）
                engineHandler.postDelayed({
                    try { appContext.unregisterReceiver(scanReceiver) } catch (e: Exception) {}
                    wifiScanning = false
                    publishSnapshot()
                }, 5000)
                
                // 开始扫描
                manager.startScan()
            } catch (e: SecurityException) {
                // 权限不足，直接停止扫描
                engineHandler.post {
                    wifiScanning = false
                    publishSnapshot()
                }
            } catch (e: Exception) {
                engineHandler.post {
                    wifiScanning = false
                    publishSnapshot()
                }
            }
        }
    }

    /** 停止 WiFi 扫描 */
    fun stopWifiScan() {
        engineHandler.post {
            wifiScanning = false
            publishSnapshot()
        }
    }

    fun applyConfig(newConfig: DeviceConfig, newIp: String) {
        engineHandler.post {
            device?.stop(null)
            config = newConfig
            ip = newIp
            // 与原版 set_safety_limits + QDoubleSpinBox 范围限制一致：夹紧载波频率轴
            axes.carrierFrequency.set(
                clip(axes.carrierFrequency.lastValue(), newConfig.minFrequency, newConfig.maxFrequency)
            )
            axes.abACarrier.set(clip(axes.abACarrier.lastValue(), newConfig.minFrequency, newConfig.maxFrequency))
            axes.abBCarrier.set(clip(axes.abBCarrier.lastValue(), newConfig.minFrequency, newConfig.maxFrequency))
            resetStats()
            saveAll()
            mainHandler.post { for (l in listeners) l.onConfigChanged() }
            publishSnapshot()
        }
    }

    private fun createAlgorithm(): FocAlgorithm = when (config.mode) {
        DeviceMode.THREE_PHASE -> ThreePhaseFocAlgorithm(axes, config, sensors)
        DeviceMode.FOUR_PHASE -> FourPhaseFocAlgorithm(axes, config, sensors)
        DeviceMode.AB_TEST -> ABTestFocAlgorithm(axes, config, { isA -> abIsA = isA }, sensors)
    }

    private fun resetStats() {
        transformer = 0.0
        transformerMax = 0.0
        voltage = 0.0
        voltageMax = 0.0
        resistanceA = ComplexNumber(0.0, 0.0)
        resistanceB = ComplexNumber(0.0, 0.0)
        resistanceC = ComplexNumber(0.0, 0.0)
        resistanceD = ComplexNumber(0.0, 0.0)
    }

    private val deviceListener = object : FocStimListener {
        override fun onConnected() {
            Log.i(TAG, "device transport connected")
            if (state == EngineState.CONNECTING) state = EngineState.STARTING
        }

        override fun onRunning() {
            Log.i(TAG, "device is running")
            state = EngineState.RUNNING
            if (pendingFunscriptPlay) {
                pendingFunscriptPlay = false
                funscriptPlayback.play(Clock.now())
                volume.setPlayState(true)
                publishSnapshot()
            }
        }

        override fun onStopped(reason: String?) {
            if (reason != null) {
                Log.e(TAG, "stimulation stopped: $reason")
            } else {
                Log.i(TAG, "stimulation stopped")
            }
            state = EngineState.IDLE
            errorDetail = reason
            device = null
            algorithm = null
            volume.setPlayState(false)
            pendingFunscriptPlay = false
            funscriptPlayback.stop()
            RestimService.stop(appContext)
            val wasBle = bleSessionAdapter != null
            bleSessionAdapter = null
            if (wasBle && connectionMode == ConnectionMode.BLE && bleLink.isConnected) {
                engineHandler.post { startControlSessionIfNeeded() }
            }
            publishSnapshot()
        }

        override fun onDeviceVolume(volume: Float) {
            deviceVolumePercent = Math.round(volume * 100.0).toInt()
        }

        override fun onSignalStats(transformer: Float, voltage: Float) {
            val t = transformer.toDouble()
            val v = voltage.toDouble()
            this@RestimEngine.transformer = t
            this@RestimEngine.voltage = v
            transformerMax = max(transformerMax, t)
            voltageMax = max(voltageMax, v)
        }

        override fun onSkinResistance(a: ComplexNumber, b: ComplexNumber, c: ComplexNumber, d: ComplexNumber) {
            resistanceA = a
            resistanceB = b
            resistanceC = c
            resistanceD = d
        }

        override fun onBattery(soc: Float) {
            batteryPercent = Math.round(soc * 100.0).toInt()
        }

        override fun onDebug(message: String) {
            Log.w(TAG, "device message: $message")
        }

        override fun onFirmwareVersion(major: Int, minor: Int, revision: Int, branch: String) {
            handleFirmwareVersion(major, minor, revision, branch)
        }

        override fun onCapabilities(threePhase: Boolean, fourPhase: Boolean, battery: Boolean, deviceVolume: Boolean, lsm6dsox: Boolean) {
            handleCapabilities(threePhase, fourPhase, battery, deviceVolume, lsm6dsox)
        }

        override fun onImuSensitivity(accSensitivity: Float, gyrSensitivity: Float) {
            handleImuSensitivity(accSensitivity, gyrSensitivity)
        }

        override fun onImuData(
            sampleRate: Double,
            accX: Double, accY: Double, accZ: Double,
            gyrX: Double, gyrY: Double, gyrZ: Double,
        ) {
            sensors.onImu(ImuData(sampleRate, accX, accY, accZ, gyrX, gyrY, gyrZ))
        }

        override fun onAs5311(x: Double) {
            sensors.onAs5311(As5311Data(x))
        }

        override fun onPressure(pressure: Double) {
            if (pressureSource == PressureSource.DEVICE) {
                sensors.onPressure(PressureData(pressure))
            }
        }
    }

    // ---------------- 传感器设置与控制 ----------------

    fun setSensorSuppression(percent: Double) {
        engineHandler.post {
            axes.sensorSuppression.add(clip(percent / 100.0, 0.0, 1.0))
            saveSoon()
        }
    }

    /** 切换压力传感器来源；选择灵猫时启动 BLE 连接（权限由界面层保证）。 */
    fun setPressureSource(source: Int) {
        engineHandler.post {
            if (source == pressureSource) {
                if (source == PressureSource.CIVET) startCivetInternal()
                return@post
            }
            pressureSource = source
            if (source == PressureSource.CIVET) {
                startCivetInternal()
            } else {
                civet?.stop()
            }
            saveSoon()
            publishSnapshot()
        }
    }

    private fun startCivetInternal() {
        val existing = civet
        if (existing != null) {
            existing.start()
            return
        }
        civetState = CivetBleSensor.STATE_SCANNING
        val sensor = CivetBleSensor(appContext, engineHandler, civetListener)
        civet = sensor
        sensor.start()
        publishSnapshot()
    }

    private val civetListener = object : CivetBleSensor.Listener {
        override fun onStateChanged(state: Int) {
            civetState = state
            if (state == CivetBleSensor.STATE_DISABLED) civetBattery = null
            publishSnapshot()
        }

        override fun onPressure(pressurePa: Double, dt: Double) {
            if (pressureSource == PressureSource.CIVET) {
                sensors.onPressure(PressureData(pressurePa), dt)
            }
        }

        override fun onBattery(percent: Int) {
            civetBattery = percent
            publishSnapshot()
        }
    }

    // ---------------- 图案/触控交互 ----------------

    fun selectPattern(index: Int) {
        engineHandler.post {
            if (config.mode == DeviceMode.FOUR_PHASE) {
                motion4.setPatternIndex(index)
            } else {
                motion3.setPatternIndex(index)
            }
        }
    }

    fun setVelocity(v: Double) {
        engineHandler.post {
            velocity = clip(v, 0.0, 100.0)
            motion3.applyVelocity(velocity)
            motion4.applyVelocity(velocity)
        }
    }

    fun touchThree(alphaIn: Double, betaIn: Double, pressed: Boolean) {
        engineHandler.post {
            var a = alphaIn
            var b = betaIn
            var n = norm2(a, b)
            if (n >= 1.0) {
                a /= n
                b /= n
            }
            val transform = displayTransform().createTransform()
            val inv = transform.applyInverse(a, b)
            a = inv.first
            b = inv.second
            n = norm2(a, b)
            if (n >= 1.0) {
                a /= n
                b /= n
            }
            motion3.mouseEvent(a, b, pressed)
        }
    }

    fun touchFourAll(a: Double, b: Double, c: Double, d: Double) {
        engineHandler.post { motion4.mouseEvent(a, b, c, d) }
    }

    /** 四相底部电极条触控；press=true 时先执行原版 refresh_boxes 行为。 */
    fun touchFourElectrode(index: Int, value: Double, press: Boolean) {
        engineHandler.post {
            if (press) {
                val last = motion4.lastDisplay
                val constrained = constrain4pAmplitudes(last[0], last[1], last[2], last[3])
                motion4.mouseEvent(constrained[0], constrained[1], constrained[2], constrained[3])
            }
            when (index) {
                0 -> motion4.mouseEventE1(value)
                1 -> motion4.mouseEventE2(value)
                2 -> motion4.mouseEventE3(value)
                3 -> motion4.mouseEventE4(value)
            }
        }
    }

    // ---------------- 界面快照 ----------------

    private fun displayTransform(): DisplayTransform = DisplayTransform(
        transformEnabled = axes.transformEnabled.asBool(),
        rotation = axes.transformRotation.lastValue(),
        mirror = axes.transformMirror.asBool(),
        top = axes.transformTop.lastValue(),
        bottom = axes.transformBottom.lastValue(),
        left = axes.transformLeft.lastValue(),
        right = axes.transformRight.lastValue(),
        mapToEdgeEnabled = axes.mapToEdgeEnabled.asBool(),
        mapToEdgeStart = axes.mapToEdgeStart.lastValue(),
        mapToEdgeLength = axes.mapToEdgeLength.lastValue(),
        mapToEdgeInvert = axes.mapToEdgeInvert.asBool(),
    )

    private fun computeDetails(transform: DisplayTransform): DetailsData {
        var alpha = axes.alpha.lastValue()
        var beta = axes.beta.lastValue()
        if (transform.transformEnabled) {
            val tr = ThreePhaseCoordinateTransform(
                transform.rotation, transform.mirror,
                transform.top, transform.bottom, transform.left, transform.right,
            )
            val p = tr.transform(alpha, beta)
            alpha = p.first
            beta = p.second
            val norm = max(norm2(alpha, beta), 1.0)
            alpha /= norm
            beta /= norm
        }
        if (transform.mapToEdgeEnabled) {
            val tr = ThreePhaseCoordinateTransformMapToEdge(
                transform.mapToEdgeStart, transform.mapToEdgeLength, transform.mapToEdgeInvert
            )
            val p = tr.transform(alpha, beta)
            alpha = p.first
            beta = p.second
            val norm = max(norm2(alpha, beta), 1.0)
            alpha /= norm
            beta /= norm
        }
        val channel = ThreePhaseSignalGenerator.channelAmplitude(alpha, beta)
        val electrode = ThreePhaseSignalGenerator.electrodeAmplitude(alpha, beta)
        return DetailsData(
            leftAmp = channel[0],
            rightAmp = channel[1],
            centerAmp = channel[2],
            phaseDeg = channel[3] / Math.PI * 180.0,
            alpha = alpha,
            beta = beta,
            r = norm2(alpha, beta),
            thetaDeg = atan2(beta, alpha) / Math.PI * 180.0,
            neutral = electrode[0],
            left = electrode[1],
            right = electrode[2],
        )
    }

    private fun publishSnapshot() {
        // 没有界面监听时不做快照计算，也避免后台无意义刷新
        if (listeners.isEmpty()) return
        val transform = displayTransform()
        val vol = volume.display()
        val isFour = config.mode == DeviceMode.FOUR_PHASE
        val snapshot = UiSnapshot(
            state = state,
            playing = volume.playing,
            errorDetail = errorDetail,
            mode = config.mode,
            deviceVolumePercent = deviceVolumePercent,
            batteryPercent = batteryPercent,
            transformer = transformer,
            transformerMax = transformerMax,
            voltage = voltage,
            voltageMax = voltageMax,
            resistanceA = resistanceA,
            resistanceB = resistanceB,
            resistanceC = resistanceC,
            resistanceD = resistanceD,
            displayAlpha = motion3.lastDisplayA,
            displayBeta = motion3.lastDisplayB,
            displayPath = if (isFour) emptyList() else motion3.pathSnapshot(),
            intensities = motion4.lastDisplay.copyOf(),
            masterVolumePercent = vol.masterPercent,
            effectiveVolumePercent = vol.effectivePercent,
            apiVolumePercent = vol.apiPercent,
            inactivityVolumePercent = vol.inactivityPercent,
            externalVolumePercent = vol.externalPercent,
            firmwareVersion = firmwareVersion,
            capabilities = capabilities,
            imuSensitivity = imuSensitivity,
            details = computeDetails(transform),
            abIsA = abIsA,
            patternIndex = if (isFour) motion4.patternIndex else motion3.patternIndex,
            transform = transform,
            sensorLive = sensors.live(clip(axes.sensorSuppression.lastValue(), 0.0, 1.0)),
            pressureSource = pressureSource,
            civetState = civetState,
            civetBattery = civetBattery,
            connectionMode = connectionMode,
            bleState = bleState,
            bleScanning = bleScanning,
            bleDevices = if (connectionMode == ConnectionMode.BLE) bleLink.devices() else emptyList(),
            bleDeviceAddress = bleDeviceAddress,
            bleDeviceName = bleDeviceName,
            wifiStatusText = wifiStatusText,
            wifiIpText = wifiIpText,
            wifiMessage = wifiMessage,
            wifiScanningDevices = wifiScanDevices,
            funscriptFiles = funscriptFileInfos,
            funscriptPlaying = funscriptPlayback.playing,
            funscriptPaused = funscriptPlayback.paused,
            funscriptLoop = funscriptPlayback.loop,
            funscriptPosition = funscriptPlayback.positionAt(Clock.now()),
            funscriptDuration = funscriptPlayback.duration,
            funscriptMessage = funscriptMessage,
        )
        // 合并投递：主线程正在忙时只保留最新一帧，避免恢复后一次性补执行大量快照
        pendingSnapshot = snapshot
        if (snapshotPending.compareAndSet(false, true)) {
            mainHandler.post {
                snapshotPending.set(false)
                val latest = pendingSnapshot
                if (latest != null) {
                    for (l in listeners) l.onSnapshot(latest)
                }
            }
        }
    }

    // ---------------- 设置持久化 ----------------

    fun saveSoon() {
        engineHandler.post {
            saveToken++
            val token = saveToken
            engineHandler.postDelayed({
                if (token == saveToken) saveAll()
            }, 250)
        }
    }

    private fun saveAll() {
        val e = prefs.edit()
        e.putString("focstim_ip", ip)
        e.putInt("connection_mode", connectionMode)
        e.putString("ble_device_address", bleDeviceAddress)
        e.putString("ble_device_name", bleDeviceName)
        e.putString("wifi_last_ssid", lastWifiSsid)
        e.putFloat("device_timeout_seconds", deviceTimeoutSeconds.toFloat())
        e.putInt("pattern_play_mode", patternPlayMode)
        e.putInt("pattern_duration_type", patternDurationType)
        e.putFloat("pattern_duration_fixed", patternDurationFixed.toFloat())
        e.putFloat("pattern_duration_min", patternDurationMin.toFloat())
        e.putFloat("pattern_duration_max", patternDurationMax.toFloat())
        e.putStringSet("random_patterns_excluded_3", excludedRandomPatterns3)
        e.putStringSet("random_patterns_excluded_4", excludedRandomPatterns4)
        e.putBoolean("funscript_loop", funscriptPlayback.loop)
        val customArr = JSONArray()
        for (item in customFourPhasePatterns) {
            val obj = JSONObject()
            obj.put("name", item.name)
            obj.put("points", JSONArray(item.points))
            customArr.put(obj)
        }
        e.putString("fourphase_custom_patterns", customArr.toString())
        e.putInt("device_mode", config.mode.ordinal)
        e.putFloat("device_config_min_freq", config.minFrequency.toFloat())
        e.putFloat("device_config_max_freq", config.maxFrequency.toFloat())
        e.putFloat("device_config_waveform_amplitude_amps", config.waveformAmplitudeAmps.toFloat())

        e.putFloat("pulse_carrier_frequency", axes.carrierFrequency.lastValue().toFloat())
        e.putFloat("pulse_frequency", axes.pulseFrequency.lastValue().toFloat())
        e.putFloat("pulse_width", axes.pulseWidth.lastValue().toFloat())
        e.putFloat("pulse_interval_random", (axes.pulseIntervalRandom.lastValue() * 100.0).toFloat())
        e.putFloat("pulse_rise_time", axes.pulseRiseTime.lastValue().toFloat())

        e.putFloat("volume_default_level", volume.masterVolumePercent.toFloat())
        e.putFloat("volume_ramp_target", (volume.rampTargetPercent / 100.0).toFloat())
        e.putFloat("volume_ramp_increment_rate", volume.rampRatePerMin.toFloat())
        e.putFloat("volume_inactivity_time", volume.inactivityRampTime.toFloat())
        e.putFloat("volume_inactivity_threshold", volume.inactivityThreshold.toFloat())
        e.putFloat("volume_inactivity_volume", volume.inactivityReducePercent.toFloat())
        e.putFloat("volume_slow_start_time", volume.slowStartTime.toFloat())
        e.putFloat("tau_us", axes.tau.lastValue().toFloat())
        e.putBoolean("pulse_frequency_calibration_enable", axes.enablePulseFreqAdjust.asBool())
        e.putBoolean("burst_gap_enable", axes.enableBurstGap.asBool())

        e.putFloat("threephase_calibration_neutral", axes.calNeutral.lastValue().toFloat())
        e.putFloat("threephase_calibration_right", axes.calRight.lastValue().toFloat())
        e.putFloat("threephase_calibration_center", axes.calCenter.lastValue().toFloat())

        val scaleEnabled = axes.transformEnabled.asBool()
        val edgeEnabled = axes.mapToEdgeEnabled.asBool()
        e.putBoolean("threephase_transform_enabled", scaleEnabled || edgeEnabled)
        e.putInt("threephase_transform_combobox_selection", if (edgeEnabled) 1 else 0)
        e.putFloat("threephase_transform_rotate", axes.transformRotation.lastValue().toFloat())
        e.putBoolean("threephase_transform_mirror", axes.transformMirror.asBool())
        e.putFloat("threephase_transform_limit_top", axes.transformTop.lastValue().toFloat())
        e.putFloat("threephase_transform_limit_bottom", axes.transformBottom.lastValue().toFloat())
        e.putFloat("threephase_transform_limit_left", axes.transformLeft.lastValue().toFloat())
        e.putFloat("threephase_transform_limit_right", axes.transformRight.lastValue().toFloat())
        e.putFloat("threephase_map_to_edge_start", axes.mapToEdgeStart.lastValue().toFloat())
        e.putFloat("threephase_map_to_edge_length", axes.mapToEdgeLength.lastValue().toFloat())
        e.putBoolean("threephase_map_to_edge_invert", axes.mapToEdgeInvert.asBool())

        e.putFloat("fourphase_calibration_a", axes.cal4A.lastValue().toFloat())
        e.putFloat("fourphase_calibration_b", axes.cal4B.lastValue().toFloat())
        e.putFloat("fourphase_calibration_c", axes.cal4C.lastValue().toFloat())
        e.putFloat("fourphase_calibration_d", axes.cal4D.lastValue().toFloat())
        e.putFloat("fourphase_calibration_center_reduction", axes.cal4CenterReduction.lastValue().toFloat())

        // 传感器
        e.putFloat("sensor_suppression", axes.sensorSuppression.lastValue().toFloat())
        e.putInt("sensor_pressure_source", pressureSource)
        sensors.hipThrust.apply {
            e.putFloat("sensor_imu_hipthrust_position", position.toFloat())
            e.putFloat("sensor_imu_hipthrust_alpha", alpha.toFloat())
            e.putFloat("sensor_imu_hipthrust_position_volume", positionVolume.toFloat())
            e.putFloat("sensor_imu_hipthrust_velocity", velocity.toFloat())
            e.putFloat("sensor_imu_hipthrust_velocity_volume", velocityVolume.toFloat())
            e.putBoolean("sensor_imu_hipthrust_enabled", enabled)
        }
        sensors.imuVelocity.apply {
            e.putFloat("sensor_imu_velocity_threshold", threshold.toFloat())
            e.putFloat("sensor_imu_velocity_range", range.toFloat())
            e.putFloat("sensor_imu_velocity_volume", volumeChange.toFloat())
            e.putFloat("sensor_imu_velocity_decay", decay.toFloat())
            e.putBoolean("sensor_imu_velocity_enabled", enabled)
        }
        sensors.as5311Absolute.apply {
            e.putFloat("sensor_as5311_absolute_threshold", threshold.toFloat())
            e.putFloat("sensor_as5311_absolute_range", range.toFloat())
            e.putFloat("sensor_as5311_absolute_volume", volumeChange.toFloat())
            e.putFloat("sensor_as5311_absolute_decay", decay.toFloat())
            e.putBoolean("sensor_as5311_absolute_enabled", enabled)
        }
        sensors.as5311HighPass.apply {
            e.putFloat("sensor_as5311_highpass_threshold", threshold.toFloat())
            e.putFloat("sensor_as5311_highpass_range", range.toFloat())
            e.putFloat("sensor_as5311_highpass_volume", volumeChange.toFloat())
            e.putBoolean("sensor_as5311_highpass_absolute", absolute)
            e.putBoolean("sensor_as5311_highpass_enabled", enabled)
        }
        sensors.as5311Velocity.apply {
            e.putFloat("sensor_as5311_velocity_threshold", threshold.toFloat())
            e.putFloat("sensor_as5311_velocity_range", range.toFloat())
            e.putFloat("sensor_as5311_velocity_volume", volumeChange.toFloat())
            e.putFloat("sensor_as5311_velocity_decay", decay.toFloat())
            e.putBoolean("sensor_as5311_velocity_absolute", absolute)
            e.putBoolean("sensor_as5311_velocity_enabled", enabled)
        }
        sensors.pressureAbsolute.apply {
            e.putFloat("sensor_pressure_absolute_threshold", threshold.toFloat())
            e.putFloat("sensor_pressure_absolute_range", range.toFloat())
            e.putFloat("sensor_pressure_absolute_volume", volumeChange.toFloat())
            e.putBoolean("sensor_pressure_absolute_enabled", enabled)
        }
        sensors.pressureDepletion.apply {
            e.putFloat("sensor_pressure_depletion_threshold", arousalThreshold.toFloat())
            e.putFloat("sensor_pressure_depletion_ramp_time", rampTime.toFloat())
            e.putFloat("sensor_pressure_depletion_start_volume", startVolume.toFloat())
            e.putBoolean("sensor_pressure_depletion_enabled", enabled)
        }

        e.apply()
    }

    companion object {
        private const val TAG = "RestimEngine"
        const val PREFS_NAME = "restim_mobile"
    }
}

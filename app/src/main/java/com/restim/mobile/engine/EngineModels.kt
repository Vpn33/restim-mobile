package com.restim.mobile.engine

import com.restim.mobile.math.Axis
import com.restim.mobile.math.ComplexNumber
import com.restim.mobile.math.ConstantAxis
import com.restim.mobile.math.ThreePhaseCoordinateTransform
import com.restim.mobile.math.ThreePhaseCoordinateTransformMapToEdge
import com.restim.mobile.math.ThreePhasePosition
import com.restim.mobile.math.ThreePhasePositionParams
import com.restim.mobile.math.ThreePhasePositionTransformParams
import com.restim.mobile.math.ThreePhaseTransform
import com.restim.mobile.math.TemporalAxis
import com.restim.mobile.ble.BleDeviceEntry
import com.restim.mobile.funscript.FunscriptFileInfo
import com.restim.mobile.proto.Capabilities
import com.restim.mobile.proto.FirmwareVersion
import com.restim.mobile.proto.ImuSensitivity
import com.restim.mobile.sensor.SensorLive

/** 设备连接方式。 */
object ConnectionMode {
    /** WiFi/TCP（使用设备 IP 连接 55533 端口）。 */
    const val WIFI = 0
    /** 蓝牙 BLE 透传。 */
    const val BLE = 1
}

/** 设备模式：仅保留 FOC-Stim 的三相、四相与三相 A/B 测试。 */
enum class DeviceMode {
    THREE_PHASE,
    FOUR_PHASE,
    AB_TEST,
}

/** 设备配置（对应原版 DeviceConfiguration）。 */
data class DeviceConfig(
    val mode: DeviceMode = DeviceMode.THREE_PHASE,
    val minFrequency: Double = 500.0,
    val maxFrequency: Double = 1000.0,
    val waveformAmplitudeAmps: Double = 0.120,
)

/** 运行时状态。 */
enum class EngineState {
    IDLE,
    CONNECTING,
    STARTING,
    RUNNING,
}

/** 音量相关轴（原版 VolumeParams）。 */
class VolumeAxes(
    val api: Axis,
    val master: Axis,
    val inactivity: Axis,
    val external: Axis,
)

/**
 * 引擎的全部信号轴，与原版各设置控件创建的轴一一对应。
 */
class EngineAxes {
    // 位置/强度轴
    val alpha = TemporalAxis(0.0)
    val beta = TemporalAxis(0.0)
    val intensityA = TemporalAxis(0.0)
    val intensityB = TemporalAxis(0.0)
    val intensityC = TemporalAxis(0.0)
    val intensityD = TemporalAxis(0.0)

    // 音量轴
    val apiVolume = TemporalAxis(1.0)
    val externalVolume = TemporalAxis(1.0)
    val inactivityVolume = TemporalAxis(1.0)
    val masterVolume = TemporalAxis(0.1)

    // 传感器抑制轴（原版 S1 轴，0..1）
    val sensorSuppression = TemporalAxis(0.0)

    // 音量面板中的常量轴
    val tau = ConstantAxis(355.0)
    val enablePulseFreqAdjust = ConstantAxis(1.0)
    val enableBurstGap = ConstantAxis(1.0)

    // 脉冲设置（原版 create_constant_axis）
    val carrierFrequency = ConstantAxis(700.0)
    val pulseFrequency = ConstantAxis(70.0)
    val pulseWidth = ConstantAxis(5.0)
    val pulseIntervalRandom = ConstantAxis(0.1)
    val pulseRiseTime = ConstantAxis(10.0)

    // 三相校准（时间轴）
    val calNeutral = TemporalAxis(0.0)
    val calRight = TemporalAxis(0.0)
    val calCenter = TemporalAxis(-0.604)

    // 三相位置变换参数
    val transformEnabled = ConstantAxis(0.0)
    val transformRotation = ConstantAxis(0.0)
    val transformMirror = ConstantAxis(0.0)
    val transformTop = ConstantAxis(1.0)
    val transformBottom = ConstantAxis(-1.0)
    val transformLeft = ConstantAxis(-1.0)
    val transformRight = ConstantAxis(1.0)
    val mapToEdgeEnabled = ConstantAxis(0.0)
    val mapToEdgeStart = ConstantAxis(0.0)
    val mapToEdgeLength = ConstantAxis(200.0)
    val mapToEdgeInvert = ConstantAxis(0.0)

    // 四相校准（常量轴）
    val cal4A = ConstantAxis(0.0)
    val cal4B = ConstantAxis(0.0)
    val cal4C = ConstantAxis(0.0)
    val cal4D = ConstantAxis(0.0)
    val cal4CenterReduction = ConstantAxis(0.07)

    // A/B 测试参数（原版为非持久化设置，每次启动使用默认值）
    val abAVolume = ConstantAxis(1.0)
    val abATrainDuration = ConstantAxis(1.0)
    val abACarrier = ConstantAxis(1000.0)
    val abAPulseFrequency = ConstantAxis(50.0)
    val abAPulseWidth = ConstantAxis(5.0)
    val abAPulseIntervalRandom = ConstantAxis(0.0)
    val abAPulseRiseTime = ConstantAxis(2.0)

    val abBVolume = ConstantAxis(1.0)
    val abBTrainDuration = ConstantAxis(1.0)
    val abBCarrier = ConstantAxis(1000.0)
    val abBPulseFrequency = ConstantAxis(50.0)
    val abBPulseWidth = ConstantAxis(5.0)
    val abBPulseIntervalRandom = ConstantAxis(0.0)
    val abBPulseRiseTime = ConstantAxis(2.0)

    fun positionParams(): ThreePhasePositionParams = ThreePhasePositionParams(alpha, beta)

    fun transformParams(): ThreePhasePositionTransformParams = ThreePhasePositionTransformParams(
        transformEnabled, transformRotation, transformMirror,
        transformTop, transformBottom, transformLeft, transformRight,
        mapToEdgeEnabled, mapToEdgeStart, mapToEdgeLength, mapToEdgeInvert,
    )

    fun threePhasePosition(): ThreePhasePosition = ThreePhasePosition(positionParams(), transformParams())

    fun volumeAxes(): VolumeAxes = VolumeAxes(apiVolume, masterVolume, inactivityVolume, externalVolume)
}

/** 显示/触摸使用的三相变换配置快照（与视图共享，避免跨线程读取轴）。 */
data class DisplayTransform(
    val transformEnabled: Boolean,
    val rotation: Double,
    val mirror: Boolean,
    val top: Double,
    val bottom: Double,
    val left: Double,
    val right: Double,
    val mapToEdgeEnabled: Boolean,
    val mapToEdgeStart: Double,
    val mapToEdgeLength: Double,
    val mapToEdgeInvert: Boolean,
) {
    /** 与 ThreephaseWidgetAlphaBeta.refresh_transform 相同的优先级：Scale > MapToEdge > 无。 */
    fun createTransform(): ThreePhaseTransform {
        val scaleTransform = if (transformEnabled) {
            ThreePhaseCoordinateTransform(rotation, mirror, top, bottom, left, right)
        } else null
        val edgeTransform = if (!transformEnabled && mapToEdgeEnabled) {
            ThreePhaseCoordinateTransformMapToEdge(mapToEdgeStart, mapToEdgeLength, mapToEdgeInvert)
        } else null
        return ThreePhaseTransform(scaleTransform, edgeTransform)
    }
}

/** Details 面板显示数据。 */
data class DetailsData(
    val leftAmp: Double,
    val rightAmp: Double,
    val centerAmp: Double,
    val phaseDeg: Double,
    val alpha: Double,
    val beta: Double,
    val r: Double,
    val thetaDeg: Double,
    val neutral: Double,
    val left: Double,
    val right: Double,
)

/** 发送给 UI 的只读快照。 */
data class UiSnapshot(
    val state: EngineState,
    val playing: Boolean,
    val errorDetail: String?,
    val mode: DeviceMode,
    val deviceVolumePercent: Int?,
    val batteryPercent: Int?,
    val transformer: Double,
    val transformerMax: Double,
    val voltage: Double,
    val voltageMax: Double,
    val resistanceA: ComplexNumber,
    val resistanceB: ComplexNumber,
    val resistanceC: ComplexNumber,
    val resistanceD: ComplexNumber,
    val displayAlpha: Double,
    val displayBeta: Double,
    val displayPath: List<DoubleArray>,
    val intensities: DoubleArray,
    val masterVolumePercent: Double,
    val effectiveVolumePercent: Int,
    val apiVolumePercent: Int,
    val inactivityVolumePercent: Int,
    val externalVolumePercent: Int,
    val firmwareVersion: FirmwareVersion?,
    val capabilities: Capabilities?,
    val imuSensitivity: ImuSensitivity?,
    val details: DetailsData,
    val abIsA: Boolean,
    /** 当前正在播放的图案索引（用于同步图案下拉框）。 */
    val patternIndex: Int = 0,
    val transform: DisplayTransform,
    val sensorLive: SensorLive,
    val pressureSource: Int,
    val civetState: Int,
    val civetBattery: Int?,
    // 连接与蓝牙/WiFi 配置
    val connectionMode: Int = ConnectionMode.WIFI,
    val bleState: Int = 0,
    val bleScanning: Boolean = false,
    val bleDevices: List<BleDeviceEntry> = emptyList(),
    val bleDeviceAddress: String? = null,
    val bleDeviceName: String? = null,
    val wifiStatusText: String = "",
    val wifiIpText: String? = null,
    val wifiMessage: String = "",
    val wifiScanningDevices: List<WifiScanResult> = emptyList(),
    // Funscript 播放与转换
    val funscriptFiles: List<FunscriptFileInfo> = emptyList(),
    val funscriptPlaying: Boolean = false,
    val funscriptPaused: Boolean = false,
    val funscriptLoop: Boolean = false,
    val funscriptPosition: Double = 0.0,
    val funscriptDuration: Double = 0.0,
    val funscriptMessage: String = "",
)

/** 引擎到界面的回调（全部在主线程）。 */
interface EngineListener {
    fun onSnapshot(snapshot: UiSnapshot)
    fun onConfigChanged()
}

package com.restim.mobile.device

import android.os.Handler
import com.restim.mobile.math.Clock
import com.restim.mobile.math.ComplexNumber
import com.restim.mobile.proto.Hdlc
import com.restim.mobile.proto.OutputMode
import com.restim.mobile.proto.ParsedNotification
import com.restim.mobile.proto.ParsedResponse
import com.restim.mobile.proto.ParsedRpcMessage
import com.restim.mobile.proto.ProtoWriter
import com.restim.mobile.proto.buildRequestMessage
import com.restim.mobile.proto.parseRpcMessage
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.random.Random

/** 设备回调接口，全部在 engine 线程上被调用。 */
interface FocStimListener {
    fun onConnected()
    fun onRunning()
    fun onStopped(reason: String?)
    fun onDeviceVolume(volume: Float)
    fun onSignalStats(transformer: Float, voltage: Float)
    fun onSkinResistance(a: ComplexNumber, b: ComplexNumber, c: ComplexNumber, d: ComplexNumber)
    fun onBattery(soc: Float)
    fun onDebug(message: String)
    /** 设备固件版本更新 */
    fun onFirmwareVersion(major: Int, minor: Int, revision: Int, branch: String)
    /** 设备能力更新 */
    fun onCapabilities(threePhase: Boolean, fourPhase: Boolean, battery: Boolean, deviceVolume: Boolean, lsm6dsox: Boolean)
    /** LSM6DSOX IMU 灵敏度（原始值，单位：mg/LSB 和 mdps/LSB） */
    fun onImuSensitivity(accSensitivity: Float, gyrSensitivity: Float)
    /** LSM6DSOX 六轴数据（已按设备返回的灵敏度换算为 m/s² 与 rad/s）。 */
    fun onImuData(
        sampleRate: Double,
        accX: Double, accY: Double, accZ: Double,
        gyrX: Double, gyrY: Double, gyrZ: Double,
    ) {}
    /** AS5311 磁编码器位置，单位米。 */
    fun onAs5311(x: Double) {}
    /** 压力传感器读数，单位帕斯卡。 */
    fun onPressure(pressure: Double) {}
}

/**
 * FOC-Stim 网络设备（原版 device/focstim/proto_device.py + proto_api.py 的合并移植）。
 * 负责：TCP 连接、HDLC 帧收发、RPC 请求/超时/响应匹配、握手流程、60Hz 参数下发、通知分发。
 * 所有状态机方法都在 engine Handler 线程上执行；只有读线程解析并投递消息。
 */
class FocStimDevice(
    private val host: String,
    private val port: Int,
    private val outputMode: Int,
    private val handler: Handler,
    private val paramsProvider: () -> Map<Int, Double>,
    private val listener: FocStimListener,
) {
    private enum class Phase { IDLE, CONNECTING, WAIT_FIRMWARE, WAIT_CAPS, WAIT_IMU, STARTING, RUNNING }

    private class Pending(
        val deadline: Double,
        val onTimeout: () -> Unit,
        val onResult: (ParsedResponse) -> Unit,
    )

    @Volatile
    private var socket: Socket? = null
    @Volatile
    private var phase = Phase.IDLE
    private val hdlc = Hdlc()
    private val pending = HashMap<Int, Pending>()
    private var requestId = Random.nextInt(1, 4096)
    private var oldDict: Map<Int, Double> = emptyMap()
    private var lastClearTime = 0.0
    private var accSensitivity = 0.0
    private var gyrSensitivity = 0.0
    var updatesSent = 0
        private set

    // 设备信息（用于 UI 显示）
    @Volatile
    private var firmwareVersionUi: com.restim.mobile.proto.FirmwareVersion? = null
    @Volatile
    private var capabilitiesUi: com.restim.mobile.proto.Capabilities? = null
    @Volatile
    private var imuSensitivityUi: com.restim.mobile.proto.ImuSensitivity? = null

    companion object {
        const val FOCSTIM_VERSION_MAJOR = 2
        const val FOCSTIM_VERSION_MINIMUM_MINOR = 0
        const val FOCSTIM_VERSION_BRANCH = "main"
        const val TIMEOUT_SETUP_MS = 2000L
        const val TIMEOUT_UPDATE_MS = 4000L
    }

    /** 开始连接（必须在 engine 线程调用）。 */
    fun start() {
        if (phase != Phase.IDLE) return
        phase = Phase.CONNECTING
        Thread({
            var s: Socket? = null
            try {
                s = Socket()
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(host, port), 3000)
                val connectedSocket = s
                handler.post {
                    if (phase == Phase.CONNECTING) {
                        socket = connectedSocket
                        onSocketConnected()
                    } else {
                        // 连接建立前已经被用户停止：关闭刚建立的连接
                        try {
                            connectedSocket.close()
                        } catch (_: Exception) {
                        }
                    }
                }
                val input = s.getInputStream()
                val buf = ByteArray(256)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    val chunk = buf.copyOf(n)
                    val frames = hdlc.parse(chunk)
                    for (frame in frames) {
                        val msg: ParsedRpcMessage? = try {
                            parseRpcMessage(frame)
                        } catch (e: Exception) {
                            null
                        }
                        if (msg == null) {
                            handler.post { listener.onDebug("protobuf decode error") }
                            continue
                        }
                        handler.post { handleRpcMessage(msg) }
                    }
                }
                throw IOException("connection closed")
            } catch (e: Exception) {
                try {
                    s?.close()
                } catch (_: Exception) {
                }
                handler.post { handleIoError(e) }
            }
        }, "focstim-tcp").start()
    }

    /** engine 每 16ms 调用一次：检查请求超时，并在运行状态下发送脏参数。 */
    fun tick(now: Double) {
        if (phase == Phase.IDLE) return
        checkTimeouts(now)
        if (phase == Phase.RUNNING) {
            if (now - lastClearTime >= 1.0) {
                oldDict = emptyMap()
                lastClearTime = now
            }
            transmitDirtyParams(30)
        }
    }

    /** 主动停止（必须在 engine 线程调用）。reason 为 null 表示正常停止。 */
    fun stop(reason: String? = null) {
        if (phase == Phase.IDLE) return
        val s = socket
        // 已连接时先尽力发送 stop signal
        if (s != null && !s.isClosed && phase != Phase.CONNECTING) {
            try {
                val id = nextRequestId()
                val framed = Hdlc.encode(buildRequestMessage(id, 503, ByteArray(0)))
                s.getOutputStream().write(framed)
                s.getOutputStream().flush()
            } catch (_: Exception) {
            }
        }
        pending.clear()
        phase = Phase.IDLE
        socket = null
        try {
            s?.close()
        } catch (_: Exception) {
        }
        listener.onStopped(reason)
    }

    private fun onSocketConnected() {
        if (phase != Phase.CONNECTING) return
        listener.onConnected()
        requestFirmwareVersion()
    }

    private fun fail(reason: String) {
        if (phase == Phase.IDLE) return
        listener.onDebug(reason)
        stop(reason)
    }

    private fun handleIoError(e: Exception) {
        if (phase == Phase.IDLE) return
        val reason = e.message ?: e.javaClass.simpleName
        stop(reason)
    }

    private fun nextRequestId(): Int {
        requestId = (requestId + 1) % 4096
        if (requestId == 0) requestId = 1
        return requestId
    }

    private fun sendRequest(
        field: Int,
        body: ByteArray,
        timeoutMs: Long,
        onResult: (ParsedResponse) -> Unit,
        onTimeout: () -> Unit,
    ): Boolean {
        val s = socket
        if (s == null || s.isClosed) {
            return false
        }
        val id = nextRequestId()
        val rpc = buildRequestMessage(id, field, body)
        val framed = Hdlc.encode(rpc)
        try {
            val out = s.getOutputStream()
            out.write(framed)
            out.flush()
        } catch (e: IOException) {
            handleIoError(e)
            return false
        }
        pending[id] = Pending(Clock.now() + timeoutMs / 1000.0, onTimeout, onResult)
        return true
    }

    private fun checkTimeouts(now: Double) {
        if (pending.isEmpty()) return
        val expired = ArrayList<Int>()
        for ((id, p) in pending) {
            if (p.deadline <= now) expired.add(id)
        }
        for (id in expired) {
            val p = pending.remove(id) ?: continue
            p.onTimeout()
        }
    }

    private fun handleRpcMessage(msg: ParsedRpcMessage) {
        if (phase == Phase.IDLE) return
        msg.response?.let { resp ->
            val p = pending.remove(resp.id)
            if (p != null) p.onResult(resp)
        }
        msg.notification?.let { dispatchNotification(it) }
    }

    private fun dispatchNotification(notif: ParsedNotification) {
        when (notif) {
            is ParsedNotification.Boot -> stop(null)
            is ParsedNotification.DeviceVolume -> listener.onDeviceVolume(notif.volume)
            is ParsedNotification.SignalStats -> listener.onSignalStats(
                notif.transformerUtilization, notif.voltageUtilization
            )
            is ParsedNotification.SkinResistance -> {
                val a = ComplexNumber(notif.resistanceA.toDouble(), notif.reluctanceA.toDouble())
                val b = ComplexNumber(notif.resistanceB.toDouble(), notif.reluctanceB.toDouble())
                val c = ComplexNumber(notif.resistanceC.toDouble(), notif.reluctanceC.toDouble())
                val d = ComplexNumber(notif.resistanceD.toDouble(), notif.reluctanceD.toDouble())
                listener.onSkinResistance(a, b, c, d)
            }
            is ParsedNotification.Battery -> listener.onBattery(notif.batterySoc)
            is ParsedNotification.Lsm6dsox -> {
                if (accSensitivity != 0.0 && gyrSensitivity != 0.0) {
                    listener.onImuData(
                        104.0,
                        notif.accX * accSensitivity,
                        notif.accY * accSensitivity,
                        notif.accZ * accSensitivity,
                        notif.gyrX * gyrSensitivity,
                        notif.gyrY * gyrSensitivity,
                        notif.gyrZ * gyrSensitivity,
                    )
                }
            }
            is ParsedNotification.Pressure -> listener.onPressure(notif.pressure.toDouble())
            is ParsedNotification.DebugAs5311 -> {
                // 12 位磁极计数（4096 对应 2000 µm）换算为米
                val meters = notif.tracked * (2000.0 / 4096.0) * 1e-6
                listener.onAs5311(meters)
            }
            is ParsedNotification.DebugString -> listener.onDebug(notif.message)
            else -> {}
        }
    }

    // ---------------- 握手流程（与 proto_device.py 一致） ----------------

    private fun requestFirmwareVersion() {
        phase = Phase.WAIT_FIRMWARE
        sendRequest(
            field = 500,
            body = ByteArray(0),
            timeoutMs = TIMEOUT_SETUP_MS,
            onResult = { resp ->
                val fw = resp.firmware?.stm32
                if (fw == null) {
                    fail("firmware version missing")
                } else if (fw.branch != FOCSTIM_VERSION_BRANCH) {
                    fail("incompatible FOC-Stim firmware branch. Got '${fw.branch}' expected '$FOCSTIM_VERSION_BRANCH'")
                } else if (fw.major == FOCSTIM_VERSION_MAJOR && fw.minor >= FOCSTIM_VERSION_MINIMUM_MINOR) {
                    updateFirmwareVersion(fw.major, fw.minor, fw.revision, fw.branch)
                    getCapabilities()
                } else {
                    fail(
                        "incompatible FOC-Stim version. Found ${fw.major}.${fw.minor}.${fw.revision}. " +
                            "Needs >= '$FOCSTIM_VERSION_MAJOR.$FOCSTIM_VERSION_MINIMUM_MINOR.0'."
                    )
                }
            },
            onTimeout = { fail("timeout requesting firmware version") },
        )
    }

    private fun getCapabilities() {
        phase = Phase.WAIT_CAPS
        sendRequest(
            field = 501,
            body = ByteArray(0),
            timeoutMs = TIMEOUT_SETUP_MS,
            onResult = { resp ->
                val caps = resp.capabilities
                if (caps == null) {
                    fail("capabilities response missing")
                } else {
                    updateCapabilities(caps.threephase, caps.fourphase, caps.battery, caps.deviceVolume, caps.lsm6dsox)
                    if (caps.lsm6dsox) {
                        startLsm6dsox()
                    } else {
                        startSignalGeneration()
                    }
                }
            },
            onTimeout = { fail("timeout requesting capabilities") },
        )
    }

    private fun startLsm6dsox() {
        phase = Phase.WAIT_IMU
        val body = ProtoWriter()
            .float(1, 104f) // LSM6DSOX_SAMPLERATE_HZ
            .float(2, 4f)   // LSM6DSOX_ACC_FULLSCALE
            .float(3, 500f) // LSM6DSOX_GYR_FULLSCALE
            .toByteArray()
        sendRequest(
            field = 600,
            body = body,
            timeoutMs = TIMEOUT_SETUP_MS,
            onResult = { resp ->
                // 与 proto_device.py 一致：mg/LSB -> m/s²，mdps/LSB -> rad/s
                resp.imuStart?.let { s ->
                    updateImuSensitivity(s.accSensitivity, s.gyrSensitivity)
                    accSensitivity = s.accSensitivity * 0.001 * 9.80
                    gyrSensitivity = s.gyrSensitivity * (1.0 / 360.0 / 1000.0) * (2.0 * Math.PI)
                }
                startSignalGeneration()
            },
            onTimeout = { fail("timeout starting IMU datastream") },
        )
    }

    private fun startSignalGeneration() {
        phase = Phase.STARTING
        // 发送初始参数（interval=0），与原版 transmit_dirty_params(0) 一致
        transmitDirtyParams(0)
        if (phase == Phase.IDLE) return
        val body = ProtoWriter().varint(1, outputMode.toLong()).toByteArray()
        sendRequest(
            field = 502,
            body = body,
            timeoutMs = TIMEOUT_SETUP_MS,
            onResult = { resp ->
                if (resp.hasError) {
                    fail("device error code ${resp.errorCode}")
                } else {
                    phase = Phase.RUNNING
                    lastClearTime = Clock.now()
                    listener.onRunning()
                }
            },
            onTimeout = { fail("timeout starting signal") },
        )
    }

    /** 更新固件版本信息 */
    private fun updateFirmwareVersion(major: Int, minor: Int, revision: Int, branch: String) {
        firmwareVersionUi = com.restim.mobile.proto.FirmwareVersion(major, minor, revision, branch)
        handler.post { listener.onFirmwareVersion(major, minor, revision, branch) }
    }

    /** 更新设备能力信息 */
    private fun updateCapabilities(threePhase: Boolean, fourPhase: Boolean, battery: Boolean, deviceVolume: Boolean, lsm6dsox: Boolean) {
        capabilitiesUi = com.restim.mobile.proto.Capabilities(
            threephase = threePhase,
            fourphase = fourPhase,
            battery = battery,
            deviceVolume = deviceVolume,
            maximumWaveformAmplitudeAmps = 0.2f, // 默认值
            lsm6dsox = lsm6dsox,
        )
        handler.post { listener.onCapabilities(threePhase, fourPhase, battery, deviceVolume, lsm6dsox) }
    }

    /** 更新 IMU 灵敏度（原始值） */
    private fun updateImuSensitivity(acc: Float, gyr: Float) {
        imuSensitivityUi = com.restim.mobile.proto.ImuSensitivity(accSensitivity = acc, gyrSensitivity = gyr)
        handler.post { listener.onImuSensitivity(acc, gyr) }
    }

    private fun transmitDirtyParams(interval: Int) {
        if (phase == Phase.IDLE) return
        if (pending.size > 20) return
        val newDict = paramsProvider()
        var completed = false
        for ((axis, value) in newDict) {
            if (phase == Phase.IDLE) break
            val old = oldDict[axis]
            if (old == null || value != old) {
                val body = ProtoWriter()
                    .varint(1, axis.toLong())
                    .float(3, value.toFloat())
                    .varint(4, interval.toLong())
                    .toByteArray()
                sendRequest(
                    field = 5,
                    body = body,
                    timeoutMs = TIMEOUT_UPDATE_MS,
                    onResult = { completed = true },
                    onTimeout = { fail("FOC-Stim request timed out") },
                )
                updatesSent++
            }
        }
        oldDict = newDict
    }
}

package com.restim.mobile.device

import android.os.Handler
import android.util.Log
import com.restim.mobile.math.Clock
import com.restim.mobile.math.ComplexNumber
import com.restim.mobile.proto.Hdlc
import com.restim.mobile.proto.OutputMode
import com.restim.mobile.proto.ParsedNotification
import com.restim.mobile.proto.ParsedResponse
import com.restim.mobile.proto.ParsedRpcMessage
import com.restim.mobile.proto.ProtoWriter
import com.restim.mobile.proto.RpcField
import com.restim.mobile.proto.buildRequestMessage
import com.restim.mobile.proto.parseRpcMessage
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

/** 会话类型：CONTROL 仅握手并保持连接（用于蓝牙下发 WiFi 配置），STIMULATION 执行完整启动与参数下发。 */
enum class DeviceSessionMode {
    CONTROL,
    STIMULATION,
}

/**
 * FOC-Stim 设备会话（原版 device/focstim/proto_device.py + proto_api.py 的合并移植）。
 * 负责：HDLC 帧收发、RPC 请求/超时/响应匹配、握手流程、30Hz 参数下发、通知分发。
 * 字节传输由 [DeviceTransport] 提供（TCP 或 BLE）。
 * 所有状态机方法都在 engine Handler 线程上执行。
 */
class FocStimDevice(
    private val transportFactory: () -> DeviceTransport,
    private val outputMode: Int,
    private val sessionMode: DeviceSessionMode,
    private val handler: Handler,
    private val paramsProvider: () -> Map<Int, Double>,
    private val listener: FocStimListener,
    /** 设备无响应后的重试/重连时间窗口（秒）；0 表示不重试，超时后立即停止。 */
    private val timeoutSecondsProvider: () -> Double = { 0.0 },
) {
    private enum class Phase { IDLE, CONNECTING, WAIT_FIRMWARE, WAIT_CAPS, WAIT_IMU, STARTING, RUNNING, CONTROL_READY }

    private class Pending(
        val deadline: Double,
        val onTimeout: () -> Unit,
        val onResult: (ParsedResponse) -> Unit,
    )

    private var hdlc = Hdlc()
    @Volatile
    private var phase = Phase.IDLE
    private var connected = false
    private var transport: DeviceTransport? = null
    private val pending = HashMap<Int, Pending>()
    private var requestId = Random.nextInt(1, 4096)
    private var oldDict: Map<Int, Double> = emptyMap()
    private var lastClearTime = 0.0
    private var accSensitivity = 0.0
    private var gyrSensitivity = 0.0

    /** 是否处于超时后的重试/重连阶段。 */
    private var reconnecting = false
    private var reconnectDeadline = 0.0
    private var reconnectScheduled = false
    private var lastRxTime = 0.0
    private var lastFailureReason: String? = null
    /** 会话代号：用于忽略 stop/start 之后仍被触发的旧重连回调。 */
    private var sessionToken = 0
    /** 启动请求收到 ERROR_ALREADY_PLAYING 后的重试次数。 */
    private var alreadyPlayingRetries = 0

    var updatesSent = 0
        private set

    companion object {
        private const val TAG = "FocStimDevice"
        const val FOCSTIM_VERSION_MAJOR = 2
        const val FOCSTIM_VERSION_MINIMUM_MINOR = 0
        const val FOCSTIM_VERSION_BRANCH = "main"
        const val TIMEOUT_SETUP_MS = 2000L
        const val TIMEOUT_UPDATE_MS = 4000L
        const val RECONNECT_RETRY_DELAY_MS = 500L
        /** FOC-Stim 固件错误码：设备已经在输出，拒绝重复启动。 */
        const val ERROR_ALREADY_PLAYING = 4
        private const val MAX_ALREADY_PLAYING_RETRIES = 2
        /** 停止信号请求字段号（RequestSignalStop）。 */
        private const val FIELD_SIGNAL_STOP = 503
        private const val FIELD_SIGNAL_START = 502
    }

    private val transportListener = object : DeviceTransport.Listener {
        override fun onConnected() {
            Log.i(TAG, "transport connected (phase=$phase)")
            if (phase == Phase.CONNECTING) onTransportConnected()
        }

        override fun onBytes(data: ByteArray) {
            if (phase == Phase.IDLE) return
            lastRxTime = Clock.now()
            val frames = hdlc.parse(data)
            for (frame in frames) {
                val msg: ParsedRpcMessage? = try {
                    parseRpcMessage(frame)
                } catch (_: Exception) {
                    null
                }
                if (msg == null) {
                    Log.w(TAG, "protobuf decode error")
                    listener.onDebug("protobuf decode error")
                    continue
                }
                handleRpcMessage(msg)
            }
        }

        override fun onClosed(reason: String?) {
            if (phase == Phase.IDLE) return
            Log.w(TAG, "transport closed: ${reason ?: "connection closed"} (phase=$phase)")
            handleTransientFailure(reason ?: "connection closed")
        }
    }

    /** 开始连接（必须在 engine 线程调用）。 */
    fun start() {
        if (phase != Phase.IDLE) return
        Log.i(TAG, "start session mode=$sessionMode outputMode=$outputMode")
        sessionToken++
        phase = Phase.CONNECTING
        reconnecting = false
        reconnectDeadline = 0.0
        reconnectScheduled = false
        lastFailureReason = null
        alreadyPlayingRetries = 0
        oldDict = emptyMap()
        lastRxTime = Clock.now()
        startAttempt()
    }

    private fun startAttempt() {
        if (phase == Phase.IDLE) return
        Log.i(TAG, "connection attempt (reconnecting=$reconnecting)")
        val t = transportFactory()
        transport = t
        t.listener = transportListener
        t.start()
    }

    private fun reconnectWindowSeconds(): Double {
        if (sessionMode != DeviceSessionMode.STIMULATION) return 0.0
        return timeoutSecondsProvider().coerceAtLeast(0.0)
    }

    /**
     * 处理瞬时故障（请求超时、连接断开、发送失败）：
     * 在超时时间窗口内关闭当前连接并重新连接/重新握手；窗口用尽后调用 fail() 彻底停止输出。
     */
    private fun handleTransientFailure(reason: String) {
        if (phase == Phase.IDLE) return
        val now = Clock.now()
        val timeout = reconnectWindowSeconds()
        Log.w(TAG, "transient failure: $reason (phase=$phase reconnecting=$reconnecting)")
        if (timeout <= 0.0) {
            fail(reason)
            return
        }
        lastFailureReason = reason
        if (!reconnecting) {
            reconnecting = true
            // 从检测到故障的时刻开始计时，在该时间窗口内持续重试/重连
            reconnectDeadline = now + timeout
            Log.i(TAG, "reconnect window started: ${timeout}s")
        }
        if (now >= reconnectDeadline) {
            fail(lastFailureReason ?: reason)
            return
        }
        // 释放当前连接，等待下一次重连尝试
        pending.clear()
        connected = false
        phase = Phase.CONNECTING
        transport?.let { t ->
            t.listener = null
            t.stop()
        }
        transport = null
        oldDict = emptyMap()
        hdlc = Hdlc()
        if (!reconnectScheduled) {
            reconnectScheduled = true
            val token = sessionToken
            handler.postDelayed({
                if (token != sessionToken) return@postDelayed
                reconnectScheduled = false
                if (phase == Phase.IDLE) return@postDelayed
                if (reconnecting && Clock.now() >= reconnectDeadline) {
                    fail(lastFailureReason ?: "FOC-Stim request timed out")
                    return@postDelayed
                }
                startAttempt()
            }, RECONNECT_RETRY_DELAY_MS)
        }
    }

    /** engine 每 16ms 调用一次：检查请求超时，并在运行状态下发送脏参数。 */
    fun tick(now: Double) {
        if (phase == Phase.IDLE) return
        if (reconnecting && now >= reconnectDeadline) {
            fail(lastFailureReason ?: "FOC-Stim request timed out")
            return
        }
        checkTimeouts(now)
        if (phase == Phase.IDLE) return
        if (phase == Phase.RUNNING && !reconnecting) {
            val timeout = reconnectWindowSeconds()
            if (timeout > 0.0 && now - lastRxTime > timeout) {
                handleTransientFailure("FOC-Stim request timed out")
                return
            }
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
        Log.i(TAG, "stopping session: ${reason ?: "normal"} (phase=$phase connected=$connected)")
        sessionToken++
        val t = transport
        val sendStopSignal = connected &&
            sessionMode == DeviceSessionMode.STIMULATION &&
            phase != Phase.CONNECTING &&
            phase != Phase.CONTROL_READY
        if (sendStopSignal) {
            sendStopRequestRaw()
        }
        pending.clear()
        phase = Phase.IDLE
        connected = false
        reconnecting = false
        reconnectScheduled = false
        reconnectDeadline = 0.0
        transport = null
        t?.let {
            it.listener = null
            it.stop()
        }
        listener.onStopped(reason)
    }

    private fun onTransportConnected() {
        if (phase != Phase.CONNECTING) return
        Log.i(TAG, "handshake started")
        connected = true
        lastRxTime = Clock.now()
        listener.onConnected()
        requestFirmwareVersion()
    }

    private fun fail(reason: String) {
        if (phase == Phase.IDLE) return
        Log.e(TAG, "FOC-Stim failure: $reason")
        listener.onDebug(reason)
        stop(reason)
    }

    /** 发送停止信号请求（不等待响应，用于启动前清理设备残留运行状态或主动停止）。 */
    private fun sendStopRequestRaw(): Boolean {
        val t = transport ?: return false
        return try {
            val id = nextRequestId()
            val framed = Hdlc.encode(buildRequestMessage(id, FIELD_SIGNAL_STOP, ByteArray(0)))
            val ok = t.send(framed)
            Log.d(TAG, "request stop signal id=$id sent=$ok")
            ok
        } catch (e: Exception) {
            Log.w(TAG, "request stop signal failed: ${e.message}")
            false
        }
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
        if (phase == Phase.IDLE) return false
        val t = transport ?: return false
        val id = nextRequestId()
        val rpc = buildRequestMessage(id, field, body)
        val framed = Hdlc.encode(rpc)
        if (!t.send(framed)) return false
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
            if (phase == Phase.IDLE) break
            // 前一个超时回调可能已经触发重连并清空了 pending，跳过失效请求
            if (!pending.containsKey(id)) continue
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
            is ParsedNotification.DebugString -> {
                Log.d(TAG, "device debug: ${notif.message}")
                listener.onDebug(notif.message)
            }
            else -> {}
        }
    }

    // ---------------- WiFi RPC（507 下发 / 508 读取 IP） ----------------

    /** 下发 WiFi 名称与密码（RPC 507）。回调在 engine 线程执行。 */
    fun requestWifiSet(ssid: String, password: String, callback: (Boolean, String?) -> Unit) {
        val body = ProtoWriter()
            .string(1, ssid)
            .string(2, password)
            .toByteArray()
        val sent = sendRequest(
            field = RpcField.REQUEST_WIFI_PARAMETERS_SET,
            body = body,
            timeoutMs = TIMEOUT_UPDATE_MS,
            onResult = { resp ->
                if (resp.hasError) callback(false, "error code ${resp.errorCode}")
                else callback(true, null)
            },
            onTimeout = { callback(false, "timeout") },
        )
        if (!sent) callback(false, "not connected")
    }

    /** 读取设备 WiFi IP（RPC 508）。ip 为 0 表示设备尚未获取到地址。 */
    fun requestWifiIp(callback: (Int?, String?) -> Unit) {
        val sent = sendRequest(
            field = RpcField.REQUEST_WIFI_IP_GET,
            body = ByteArray(0),
            timeoutMs = TIMEOUT_UPDATE_MS,
            onResult = { resp ->
                if (resp.hasError) callback(null, "error code ${resp.errorCode}")
                else callback(resp.wifiIp ?: 0, null)
            },
            onTimeout = { callback(null, "timeout") },
        )
        if (!sent) callback(null, "not connected")
    }

    // ---------------- 握手流程（与 proto_device.py 一致） ----------------

    private fun requestFirmwareVersion() {
        phase = Phase.WAIT_FIRMWARE
        val sent = sendRequest(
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
            onTimeout = { handleTransientFailure("timeout requesting firmware version") },
        )
        if (!sent) handleTransientFailure("send failed")
    }

    private fun getCapabilities() {
        phase = Phase.WAIT_CAPS
        val sent = sendRequest(
            field = 501,
            body = ByteArray(0),
            timeoutMs = TIMEOUT_SETUP_MS,
            onResult = { resp ->
                val caps = resp.capabilities
                if (caps == null) {
                    fail("capabilities response missing")
                } else {
                    updateCapabilities(caps.threephase, caps.fourphase, caps.battery, caps.deviceVolume, caps.lsm6dsox)
                    if (sessionMode == DeviceSessionMode.CONTROL) {
                        phase = Phase.CONTROL_READY
                    } else if (caps.lsm6dsox) {
                        startLsm6dsox()
                    } else {
                        startSignalGeneration()
                    }
                }
            },
            onTimeout = { handleTransientFailure("timeout requesting capabilities") },
        )
        if (!sent) handleTransientFailure("send failed")
    }

    private fun startLsm6dsox() {
        phase = Phase.WAIT_IMU
        val body = ProtoWriter()
            .float(1, 104f) // LSM6DSOX_SAMPLERATE_HZ
            .float(2, 4f)   // LSM6DSOX_ACC_FULLSCALE
            .float(3, 500f) // LSM6DSOX_GYR_FULLSCALE
            .toByteArray()
        val sent = sendRequest(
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
            onTimeout = { handleTransientFailure("timeout starting IMU datastream") },
        )
        if (!sent) handleTransientFailure("send failed")
    }

    private fun startSignalGeneration() {
        phase = Phase.STARTING
        alreadyPlayingRetries = 0
        // 设备可能因上次连接异常/后台中断仍在输出，先发送停止请求清理状态，
        // 否则固件会以 ERROR_ALREADY_PLAYING(4) 拒绝启动请求。
        sendStopRequestRaw()
        // 发送初始参数（interval=0），与原版 transmit_dirty_params(0) 一致
        transmitDirtyParams(0)
        if (phase != Phase.STARTING) return
        sendSignalStartRequest()
    }

    private fun sendSignalStartRequest() {
        if (phase != Phase.STARTING) return
        val body = ProtoWriter().varint(1, outputMode.toLong()).toByteArray()
        val sent = sendRequest(
            field = FIELD_SIGNAL_START,
            body = body,
            timeoutMs = TIMEOUT_SETUP_MS,
            onResult = { resp ->
                if (phase == Phase.STARTING) {
                    if (resp.hasError) {
                        val errorName = if (resp.errorCode == ERROR_ALREADY_PLAYING) {
                            " (ERROR_ALREADY_PLAYING)"
                        } else {
                            ""
                        }
                        Log.w(TAG, "signal start rejected: error code ${resp.errorCode}$errorName")
                        if (resp.errorCode == ERROR_ALREADY_PLAYING &&
                            alreadyPlayingRetries < MAX_ALREADY_PLAYING_RETRIES
                        ) {
                            alreadyPlayingRetries++
                            Log.w(TAG, "device already playing, sending stop and retrying start ($alreadyPlayingRetries)")
                            sendStopRequestRaw()
                            val token = sessionToken
                            handler.postDelayed({
                                if (token == sessionToken && phase == Phase.STARTING) {
                                    sendSignalStartRequest()
                                }
                            }, 200L)
                        } else {
                            fail("device error code ${resp.errorCode}")
                        }
                    } else {
                        phase = Phase.RUNNING
                        reconnecting = false
                        reconnectDeadline = 0.0
                        lastFailureReason = null
                        lastRxTime = Clock.now()
                        lastClearTime = Clock.now()
                        Log.i(TAG, "signal generation started")
                        listener.onRunning()
                    }
                }
            },
            onTimeout = { handleTransientFailure("timeout starting signal") },
        )
        if (!sent) handleTransientFailure("send failed")
    }

    /** 更新固件版本信息 */
    private fun updateFirmwareVersion(major: Int, minor: Int, revision: Int, branch: String) {
        handler.post { listener.onFirmwareVersion(major, minor, revision, branch) }
    }

    /** 更新设备能力信息 */
    private fun updateCapabilities(
        threePhase: Boolean,
        fourPhase: Boolean,
        battery: Boolean,
        deviceVolume: Boolean,
        lsm6dsox: Boolean,
    ) {
        handler.post { listener.onCapabilities(threePhase, fourPhase, battery, deviceVolume, lsm6dsox) }
    }

    /** 更新 IMU 灵敏度（原始值） */
    private fun updateImuSensitivity(acc: Float, gyr: Float) {
        handler.post { listener.onImuSensitivity(acc, gyr) }
    }

    private fun transmitDirtyParams(interval: Int) {
        if (phase == Phase.IDLE) return
        if (pending.size > 20) return
        val sendPhase = phase
        val newDict = paramsProvider()
        for ((axis, value) in newDict) {
            if (phase == Phase.IDLE) return
            if (phase != sendPhase) return
            val old = oldDict[axis]
            if (old == null || value != old) {
                val body = ProtoWriter()
                    .varint(1, axis.toLong())
                    .float(3, value.toFloat())
                    .varint(4, interval.toLong())
                    .toByteArray()
                val sent = sendRequest(
                    field = 5,
                    body = body,
                    timeoutMs = TIMEOUT_UPDATE_MS,
                    onResult = { },
                    onTimeout = { handleTransientFailure("FOC-Stim request timed out") },
                )
                if (!sent) {
                    handleTransientFailure("send failed")
                    return
                }
                updatesSent++
            }
        }
        oldDict = newDict
    }
}

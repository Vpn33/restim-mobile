package com.restim.mobile.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.util.Log
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * FOC-Stim 蓝牙（BLE）链路，移植自 foc_as 的 BleLink。
 *
 * 设备侧为 ESP32 NimBLE 透传桥：
 * - 服务 FFF0
 * - FFF1 通知（设备 → 手机，STM32 串口字节流 / HDLC 帧）
 * - FFF2 写入（手机 → 设备，全部 HDLC 帧，按 MTU 自动分片串行发送）
 * - FFF3 只读（ESP32 写入的 WiFi 状态文本）
 *
 * 所有状态与 GATT 操作都在构造时传入的 Handler 线程执行。
 */
@SuppressLint("MissingPermission")
class BleFocStimLink(
    private val context: Context,
    private val handler: Handler,
    private val listener: Listener,
) {
    interface Listener {
        fun onStateChanged(state: Int)
        fun onScanStateChanged(scanning: Boolean)
        /** GATT 服务发现与通知订阅完成。 */
        fun onConnected()
        /** GATT 连接断开/失败。 */
        fun onDisconnected(reason: String?)
        /** 读到 FFF3 设备 WiFi 状态文本。 */
        fun onWifiStatus(text: String)
    }

    companion object {
        private const val TAG = "BleFocStimLink"
        const val TARGET_DEVICE_NAME = "FOC-Stim"

        val SERVICE_UUID: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        val CHAR_NOTIFY_UUID: UUID = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        val CHAR_WRITE_UUID: UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
        val STATUS_UUID: UUID = UUID.fromString("0000fff3-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        const val STATE_DISCONNECTED = 0
        const val STATE_CONNECTING = 1
        const val STATE_CONNECTED = 2
        const val STATE_ERROR = 3
        const val STATE_BLUETOOTH_OFF = 4

        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val CONNECT_RETRY_DELAY_MS = 600L
        private const val MAX_CONNECT_RETRIES = 2
        private const val SETUP_TIMEOUT_MS = 3_000L
        private const val WRITE_TIMEOUT_MS = 1_000L
        private const val WRITE_RETRY_LIMIT = 20
        private const val MTU_TARGET = 247
    }

    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private var state = STATE_DISCONNECTED
    private val found = LinkedHashMap<String, BleDeviceEntry>()

    var isScanning = false
        private set
    private var scanCallback: ScanCallback? = null

    private var gatt: BluetoothGatt? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var statusChar: BluetoothGattCharacteristic? = null
    private var mtu = 23

    private var targetAddress: String? = null
    private var connectRetries = 0
    private var manualDisconnect = false
    private var connectTimeout: Runnable? = null
    private var setupTimeout: Runnable? = null
    private var writeTimeout: Runnable? = null
    private var waitingForMtu = false

    /** 当前会话（BleTransportAdapter）的字节接收器。 */
    var byteSink: ((ByteArray) -> Unit)? = null

    val isConnected: Boolean get() = state == STATE_CONNECTED

    /** 扫描到的设备（按地址去重，rssi 取最大值）。 */
    fun devices(): List<BleDeviceEntry> = found.values.toList()

    val currentTargetAddress: String? get() = targetAddress

    // ---------------- 扫描 ----------------

    fun startScan() {
        if (isScanning) return
        val ad = adapter
        val enabled = try {
            ad?.isEnabled == true
        } catch (_: Exception) {
            false
        }
        if (ad == null || !enabled) {
            setState(STATE_BLUETOOTH_OFF)
            return
        }
        val scanner = try {
            ad.bluetoothLeScanner
        } catch (_: Exception) {
            null
        }
        if (scanner == null) {
            setState(STATE_BLUETOOTH_OFF)
            return
        }
        found.clear()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handler.post { handleScanResult(result) }
            }

            override fun onScanFailed(errorCode: Int) {
                handler.post {
                    if (!isScanning) return@post
                    cancelScanInternal()
                    isScanning = false
                    listener.onScanStateChanged(false)
                }
            }
        }
        scanCallback = cb
        isScanning = true
        listener.onScanStateChanged(true)
        try {
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            scanner.startScan(null, settings, cb)
        } catch (_: Exception) {
            scanCallback = null
            isScanning = false
            listener.onScanStateChanged(false)
        }
    }

    fun stopScan() {
        cancelScanInternal()
        if (isScanning) {
            isScanning = false
            listener.onScanStateChanged(false)
        }
    }

    private fun cancelScanInternal() {
        val cb = scanCallback ?: return
        scanCallback = null
        try {
            adapter?.bluetoothLeScanner?.stopScan(cb)
        } catch (_: Exception) {
        }
    }

    private fun handleScanResult(result: ScanResult) {
        if (!isScanning) return
        val device = result.device ?: return
        val address = try {
            device.address
        } catch (_: Exception) {
            null
        } ?: return
        val record = result.scanRecord
        var name = record?.deviceName ?: ""
        val advertisesService = serviceAdvertised(record)
        if (name.isEmpty()) {
            name = try {
                device.name ?: ""
            } catch (_: Exception) {
                ""
            }
        }
        if (!isTargetName(name) && !advertisesService) return
        val rssi = result.rssi
        val existing = found[address]
        if (existing == null) {
            found[address] = BleDeviceEntry(
                address = address,
                name = name.ifEmpty { address },
                rssi = rssi,
                focStim = advertisesService,
            )
        } else {
            val updatedName = if (existing.name == existing.address && name.isNotEmpty()) name else existing.name
            found[address] = existing.copy(
                name = updatedName,
                rssi = max(existing.rssi, rssi),
                focStim = existing.focStim || advertisesService,
            )
        }
    }

    private fun serviceAdvertised(record: ScanRecord?): Boolean {
        val uuids = record?.serviceUuids ?: return false
        return uuids.any { it.uuid == SERVICE_UUID }
    }

    private fun isTargetName(name: String): Boolean {
        if (name.isEmpty()) return false
        return name == TARGET_DEVICE_NAME || name.startsWith(TARGET_DEVICE_NAME) || name.contains(TARGET_DEVICE_NAME)
    }

    // ---------------- 连接 ----------------

    fun connect(address: String) {
        stopScan()
        if (!manualDisconnect && state == STATE_CONNECTING && targetAddress == address) {
            // 已经在该地址的连接流程中，避免重试时打断正在进行的连接
            return
        }
        manualDisconnect = false
        connectRetries = 0
        targetAddress = address
        connectInternal(address)
    }

    private fun connectInternal(address: String) {
        closeGattInternal()
        val ad = adapter
        val enabled = try {
            ad?.isEnabled == true
        } catch (_: Exception) {
            false
        }
        if (ad == null || !enabled) {
            setState(STATE_BLUETOOTH_OFF)
            listener.onDisconnected("bluetooth off")
            return
        }
        setState(STATE_CONNECTING)
        try {
            val device = ad.getRemoteDevice(address)
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) {
                handleConnectFailure("connect failed")
                return
            }
            scheduleConnectTimeout()
        } catch (e: Exception) {
            handleConnectFailure(e.message ?: "connect failed")
        }
    }

    fun disconnect() {
        manualDisconnect = true
        stopScan()
        cancelConnectTimeout()
        closeGattInternal()
        val was = state
        setState(STATE_DISCONNECTED)
        if (was != STATE_DISCONNECTED) {
            listener.onDisconnected(null)
        }
    }

    private fun scheduleConnectTimeout() {
        cancelConnectTimeout()
        val r = Runnable {
            if (state == STATE_CONNECTING) {
                handleConnectFailure("connect timeout")
            }
        }
        connectTimeout = r
        handler.postDelayed(r, CONNECT_TIMEOUT_MS)
    }

    private fun cancelConnectTimeout() {
        connectTimeout?.let { handler.removeCallbacks(it) }
        connectTimeout = null
    }

    private fun handleConnectFailure(reason: String?) {
        Log.w(TAG, "connect failure: ${reason ?: "unknown"} retries=$connectRetries")
        cancelConnectTimeout()
        closeGattInternal()
        val address = targetAddress
        if (!manualDisconnect && address != null && connectRetries < MAX_CONNECT_RETRIES) {
            connectRetries++
            setState(STATE_CONNECTING)
            handler.postDelayed({
                if (!manualDisconnect && targetAddress == address && state == STATE_CONNECTING) {
                    connectInternal(address)
                }
            }, CONNECT_RETRY_DELAY_MS)
            return
        }
        setState(STATE_ERROR)
        listener.onDisconnected(reason ?: "connect failed")
    }

    private fun closeGattInternal() {
        cancelConnectTimeout()
        cancelSetupTimeout()
        cancelWriteTimeout()
        waitingForMtu = false
        writing = false
        writeFailCount = 0
        currentFrame = null
        frameOffset = 0
        pendingChunkLength = 0
        writeQueue.clear()
        notifyChar = null
        writeChar = null
        statusChar = null
        val g = gatt
        gatt = null
        if (g != null) {
            try {
                g.disconnect()
            } catch (_: Exception) {
            }
            try {
                g.close()
            } catch (_: Exception) {
            }
        }
    }

    // ---------------- GATT 回调 ----------------

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (g != gatt) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    cancelConnectTimeout()
                    connectRetries = 0
                    // 部分机型连接后立即 discoverServices 会返回 GATT_ERROR，延迟 100ms 更稳
                    handler.postDelayed({
                        if (g == gatt && state == STATE_CONNECTING) {
                            try {
                                g.discoverServices()
                            } catch (e: Exception) {
                                handleConnectFailure(e.message ?: "service discovery failed")
                            }
                        }
                    }, 100)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (manualDisconnect) {
                        closeGattInternal()
                        setState(STATE_DISCONNECTED)
                        listener.onDisconnected(null)
                    } else if (state == STATE_CONNECTED) {
                        Log.w(TAG, "GATT disconnected unexpectedly (status $status)")
                        closeGattInternal()
                        setState(STATE_DISCONNECTED)
                        listener.onDisconnected("disconnected (status $status)")
                    } else {
                        handleConnectFailure("connect failed (status $status)")
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post {
                if (g != gatt) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    handleConnectFailure("service discovery failed ($status)")
                    return@post
                }
                setupCharacteristics(g)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            handler.post {
                if (g != gatt) return@post
                if (descriptor.uuid != CCCD_UUID) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    handleConnectFailure("descriptor write failed ($status)")
                    return@post
                }
                if (state == STATE_CONNECTING && !waitingForMtu) {
                    requestMtuThenReady(g)
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            handler.post {
                if (g != gatt) return@post
                if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu
                if (waitingForMtu) {
                    waitingForMtu = false
                    onGattReady(g)
                }
            }
        }

        @Deprecated("Used on API < 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid != CHAR_NOTIFY_UUID) return
            val data = try {
                characteristic.value?.copyOf()
            } catch (_: Exception) {
                null
            } ?: return
            handler.post { if (g == gatt) byteSink?.invoke(data) }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (characteristic.uuid != CHAR_NOTIFY_UUID) return
            val data = value.copyOf()
            handler.post { if (g == gatt) byteSink?.invoke(data) }
        }

        @Deprecated("Used on API < 33")
        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS || characteristic.uuid != STATUS_UUID) return
            val data = try {
                characteristic.value?.copyOf()
            } catch (_: Exception) {
                null
            } ?: return
            val text = String(data, StandardCharsets.UTF_8).trim()
            handler.post { if (g == gatt) listener.onWifiStatus(text) }
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            if (status != BluetoothGatt.GATT_SUCCESS || characteristic.uuid != STATUS_UUID) return
            val text = String(value, StandardCharsets.UTF_8).trim()
            handler.post { if (g == gatt) listener.onWifiStatus(text) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            handler.post {
                if (g != gatt) return@post
                if (!writing) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    writing = false
                    cancelWriteTimeout()
                    handleLinkLost("write failed ($status)")
                    return@post
                }
                val frame = currentFrame
                if (frame != null) {
                    frameOffset += pendingChunkLength
                    if (frameOffset >= frame.size) {
                        currentFrame = null
                        frameOffset = 0
                    }
                }
                writing = false
                writeFailCount = 0
                cancelWriteTimeout()
                pumpWrite()
            }
        }
    }

    // ---------------- 服务与特征初始化 ----------------

    private fun setupCharacteristics(g: BluetoothGatt) {
        val service = g.getService(SERVICE_UUID)
        val notify = service?.getCharacteristic(CHAR_NOTIFY_UUID)
        val write = service?.getCharacteristic(CHAR_WRITE_UUID)
        if (service == null || notify == null || write == null) {
            handleConnectFailure("FOC-Stim UART service not found")
            return
        }
        notifyChar = notify
        writeChar = write
        statusChar = service.getCharacteristic(STATUS_UUID)
        mtu = 23
        waitingForMtu = false
        val enabled = try {
            g.setCharacteristicNotification(notify, true)
        } catch (_: Exception) {
            false
        }
        if (!enabled) {
            handleConnectFailure("enable notification failed")
            return
        }
        val descriptor = notify.getDescriptor(CCCD_UUID)
        if (descriptor == null) {
            requestMtuThenReady(g)
            return
        }
        val ok = writeDescriptorRaw(g, descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        if (!ok) {
            handleConnectFailure("write descriptor failed")
            return
        }
        scheduleSetupTimeout(g)
    }

    private fun writeDescriptorRaw(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, value: ByteArray): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = value
                @Suppress("DEPRECATION")
                g.writeDescriptor(descriptor)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun scheduleSetupTimeout(g: BluetoothGatt) {
        cancelSetupTimeout()
        val r = Runnable {
            if (g != gatt) return@Runnable
            if (waitingForMtu) {
                // MTU 协商无响应：使用默认 MTU 继续
                waitingForMtu = false
                onGattReady(g)
            } else if (state == STATE_CONNECTING) {
                handleConnectFailure("setup timeout")
            }
        }
        setupTimeout = r
        handler.postDelayed(r, SETUP_TIMEOUT_MS)
    }

    private fun cancelSetupTimeout() {
        setupTimeout?.let { handler.removeCallbacks(it) }
        setupTimeout = null
    }

    private fun requestMtuThenReady(g: BluetoothGatt) {
        waitingForMtu = true
        scheduleSetupTimeout(g)
        val requested = try {
            g.requestMtu(MTU_TARGET)
        } catch (_: Exception) {
            false
        }
        if (!requested) {
            waitingForMtu = false
            onGattReady(g)
        }
    }

    private fun onGattReady(g: BluetoothGatt) {
        if (g != gatt || state == STATE_CONNECTED) return
        cancelSetupTimeout()
        waitingForMtu = false
        try {
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        } catch (_: Exception) {
        }
        Log.i(TAG, "GATT ready, mtu=$mtu")
        setState(STATE_CONNECTED)
        listener.onConnected()
    }

    // ---------------- 写入（分片串行） ----------------

    private val writeQueue = ArrayDeque<ByteArray>()
    private var currentFrame: ByteArray? = null
    private var frameOffset = 0
    private var pendingChunkLength = 0
    private var writing = false
    private var writeFailCount = 0

    fun sendFrame(frame: ByteArray): Boolean {
        if (state != STATE_CONNECTED) return false
        if (writeQueue.size >= 64) writeQueue.removeFirstOrNull()
        writeQueue.add(frame)
        pumpWrite()
        return true
    }

    private fun pumpWrite() {
        val g = gatt ?: return
        if (state != STATE_CONNECTED || writing) return
        if (currentFrame == null) {
            currentFrame = writeQueue.removeFirstOrNull() ?: return
            frameOffset = 0
        }
        val frame = currentFrame ?: return
        if (frameOffset >= frame.size) {
            currentFrame = null
            frameOffset = 0
            pumpWrite()
            return
        }
        val chunkSize = max(20, mtu - 3)
        val length = min(chunkSize, frame.size - frameOffset)
        val chunk = frame.copyOfRange(frameOffset, frameOffset + length)
        val ok = writeChunk(g, chunk)
        if (!ok) {
            writeFailCount++
            if (writeFailCount > WRITE_RETRY_LIMIT) {
                handleLinkLost("write failed")
                return
            }
            handler.postDelayed({ pumpWrite() }, 20)
            return
        }
        writeFailCount = 0
        pendingChunkLength = length
        writing = true
        scheduleWriteTimeout()
    }

    private fun writeChunk(g: BluetoothGatt, chunk: ByteArray): Boolean {
        val c = writeChar ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, chunk, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                    BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                c.value = chunk
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun scheduleWriteTimeout() {
        cancelWriteTimeout()
        val r = Runnable {
            if (!writing) return@Runnable
            writing = false
            handleLinkLost("write timeout")
        }
        writeTimeout = r
        handler.postDelayed(r, WRITE_TIMEOUT_MS)
    }

    private fun cancelWriteTimeout() {
        writeTimeout?.let { handler.removeCallbacks(it) }
        writeTimeout = null
    }

    private fun handleLinkLost(reason: String) {
        if (state != STATE_CONNECTED) return
        Log.w(TAG, "link lost: $reason")
        closeGattInternal()
        setState(STATE_DISCONNECTED)
        listener.onDisconnected(reason)
    }

    // ---------------- WiFi 状态读取 ----------------

    fun readWifiStatus() {
        if (state != STATE_CONNECTED) return
        val g = gatt ?: return
        val c = statusChar ?: return
        try {
            @Suppress("DEPRECATION")
            g.readCharacteristic(c)
        } catch (_: Exception) {
        }
    }

    private fun setState(newState: Int) {
        if (state == newState) return
        state = newState
        listener.onStateChanged(newState)
    }
}

package com.restim.mobile.sensor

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
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import com.restim.mobile.math.Clock
import java.util.UUID

/**
 * 灵猫边缘控制传感器（Civet edging sensor）BLE 客户端。
 *
 * 协议（dglab-bluetooth-protocol/civet-edging-sensor）：
 * - 服务 0x180C：写特性 0x150A（指令），通知特性 0x150B（回应/数据）
 * - 服务 0x180A：电量特性 0x1500（1 字节百分比，读/通知）
 * - 指令 0x50：开启气压主动上报（17 字节，第 3 字节 D0 启动 / 00 停止）
 * - 消息 0xD0：每 100ms 上报一次（17 字节），第 10/11 字节（下标 9、10）为
 *   小端 int16 气压值，单位 0.01 kPa
 * - 设备蓝牙名称固定为 47L124000
 *
 * 所有状态迁移与 GATT 操作都在构造时传入的 Handler 线程执行。
 */
@SuppressLint("MissingPermission")
class CivetBleSensor(
    private val context: Context,
    private val handler: Handler,
    private val listener: Listener,
) {
    interface Listener {
        fun onStateChanged(state: Int)
        fun onPressure(pressurePa: Double, dt: Double)
        fun onBattery(percent: Int)
    }

    companion object {
        const val DEVICE_NAME = "47L124000"

        val UUID_SERVICE_CONTROL: UUID = UUID.fromString("0000180c-0000-1000-8000-00805f9b34fb")
        val UUID_CHAR_WRITE: UUID = UUID.fromString("0000150a-0000-1000-8000-00805f9b34fb")
        val UUID_CHAR_NOTIFY: UUID = UUID.fromString("0000150b-0000-1000-8000-00805f9b34fb")
        val UUID_SERVICE_BATTERY: UUID = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
        val UUID_CHAR_BATTERY: UUID = UUID.fromString("00001500-0000-1000-8000-00805f9b34fb")
        val UUID_CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        const val STATE_DISABLED = 0
        const val STATE_SCANNING = 1
        const val STATE_CONNECTING = 2
        const val STATE_CONNECTED = 3
        const val STATE_DISCONNECTED = 4
        const val STATE_NOT_FOUND = 5
        const val STATE_BLUETOOTH_OFF = 6
        const val STATE_ERROR = 7

        private const val SCAN_TIMEOUT_MS = 10_000L
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val OP_TIMEOUT_MS = 2_000L
        private const val RETRY_DELAY_MS = 3_000L

        /** 解析 0xD0 气压消息，返回帕斯卡；非气压消息返回 null。 */
        fun parsePressurePa(data: ByteArray): Double? = parseCivetPressurePa(data)
    }

    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private var enabled = false
    private var state = STATE_DISABLED
    private var gatt: BluetoothGatt? = null
    private var scanning = false
    private var scanCallback: ScanCallback? = null
    private var scanTimeout: Runnable? = null
    private var connectTimeout: Runnable? = null
    private var retryRunnable: Runnable? = null
    private var opTimeout: Runnable? = null
    private var lastPressureTime = 0.0

    private val opQueue = ArrayDeque<() -> Unit>()
    private var opRunning = false

    fun start() {
        handler.post {
            if (enabled) return@post
            enabled = true
            connectOrScan()
        }
    }

    fun stop() {
        handler.post { stopInternal() }
    }

    // ---------------- 扫描与连接 ----------------

    private fun connectOrScan() {
        if (!enabled) return
        if (state == STATE_CONNECTED || state == STATE_CONNECTING || scanning) return
        val ad = adapter
        if (ad == null || !ad.isEnabled) {
            setState(STATE_BLUETOOTH_OFF)
            scheduleRetry()
            return
        }
        try {
            val scanner = ad.bluetoothLeScanner
            if (scanner == null) {
                setState(STATE_BLUETOOTH_OFF)
                scheduleRetry()
                return
            }
            val cb = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    val device = result.device ?: return
                    val name = try {
                        result.scanRecord?.deviceName ?: device.name
                    } catch (_: Exception) {
                        null
                    }
                    if (name == DEVICE_NAME) {
                        handler.post { if (enabled && scanning) onDeviceFound(device) }
                    }
                }

                override fun onScanFailed(errorCode: Int) {
                    handler.post {
                        if (!enabled) return@post
                        cancelScanInternal()
                        setState(STATE_ERROR)
                        scheduleRetry()
                    }
                }
            }
            scanCallback = cb
            scanning = true
            setState(STATE_SCANNING)
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            scanner.startScan(null, settings, cb)
            val timeout = Runnable {
                if (enabled && scanning) {
                    cancelScanInternal()
                    setState(STATE_NOT_FOUND)
                    scheduleRetry()
                }
            }
            scanTimeout = timeout
            handler.postDelayed(timeout, SCAN_TIMEOUT_MS)
        } catch (_: SecurityException) {
            setState(STATE_ERROR)
            scheduleRetry()
        } catch (_: Exception) {
            setState(STATE_ERROR)
            scheduleRetry()
        }
    }

    private fun cancelScanInternal() {
        scanning = false
        scanTimeout?.let { handler.removeCallbacks(it) }
        scanTimeout = null
        val cb = scanCallback
        scanCallback = null
        if (cb != null) {
            try {
                adapter?.bluetoothLeScanner?.stopScan(cb)
            } catch (_: Exception) {
            }
        }
    }

    private fun onDeviceFound(device: BluetoothDevice) {
        cancelScanInternal()
        setState(STATE_CONNECTING)
        try {
            gatt?.let { closeGattInternal() }
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            val timeout = Runnable {
                if (enabled && state == STATE_CONNECTING) {
                    closeGattInternal()
                    setState(STATE_DISCONNECTED)
                    scheduleRetry()
                }
            }
            connectTimeout = timeout
            handler.postDelayed(timeout, CONNECT_TIMEOUT_MS)
        } catch (_: SecurityException) {
            setState(STATE_ERROR)
            scheduleRetry()
        } catch (_: Exception) {
            setState(STATE_ERROR)
            scheduleRetry()
        }
    }

    private fun scheduleRetry() {
        retryRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            retryRunnable = null
            if (enabled && state != STATE_CONNECTED && state != STATE_CONNECTING) {
                connectOrScan()
            }
        }
        retryRunnable = r
        handler.postDelayed(r, RETRY_DELAY_MS)
    }

    private fun setState(newState: Int) {
        if (state == newState) return
        state = newState
        listener.onStateChanged(newState)
    }

    private fun closeGattInternal() {
        connectTimeout?.let { handler.removeCallbacks(it) }
        connectTimeout = null
        opTimeout?.let { handler.removeCallbacks(it) }
        opTimeout = null
        opRunning = false
        opQueue.clear()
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

    private fun stopInternal() {
        enabled = false
        cancelScanInternal()
        retryRunnable?.let { handler.removeCallbacks(it) }
        retryRunnable = null
        closeGattInternal()
        lastPressureTime = 0.0
        setState(STATE_DISABLED)
    }

    // ---------------- GATT 操作队列 ----------------

    private fun enqueueOp(op: () -> Unit) {
        opQueue.add(op)
        runNextOp()
    }

    private fun runNextOp() {
        if (opRunning) return
        val op = opQueue.removeFirstOrNull() ?: return
        opRunning = true
        opTimeout?.let { handler.removeCallbacks(it) }
        val timeout = Runnable {
            if (opRunning) {
                handleGattFailure(gatt)
            }
        }
        opTimeout = timeout
        handler.postDelayed(timeout, OP_TIMEOUT_MS)
        try {
            op()
        } catch (_: Exception) {
            handleGattFailure(gatt)
        }
    }

    private fun completeOp() {
        if (!opRunning) return
        opTimeout?.let { handler.removeCallbacks(it) }
        opTimeout = null
        opRunning = false
        runNextOp()
    }

    private fun handleGattFailure(g: BluetoothGatt?) {
        closeGattInternal()
        if (!enabled) return
        setState(STATE_ERROR)
        scheduleRetry()
    }

    // ---------------- GATT 回调 ----------------

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (!enabled) {
                    try {
                        g.close()
                    } catch (_: Exception) {
                    }
                    return@post
                }
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        connectTimeout?.let { handler.removeCallbacks(it) }
                        connectTimeout = null
                        setState(STATE_CONNECTING)
                        try {
                            g.discoverServices()
                        } catch (_: Exception) {
                            handleGattFailure(g)
                        }
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        closeGattInternal()
                        if (enabled) {
                            setState(STATE_DISCONNECTED)
                            scheduleRetry()
                        }
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post {
                if (!enabled) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    handleGattFailure(g)
                    return@post
                }
                setupCharacteristics(g)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            handler.post { completeOp() }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            handler.post { completeOp() }
        }

        @Deprecated("Used on API < 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val data = try {
                characteristic.value?.copyOf()
            } catch (_: Exception) {
                null
            } ?: return
            val uuid = characteristic.uuid
            handler.post { handleNotification(uuid, data) }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            val uuid = characteristic.uuid
            val data = value.copyOf()
            handler.post { handleNotification(uuid, data) }
        }
    }

    private fun setupCharacteristics(g: BluetoothGatt) {
        val control = g.getService(UUID_SERVICE_CONTROL)
        val notifyChar = control?.getCharacteristic(UUID_CHAR_NOTIFY)
        val writeChar = control?.getCharacteristic(UUID_CHAR_WRITE)
        if (control == null || notifyChar == null || writeChar == null) {
            handleGattFailure(g)
            return
        }
        val batteryChar = g.getService(UUID_SERVICE_BATTERY)?.getCharacteristic(UUID_CHAR_BATTERY)

        opQueue.clear()
        opRunning = false

        // 1. 订阅气压/数据通知
        enqueueOp {
            val ok = try {
                g.setCharacteristicNotification(notifyChar, true)
            } catch (_: Exception) {
                false
            }
            if (!ok) {
                handleGattFailure(g)
                return@enqueueOp
            }
            writeCccd(g, notifyChar)
        }
        // 2. 订阅电量通知
        enqueueOp {
            if (batteryChar != null) {
                try {
                    g.setCharacteristicNotification(batteryChar, true)
                } catch (_: Exception) {
                }
                writeCccd(g, batteryChar)
            } else {
                completeOp()
            }
        }
        // 3. 发送 0x50 指令开启主动气压上报（0x50 + 颜色 01 + 启动 D0 + 14 字节 0 填充）
        enqueueOp {
            val payload = ByteArray(17)
            payload[0] = 0x50
            payload[1] = 0x01
            payload[2] = 0xD0.toByte()
            writeCharacteristicRaw(g, writeChar, payload)
        }
        // 4. 启动完成
        enqueueOp {
            setState(STATE_CONNECTED)
            completeOp()
        }
    }

    private fun writeCccd(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        val descriptor = characteristic.getDescriptor(UUID_CCCD)
        if (descriptor == null) {
            completeOp()
            return
        }
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            g.writeDescriptor(descriptor)
        }
        if (!ok) {
            handleGattFailure(g)
        }
    }

    private fun writeCharacteristicRaw(
        g: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray,
    ) {
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(
                characteristic,
                payload,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
            ) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            characteristic.value = payload
            @Suppress("DEPRECATION")
            g.writeCharacteristic(characteristic)
        }
        if (!ok) {
            handleGattFailure(g)
        }
    }

    private fun handleNotification(uuid: UUID, data: ByteArray) {
        if (!enabled) return
        if (uuid == UUID_CHAR_BATTERY) {
            if (data.isNotEmpty()) {
                val pct = data[0].toInt() and 0xFF
                if (pct in 0..100) listener.onBattery(pct)
            }
            return
        }
        if (uuid == UUID_CHAR_NOTIFY) {
            val pressure = parsePressurePa(data) ?: return
            val now = Clock.now()
            val dt = if (lastPressureTime <= 0.0) {
                0.1
            } else {
                (now - lastPressureTime).coerceIn(0.001, 1.0)
            }
            lastPressureTime = now
            listener.onPressure(pressure, dt)
        }
    }
}

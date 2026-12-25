package com.restim.mobile.device

import com.restim.mobile.ble.BleFocStimLink

/**
 * 把 [BleFocStimLink] 适配为 [DeviceTransport]。
 * 只负责转发连接事件与原始字节；不负责断开 GATT（BLE 连接由连接页控制）。
 */
class BleTransportAdapter(
    private val link: BleFocStimLink,
    var targetAddress: String? = null,
) : DeviceTransport {

    override var listener: DeviceTransport.Listener? = null
    private var active = false

    override fun start() {
        active = true
        link.byteSink = { data -> if (active) listener?.onBytes(data) }
        if (link.isConnected) {
            listener?.onConnected()
        } else {
            targetAddress?.let { link.connect(it) }
        }
    }

    override fun send(frame: ByteArray): Boolean = link.sendFrame(frame)

    override fun stop() {
        active = false
        link.byteSink = null
    }

    /** 由引擎在 BLE 链路连接就绪时调用（engine Handler 线程）。 */
    fun onLinkConnected() {
        if (active) listener?.onConnected()
    }

    /** 由引擎在 BLE 链路断开时调用（engine Handler 线程）。 */
    fun onLinkClosed(reason: String?) {
        if (active) listener?.onClosed(reason)
    }
}

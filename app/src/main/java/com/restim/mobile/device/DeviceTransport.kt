package com.restim.mobile.device

/**
 * FOC-Stim 设备字节传输抽象（TCP 或 BLE）。
 * 回调在构造时传入的 engine Handler 线程上触发。
 */
interface DeviceTransport {
    interface Listener {
        /** 传输层已连接并就绪。 */
        fun onConnected()

        /** 收到设备发来的原始字节（HDLC 帧可能被拆分到多次回调）。 */
        fun onBytes(data: ByteArray)

        /** 连接断开或出错；reason 为空表示主动断开。 */
        fun onClosed(reason: String?)
    }

    var listener: Listener?

    /** 开始建立连接（非阻塞）。 */
    fun start()

    /** 发送一个完整 HDLC 帧；返回 false 表示当前不可发送。 */
    fun send(frame: ByteArray): Boolean

    /** 主动关闭；关闭后不再回调 listener。 */
    fun stop()
}

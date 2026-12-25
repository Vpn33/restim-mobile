package com.restim.mobile.ble

/** 扫描到的 BLE 设备条目。 */
data class BleDeviceEntry(
    val address: String,
    val name: String,
    val rssi: Int,
    /** 广播中包含 FOC-Stim 服务（FFF0），通常可直接连接。 */
    val focStim: Boolean,
)

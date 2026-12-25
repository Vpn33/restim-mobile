package com.restim.mobile.engine

/** WiFi 扫描结果数据类 */
data class WifiScanResult(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val frequency: Int
)

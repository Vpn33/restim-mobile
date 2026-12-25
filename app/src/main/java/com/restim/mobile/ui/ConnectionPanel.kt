package com.restim.mobile.ui

import android.content.Context
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import com.restim.mobile.R
import com.restim.mobile.ble.BleDeviceEntry
import com.restim.mobile.ble.BleFocStimLink
import com.restim.mobile.engine.ConnectionMode
import com.restim.mobile.engine.EngineState
import com.restim.mobile.engine.RestimEngine

/** 连接标签页：连接方式切换、BLE 设备扫描/连接、WiFi 名称与密码下发。 */
fun buildConnectionPanel(
    ctx: Context,
    engine: RestimEngine,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnectDevice: (BleDeviceEntry) -> Unit,
    onStartWifiScan: () -> Unit,
): Panel {
    val root = ctx.verticalLayout()

    fun smallButton(label: String, onClick: () -> Unit): Button = Button(ctx).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    // ---------------- 连接方式 ----------------
    val modeCard = ctx.makeCard(ctx.getString(R.string.connection_mode_title))
    val rbWifi = RadioButton(ctx).apply {
        id = View.generateViewId()
        text = ctx.getString(R.string.connection_mode_wifi)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(Palette.TEXT)
    }
    val rbBle = RadioButton(ctx).apply {
        id = View.generateViewId()
        text = ctx.getString(R.string.connection_mode_ble)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(Palette.TEXT)
    }
    val modeGroup = RadioGroup(ctx).apply {
        orientation = RadioGroup.HORIZONTAL
        addView(rbWifi)
        addView(rbBle)
    }
    if (engine.connectionMode == ConnectionMode.BLE) rbBle.isChecked = true else rbWifi.isChecked = true
    var suppressMode = false
    modeGroup.setOnCheckedChangeListener { _, checkedId ->
        if (suppressMode) return@setOnCheckedChangeListener
        engine.setConnectionMode(if (checkedId == rbBle.id) ConnectionMode.BLE else ConnectionMode.WIFI)
    }
    modeCard.addView(modeGroup)
    modeCard.addView(ctx.textView(ctx.getString(R.string.connection_mode_note), 12f, false, Palette.TEXT_DIM))
    root.addView(modeCard)

    // ---------------- 超时与重连 ----------------
    val timeoutCard = ctx.makeCard(ctx.getString(R.string.device_timeout_title))
    timeoutCard.addView(
        ctx.textView(ctx.getString(R.string.device_timeout_note), 12f, false, Palette.TEXT_DIM).apply {
            setPadding(0, 0, 0, ctx.dpPx(4f))
        },
    )
    val timeoutRow = SliderRow(
        ctx, ctx.getString(R.string.device_timeout_seconds), 0.0, 60.0, 1.0, 0, " s",
        engine.deviceTimeoutSeconds,
        onChange = { v -> engine.setDeviceTimeoutSeconds(v) },
    )
    timeoutCard.addView(timeoutRow)
    root.addView(timeoutCard)

    // ---------------- 蓝牙设备 ----------------
    val bleCard = ctx.makeCard(ctx.getString(R.string.ble_devices_title))
    var lastScanning = false
    var lastDevicesKey = ""
    var lastWifiScanKey = ""
    val scanButton = smallButton(ctx.getString(R.string.ble_scan)) {
        if (lastScanning) onStopScan() else onStartScan()
    }
    val disconnectButton = smallButton(ctx.getString(R.string.ble_disconnect)) { engine.disconnectBle() }
    val bleButtons = ctx.horizontalLayout()
    bleButtons.addView(scanButton)
    bleButtons.addView(
        disconnectButton,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(ctx.dpPx(8f), 0, 0, 0) },
    )
    bleCard.addView(bleButtons)

    val bleStateView = ctx.textView("", 13f, true, Palette.PRIMARY).apply {
        setPadding(0, ctx.dpPx(4f), 0, 0)
    }
    bleCard.addView(bleStateView)

    val bleHintView = ctx.textView("", 12f, false, Palette.TEXT_DIM)
    bleCard.addView(bleHintView)

    val deviceList = ctx.verticalLayout()
    bleCard.addView(deviceList)

    fun makeDeviceRow(entry: BleDeviceEntry): TextView {
        val title = if (entry.focStim) {
            ctx.getString(R.string.ble_device_row_fmt_foc, entry.name)
        } else {
            entry.name
        }
        val text = title + "\n" + ctx.getString(R.string.ble_device_row_detail_fmt, entry.address, entry.rssi)
        return ctx.textView(text, 13f, false, Palette.TEXT).apply {
            setPadding(ctx.dpPx(8f), ctx.dpPx(6f), ctx.dpPx(8f), ctx.dpPx(6f))
            background = ctx.roundedBg(0xFFF1F4F8.toInt(), 5f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, ctx.dpPx(4f), 0, 0) }
            setOnClickListener { onConnectDevice(entry) }
        }
    }

    root.addView(bleCard)

    // ---------------- WiFi 配置 ----------------
    val wifiCard = ctx.makeCard(ctx.getString(R.string.wifi_config_title))
    wifiCard.addView(
        ctx.textView(ctx.getString(R.string.wifi_config_note), 12f, false, Palette.TEXT_DIM).apply {
            setPadding(0, 0, 0, ctx.dpPx(4f))
        },
    )
    val ssidInput = EditText(ctx).apply {
        hint = ctx.getString(R.string.wifi_ssid_hint)
        inputType = InputType.TYPE_CLASS_TEXT
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        if (engine.lastWifiSsid.isNotEmpty()) setText(engine.lastWifiSsid)
    }
    wifiCard.addView(ssidInput)
    
    // WiFi 扫描列表
    val wifiScanList = ctx.verticalLayout()
    wifiCard.addView(wifiScanList)
    
    val scanWifiButton = smallButton(ctx.getString(R.string.wifi_scan_networks)) { onStartWifiScan() }
    val stopWifiScanButton = smallButton(ctx.getString(R.string.wifi_stop_scan), { engine.stopWifiScan() })
    val wifiScanButtons = ctx.horizontalLayout()
    wifiScanButtons.addView(scanWifiButton)
    wifiScanButtons.addView(stopWifiScanButton)
    wifiCard.addView(wifiScanButtons)

    val passwordInput = EditText(ctx).apply {
        hint = ctx.getString(R.string.wifi_password_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    }
    wifiCard.addView(passwordInput)

    val sendButton = smallButton(ctx.getString(R.string.wifi_send)) {
        engine.setWifiCredentials(ssidInput.text.toString(), passwordInput.text.toString())
    }
    val readIpButton = smallButton(ctx.getString(R.string.wifi_read_ip)) {
        engine.requestWifiIp()
    }
    val wifiButtons = ctx.horizontalLayout()
    wifiButtons.addView(sendButton)
    wifiButtons.addView(
        readIpButton,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(ctx.dpPx(8f), 0, 0, 0) },
    )
    wifiCard.addView(wifiButtons)

    val wifiMessageView = ctx.textView("", 12f, true, Palette.PRIMARY).apply {
        setPadding(0, ctx.dpPx(4f), 0, 0)
    }
    wifiCard.addView(wifiMessageView)
    val wifiStatusView = ctx.textView("", 12f, false, Palette.TEXT_DIM)
    wifiCard.addView(wifiStatusView)
    val wifiIpView = ctx.textView("", 12f, false, Palette.TEXT_DIM)
    wifiCard.addView(wifiIpView)

    root.addView(wifiCard)

    return Panel(
        ctx.getString(R.string.tab_connection),
        root,
        onSnapshot = { snap ->
            // 连接方式
            suppressMode = true
            if (snap.connectionMode == ConnectionMode.BLE) rbBle.isChecked = true else rbWifi.isChecked = true
            suppressMode = false

            // 蓝牙状态
            val idle = snap.state == EngineState.IDLE
            scanButton.isEnabled = idle
            disconnectButton.isEnabled = idle
            val connectedName = snap.bleDeviceName ?: snap.bleDeviceAddress
            bleStateView.text = when (snap.bleState) {
                BleFocStimLink.STATE_CONNECTED ->
                    ctx.getString(R.string.ble_state_connected_fmt, connectedName ?: "")
                BleFocStimLink.STATE_CONNECTING -> ctx.getString(R.string.ble_state_connecting)
                BleFocStimLink.STATE_ERROR -> ctx.getString(R.string.ble_state_error)
                BleFocStimLink.STATE_BLUETOOTH_OFF -> ctx.getString(R.string.ble_state_bluetooth_off)
                else -> if (snap.bleScanning) {
                    ctx.getString(R.string.ble_state_scanning)
                } else {
                    ctx.getString(R.string.ble_state_disconnected)
                }
            }
            lastScanning = snap.bleScanning
            scanButton.text = ctx.getString(if (snap.bleScanning) R.string.ble_stop_scan else R.string.ble_scan)
            bleHintView.text = when {
                snap.bleDevices.isNotEmpty() -> ctx.getString(R.string.ble_connect_hint)
                snap.bleScanning -> ctx.getString(R.string.ble_state_scanning)
                snap.connectionMode == ConnectionMode.BLE -> ctx.getString(R.string.ble_scan_idle_hint)
                else -> ""
            }

            // 设备列表（仅在变化时重建）
            val key = snap.bleDevices.joinToString("|") {
                "${it.address};${it.name};${it.rssi};${it.focStim}"
            }
            if (key != lastDevicesKey) {
                lastDevicesKey = key
                deviceList.removeAllViews()
                for (d in snap.bleDevices) deviceList.addView(makeDeviceRow(d))
            }

            // WiFi 扫描列表（仅在变化时重建）
            val wifiScanKey = snap.wifiScanningDevices.joinToString("|") { "${it.ssid};${it.bssid}" }
            if (wifiScanKey != lastWifiScanKey) {
                lastWifiScanKey = wifiScanKey
                wifiScanList.removeAllViews()
                for (d in snap.wifiScanningDevices) {
                    val text = ctx.getString(R.string.wifi_scan_item_fmt, d.ssid, d.rssi, d.bssid)
                    val item = ctx.textView(text, 13f, false, Palette.TEXT).apply {
                        setPadding(ctx.dpPx(8f), ctx.dpPx(6f), ctx.dpPx(8f), ctx.dpPx(6f))
                        background = ctx.roundedBg(0xFFF1F4F8.toInt(), 5f)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { setMargins(0, ctx.dpPx(3f), 0, 0) }
                        setOnClickListener { ssidInput.setText(d.ssid) }
                    }
                    wifiScanList.addView(item)
                }
            }

            // WiFi 配置结果与设备状态
            wifiMessageView.text = snap.wifiMessage
            wifiStatusView.text = if (snap.wifiStatusText.isNotEmpty()) {
                ctx.getString(R.string.wifi_status_fmt, snap.wifiStatusText)
            } else {
                ctx.getString(R.string.wifi_status_none)
            }
            wifiIpView.text = snap.wifiIpText?.let { ctx.getString(R.string.wifi_ip_fmt, it) } ?: ""
        },
        standalone = true,
    )
}

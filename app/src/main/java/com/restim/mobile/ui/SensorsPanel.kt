package com.restim.mobile.ui

import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import com.restim.mobile.R
import com.restim.mobile.engine.RestimEngine
import com.restim.mobile.engine.UiSnapshot
import com.restim.mobile.math.Clock
import com.restim.mobile.math.clip
import com.restim.mobile.sensor.CivetBleSensor
import com.restim.mobile.sensor.PressureSource
import com.restim.mobile.sensor.SensorNode
import java.util.Locale

/** 传感器面板用的数字输入行（对应原版 pyqtgraph SpinBox），可附带帮助说明。 */
class SensorNumberRow(
    context: Context,
    label: String,
    initial: Double,
    suffix: String,
    helpText: String? = null,
    onChange: (Double) -> Unit,
) : LinearLayout(context) {
    private val edit: EditText
    var value: Double = initial
        private set

    init {
        orientation = VERTICAL
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setPadding(0, context.dpPx(2f), 0, context.dpPx(2f))

        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        row.addView(context.textView(label, 13f), LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        edit = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or
                InputType.TYPE_NUMBER_FLAG_DECIMAL or
                InputType.TYPE_NUMBER_FLAG_SIGNED
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setText(format(initial))
            setSelection(text.length)
            layoutParams = LayoutParams(context.dpPx(112f), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        row.addView(edit)
        if (suffix.isNotEmpty()) {
            row.addView(context.textView(suffix, 12f, false, Palette.TEXT_DIM).apply {
                setPadding(context.dpPx(4f), 0, 0, 0)
            })
        }
        addView(row)

        if (helpText != null) {
            addView(context.textView(helpText, 11f, false, Palette.TEXT_DIM).apply {
                setPadding(0, context.dpPx(1f), 0, context.dpPx(2f))
            })
        }

        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val parsed = s?.toString()?.trim()?.toDoubleOrNull() ?: return
                if (parsed != value) {
                    value = parsed
                    onChange(parsed)
                }
            }
        })
    }

    companion object {
        fun format(v: Double): String {
            if (v == 0.0) return "0"
            val text = String.format(Locale.US, "%.6f", v).trimEnd('0').trimEnd('.')
            return if (text == "-0") "0" else text
        }
    }
}

/**
 * 传感器标签页：移植原版 Sensors 页面（IMU / AS5311 / Pressure），
 * 并增加压力来源选择（FOC-Stim 设备或灵猫 Civet BLE 传感器）与传感器抑制。
 */
fun buildSensorsPanel(
    ctx: Context,
    engine: RestimEngine,
    onSelectPressureSource: (Int) -> Unit,
): Panel {
    val root = ctx.verticalLayout()
    val sensors = engine.sensors
    val updaters = ArrayList<(UiSnapshot) -> Unit>()

    // ---------------- 全局：抑制 + 压力来源 ----------------
    val globalCard = ctx.makeCard(ctx.getString(R.string.sensors_title))

    val suppressionRow = SliderRow(
        ctx,
        ctx.getString(R.string.sensor_suppression),
        0.0, 100.0, 1.0, 0, " %",
        engine.axes.sensorSuppression.lastValue() * 100.0,
        onChange = { v -> engine.setSensorSuppression(v) },
        helpText = ctx.getString(R.string.tooltip_sensor_suppression),
    )
    globalCard.addView(suppressionRow)
    val suppressionInfo = ctx.textView("", 12f, false, Palette.TEXT_DIM).apply {
        setPadding(0, 0, 0, ctx.dpPx(4f))
    }
    globalCard.addView(suppressionInfo)
    updaters.add { snap ->
        suppressionInfo.text = ctx.getString(
            R.string.sensor_suppression_current_fmt,
            (snap.sensorLive.suppression * 100.0 + 0.5).toInt(),
        )
    }

    globalCard.addView(ctx.textView(ctx.getString(R.string.pressure_source), 13f, true).apply {
        setPadding(0, ctx.dpPx(6f), 0, ctx.dpPx(2f))
    })
    globalCard.addView(ctx.textView(ctx.getString(R.string.tooltip_pressure_source), 11f, false, Palette.TEXT_DIM).apply {
        setPadding(0, 0, 0, ctx.dpPx(2f))
    })
    val rbDevice = RadioButton(ctx).apply {
        id = View.generateViewId()
        text = ctx.getString(R.string.pressure_source_device)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(Palette.TEXT)
    }
    val rbCivet = RadioButton(ctx).apply {
        id = View.generateViewId()
        text = ctx.getString(R.string.pressure_source_civet)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(Palette.TEXT)
    }
    val sourceGroup = RadioGroup(ctx).apply {
        orientation = RadioGroup.VERTICAL
        addView(rbDevice)
        addView(rbCivet)
    }
    globalCard.addView(sourceGroup)
    val civetStatus = ctx.textView("", 12f, false, Palette.PRIMARY).apply {
        setPadding(0, ctx.dpPx(2f), 0, 0)
    }
    globalCard.addView(civetStatus)

    var suppressSourceCallback = false
    sourceGroup.setOnCheckedChangeListener { _, checkedId ->
        if (suppressSourceCallback) return@setOnCheckedChangeListener
        val target = if (checkedId == rbCivet.id) PressureSource.CIVET else PressureSource.DEVICE
        onSelectPressureSource(target)
    }
    updaters.add { snap ->
        suppressSourceCallback = true
        if (snap.pressureSource == PressureSource.CIVET) rbCivet.isChecked = true else rbDevice.isChecked = true
        suppressSourceCallback = false

        val stateText = when (snap.civetState) {
            CivetBleSensor.STATE_DISABLED -> ctx.getString(R.string.civet_status_disabled)
            CivetBleSensor.STATE_SCANNING -> ctx.getString(R.string.civet_status_scanning)
            CivetBleSensor.STATE_CONNECTING -> ctx.getString(R.string.civet_status_connecting)
            CivetBleSensor.STATE_CONNECTED -> snap.civetBattery?.let {
                ctx.getString(R.string.civet_status_connected_battery_fmt, it)
            } ?: ctx.getString(R.string.civet_status_connected)
            CivetBleSensor.STATE_DISCONNECTED -> ctx.getString(R.string.civet_status_disconnected)
            CivetBleSensor.STATE_NOT_FOUND -> ctx.getString(R.string.civet_status_not_found)
            CivetBleSensor.STATE_BLUETOOTH_OFF -> ctx.getString(R.string.civet_status_bluetooth_off)
            else -> ctx.getString(R.string.civet_status_error)
        }
        civetStatus.text = ctx.getString(R.string.civet_status_fmt, stateText)
    }
    root.addView(globalCard)

    // ---------------- 分组标题 ----------------
    fun groupHeader(title: String, description: String) {
        val card = ctx.makeCard(null)
        card.addView(ctx.textView(title, 14f, true, Palette.PRIMARY))
        card.addView(ctx.textView(description, 11f, false, Palette.TEXT_DIM).apply {
            setPadding(0, ctx.dpPx(2f), 0, 0)
        })
        root.addView(card)
    }

    // ---------------- 节点卡片 ----------------
    fun sectionLabel(text: String): TextView =
        ctx.textView(text, 12f, true, Palette.TEXT_DIM).apply {
            setPadding(0, ctx.dpPx(4f), 0, 0)
        }

    fun suppressedNote(volumeChange: Double, snap: UiSnapshot): String {
        val suppressed = volumeChange * (1.0 - snap.sensorLive.suppression)
        return ctx.getString(R.string.sensor_suppressed_volume_fmt, suppressed)
    }

    fun nodeCard(
        node: SensorNode,
        title: String,
        helpText: String? = null,
        live: (UiSnapshot) -> String,
        fill: (LinearLayout) -> Unit,
    ) {
        val card = ctx.makeCard(null)
        val check = CheckBox(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Palette.TEXT)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            isChecked = node.enabled
            setOnCheckedChangeListener { _, checked -> engine.update { node.enabled = checked } }
        }
        card.addView(check)
        if (helpText != null) {
            card.addView(ctx.textView(helpText, 11f, false, Palette.TEXT_DIM).apply {
                setPadding(ctx.dpPx(4f), 0, 0, ctx.dpPx(2f))
            })
        }
        val liveView = ctx.textView("", 12f, false, Palette.PRIMARY).apply {
            setPadding(0, 0, 0, ctx.dpPx(2f))
        }
        card.addView(liveView)
        fill(card)
        updaters.add { snap -> liveView.text = live(snap) }
        root.addView(card)
    }

    fun addNumber(
        card: LinearLayout,
        labelRes: Int,
        suffix: String,
        initial: Double,
        helpTextRes: Int? = null,
        onChange: (Double) -> Unit,
    ) {
        val help = helpTextRes?.let { ctx.getString(it) }
        card.addView(SensorNumberRow(ctx, ctx.getString(labelRes), initial, suffix, help) { v -> onChange(v) })
    }

    fun addChart(
        card: LinearLayout,
        titleRes: Int,
        unit: String,
        sample: (UiSnapshot) -> Double,
    ) {
        val chart = LineChartView(ctx)
        chart.configure(ctx.getString(titleRes), unit)
        chart.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ctx.dpPx(120f)
        ).apply {
            setMargins(0, ctx.dpPx(8f), 0, 0)
        }
        card.addView(chart)
        updaters.add { snap -> chart.addSample(Clock.now(), sample(snap)) }
    }

    // ---------------- IMU ----------------
    groupHeader(ctx.getString(R.string.sensor_group_imu), ctx.getString(R.string.sensor_group_imu_desc))

    // 1. IMU hip thrust
    nodeCard(
        sensors.hipThrust,
        ctx.getString(R.string.sensor_imu_hipthrust),
        helpText = ctx.getString(R.string.tooltip_sensor_imu_hipthrust),
        live = { snap ->
            ctx.getString(R.string.sensor_live_position_fmt, snap.sensorLive.imuPosition, snap.sensorLive.imuVelocity)
        },
        fill = { card ->
            val node = sensors.hipThrust
            card.addView(sectionLabel(ctx.getString(R.string.sensor_group_movement)))
            addNumber(card, R.string.sensor_position_amplitude, "m", node.position, R.string.tooltip_sensor_position_amplitude) { v ->
                engine.update { node.position = v.coerceAtLeast(0.0) }
            }
            addNumber(card, R.string.sensor_alpha_amplitude, "", node.alpha, R.string.tooltip_sensor_alpha_amplitude) { v ->
                engine.update { node.alpha = v }
            }
            addNumber(card, R.string.sensor_position_volume, "%", node.positionVolume, R.string.tooltip_sensor_position_volume) { v ->
                engine.update { node.positionVolume = clip(v, -100.0, 100.0) }
            }
            card.addView(sectionLabel(ctx.getString(R.string.sensor_group_velocity)))
            addNumber(card, R.string.sensor_velocity_amplitude, "m/s", node.velocity, R.string.tooltip_sensor_velocity_amplitude) { v ->
                engine.update { node.velocity = v.coerceAtLeast(0.0) }
            }
            addNumber(card, R.string.sensor_velocity_volume, "%", node.velocityVolume, R.string.tooltip_sensor_velocity_volume) { v ->
                engine.update { node.velocityVolume = clip(v, -100.0, 100.0) }
            }
        },
    )

    // 2. IMU velocity
    nodeCard(
        sensors.imuVelocity,
        ctx.getString(R.string.sensor_imu_velocity),
        helpText = ctx.getString(R.string.tooltip_sensor_imu_velocity),
        live = { snap ->
            ctx.getString(R.string.sensor_live_gyro_fmt, snap.sensorLive.imuGyroDps) +
                " · " + suppressedNote(sensors.imuVelocity.volumeChange, snap)
        },
        fill = { card ->
            val node = sensors.imuVelocity
            addNumber(card, R.string.sensor_threshold, "deg/s", node.threshold, R.string.tooltip_sensor_threshold) { v ->
                engine.update { node.threshold = v }
            }
            addNumber(card, R.string.sensor_threshold_range, "deg/s", node.range, R.string.tooltip_sensor_threshold_range) { v ->
                engine.update { node.range = v.coerceAtLeast(0.0) }
            }
            addNumber(card, R.string.sensor_volume_change, "%", node.volumeChange, R.string.tooltip_sensor_volume_change) { v ->
                engine.update { node.volumeChange = clip(v, -100.0, 100.0) }
            }
            addNumber(card, R.string.sensor_decay, "s", node.decay, R.string.tooltip_sensor_decay) { v ->
                engine.update { node.decay = v.coerceAtLeast(0.0) }
            }
        },
    )

    // ---------------- AS5311 ----------------
    groupHeader(ctx.getString(R.string.sensor_group_as5311), ctx.getString(R.string.sensor_group_as5311_desc))

    // 3. AS5311 absolute
    nodeCard(
        sensors.as5311Absolute,
        ctx.getString(R.string.sensor_as5311_absolute),
        helpText = ctx.getString(R.string.tooltip_sensor_as5311_absolute),
        live = { snap ->
            ctx.getString(R.string.sensor_live_position_fmt2, snap.sensorLive.as5311Position) +
                " · " + suppressedNote(sensors.as5311Absolute.volumeChange, snap)
        },
        fill = { card ->
            val node = sensors.as5311Absolute
            addNumber(card, R.string.sensor_threshold, "m", node.threshold, R.string.tooltip_sensor_threshold) { v ->
                engine.update { node.threshold = v }
            }
            addNumber(card, R.string.sensor_threshold_range, "m", node.range, R.string.tooltip_sensor_threshold_range) { v ->
                engine.update { node.range = v.coerceAtLeast(0.0) }
            }
            addNumber(card, R.string.sensor_volume_change, "%", node.volumeChange, R.string.tooltip_sensor_volume_change) { v ->
                engine.update { node.volumeChange = clip(v, -100.0, 100.0) }
            }
            addNumber(card, R.string.sensor_decay, "s", node.decay, R.string.tooltip_sensor_decay) { v ->
                engine.update { node.decay = v.coerceAtLeast(0.0) }
            }
        },
    )

    // 4. AS5311 high pass
    nodeCard(
        sensors.as5311HighPass,
        ctx.getString(R.string.sensor_as5311_highpass),
        helpText = ctx.getString(R.string.tooltip_sensor_as5311_highpass),
        live = { snap ->
            ctx.getString(R.string.sensor_live_position_fmt2, snap.sensorLive.as5311HighPass) +
                " · " + suppressedNote(sensors.as5311HighPass.volumeChange, snap)
        },
        fill = { card ->
            val node = sensors.as5311HighPass
            addNumber(card, R.string.sensor_threshold, "m", node.threshold, R.string.tooltip_sensor_threshold) { v ->
                engine.update { node.threshold = v }
            }
            addNumber(card, R.string.sensor_threshold_range, "m", node.range, R.string.tooltip_sensor_threshold_range) { v ->
                engine.update { node.range = v.coerceAtLeast(0.0) }
            }
            addNumber(card, R.string.sensor_volume_change, "%", node.volumeChange, R.string.tooltip_sensor_volume_change) { v ->
                engine.update { node.volumeChange = clip(v, -100.0, 100.0) }
            }
            card.addView(CheckRow(ctx, ctx.getString(R.string.sensor_absolute), node.absolute, onChange = { checked ->
                engine.update { node.absolute = checked }
            }, helpText = ctx.getString(R.string.tooltip_sensor_absolute)))
        },
    )

    // 5. AS5311 velocity
    nodeCard(
        sensors.as5311Velocity,
        ctx.getString(R.string.sensor_as5311_velocity),
        helpText = ctx.getString(R.string.tooltip_sensor_as5311_velocity),
        live = { snap ->
            ctx.getString(R.string.sensor_live_velocity_fmt, snap.sensorLive.as5311Velocity) +
                " · " + suppressedNote(sensors.as5311Velocity.volumeChange, snap)
        },
        fill = { card ->
            val node = sensors.as5311Velocity
            addNumber(card, R.string.sensor_threshold, "m/s", node.threshold, R.string.tooltip_sensor_threshold) { v ->
                engine.update { node.threshold = v }
            }
            addNumber(card, R.string.sensor_threshold_range, "m/s", node.range, R.string.tooltip_sensor_threshold_range) { v ->
                engine.update { node.range = v.coerceAtLeast(0.0) }
            }
            addNumber(card, R.string.sensor_volume_change, "%", node.volumeChange, R.string.tooltip_sensor_volume_change) { v ->
                engine.update { node.volumeChange = clip(v, -100.0, 100.0) }
            }
            addNumber(card, R.string.sensor_decay, "s", node.decay, R.string.tooltip_sensor_decay) { v ->
                engine.update { node.decay = v.coerceAtLeast(0.0) }
            }
            card.addView(CheckRow(ctx, ctx.getString(R.string.sensor_absolute), node.absolute, onChange = { checked ->
                engine.update { node.absolute = checked }
            }, helpText = ctx.getString(R.string.tooltip_sensor_absolute)))
        },
    )

    // ---------------- 压力 ----------------
    groupHeader(ctx.getString(R.string.sensor_group_pressure), ctx.getString(R.string.sensor_group_pressure_desc))

    // 6. Pressure absolute
    nodeCard(
        sensors.pressureAbsolute,
        ctx.getString(R.string.sensor_pressure_absolute),
        helpText = ctx.getString(R.string.tooltip_sensor_pressure_absolute),
        live = { snap ->
            ctx.getString(R.string.sensor_live_pressure_fmt, snap.sensorLive.pressurePa / 1000.0) +
                " · " + suppressedNote(sensors.pressureAbsolute.volumeChange, snap)
        },
        fill = { card ->
            val node = sensors.pressureAbsolute
            addNumber(card, R.string.sensor_threshold, "kPa", node.threshold / 1000.0, R.string.tooltip_sensor_threshold) { v ->
                engine.update { node.threshold = v * 1000.0 }
            }
            addNumber(card, R.string.sensor_threshold_range, "kPa", node.range / 1000.0, R.string.tooltip_sensor_threshold_range) { v ->
                engine.update { node.range = (v * 1000.0).coerceAtLeast(0.0) }
            }
            addNumber(card, R.string.sensor_volume_change, "%", node.volumeChange, R.string.tooltip_sensor_volume_change) { v ->
                engine.update { node.volumeChange = clip(v, -100.0, 100.0) }
            }
            addChart(card, R.string.sensor_chart_pressure, "kPa") { snap ->
                snap.sensorLive.pressurePa / 1000.0
            }
        },
    )

    // 7. Pressure depletion
    nodeCard(
        sensors.pressureDepletion,
        ctx.getString(R.string.sensor_pressure_depletion),
        helpText = ctx.getString(R.string.tooltip_sensor_pressure_depletion),
        live = { snap ->
            ctx.getString(
                R.string.sensor_live_depletion_fmt,
                snap.sensorLive.eomArousalPa,
                snap.sensorLive.eomSpeedPercent,
            )
        },
        fill = { card ->
            val node = sensors.pressureDepletion
            addNumber(card, R.string.sensor_arousal_threshold, "Pa", node.arousalThreshold, R.string.tooltip_sensor_arousal_threshold) { v ->
                engine.update { node.arousalThreshold = v.coerceAtLeast(1.0) }
            }
            addNumber(card, R.string.sensor_ramp_time, "s", node.rampTime, R.string.tooltip_sensor_ramp_time) { v ->
                engine.update { node.rampTime = v.coerceIn(1.0, 10000.0) }
            }
            addNumber(card, R.string.sensor_start_volume, "%", node.startVolume, R.string.tooltip_sensor_start_volume) { v ->
                engine.update { node.startVolume = v.coerceIn(0.0, 100.0) }
            }
            addChart(card, R.string.sensor_chart_pressure, "kPa") { snap ->
                snap.sensorLive.pressurePa / 1000.0
            }
            addChart(card, R.string.sensor_chart_arousal, "kPa") { snap ->
                snap.sensorLive.eomArousalPa / 1000.0
            }
        },
    )

    return Panel(
        ctx.getString(R.string.tab_sensors),
        root,
        onSnapshot = { snap -> for (u in updaters) u(snap) },
        standalone = true,
    )
}

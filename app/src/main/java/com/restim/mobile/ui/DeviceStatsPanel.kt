package com.restim.mobile.ui

import android.content.Context
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.widget.LinearLayout
import android.widget.TextView
import com.restim.mobile.R
import com.restim.mobile.engine.UiSnapshot
import com.restim.mobile.math.clip
import java.util.Locale

/** FOC-Stim 设备统计面板：使用率 + 皮肤电阻（对应原版 FocStimDeviceStatsWidget）。 */
class DeviceStatsPanel @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    private val transformerValue: TextView
    private val voltageValue: TextView
    private val resistanceValues = ArrayList<TextView>()

    init {
        orientation = VERTICAL
        setPadding(context.dpPx(12f), context.dpPx(10f), context.dpPx(12f), context.dpPx(10f))
        background = context.roundedBg(Palette.CARD, 8f)

        addView(context.textView(context.getString(R.string.device_usage), 14f, true, 0xFF37474F.toInt()))

        val initialUsage = String.format(Locale.US, "0%% ") +
            String.format(Locale.US, context.getString(R.string.usage_max_fmt), 0.0)

        val rowTransformer = context.horizontalLayout()
        rowTransformer.addView(context.textView(context.getString(R.string.transformer_label), 13f))
        transformerValue = context.textView(initialUsage, 13f, true, Palette.PRIMARY).apply {
            setPadding(context.dpPx(6f), 0, 0, 0)
        }
        rowTransformer.addView(transformerValue)
        addView(rowTransformer)

        val rowVoltage = context.horizontalLayout()
        rowVoltage.addView(context.textView(context.getString(R.string.voltage_label), 13f))
        voltageValue = context.textView(initialUsage, 13f, true, Palette.PRIMARY).apply {
            setPadding(context.dpPx(6f), 0, 0, 0)
        }
        rowVoltage.addView(voltageValue)
        addView(rowVoltage)

        addView(context.textView(context.getString(R.string.skin_resistance), 14f, true, 0xFF37474F.toInt()).apply {
            setPadding(0, context.dpPx(6f), 0, context.dpPx(2f))
        })
        addView(context.textView(context.getString(R.string.tooltip_skin_resistance), 11f, false, Palette.TEXT_DIM).apply {
            setPadding(0, context.dpPx(2f), 0, context.dpPx(6f))
        })

        val colRow = context.horizontalLayout()
        colRow.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        val letters = arrayOf("A", "B", "C", "D")
        for (i in 0..3) {
            val col = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = android.view.Gravity.CENTER_HORIZONTAL
            }
            col.addView(context.channelBadge(letters[i], Palette.CHANNEL_COLORS[i]))
            val tv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Palette.TEXT)
                typeface = Typeface.MONOSPACE
                gravity = android.view.Gravity.CENTER
                setPadding(0, context.dpPx(4f), 0, 0)
                text = "0\n0i"
            }
            col.addView(tv)
            colRow.addView(col, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            resistanceValues.add(tv)
        }
        addView(colRow)
    }

    private fun setTextIfChanged(view: TextView, text: String) {
        if (view.text.toString() != text) view.text = text
    }

    fun update(snapshot: UiSnapshot) {
        val maxSuffix = context.getString(R.string.usage_max_fmt)
        setTextIfChanged(
            transformerValue,
            String.format(Locale.US, "%.0f%% ", snapshot.transformer * 100.0) +
                String.format(Locale.US, maxSuffix, snapshot.transformerMax * 100.0),
        )
        setTextIfChanged(
            voltageValue,
            String.format(Locale.US, "%.0f%% ", snapshot.voltage * 100.0) +
                String.format(Locale.US, maxSuffix, snapshot.voltageMax * 100.0),
        )
        setTextIfChanged(resistanceValues[0], formatResistance(snapshot.resistanceA.re, snapshot.resistanceA.im))
        setTextIfChanged(resistanceValues[1], formatResistance(snapshot.resistanceB.re, snapshot.resistanceB.im))
        setTextIfChanged(resistanceValues[2], formatResistance(snapshot.resistanceC.re, snapshot.resistanceC.im))
        setTextIfChanged(resistanceValues[3], formatResistance(snapshot.resistanceD.re, snapshot.resistanceD.im))
    }

    private fun formatResistance(re: Double, im: Double): String {
        val a = clip(re, -9999.0, 9999.0)
        val b = clip(im, -9999.0, 9999.0)
        return String.format(Locale.US, "%.0f\n%.0fi", a, b)
    }
}

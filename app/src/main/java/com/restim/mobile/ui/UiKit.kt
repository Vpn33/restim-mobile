package com.restim.mobile.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** 常用颜色。 */
object Palette {
    const val BG = 0xFFF2F3F5.toInt()
    const val CARD = 0xFFFFFFFF.toInt()
    const val STROKE = 0xFFDDE1E6.toInt()
    const val TEXT = 0xFF212121.toInt()
    const val TEXT_DIM = 0xFF607D8B.toInt()
    const val PRIMARY = 0xFF1976D2.toInt()
    const val GREEN = 0xFF2E7D32.toInt()
    const val RED = 0xFFC62828.toInt()
    const val COLOR_A = 0xFFFE2E2E.toInt()
    const val COLOR_B = 0xFF5463FF.toInt()
    const val COLOR_C = 0xFFFFC71F.toInt()
    const val COLOR_D = 0xFF1F9E40.toInt()
    val CHANNEL_COLORS = intArrayOf(COLOR_A, COLOR_B, COLOR_C, COLOR_D)
}

fun Context.dpPx(v: Float): Int = (v * resources.displayMetrics.density).toFloat().roundToInt()

fun Context.spPx(v: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

fun Context.textView(
    text: String,
    sizeSp: Float = 14f,
    bold: Boolean = false,
    color: Int = Palette.TEXT,
): TextView {
    return TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        if (bold) setTypeface(Typeface.DEFAULT_BOLD)
        includeFontPadding = false
    }
}

fun Context.verticalLayout(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
}

fun Context.horizontalLayout(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

/** 白色圆角卡片。 */
fun Context.makeCard(title: String? = null): LinearLayout {
    val card = verticalLayout().apply {
        setPadding(dpPx(12f), dpPx(10f), dpPx(12f), dpPx(10f))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Palette.CARD)
            cornerRadius = dpPx(8f).toFloat()
            setStroke(dpPx(1f), Palette.STROKE)
        }
        layoutParams = ViewGroup.MarginLayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dpPx(8f), dpPx(4f), dpPx(8f), dpPx(4f))
        }
    }
    if (title != null) {
        card.addView(textView(title, 14f, true, 0xFF37474F.toInt()).apply {
            setPadding(0, 0, 0, dpPx(4f))
        })
    }
    return card
}

fun Context.radioGroupHorizontal(): LinearLayout = horizontalLayout().apply {
    layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )
}

/** 带数值显示的滑动条行：支持内部/外部数值更新，避免拖动时被外部覆盖。 */
class SliderRow(
    context: Context,
    label: String,
    val min: Double,
    val max: Double,
    val step: Double,
    val decimals: Int,
    val suffix: String,
    initial: Double,
    val onChange: (Double) -> Unit,
) : LinearLayout(context) {
    private val labelView: TextView = context.textView(label, 13f)
    private val valueView: TextView = context.textView("", 13f, true, Palette.PRIMARY).apply {
        gravity = Gravity.END
        minWidth = context.dpPx(64f)
    }
    val seekBar: SeekBar = SeekBar(context)
    private val steps: Int = ((max - min) / step).roundToInt().coerceAtLeast(1)
    private var suppress = false
    var value: Double = 0.0
        private set

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        val top = context.horizontalLayout()
        top.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        top.addView(labelView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(valueView)
        addView(top)
        seekBar.max = steps
        seekBar.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            context.dpPx(32f)
        )
        addView(seekBar)

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (suppress) return
                if (!fromUser) return
                val v = valueFromProgress(progress)
                applyValue(v, notify = true)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        setValueInternal(initial)
    }

    private fun valueFromProgress(progress: Int): Double {
        val raw = min + progress * step
        val clamped = raw.coerceIn(min, max)
        val factor = Math.pow(10.0, decimals.toDouble())
        return Math.round(clamped * factor) / factor
    }

    private fun progressFromValue(v: Double): Int {
        val p = ((v - min) / step).roundToInt().coerceIn(0, steps)
        return p
    }

    private fun setValueInternal(v: Double) {
        val clamped = v.coerceIn(min, max)
        val rounded = valueFromProgress(progressFromValue(clamped))
        value = rounded
        suppress = true
        seekBar.progress = progressFromValue(rounded)
        suppress = false
        updateValueText()
    }

    private fun applyValue(v: Double, notify: Boolean) {
        value = v
        updateValueText()
        if (notify) onChange(v)
    }

    private fun updateValueText() {
        valueView.text = String.format(Locale.US, "%.${decimals}f%s", value, suffix)
    }

    fun setLabelText(text: String) {
        labelView.text = text
    }

    /** 外部（如引擎更新）设置数值；用户正在拖动或输入时忽略。precise=true 时只按小数位取整，不吸附到步进。 */
    fun setValueExternal(v: Double, precise: Boolean = false) {
        if (seekBar.isPressed) return
        if (!precise) {
            if (abs(v - value) < step * 0.01) return
            setValueInternal(v)
            return
        }
        val clamped = v.coerceIn(min, max)
        val factor = Math.pow(10.0, decimals.toDouble())
        val rounded = Math.round(clamped * factor) / factor
        value = rounded
        suppress = true
        seekBar.progress = progressFromValue(clamped)
        suppress = false
        updateValueText()
    }

    /** 程序设置数值并按用户操作回调（用于“重置”按钮）。 */
    fun setValueAndNotify(v: Double) {
        setValueInternal(v)
        onChange(value)
    }

    fun setRangeExternal(newMin: Double, newMax: Double) {
        // 仅用于重建面板时，范围固定由构造函数提供
    }
}

/** 数字输入行（用于范围很大不适合滑动条的参数，如渐变速率）。 */
class EditNumberRow(
    context: Context,
    label: String,
    initial: Double,
    val suffix: String,
    private val decimals: Int = 2,
    val onChange: (Double) -> Unit,
) : LinearLayout(context) {
    private val edit: EditText
    private var suppress = false
    var value: Double = initial
        private set

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        addView(context.textView(label, 13f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        edit = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setText(formatValue(initial))
            setSelection(text.length)
            layoutParams = LinearLayout.LayoutParams(context.dpPx(90f), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        addView(edit)
        if (suffix.isNotEmpty()) addView(context.textView(suffix, 12f))
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (suppress) return
                val parsed = s?.toString()?.toDoubleOrNull() ?: return
                value = parsed
                onChange(parsed)
            }
        })
    }

    private fun formatValue(v: Double): String =
        String.format(Locale.US, "%.${decimals}f", v)

    fun setValueExternal(v: Double) {
        if (edit.hasFocus()) return
        if (abs(v - value) < 1e-9) return
        value = v
        suppress = true
        edit.setText(formatValue(v))
        suppress = false
    }
}

/** 复选框行。 */
class CheckRow(
    context: Context,
    label: String,
    initial: Boolean,
    val onChange: (Boolean) -> Unit,
) : CheckBox(context) {
    private var suppress = false

    init {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(Palette.TEXT)
        isChecked = initial
        setOnCheckedChangeListener { _, checked ->
            if (!suppress) onChange(checked)
        }
    }

    fun setCheckedExternal(checked: Boolean) {
        if (isChecked == checked) return
        suppress = true
        isChecked = checked
        suppress = false
    }
}

/** 圆角背景辅助。 */
fun Context.roundedBg(color: Int, cornerDp: Float = 6f): GradientDrawable {
    return GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = dpPx(cornerDp).toFloat()
    }
}

/** 带颜色的电极徽标（A/B/C/D）。 */
fun Context.channelBadge(letter: String, color: Int): TextView {
    return TextView(this).apply {
        text = letter
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTypeface(Typeface.DEFAULT_BOLD)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = roundedBg(color, 6f)
        layoutParams = LinearLayout.LayoutParams(dpPx(34f), dpPx(24f))
    }
}

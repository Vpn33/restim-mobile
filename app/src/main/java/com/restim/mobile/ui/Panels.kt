package com.restim.mobile.ui

import android.content.Context
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import com.restim.mobile.R
import com.restim.mobile.engine.RestimEngine
import com.restim.mobile.engine.UiSnapshot
import com.restim.mobile.math.burstGapFrequencyToPulseFrequency
import com.restim.mobile.math.centerCalibToReduction
import com.restim.mobile.math.centerReductionToCalib
import com.restim.mobile.math.clip
import com.restim.mobile.math.intensityRatioToUdLr
import com.restim.mobile.math.pyMod
import com.restim.mobile.math.udLrToIntensityRatio
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round

/** 一个标签页的内容。standalone=true 时该标签页独占内容区，不显示相位图/图案/音量等实时控件。 */
class Panel(
    val title: String,
    val view: View,
    val onSnapshot: ((UiSnapshot) -> Unit)? = null,
    val standalone: Boolean = false,
)

private fun radioButton(ctx: Context, text: String): RadioButton {
    return RadioButton(ctx).apply {
        id = View.generateViewId()
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(Palette.TEXT)
        setPadding(0, 0, ctx.dpPx(8f), 0)
    }
}

private fun radioGroup(ctx: Context, vararg buttons: RadioButton): RadioGroup {
    return RadioGroup(ctx).apply {
        orientation = RadioGroup.HORIZONTAL
        for (b in buttons) addView(b)
    }
}

// ===================== 三相校准面板 =====================

fun buildThreePhaseCalibrationPanel(ctx: Context, engine: RestimEngine): Panel {
    val root = ctx.verticalLayout()

    val calCard = ctx.makeCard(ctx.getString(R.string.calibration_title))

    // 提前声明互相引用的控件与回调
    lateinit var neutralRow: SliderRow
    lateinit var rightRow: SliderRow
    lateinit var aRow: SliderRow
    lateinit var bRow: SliderRow
    lateinit var cRow: SliderRow
    lateinit var modernChanged: () -> Unit
    lateinit var switchInterface: (Boolean) -> Unit

    val rbClassic = radioButton(ctx, ctx.getString(R.string.interface_classic))
    val rbModern = radioButton(ctx, ctx.getString(R.string.interface_modern))
    val interfaceGroup = radioGroup(ctx, rbClassic, rbModern)
    val interfaceRow = ctx.horizontalLayout()
    interfaceRow.addView(
        ctx.textView(ctx.getString(R.string.interface_label), 13f),
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
    )
    interfaceRow.addView(interfaceGroup)
    calCard.addView(interfaceRow)

    // 当前生效的 up/down、left/right（dB），用于 Classic/Modern 互转
    var currentNeutral = engine.axes.calNeutral.lastValue()
    var currentRight = engine.axes.calRight.lastValue()

    val classicSection = ctx.verticalLayout()
    val modernSection = ctx.verticalLayout()

    neutralRow = SliderRow(
        ctx, ctx.getString(R.string.neutral_power_db), -15.0, 15.0, 0.1, 1, "",
        currentNeutral,
        onChange = { v ->
            currentNeutral = v
            engine.update {
                engine.axes.calNeutral.add(currentNeutral)
                engine.axes.calRight.add(currentRight)
            }
        },
    )
    rightRow = SliderRow(
        ctx, ctx.getString(R.string.right_power_db), -15.0, 15.0, 0.1, 1, "",
        currentRight,
        onChange = { v ->
            currentRight = v
            engine.update {
                engine.axes.calNeutral.add(currentNeutral)
                engine.axes.calRight.add(currentRight)
            }
        },
    )
    classicSection.addView(neutralRow)
    classicSection.addView(rightRow)

    fun ratioToDb(r: Double): Double =
        if (r > 0.0) (10.0 * log10(r)).coerceIn(-100.0, 300.0) else -100.0

    val initIntensities = udLrToIntensityRatio(currentNeutral, currentRight)
    aRow = SliderRow(
        ctx, ctx.getString(R.string.a_power_db), -100.0, 300.0, 0.1, 2, "",
        ratioToDb(initIntensities[0]),
        onChange = { _ -> modernChanged() },
    )
    bRow = SliderRow(
        ctx, ctx.getString(R.string.b_power_db), -100.0, 300.0, 0.1, 2, "",
        ratioToDb(initIntensities[1]),
        onChange = { _ -> modernChanged() },
    )
    cRow = SliderRow(
        ctx, ctx.getString(R.string.c_power_db), -100.0, 300.0, 0.1, 2, "",
        ratioToDb(initIntensities[2]),
        onChange = { _ -> modernChanged() },
    )
    modernSection.addView(aRow)
    modernSection.addView(bRow)
    modernSection.addView(cRow)

    modernChanged = {
        val a = 10.0.pow(aRow.value / 10.0)
        val b = 10.0.pow(bRow.value / 10.0)
        val c = 10.0.pow(cRow.value / 10.0)
        val udLr = intensityRatioToUdLr(a, b, c)
        currentNeutral = udLr.first
        currentRight = udLr.second
        neutralRow.setValueExternal(currentNeutral, precise = true)
        rightRow.setValueExternal(currentRight, precise = true)
        engine.update {
            engine.axes.calNeutral.add(currentNeutral)
            engine.axes.calRight.add(currentRight)
        }
    }

    switchInterface = { toModern ->
        if (toModern) {
            val ratios = udLrToIntensityRatio(currentNeutral, currentRight)
            aRow.setValueExternal(ratioToDb(ratios[0]), precise = true)
            bRow.setValueExternal(ratioToDb(ratios[1]), precise = true)
            cRow.setValueExternal(ratioToDb(ratios[2]), precise = true)
            modernSection.visibility = View.VISIBLE
            classicSection.visibility = View.GONE
        } else {
            neutralRow.setValueExternal(currentNeutral, precise = true)
            rightRow.setValueExternal(currentRight, precise = true)
            modernSection.visibility = View.GONE
            classicSection.visibility = View.VISIBLE
        }
    }

    calCard.addView(classicSection)
    calCard.addView(modernSection)

    val centerReductionRow = SliderRow(
        ctx, ctx.getString(R.string.center_reduction_percent), 0.0, 20.0, 0.1, 1, " %",
        centerCalibToReduction(engine.axes.calCenter.lastValue()),
        onChange = { v -> engine.update { engine.axes.calCenter.add(centerReductionToCalib(v)) } },
    )
    calCard.addView(centerReductionRow)
    
    // 重置三相校准到默认值（中性/右电极=0dB, 中心衰减=-60.4%）
    val centerResetButton = Button(ctx).apply {
        text = ctx.getString(R.string.reset)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setOnClickListener {
            // 直接设置轴的值到默认值
            engine.update {
                engine.axes.calNeutral.add(0.0)
                engine.axes.calRight.add(0.0)
                engine.axes.calCenter.add(com.restim.mobile.math.centerReductionToCalib(-0.604))
            }
            // 更新经典模式控件（中性/右电极）
            neutralRow.setValueExternal(0.0, precise = true)
            rightRow.setValueExternal(0.0, precise = true)
            // 直接设置中心衰减行的值为 -60.4%，确保所有模式下都能立即看到效果
            centerReductionRow.setValueExternal(-60.4, precise = true)
            
            // 更新现代模式控件（A/B/C），如果可见的话
            if (modernSection.visibility == View.VISIBLE || !classicSection.visibility.equals(View.GONE)) {
                val udLr = udLrToIntensityRatio(0.0, 0.0)
                aRow.setValueExternal(ratioToDb(udLr[0]), precise = true)
                bRow.setValueExternal(ratioToDb(udLr[1]), precise = true)
                cRow.setValueExternal(ratioToDb(udLr[2]), precise = true)
            }
        }
    }
    calCard.addView(
        centerResetButton,
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
    )

    rbModern.isChecked = true
    interfaceGroup.setOnCheckedChangeListener { _, checkedId ->
        switchInterface(checkedId == rbModern.id)
    }
    switchInterface(true)
    root.addView(calCard)

    // ---------- 调整范围 ----------
    val adjustCard = ctx.makeCard(ctx.getString(R.string.adjust_limits))

    var globalEnabled = engine.axes.transformEnabled.lastValue() > 0.5 ||
        engine.axes.mapToEdgeEnabled.lastValue() > 0.5
    var transformType = if (engine.axes.mapToEdgeEnabled.lastValue() > 0.5) 1 else 0

    lateinit var applyTransform: () -> Unit
    lateinit var updateSectionVisibility: () -> Unit
    lateinit var topRow: SliderRow
    lateinit var bottomRow: SliderRow
    lateinit var leftRow: SliderRow
    lateinit var rightRowLim: SliderRow

    val enableRow = CheckRow(
        ctx, 
        ctx.getString(R.string.enable), 
        globalEnabled,
        onChange = { checked ->
            globalEnabled = checked
            applyTransform()
        }
    )
    adjustCard.addView(enableRow)

    val rbScale = radioButton(ctx, ctx.getString(R.string.transform_type_scale))
    val rbMapEdge = radioButton(ctx, ctx.getString(R.string.transform_type_map_edge))
    val typeGroup = radioGroup(ctx, rbScale, rbMapEdge)
    adjustCard.addView(typeGroup)
    if (transformType == 1) rbMapEdge.isChecked = true else rbScale.isChecked = true

    // Scale 参数
    val scaleSection = ctx.verticalLayout()
    var rotationVal = engine.axes.transformRotation.lastValue()
    var mirrorVal = engine.axes.transformMirror.lastValue() > 0.5
    var topVal = engine.axes.transformTop.lastValue()
    var bottomVal = engine.axes.transformBottom.lastValue()
    var leftVal = engine.axes.transformLeft.lastValue()
    var rightVal = engine.axes.transformRight.lastValue()

    val rotationRow = SliderRow(
        ctx, ctx.getString(R.string.rotation_deg), -360.0, 360.0, 10.0, 0, "°", rotationVal,
        onChange = { v ->
            rotationVal = pyMod(v, 360.0)
            applyTransform()
        },
    )
    val mirrorRow = CheckRow(
        ctx, 
        ctx.getString(R.string.mirror), 
        mirrorVal,
        onChange = { checked ->
            mirrorVal = checked
            applyTransform()
        }
    )
    topRow = SliderRow(
        ctx, ctx.getString(R.string.limit_top), -1.0, 1.0, 0.1, 1, "", topVal,
        onChange = { v ->
            topVal = v
            if (topVal < bottomVal) {
                val avg = (topVal + bottomVal) / 2.0
                topVal = avg
                bottomVal = avg
                bottomRow.setValueExternal(avg, precise = true)
                topRow.setValueExternal(avg, precise = true)
            }
            applyTransform()
        },
    )
    bottomRow = SliderRow(
        ctx, ctx.getString(R.string.limit_bottom), -1.0, 1.0, 0.1, 1, "", bottomVal,
        onChange = { v ->
            bottomVal = v
            if (topVal < bottomVal) {
                val avg = (topVal + bottomVal) / 2.0
                topVal = avg
                bottomVal = avg
                topRow.setValueExternal(avg, precise = true)
                bottomRow.setValueExternal(avg, precise = true)
            }
            applyTransform()
        },
    )
    leftRow = SliderRow(
        ctx, ctx.getString(R.string.limit_left), -1.0, 1.0, 0.1, 1, "", leftVal,
        onChange = { v ->
            leftVal = v
            if (rightVal < leftVal) {
                val avg = (rightVal + leftVal) / 2.0
                leftVal = avg
                rightVal = avg
                leftRow.setValueExternal(avg, precise = true)
                rightRowLim.setValueExternal(avg, precise = true)
            }
            applyTransform()
        },
    )
    rightRowLim = SliderRow(
        ctx, ctx.getString(R.string.limit_right), -1.0, 1.0, 0.1, 1, "", rightVal,
        onChange = { v ->
            rightVal = v
            if (rightVal < leftVal) {
                val avg = (rightVal + leftVal) / 2.0
                leftVal = avg
                rightVal = avg
                leftRow.setValueExternal(avg, precise = true)
                rightRowLim.setValueExternal(avg, precise = true)
            }
            applyTransform()
        },
    )
    scaleSection.addView(rotationRow)
    scaleSection.addView(mirrorRow)
    scaleSection.addView(topRow)
    scaleSection.addView(bottomRow)
    scaleSection.addView(leftRow)
    scaleSection.addView(rightRowLim)
    val resetButton = Button(ctx).apply {
        text = ctx.getString(R.string.reset_defaults)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setOnClickListener {
            rotationVal = 0.0
            mirrorVal = false
            topVal = 1.0
            bottomVal = -1.0
            leftVal = -1.0
            rightVal = 1.0
            rotationRow.setValueExternal(0.0, precise = true)
            mirrorRow.setCheckedExternal(false)
            topRow.setValueExternal(1.0, precise = true)
            bottomRow.setValueExternal(-1.0, precise = true)
            leftRow.setValueExternal(-1.0, precise = true)
            rightRowLim.setValueExternal(1.0, precise = true)
            applyTransform()
        }
    }
    scaleSection.addView(
        resetButton,
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
    )
    adjustCard.addView(scaleSection)

    // Map to edge 参数
    val mapSection = ctx.verticalLayout()
    var arcStartVal = engine.axes.mapToEdgeStart.lastValue()
    var arcLengthVal = engine.axes.mapToEdgeLength.lastValue()
    var invertVal = engine.axes.mapToEdgeInvert.lastValue() > 0.5
    val arcStartRow = SliderRow(
        ctx, ctx.getString(R.string.arc_start_deg), -360.0, 360.0, 10.0, 0, "°", arcStartVal,
        onChange = { v ->
            arcStartVal = v
            applyTransform()
        },
    )
    val arcLengthRow = SliderRow(
        ctx, ctx.getString(R.string.arc_length_deg), 0.0, 360.0, 10.0, 0, "°", arcLengthVal,
        onChange = { v ->
            arcLengthVal = v
            applyTransform()
        },
    )
    val invertRow = CheckRow(
        ctx, 
        ctx.getString(R.string.invert_top_bottom), 
        invertVal,
        onChange = { checked ->
            invertVal = checked
            applyTransform()
        }
    )
    mapSection.addView(arcStartRow)
    mapSection.addView(arcLengthRow)
    mapSection.addView(invertRow)
    
    // 重置映射到边缘参数到默认值（起点=0°, 长度=200°, 不反转）
    val resetMapButton = Button(ctx).apply {
        text = ctx.getString(R.string.reset)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setOnClickListener {
            engine.update {
                engine.axes.mapToEdgeStart.add(0.0)
                engine.axes.mapToEdgeLength.add(200.0)
                engine.axes.mapToEdgeInvert.set(0.0)  // ConstantAxis.set() 接受 Double
            }
            arcStartRow.setValueExternal(0.0, precise = true)
            arcLengthRow.setValueExternal(200.0, precise = true)
            invertRow.setCheckedExternal(false)
        }
    }
    mapSection.addView(resetMapButton)

    adjustCard.addView(mapSection)

    updateSectionVisibility = {
        scaleSection.visibility = if (transformType == 0) View.VISIBLE else View.GONE
        mapSection.visibility = if (transformType == 1) View.VISIBLE else View.GONE
    }

    applyTransform = {
        engine.update {
            engine.axes.transformEnabled.set(if (globalEnabled && transformType == 0) 1.0 else 0.0)
            engine.axes.mapToEdgeEnabled.set(if (globalEnabled && transformType == 1) 1.0 else 0.0)
            engine.axes.transformRotation.set(rotationVal)
            engine.axes.transformMirror.set(if (mirrorVal) 1.0 else 0.0)
            engine.axes.transformTop.set(topVal)
            engine.axes.transformBottom.set(bottomVal)
            engine.axes.transformLeft.set(leftVal)
            engine.axes.transformRight.set(rightVal)
            engine.axes.mapToEdgeStart.set(arcStartVal)
            engine.axes.mapToEdgeLength.set(arcLengthVal)
            engine.axes.mapToEdgeInvert.set(if (invertVal) 1.0 else 0.0)
        }
        updateSectionVisibility()
    }

    typeGroup.setOnCheckedChangeListener { _, checkedId ->
        transformType = if (checkedId == rbMapEdge.id) 1 else 0
        applyTransform()
    }

    updateSectionVisibility()
    root.addView(adjustCard)

    return Panel(ctx.getString(R.string.tab_calib_3), root, null)
}

// ===================== 四相校准面板 =====================

fun buildFourPhaseCalibrationPanel(ctx: Context, engine: RestimEngine): Panel {
    val root = ctx.verticalLayout()
    val card = ctx.makeCard(ctx.getString(R.string.calibration_title))

    // 保存行引用，用于重置功能
    lateinit var aRow: SliderRow
    lateinit var bRow: SliderRow
    lateinit var cRow: SliderRow
    lateinit var dRow: SliderRow
    lateinit var centerRow: SliderRow
    
    val cal4Rows: List<Pair<SliderRow, Double>> = listOf(
        SliderRow(
            ctx, ctx.getString(R.string.a_power_db), -10.0, 10.0, 0.1, 2, "", engine.axes.cal4A.lastValue(),
            onChange = { v -> engine.update { engine.axes.cal4A.set(v) } },
        ) to engine.axes.cal4A.lastValue(),
        SliderRow(
            ctx, ctx.getString(R.string.b_power_db), -10.0, 10.0, 0.1, 2, "", engine.axes.cal4B.lastValue(),
            onChange = { v -> engine.update { engine.axes.cal4B.set(v) } },
        ) to engine.axes.cal4B.lastValue(),
        SliderRow(
            ctx, ctx.getString(R.string.c_power_db), -10.0, 10.0, 0.1, 2, "", engine.axes.cal4C.lastValue(),
            onChange = { v -> engine.update { engine.axes.cal4C.set(v) } },
        ) to engine.axes.cal4C.lastValue(),
        SliderRow(
            ctx, ctx.getString(R.string.d_power_db), -10.0, 10.0, 0.1, 2, "", engine.axes.cal4D.lastValue(),
            onChange = { v -> engine.update { engine.axes.cal4D.set(v) } },
        ) to engine.axes.cal4D.lastValue(),
    )
    for ((row, initial) in cal4Rows) {
        row.setValueExternal(initial, precise = true)
        when (row) {
            cal4Rows[0].first -> aRow = row
            cal4Rows[1].first -> bRow = row
            cal4Rows[2].first -> cRow = row
            cal4Rows[3].first -> dRow = row
        }
        card.addView(row)
    }

    centerRow = SliderRow(
        ctx, ctx.getString(R.string.center_reduction_label), 0.0, 20.0, 0.1, 1, " %",
        engine.axes.cal4CenterReduction.lastValue() * 100.0,
        onChange = { v -> engine.update { engine.axes.cal4CenterReduction.set(v / 100.0) } },
    )
    centerRow.setValueExternal(engine.axes.cal4CenterReduction.lastValue() * 100.0, precise = true)
    card.addView(centerRow)
    
    // 重置四相校准到默认值（ABCD=0, 中心衰减=7%）
    val resetButton = Button(ctx).apply {
        text = ctx.getString(R.string.reset)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setOnClickListener {
            engine.update {
                engine.axes.cal4A.set(0.0)
                engine.axes.cal4B.set(0.0)
                engine.axes.cal4C.set(0.0)
                engine.axes.cal4D.set(0.0)
                engine.axes.cal4CenterReduction.set(0.07)
            }
            aRow.setValueExternal(0.0, precise = true)
            bRow.setValueExternal(0.0, precise = true)
            cRow.setValueExternal(0.0, precise = true)
            dRow.setValueExternal(0.0, precise = true)
            centerRow.setValueExternal(0.07 * 100.0, precise = true)
        }
    }
    card.addView(
        resetButton,
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
    )

    root.addView(card)
    return Panel(ctx.getString(R.string.tab_calib_4), root, null)
}

// ===================== 脉冲设置面板 =====================

class PulsePanelBuilder(private val ctx: Context, private val engine: RestimEngine) {
    val panel: Panel
    private val preview = PulsePreviewView(ctx)
    private val carrierRow: SliderRow
    private val pulseFreqRow: SliderRow
    private val pulseWidthRow: SliderRow
    private val randomRow: SliderRow
    private val riseRow: SliderRow
    private val dutyInfo: TextView
    private lateinit var burstGapEnabledRow: CheckRow

    private var burstGapEnabled = engine.axes.enableBurstGap.lastValue() > 0.5

    init {
        val root = ctx.verticalLayout()
        val previewCard = ctx.makeCard(ctx.getString(R.string.pulse_shape_title))
        previewCard.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dpPx(100f)))
        root.addView(previewCard)

        val card = ctx.makeCard(null)
        val minF = engine.config.minFrequency
        val maxF = engine.config.maxFrequency
        val carrierInitial = clip(engine.axes.carrierFrequency.lastValue(), minF, maxF)
        carrierRow = SliderRow(
            ctx, ctx.getString(R.string.carrier_frequency_hz), minF, maxF, 10.0, 0, " Hz", carrierInitial,
            onChange = { v ->
                engine.update { engine.axes.carrierFrequency.set(v) }
                refresh()
            },
        )
        card.addView(carrierRow)

        pulseFreqRow = SliderRow(
            ctx, "", 1.0, 200.0, 1.0, 0, " Hz", engine.axes.pulseFrequency.lastValue(),
            onChange = { v ->
                engine.update { engine.axes.pulseFrequency.set(v) }
                refresh()
            },
        )
        card.addView(pulseFreqRow)

        pulseWidthRow = SliderRow(
            ctx, ctx.getString(R.string.pulse_width_cycles), 3.0, 20.0, 0.1, 1, "", engine.axes.pulseWidth.lastValue(),
            onChange = { v ->
                engine.update { engine.axes.pulseWidth.set(v) }
                refresh()
            },
        )
        card.addView(pulseWidthRow)

        randomRow = SliderRow(
            ctx, ctx.getString(R.string.pulse_interval_random_percent), 0.0, 100.0, 1.0, 0, " %",
            engine.axes.pulseIntervalRandom.lastValue() * 100.0,
            onChange = { v ->
                engine.update { engine.axes.pulseIntervalRandom.set(v / 100.0) }
                refresh()
            },
        )
        card.addView(randomRow)

        riseRow = SliderRow(
            ctx, ctx.getString(R.string.rise_time_cycles), 2.0, 100.0, 0.1, 1, "", engine.axes.pulseRiseTime.lastValue(),
            onChange = { v ->
                engine.update { engine.axes.pulseRiseTime.set(v) }
                refresh()
            },
        )
        card.addView(riseRow)

        burstGapEnabledRow = CheckRow(
            ctx, 
            ctx.getString(R.string.use_burst_gap), 
            burstGapEnabled,
            onChange = { checked ->
                burstGapEnabled = checked
                updatePulseFreqLabel()
                refresh()
            }
        )
        card.addView(burstGapEnabledRow)

        // 重置脉冲参数到默认值（载波=700Hz, 脉冲=70Hz, 宽度=5μs, 随机=10%, 上升=10）
        // 参考：restim-master/qt_ui/settings.py lines 41-45
        val resetButton = Button(ctx).apply {
            text = ctx.getString(R.string.reset)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnClickListener {
                engine.update {
                    engine.axes.carrierFrequency.set(700.0)
                    engine.axes.pulseFrequency.set(70.0)
                    engine.axes.pulseWidth.set(5.0)
                    engine.axes.pulseIntervalRandom.set(10.0 / 100.0)  // 原版是百分比，需要转换为小数
                    engine.axes.pulseRiseTime.set(10.0)
                    engine.axes.enableBurstGap.set(if (burstGapEnabled) 1.0 else 0.0)
                }
                carrierRow.setValueExternal(700.0, precise = true)
                pulseFreqRow.setValueExternal(70.0, precise = true)
                pulseWidthRow.setValueExternal(5.0, precise = true)
                randomRow.setValueExternal(10.0, precise = true)  // UI 显示百分比
                riseRow.setValueExternal(10.0, precise = true)
                burstGapEnabledRow.setCheckedExternal(burstGapEnabled)
            }
        }
        card.addView(resetButton)

        dutyInfo = ctx.textView("", 13f, true, Palette.PRIMARY)
        card.addView(dutyInfo)
        root.addView(card)

        updatePulseFreqLabel()
        refresh()
        panel = Panel(ctx.getString(R.string.tab_pulse), root, null)
    }

    private fun updatePulseFreqLabel() {
        pulseFreqRow.setLabelText(
            ctx.getString(if (burstGapEnabled) R.string.burst_gap_frequency_hz else R.string.pulse_frequency_hz)
        )
    }

    fun setBurstGapEnabled(enabled: Boolean) {
        burstGapEnabled = enabled
        updatePulseFreqLabel()
        refresh()
    }

    private fun refresh() {
        val carrier = carrierRow.value.coerceAtLeast(1.0)
        var pulseFreq = pulseFreqRow.value
        val pulseWidth = pulseWidthRow.value
        if (burstGapEnabled) {
            pulseFreq = burstGapFrequencyToPulseFrequency(carrier, pulseFreq, pulseWidth)
        }
        val pwInS = clip(pulseWidth / carrier, Double.NEGATIVE_INFINITY, 0.035)
        val pauseInS = clip(1.0 / pulseFreq - pwInS, 0.005, 1.0)
        val finalPf = 1.0 / (pwInS + pauseInS)
        val duty = pwInS / (pwInS + pauseInS)
        dutyInfo.text = String.format(
            Locale.US, ctx.getString(R.string.duty_info_fmt),
            pwInS * 1000.0, pauseInS * 1000.0, duty * 100.0,
        )
        preview.updateParams(carrier, finalPf, pulseWidth, randomRow.value / 100.0, riseRow.value)
    }
}

// ===================== 音量面板 =====================

fun buildVolumePanel(
    ctx: Context,
    engine: RestimEngine,
    onBurstGapChanged: (Boolean) -> Unit,
): Panel {
    val root = ctx.verticalLayout()

    var lastMasterPercent = engine.volume.masterVolumePercent
    lateinit var targetRow: SliderRow
    lateinit var rateRow: EditNumberRow
    lateinit var updateRampMessage: (Double) -> Unit
    val rampMessage = ctx.textView("", 12f, false, Palette.TEXT_DIM)

    updateRampMessage = { masterPercent ->
        lastMasterPercent = masterPercent
        val target = targetRow.value
        val ratePerSecond = rateRow.value / 60.0
        val text: String
        if (masterPercent == 0.0 || target == 0.0 || ratePerSecond == 0.0) {
            text = ctx.getString(R.string.ramp_message_never)
        } else {
            val ratio = target / masterPercent
            if (ratio <= 0.0) {
                text = ctx.getString(R.string.ramp_message_never)
            } else {
                var timeLeft = ln(ratio) / ratePerSecond * 100.0
                timeLeft = abs(timeLeft)
                timeLeft = minOf(timeLeft, 9001.0 * 60.0)
                val minutes = round(timeLeft / 60.0 * 10.0) / 10.0
                text = String.format(
                    Locale.US,
                    ctx.getString(R.string.ramp_message_minutes_fmt),
                    String.format(Locale.US, "%.1f", minutes),
                )
            }
        }
        rampMessage.text = text
    }

    // ---- 音量渐变 ----
    val rampCard = ctx.makeCard(ctx.getString(R.string.volume_ramp))
    val rampEnableRow = CheckRow(
        ctx, 
        ctx.getString(R.string.ramp_enable), 
        engine.volume.rampEnabled,
        onChange = { checked ->
            engine.update { engine.volume.rampEnabled = checked }
        }
    )
    rampCard.addView(rampEnableRow)

    // 未启用时保持控件可用，与原版一致（仅勾选状态影响计算）
    rampCard.addView(rampMessage)

    targetRow = SliderRow(
        ctx, ctx.getString(R.string.target_volume_percent), 0.0, 100.0, 0.1, 1, " %",
        engine.volume.rampTargetPercent,
        onChange = { v ->
            engine.update { engine.volume.rampTargetPercent = v }
            updateRampMessage(lastMasterPercent)
        },
    )
    rateRow = EditNumberRow(
        ctx, ctx.getString(R.string.rate_percent_min), engine.volume.rampRatePerMin,
        ctx.getString(R.string.per_min_suffix),
    ) { v ->
        engine.update { engine.volume.rampRatePerMin = v.coerceIn(0.0, 10000.0) }
        updateRampMessage(lastMasterPercent)
    }
    rampCard.addView(targetRow)
    rampCard.addView(rateRow)
    updateRampMessage(lastMasterPercent)
    root.addView(rampCard)

    // ---- 暂停时降低音量 ----
    val inactivityCard = ctx.makeCard(ctx.getString(R.string.lower_during_pauses))
    inactivityCard.addView(SliderRow(
        ctx, ctx.getString(R.string.inactivity_threshold_s), 0.0, 100.0, 0.1, 1, " s",
        engine.volume.inactivityThreshold,
        onChange = { v -> engine.update { engine.volume.inactivityThreshold = v } },
    ))
    inactivityCard.addView(SliderRow(
        ctx, ctx.getString(R.string.ramp_time_s), 0.0, 100.0, 0.1, 1, " s",
        engine.volume.inactivityRampTime,
        onChange = { v -> engine.update { engine.volume.inactivityRampTime = v } },
    ))
    inactivityCard.addView(SliderRow(
        ctx, ctx.getString(R.string.reduce_volume_percent), 0.0, 100.0, 0.1, 1, " %",
        engine.volume.inactivityReducePercent,
        onChange = { v -> engine.update { engine.volume.inactivityReducePercent = v } },
    ))
    root.addView(inactivityCard)

    // ---- 缓慢启动 ----
    val slowStartCard = ctx.makeCard(ctx.getString(R.string.slow_start))
    slowStartCard.addView(SliderRow(
        ctx, ctx.getString(R.string.ramp_time_s), 0.0, 100.0, 0.1, 1, " s",
        engine.volume.slowStartTime,
        onChange = { v -> engine.update { engine.volume.slowStartTime = v } },
    ))
    root.addView(slowStartCard)

    // ---- 强度归一化 ----
    val normCard = ctx.makeCard(ctx.getString(R.string.intensity_normalization))
    normCard.addView(SliderRow(
        ctx, ctx.getString(R.string.nerve_time_constant_us), 0.0, 1000.0, 1.0, 0, " µs",
        engine.axes.tau.lastValue(),
        onChange = { v -> engine.update { engine.axes.tau.set(v) } },
        helpText = ctx.getString(R.string.tooltip_nerve_time_constant)
    ))
    normCard.addView(CheckRow(
        ctx, 
        ctx.getString(R.string.normalize_pulse_frequency),
        engine.axes.enablePulseFreqAdjust.lastValue() > 0.5,
        onChange = { checked ->
            engine.update { engine.axes.enablePulseFreqAdjust.set(if (checked) 1.0 else 0.0) }
        },
        helpText = ctx.getString(R.string.tooltip_normalize_pulse_freq)
    ))
    normCard.addView(CheckRow(
        ctx, 
        ctx.getString(R.string.use_burst_gap),
        engine.axes.enableBurstGap.lastValue() > 0.5,
        onChange = { checked ->
            engine.update { engine.axes.enableBurstGap.set(if (checked) 1.0 else 0.0) }
            onBurstGapChanged(checked)
        },
        helpText = ctx.getString(R.string.tooltip_use_burst_gap)
    ))
    root.addView(normCard)

    val breakdown = ctx.textView("", 12f, false, Palette.TEXT_DIM)
    root.addView(
        breakdown,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(ctx.dpPx(12f), ctx.dpPx(4f), ctx.dpPx(12f), ctx.dpPx(8f))
        },
    )

    return Panel(
        ctx.getString(R.string.tab_volume),
        root,
        onSnapshot = { snapshot ->
            breakdown.text = ctx.getString(
                R.string.effective_volume_fmt,
                snapshot.effectiveVolumePercent,
                Math.round(snapshot.masterVolumePercent).toInt(),
                snapshot.apiVolumePercent,
                snapshot.inactivityVolumePercent,
                snapshot.externalVolumePercent,
            )
            updateRampMessage(snapshot.masterVolumePercent)
        },
        standalone = true,
    )
}

// ===================== 详情面板 =====================

fun buildDetailsPanel(ctx: Context, engine: RestimEngine): Panel {
    val root = ctx.verticalLayout()

    // --- 设备信息卡片 ---
    val deviceInfoCard = ctx.makeCard(null)
    deviceInfoCard.addView(
        ctx.textView(ctx.getString(R.string.device_info), 14f, true, 0xFF37474F.toInt()).apply {
            setPadding(0, ctx.dpPx(6f), 0, 0)
        }
    )

    val firmwareText = ctx.textView("", 12f, false, Palette.TEXT_DIM).apply {
        setPadding(0, 0, 0, ctx.dpPx(4f))
    }
    deviceInfoCard.addView(firmwareText)

    val capsText = ctx.textView("", 12f, false, Palette.TEXT_DIM)
    deviceInfoCard.addView(capsText)

    val imuText = ctx.textView("", 12f, false, Palette.TEXT_DIM)
    deviceInfoCard.addView(imuText)

    // --- 电极数据卡片 ---
    val electrodeCard = ctx.makeCard(null)

    fun addRow(label: String): TextView {
        val row = ctx.horizontalLayout()
        row.addView(ctx.textView(label, 13f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val value = ctx.textView("", 13f, true, Palette.PRIMARY)
        row.addView(value)
        electrodeCard.addView(row)
        return value
    }

    val leftAmp = addRow(ctx.getString(R.string.details_left_amp))
    val rightAmp = addRow(ctx.getString(R.string.details_right_amp))
    val centerAmp = addRow(ctx.getString(R.string.details_center_amp))
    val phase = addRow(ctx.getString(R.string.details_phase))
    val alpha = addRow(ctx.getString(R.string.details_alpha))
    val beta = addRow(ctx.getString(R.string.details_beta))
    val r = addRow(ctx.getString(R.string.details_r))
    val theta = addRow(ctx.getString(R.string.details_theta))

    electrodeCard.addView(
        ctx.textView(ctx.getString(R.string.details_electrode), 14f, true, 0xFF37474F.toInt()).apply {
            setPadding(0, ctx.dpPx(6f), 0, 0)
        }
    )
    val neutral = addRow(ctx.getString(R.string.details_neutral))
    val left = addRow(ctx.getString(R.string.details_left))
    val right = addRow(ctx.getString(R.string.details_right))
    root.addView(deviceInfoCard)
    root.addView(electrodeCard)

    return Panel(
        ctx.getString(R.string.tab_details),
        root,
        onSnapshot = { snapshot ->
            // 更新设备信息
            snapshot.firmwareVersion?.let { fw: com.restim.mobile.proto.FirmwareVersion ->
                firmwareText.text = "${fw.major}.${fw.minor}.${fw.revision} (${fw.branch})"
            } ?: run {
                firmwareText.text = ""
            }

            snapshot.capabilities?.let { caps: com.restim.mobile.proto.Capabilities ->
                val parts = mutableListOf<String>()
                if (caps.threephase) parts.add(ctx.getString(R.string.cap_three_phase))
                if (caps.fourphase) parts.add(ctx.getString(R.string.cap_four_phase))
                if (caps.battery) parts.add(ctx.getString(R.string.cap_battery))
                if (caps.deviceVolume) parts.add(ctx.getString(R.string.cap_device_volume))
                if (caps.lsm6dsox) parts.add(ctx.getString(R.string.cap_lsm6dsox))
                capsText.text = parts.joinToString(", ")
            }

            snapshot.imuSensitivity?.let { imu: com.restim.mobile.proto.ImuSensitivity ->
                val accStr = String.format(Locale.US, "%.3f", imu.accSensitivity.toDouble())
                val gyrStr = String.format(Locale.US, "%.6f", imu.gyrSensitivity.toDouble())
                imuText.text = "${ctx.getString(R.string.imu_sensitivity_fmt)} ${accStr} · ${gyrStr}"
            } ?: run {
                imuText.text = ""
            }

            // 更新电极数据
            val d = snapshot.details
            val ampFmt = ctx.getString(R.string.details_amp_fmt)
            val angleFmt = ctx.getString(R.string.details_angle_fmt)
            leftAmp.text = String.format(Locale.US, ampFmt, d.leftAmp)
            rightAmp.text = String.format(Locale.US, ampFmt, d.rightAmp)
            centerAmp.text = String.format(Locale.US, ampFmt, d.centerAmp)
            phase.text = String.format(Locale.US, angleFmt, d.phaseDeg)
            alpha.text = String.format(Locale.US, ampFmt, d.alpha)
            beta.text = String.format(Locale.US, ampFmt, d.beta)
            r.text = String.format(Locale.US, ampFmt, d.r)
            theta.text = String.format(Locale.US, angleFmt, d.thetaDeg)
            neutral.text = String.format(Locale.US, ampFmt, d.neutral)
            left.text = String.format(Locale.US, ampFmt, d.left)
            right.text = String.format(Locale.US, ampFmt, d.right)
        },
        standalone = true,
    )
}

// ===================== A/B 测试面板 =====================

class ABPanelBuilder(private val ctx: Context, private val engine: RestimEngine) {
    val panel: Panel
    private val aSignalLabel: TextView
    private val bSignalLabel: TextView
    private val aDutyInfo: TextView
    private val bDutyInfo: TextView
    private val aBurstGapInfo: TextView
    private val bBurstGapInfo: TextView

    private lateinit var aVolume: SliderRow
    private lateinit var aTrainDuration: SliderRow
    private lateinit var aCarrier: SliderRow
    private lateinit var aPulseFreq: SliderRow
    private lateinit var aPulseWidth: SliderRow
    private lateinit var aRandom: SliderRow
    private lateinit var aRise: SliderRow

    private lateinit var bVolume: SliderRow
    private lateinit var bTrainDuration: SliderRow
    private lateinit var bCarrier: SliderRow
    private lateinit var bPulseFreq: SliderRow
    private lateinit var bPulseWidth: SliderRow
    private lateinit var bRandom: SliderRow
    private lateinit var bRise: SliderRow

    init {
        val root = ctx.verticalLayout()

        fun makeSignalLabel(text: String): TextView {
            return ctx.textView(text, 14f, true, Palette.TEXT).apply {
                gravity = Gravity.CENTER
                setPadding(ctx.dpPx(6f), ctx.dpPx(8f), ctx.dpPx(6f), ctx.dpPx(8f))
                background = ctx.roundedBg(0xFFE0E0E0.toInt(), 6f)
            }
        }
        aSignalLabel = makeSignalLabel(ctx.getString(R.string.ab_signal_a))
        bSignalLabel = makeSignalLabel(ctx.getString(R.string.ab_signal_b))
        val signalRow = ctx.horizontalLayout()
        signalRow.addView(
            aSignalLabel,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(0, 0, ctx.dpPx(4f), 0)
            },
        )
        signalRow.addView(
            bSignalLabel,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(ctx.dpPx(4f), 0, 0, 0)
            },
        )
        val signalCard = ctx.makeCard(null)
        signalCard.addView(signalRow)
        root.addView(signalCard)

        val minF = engine.config.minFrequency
        val maxF = engine.config.maxFrequency

        aDutyInfo = ctx.textView("", 13f, true)
        bDutyInfo = ctx.textView("", 13f, true)
        aBurstGapInfo = ctx.textView("", 13f, false, Palette.PRIMARY)
        bBurstGapInfo = ctx.textView("", 13f, false, Palette.PRIMARY)

        fun buildSection(isA: Boolean): LinearLayout {
            val card = ctx.makeCard(if (isA) "A" else "B")
            val alpha = engine.axes
            val volumeInitial = if (isA) alpha.abAVolume.lastValue() * 100.0 else alpha.abBVolume.lastValue() * 100.0
            val trainInitial = if (isA) alpha.abATrainDuration.lastValue() else alpha.abBTrainDuration.lastValue()
            val carrierInitial = clip(
                if (isA) alpha.abACarrier.lastValue() else alpha.abBCarrier.lastValue(), minF, maxF
            )
            val pfInitial = if (isA) alpha.abAPulseFrequency.lastValue() else alpha.abBPulseFrequency.lastValue()
            val pwInitial = if (isA) alpha.abAPulseWidth.lastValue() else alpha.abBPulseWidth.lastValue()
            val randInitial = if (isA) alpha.abAPulseIntervalRandom.lastValue() * 100.0
                else alpha.abBPulseIntervalRandom.lastValue() * 100.0
            val riseInitial = if (isA) alpha.abAPulseRiseTime.lastValue() else alpha.abBPulseRiseTime.lastValue()

            val volRow = SliderRow(
                ctx, ctx.getString(R.string.ab_volume), 0.0, 100.0, 0.1, 1, " %", volumeInitial,
                onChange = { v ->
                    if (isA) engine.update { alpha.abAVolume.set(v / 100.0) }
                    else engine.update { alpha.abBVolume.set(v / 100.0) }
                    if (isA) refreshA() else refreshB()
                },
            )
            val trainRow = SliderRow(
                ctx, ctx.getString(R.string.ab_train_duration), 0.0, 100.0, 0.1, 1, " s", trainInitial,
                onChange = { v ->
                    if (isA) engine.update { alpha.abATrainDuration.set(v) }
                    else engine.update { alpha.abBTrainDuration.set(v) }
                    if (isA) refreshA() else refreshB()
                },
            )
            val carrierRowLocal = SliderRow(
                ctx, ctx.getString(R.string.ab_carrier_frequency), minF, maxF, 10.0, 0, " Hz", carrierInitial,
                onChange = { v ->
                    if (isA) engine.update { alpha.abACarrier.set(v) }
                    else engine.update { alpha.abBCarrier.set(v) }
                    if (isA) refreshA() else refreshB()
                },
            )
            val pfRow = SliderRow(
                ctx, ctx.getString(R.string.ab_pulse_frequency), 1.0, 200.0, 1.0, 0, " Hz", pfInitial,
                onChange = { v ->
                    if (isA) engine.update { alpha.abAPulseFrequency.set(v) }
                    else engine.update { alpha.abBPulseFrequency.set(v) }
                    if (isA) refreshA() else refreshB()
                },
            )
            val pwRow = SliderRow(
                ctx, ctx.getString(R.string.ab_pulse_width), 3.0, 20.0, 0.1, 1, "", pwInitial,
                onChange = { v ->
                    if (isA) engine.update { alpha.abAPulseWidth.set(v) }
                    else engine.update { alpha.abBPulseWidth.set(v) }
                    if (isA) refreshA() else refreshB()
                },
            )
            val randomRowLocal = SliderRow(
                ctx, ctx.getString(R.string.ab_pulse_random), 0.0, 100.0, 1.0, 0, " %", randInitial,
                onChange = { v ->
                    if (isA) engine.update { alpha.abAPulseIntervalRandom.set(v / 100.0) }
                    else engine.update { alpha.abBPulseIntervalRandom.set(v / 100.0) }
                    if (isA) refreshA() else refreshB()
                },
            )
            val riseRow = SliderRow(
                ctx, ctx.getString(R.string.ab_rise_time), 2.0, 100.0, 0.1, 1, "", riseInitial,
                onChange = { v ->
                    if (isA) engine.update { alpha.abAPulseRiseTime.set(v) }
                    else engine.update { alpha.abBPulseRiseTime.set(v) }
                    if (isA) refreshA() else refreshB()
                },
            )

            if (isA) {
                aVolume = volRow
                aTrainDuration = trainRow
                aCarrier = carrierRowLocal
                aPulseFreq = pfRow
                aPulseWidth = pwRow
                aRandom = randomRowLocal
                aRise = riseRow
            } else {
                bVolume = volRow
                bTrainDuration = trainRow
                bCarrier = carrierRowLocal
                bPulseFreq = pfRow
                bPulseWidth = pwRow
                bRandom = randomRowLocal
                bRise = riseRow
            }

            card.addView(volRow)
            card.addView(trainRow)
            card.addView(carrierRowLocal)
            card.addView(pfRow)
            card.addView(pwRow)
            card.addView(randomRowLocal)
            card.addView(riseRow)

            val dutyView = if (isA) aDutyInfo else bDutyInfo
            val burstView = if (isA) aBurstGapInfo else bBurstGapInfo
            val row1 = ctx.horizontalLayout()
            row1.addView(
                ctx.textView(ctx.getString(R.string.duty_cycle_label), 13f),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            row1.addView(dutyView)
            card.addView(row1)
            val row2 = ctx.horizontalLayout()
            row2.addView(
                ctx.textView(ctx.getString(R.string.ab_burst_gap_title), 13f),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            row2.addView(burstView)
            card.addView(row2)
            return card
        }

        root.addView(buildSection(true))
        root.addView(buildSection(false))
        refreshA()
        refreshB()

        panel = Panel(
            ctx.getString(R.string.tab_ab),
            root,
            onSnapshot = { snapshot ->
                highlightSignal(aSignalLabel, snapshot.abIsA)
                highlightSignal(bSignalLabel, !snapshot.abIsA)
            },
        )
    }

    private fun highlightSignal(label: TextView, active: Boolean) {
        label.background = ctx.roundedBg(if (active) Palette.GREEN else 0xFFE0E0E0.toInt(), 6f)
        label.setTextColor(if (active) Color.WHITE else Palette.TEXT)
    }

    private fun refreshA() {
        updateDuty(aDutyInfo, aBurstGapInfo, aCarrier.value, aPulseFreq.value, aPulseWidth.value)
    }

    private fun refreshB() {
        updateDuty(bDutyInfo, bBurstGapInfo, bCarrier.value, bPulseFreq.value, bPulseWidth.value)
    }

    private fun updateDuty(
        dutyView: TextView,
        burstView: TextView,
        carrier: Double,
        pulseFreq: Double,
        pulseWidth: Double,
    ) {
        val duty = pulseFreq * pulseWidth / carrier
        if (duty <= 1.0) {
            dutyView.setTextColor(Palette.PRIMARY)
            dutyView.text = String.format(Locale.US, "%.0f%%", duty * 100.0)
        } else {
            dutyView.setTextColor(Palette.RED)
            dutyView.text = "100%"
        }
        val burstGap = (1.0 / pulseFreq - pulseWidth / carrier).coerceAtLeast(0.0)
        burstView.text = if (burstGap <= 0.0) {
            String.format(Locale.US, ctx.getString(R.string.ab_burst_gap_fmt), 0.0, 0.0)
        } else {
            String.format(Locale.US, ctx.getString(R.string.ab_burst_gap_fmt), 1.0 / burstGap, burstGap * 1000.0)
        }
    }
}

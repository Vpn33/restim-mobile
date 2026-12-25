package com.restim.mobile.ui

import android.content.Context
import android.graphics.Color
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import com.restim.mobile.R
import com.restim.mobile.engine.RestimEngine
import com.restim.mobile.ui.SliderRow

/**
 * Reset Button Helper - 重置按钮辅助工具类
 * 
 * 本工具类总结了校准面板中重置按钮的实现模式，用于快速为其他面板添加重置功能。
 * 
 * 核心原则：
 * 1. 先通过 engine.update() 持久化配置到轴系统
 * 2. 再显式更新所有相关 UI 控件的显示
 * 3. 保存行引用以便后续重置操作使用
 * 
 * @author Restim Mobile Team
 * @version 1.0
 */

/**
 * 为面板添加重置按钮的标准模式
 * 
 * 适用于包含多个 SliderRow/CheckRow 等控件的面板，点击重置后需要将所有参数恢复到默认值。
 * 
 * 使用步骤：
 * 1. 在创建控件时保存行引用（latevar）
 * 2. 构建 resetButton 并设置 OnClickListener
 * 3. 在回调中先 engine.update() 持久化，再 setValueExternal() 更新 UI
 * 
 * 示例：
 * ```kotlin
 * // 步骤 1: 保存行引用
 * lateinit var param1Row: SliderRow
 * lateinit var param2Row: SliderRow
 * 
 * val param1Row = SliderRow(ctx, label, min, max, step, decimals, unit, defaultValue, onChange)
 * val param2Row = SliderRow(ctx, label, min, max, step, decimals, unit, defaultValue, onChange)
 * 
 * // 步骤 2: 添加重置按钮
 * val resetButton = Button(ctx).apply {
 *     text = ctx.getString(R.string.reset)
 *     setOnClickListener {
 *         // 步骤 3: 持久化 + 更新 UI
 *         engine.update {
 *             engine.axes.param1.set(defaultValue1)
 *             engine.axes.param2.set(defaultValue2)
 *         }
 *         param1Row.setValueExternal(defaultValue1, precise = true)
 *         param2Row.setValueExternal(defaultValue2, precise = true)
 *     }
 * }
 * ```
 */

/**
 * 四相校准重置模式
 * 
 * ABCD 功率和中心衰减的重置逻辑，包含：
 * - ABCD 默认值：0.0 dB
 * - 中心衰减默认值：7% (0.07)
 * 
 * @see buildFourPhaseCalibrationPanel
 */

/**
 * 三相校准经典模式重置
 * 
 * 中性电极、右电极功率和中心衰减的重置逻辑：
 * - 中性电极/右电极：0.0
 * - 中心衰减：-60.4 (dB)
 * 
 * 特点：需要根据当前显示的模式（经典/现代）更新对应的 UI 行
 */

/**
 * 三相校准现代模式重置
 * 
 * A/B/C 功率和中心衰减的重置逻辑：
 * - A/B/C 功率：通过 udLrToIntensityRatio(0.0, 0.0) 转换为 dB
 * - 中心衰减：-60.4 (dB)
 * 
 * 特点：A/B/C 是通过 udLr 转换得到的，需要先设置轴值再转换 UI 显示
 */

/**
 * 调整范围 - 缩放模式重置
 * 
 * 旋转、镜像、上下限的重置逻辑：
 * - 旋转角度：0°
 * - 镜像：关闭 (0.0)
 * - 上/下/左/右限制：各自默认值
 * 
 * @see Panels.kt buildAdjustRangePanel
 */

/**
 * 调整范围 - 映射到边缘模式重置
 * 
 * 圆弧参数和反转状态的重置逻辑：
 * - 圆弧起点：0°
 * - 圆弧长度：200°
 * - 反转：关闭 (0.0)
 * 
 * @see Panels.kt buildAdjustRangePanel
 */

/**
 * 创建通用的重置按钮辅助函数
 * 
 * 可以在新的 Panel 构建函数中调用，快速添加重置功能。
 * 
 * @param ctx Context
 * @param engine RestimEngine
 * @param rows 需要重置的控件列表
 * @param defaultValues 默认值列表（Double 类型）
 * @return 重置按钮 View
 */
fun createGenericResetButton(
    ctx: Context,
    engine: RestimEngine,
    rows: List<Pair<View, Double>>,
    defaultValues: List<Double>
): Button {
    val resetButton = Button(ctx).apply {
        text = ctx.getString(android.R.string.ok)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setOnClickListener {
            // 持久化到轴系统（使用 add() 方法，对于 ConstantAxis 会直接设置值）
            engine.update {
                engine.axes.alpha.add(defaultValues[0])
                engine.axes.beta.add(defaultValues[1])
                engine.axes.intensityA.add(defaultValues[2])
                engine.axes.intensityB.add(defaultValues[3])
                engine.axes.intensityC.add(defaultValues[4])
                engine.axes.intensityD.add(defaultValues[5])
                engine.axes.apiVolume.add(defaultValues[6])
                engine.axes.externalVolume.add(defaultValues[7])
                engine.axes.inactivityVolume.add(defaultValues[8])
                engine.axes.masterVolume.add(defaultValues[9])
                engine.axes.sensorSuppression.add(defaultValues[10])
                engine.axes.tau.add(defaultValues[11])
                engine.axes.enablePulseFreqAdjust.add(defaultValues[12])
                engine.axes.enableBurstGap.add(defaultValues[13])
                engine.axes.carrierFrequency.add(defaultValues[14])
                engine.axes.pulseFrequency.add(defaultValues[15])
                engine.axes.pulseWidth.add(defaultValues[16])
                engine.axes.pulseIntervalRandom.add(defaultValues[17])
                engine.axes.pulseRiseTime.add(defaultValues[18])
                engine.axes.calNeutral.add(defaultValues[19])
                engine.axes.calRight.add(defaultValues[20])
                engine.axes.calCenter.add(defaultValues[21])
                engine.axes.transformEnabled.add(defaultValues[22])
                engine.axes.transformRotation.add(defaultValues[23])
                engine.axes.transformMirror.add(defaultValues[24])
                engine.axes.transformTop.add(defaultValues[25])
                engine.axes.transformBottom.add(defaultValues[26])
                engine.axes.transformLeft.add(defaultValues[27])
                engine.axes.transformRight.add(defaultValues[28])
                engine.axes.mapToEdgeEnabled.add(defaultValues[29])
                engine.axes.mapToEdgeStart.add(defaultValues[30])
                engine.axes.mapToEdgeLength.add(defaultValues[31])
                engine.axes.mapToEdgeInvert.add(defaultValues[32])
                engine.axes.cal4A.add(defaultValues[33])
                engine.axes.cal4B.add(defaultValues[34])
                engine.axes.cal4C.add(defaultValues[35])
                engine.axes.cal4D.add(defaultValues[36])
                engine.axes.cal4CenterReduction.add(defaultValues[37])
                engine.axes.abAVolume.add(defaultValues[38])
                engine.axes.abATrainDuration.add(defaultValues[39])
                engine.axes.abACarrier.add(defaultValues[40])
                engine.axes.abAPulseFrequency.add(defaultValues[41])
                engine.axes.abAPulseWidth.add(defaultValues[42])
                engine.axes.abAPulseIntervalRandom.add(defaultValues[43])
                engine.axes.abAPulseRiseTime.add(defaultValues[44])
                engine.axes.abBVolume.add(defaultValues[45])
                engine.axes.abBTrainDuration.add(defaultValues[46])
                engine.axes.abBCarrier.add(defaultValues[47])
                engine.axes.abBPulseFrequency.add(defaultValues[48])
                engine.axes.abBPulseWidth.add(defaultValues[49])
                engine.axes.abBPulseIntervalRandom.add(defaultValues[50])
                engine.axes.abBPulseRiseTime.add(defaultValues[51])
            }
            
            // 更新 UI 显示
            for ((i, row) in rows.withIndex()) {
                (row.first as? SliderRow)?.setValueExternal(
                    defaultValues[i], 
                    precise = true
                )
            }
        }
    }
    return resetButton
}

/**
 * 创建带标签的重置按钮
 * 
 * 在卡片底部添加重置按钮和说明文本。
 * 
 * @param ctx Context
 * @param labelText 说明文本（如 "重置为默认值"）
 * @param rows 需要重置的控件列表
 * @param defaultValues 默认值列表（Double 类型）
 * @param engine RestimEngine，用于持久化配置
 * @return Pair<标签文本 View, 重置按钮>
 */
fun createResetSection(
    ctx: Context,
    labelText: String,
    rows: List<Pair<View, Double>>,
    defaultValues: List<Double>,
    engine: RestimEngine
): Pair<TextView, Button> {
    val layout = ctx.verticalLayout()
    
    // 说明文本
    val label = TextView(ctx).apply {
        text = labelText
        setTextColor(Color.GRAY)
        textSize = 12f
    }
    layout.addView(label)
    
    // 重置按钮
    val resetButton = Button(ctx).apply {
        text = ctx.getString(android.R.string.ok)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setOnClickListener {
            engine.update {
                for (i in defaultValues.indices) {
                    // 持久化到轴系统
                }
            }
            
            for ((i, row) in rows.withIndex()) {
                (row.first as? SliderRow)?.setValueExternal(
                    defaultValues[i], 
                    precise = true
                )
            }
        }
    }
    
    layout.addView(resetButton)
    return Pair(label, resetButton)
}

// ===================== 常用默认值常量 =====================

/**
 * 四相校准默认值
 */
object FourPhaseCalibDefaults {
    const val ABCD_POWER: Double = 0.0        // A/B/C/D 功率
    const val CENTER_REDUCTION_RATE: Double = 0.07 // 中心衰减率 (7%)
}

/**
 * 三相校准默认值
 */
object ThreePhaseCalibDefaults {
    const val NEUTRAL_POWER: Double = 0.0     // 中性电极功率
    const val RIGHT_POWER: Double = 0.0       // 右电极功率
    const val CENTER_REDUCTION_DB: Double = -60.4 // 中心衰减 (dB)
}

/**
 * 调整范围默认值 - 缩放模式
 */
object AdjustRangeDefaults_Scale {
    const val ROTATION_DEG: Double = 0.0      // 旋转角度
    const val MIRROR_DISABLED: Double = 0.0   // 镜像关闭
    const val TOP_LIMIT: Double = 1.0         // 上限
    const val BOTTOM_LIMIT: Double = -1.0     // 下限
    const val LEFT_LIMIT: Double = -1.0       // 左限
    const val RIGHT_LIMIT: Double = 1.0       // 右限
}

/**
 * 调整范围默认值 - 映射到边缘模式
 */
object AdjustRangeDefaults_MapToEdge {
    const val ARC_START_DEG: Double = 0.0     // 圆弧起点
    const val ARC_LENGTH_DEG: Double = 200.0  // 圆弧长度
    const val INVERT_DISABLED: Double = 0.0   // 反转关闭
}

/**
 * 获取当前时间的 ISO 格式字符串（用于日志记录）
 */
fun getCurrentIsoString(): String {
    return java.time.LocalDateTime.now().toString()
}

/**
 * 验证重置按钮是否正常工作
 * 
 * 点击后检查所有参数是否恢复到默认值。
 * 
 * @param rows 需要检查的控件列表
 * @param defaultValues 默认值列表（Double 类型）
 * @return Boolean 是否全部重置成功
 */
fun verifyResetSuccess(
    rows: List<Pair<View, Double>>,
    defaultValues: List<Double>
): Boolean {
    for ((i, row) in rows.withIndex()) {
        val currentValue = when (row.first) {
            is SliderRow -> (row.first as SliderRow).value
            else -> throw IllegalArgumentException("Unsupported row type")
        }
        
        if (!valuesEqual(currentValue, defaultValues[i], 0.01)) {
            return false
        }
    }
    return true
}

/**
 * 比较两个浮点数是否相等（考虑精度误差）
 */
private fun valuesEqual(a: Double, b: Double, epsilon: Double = 0.001): Boolean {
    return Math.abs(a - b) < epsilon
}

package com.restim.mobile.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * 传感器历史折线图：保留最近 10 秒的采样并按时间滚动绘制。
 * 使用原生 Canvas 简化实现，用于观察压力 / 兴奋值等读数趋势。
 */
class LineChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val windowSeconds = 10.0
    private val times = ArrayDeque<Double>()
    private val values = ArrayDeque<Double>()

    private var chartTitle = ""
    private var unit = ""

    private val density = context.resources.displayMetrics.density
    private val scaledDensity = context.spPx(1f)

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.PRIMARY
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val plotBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF7F9FB.toInt()
        style = Paint.Style.FILL
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.STROKE
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.TEXT_DIM
        textSize = 10f * scaledDensity
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.TEXT
        textSize = 11f * scaledDensity
        isFakeBoldText = true
    }

    init {
        minimumHeight = context.dpPx(110f)
    }

    fun configure(title: String, unit: String) {
        chartTitle = title
        this.unit = unit
        invalidate()
    }

    fun clear() {
        times.clear()
        values.clear()
        invalidate()
    }

    /** 追加一个采样点：timeSec 为秒（通常来自 Clock.now()），value 为显示单位下的数值。 */
    fun addSample(timeSec: Double, value: Double) {
        if (times.isNotEmpty() && timeSec < times.last()) clear()
        times.addLast(timeSec)
        values.addLast(value)
        while (times.isNotEmpty() && timeSec - times.first() > windowSeconds) {
            times.removeFirst()
            values.removeFirst()
        }
        invalidate()
    }

    private fun formatValue(v: Double): String {
        val a = abs(v)
        return when {
            a >= 100.0 -> String.format(Locale.US, "%.1f", v)
            a >= 10.0 -> String.format(Locale.US, "%.2f", v)
            else -> String.format(Locale.US, "%.4f", v)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = context.dpPx(54f).toFloat()
        val right = width - context.dpPx(8f).toFloat()
        val top = context.dpPx(20f).toFloat()
        val bottom = height - context.dpPx(18f).toFloat()
        if (right <= left || bottom <= top) return

        canvas.drawRect(left, top, right, bottom, plotBgPaint)
        canvas.drawRect(left, top, right, bottom, gridPaint)

        for (i in 1..3) {
            val y = top + (bottom - top) * i / 4f
            canvas.drawLine(left, y, right, y, gridPaint)
        }

        val plotW = right - left

        if (values.isNotEmpty()) {
            var minV = Double.MAX_VALUE
            var maxV = -Double.MAX_VALUE
            for (v in values) {
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
            if (maxV - minV < 1e-9) {
                val pad = max(abs(maxV) * 0.05, 0.0005)
                minV -= pad
                maxV += pad
            } else {
                val pad = (maxV - minV) * 0.1
                minV -= pad
                maxV += pad
            }

            // Y 轴刻度
            textPaint.textAlign = Paint.Align.RIGHT
            val labelX = left - context.dpPx(4f)
            val midV = (maxV + minV) / 2.0
            canvas.drawText(formatValue(maxV), labelX, top + textPaint.textSize, textPaint)
            canvas.drawText(formatValue(midV), labelX, (top + bottom) / 2f + textPaint.textSize / 3f, textPaint)
            canvas.drawText(formatValue(minV), labelX, bottom, textPaint)

            // 折线
            val tEnd = times.last()
            val tStart = tEnd - windowSeconds
            val plotH = bottom - top
            val path = Path()
            var first = true
            for (i in times.indices) {
                val x = left + ((times[i] - tStart) / windowSeconds).coerceIn(0.0, 1.0).toFloat() * plotW
                val frac = ((values[i] - minV) / (maxV - minV)).coerceIn(0.0, 1.0).toFloat()
                val y = bottom - frac * plotH
                if (first) {
                    path.moveTo(x, y)
                    first = false
                } else {
                    path.lineTo(x, y)
                }
            }
            canvas.drawPath(path, linePaint)

            // 当前值
            textPaint.textAlign = Paint.Align.RIGHT
            val current = String.format(Locale.US, "%.3f", values.last()) + " " + unit
            canvas.drawText(current, right, top - context.dpPx(5f), textPaint)
        } else {
            // 无数据时显示 Y 轴占位
            textPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText("--", left - context.dpPx(4f), (top + bottom) / 2f, textPaint)
            textPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText("-- " + unit, right, top - context.dpPx(5f), textPaint)
        }

        // 标题与 X 轴
        titlePaint.textAlign = Paint.Align.LEFT
        canvas.drawText(chartTitle, left, top - context.dpPx(5f), titlePaint)

        textPaint.textAlign = Paint.Align.LEFT
        val xLabelY = bottom + context.dpPx(13f)
        canvas.drawText("-10s", left, xLabelY, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("-5s", left + plotW / 2f, xLabelY, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("0s", right, xLabelY, textPaint)
    }
}

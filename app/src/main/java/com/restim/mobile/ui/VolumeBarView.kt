package com.restim.mobile.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

/**
 * 音量进度条（对应原版 VolumeWidget）：
 * 蓝色部分为实际生效音量，红色竖线为设置的主音量；拖动可调整主音量（0.5% 步进）。
 */
class VolumeBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var onMasterChanged: ((Double) -> Unit)? = null

    private var effectivePercent = 10
    private var masterPercent = 10.0
    private var pressed = false

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE0E0E0.toInt()
        style = Paint.Style.FILL
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF64B5F6.toInt()
        style = Paint.Style.FILL
    }
    private val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFF0000.toInt()
        style = Paint.Style.STROKE
        strokeWidth = context.dpPx(2f).toFloat()
    }
    private val notchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDCFF0000.toInt()
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF212121.toInt()
        textAlign = Paint.Align.CENTER
        textSize = context.spPx(13f)
    }

    init {
        minimumHeight = context.dpPx(34f)
    }

    fun updateData(effective: Int, master: Double) {
        val newEffective = effective.coerceIn(0, 100)
        val newMaster = master.coerceIn(0.0, 100.0)
        val changed = newEffective != effectivePercent || (!pressed && newMaster != masterPercent)
        effectivePercent = newEffective
        if (!pressed) masterPercent = newMaster
        if (changed) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val barH = dp(22f).toFloat()
        val top = (h - barH) / 2f
        val bottom = top + barH
        val radius = dp(5f).toFloat()
        val rect = RectF(0f, top, w, bottom)

        canvas.drawRoundRect(rect, radius, radius, trackPaint)
        val fillW = w * effectivePercent / 100f
        if (fillW > 0f) {
            canvas.save()
            canvas.clipRect(0f, top, fillW, bottom)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            canvas.restore()
        }

        // 中间显示实际音量百分比
        val textY = top + barH / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText("$effectivePercent%", w / 2f, textY, textPaint)

        // 主音量红线与顶部倒三角
        val masterPos = w * (masterPercent.toFloat() / 100f)
        canvas.drawLine(masterPos, top, masterPos, bottom, redPaint)
        val notch = dp(6f).toFloat()
        val path = Path()
        path.moveTo(masterPos - notch, top)
        path.lineTo(masterPos + notch, top)
        path.lineTo(masterPos, top + notch)
        path.close()
        canvas.drawPath(path, notchPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = true
                parent?.requestDisallowInterceptTouchEvent(true)
                updateMasterFromX(event.x)
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressed) updateMasterFromX(event.x)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressed = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            else -> return super.onTouchEvent(event)
        }
        return true
    }

    private fun updateMasterFromX(x: Float) {
        val w = width.toFloat()
        if (w <= 0f) return
        var v = (x / w) * 100.0
        v = (java.lang.Math.round(v * 2.0) / 2.0).coerceIn(0.0, 100.0)
        masterPercent = v
        onMasterChanged?.invoke(v)
        invalidate()
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).roundToInt()
}

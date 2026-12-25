package com.restim.mobile.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.restim.mobile.engine.DisplayTransform
import com.restim.mobile.math.ThreePhaseTransform
import com.restim.mobile.math.norm2
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 三相相位图，对应原版 ThreephaseWidgetAlphaBeta：
 * 背景为三相三角形与电极位置，中心绿色圆点为当前光标，支持触控拖动（交给引擎转换为 alpha/beta）。
 */
class ThreePhaseView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var labelA: String = "A / neutral"
    var labelLeft: String = "left"
    var labelRight: String = "right"

    /** 触控回调：视图坐标换算出的 (alpha, beta, pressed)。 */
    var onTouchPhase: ((Double, Double, Boolean) -> Unit)? = null

    private var alpha = 0.0
    private var beta = 0.0
    private var pathPoints: List<DoubleArray> = emptyList()
    private var transformSpec: DisplayTransform? = null

    private var scale = 1f
    private var cx = 0f
    private var cy = 0f
    private var pressed = false

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }

    fun updateData(
        alpha: Double,
        beta: Double,
        path: List<DoubleArray>,
        transform: DisplayTransform,
    ) {
        if (this.alpha == alpha && this.beta == beta &&
            this.pathPoints === path && this.transformSpec == transform
        ) {
            return
        }
        this.alpha = alpha
        this.beta = beta
        this.pathPoints = path
        this.transformSpec = transform
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val size = if (w == 0 || h == 0) maxOf(w, h) else min(w, h)
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height)
        if (size <= 0) return
        scale = size / 200f
        cx = width / 2f
        cy = height / 2f

        // 外圆
        fillPaint.color = Color.WHITE
        canvas.drawCircle(cx, cy, 83.15f * scale, fillPaint)
        strokePaint.color = 0xFF494949.toInt()
        strokePaint.strokeWidth = 1.6f * scale
        canvas.drawCircle(cx, cy, 83.15f * scale, strokePaint)

        // 内部三角形
        val triangle = Path()
        val p1 = toPx(-70.30, 40.74)
        val p2 = toPx(0.09, -81.19)
        val p3 = toPx(70.49, 40.74)
        triangle.moveTo(p1.first, p1.second)
        triangle.lineTo(p2.first, p2.second)
        triangle.lineTo(p3.first, p3.second)
        triangle.close()
        strokePaint.color = 0xFFDADADA.toInt()
        strokePaint.strokeWidth = 1.4f * scale
        canvas.drawPath(triangle, strokePaint)

        // 中心灰点
        fillPaint.color = 0xFFDADADA.toInt()
        canvas.drawCircle(cx, cy, 3.0f * scale, fillPaint)

        // 电极圆点与标识
        fillPaint.alpha = 188
        fillPaint.color = 0xFFFF0000.toInt()
        val dotA = toPx(-0.25, -87.64)
        canvas.drawCircle(dotA.first, dotA.second, 11.34f * scale, fillPaint)
        fillPaint.color = 0xFF000BFA.toInt()
        val dotB = toPx(-75.63, 43.81)
        canvas.drawCircle(dotB.first, dotB.second, 11.34f * scale, fillPaint)
        fillPaint.color = 0xFFF2FA00.toInt()
        val dotC = toPx(75.13, 42.67)
        canvas.drawCircle(dotC.first, dotC.second, 11.34f * scale, fillPaint)
        fillPaint.alpha = 255

        textPaint.textSize = 14.0f * scale
        textPaint.textAlign = Paint.Align.LEFT
        val posALabel = toPx(12.63, -85.34)
        canvas.drawText(labelA, posALabel.first, posALabel.second, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
        val posB = toPx(-76.2, 67.15)
        canvas.drawText("B", posB.first, posB.second, textPaint)
        val posC = toPx(75.73, 67.15)
        canvas.drawText("C", posC.first, posC.second, textPaint)
        val posLeft = toPx(-76.4, 81.98)
        canvas.drawText(labelLeft, posLeft.first, posLeft.second, textPaint)
        val posRight = toPx(75.7, 81.9)
        canvas.drawText(labelRight, posRight.first, posRight.second, textPaint)

        // 变换相关覆盖层
        val spec = transformSpec
        val transform = spec?.createTransform()
        if (spec != null) {
            if (spec.transformEnabled) {
                // 限制范围边框
                val leftPx = (cx + (spec.left * 83.0 * scale)).toFloat()
                val rightPx = (cx + (spec.right * 83.0 * scale)).toFloat()
                val topPx = (cy + (-spec.top * 83.0 * scale)).toFloat()
                val bottomPx = (cy + (-spec.bottom * 83.0 * scale)).toFloat()
                strokePaint.color = Color.BLACK
                strokePaint.strokeWidth = 1.2f * scale
                canvas.drawRect(minOf(leftPx, rightPx), minOf(topPx, bottomPx),
                    maxOf(leftPx, rightPx), maxOf(topPx, bottomPx), strokePaint)

                // 旋转箭头（仅旋转角度非 0 时显示，与原版一致）
                if (spec.rotation != 0.0) {
                    val tipAb = transform!!.apply(1.0, 0.0)
                    val base0 = transform.apply(0.0, 0.0)
                    var baseA = base0.first + (tipAb.first - base0.first) * 0.7
                    var baseB = base0.second + (tipAb.second - base0.second) * 0.7
                    val tip = toPx(-tipAb.second * 83.0, -tipAb.first * 83.0)
                    val base = toPx(-baseB * 83.0, -baseA * 83.0)
                    canvas.drawLine(tip.first, tip.second, base.first, base.second, strokePaint)
                    // 箭头三角形位于 tip 端
                    val dx = tip.first - base.first
                    val dy = tip.second - base.second
                    val len = sqrt(dx * dx + dy * dy)
                    if (len > 1e-3f) {
                        val nx = dx / len
                        val ny = dy / len
                        val headLen = 6f * scale
                        val headWide = 3.5f * scale
                        val pLeftX = tip.first - nx * headLen - ny * headWide
                        val pLeftY = tip.second - ny * headLen + nx * headWide
                        val pRightX = tip.first - nx * headLen + ny * headWide
                        val pRightY = tip.second - ny * headLen - nx * headWide
                        val arrow = Path()
                        arrow.moveTo(tip.first, tip.second)
                        arrow.lineTo(pLeftX, pLeftY)
                        arrow.lineTo(pRightX, pRightY)
                        arrow.close()
                        canvas.drawPath(arrow, strokePaint)
                    }
                }
            }
            if (spec.mapToEdgeEnabled) {
                // 映射到边缘的圆弧指示
                val rect = RectF(cx - 80f * scale, cy - 80f * scale, cx + 80f * scale, cy + 80f * scale)
                strokePaint.color = Color.BLACK
                strokePaint.strokeWidth = 1.2f * scale
                canvas.drawArc(rect, (spec.mapToEdgeStart - 90.0).toFloat(), spec.mapToEdgeLength.toFloat(), false, strokePaint)
            }
        }

        // 手绘路径
        if (pathPoints.size > 1) {
            val path = Path()
            var first = true
            for (pt in pathPoints) {
                val px = abToPx(pt[0], pt[1])
                if (first) {
                    path.moveTo(px.first, px.second)
                    first = false
                } else {
                    path.lineTo(px.first, px.second)
                }
            }
            strokePaint.color = 0xFF969696.toInt()
            strokePaint.strokeWidth = 1.5f * scale
            canvas.drawPath(path, strokePaint)
        }

        // 当前光标（绿点）
        val tr: ThreePhaseTransform? = transform
        var da = alpha
        var db = beta
        if (tr != null) {
            val p = tr.apply(da, db)
            da = p.first
            db = p.second
            val n = norm2(da, db)
            if (n >= 1.0) {
                da /= n
                db /= n
            }
        }
        val cursor = abToPx(da, db)
        fillPaint.color = 0xFF3EC941.toInt()
        canvas.drawCircle(cursor.first, cursor.second, 5.2f * scale, fillPaint)
    }

    private fun toPx(sceneX: Double, sceneY: Double): Pair<Float, Float> {
        return (cx + (sceneX * scale).toFloat()) to (cy + (sceneY * scale).toFloat())
    }

    private fun abToPx(a: Double, b: Double): Pair<Float, Float> {
        return toPx(-b * 83.0, -a * 83.0)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = true
                parent?.requestDisallowInterceptTouchEvent(true)
                sendTouch(event, true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressed) sendTouch(event, true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pressed) {
                    pressed = false
                    sendTouch(event, false)
                }
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            else -> return super.onTouchEvent(event)
        }
        return true
    }

    private fun sendTouch(event: MotionEvent, isPressed: Boolean) {
        if (scale <= 0f) return
        val a = -(event.y - cy) / (scale * 83.0)
        val b = -(event.x - cx) / (scale * 83.0)
        onTouchPhase?.invoke(a.toDouble(), b.toDouble(), isPressed)
    }
}

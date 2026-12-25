package com.restim.mobile.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.restim.mobile.math.FourPhaseMath
import com.restim.mobile.math.clip
import com.restim.mobile.math.constrain4pAmplitudes
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 四相独立电极视图，对应原版 FourphaseWidgetIndividualElectrodes：
 * 彩色三角网格可拖动选择四个电极强度比例，底部四个色柱可直接拖动单个电极强度。
 */
class FourPhaseView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var onTouchAll: ((Double, Double, Double, Double) -> Unit)? = null
    var onTouchElectrode: ((Int, Double, Boolean) -> Unit)? = null

    private val colors = intArrayOf(Palette.COLOR_A, Palette.COLOR_B, Palette.COLOR_C, Palette.COLOR_D)

    // 通道柱的浅色背景。原版用 QColor.lighter(140/130/150/190) 生成。
    // 不能用 HSV 的 V 值相乘：A/B/C 三种颜色的 V 已经接近 1，相乘后被截断成原色，
    // 背景与填充色无法区分，水位变化就看不见了（表现为只有 D 通道有动态效果）。改为在 HSL 中提亮。
    private val bgColors = intArrayOf(
        lightenHsl(Palette.COLOR_A, 1.4f),
        lightenHsl(Palette.COLOR_B, 1.3f),
        lightenHsl(Palette.COLOR_C, 1.5f),
        lightenHsl(Palette.COLOR_D, 1.9f),
    )
    private val accentColors = intArrayOf(
        adjustBrightness(Palette.COLOR_A, 1f / 1.15f),
        adjustBrightness(Palette.COLOR_B, 1f / 1.15f),
        adjustBrightness(Palette.COLOR_C, 1f / 1.15f),
        adjustBrightness(Palette.COLOR_D, 1f / 1.15f),
    )

    private var constrained = doubleArrayOf(1.0, 1.0, 1.0, 1.0)
    private val dotX = DoubleArray(6) { 0.0 }
    private val dotY = DoubleArray(6) { 0.0 }
    private val dotOpacity = DoubleArray(6) { 1.0 }

    private var scale = 1f
    private var offsetX = 0f
    private var offsetY = 0f

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    // 触控状态：0 无，1 三角形区域，2 底部电极条
    private var touchMode = 0
    private var pressed = false
    private var squareIndex = 0

    private val lastInputs = DoubleArray(4) { Double.NaN }

    fun updateData(intensities: DoubleArray) {
        val a = intensities.getOrElse(0) { 0.0 }
        val b = intensities.getOrElse(1) { 0.0 }
        val c = intensities.getOrElse(2) { 0.0 }
        val d = intensities.getOrElse(3) { 0.0 }
        if (a == lastInputs[0] && b == lastInputs[1] && c == lastInputs[2] && d == lastInputs[3]) return
        lastInputs[0] = a
        lastInputs[1] = b
        lastInputs[2] = c
        lastInputs[3] = d
        constrained = constrain4pAmplitudes(a, b, c, d)

        // 更新对应颜色三角形的 6 个圆点
        var colorIndex = 0
        var triplet = doubleArrayOf(0.0, 0.0, 0.0)
        when {
            constrained[0] == 1.0 -> {
                colorIndex = 0
                triplet = doubleArrayOf(constrained[1], constrained[2], constrained[3])
            }
            constrained[1] == 1.0 -> {
                colorIndex = 1
                triplet = doubleArrayOf(constrained[2], constrained[3], constrained[0])
            }
            constrained[2] == 1.0 -> {
                colorIndex = 2
                triplet = doubleArrayOf(constrained[3], constrained[0], constrained[1])
            }
            constrained[3] == 1.0 -> {
                colorIndex = 3
                triplet = doubleArrayOf(constrained[0], constrained[1], constrained[2])
            }
        }
        val selected = FourPhaseMath.TRIANGLES.filter { it.colorIndex == colorIndex }
        val opacity = FourPhaseMath.distanceFromCenter(triplet).coerceIn(0.0, 1.0)
        for (i in selected.indices) {
            if (i >= dotX.size) break
            val pos = selected[i].intensityToScene(triplet)
            dotX[i] = pos[0]
            dotY[i] = pos[1]
            dotOpacity[i] = opacity
        }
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
        scale = size / 4f
        offsetX = (width - 4f * scale) / 2f
        offsetY = (height - 4f * scale) / 2f
        canvas.save()
        canvas.translate(offsetX, offsetY)

        // 底部四个电极方块（背景、水位、字母）
        for (i in 0..3) {
            fillPaint.color = bgColors[i]
            canvas.drawRect(i * scale, 3f * scale, (i + 1) * scale, 4f * scale, fillPaint)
            fillPaint.color = colors[i]
            val level = constrained[i].toFloat()
            canvas.drawRect(
                i * scale,
                (4f - level) * scale,
                (i + 1) * scale,
                4f * scale,
                fillPaint,
            )
            textPaint.color = accentColors[i]
            textPaint.textSize = 0.33f * scale
            val label = arrayOf("A", "B", "C", "D")[i]
            val cx = (i + 0.5f) * scale
            val cy = 3.5f * scale + textPaint.textSize * 0.35f
            canvas.drawText(label, cx, cy, textPaint)
        }

        // 彩色三角网格
        for (tri in FourPhaseMath.TRIANGLES) {
            val path = Path()
            for (k in 0..2) {
                val vx = (tri.centerX + tri.basis[k][0]).toFloat() * scale
                val vy = (tri.centerY + tri.basis[k][1]).toFloat() * scale
                if (k == 0) path.moveTo(vx, vy) else path.lineTo(vx, vy)
            }
            path.close()
            fillPaint.color = colors[tri.colorIndex]
            canvas.drawPath(path, fillPaint)
        }

        // 每种颜色一个圆点（共 6 个），显示当前所选三角形内的位置
        for (i in 0 until dotX.size) {
            val alphaInt = (dotOpacity[i] * 255.0).roundToInt().coerceIn(0, 255)
            if (alphaInt <= 0) continue
            fillPaint.color = Color.BLACK
            fillPaint.alpha = alphaInt
            canvas.drawCircle(
                dotX[i].toFloat() * scale,
                dotY[i].toFloat() * scale,
                0.1f * scale,
                fillPaint,
            )
        }
        fillPaint.alpha = 255
        canvas.restore()
    }

    private fun toScene(x: Float, y: Float): Pair<Double, Double> {
        val sx = (x - offsetX) / scale
        val sy = (y - offsetY) / scale
        return sx.toDouble() to sy.toDouble()
    }

    private fun updateTriangle(sx: Double, sy: Double) {
        val intens = FourPhaseMath.touchTrianglesToIntensities(sx, sy)
        onTouchAll?.invoke(intens[0], intens[1], intens[2], intens[3])
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val (sx, sy) = toScene(event.x, event.y)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = true
                parent?.requestDisallowInterceptTouchEvent(true)
                if (sy >= 3.0 && sy <= 4.0 && sx >= 0.0 && sx <= 4.0) {
                    touchMode = 2
                    squareIndex = floor(sx).toInt().coerceIn(0, 3)
                    val vol = clip(4.0 - sy, 0.0, 1.0)
                    onTouchElectrode?.invoke(squareIndex, vol, true)
                } else if (sy >= 0.0 && sy <= 2.7 && sx >= 0.0 && sx <= 4.0) {
                    touchMode = 1
                    updateTriangle(sx, sy)
                } else {
                    touchMode = 0
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (!pressed) return true
                when (touchMode) {
                    1 -> {
                        if (sy >= 0.0 && sy <= 2.7 && sx >= 0.0 && sx <= 4.0) {
                            updateTriangle(sx, sy)
                        }
                    }
                    2 -> {
                        val vol = clip(4.0 - sy, 0.0, 1.0)
                        onTouchElectrode?.invoke(squareIndex, vol, false)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressed = false
                touchMode = 0
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            else -> return super.onTouchEvent(event)
        }
        return true
    }

    private fun adjustBrightness(color: Int, factor: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[2] = (hsv[2] * factor).coerceIn(0f, 1f)
        return Color.HSVToColor(hsv)
    }
}

/** 在 HSL 空间按比例提亮颜色（factor > 1），色相与饱和度保持不变。 */
private fun lightenHsl(color: Int, factor: Float): Int {
    val r = Color.red(color) / 255f
    val g = Color.green(color) / 255f
    val b = Color.blue(color) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val lightness = ((max + min) / 2f * factor).coerceAtMost(1f)
    if (max == min) {
        val v = (lightness * 255f).roundToInt()
        return Color.rgb(v, v, v)
    }
    val d = max - min
    val saturation = if ((max + min) / 2f > 0.5f) d / (2f - max - min) else d / (max + min)
    val hue = when (max) {
        r -> ((g - b) / d + (if (g < b) 6f else 0f)) / 6f
        g -> ((b - r) / d + 2f) / 6f
        else -> ((r - g) / d + 4f) / 6f
    }
    val q = if (lightness < 0.5f) lightness * (1f + saturation) else lightness + saturation - lightness * saturation
    val p = 2f * lightness - q
    fun channel(tIn: Float): Int {
        var t = tIn
        if (t < 0f) t += 1f
        if (t > 1f) t -= 1f
        val c = when {
            t < 1f / 6f -> p + (q - p) * 6f * t
            t < 0.5f -> q
            t < 2f / 3f -> p + (q - p) * (2f / 3f - t) * 6f
            else -> p
        }
        return (c * 255f).roundToInt().coerceIn(0, 255)
    }
    return Color.rgb(channel(hue + 1f / 3f), channel(hue), channel(hue - 1f / 3f))
}

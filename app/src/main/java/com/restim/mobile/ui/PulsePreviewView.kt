package com.restim.mobile.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import com.restim.mobile.math.clip
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 脉冲形状预览（对应原版 PulseSettingsWidget 中的 Matplotlib 画布）。
 * 仅用于可视化，随机序列使用 Java Random(6) 近似 numpy 的效果。
 */
class PulsePreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var carrier = 700.0
    private var pulseFrequency = 70.0
    private var pulseWidth = 5.0
    private var intervalRandom = 0.1
    private var riseTime = 10.0

    private var xs = FloatArray(0)
    private var ys = FloatArray(0)

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.PRIMARY
        style = Paint.Style.STROKE
        strokeWidth = context.dpPx(1.2f).toFloat()
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.STROKE
        style = Paint.Style.STROKE
        strokeWidth = context.dpPx(1f).toFloat()
    }

    init {
        minimumHeight = context.dpPx(90f)
    }

    fun updateParams(
        carrierFrequency: Double,
        pulseFrequency: Double,
        pulseWidth: Double,
        pulseIntervalRandom: Double,
        riseTime: Double,
    ) {
        this.carrier = carrierFrequency
        this.pulseFrequency = pulseFrequency
        this.pulseWidth = pulseWidth
        this.intervalRandom = pulseIntervalRandom
        this.riseTime = riseTime
        buildSamples()
        invalidate()
    }

    /** 对应 create_pulse_with_ramp_time(n, carrier_cycles, rise_time)。 */
    private fun pulseEnvelope(n: Int, carrierCycles: Double, riseTimeCycles: Double): DoubleArray {
        val out = DoubleArray(n)
        if (n <= 0) return out
        val a = 1.0 / carrierCycles * riseTimeCycles
        val b = 1.0 - a
        if (a >= b) {
            // 半圆包络
            for (i in 0 until n) {
                val t = if (n > 1) i.toDouble() / (n - 1) else 0.0
                out[i] = sin(t * PI)
            }
        } else {
            // theta = np.interp(linspace(0,1,n), [0,a,b,1], [0,pi/2,pi/2,pi])
            for (i in 0 until n) {
                val x = if (n > 1) i.toDouble() / (n - 1) else 0.0
                val theta = when {
                    x <= 0.0 -> 0.0
                    x >= 1.0 -> PI
                    x <= a -> (x / a) * (PI / 2.0)
                    x <= b -> PI / 2.0
                    else -> PI / 2.0 + (x - b) / (1.0 - b) * (PI / 2.0)
                }
                out[i] = sin(theta)
            }
        }
        return out
    }

    private fun buildSamples() {
        val samplerate = 44100.0
        val xLimit = 0.10
        val rise = clip(riseTime, 2.0, 100.0)
        val rng = java.util.Random(6)
        val xList = ArrayList<Float>()
        val yList = ArrayList<Float>()

        var t = 0.0
        var guard = 0
        while (t < xLimit && guard < 2000) {
            guard++
            val n = (samplerate / carrier * pulseWidth).toInt()
            if (n <= 1) break
            val theta0 = rng.nextDouble() * 2.0 * PI
            val env = pulseEnvelope(n, pulseWidth, rise)
            for (i in 0 until n) {
                val theta = theta0 + (2.0 * PI * pulseWidth) * i / (n - 1)
                val v = cos(theta) * env[i]
                xList.add((t + i / samplerate).toFloat())
                yList.add(v.toFloat())
            }
            val pulseEnd = t + n / samplerate
            var pauseLength = samplerate / pulseFrequency - n
            pauseLength *= (1.0 - intervalRandom) + rng.nextDouble() * (2.0 * intervalRandom)
            if (pauseLength > 0) {
                xList.add(pulseEnd.toFloat())
                yList.add(0f)
                t = pulseEnd + pauseLength.toInt() / samplerate
                xList.add(t.toFloat())
                yList.add(0f)
            } else {
                t = pulseEnd
            }
        }
        xs = xList.toFloatArray()
        ys = yList.toFloatArray()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pad = context.dpPx(4f)
        val w = width - 2 * pad
        val h = height - 2 * pad
        if (w <= 0 || h <= 0) return
        canvas.drawRect(pad.toFloat(), pad.toFloat(), (pad + w).toFloat(), (pad + h).toFloat(), borderPaint)
        if (xs.size < 2) return

        val path = Path()
        val stride = if (xs.size > 2400) xs.size / 2000 else 1
        var first = true
        var i = 0
        while (i < xs.size) {
            val px = pad + (xs[i] / 0.10f).coerceIn(0f, 1f) * w
            val py = pad + ((1.1f - ys[i]) / 2.2f) * h
            if (first) {
                path.moveTo(px, py)
                first = false
            } else {
                path.lineTo(px, py)
            }
            i += stride
        }
        canvas.drawPath(path, linePaint)
    }
}

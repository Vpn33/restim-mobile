package com.restim.mobile.pattern

import com.restim.mobile.math.Axis
import com.restim.mobile.math.Clock
import com.restim.mobile.math.clip
import com.restim.mobile.math.pyInt
import com.restim.mobile.math.pyMod
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** 三相图案基类（对应 qt_ui/patterns/threephase/base.py）。 */
abstract class ThreePhasePattern(
    var amplitude: Double = 1.0,
    var velocity: Double = 1.0,
) {
    abstract val name: String

    /** 返回 [alpha, beta]。dt 已乘过全局速度。 */
    abstract fun update(dt: Double): DoubleArray
}

/**
 * 原版 MousePattern：触摸绘制路径并循环播放；也用于把触控位置写入 alpha/beta 轴。
 */
class MousePattern3(
    private val alpha: Axis? = null,
    private val beta: Axis? = null,
    amplitude: Double = 1.0,
    velocity: Double = 1.0,
) : ThreePhasePattern(amplitude, velocity) {
    override val name: String get() = "Mouse"

    var x = 0.00001
    var y = 0.0
    private var lastPositionIsMousePosition = false
    var isDrawing = false
        private set
    private val drawnCoordinates = ArrayList<DoubleArray>() // [x, y]
    private val drawnTimestamps = ArrayList<Double>()
    private var progress = 0.0
    var pathVersion = 0
        private set

    /** 处理一次触控事件；pressed 表示手指是否按下。返回值表示路径是否发生变化。 */
    fun mouseEvent(xIn: Double, yIn: Double, pressed: Boolean): Boolean {
        var dirty = false
        if (isDrawing) {
            if (!pressed) {
                isDrawing = false
                progress = 0.0
                dirty = true
            }
        } else if (pressed) {
            isDrawing = true
            drawnCoordinates.clear()
            drawnTimestamps.clear()
        }

        if (pressed) {
            drawnCoordinates.add(doubleArrayOf(xIn, yIn))
            drawnTimestamps.add(Clock.now())
            x = xIn
            y = yIn
            alpha?.add(xIn)
            beta?.add(yIn)
            lastPositionIsMousePosition = true
            dirty = true
            pathVersion++
        } else if (dirty) {
            pathVersion++
        }
        return dirty
    }

    override fun update(dt: Double): DoubleArray {
        if (isDrawing) return doubleArrayOf(x, y)
        if (drawnCoordinates.size <= 1) return doubleArrayOf(x, y)

        progress += dt
        val duration = drawnTimestamps[drawnTimestamps.size - 1] - drawnTimestamps[0]
        if (duration <= 0.0) return doubleArrayOf(x, y)
        progress = progress % duration
        val t = drawnTimestamps[0] + progress
        // 线性插值（对应 np.interp）
        var idx = 0
        while (idx < drawnTimestamps.size - 2 && drawnTimestamps[idx + 1] < t) idx++
        val t0 = drawnTimestamps[idx]
        val t1 = drawnTimestamps[idx + 1]
        val f = if (t1 == t0) 0.0 else clip((t - t0) / (t1 - t0), 0.0, 1.0)
        val x0 = drawnCoordinates[idx][0]
        val x1 = drawnCoordinates[idx + 1][0]
        val y0 = drawnCoordinates[idx][1]
        val y1 = drawnCoordinates[idx + 1][1]
        return doubleArrayOf(x0 + f * (x1 - x0), y0 + f * (y1 - y0))
    }

    fun hasPattern(): Boolean = isDrawing || drawnCoordinates.size > 1

    fun hasTcodeUpdates(): Boolean {
        if (lastPositionIsMousePosition) {
            val pIsSame = x == alpha?.lastValue() && y == beta?.lastValue()
            lastPositionIsMousePosition = pIsSame
        }
        return !lastPositionIsMousePosition
    }

    fun path(): List<DoubleArray> = drawnCoordinates.map { it.copyOf() }

    fun clearPath() {
        if (drawnCoordinates.isNotEmpty()) pathVersion++
        drawnCoordinates.clear()
        drawnTimestamps.clear()
    }
}

/** 圆形图案。 */
class CirclePattern(amplitude: Double = 1.0, velocity: Double = 1.0) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Circle"
    private var angle = 0.0
    override fun update(dt: Double): DoubleArray {
        angle += dt * velocity
        return doubleArrayOf(cos(angle) * amplitude, sin(angle) * amplitude)
    }
}

/** 蝴蝶曲线。 */
class ButterflyPattern(amplitude: Double = 1.0, velocity: Double = 1.0) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Butterfly Curve"
    private var time = 0.0
    override fun update(dt: Double): DoubleArray {
        time += dt * velocity * 0.5
        val t = time
        val expCos = exp(cos(t))
        val base = expCos - 2.0 * cos(4.0 * t) - sin(t / 12.0).pow(5)
        val alpha = sin(t) * base * 0.15
        val beta = cos(t) * base * 0.15
        return doubleArrayOf(alpha * amplitude, beta * amplitude)
    }
}

/** 深脉动。 */
class DeepThrobPattern(amplitude: Double = 1.0, velocity: Double = 1.0) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Deep Throb"
    private var time = 0.0
    override fun update(dt: Double): DoubleArray {
        time += dt * velocity * 0.4
        val throbCycle = pyMod(time * 0.8, 2.0 * Math.PI)
        val throbIntensity: Double
        if (throbCycle < Math.PI) {
            val p = throbCycle / Math.PI
            throbIntensity = sin(p * Math.PI).pow(2)
        } else {
            val p = (throbCycle - Math.PI) / Math.PI
            throbIntensity = (1.0 - p).pow(2)
        }
        val baseAlpha = -0.2 + 1.3 * throbIntensity
        val depthCycle = pyMod(time * 0.2, 2.0 * Math.PI)
        val depthModifier = if (depthCycle < Math.PI * 0.3) {
            1.0 + 0.4 * sin(depthCycle / (Math.PI * 0.3) * Math.PI)
        } else 1.0
        var alpha = baseAlpha * depthModifier
        var beta = 0.1 * sin(time * 0.6) + 0.05 * sin(time * 1.1)
        if (throbIntensity > 0.8) {
            val pulseStrength = (throbIntensity - 0.8) / 0.2
            alpha += 0.2 * pulseStrength * sin(time * 8.0)
            beta += 0.1 * pulseStrength * cos(time * 6.5)
        }
        alpha = clip(alpha, -0.5, 1.3)
        beta = clip(beta, -0.3, 0.3)
        return doubleArrayOf(alpha * amplitude, beta * amplitude)
    }
}

/** 8 字形。 */
class FigureEightPattern(amplitude: Double = 1.0, velocity: Double = 1.0) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Figure 8"
    private var angle = 0.0
    override fun update(dt: Double): DoubleArray {
        angle += dt * velocity
        val alpha = sin(angle)
        val beta = 0.5 * sin(2.0 * angle)
        return doubleArrayOf(alpha * amplitude, beta * amplitude)
    }
}

/** 顿挫抽送。 */
class JerkyStrokePattern(amplitude: Double = 1.0, velocity: Double = 1.0) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Jerky Stroke"
    private var time = 0.0
    private var jerkTimer = 0.0
    override fun update(dt: Double): DoubleArray {
        time += dt * velocity
        jerkTimer += dt * velocity * 5.0
        val strokeCycle = 3.0
        val strokeProgress = pyMod(time, strokeCycle) / strokeCycle
        var alpha: Double
        if (strokeProgress < 0.6) {
            val smooth = (strokeProgress / 0.6).pow(0.3)
            alpha = smooth * 2.0 - 1.0
        } else {
            val returnProgress = 1.0 - (1.0 - (strokeProgress - 0.6) / 0.4).pow(2)
            alpha = 1.0 - returnProgress * 2.0
        }
        if (pyMod(jerkTimer, 1.0) < 0.15) {
            alpha += sin(jerkTimer * 30.0) * 0.08
        }
        var beta = 0.3 * sin(time * 1.3) + 0.1 * sin(time * 7.1)
        alpha = clip(alpha, -1.0, 1.0)
        beta = clip(beta, -1.0, 1.0)
        return doubleArrayOf(alpha * amplitude, beta * amplitude)
    }
}

/** 闪电。 */
class LightningStrikePattern(amplitude: Double = 1.0, velocity: Double = 1.0) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Lightning Strike"
    private var time = 0.0
    private var lastStrikeTime = 0.0
    private val strikeDuration = 0.15
    private var strikeInterval = 2.5
    private var inStrike = false
    override fun update(dt: Double): DoubleArray {
        time += dt * velocity
        if (!inStrike && (time - lastStrikeTime) > strikeInterval) {
            inStrike = true
            lastStrikeTime = time
            val pseudoRand = abs(sin(time * 17.543)) * abs(cos(time * 23.891))
            strikeInterval = 1.0 + pseudoRand * 3.0
        }
        if (inStrike && (time - lastStrikeTime) > strikeDuration) {
            inStrike = false
        }
        var alpha: Double
        var beta: Double
        if (inStrike) {
            val strikeProgress = (time - lastStrikeTime) / strikeDuration
            val intensity = sin(strikeProgress * Math.PI) * 2.0
            alpha = intensity * (0.5 + 0.8 * sin(time * 45.0))
            beta = intensity * 0.4 * cos(time * 38.0 + Math.PI / 3.0)
            if (pyInt(time * 50.0) % 3 == 0) alpha *= -0.7
            if (pyInt(time * 43.0) % 4 == 0) beta *= -0.9
        } else {
            alpha = 0.1 * sin(time * 0.8)
            beta = 0.05 * cos(time * 0.6)
        }
        return doubleArrayOf(alpha * amplitude, beta * amplitude)
    }
}

/** 微圆圈。 */
class MicroCirclesPattern(amplitude: Double = 1.0, velocity: Double = 1.0) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Micro Circles"
    private var time = 0.0
    override fun update(dt: Double): DoubleArray {
        time += dt * velocity
        val originAlpha = 0.4 * sin(time * 0.1) + 0.3 * sin(time * 0.07)
        val originBeta = 0.3 * cos(time * 0.08) + 0.2 * cos(time * 0.12)
        val sizeMod = 0.8 + 0.4 * sin(time * 0.3)
        val circleAlpha = 0.15 * cos(time * 4.0) * sizeMod
        val circleBeta = 0.15 * sin(time * 4.0) * sizeMod
        var tremorAlpha = 0.0
        var tremorBeta = 0.0
        if (pyInt(time * 2.0) % 7 == 0) {
            tremorAlpha = 0.02 * sin(time * 25.0)
            tremorBeta = 0.02 * cos(time * 27.0)
        }
        val alpha = originAlpha + circleAlpha + tremorAlpha
        val beta = originBeta + circleBeta + tremorBeta
        return doubleArrayOf(alpha * amplitude, beta * amplitude)
    }
}

/** 环绕圆圈。 */
class OrbitingCirclesPattern(amplitude: Double = 1.0, velocity: Double = 1.0) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Orbiting Circles"
    private var time = 0.0
    override fun update(dt: Double): DoubleArray {
        time += dt * velocity
        val originBaseFreq = 0.4
        var originAlpha = 0.7 * sin(time * originBaseFreq)
        val lingerFreq = 0.15
        val lingerPull = 0.4 * exp(-((originAlpha - 1.0) * (originAlpha - 1.0)) * 5.0) *
            (1.0 + sin(time * lingerFreq * 10.0))
        originAlpha += lingerPull
        val originBeta = 0.15 * sin(time * 0.7) + 0.1 * cos(time * 1.3)
        val circleFreq = 3.0
        val baseRadius = 0.3
        val radiusVariation = 0.6 * (1.0 + 0.5 * sin(time * 0.8) + 0.3 * sin(time * 2.1))
        val currentRadius = baseRadius * radiusVariation
        val circleAlpha = currentRadius * cos(time * circleFreq)
        val circleBeta = currentRadius * sin(time * circleFreq)
        var finalAlpha = originAlpha + circleAlpha
        var finalBeta = originBeta + circleBeta
        finalAlpha = clip(finalAlpha, -1.2, 1.5)
        finalBeta = clip(finalBeta, -1.0, 1.0)
        return doubleArrayOf(finalAlpha * amplitude, finalBeta * amplitude)
    }
}

/** 三相平移（ᴒ）。注意原版默认 velocity=0.5。 */
class PanningPattern1(
    amplitude: Double = 1.0,
    velocity: Double = 0.5,
    lingerPower: Double = 1.0,
) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Tri-Phase panning (ᴒ)"
    private var time = 0.0
    private val lingerPower = maxOf(1.0, lingerPower)
    override fun update(dt: Double): DoubleArray {
        time += dt * velocity
        val base = sin(2.0 * Math.PI * time) * Math.PI * 120.0 / 180.0
        val alpha = cos(base) * amplitude
        val beta = sin(base) * amplitude
        return doubleArrayOf(alpha, beta)
    }
}

/** 三相平移（∧）。注意原版默认 velocity=0.5，且不乘 amplitude。 */
class PanningPattern2(
    amplitude: Double = 1.0,
    velocity: Double = 0.5,
    lingerPower: Double = 1.0,
) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Tri-Phase panning (∧)"
    private var time = 0.0
    private val lingerPower = maxOf(1.0, lingerPower)
    override fun update(dt: Double): DoubleArray {
        time += dt * velocity
        val base = sin(2.0 * Math.PI * time)
        val alpha = 1.0 - abs(base) * 1.5
        val beta = sqrt(3.0) * base / 2.0
        return doubleArrayOf(alpha, beta)
    }
}

/** 随机游走。 */
class RandomWalkPattern(amplitude: Double = 1.0, velocity: Double = 1.0) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Random Walk"
    private var time = 0.0
    private var alphaPos = 0.0
    private var betaPos = 0.0
    override fun update(dt: Double): DoubleArray {
        time += dt * velocity
        val randX = sin(time * 37.12345) * cos(time * 23.67891)
        val randY = sin(time * 41.98765) * cos(time * 19.43210)
        alphaPos += randX * 0.8 * dt
        betaPos += randY * 0.8 * dt
        alphaPos -= alphaPos * 0.003
        betaPos -= betaPos * 0.003
        alphaPos = clip(alphaPos, -1.0, 1.0)
        betaPos = clip(betaPos, -1.0, 1.0)
        return doubleArrayOf(alphaPos * amplitude, betaPos * amplitude)
    }
}

/** 玫瑰线。 */
class RoseCurvePattern(amplitude: Double = 1.0, velocity: Double = 1.0) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Rose Curve"
    private var time = 0.0
    private val n = 5.0
    override fun update(dt: Double): DoubleArray {
        time += dt * velocity
        val theta = time
        val r = abs(cos(n * theta))
        return doubleArrayOf(r * cos(theta) * amplitude, r * sin(theta) * amplitude)
    }
}

/** 螺旋图。 */
class SpirographPattern(amplitude: Double = 1.0, velocity: Double = 1.0) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Spirograph"
    private var time = 0.0
    private val bigR = 3.0
    private val smallR = 1.0
    private val d = 0.7
    override fun update(dt: Double): DoubleArray {
        time += dt * velocity
        val t = time
        var alpha = (bigR + smallR) * cos(t) - d * cos((bigR + smallR) / smallR * t)
        var beta = (bigR + smallR) * sin(t) - d * sin((bigR + smallR) / smallR * t)
        val maxVal = bigR + smallR + d
        alpha = alpha / maxVal * 0.8
        beta = beta / maxVal * 0.8
        return doubleArrayOf(alpha * amplitude, beta * amplitude)
    }
}

/** 震颤圆圈。 */
class TremorCirclePattern(amplitude: Double = 1.0, velocity: Double = 1.0) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Tremor Circle"
    private var time = 0.0
    override fun update(dt: Double): DoubleArray {
        time += dt * velocity
        val circlePeriod = 6.0
        val circleAngle = (time / circlePeriod) * 2.0 * Math.PI
        val baseAlpha = 0.6 * cos(circleAngle)
        val baseBeta = 0.6 * sin(circleAngle)
        val tremorFreq1 = 25.0
        val tremorFreq2 = 31.5
        val tremorIntensity = 0.08
        var tremorAlpha = tremorIntensity * (sin(time * tremorFreq1) * 0.6 + sin(time * tremorFreq2 * 1.3) * 0.4)
        var tremorBeta = tremorIntensity * (cos(time * tremorFreq1 * 1.1) * 0.6 + cos(time * tremorFreq2 * 0.9) * 0.4)
        val tremorEnvelope = 0.8 + 0.2 * sin(time * 0.7)
        tremorAlpha *= tremorEnvelope
        tremorBeta *= tremorEnvelope
        var alpha = baseAlpha + tremorAlpha
        var beta = baseBeta + tremorBeta
        alpha = clip(alpha, -1.0, 1.0)
        beta = clip(beta, -1.0, 1.0)
        return doubleArrayOf(alpha * amplitude, beta * amplitude)
    }
}

/** 垂直摆动。 */
class VerticalOscillationPattern(amplitude: Double = 1.0, velocity: Double = 1.0) : ThreePhasePattern(amplitude, velocity) {
    override val name = "Vertical Oscillation"
    private var time = 0.0
    override fun update(dt: Double): DoubleArray {
        time += dt * velocity
        val alpha = sin(2.0 * Math.PI * 0.5 * time)
        val beta = 0.2 * sin(2.0 * Math.PI * 5.0 * time)
        return doubleArrayOf(alpha * amplitude, beta * amplitude)
    }
}

/** W 形路径。 */
class WShapePattern(amplitude: Double = 1.0, velocity: Double = 1.0) : ThreePhasePattern(amplitude, velocity) {
    override val name = "W Shape"
    private var time = 0.0
    override fun update(dt: Double): DoubleArray {
        time += dt * 2.0 * velocity
        val cycleTime = pyMod(time, 4.0 * Math.PI)
        val phase = pyInt(cycleTime / Math.PI)
        val phaseProgress = pyMod(cycleTime, Math.PI) / Math.PI
        var alpha: Double
        var beta: Double
        when (phase) {
            0 -> {
                if (phaseProgress <= 0.5) {
                    val t = phaseProgress * 2.0
                    beta = t * 0.5
                    alpha = 1.0 - t
                } else {
                    val t = (phaseProgress - 0.5) * 2.0
                    beta = 0.5 + t * 0.5
                    alpha = t
                }
            }
            1 -> {
                if (phaseProgress <= 0.5) {
                    val t = phaseProgress * 2.0
                    beta = 1.0 - t * 0.5
                    alpha = 1.0 - t
                } else {
                    val t = (phaseProgress - 0.5) * 2.0
                    beta = 0.5 - t * 0.5
                    alpha = t
                }
            }
            2 -> {
                if (phaseProgress <= 0.5) {
                    val t = phaseProgress * 2.0
                    beta = -t * 0.5
                    alpha = 1.0 - t
                } else {
                    val t = (phaseProgress - 0.5) * 2.0
                    beta = -0.5 - t * 0.5
                    alpha = t
                }
            }
            else -> {
                if (phaseProgress <= 0.5) {
                    val t = phaseProgress * 2.0
                    beta = -1.0 + t * 0.5
                    alpha = 1.0 - t
                } else {
                    val t = (phaseProgress - 0.5) * 2.0
                    beta = -0.5 + t * 0.5
                    alpha = t
                }
            }
        }
        alpha = clip(alpha, 0.0, 1.0)
        beta = clip(beta, -1.0, 1.0)
        return doubleArrayOf(alpha * amplitude, beta * amplitude)
    }
}

/** 创建与原版顺序一致的三相图案列表（Mouse、Circle 优先，其余按名称排序）。 */
fun createThreePhasePatterns(alpha: Axis?, beta: Axis?): List<ThreePhasePattern> {
    val mouse = MousePattern3(alpha, beta)
    return listOf(
        mouse,
        CirclePattern(),
        ButterflyPattern(),
        DeepThrobPattern(),
        FigureEightPattern(),
        JerkyStrokePattern(),
        LightningStrikePattern(),
        MicroCirclesPattern(),
        OrbitingCirclesPattern(),
        RandomWalkPattern(),
        RoseCurvePattern(),
        SpirographPattern(),
        TremorCirclePattern(),
        PanningPattern1(),
        PanningPattern2(),
        VerticalOscillationPattern(),
        WShapePattern(),
    )
}

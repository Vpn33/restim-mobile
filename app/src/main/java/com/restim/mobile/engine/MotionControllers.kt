package com.restim.mobile.engine

import com.restim.mobile.math.Clock
import com.restim.mobile.pattern.FourPhasePattern
import com.restim.mobile.pattern.MousePattern3
import com.restim.mobile.pattern.MousePattern4
import com.restim.mobile.pattern.ThreePhasePattern
import com.restim.mobile.pattern.createFourPhasePatterns
import com.restim.mobile.pattern.createThreePhasePatterns

/**
 * 三相图案运动控制器（原版 ThreephaseMotionGenerator 的移植，去掉 funscript/T-Code 部分）。
 * 60Hz 由引擎线程调用 update()。
 */
class ThreePhaseMotion(private val axes: EngineAxes) {
    val patterns: List<ThreePhasePattern> = createThreePhasePatterns(axes.alpha, axes.beta)
    val mousePattern: MousePattern3 = patterns[0] as MousePattern3
    var currentPattern: ThreePhasePattern = mousePattern
        private set
    var velocity: Double = 1.0
    var lastUpdateTime: Double = Clock.now()
    var lastDisplayA: Double = 0.0
        private set
    var lastDisplayB: Double = 0.0
        private set
    private var pathVersionSeen = -1
    private var cachedPath: List<DoubleArray> = emptyList()

    fun setPatternIndex(index: Int) {
        val p = patterns.getOrNull(index) ?: return
        if (p === mousePattern) {
            currentPattern = mousePattern
        } else {
            currentPattern = p
            mousePattern.clearPath()
        }
    }

    fun applyVelocity(v: Double) {
        velocity = v
    }

    fun update() {
        val now = Clock.now()
        val dt = now - lastUpdateTime
        lastUpdateTime = now
        val lagged = now - DISPLAY_LATENCY

        if (currentPattern === mousePattern) {
            if (mousePattern.hasPattern()) {
                val p = mousePattern.update(dt * velocity)
                var a = p[0]
                var b = p[1]
                axes.alpha.add(a)
                axes.beta.add(b)
                if (!mousePattern.isDrawing) {
                    a = axes.alpha.interpolate(lagged)
                    b = axes.beta.interpolate(lagged)
                }
                lastDisplayA = a
                lastDisplayB = b
            } else {
                if (mousePattern.hasTcodeUpdates()) {
                    lastDisplayA = axes.alpha.interpolate(lagged)
                    lastDisplayB = axes.beta.interpolate(lagged)
                } else {
                    lastDisplayA = axes.alpha.lastValue()
                    lastDisplayB = axes.beta.lastValue()
                }
            }
        } else {
            val p = currentPattern.update(dt * velocity)
            axes.alpha.add(p[0])
            axes.beta.add(p[1])
            lastDisplayA = axes.alpha.interpolate(lagged)
            lastDisplayB = axes.beta.interpolate(lagged)
        }
    }

    fun mouseEvent(a: Double, b: Double, pressed: Boolean) {
        if (currentPattern === mousePattern) {
            mousePattern.mouseEvent(a, b, pressed)
        }
    }

    /** 返回绘制路径快照（仅在变化时复制）。 */
    fun pathSnapshot(): List<DoubleArray> {
        if (mousePattern.pathVersion != pathVersionSeen) {
            pathVersionSeen = mousePattern.pathVersion
            cachedPath = mousePattern.path()
        }
        return cachedPath
    }

    companion object {
        const val DISPLAY_LATENCY = 0.05
    }
}

/**
 * 四相运动控制器（原版 FourphaseMotionGenerator 的移植，去掉 funscript 部分）。
 */
class FourPhaseMotion(private val axes: EngineAxes) {
    val mousePattern = MousePattern4(axes.intensityA, axes.intensityB, axes.intensityC, axes.intensityD)
    val patterns: List<FourPhasePattern> = createFourPhasePatterns(mousePattern)
    var currentPattern: FourPhasePattern = mousePattern
        private set
    var velocity: Double = 1.0
    var lastUpdateTime: Double = Clock.now()
    var lastDisplay: DoubleArray = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        private set

    fun setPatternIndex(index: Int) {
        val p = patterns.getOrNull(index) ?: return
        currentPattern = p
    }

    fun applyVelocity(v: Double) {
        velocity = v
    }

    fun update() {
        val now = Clock.now()
        val dt = now - lastUpdateTime
        lastUpdateTime = now
        val lagged = now - DISPLAY_LATENCY

        if (currentPattern === mousePattern) {
            if (mousePattern.useLagCompensation()) {
                lastDisplay = doubleArrayOf(
                    axes.intensityA.interpolate(lagged),
                    axes.intensityB.interpolate(lagged),
                    axes.intensityC.interpolate(lagged),
                    axes.intensityD.interpolate(lagged),
                )
            } else {
                lastDisplay = doubleArrayOf(
                    axes.intensityA.lastValue(),
                    axes.intensityB.lastValue(),
                    axes.intensityC.lastValue(),
                    axes.intensityD.lastValue(),
                )
            }
        } else {
            val v = currentPattern.update(dt * velocity)
            axes.intensityA.add(v[0])
            axes.intensityB.add(v[1])
            axes.intensityC.add(v[2])
            axes.intensityD.add(v[3])
            lastDisplay = doubleArrayOf(
                axes.intensityA.interpolate(lagged),
                axes.intensityB.interpolate(lagged),
                axes.intensityC.interpolate(lagged),
                axes.intensityD.interpolate(lagged),
            )
        }
    }

    fun mouseEvent(a: Double, b: Double, c: Double, d: Double) {
        if (currentPattern === mousePattern) {
            mousePattern.mouseEvent(a, b, c, d)
            lastDisplay = doubleArrayOf(a, b, c, d)
        }
    }

    fun mouseEventE1(v: Double) {
        if (currentPattern === mousePattern) {
            mousePattern.mouseEventE1(v)
            lastDisplay[0] = v
        }
    }

    fun mouseEventE2(v: Double) {
        if (currentPattern === mousePattern) {
            mousePattern.mouseEventE2(v)
            lastDisplay[1] = v
        }
    }

    fun mouseEventE3(v: Double) {
        if (currentPattern === mousePattern) {
            mousePattern.mouseEventE3(v)
            lastDisplay[2] = v
        }
    }

    fun mouseEventE4(v: Double) {
        if (currentPattern === mousePattern) {
            mousePattern.mouseEventE4(v)
            lastDisplay[3] = v
        }
    }

    companion object {
        const val DISPLAY_LATENCY = 0.05
    }
}

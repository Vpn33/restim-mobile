package com.restim.mobile.engine

import com.restim.mobile.math.Clock
import com.restim.mobile.pattern.FourPhasePattern
import com.restim.mobile.pattern.MousePattern3
import com.restim.mobile.pattern.MousePattern4
import com.restim.mobile.pattern.ThreePhasePattern
import com.restim.mobile.pattern.createCustomFourPhasePattern
import com.restim.mobile.pattern.createFourPhasePatterns
import com.restim.mobile.pattern.createThreePhasePatterns
import java.util.Random

/** 图案播放类型：固定当前图案、列表循环、随机。 */
object PatternPlayMode {
    const val FIXED = 0
    const val LIST_LOOP = 1
    const val RANDOM = 2
}

/** 播放时间类型：固定单一时间、随机时间范围。 */
object PatternDurationType {
    const val FIXED = 0
    const val RANDOM = 1
}

/**
 * 图案自动切换调度器（三相/四相共用）：
 * - FIXED：始终使用下拉框当前选择的图案，不自动切换
 * - LIST_LOOP：按播放时间依次循环图案列表
 * - RANDOM：按播放时间从图案列表中随机选择
 * 自动切换只使用索引 1 之后的图案，不包含索引 0 的鼠标/触控交互图案。
 */
class PatternPlaybackScheduler(patternCount: Int) {
    private var patternCount: Int = patternCount.coerceAtLeast(1)
    var playMode: Int = PatternPlayMode.FIXED
        private set
    var durationType: Int = PatternDurationType.FIXED
        private set
    var fixedDurationSeconds: Double = 30.0
        private set
    var minDurationSeconds: Double = 10.0
        private set
    var maxDurationSeconds: Double = 60.0
        private set

    var currentIndex: Int = 0
        private set

    private var remaining = 0.0
    private val rng = Random()
    /** 随机模式下允许选中的图案索引；null 表示默认全部（索引 1 之后）。 */
    private var allowedRandomIndices: Set<Int>? = null

    init {
        remaining = nextDuration()
    }

    fun configure(
        playMode: Int,
        durationType: Int,
        fixedSeconds: Double,
        minSeconds: Double,
        maxSeconds: Double,
    ) {
        val modeChanged = this.playMode != playMode
        val durationChanged = this.durationType != durationType ||
            this.fixedDurationSeconds != fixedSeconds ||
            this.minDurationSeconds != minSeconds ||
            this.maxDurationSeconds != maxSeconds
        this.playMode = playMode
        this.durationType = durationType
        this.fixedDurationSeconds = fixedSeconds.coerceIn(1.0, 3600.0)
        var mn = minSeconds.coerceIn(1.0, 3600.0)
        var mx = maxSeconds.coerceIn(1.0, 3600.0)
        if (mn > mx) {
            val t = mn
            mn = mx
            mx = t
        }
        this.minDurationSeconds = mn
        this.maxDurationSeconds = mx
        if (modeChanged || durationChanged) {
            // 切换到自动模式时，若当前是鼠标图案则从第一个可用图案开始
            if (this.playMode != PatternPlayMode.FIXED && currentIndex == 0 && patternCount > 1) {
                currentIndex = if (this.playMode == PatternPlayMode.RANDOM) {
                    firstAllowedRandomIndex()
                } else {
                    1
                }
            }
            remaining = nextDuration()
        }
    }

    /** 随机模式下第一个允许选中的图案索引；显式全不选时返回当前索引。 */
    private fun firstAllowedRandomIndex(): Int {
        val allowed = allowedRandomIndices ?: return 1
        return allowed.filter { it in 1 until patternCount }.minOrNull() ?: currentIndex
    }

    /** 设置随机模式可选的图案索引集合（索引 0 的鼠标图案始终不参与自动切换）。 */
    fun setRandomAllowedIndices(indices: Set<Int>) {
        allowedRandomIndices = indices.filter { it in 1 until patternCount }.toSet()
    }

    /** 图案列表数量变化（例如新增/删除自定义图案）后同步调度器状态。 */
    fun updatePatternCount(count: Int) {
        patternCount = count.coerceAtLeast(1)
        allowedRandomIndices = allowedRandomIndices?.filter { it in 1 until patternCount }?.toSet()
        if (currentIndex >= patternCount) {
            currentIndex = (patternCount - 1).coerceAtLeast(0)
        }
    }

    /** 手动选择图案（下拉框）：更新当前图案并重置计时。 */
    fun select(index: Int) {
        if (index !in 0 until patternCount) return
        currentIndex = index
        remaining = nextDuration()
    }

    /** 每帧调用；返回需要切换到的图案索引，null 表示保持当前图案。 */
    fun tick(dt: Double): Int? {
        if (playMode == PatternPlayMode.FIXED) return null
        if (patternCount <= 1) return null
        if (dt <= 0.0) return null
        remaining -= dt
        if (remaining > 0.0) return null
        val next = when (playMode) {
            PatternPlayMode.LIST_LOOP -> {
                if (currentIndex < 1 || currentIndex >= patternCount - 1) 1 else currentIndex + 1
            }
            PatternPlayMode.RANDOM -> randomNext()
            else -> return null
        }
        if (next == null) {
            // 没有可随机切换的图案：保持当前图案，等待下一个时长间隔再尝试
            remaining = nextDuration()
            return null
        }
        currentIndex = next
        remaining = nextDuration()
        return next
    }

    private fun randomNext(): Int? {
        val candidates = allowedRandomIndices?.filter { it in 1 until patternCount }
            ?: (1 until patternCount).toList()
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) {
            return if (candidates[0] == currentIndex) null else candidates[0]
        }
        val pool = candidates.filter { it != currentIndex }.ifEmpty { candidates }
        return pool[rng.nextInt(pool.size)]
    }

    private fun nextDuration(): Double {
        return if (durationType == PatternDurationType.RANDOM && maxDurationSeconds > minDurationSeconds) {
            minDurationSeconds + rng.nextDouble() * (maxDurationSeconds - minDurationSeconds)
        } else if (durationType == PatternDurationType.RANDOM) {
            minDurationSeconds
        } else {
            fixedDurationSeconds
        }
    }
}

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
    /** Funscript 直接播放提供者：返回 [alpha, beta]；为 null 时使用当前图案。 */
    var funscriptProvider: ((Double) -> DoubleArray?)? = null
    private var pathVersionSeen = -1
    private var cachedPath: List<DoubleArray> = emptyList()
    private val playback = PatternPlaybackScheduler(patterns.size)

    /** 当前图案在列表中的索引（与下拉框同步）。 */
    val patternIndex: Int get() = playback.currentIndex

    fun configurePlayback(
        playMode: Int,
        durationType: Int,
        fixedSeconds: Double,
        minSeconds: Double,
        maxSeconds: Double,
    ) {
        val before = playback.currentIndex
        playback.configure(playMode, durationType, fixedSeconds, minSeconds, maxSeconds)
        if (playback.currentIndex != before) {
            patterns.getOrNull(playback.currentIndex)?.let { applyPattern(it) }
        }
    }

    /** 按播放时间自动切换图案；仅设备运行中调用。 */
    fun tickPlayback(dt: Double) {
        val next = playback.tick(dt) ?: return
        patterns.getOrNull(next)?.let { applyPattern(it) }
    }

    fun setPatternIndex(index: Int) {
        val p = patterns.getOrNull(index) ?: return
        playback.select(index)
        applyPattern(p)
    }

    /** 设置随机模式下可参与切换的图案名称集合。 */
    fun setRandomPatternSelection(selectedNames: Set<String>) {
        val indices = HashSet<Int>()
        for (i in 1 until patterns.size) {
            if (patterns[i].name in selectedNames) indices.add(i)
        }
        playback.setRandomAllowedIndices(indices)
    }

    private fun applyPattern(p: ThreePhasePattern) {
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

        val funscriptValues = funscriptProvider?.invoke(now)
        if (funscriptValues != null && funscriptValues.size >= 2) {
            axes.alpha.add(funscriptValues[0])
            axes.beta.add(funscriptValues[1])
            lastDisplayA = axes.alpha.interpolate(lagged)
            lastDisplayB = axes.beta.interpolate(lagged)
            return
        }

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
    private val builtInPatterns: List<FourPhasePattern> = createFourPhasePatterns(mousePattern)
    val patterns: MutableList<FourPhasePattern> = builtInPatterns.toMutableList()
    var currentPattern: FourPhasePattern = mousePattern
        private set
    var velocity: Double = 1.0
    var lastUpdateTime: Double = Clock.now()
    var lastDisplay: DoubleArray = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        private set
    /** Funscript 直接播放提供者：返回 [e1, e2, e3, e4]；为 null 时使用当前图案。 */
    var funscriptProvider: ((Double) -> DoubleArray?)? = null
    private val playback = PatternPlaybackScheduler(patterns.size)

    /** 当前图案在列表中的索引（与下拉框同步）。 */
    val patternIndex: Int get() = playback.currentIndex

    /** 重建自定义图案列表（追加在内置图案之后），并尽量保持当前选中的图案。 */
    fun setCustomPatterns(customPatterns: List<Pair<String, List<String>>>) {
        val oldCurrent = currentPattern
        val oldIndex = playback.currentIndex
        val wasCustomCurrent = oldIndex >= builtInPatterns.size
        patterns.clear()
        patterns.addAll(builtInPatterns)
        for ((name, keys) in customPatterns) {
            createCustomFourPhasePattern(name, keys)?.let { patterns.add(it) }
        }
        playback.updatePatternCount(patterns.size)
        if (wasCustomCurrent) {
            val sameNameIndex = patterns.indices.firstOrNull {
                it >= builtInPatterns.size && patterns[it].name == oldCurrent.name
            }
            val target = sameNameIndex ?: when {
                oldIndex < patterns.size -> oldIndex
                patterns.size > 1 -> 1
                else -> 0
            }
            playback.select(target)
            currentPattern = patterns[target]
        } else {
            val idx = playback.currentIndex
            if (idx in patterns.indices) {
                currentPattern = patterns[idx]
            } else {
                playback.select(0)
                currentPattern = mousePattern
            }
        }
    }

    fun configurePlayback(
        playMode: Int,
        durationType: Int,
        fixedSeconds: Double,
        minSeconds: Double,
        maxSeconds: Double,
    ) {
        val before = playback.currentIndex
        playback.configure(playMode, durationType, fixedSeconds, minSeconds, maxSeconds)
        if (playback.currentIndex != before) {
            patterns.getOrNull(playback.currentIndex)?.let { currentPattern = it }
        }
    }

    /** 按播放时间自动切换图案；仅设备运行中调用。 */
    fun tickPlayback(dt: Double) {
        val next = playback.tick(dt) ?: return
        patterns.getOrNull(next)?.let { currentPattern = it }
    }

    fun setPatternIndex(index: Int) {
        val p = patterns.getOrNull(index) ?: return
        playback.select(index)
        currentPattern = p
    }

    /** 设置随机模式下可参与切换的图案名称集合。 */
    fun setRandomPatternSelection(selectedNames: Set<String>) {
        val indices = HashSet<Int>()
        for (i in 1 until patterns.size) {
            if (patterns[i].name in selectedNames) indices.add(i)
        }
        playback.setRandomAllowedIndices(indices)
    }

    fun applyVelocity(v: Double) {
        velocity = v
    }

    fun update() {
        val now = Clock.now()
        val dt = now - lastUpdateTime
        lastUpdateTime = now
        val lagged = now - DISPLAY_LATENCY

        val funscriptValues = funscriptProvider?.invoke(now)
        if (funscriptValues != null && funscriptValues.size >= 4) {
            axes.intensityA.add(funscriptValues[0])
            axes.intensityB.add(funscriptValues[1])
            axes.intensityC.add(funscriptValues[2])
            axes.intensityD.add(funscriptValues[3])
            lastDisplay = doubleArrayOf(
                axes.intensityA.interpolate(lagged),
                axes.intensityB.interpolate(lagged),
                axes.intensityC.interpolate(lagged),
                axes.intensityD.interpolate(lagged),
            )
            return
        }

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

package com.restim.mobile.funscript

import kotlin.math.max

/** 已加载到引擎中的 funscript 文件。role 为空表示普通 1D funscript。 */
data class LoadedFunscript(
    val fileName: String,
    val role: String,
    val script: Funscript,
)

/** 提供给界面显示的文件信息。 */
data class FunscriptFileInfo(
    val name: String,
    val role: String,
    val duration: Double,
    val pointCount: Int,
)

/**
 * Funscript 直接播放器：
 * - 三相模式：优先使用 alpha/beta funscript；只有 1D funscript 时即时径向转换为 alpha/beta；
 *   如果只有 e1/e2/e3，则即时反向合成为 alpha/beta。
 * - 四相模式：优先使用 e1..e4 funscript；否则把 alpha/beta（或 1D 转换出的 alpha/beta）
 *   即时分解为 e1/e2/e3（e4=0）。
 * 时间基准为 Clock.now() 的秒数；暂停时冻结当前位置。
 */
class FunscriptPlayback {
    private var files: List<LoadedFunscript> = emptyList()
    private var effectiveAlpha: Funscript? = null
    private var effectiveBeta: Funscript? = null
    private var scriptE1: Funscript? = null
    private var scriptE2: Funscript? = null
    private var scriptE3: Funscript? = null
    private var scriptE4: Funscript? = null

    var duration: Double = 0.0
        private set
    var playing: Boolean = false
        private set
    var paused: Boolean = false
        private set
    @Volatile
    var loop: Boolean = false

    private var basePosition = 0.0
    private var startClock = 0.0

    val isActive: Boolean get() = playing || paused

    fun loadedFiles(): List<LoadedFunscript> = files

    fun fileInfos(): List<FunscriptFileInfo> = files.map {
        FunscriptFileInfo(
            name = it.fileName,
            role = it.role,
            duration = it.script.duration,
            pointCount = it.script.pointCount,
        )
    }

    fun setFiles(newFiles: List<LoadedFunscript>) {
        files = newFiles.toList()
        val byRole = HashMap<String, Funscript>()
        for (f in files) {
            if (f.role.isNotEmpty() && !byRole.containsKey(f.role)) {
                byRole[f.role] = f.script
            }
        }
        var alpha = byRole["alpha"]
        var beta = byRole["beta"]
        val plain = files.firstOrNull { it.role.isEmpty() }?.script
        if (alpha == null && beta == null && plain != null) {
            val (t, x, y) = FunscriptConversion.convert1DTo2DRadial(plain)
            if (t.isNotEmpty()) {
                alpha = Funscript(t, x)
                beta = Funscript(t, y)
            }
        }
        effectiveAlpha = alpha
        effectiveBeta = beta
        scriptE1 = byRole["e1"]
        scriptE2 = byRole["e2"]
        scriptE3 = byRole["e3"]
        scriptE4 = byRole["e4"]
        var maxDuration = 0.0
        for (f in files) maxDuration = max(maxDuration, f.script.duration)
        effectiveAlpha?.let { maxDuration = max(maxDuration, it.duration) }
        effectiveBeta?.let { maxDuration = max(maxDuration, it.duration) }
        duration = maxDuration
        stop()
    }

    fun clear() {
        files = emptyList()
        effectiveAlpha = null
        effectiveBeta = null
        scriptE1 = null
        scriptE2 = null
        scriptE3 = null
        scriptE4 = null
        duration = 0.0
        stop()
    }

    fun hasLoaded(): Boolean = files.isNotEmpty()

    fun canPlay(fourPhase: Boolean): Boolean {
        return if (fourPhase) {
            scriptE1 != null || scriptE2 != null || scriptE3 != null || scriptE4 != null ||
                effectiveAlpha != null || effectiveBeta != null
        } else {
            effectiveAlpha != null || effectiveBeta != null ||
                scriptE1 != null || scriptE2 != null || scriptE3 != null
        }
    }

    private fun rawPosition(now: Double): Double {
        if (!playing) return basePosition
        return basePosition + (now - startClock)
    }

    fun positionAt(now: Double): Double {
        val raw = rawPosition(now)
        if (duration <= 0.0) return 0.0
        if (playing && loop) {
            val wrapped = raw % duration
            return if (wrapped < 0.0) wrapped + duration else wrapped
        }
        return raw.coerceIn(0.0, duration)
    }

    fun play(now: Double) {
        if (duration <= 0.0) return
        if (basePosition >= duration) basePosition = 0.0
        startClock = now
        playing = true
        paused = false
    }

    fun pause(now: Double) {
        if (!playing) return
        basePosition = positionAt(now)
        playing = false
        paused = true
    }

    fun resume(now: Double) {
        if (!paused) return
        startClock = now
        playing = true
        paused = false
    }

    fun stop() {
        playing = false
        paused = false
        basePosition = 0.0
        startClock = 0.0
    }

    fun seek(seconds: Double, now: Double) {
        basePosition = if (duration <= 0.0) 0.0 else seconds.coerceIn(0.0, duration)
        startClock = now
    }

    /** 推进播放位置；返回 true 表示非循环播放已到结尾。 */
    fun advance(now: Double): Boolean {
        if (!playing) return false
        if (duration <= 0.0) {
            stop()
            return true
        }
        val raw = basePosition + (now - startClock)
        if (raw >= duration) {
            if (loop) {
                basePosition = raw % duration
                startClock = now
                return false
            } else {
                basePosition = duration
                playing = false
                paused = false
                return true
            }
        }
        return false
    }

    /** 三相模式 [alpha, beta]，未激活或无可播放轨道时返回 null。 */
    fun sampleThreePhase(now: Double): DoubleArray? {
        if (!isActive) return null
        val t = positionAt(now)
        val alpha = effectiveAlpha
        val beta = effectiveBeta
        if (alpha != null || beta != null) {
            val a = if (alpha != null) alpha.valueAt(t) * 2.0 - 1.0 else 0.0
            val b = if (beta != null) beta.valueAt(t) * 2.0 - 1.0 else 0.0
            return doubleArrayOf(a.coerceIn(-1.0, 1.0), b.coerceIn(-1.0, 1.0))
        }
        val e1 = scriptE1
        val e2 = scriptE2
        val e3 = scriptE3
        if (e1 != null || e2 != null || e3 != null) {
            val (a, b) = FunscriptTransforms.e123ToAb(
                e1?.valueAt(t) ?: 0.0,
                e2?.valueAt(t) ?: 0.0,
                e3?.valueAt(t) ?: 0.0,
            )
            return doubleArrayOf(a.coerceIn(-1.0, 1.0), b.coerceIn(-1.0, 1.0))
        }
        return null
    }

    /** 四相模式 [e1, e2, e3, e4]，未激活或无可播放轨道时返回 null。 */
    fun sampleFourPhase(now: Double): DoubleArray? {
        if (!isActive) return null
        val t = positionAt(now)
        val e1 = scriptE1
        val e2 = scriptE2
        val e3 = scriptE3
        val e4 = scriptE4
        if (e1 != null || e2 != null || e3 != null || e4 != null) {
            return doubleArrayOf(
                (e1?.valueAt(t) ?: 0.0).coerceIn(0.0, 1.0),
                (e2?.valueAt(t) ?: 0.0).coerceIn(0.0, 1.0),
                (e3?.valueAt(t) ?: 0.0).coerceIn(0.0, 1.0),
                (e4?.valueAt(t) ?: 0.0).coerceIn(0.0, 1.0),
            )
        }
        val alpha = effectiveAlpha
        val beta = effectiveBeta
        if (alpha != null || beta != null) {
            val a = if (alpha != null) alpha.valueAt(t) * 2.0 - 1.0 else 0.0
            val b = if (beta != null) beta.valueAt(t) * 2.0 - 1.0 else 0.0
            val e = FunscriptTransforms.abToE123(a, b)
            return doubleArrayOf(
                e[0].coerceIn(0.0, 1.0),
                e[1].coerceIn(0.0, 1.0),
                e[2].coerceIn(0.0, 1.0),
                0.0,
            )
        }
        return null
    }
}

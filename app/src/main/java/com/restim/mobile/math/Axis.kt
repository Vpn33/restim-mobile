package com.restim.mobile.math

import kotlin.math.max

/** 单调时钟，替代原版 time.time() 作为轴时间基准。 */
object Clock {
    /** 单元测试可注入固定时间；生产环境保持 null。 */
    @Volatile
    internal var testTime: Double? = null

    fun now(): Double = testTime ?: (System.nanoTime() / 1_000_000_000.0)
}

/** 轴接口：与原版 stim_math/axis.py 的 AbstractAxis 对应。 */
interface Axis {
    fun interpolate(t: Double): Double
    fun lastValue(): Double
    fun add(value: Double, interval: Double = 0.0)
    val isFunscript: Boolean get() = false
}

/**
 * 常量轴（原版 ConstantAxis）。用于大多数设置项。
 */
class ConstantAxis(initial: Double) : Axis {
    @Volatile
    var value: Double = initial
        private set

    fun set(v: Double) {
        value = v
    }

    override fun add(value: Double, interval: Double) {
        this.value = value
    }

    override fun interpolate(t: Double): Double = value

    override fun lastValue(): Double = value
}

/**
 * 带短历史的时间轴，完整移植原版 ShortMemoryTimeline + LinearInterpolator。
 * add() 会把值在 max(interval, 1/30) 的时间内线性过渡，使控制变化更平滑。
 */
class TemporalAxis(initialValue: Double) : Axis {
    private val xs = ArrayList<Double>()
    private val ys = ArrayList<Double>()
    private var nonce = 0

    init {
        xs.add(0.0)
        ys.add(initialValue)
    }

    @Synchronized
    override fun add(value: Double, interval: Double) {
        val d = max(interval, 1.0 / 30.0)
        val begin = Clock.now()
        val end = begin + d
        val current = interpLocked(begin)

        val beginIndex = lowerBound(begin)
        val endIndex = lowerBound(end)
        if (beginIndex == 0) {
            // 与原版一致：理论上不会进入，保险起见重置队列
            xs.clear(); ys.clear()
            xs.add(end); ys.add(value)
        } else if (beginIndex == endIndex) {
            trimFrom(endIndex)
            xs.add(begin); ys.add(current)
            xs.add(end); ys.add(value)
        } else {
            trimFrom(endIndex)
            xs.add(end); ys.add(value)
        }

        nonce++
        if (nonce >= 100) {
            nonce = 0
            val cutoff = Clock.now() - 5.0
            if (xs.size > 10 && xs[0] < cutoff) {
                var keepFrom = 0
                while (keepFrom < xs.size - 1 && xs[keepFrom] <= cutoff) keepFrom++
                if (keepFrom > 0) {
                    val nx = ArrayList<Double>(xs.size - keepFrom)
                    val ny = ArrayList<Double>(ys.size - keepFrom)
                    for (i in keepFrom until xs.size) {
                        nx.add(xs[i]); ny.add(ys[i])
                    }
                    xs.clear(); xs.addAll(nx)
                    ys.clear(); ys.addAll(ny)
                }
            }
        }
    }

    private fun trimFrom(index: Int) {
        while (xs.size > index) {
            xs.removeAt(xs.size - 1)
            ys.removeAt(ys.size - 1)
        }
    }

    private fun lowerBound(target: Double): Int {
        // 返回第一个 x >= target 的下标（numpy searchsorted 默认 side='left'）
        var lo = 0
        var hi = xs.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (xs[mid] < target) lo = mid + 1 else hi = mid
        }
        return lo
    }

    @Synchronized
    private fun interpLocked(t: Double): Double {
        val n = xs.size
        if (n == 0) return 0.0
        if (t <= xs[0]) return ys[0]
        if (t >= xs[n - 1]) return ys[n - 1]
        var lo = 0
        var hi = n - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (xs[mid] <= t) lo = mid else hi = mid
        }
        val x0 = xs[lo]
        val x1 = xs[hi]
        if (x1 == x0) return ys[hi]
        val f = (t - x0) / (x1 - x0)
        return ys[lo] + f * (ys[hi] - ys[lo])
    }

    @Synchronized
    override fun interpolate(t: Double): Double = interpLocked(t)

    @Synchronized
    override fun lastValue(): Double = ys[ys.size - 1]
}

/** 布尔轴辅助：轴值 > 0.5 视为 true。 */
fun Axis.asBool(): Boolean = lastValue() > 0.5

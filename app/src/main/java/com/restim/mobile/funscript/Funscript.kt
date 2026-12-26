package com.restim.mobile.funscript

import org.json.JSONArray
import org.json.JSONObject

/**
 * Funscript 数据模型，移植自 restim/funscript/funscript.py。
 * x 为时间（秒），y 为位置（0..1）。文件中 at 为毫秒，pos 为 0..100。
 */
class Funscript(val x: DoubleArray, val y: DoubleArray) {
    val pointCount: Int get() = x.size
    val duration: Double get() = if (x.isEmpty()) 0.0 else x[x.size - 1]

    /** 按时间线性插值，边界保持首尾值（对应 numpy.interp）。 */
    fun valueAt(t: Double): Double = interp(t, x, y)

    companion object {
        fun interp(t: Double, x: DoubleArray, y: DoubleArray): Double {
            if (x.isEmpty()) return 0.0
            val n = x.size
            if (t <= x[0]) return y[0]
            if (t >= x[n - 1]) return y[n - 1]
            var lo = 0
            var hi = n - 1
            while (hi - lo > 1) {
                val mid = (lo + hi) ushr 1
                if (x[mid] <= t) lo = mid else hi = mid
            }
            val x0 = x[lo]
            val x1 = x[hi]
            if (x1 == x0) return y[hi]
            val f = (t - x0) / (x1 - x0)
            return y[lo] + f * (y[hi] - y[lo])
        }

        /** 解析 funscript JSON 文本。 */
        fun parse(json: String): Funscript {
            val text = json.trim().removePrefix("\uFEFF")
            val root = JSONObject(text)
            val actions = root.optJSONArray("actions")
                ?: throw IllegalArgumentException("missing actions")
            val points = ArrayList<Pair<Double, Double>>(actions.length())
            for (i in 0 until actions.length()) {
                val obj = actions.optJSONObject(i) ?: continue
                val at = obj.optDouble("at", Double.NaN)
                val pos = obj.optDouble("pos", Double.NaN)
                if (at.isNaN() || pos.isNaN()) continue
                points.add(at / 1000.0 to pos * 0.01)
            }
            if (points.isEmpty()) throw IllegalArgumentException("empty actions")
            // 与 numpy.interp 一致，要求时间递增
            points.sortBy { it.first }
            val x = DoubleArray(points.size) { points[it].first }
            val y = DoubleArray(points.size) { points[it].second }
            return Funscript(x, y)
        }

        /** 序列化为 restim 兼容的 funscript JSON 文本。 */
        fun toJson(funscript: Funscript): String {
            val actions = JSONArray()
            for (i in 0 until minOf(funscript.x.size, funscript.y.size)) {
                val obj = JSONObject()
                obj.put("at", (funscript.x[i] * 1000.0).toInt())
                obj.put("pos", (funscript.y[i] * 100.0).toInt())
                actions.put(obj)
            }
            val root = JSONObject()
            root.put("actions", actions)
            return root.toString()
        }
    }
}

/** 带输出文件名的转换结果。 */
data class NamedFunscript(val fileName: String, val funscript: Funscript)

/** 从文件名提取 funscript 类型（alpha/beta/e1..e4 等）和基础名。 */
object FunscriptRole {
    private val KNOWN = setOf(
        "alpha", "beta", "gamma",
        "e1", "e2", "e3", "e4",
        "volume", "frequency", "pulse_frequency",
        "pulse_width", "pulse_interval_random", "pulse_rise_time",
    )

    /** 返回文件名中的角色名；普通 xxx.funscript 返回空串。 */
    fun fromFileName(fileName: String): String {
        if (!fileName.lowercase().endsWith(".funscript")) return ""
        val stem = fileName.substring(0, fileName.length - ".funscript".length)
        val parts = stem.split('.')
        if (parts.size < 2) return ""
        val suffix = parts.last().lowercase()
        return if (suffix in KNOWN) suffix else ""
    }

    /** 去掉 .funscript 和可识别的角色后缀后的基础名。 */
    fun baseName(fileName: String): String {
        var base = fileName
        if (base.lowercase().endsWith(".funscript")) {
            base = base.substring(0, base.length - ".funscript".length)
        }
        val parts = base.split('.')
        if (parts.size >= 2 && parts.last().lowercase() in KNOWN) {
            base = parts.dropLast(1).joinToString(".")
        }
        return base.ifEmpty { "funscript" }
    }
}

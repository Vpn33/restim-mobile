package com.restim.mobile.funscript

import java.util.TreeSet
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** 缺少转换所需的 funscript 文件角色。 */
class MissingFunscriptException(val roles: List<String>) : Exception("missing funscript: ${roles.joinToString()}")

/**
 * Funscript 转换算法，移植自 restim:
 * - funscript/funscript_conversion.py::convert_1d_to_2d
 * - funscript_1d_to_2d.py::convert_funscript_radial
 * - qt_ui/funscript_decomposition_dialog.py 的分解/合成转换
 */
object FunscriptConversion {

    /**
     * 1D -> 2D，移植 funscript_conversion.py。
     * 返回 (t, alpha, beta)；每段根据时长生成 2..6 个半圆弧采样点，并按概率翻转弧线方向。
     */
    fun convert1DTo2D(
        funscript: Funscript,
        randomDirectionChangeProbability: Double = 0.1,
        rng: Random = Random.Default,
    ): Triple<DoubleArray, DoubleArray, DoubleArray> {
        val at = funscript.x
        val pos = funscript.y
        var dir = 1.0
        val tOut = ArrayList<Double>()
        val xOut = ArrayList<Double>()
        val yOut = ArrayList<Double>()
        for (i in 0 until pos.size - 1) {
            val startT = at[i]
            val endT = at[i + 1]
            val startP = pos[i]
            val endP = pos[i + 1]
            val duration = endT - startT
            val n = if (startP == endP) {
                1
            } else {
                when {
                    duration <= 0.100 -> 2
                    duration <= 0.200 -> 3
                    duration <= 0.300 -> 4
                    duration <= 0.400 -> 5
                    else -> 6
                }
            }
            val center = (endP + startP) / 2.0
            val r = (startP - endP) / 2.0
            if (rng.nextDouble() < randomDirectionChangeProbability) {
                dir = -dir
            }
            for (k in 0 until n) {
                val tk = duration * k / n
                val theta = PI * k / n
                tOut.add(tk + startT)
                xOut.add(center + r * cos(theta))
                yOut.add(r * dir * sin(theta) + 0.5)
            }
        }
        return Triple(tOut.toDoubleArray(), xOut.toDoubleArray(), yOut.toDoubleArray())
    }

    /**
     * 1D -> 2D 径向转换，移植 funscript_1d_to_2d.py::convert_funscript_radial。
     * 每段按 pointsPerSecond 采样半圆，半径 = (start_p - end_p) / 2。
     */
    fun convert1DTo2DRadial(
        funscript: Funscript,
        pointsPerSecond: Double = 25.0,
    ): Triple<DoubleArray, DoubleArray, DoubleArray> {
        val at = funscript.x
        val pos = funscript.y
        val tOut = ArrayList<Double>()
        val xOut = ArrayList<Double>()
        val yOut = ArrayList<Double>()
        for (i in 0 until pos.size - 1) {
            val startT = at[i]
            val endT = at[i + 1]
            val startP = pos[i]
            val endP = pos[i + 1]
            val duration = endT - startT
            val n = max(duration * pointsPerSecond, 1.0).toInt()
            val center = (endP + startP) / 2.0
            val r = (startP - endP) / 2.0
            for (k in 0 until n) {
                val tk = duration * k / n
                val theta = PI * k / n
                tOut.add(tk + startT)
                xOut.add(center + r * cos(theta))
                yOut.add(r * sin(theta) + 0.5)
            }
        }
        return Triple(tOut.toDoubleArray(), xOut.toDoubleArray(), yOut.toDoubleArray())
    }

    private fun unionTimestamps(vararg scripts: Funscript): DoubleArray {
        val set = TreeSet<Double>()
        for (s in scripts) for (v in s.x) set.add(v)
        return set.toDoubleArray()
    }

    fun convertAbToE123(alpha: Funscript, beta: Funscript): Triple<Funscript, Funscript, Funscript> {
        val timestamps = unionTimestamps(alpha, beta)
        val e1 = DoubleArray(timestamps.size)
        val e2 = DoubleArray(timestamps.size)
        val e3 = DoubleArray(timestamps.size)
        for (i in timestamps.indices) {
            val t = timestamps[i]
            val a = alpha.valueAt(t) * 2.0 - 1.0
            val b = beta.valueAt(t) * 2.0 - 1.0
            val e = FunscriptTransforms.abToE123(a, b)
            e1[i] = e[0]; e2[i] = e[1]; e3[i] = e[2]
        }
        return Triple(Funscript(timestamps, e1), Funscript(timestamps, e2), Funscript(timestamps, e3))
    }

    fun convertE123ToAb(e1Fs: Funscript, e2Fs: Funscript, e3Fs: Funscript): Pair<Funscript, Funscript> {
        val timestamps = unionTimestamps(e1Fs, e2Fs, e3Fs)
        val aOut = DoubleArray(timestamps.size)
        val bOut = DoubleArray(timestamps.size)
        for (i in timestamps.indices) {
            val t = timestamps[i]
            val (a, b) = FunscriptTransforms.e123ToAb(
                e1Fs.valueAt(t), e2Fs.valueAt(t), e3Fs.valueAt(t)
            )
            aOut[i] = (a + 1.0) / 2.0
            bOut[i] = (b + 1.0) / 2.0
        }
        return Funscript(timestamps, aOut) to Funscript(timestamps, bOut)
    }

    fun convertAbcToE1234(
        alpha: Funscript, beta: Funscript, gamma: Funscript,
    ): List<Funscript> {
        val timestamps = unionTimestamps(alpha, beta, gamma)
        val outs = Array(4) { DoubleArray(timestamps.size) }
        for (i in timestamps.indices) {
            val t = timestamps[i]
            val a = alpha.valueAt(t) * 2.0 - 1.0
            val b = beta.valueAt(t) * 2.0 - 1.0
            val c = gamma.valueAt(t) * 2.0 - 1.0
            val e = FunscriptTransforms.abcToE1234(a, b, c)
            for (k in 0..3) outs[k][i] = e[k]
        }
        return outs.map { Funscript(timestamps, it) }
    }

    fun convertE1234ToAbc(
        e1Fs: Funscript, e2Fs: Funscript, e3Fs: Funscript, e4Fs: Funscript,
    ): List<Funscript> {
        val timestamps = unionTimestamps(e1Fs, e2Fs, e3Fs, e4Fs)
        val n = timestamps.size
        val e1 = DoubleArray(n) { e1Fs.valueAt(timestamps[it]) }
        val e2 = DoubleArray(n) { e2Fs.valueAt(timestamps[it]) }
        val e3 = DoubleArray(n) { e3Fs.valueAt(timestamps[it]) }
        val e4 = DoubleArray(n) { e4Fs.valueAt(timestamps[it]) }
        val abc = FunscriptTransforms.e1234ToAbcSeries(e1, e2, e3, e4)
        val outs = Array(3) { k ->
            DoubleArray(n) { i -> (abc[k][i] + 1.0) / 2.0 }
        }
        return outs.map { Funscript(timestamps, it) }
    }
}

/** 转换模式编号（与 UI 下拉顺序一致）。 */
object FunscriptConvertMode {
    const val ONE_D_TO_2D_RADIAL = 0
    const val ONE_D_TO_2D_RANDOM = 1
    const val AB_TO_E123 = 2
    const val E123_TO_AB = 3
    const val ABC_TO_E1234 = 4
    const val E1234_TO_ABC = 5
}

/** 将已加载的 funscript 按模式转换为待保存的文件列表。 */
object FunscriptConvertService {

    private fun requireRole(files: List<LoadedFunscript>, role: String): Funscript {
        return files.firstOrNull { it.role == role }?.script
            ?: throw MissingFunscriptException(listOf(role))
    }

    private fun plainSource(files: List<LoadedFunscript>): LoadedFunscript {
        return files.firstOrNull { it.role.isEmpty() }
            ?: files.singleOrNull()
            ?: throw MissingFunscriptException(listOf("1D .funscript"))
    }

    private fun named(base: String, suffix: String, funscript: Funscript) =
        NamedFunscript("$base.$suffix.funscript", funscript)

    fun convert(
        mode: Int,
        randomDirectionChangeProbability: Double,
        files: List<LoadedFunscript>,
    ): List<NamedFunscript> {
        if (files.isEmpty()) throw MissingFunscriptException(listOf("funscript"))
        return when (mode) {
            FunscriptConvertMode.ONE_D_TO_2D_RADIAL -> {
                val src = plainSource(files)
                val base = FunscriptRole.baseName(src.fileName)
                val (t, x, y) = FunscriptConversion.convert1DTo2DRadial(src.script)
                listOf(
                    named(base, "alpha", Funscript(t, x)),
                    named(base, "beta", Funscript(t, y)),
                )
            }
            FunscriptConvertMode.ONE_D_TO_2D_RANDOM -> {
                val src = plainSource(files)
                val base = FunscriptRole.baseName(src.fileName)
                val (t, x, y) = FunscriptConversion.convert1DTo2D(
                    src.script, randomDirectionChangeProbability.coerceIn(0.0, 1.0)
                )
                listOf(
                    named(base, "alpha", Funscript(t, x)),
                    named(base, "beta", Funscript(t, y)),
                )
            }
            FunscriptConvertMode.AB_TO_E123 -> {
                val alpha = requireRole(files, "alpha")
                val beta = requireRole(files, "beta")
                val base = FunscriptRole.baseName(
                    files.firstOrNull { it.role == "alpha" }?.fileName ?: "funscript"
                )
                val (e1, e2, e3) = FunscriptConversion.convertAbToE123(alpha, beta)
                listOf(
                    named(base, "e1", e1),
                    named(base, "e2", e2),
                    named(base, "e3", e3),
                )
            }
            FunscriptConvertMode.E123_TO_AB -> {
                val e1 = requireRole(files, "e1")
                val e2 = requireRole(files, "e2")
                val e3 = requireRole(files, "e3")
                val base = FunscriptRole.baseName(
                    files.firstOrNull { it.role == "e1" }?.fileName ?: "funscript"
                )
                val (alpha, beta) = FunscriptConversion.convertE123ToAb(e1, e2, e3)
                listOf(
                    named(base, "alpha", alpha),
                    named(base, "beta", beta),
                )
            }
            FunscriptConvertMode.ABC_TO_E1234 -> {
                val alpha = requireRole(files, "alpha")
                val beta = requireRole(files, "beta")
                val gamma = requireRole(files, "gamma")
                val base = FunscriptRole.baseName(
                    files.firstOrNull { it.role == "alpha" }?.fileName ?: "funscript"
                )
                val outs = FunscriptConversion.convertAbcToE1234(alpha, beta, gamma)
                listOf(
                    named(base, "e1", outs[0]),
                    named(base, "e2", outs[1]),
                    named(base, "e3", outs[2]),
                    named(base, "e4", outs[3]),
                )
            }
            FunscriptConvertMode.E1234_TO_ABC -> {
                val e1 = requireRole(files, "e1")
                val e2 = requireRole(files, "e2")
                val e3 = requireRole(files, "e3")
                val e4 = requireRole(files, "e4")
                val base = FunscriptRole.baseName(
                    files.firstOrNull { it.role == "e1" }?.fileName ?: "funscript"
                )
                val outs = FunscriptConversion.convertE1234ToAbc(e1, e2, e3, e4)
                listOf(
                    named(base, "alpha", outs[0]),
                    named(base, "beta", outs[1]),
                    named(base, "gamma", outs[2]),
                )
            }
            else -> throw IllegalArgumentException("unknown conversion mode $mode")
        }
    }
}

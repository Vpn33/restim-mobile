package com.restim.mobile.pattern

import com.restim.mobile.math.Axis
import com.restim.mobile.math.pyMod

/** 四相图案基类（对应 qt_ui/patterns/fourphase/base.py）。 */
abstract class FourPhasePattern {
    abstract val name: String
    /** 返回 [a, b, c, d]，每个分量 0..1 左右。 */
    abstract fun update(dt: Double): DoubleArray
}

/** 四相“鼠标”图案：直接保存并写入四路强度轴。 */
class MousePattern4(
    private val intensityA: Axis,
    private val intensityB: Axis,
    private val intensityC: Axis,
    private val intensityD: Axis,
) : FourPhasePattern() {
    override val name: String get() = "mouse"

    // 故意设成不同初值以触发首次显示刷新（与原版一致）
    private var a = 0.9999
    private var b = 1.0
    private var c = 1.0
    private var d = 1.0

    fun mouseEvent(aIn: Double, bIn: Double, cIn: Double, dIn: Double) {
        intensityA.add(aIn); intensityB.add(bIn); intensityC.add(cIn); intensityD.add(dIn)
        a = aIn; b = bIn; c = cIn; d = dIn
    }

    fun mouseEventE1(v: Double) { intensityA.add(v); a = v }
    fun mouseEventE2(v: Double) { intensityB.add(v); b = v }
    fun mouseEventE3(v: Double) { intensityC.add(v); c = v }
    fun mouseEventE4(v: Double) { intensityD.add(v); d = v }

    override fun update(dt: Double): DoubleArray = doubleArrayOf(a, b, c, d)

    fun useLagCompensation(): Boolean {
        val posA = a; val posB = b; val posC = c; val posD = d
        return !(posA == intensityA.lastValue() && posB == intensityB.lastValue() &&
            posC == intensityC.lastValue() && posD == intensityD.lastValue())
    }
}

/** 四相序列图案：在若干四维顶点之间循环线性插值。 */
class SequencePattern(private val _name: String, sequence: List<DoubleArray>) : FourPhasePattern() {
    override val name: String get() = _name
    private val sequence: Array<DoubleArray>
    private var index = 0.0

    init {
        val list = ArrayList<DoubleArray>()
        list.addAll(sequence)
        list.add(sequence[0].copyOf())
        this.sequence = list.toTypedArray()
    }

    override fun update(dt: Double): DoubleArray {
        index = pyMod(index + dt / 2.0, (sequence.size - 1).toDouble())
        val xp = DoubleArray(sequence.size) { it.toDouble() }
        val out = DoubleArray(4)
        for (dim in 0..3) {
            // np.interp(index, xp, sequence[:, dim])
            val x = index
            val n = xp.size
            var valAt: Double
            when {
                x <= xp[0] -> valAt = sequence[0][dim]
                x >= xp[n - 1] -> valAt = sequence[n - 1][dim]
                else -> {
                    var i = 0
                    while (i < n - 2 && xp[i + 1] < x) i++
                    val t = (x - xp[i]) / (xp[i + 1] - xp[i])
                    valAt = sequence[i][dim] + t * (sequence[i + 1][dim] - sequence[i][dim])
                }
            }
            out[dim] = valAt
        }
        return out
    }
}

/** 四相序列顶点（对应 qt_ui/patterns/fourphase_patterns.py 中的 POINTS）。 */
object FourPhasePoints {
    val A = doubleArrayOf(1.0, .33, .33, .33)
    val B = doubleArrayOf(.33, 1.0, .33, .33)
    val C = doubleArrayOf(.33, .33, 1.0, .33)
    val D = doubleArrayOf(.33, .33, .33, 1.0)

    val AB = doubleArrayOf(1.0, 1.0, 0.0, 0.0)
    val AC = doubleArrayOf(1.0, 0.0, 1.0, 0.0)
    val AD = doubleArrayOf(1.0, 0.0, 0.0, 1.0)
    val BC = doubleArrayOf(0.0, 1.0, 1.0, 0.0)
    val BD = doubleArrayOf(0.0, 1.0, 0.0, 1.0)
    val CD = doubleArrayOf(0.0, 0.0, 1.0, 1.0)

    val ABC = doubleArrayOf(1.0, 1.0, 1.0, 0.0)
    val ABD = doubleArrayOf(1.0, 1.0, 0.0, 1.0)
    val ACD = doubleArrayOf(1.0, 0.0, 1.0, 1.0)
    val BCD = doubleArrayOf(0.0, 1.0, 1.0, 1.0)

    val CENTER = doubleArrayOf(1.0, 1.0, 1.0, 1.0)
}

/** 自定义四相图案：由若干顶点名称按顺序组成队列。 */
data class CustomFourPhasePattern(val name: String, val points: List<String>)

/** 自定义图案队列可用的顶点目录（名称 → 四维强度向量）。 */
object FourPhasePointCatalog {
    val names: List<String> = listOf(
        "A", "B", "C", "D",
        "AB", "AC", "AD", "BC", "BD", "CD",
        "ABC", "ABD", "ACD", "BCD",
        "CENTER",
    )

    private val vectors: Map<String, DoubleArray> = mapOf(
        "A" to FourPhasePoints.A,
        "B" to FourPhasePoints.B,
        "C" to FourPhasePoints.C,
        "D" to FourPhasePoints.D,
        "AB" to FourPhasePoints.AB,
        "AC" to FourPhasePoints.AC,
        "AD" to FourPhasePoints.AD,
        "BC" to FourPhasePoints.BC,
        "BD" to FourPhasePoints.BD,
        "CD" to FourPhasePoints.CD,
        "ABC" to FourPhasePoints.ABC,
        "ABD" to FourPhasePoints.ABD,
        "ACD" to FourPhasePoints.ACD,
        "BCD" to FourPhasePoints.BCD,
        "CENTER" to FourPhasePoints.CENTER,
    )

    fun vector(name: String): DoubleArray? = vectors[name]
}

/** 根据顶点名称列表创建自定义四相序列图案；存在非法或空队列时返回 null。 */
fun createCustomFourPhasePattern(name: String, pointNames: List<String>): SequencePattern? {
    if (pointNames.isEmpty()) return null
    val vectors = ArrayList<DoubleArray>(pointNames.size)
    for (key in pointNames) {
        val v = FourPhasePointCatalog.vector(key) ?: return null
        vectors.add(v)
    }
    return SequencePattern(name, vectors)
}

/** 创建与原版顺序一致的四相图案列表。 */
fun createFourPhasePatterns(mouse: MousePattern4): List<FourPhasePattern> {
    val P = FourPhasePoints
    return listOf(
        mouse,
        SequencePattern("seq A→B→C→D", listOf(P.A, P.B, P.C, P.D)),
        SequencePattern("seq A→B→D→C", listOf(P.A, P.B, P.D, P.C)),
        SequencePattern("seq A→C→B→D", listOf(P.A, P.C, P.B, P.D)),
        SequencePattern("seq A→C→D→B", listOf(P.A, P.C, P.D, P.B)),
        SequencePattern("seq A→D→B→C", listOf(P.A, P.D, P.B, P.C)),
        SequencePattern("seq A→D→C→B", listOf(P.A, P.D, P.C, P.B)),

        SequencePattern("seq A→B→C→D (slow)", listOf(P.A, P.AB, P.B, P.BC, P.C, P.CD, P.D, P.AD)),

        SequencePattern("seq AB→BC→CD→AD", listOf(P.AB, P.BC, P.CD, P.AD)),
        SequencePattern("seq AB→BD→CD→AC", listOf(P.AB, P.BD, P.CD, P.AC)),

        SequencePattern("seq A→B→C→D→C→B", listOf(P.A, P.B, P.C, P.D, P.C, P.B)),
        SequencePattern("seq A→B→A→C→A→D", listOf(P.A, P.B, P.A, P.C, P.A, P.D)),

        SequencePattern("A <-> B", listOf(P.A, P.AB, P.B, P.AB)),
        SequencePattern("A <-> C", listOf(P.A, P.AC, P.C, P.AC)),
        SequencePattern("A <-> D", listOf(P.A, P.AD, P.D, P.AD)),
        SequencePattern("B <-> C", listOf(P.B, P.BC, P.C, P.BC)),

        SequencePattern("A <-> center", listOf(P.A, P.CENTER)),
        SequencePattern("B <-> center", listOf(P.B, P.CENTER)),
        SequencePattern("C <-> center", listOf(P.C, P.CENTER)),
        SequencePattern("D <-> center", listOf(P.D, P.CENTER)),

        SequencePattern("A+D <-> center", listOf(P.AD, P.CENTER)),
        SequencePattern("B+C <-> center", listOf(P.BC, P.CENTER)),

        SequencePattern("A + [B→C→D]", listOf(P.AB, P.AC, P.AD)),
        SequencePattern("A + [B→C→D] (slow)", listOf(P.AB, P.ABC, P.AC, P.ACD, P.AD, P.ABD)),
        SequencePattern("A + [B→C→D] (center)", listOf(P.AB, P.CENTER, P.AC, P.CENTER, P.AD, P.CENTER)),
    )
}

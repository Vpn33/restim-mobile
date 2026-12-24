package com.restim.mobile.math

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/** 四相电极图（独立电极视图）用到的几何与坐标换算，逐行移植原版 fourphase_widget_individual_electrodes.py。 */
object FourPhaseMath {
    private const val TRIANGLE_SCALE = 1.3
    private val TRIANGLE_UP = doubleArrayOf(0.0, -TRIANGLE_SCALE)
    private val TRIANGLE_LEFT = doubleArrayOf(TRIANGLE_SCALE * SQRT3 / 2.0, TRIANGLE_SCALE * 0.5)
    private val TRIANGLE_RIGHT = doubleArrayOf(-TRIANGLE_SCALE * SQRT3 / 2.0, TRIANGLE_SCALE * 0.5)

    private val GRID_ORIGIN = doubleArrayOf(0.5, 1.5)
    private val GRID_RIGHT = doubleArrayOf(1.0, 0.0)
    private val GRID_SKEWED_UP = doubleArrayOf(0.5, -SQRT3 / 2.0)

    // GRID_BASIS = np.array([GRID_RIGHT, GRID_SKEWED_UP]).T * TRIANGLE_SCALE
    private val GRID_BASIS = arrayOf(
        doubleArrayOf(GRID_RIGHT[0] * TRIANGLE_SCALE, GRID_SKEWED_UP[0] * TRIANGLE_SCALE),
        doubleArrayOf(GRID_RIGHT[1] * TRIANGLE_SCALE, GRID_SKEWED_UP[1] * TRIANGLE_SCALE),
    )
    private val GRID_BASIS_INV: Array<DoubleArray> = run {
        val a = GRID_BASIS[0][0]; val b = GRID_BASIS[0][1]
        val c = GRID_BASIS[1][0]; val d = GRID_BASIS[1][1]
        val det = a * d - b * c
        arrayOf(
            doubleArrayOf(d / det, -b / det),
            doubleArrayOf(-c / det, a / det),
        )
    }

    data class TriIndex(val u: Int, val v: Int, val up: Boolean)

    class Triangle(val index: TriIndex) {
        val centerX: Double
        val centerY: Double
        val basis: Array<DoubleArray>
        val colorIndex: Int

        init {
            val p = index.u + (if (index.up) 1.0 / 3.0 else 2.0 / 3.0)
            val q = index.v + (if (index.up) 1.0 / 3.0 else 2.0 / 3.0)
            centerX = GRID_ORIGIN[0] + GRID_BASIS[0][0] * p + GRID_BASIS[0][1] * q
            centerY = GRID_ORIGIN[1] + GRID_BASIS[1][0] * p + GRID_BASIS[1][1] * q
            basis = triangleBasis(index)
            val odd = pyMod(index.v.toDouble(), 2.0).toInt() == 1
            colorIndex = if (odd) {
                pyMod((index.u * 2 + 2 + (if (index.up) 1 else 0)).toDouble(), 4.0).toInt()
            } else {
                pyMod((index.u * 2 + 1 - (if (index.up) 1 else 0)).toDouble(), 4.0).toInt()
            }
        }

        fun intensityToScene(triplet: DoubleArray): DoubleArray {
            val bary = intensityToBarycentric(triplet)
            var x = centerX
            var y = centerY
            for (k in 0..2) {
                x += basis[k][0] * bary[k]
                y += basis[k][1] * bary[k]
            }
            return doubleArrayOf(x, y)
        }
    }

    private fun triangleBasis(index: TriIndex): Array<DoubleArray> {
        val odd = pyMod(index.v.toDouble(), 2.0).toInt() == 1
        val raw: List<DoubleArray> = if (odd) {
            listOf(TRIANGLE_LEFT, TRIANGLE_UP, TRIANGLE_RIGHT)
        } else {
            listOf(TRIANGLE_RIGHT, TRIANGLE_UP, TRIANGLE_LEFT)
        }
        return Array(3) { i ->
            val vx = raw[i][0] / SQRT3
            val vy = raw[i][1] / SQRT3
            if (index.up) doubleArrayOf(vx, vy) else doubleArrayOf(vx, -vy)
        }
    }

    /** 界面中绘制的 24 个三角形（顺序与原版一致，决定坐标层叠与圆点映射）。 */
    val TRIANGLES: List<Triangle> = listOf(
        TriIndex(-2, 1, false),
        TriIndex(-1, 1, true), TriIndex(-1, 1, false),
        TriIndex(0, 1, true), TriIndex(0, 1, false),
        TriIndex(1, 1, true), TriIndex(1, 1, false),
        TriIndex(2, 1, true),
        TriIndex(-1, 0, true), TriIndex(-1, 0, false),
        TriIndex(0, 0, true), TriIndex(0, 0, false),
        TriIndex(1, 0, true), TriIndex(1, 0, false),
        TriIndex(2, 0, true), TriIndex(2, 0, false),
        TriIndex(-1, -1, false),
        TriIndex(0, -1, true), TriIndex(0, -1, false),
        TriIndex(1, -1, true), TriIndex(1, -1, false),
        TriIndex(2, -1, true), TriIndex(2, -1, false),
        TriIndex(3, -1, true),
    ).map { Triangle(it) }

    fun screenPosToIndex(x: Double, y: Double): TriIndex {
        val dx = x - GRID_ORIGIN[0]
        val dy = y - GRID_ORIGIN[1]
        val u = GRID_BASIS_INV[0][0] * dx + GRID_BASIS_INV[0][1] * dy
        val v = GRID_BASIS_INV[1][0] * dx + GRID_BASIS_INV[1][1] * dy
        val up = (pyMod(u, 1.0) + pyMod(v, 1.0)) <= 1.0
        return TriIndex(floor(u).toInt(), floor(v).toInt(), up)
    }

    fun intensityToBarycentric(triplet: DoubleArray): DoubleArray {
        val bary = DoubleArray(triplet.size) { 1.0 - triplet[it] }
        var sum = 0.0
        for (b in bary) sum += b
        val denom = max(sum, 0.01)
        return DoubleArray(bary.size) { bary[it] / denom }
    }

    fun barycentricToIntensity(barycentric: DoubleArray): DoubleArray {
        val maximum = barycentric.max()
        val intens = DoubleArray(barycentric.size) {
            if (maximum == 0.0) 1.0 else 1.0 - barycentric[it] / maximum
        }
        var sum = 0.0
        for (v in intens) sum += v
        if (sum < 1.0) {
            val add = (1.0 - sum) / 3.0
            for (i in intens.indices) intens[i] += add
        }
        return intens
    }

    fun barycentricCoords(px: Double, py: Double, a: DoubleArray, b: DoubleArray, c: DoubleArray): DoubleArray {
        val x = px; val y = py
        val x1 = a[0]; val y1 = a[1]
        val x2 = b[0]; val y2 = b[1]
        val x3 = c[0]; val y3 = c[1]
        val denom = (y2 - y3) * (x1 - x3) + (x3 - x2) * (y1 - y3)
        if (denom == 0.0) return doubleArrayOf(0.0, 0.0, 1.0)
        val alpha = ((y2 - y3) * (x - x3) + (x3 - x2) * (y - y3)) / denom
        val beta = ((y3 - y1) * (x - x3) + (x1 - x3) * (y - y3)) / denom
        val gamma = 1.0 - alpha - beta
        return doubleArrayOf(alpha, beta, gamma)
    }

    /** 把触控点（场景坐标 0..4 区域）换算成四路强度 [a,b,c,d]；对应 TrianglesMouseGrabber.update_pos。 */
    fun touchTrianglesToIntensities(x: Double, y: Double): DoubleArray {
        val index = screenPosToIndex(x, y)
        val tri = Triangle(index)
        val bary = barycentricCoords(x - tri.centerX, y - tri.centerY, tri.basis[0], tri.basis[1], tri.basis[2])
        val intens = barycentricToIntensity(bary)
        return when (tri.colorIndex) {
            0 -> doubleArrayOf(1.0, intens[0], intens[1], intens[2])
            1 -> doubleArrayOf(intens[2], 1.0, intens[0], intens[1])
            2 -> doubleArrayOf(intens[1], intens[2], 1.0, intens[0])
            else -> doubleArrayOf(intens[0], intens[1], intens[2], 1.0)
        }
    }

    fun distanceFromCenter(triplet: DoubleArray): Double {
        var sum = 0.0
        for (v in triplet) sum += v
        return 1.0 - (sum - 1.0) / 2.0
    }
}

package dev.pocketcad.model

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A sketch / placement plane: origin [o] and unit axes [u] (sketch X), [v] (sketch Y); [n] = u × v points
 * out of the face. Points on it are given as (x, y) along u and v, and a height along n.
 */
class Plane(o: DoubleArray, u: DoubleArray, v: DoubleArray) {
    val o: DoubleArray = o.copyOf()
    val u: DoubleArray
    val v: DoubleArray
    val n: DoubleArray

    init {
        // made exactly orthonormal again (the axes come rounded from the saved text)
        val uu = unit(u)
        val nn = unit(cross(uu, v))
        this.u = uu
        this.n = nn
        this.v = cross(nn, uu)
    }

    /** True for a plane parallel to the XY plane with the usual axes (sketch X/Y = world X/Y). */
    val isLevel: Boolean get() = u[0] > 1 - 1e-9 && v[1] > 1 - 1e-9

    fun toWorld(x: Double, y: Double, h: Double = 0.0) = DoubleArray(3) { o[it] + u[it] * x + v[it] * y + n[it] * h }

    /** (x, y, height) of world point [p]. */
    fun toLocal(p: DoubleArray): DoubleArray {
        val d = DoubleArray(3) { p[it] - o[it] }
        return doubleArrayOf(dot(d, u), dot(d, v), dot(d, n))
    }

    /** A world direction in plane axes. */
    fun dirToLocal(d: DoubleArray) = doubleArrayOf(dot(d, u), dot(d, v), dot(d, n))

    /**
     * Angles (rx, ry, rz, degrees; turned X, then Y, then Z as the core does) of a shape turned by [local]
     * (rx, ry, rz in plane axes) and then laid on this plane.
     */
    fun worldAngles(local: DoubleArray): DoubleArray {
        val l = rotMatrix(local[0], local[1], local[2])
        val f = arrayOf(doubleArrayOf(u[0], v[0], n[0]), doubleArrayOf(u[1], v[1], n[1]), doubleArrayOf(u[2], v[2], n[2]))
        val r = Array(3) { i -> DoubleArray(3) { j -> (0..2).sumOf { k -> f[i][k] * l[k][j] } } }
        return eulerOf(r)
    }

    fun encode(): String = PLANE_PREFIX + (o.toList() + u.toList() + v.toList()).joinToString(",") { specNum(roundTiny(it)) }

    override fun equals(other: Any?): Boolean = other is Plane && encode() == other.encode()
    override fun hashCode(): Int = encode().hashCode()

    companion object {
        /** "XY 面 (Z 5)", "YZ 面 (X 0)", "ZX 面 (Y -3)" for a plane square to an axis; null otherwise. */
        fun axisName(p: Plane): String? {
            val ax = (0..2).firstOrNull { abs(p.n[it]) > 0.9999 } ?: return null
            val name = when (ax) { 0 -> "YZ"; 1 -> "ZX"; else -> "XY" }
            return "$name 面 (${"XYZ"[ax]} ${fmt(roundMm(p.o[ax]), 1)})"
        }

        /** The level plane at height [z] (sketch X/Y = world X/Y). */
        fun level(z: Double) = Plane(doubleArrayOf(0.0, 0.0, z), doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0))

        /**
         * The plane through [p] facing [normal]. Its origin is the world origin moved onto it; sketch X runs
         * level (X itself on faces looking up or down), sketch Y up the face — what the camera shows looking at it.
         */
        fun facing(p: DoubleArray, normal: DoubleArray): Plane {
            val nn = unit(normal)
            val u = if (abs(nn[2]) > 0.9999) doubleArrayOf(1.0, 0.0, 0.0) else unit(cross(doubleArrayOf(0.0, 0.0, 1.0), nn))
            val v = cross(nn, u)
            val d = dot(p, nn)
            return Plane(DoubleArray(3) { nn[it] * d }, u, v)
        }

        fun decode(s: String): Plane? {
            if (!s.startsWith(PLANE_PREFIX)) return null
            val t = s.removePrefix(PLANE_PREFIX).split(',').mapNotNull { it.trim().toDoubleOrNull() }
            if (t.size != 9) return null
            return Plane(t.subList(0, 3).toDoubleArray(), t.subList(3, 6).toDoubleArray(), t.subList(6, 9).toDoubleArray())
        }

        /** Rotation matrix of angles (degrees) turned X, then Y, then Z. */
        fun rotMatrix(rx: Double, ry: Double, rz: Double): Array<DoubleArray> {
            val a = Math.toRadians(rx); val b = Math.toRadians(ry); val c = Math.toRadians(rz)
            val ca = cos(a); val sa = sin(a); val cb = cos(b); val sb = sin(b); val cc = cos(c); val sc = sin(c)
            return arrayOf(
                doubleArrayOf(cc * cb, cc * sb * sa - sc * ca, cc * sb * ca + sc * sa),
                doubleArrayOf(sc * cb, sc * sb * sa + cc * ca, sc * sb * ca - cc * sa),
                doubleArrayOf(-sb, cb * sa, cb * ca),
            )
        }

        /** Angles (rx, ry, rz, degrees) of rotation matrix [r] (see [rotMatrix]). */
        fun eulerOf(r: Array<DoubleArray>): DoubleArray {
            val sb = (-r[2][0]).coerceIn(-1.0, 1.0)
            return if (abs(sb) > 1 - 1e-9) {
                doubleArrayOf(0.0, Math.toDegrees(asin(sb)), Math.toDegrees(atan2(-r[0][1], r[1][1]))).map(::cleanDeg).toDoubleArray()
            } else {
                doubleArrayOf(Math.toDegrees(atan2(r[2][1], r[2][2])), Math.toDegrees(asin(sb)), Math.toDegrees(atan2(r[1][0], r[0][0])))
                    .map(::cleanDeg).toDoubleArray()
            }
        }

        private fun cleanDeg(d: Double): Double = Math.round(d * 1e6) / 1e6
        private fun roundTiny(d: Double): Double = if (abs(d) < 1e-9) 0.0 else d

        fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
        fun unit(a: DoubleArray): DoubleArray {
            val l = sqrt(dot(a, a)).coerceAtLeast(1e-12)
            return DoubleArray(3) { a[it] / l }
        }

        /** "上向きの面", "+X 向きの面", "斜めの面": which way a face looks. */
        fun directionName(n: DoubleArray): String = when {
            n[2] > 0.999 -> "上向き"
            n[2] < -0.999 -> "下向き"
            n[0] > 0.999 -> "+X 向き"
            n[0] < -0.999 -> "-X 向き"
            n[1] > 0.999 -> "+Y 向き"
            n[1] < -0.999 -> "-Y 向き"
            else -> "斜め"
        }
    }
}

/** Placement face given as a fixed plane (a flat face of the part picked in the 3D view). */
const val PLANE_PREFIX = "pl:"

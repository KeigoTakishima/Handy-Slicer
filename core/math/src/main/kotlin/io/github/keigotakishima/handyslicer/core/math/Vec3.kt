package io.github.keigotakishima.handyslicer.core.math

import kotlin.math.sqrt

/** 3 次元ベクトル（不変）。単位は mm。 */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    operator fun div(s: Float) = Vec3(x / s, y / s, z / s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)

    /** 成分ごとの積。 */
    fun mul(o: Vec3) = Vec3(x * o.x, y * o.y, z * o.z)
    fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length() = sqrt(dot(this))
    fun normalized(): Vec3 {
        val l = length()
        return if (l < 1e-12f) this else this / l
    }

    operator fun get(axis: Int): Float = when (axis) {
        0 -> x
        1 -> y
        2 -> z
        else -> throw IndexOutOfBoundsException("axis $axis")
    }

    fun with(axis: Int, value: Float): Vec3 = when (axis) {
        0 -> copy(x = value)
        1 -> copy(y = value)
        2 -> copy(z = value)
        else -> throw IndexOutOfBoundsException("axis $axis")
    }

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
        val ONE = Vec3(1f, 1f, 1f)
        val UNIT_X = Vec3(1f, 0f, 0f)
        val UNIT_Y = Vec3(0f, 1f, 0f)
        val UNIT_Z = Vec3(0f, 0f, 1f)
    }
}

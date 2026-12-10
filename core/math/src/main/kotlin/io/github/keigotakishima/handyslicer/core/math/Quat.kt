package io.github.keigotakishima.handyslicer.core.math

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 回転を表す単位クォータニオン（不変）。 */
data class Quat(val x: Float, val y: Float, val z: Float, val w: Float) {

    /** 合成。`a * b` は「b を適用してから a を適用」する回転。 */
    operator fun times(q: Quat) = Quat(
        w * q.x + x * q.w + y * q.z - z * q.y,
        w * q.y - x * q.z + y * q.w + z * q.x,
        w * q.z + x * q.y - y * q.x + z * q.w,
        w * q.w - x * q.x - y * q.y - z * q.z,
    )

    fun conjugate() = Quat(-x, -y, -z, w)

    fun normalized(): Quat {
        val l = sqrt(x * x + y * y + z * z + w * w)
        return if (l < 1e-12f) IDENTITY else Quat(x / l, y / l, z / l, w / l)
    }

    /** ベクトルを回転する。 */
    fun rotate(v: Vec3): Vec3 {
        val u = Vec3(x, y, z)
        val t = u.cross(v) * 2f
        return v + t * w + u.cross(t)
    }

    /**
     * オイラー角（度）に変換する。X → Y → Z の順に固定軸で回した角度。
     * Bambu Studio の回転欄と同じ考え方（表示用）。
     */
    fun toEulerDegrees(): Vec3 {
        val sinrCosp = 2f * (w * x + y * z)
        val cosrCosp = 1f - 2f * (x * x + y * y)
        val rx = atan2(sinrCosp, cosrCosp)
        val sinp = 2f * (w * y - z * x)
        val ry = if (abs(sinp) >= 1f) (Math.PI.toFloat() / 2f) * kotlin.math.sign(sinp) else asin(sinp)
        val sinyCosp = 2f * (w * z + x * y)
        val cosyCosp = 1f - 2f * (y * y + z * z)
        val rz = atan2(sinyCosp, cosyCosp)
        return Vec3(Math.toDegrees(rx.toDouble()).toFloat(), Math.toDegrees(ry.toDouble()).toFloat(), Math.toDegrees(rz.toDouble()).toFloat())
    }

    companion object {
        val IDENTITY = Quat(0f, 0f, 0f, 1f)

        fun fromAxisAngle(axis: Vec3, radians: Float): Quat {
            val a = axis.normalized()
            val s = sin(radians / 2f)
            return Quat(a.x * s, a.y * s, a.z * s, cos(radians / 2f)).normalized()
        }

        fun fromAxisAngleDegrees(axis: Vec3, degrees: Float) =
            fromAxisAngle(axis, Math.toRadians(degrees.toDouble()).toFloat())

        /** X → Y → Z の順に固定軸で回すオイラー角（度）から作る。 */
        fun fromEulerDegrees(e: Vec3): Quat {
            val qx = fromAxisAngleDegrees(Vec3.UNIT_X, e.x)
            val qy = fromAxisAngleDegrees(Vec3.UNIT_Y, e.y)
            val qz = fromAxisAngleDegrees(Vec3.UNIT_Z, e.z)
            return (qz * qy * qx).normalized()
        }

        /** 方向 [from] を方向 [to] に向ける最小の回転。 */
        fun fromTo(from: Vec3, to: Vec3): Quat {
            val f = from.normalized()
            val t = to.normalized()
            val d = f.dot(t)
            if (d > 0.999999f) return IDENTITY
            if (d < -0.999999f) {
                // 真逆: f に垂直な任意の軸で 180 度回す
                var axis = Vec3.UNIT_X.cross(f)
                if (axis.length() < 1e-6f) axis = Vec3.UNIT_Y.cross(f)
                return fromAxisAngle(axis, Math.PI.toFloat())
            }
            val c = f.cross(t)
            return Quat(c.x, c.y, c.z, 1f + d).normalized()
        }
    }
}

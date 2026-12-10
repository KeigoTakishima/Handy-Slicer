package io.github.keigotakishima.handyslicer.core.math

import kotlin.math.tan

/**
 * 4x4 行列（列優先、OpenGL と同じ並び）。不変として扱う（[m] を書き換えないこと）。
 * 要素 (row r, column c) は m[c * 4 + r]。
 */
class Mat4(val m: FloatArray) {
    init {
        require(m.size == 16)
    }

    operator fun get(row: Int, col: Int) = m[col * 4 + row]

    operator fun times(o: Mat4): Mat4 {
        val r = FloatArray(16)
        for (c in 0 until 4) for (row in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += this[row, k] * o[k, c]
            r[c * 4 + row] = s
        }
        return Mat4(r)
    }

    fun transformPoint(v: Vec3): Vec3 {
        val x = m[0] * v.x + m[4] * v.y + m[8] * v.z + m[12]
        val y = m[1] * v.x + m[5] * v.y + m[9] * v.z + m[13]
        val z = m[2] * v.x + m[6] * v.y + m[10] * v.z + m[14]
        val w = m[3] * v.x + m[7] * v.y + m[11] * v.z + m[15]
        return if (w != 0f && w != 1f) Vec3(x / w, y / w, z / w) else Vec3(x, y, z)
    }

    fun transformDirection(v: Vec3): Vec3 = Vec3(
        m[0] * v.x + m[4] * v.y + m[8] * v.z,
        m[1] * v.x + m[5] * v.y + m[9] * v.z,
        m[2] * v.x + m[6] * v.y + m[10] * v.z,
    )

    /** 逆行列。特異な場合は単位行列を返す。 */
    fun inverse(): Mat4 {
        val a = m
        val inv = FloatArray(16)
        inv[0] = a[5] * a[10] * a[15] - a[5] * a[11] * a[14] - a[9] * a[6] * a[15] + a[9] * a[7] * a[14] + a[13] * a[6] * a[11] - a[13] * a[7] * a[10]
        inv[4] = -a[4] * a[10] * a[15] + a[4] * a[11] * a[14] + a[8] * a[6] * a[15] - a[8] * a[7] * a[14] - a[12] * a[6] * a[11] + a[12] * a[7] * a[10]
        inv[8] = a[4] * a[9] * a[15] - a[4] * a[11] * a[13] - a[8] * a[5] * a[15] + a[8] * a[7] * a[13] + a[12] * a[5] * a[11] - a[12] * a[7] * a[9]
        inv[12] = -a[4] * a[9] * a[14] + a[4] * a[10] * a[13] + a[8] * a[5] * a[14] - a[8] * a[6] * a[13] - a[12] * a[5] * a[10] + a[12] * a[6] * a[9]
        inv[1] = -a[1] * a[10] * a[15] + a[1] * a[11] * a[14] + a[9] * a[2] * a[15] - a[9] * a[3] * a[14] - a[13] * a[2] * a[11] + a[13] * a[3] * a[10]
        inv[5] = a[0] * a[10] * a[15] - a[0] * a[11] * a[14] - a[8] * a[2] * a[15] + a[8] * a[3] * a[14] + a[12] * a[2] * a[11] - a[12] * a[3] * a[10]
        inv[9] = -a[0] * a[9] * a[15] + a[0] * a[11] * a[13] + a[8] * a[1] * a[15] - a[8] * a[3] * a[13] - a[12] * a[1] * a[11] + a[12] * a[3] * a[9]
        inv[13] = a[0] * a[9] * a[14] - a[0] * a[10] * a[13] - a[8] * a[1] * a[14] + a[8] * a[2] * a[13] + a[12] * a[1] * a[10] - a[12] * a[2] * a[9]
        inv[2] = a[1] * a[6] * a[15] - a[1] * a[7] * a[14] - a[5] * a[2] * a[15] + a[5] * a[3] * a[14] + a[13] * a[2] * a[7] - a[13] * a[3] * a[6]
        inv[6] = -a[0] * a[6] * a[15] + a[0] * a[7] * a[14] + a[4] * a[2] * a[15] - a[4] * a[3] * a[14] - a[12] * a[2] * a[7] + a[12] * a[3] * a[6]
        inv[10] = a[0] * a[5] * a[15] - a[0] * a[7] * a[13] - a[4] * a[1] * a[15] + a[4] * a[3] * a[13] + a[12] * a[1] * a[7] - a[12] * a[3] * a[5]
        inv[14] = -a[0] * a[5] * a[14] + a[0] * a[6] * a[13] + a[4] * a[1] * a[14] - a[4] * a[2] * a[13] - a[12] * a[1] * a[6] + a[12] * a[2] * a[5]
        inv[3] = -a[1] * a[6] * a[11] + a[1] * a[7] * a[10] + a[5] * a[2] * a[11] - a[5] * a[3] * a[10] - a[9] * a[2] * a[7] + a[9] * a[3] * a[6]
        inv[7] = a[0] * a[6] * a[11] - a[0] * a[7] * a[10] - a[4] * a[2] * a[11] + a[4] * a[3] * a[10] + a[8] * a[2] * a[7] - a[8] * a[3] * a[6]
        inv[11] = -a[0] * a[5] * a[11] + a[0] * a[7] * a[9] + a[4] * a[1] * a[11] - a[4] * a[3] * a[9] - a[8] * a[1] * a[7] + a[8] * a[3] * a[5]
        inv[15] = a[0] * a[5] * a[10] - a[0] * a[6] * a[9] - a[4] * a[1] * a[10] + a[4] * a[2] * a[9] + a[8] * a[1] * a[6] - a[8] * a[2] * a[5]
        val det = a[0] * inv[0] + a[1] * inv[4] + a[2] * inv[8] + a[3] * inv[12]
        if (det == 0f) return IDENTITY
        val invDet = 1f / det
        for (i in 0 until 16) inv[i] *= invDet
        return Mat4(inv)
    }

    /** 法線変換用の 3x3 行列（逆転置）を列優先 9 要素で返す。 */
    fun normalMatrix(): FloatArray {
        val inv = inverse()
        // 転置しつつ左上 3x3 を取り出す
        return floatArrayOf(
            inv[0, 0], inv[0, 1], inv[0, 2],
            inv[1, 0], inv[1, 1], inv[1, 2],
            inv[2, 0], inv[2, 1], inv[2, 2],
        )
    }

    companion object {
        val IDENTITY = Mat4(floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f))

        fun translation(t: Vec3) = Mat4(floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, t.x, t.y, t.z, 1f))

        fun scale(s: Vec3) = Mat4(floatArrayOf(s.x, 0f, 0f, 0f, 0f, s.y, 0f, 0f, 0f, 0f, s.z, 0f, 0f, 0f, 0f, 1f))

        fun rotation(q: Quat): Mat4 {
            val (x, y, z, w) = q
            return Mat4(
                floatArrayOf(
                    1f - 2f * (y * y + z * z), 2f * (x * y + z * w), 2f * (x * z - y * w), 0f,
                    2f * (x * y - z * w), 1f - 2f * (x * x + z * z), 2f * (y * z + x * w), 0f,
                    2f * (x * z + y * w), 2f * (y * z - x * w), 1f - 2f * (x * x + y * y), 0f,
                    0f, 0f, 0f, 1f,
                ),
            )
        }

        /** 平行移動 × 回転 × 拡大縮小。 */
        fun compose(t: Vec3, r: Quat, s: Vec3) = translation(t) * rotation(r) * scale(s)

        fun perspective(fovYRadians: Float, aspect: Float, near: Float, far: Float): Mat4 {
            val f = 1f / tan(fovYRadians / 2f)
            val nf = 1f / (near - far)
            return Mat4(
                floatArrayOf(
                    f / aspect, 0f, 0f, 0f,
                    0f, f, 0f, 0f,
                    0f, 0f, (far + near) * nf, -1f,
                    0f, 0f, 2f * far * near * nf, 0f,
                ),
            )
        }

        /** Parallel projection of the box [l]..[r] × [b]..[t], depth [near]..[far] in front of the eye. */
        fun orthographic(l: Float, r: Float, b: Float, t: Float, near: Float, far: Float): Mat4 = Mat4(
            floatArrayOf(
                2f / (r - l), 0f, 0f, 0f,
                0f, 2f / (t - b), 0f, 0f,
                0f, 0f, -2f / (far - near), 0f,
                -(r + l) / (r - l), -(t + b) / (t - b), -(far + near) / (far - near), 1f,
            ),
        )

        fun lookAt(eye: Vec3, target: Vec3, up: Vec3): Mat4 {
            val f = (target - eye).normalized()
            var s = f.cross(up)
            if (s.length() < 1e-6f) s = f.cross(Vec3.UNIT_Y)
            s = s.normalized()
            val u = s.cross(f)
            return Mat4(
                floatArrayOf(
                    s.x, u.x, -f.x, 0f,
                    s.y, u.y, -f.y, 0f,
                    s.z, u.z, -f.z, 0f,
                    -s.dot(eye), -u.dot(eye), f.dot(eye), 1f,
                ),
            )
        }
    }
}

package io.github.keigotakishima.handyslicer.core.math

import kotlin.math.max
import kotlin.math.min

/** 軸に平行な境界箱。 */
data class Aabb(val min: Vec3, val max: Vec3) {
    val size: Vec3 get() = max - min
    val center: Vec3 get() = (min + max) * 0.5f
    val isEmpty: Boolean get() = min.x > max.x || min.y > max.y || min.z > max.z

    fun union(o: Aabb): Aabb = when {
        isEmpty -> o
        o.isEmpty -> this
        else -> Aabb(
            Vec3(min(min.x, o.min.x), min(min.y, o.min.y), min(min.z, o.min.z)),
            Vec3(max(max.x, o.max.x), max(max.y, o.max.y), max(max.z, o.max.z)),
        )
    }

    fun translated(d: Vec3) = Aabb(min + d, max + d)

    companion object {
        val EMPTY = Aabb(
            Vec3(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
            Vec3(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY),
        )

        /** 9 要素で 1 三角形の頂点配列から境界箱を求める。[transform] があれば変換後の座標で求める。 */
        fun ofPositions(positions: FloatArray, transform: Mat4? = null): Aabb {
            if (positions.isEmpty()) return EMPTY
            var minX = Float.POSITIVE_INFINITY; var minY = Float.POSITIVE_INFINITY; var minZ = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY; var maxZ = Float.NEGATIVE_INFINITY
            val m = transform?.m
            var i = 0
            while (i < positions.size) {
                var x = positions[i]; var y = positions[i + 1]; var z = positions[i + 2]
                if (m != null) {
                    val tx = m[0] * x + m[4] * y + m[8] * z + m[12]
                    val ty = m[1] * x + m[5] * y + m[9] * z + m[13]
                    val tz = m[2] * x + m[6] * y + m[10] * z + m[14]
                    x = tx; y = ty; z = tz
                }
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
                i += 3
            }
            return Aabb(Vec3(minX, minY, minZ), Vec3(maxX, maxY, maxZ))
        }
    }
}

/** 光線（タッチ位置からの選択に使う）。 */
data class Ray(val origin: Vec3, val direction: Vec3) {

    fun at(t: Float) = origin + direction * t

    /** 境界箱との交差距離。交差しなければ null。 */
    fun intersect(box: Aabb): Float? {
        var tMin = Float.NEGATIVE_INFINITY
        var tMax = Float.POSITIVE_INFINITY
        for (a in 0 until 3) {
            val o = origin[a]; val d = direction[a]
            if (kotlin.math.abs(d) < 1e-12f) {
                if (o < box.min[a] || o > box.max[a]) return null
            } else {
                var t1 = (box.min[a] - o) / d
                var t2 = (box.max[a] - o) / d
                if (t1 > t2) { val tmp = t1; t1 = t2; t2 = tmp }
                tMin = max(tMin, t1)
                tMax = min(tMax, t2)
                if (tMin > tMax) return null
            }
        }
        if (tMax < 0f) return null
        return if (tMin >= 0f) tMin else tMax
    }

    /** 三角形との交差距離（Möller–Trumbore 法、両面）。交差しなければ null。 */
    fun intersectTriangle(p: FloatArray, offset: Int): Float? {
        val ax = p[offset]; val ay = p[offset + 1]; val az = p[offset + 2]
        val e1x = p[offset + 3] - ax; val e1y = p[offset + 4] - ay; val e1z = p[offset + 5] - az
        val e2x = p[offset + 6] - ax; val e2y = p[offset + 7] - ay; val e2z = p[offset + 8] - az
        val dx = direction.x; val dy = direction.y; val dz = direction.z
        val px = dy * e2z - dz * e2y
        val py = dz * e2x - dx * e2z
        val pz = dx * e2y - dy * e2x
        val det = e1x * px + e1y * py + e1z * pz
        if (kotlin.math.abs(det) < 1e-12f) return null
        val inv = 1f / det
        val tx = origin.x - ax; val ty = origin.y - ay; val tz = origin.z - az
        val u = (tx * px + ty * py + tz * pz) * inv
        if (u < 0f || u > 1f) return null
        val qx = ty * e1z - tz * e1y
        val qy = tz * e1x - tx * e1z
        val qz = tx * e1y - ty * e1x
        val v = (dx * qx + dy * qy + dz * qz) * inv
        if (v < 0f || u + v > 1f) return null
        val t = (e2x * qx + e2y * qy + e2z * qz) * inv
        return if (t >= 0f) t else null
    }
}

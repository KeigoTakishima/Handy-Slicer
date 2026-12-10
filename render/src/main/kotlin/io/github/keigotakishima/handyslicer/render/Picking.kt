package io.github.keigotakishima.handyslicer.render

import io.github.keigotakishima.handyslicer.core.math.Ray
import io.github.keigotakishima.handyslicer.core.math.Vec3
import io.github.keigotakishima.handyslicer.core.model.Scene

/** タッチで当たった部品と三角形。 */
data class PickHit(val objectId: Long, val triangle: Int, val point: Vec3, val distance: Float)

object Picking {

    /** 光線が最初に当たる部品と三角形を返す。 */
    fun pick(scene: Scene, ray: Ray): PickHit? {
        var best: PickHit? = null
        for (o in scene.objects) {
            val boxT = ray.intersect(o.worldBounds) ?: continue
            if (best != null && boxT > best.distance) continue
            // 光線を部品のローカル座標に変換して三角形と判定（頂点を変換しなくて済む）
            val inv = o.transform.matrix().inverse()
            val local = Ray(inv.transformPoint(ray.origin), inv.transformDirection(ray.direction))
            val p = o.mesh.positions
            var bestT = Float.POSITIVE_INFINITY
            var bestTri = -1
            var i = 0
            var tri = 0
            while (i < p.size) {
                val t = local.intersectTriangle(p, i)
                if (t != null && t < bestT) { bestT = t; bestTri = tri }
                i += 9
                tri++
            }
            if (bestTri >= 0 && (best == null || bestT < best.distance)) {
                // 方向ベクトルは線形変換なので t はワールドでも同じ値になる
                best = PickHit(o.id, bestTri, ray.at(bestT), bestT)
            }
        }
        return best
    }

    /** 水平面 z = [z] と光線の交点。 */
    fun intersectHorizontalPlane(ray: Ray, z: Float): Vec3? {
        val dz = ray.direction.z
        if (kotlin.math.abs(dz) < 1e-6f) return null
        val t = (z - ray.origin.z) / dz
        return if (t < 0f) null else ray.at(t)
    }
}

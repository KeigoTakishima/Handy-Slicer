package io.github.keigotakishima.handyslicer.core.model

import io.github.keigotakishima.handyslicer.core.math.Aabb
import java.util.concurrent.atomic.AtomicLong

/**
 * 三角形メッシュ（不変）。
 * [positions] は 1 三角形あたり 9 要素（頂点 3 つ × xyz）。中心が原点になるよう正規化済み。
 * 同じ形の部品を複製しても [Mesh] は共有する（メモリと GPU 転送を節約）。
 */
class Mesh private constructor(
    val id: Long,
    val positions: FloatArray,
) {
    val triangleCount: Int get() = positions.size / 9

    /** ローカル座標での境界箱。 */
    val bounds: Aabb by lazy { Aabb.ofPositions(positions) }

    /** 面法線（1 三角形あたり 3 要素、正規化済み）。 */
    val faceNormals: FloatArray by lazy { computeFaceNormals(positions) }

    companion object {
        private val nextId = AtomicLong(1)

        /** 頂点配列からメッシュを作る。境界箱の中心が原点になるよう平行移動する。 */
        fun fromTriangles(positions: FloatArray): Mesh {
            require(positions.size % 9 == 0) { "頂点配列の長さが 9 の倍数ではありません" }
            val box = Aabb.ofPositions(positions)
            val c = box.center
            val centered = positions.copyOf()
            if (!box.isEmpty) {
                var i = 0
                while (i < centered.size) {
                    centered[i] -= c.x
                    centered[i + 1] -= c.y
                    centered[i + 2] -= c.z
                    i += 3
                }
            }
            return Mesh(nextId.getAndIncrement(), centered)
        }

        private fun computeFaceNormals(p: FloatArray): FloatArray {
            val n = FloatArray(p.size / 3)
            var t = 0
            var i = 0
            while (i < p.size) {
                val e1x = p[i + 3] - p[i]; val e1y = p[i + 4] - p[i + 1]; val e1z = p[i + 5] - p[i + 2]
                val e2x = p[i + 6] - p[i]; val e2y = p[i + 7] - p[i + 1]; val e2z = p[i + 8] - p[i + 2]
                var nx = e1y * e2z - e1z * e2y
                var ny = e1z * e2x - e1x * e2z
                var nz = e1x * e2y - e1y * e2x
                val l = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz)
                if (l > 1e-20f) { nx /= l; ny /= l; nz /= l } else { nx = 0f; ny = 0f; nz = 1f }
                n[t] = nx; n[t + 1] = ny; n[t + 2] = nz
                t += 3
                i += 9
            }
            return n
        }
    }
}

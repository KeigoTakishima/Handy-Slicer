package io.github.keigotakishima.handyslicer.core.model

import io.github.keigotakishima.handyslicer.core.math.Aabb
import io.github.keigotakishima.handyslicer.core.math.Mat4
import io.github.keigotakishima.handyslicer.core.math.Quat
import io.github.keigotakishima.handyslicer.core.math.Vec3
import java.util.concurrent.atomic.AtomicLong

/** 部品の位置・回転・拡大率。position は部品中心のワールド座標（mm）。 */
data class Transform(
    val position: Vec3 = Vec3.ZERO,
    val rotation: Quat = Quat.IDENTITY,
    val scale: Vec3 = Vec3.ONE,
) {
    fun matrix(): Mat4 = Mat4.compose(position, rotation, scale)
}

/** プレート上の部品 1 つ。 */
data class ModelObject(
    val id: Long,
    val name: String,
    val mesh: Mesh,
    val transform: Transform = Transform(),
    val colorIndex: Int = 0,
) {
    /** ワールド座標での境界箱（全頂点を変換して求める正確な値）。 */
    val worldBounds: Aabb by lazy { Aabb.ofPositions(mesh.positions, transform.matrix()) }

    /** 拡大縮小後の部品の寸法（回転前、mm）。Bambu Studio の「サイズ」欄に相当。 */
    val scaledSize: Vec3 get() = mesh.bounds.size.mul(transform.scale)

    companion object {
        private val nextId = AtomicLong(1)
        fun newId(): Long = nextId.getAndIncrement()
    }
}

/** 対応プリンター（造形範囲）。原点はプレート手前左、単位 mm。 */
data class PrinterProfile(
    val id: String,
    val displayName: String,
    val bedX: Float,
    val bedY: Float,
    val maxZ: Float,
) {
    val bedCenter: Vec3 get() = Vec3(bedX / 2f, bedY / 2f, 0f)

    companion object {
        val A1_MINI = PrinterProfile("a1mini", "A1 mini", 180f, 180f, 180f)
        val A1 = PrinterProfile("a1", "A1", 256f, 256f, 256f)
        val P1S = PrinterProfile("p1s", "P1S / P1P", 256f, 256f, 256f)
        val X1C = PrinterProfile("x1c", "X1 Carbon / X1E", 256f, 256f, 256f)
        val H2D = PrinterProfile("h2d", "H2D", 350f, 320f, 325f)

        val ALL = listOf(A1_MINI, A1, P1S, X1C, H2D)
        val DEFAULT = A1
    }
}

/** プレート 1 枚の状態（不変）。編集操作は常に新しい Scene を返す。 */
data class Scene(
    val printer: PrinterProfile = PrinterProfile.DEFAULT,
    val objects: List<ModelObject> = emptyList(),
) {
    fun find(id: Long): ModelObject? = objects.firstOrNull { it.id == id }

    fun replace(obj: ModelObject): Scene = copy(objects = objects.map { if (it.id == obj.id) obj else it })

    fun add(obj: ModelObject): Scene = copy(objects = objects + obj)

    fun remove(id: Long): Scene = copy(objects = objects.filterNot { it.id == id })
}

package io.github.keigotakishima.handyslicer.core.arrange

import io.github.keigotakishima.handyslicer.core.math.Quat
import io.github.keigotakishima.handyslicer.core.math.Vec3
import io.github.keigotakishima.handyslicer.core.model.ModelObject
import io.github.keigotakishima.handyslicer.core.model.PrinterProfile
import io.github.keigotakishima.handyslicer.core.model.Scene

/**
 * 部品 1 つに対する配置操作。すべて新しい [ModelObject] を返す純粋関数。
 * Bambu Studio と同じく、回転・拡大縮小の後は自動で底面をベッドに付ける。
 */
object Placement {

    /** 許容誤差（mm）。 */
    private const val EPS = 0.01f

    /** 底面（最も低い点）が Z=0 に来るよう上下に動かす。 */
    fun dropToBed(o: ModelObject): ModelObject {
        val minZ = o.worldBounds.min.z
        if (kotlin.math.abs(minZ) < 1e-4f) return o
        val p = o.transform.position
        return o.copy(transform = o.transform.copy(position = p.copy(z = p.z - minZ)))
    }

    fun moveBy(o: ModelObject, dx: Float, dy: Float): ModelObject {
        val p = o.transform.position
        return o.copy(transform = o.transform.copy(position = Vec3(p.x + dx, p.y + dy, p.z)))
    }

    /** 部品中心の X / Y を指定する。 */
    fun setPositionXY(o: ModelObject, x: Float, y: Float): ModelObject {
        val p = o.transform.position
        return o.copy(transform = o.transform.copy(position = Vec3(x, y, p.z)))
    }

    /** 回転をオイラー角（度、X→Y→Z）で直接指定する。 */
    fun setRotationEuler(o: ModelObject, degrees: Vec3): ModelObject =
        dropToBed(o.copy(transform = o.transform.copy(rotation = Quat.fromEulerDegrees(degrees))))

    /** ワールド軸まわりに回す（例: Z 軸で 90 度）。 */
    fun rotateBy(o: ModelObject, axis: Vec3, degrees: Float): ModelObject {
        val q = (Quat.fromAxisAngleDegrees(axis, degrees) * o.transform.rotation).normalized()
        return dropToBed(o.copy(transform = o.transform.copy(rotation = q)))
    }

    fun setScale(o: ModelObject, scale: Vec3): ModelObject {
        val s = Vec3(scale.x.coerceAtLeast(0.001f), scale.y.coerceAtLeast(0.001f), scale.z.coerceAtLeast(0.001f))
        return dropToBed(o.copy(transform = o.transform.copy(scale = s)))
    }

    /**
     * 「面で置く」: 指定した三角形の面が真下を向くよう回転し、ベッドに置く。
     * 位置（X / Y）はそのまま。
     */
    fun layOnFace(o: ModelObject, triangle: Int): ModelObject {
        val n = o.mesh.faceNormals
        if (triangle < 0 || triangle * 3 + 2 >= n.size) return o
        val s = o.transform.scale
        // 非一様な拡大縮小があるときの法線は逆数倍してから回転する
        val local = Vec3(n[triangle * 3] / s.x, n[triangle * 3 + 1] / s.y, n[triangle * 3 + 2] / s.z)
        val world = o.transform.rotation.rotate(local).normalized()
        val q = (Quat.fromTo(world, Vec3(0f, 0f, -1f)) * o.transform.rotation).normalized()
        return dropToBed(o.copy(transform = o.transform.copy(rotation = q)))
    }

    /** 造形範囲に収まっているか（X / Y / 高さ）。 */
    fun isInsideBed(o: ModelObject, printer: PrinterProfile): Boolean {
        val b = o.worldBounds
        return b.min.x >= -EPS && b.min.y >= -EPS &&
            b.max.x <= printer.bedX + EPS && b.max.y <= printer.bedY + EPS &&
            b.max.z <= printer.maxZ + EPS
    }

    /** 部品をプレート中央へ。 */
    fun centerOnBed(o: ModelObject, printer: PrinterProfile): ModelObject {
        val b = o.worldBounds
        val off = o.transform.position - b.center
        return setPositionXY(o, printer.bedX / 2f + off.x, printer.bedY / 2f + off.y)
    }

    /** 境界箱の中心を (cx, cy) に合わせる位置へ動かす。 */
    internal fun placeFootprintCenter(o: ModelObject, cx: Float, cy: Float): ModelObject {
        val b = o.worldBounds
        val off = o.transform.position - b.center
        return setPositionXY(o, cx + off.x, cy + off.y)
    }
}

/** シーン全体（複数部品）に対する配置操作。 */
object Arrange {

    /** Bambu Studio の初期値に合わせた部品間の間隔（mm）。 */
    const val DEFAULT_SPACING = 6f

    private data class Rect(val minX: Float, val minY: Float, val maxX: Float, val maxY: Float) {
        fun overlaps(o: Rect, gap: Float) =
            minX < o.maxX + gap && maxX > o.minX - gap && minY < o.maxY + gap && maxY > o.minY - gap
    }

    private fun footprint(o: ModelObject): Rect {
        val b = o.worldBounds
        return Rect(b.min.x, b.min.y, b.max.x, b.max.y)
    }

    /**
     * 新しい部品を、既存の部品と重ならない空き場所に置く（プレート中央に近い場所を優先）。
     * 空きがなければプレートの右外に置く。
     */
    fun placeAtFreeSpot(scene: Scene, obj: ModelObject, spacing: Float = DEFAULT_SPACING): ModelObject {
        val printer = scene.printer
        val dropped = Placement.dropToBed(obj)
        val fp = footprint(dropped)
        val w = fp.maxX - fp.minX
        val h = fp.maxY - fp.minY
        val others = scene.objects.filter { it.id != obj.id }.map(::footprint)

        if (w <= printer.bedX && h <= printer.bedY) {
            val step = 4f
            val candidates = ArrayList<Pair<Float, Float>>()
            var cx = w / 2f
            while (cx <= printer.bedX - w / 2f + 1e-3f) {
                var cy = h / 2f
                while (cy <= printer.bedY - h / 2f + 1e-3f) {
                    candidates.add(cx to cy)
                    cy += step
                }
                cx += step
            }
            // 中央そのものも候補に入れる
            candidates.add(printer.bedX / 2f to printer.bedY / 2f)
            val center = printer.bedX / 2f to printer.bedY / 2f
            candidates.sortBy { (x, y) -> (x - center.first) * (x - center.first) + (y - center.second) * (y - center.second) }
            for ((x, y) in candidates) {
                val r = Rect(x - w / 2f, y - h / 2f, x + w / 2f, y + h / 2f)
                if (others.none { it.overlaps(r, spacing) }) {
                    return Placement.placeFootprintCenter(dropped, x, y)
                }
            }
        }
        // プレートの外（右側）に並べる
        val rightMost = (others.maxOfOrNull { it.maxX } ?: printer.bedX).coerceAtLeast(printer.bedX)
        return Placement.placeFootprintCenter(dropped, rightMost + spacing * 2 + w / 2f, printer.bedY / 2f)
    }

    /**
     * 自動整列: 全部品を重ならないように並べ直し、プレート中央に寄せる。
     * 収まらない部品はプレートの右外に並べる。
     * 注: 現在は境界箱（四角形）単位の配置。将来、凸包ベースに置き換える予定。
     */
    fun arrange(scene: Scene, spacing: Float = DEFAULT_SPACING): Scene {
        val printer = scene.printer
        if (scene.objects.isEmpty()) return scene
        val items = scene.objects.map { Placement.dropToBed(it) }
            .sortedWith(compareByDescending<ModelObject> { it.worldBounds.size.y }.thenByDescending { it.worldBounds.size.x })

        val placed = HashMap<Long, Pair<Float, Float>>() // id -> 境界箱中心
        val outside = ArrayList<ModelObject>()
        var x = 0f
        var y = 0f
        var rowH = 0f
        for (o in items) {
            val s = o.worldBounds.size
            if (s.x > printer.bedX || s.y > printer.bedY) { outside.add(o); continue }
            if (x > 0f && x + s.x > printer.bedX) {
                x = 0f
                y += rowH + spacing
                rowH = 0f
            }
            if (y + s.y > printer.bedY) { outside.add(o); continue }
            placed[o.id] = (x + s.x / 2f) to (y + s.y / 2f)
            x += s.x + spacing
            rowH = maxOf(rowH, s.y)
        }

        // 配置した部品全体をプレート中央に寄せる
        var minX = Float.POSITIVE_INFINITY; var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY
        for (o in items) {
            val c = placed[o.id] ?: continue
            val s = o.worldBounds.size
            minX = minOf(minX, c.first - s.x / 2f); maxX = maxOf(maxX, c.first + s.x / 2f)
            minY = minOf(minY, c.second - s.y / 2f); maxY = maxOf(maxY, c.second + s.y / 2f)
        }
        val shiftX = if (placed.isEmpty()) 0f else (printer.bedX - (maxX - minX)) / 2f - minX
        val shiftY = if (placed.isEmpty()) 0f else (printer.bedY - (maxY - minY)) / 2f - minY

        val result = HashMap<Long, ModelObject>()
        for (o in items) {
            val c = placed[o.id] ?: continue
            result[o.id] = Placement.placeFootprintCenter(o, c.first + shiftX, c.second + shiftY)
        }
        var outX = printer.bedX + spacing * 2
        for (o in outside) {
            val s = o.worldBounds.size
            result[o.id] = Placement.placeFootprintCenter(o, outX + s.x / 2f, printer.bedY / 2f)
            outX += s.x + spacing
        }
        // 元の並び順（部品一覧の順）を保つ
        return scene.copy(objects = scene.objects.map { result[it.id] ?: it })
    }
}

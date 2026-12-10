package io.github.keigotakishima.handyslicer.core.arrange

import io.github.keigotakishima.handyslicer.core.math.Vec3
import io.github.keigotakishima.handyslicer.core.model.Mesh
import io.github.keigotakishima.handyslicer.core.model.ModelObject
import io.github.keigotakishima.handyslicer.core.model.PrinterProfile
import io.github.keigotakishima.handyslicer.core.model.Scene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ArrangeTest {

    private fun box(sx: Float, sy: Float, sz: Float): Mesh {
        val v = arrayOf(
            floatArrayOf(0f, 0f, 0f), floatArrayOf(sx, 0f, 0f), floatArrayOf(sx, sy, 0f), floatArrayOf(0f, sy, 0f),
            floatArrayOf(0f, 0f, sz), floatArrayOf(sx, 0f, sz), floatArrayOf(sx, sy, sz), floatArrayOf(0f, sy, sz),
        )
        val f = arrayOf(
            intArrayOf(0, 2, 1), intArrayOf(0, 3, 2), intArrayOf(4, 5, 6), intArrayOf(4, 6, 7),
            intArrayOf(0, 1, 5), intArrayOf(0, 5, 4), intArrayOf(1, 2, 6), intArrayOf(1, 6, 5),
            intArrayOf(2, 3, 7), intArrayOf(2, 7, 6), intArrayOf(3, 0, 4), intArrayOf(3, 4, 7),
        )
        return Mesh.fromTriangles(f.flatMap { t -> (v[t[0]] + v[t[1]] + v[t[2]]).toList() }.toFloatArray())
    }

    private fun obj(mesh: Mesh) = ModelObject(ModelObject.newId(), "box", mesh)

    private fun assertNoOverlap(scene: Scene, gap: Float) {
        val inside = scene.objects.filter { Placement.isInsideBed(it, scene.printer) }
        for (i in inside.indices) for (j in i + 1 until inside.size) {
            val a = inside[i].worldBounds; val b = inside[j].worldBounds
            val overlap = a.min.x < b.max.x + gap - 0.01f && a.max.x > b.min.x - gap + 0.01f &&
                a.min.y < b.max.y + gap - 0.01f && a.max.y > b.min.y - gap + 0.01f
            assertFalse(overlap, "部品 $i と $j が重なっています")
        }
    }

    @Test
    fun dropToBedPutsBottomOnZero() {
        val o = Placement.dropToBed(obj(box(10f, 10f, 40f)))
        assertEquals(0f, o.worldBounds.min.z, 1e-3f)
        val rotated = Placement.rotateBy(o, Vec3.UNIT_X, 90f)
        assertEquals(0f, rotated.worldBounds.min.z, 1e-3f)
        assertEquals(10f, rotated.worldBounds.size.z, 1e-3f) // 寝かせると高さは 10mm
    }

    @Test
    fun layOnFaceMakesThatFaceTheBottom() {
        val o = Placement.dropToBed(obj(box(10f, 20f, 40f)))
        // 三角形 6 は x = 10 の側面（法線 +X）。その面を下にすると高さは X 方向の 10mm になる
        val laid = Placement.layOnFace(o, 6)
        assertEquals(0f, laid.worldBounds.min.z, 1e-3f)
        assertEquals(10f, laid.worldBounds.size.z, 1e-3f)
    }

    @Test
    fun placeAtFreeSpotAvoidsOverlap() {
        var scene = Scene(PrinterProfile.A1)
        repeat(6) { scene = scene.add(Arrange.placeAtFreeSpot(scene, obj(box(40f, 30f, 10f)))) }
        assertTrue(scene.objects.all { Placement.isInsideBed(it, scene.printer) })
        assertNoOverlap(scene, Arrange.DEFAULT_SPACING)
    }

    @Test
    fun arrangePacksAndCenters() {
        var scene = Scene(PrinterProfile.A1_MINI)
        repeat(5) { scene = scene.add(Placement.dropToBed(obj(box(30f, 30f, 10f)))) } // 全部同じ位置に重なっている
        val arranged = Arrange.arrange(scene)
        assertTrue(arranged.objects.all { Placement.isInsideBed(it, arranged.printer) })
        assertNoOverlap(arranged, Arrange.DEFAULT_SPACING)
    }

    @Test
    fun tooLargeObjectGoesOutsideBed() {
        val scene = Scene(PrinterProfile.A1_MINI).add(obj(box(200f, 50f, 10f)))
        val arranged = Arrange.arrange(scene)
        assertFalse(Placement.isInsideBed(arranged.objects.single(), arranged.printer))
    }
}

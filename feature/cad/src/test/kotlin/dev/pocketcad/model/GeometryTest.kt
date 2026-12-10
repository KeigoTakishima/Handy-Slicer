package dev.pocketcad.model

import dev.pocketcad.ui.CadTools
import dev.pocketcad.ui.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Faces offered before a shape is made, the shapes the tools make on them, and the dimensions shown in 3D. */
class GeometryTest {
    private val base = Feature.create("box", mapOf("w" to 40.0, "d" to 20.0, "h" to 10.0))
    private val bbox = doubleArrayOf(-20.0, -10.0, 0.0, 20.0, 10.0, 10.0)

    @Test fun facesAreTheXyPlaneAndTopFaces() {
        val p = Project(name = "t", features = listOf(base))
        val f = p.topFaces(bbox)
        assertEquals(listOf(GROUND, base.id), f.map { it.id })
        assertEquals(10.0, f[1].z, 1e-9)
        assertTrue(f[1].contains(19.0, 9.0))
        assertFalse(f[1].contains(21.0, 0.0))
        assertEquals("#1 直方体 の上面", f[1].label)
    }

    @Test fun turnedAndRoundFaces() {
        val turned = base.copy(num = base.num + ("rz" to 90.0))
        val f = Project(name = "t", features = listOf(turned)).topFaces(bbox).last()
        assertTrue(f.contains(9.0, 19.0)) // 40 wide along Y now
        assertFalse(f.contains(19.0, 9.0))
        val cyl = Feature.create("cylinder", mapOf("dia" to 10.0, "h" to 5.0, "x" to 30.0), mapOf(FACE_KEY to base.id))
        val g = Project(name = "t", features = listOf(base, cyl)).topFaces(bbox).last()
        assertEquals(15.0, g.z, 1e-9)
        assertTrue(g.contains(34.0, 0.0)); assertFalse(g.contains(36.0, 0.0))
        // cuts and spheres carry nothing
        val cut = Feature.create("box", mapOf("h" to 3.0), mapOf("op" to "sub", FACE_KEY to base.id))
        assertEquals(2, Project(name = "t", features = listOf(base, cut, Feature.create("sphere"))).topFaces(bbox).size)
    }

    @Test fun toolsMakeShapesOnThePickedFace() {
        val p = Project(name = "t", features = listOf(base))
        val top = p.topFaces(bbox).last()
        val c = CadTools.newFeature(CadTools.byId("extrude"), top, doubleArrayOf(7.0, -3.0), Profile.CIRCLE)
        val q = Project(name = "t", features = listOf(base, c)).placed()
        assertEquals(base.id, c.faceId)
        assertEquals(listOf(7.0, -3.0, 10.0), listOf(q.features[1].n("x"), q.features[1].n("y"), q.features[1].n("z")))
        // the round cut goes through to the XY plane, from the face down
        val cut = CadTools.newFeature(CadTools.byId("extrude"), top, profile = Profile.CIRCLE, op = "sub")
        assertEquals("cylinder", cut.type); assertEquals("sub", cut.s("op")); assertEquals(10.0, cut.n("h"), 1e-9)
        assertEquals(0.0, Project(name = "t", features = listOf(base, cut)).placed().features[1].n("z"), 1e-9)
        assertEquals("hole", CadTools.forFeature(cut).id) // a round cut is a 穴 (1.14)
        assertEquals("穴", CadTools.nameOf(cut))
        assertEquals("深さ", cut.label("h"))
        // on the XY plane
        val g = CadTools.newFeature(CadTools.byId("extrude"), p.topFaces(bbox).first())
        assertEquals(GROUND, g.faceId)
    }

    @Test fun positionDimsRunFromTheReference() {
        val c = Feature.create("cylinder", mapOf("x" to 12.0, "y" to -4.0), mapOf(FACE_KEY to base.id))
        val p = Project(name = "t", features = listOf(base, c))
        val d = p.positionDims(1)
        // leader from the origin up to the face, then X, then Y
        assertEquals(listOf("", "x", "y"), d.map { it.key })
        assertEquals(listOf("X 12", "Y -4"), d.drop(1).map { it.text })
        assertEquals(listOf(12.0, -4.0, 10.0), d.last().b.toList())
        assertEquals(listOf(0.0, 0.0, 0.0), p.refPoint(1).toList())
        // measured from a hole-like centre: the reference point moves there
        val r = p.withReference(1, base.id)
        assertEquals(listOf(0.0, 0.0, 0.0), r.refPoint(1).toList())
    }

    @Test fun sizeDimsAlongTheEdges() {
        val b = base.copy(num = base.num + mapOf("x" to 5.0))
        val d = Project(name = "t", features = listOf(b)).sizeDims(0)
        assertEquals(listOf("w", "d", "h"), d.map { it.key })
        val w = d[0]
        assertEquals("幅 40", w.text)
        assertEquals(40.0, w.b[0] - w.a[0], 1e-9)
        assertEquals(10.0, w.a[2], 1e-9) // along the top edge
        assertTrue(w.a[1] < -10.0)       // a little in front of it
        assertEquals(4, w.ext.size)
        val h = d[2]
        assertEquals(10.0, h.b[2] - h.a[2], 1e-9)
        // a cut shows its depth from the face down
        val cut = Feature.create("cylinder", mapOf("dia" to 5.0, "h" to 4.0), mapOf("op" to "sub", FACE_KEY to base.id))
        val cd = Project(name = "t", features = listOf(base, cut)).sizeDims(1)
        assertEquals(listOf("直径 5", "深さ 4"), cd.map { it.text })
        assertEquals(10.0, cd[1].b[2], 1e-9); assertEquals(6.0, cd[1].a[2], 1e-9)
    }

    @Test fun directionFromTheFace() {
        val top = Project(name = "t", features = listOf(base)).topFaces(bbox).last()
        val up = CadTools.newFeature(CadTools.byId("extrude"), top)
        val down = up.copy(str = up.str + (DIR_KEY to "down"))
        assertEquals(10.0, Project(name = "t", features = listOf(base, up)).placed().features[1].n("z"), 1e-9)
        assertEquals(0.0, Project(name = "t", features = listOf(base, down)).placed().features[1].n("z"), 1e-9)
        // a cut goes down by default, up when asked (e.g. from the XY plane into the part)
        val cut = CadTools.newFeature(CadTools.byId("extrude"), top, op = "sub")
        assertTrue(cut.goesDown)
        assertFalse(cut.copy(str = cut.str + (DIR_KEY to "up")).goesDown)
        val ground = Project(name = "t", features = listOf(base)).topFaces(bbox).first()
        val fromBelow = CadTools.newFeature(CadTools.byId("extrude"), ground, op = "sub")
        assertFalse(fromBelow.goesDown)
        assertEquals(0.0, Project(name = "t", features = listOf(base, fromBelow)).placed().features[1].n("z"), 1e-9)
    }

    @Test fun sketchedShape() {
        val top = Project(name = "t", features = listOf(base)).topFaces(bbox).last()
        var sk = Sketch()
        val (s1, a) = sk.withPoint(0.0, 0.0)
        val (s2, c) = s1.withPoint(10.0, 8.0)
        sk = s2.addRect(a, c)
        val f = CadTools.newFeature(CadTools.byId("extrude"), top, profile = Profile.SKETCH, sketch = sk)
        assertEquals("sketch", f.type)
        assertEquals(listOf(5.0, 4.0), listOf(f.n("x"), f.n("y")))
        assertTrue(f.toSpecLine(), f.toSpecLine().contains("|prof=-5,-4;5,-4;5,4;-5,4"))
        val p = Project(name = "t", features = listOf(base, f))
        assertEquals(3, p.topFaces(bbox).size) // its top carries shapes too
        assertEquals(listOf("@w", "@d", "h"), p.sizeDims(1).map { it.key })
        assertEquals("押し出し (スケッチ)", CadTools.nameOf(f))
    }

    @Test fun profilesMakeTheirShapes() {
        val top = Project(name = "t", features = listOf(base)).topFaces(bbox).last()
        val t = CadTools.byId("extrude")
        assertEquals(listOf("box", "cylinder", "slot", "polygon"),
            listOf(Profile.RECT, Profile.CIRCLE, Profile.SLOT, Profile.POLYGON).map { CadTools.newFeature(t, top, profile = it).type })
        assertEquals(4, CadTools.previewOutline(t, top, doubleArrayOf(3.0, 2.0), Profile.RECT, "add").size)
        assertEquals(13.0, CadTools.previewOutline(t, top, doubleArrayOf(3.0, 2.0), Profile.RECT, "add").maxOf { it[0] }, 1e-9)
    }
}

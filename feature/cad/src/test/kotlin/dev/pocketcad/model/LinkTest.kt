package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** スケッチ features and the 押し出し made from their profiles (the Fusion-style flow of 1.9). */
class LinkTest {
    /** A 40 × 20 rectangle from (0,0) with a ⌀8 circle inside at (10,10), on the XY plane. */
    private fun plate(): Sketch {
        var s = Sketch()
        val (s1, a) = s.withPoint(0.0, 0.0); s = s1
        val (s2, c) = s.withPoint(40.0, 20.0); s = s2.addRect(a, c)
        val (s3, m) = s.withPoint(10.0, 10.0); s = s3.addCircle(m, 4.0)
        return s
    }

    private fun sketchFeature(sk: Sketch, face: String = GROUND) =
        Feature.create("sk", strs = mapOf(SK_KEY to sk.encode(), FACE_KEY to face))

    private fun extrude(sk: Feature, pts: List<DoubleArray>, h: Double = 10.0, op: String = "add", dir: String = "up") =
        Feature.create("sketch", mapOf("h" to h), mapOf("op" to op, DIR_KEY to dir, SKREF_KEY to sk.id,
            PSEL_KEY to pointsText(pts), FACE_KEY to sk.faceId))

    @Test
    fun sketchMakesNoSolidAndExtrudeFollowsIt() {
        val s = sketchFeature(plate())
        val e = extrude(s, emptyList())
        val p = Project(name = "t", features = listOf(s, e)).linked().placed()
        val spec = p.toSpec().lines()
        assertEquals("sk|enabled=0", spec[0])
        // default: the plate with the circle as a hole, centred on the rectangle
        assertEquals(20.0, p.features[1].n("x"), 1e-9)
        assertEquals(10.0, p.features[1].n("y"), 1e-9)
        assertTrue(spec[1].contains("|prof="))
        assertTrue(spec[1].substringAfter("|prof=").contains("&")) // a hole
        assertEquals(listOf(1), p.usersOf(0))
        assertTrue(p.features[1].isLinked)
        assertEquals(setOf("x", "y", "z", "rx", "ry", "rz"), p.features[1].lockedKeys())
        assertTrue(p.features[1].movableAxes().isEmpty())
    }

    @Test
    fun pickedProfilesOnly() {
        val s = sketchFeature(plate())
        // only the circle: a cylinder ⌀8 centred on it
        val e = extrude(s, listOf(doubleArrayOf(10.0, 10.0)))
        val p = Project(name = "t", features = listOf(s, e)).linked()
        val f = p.features[1]
        assertEquals(10.0, f.n("x"), 1e-6)
        assertEquals(10.0, f.n("y"), 1e-6)
        assertEquals(1, f.sketchParts().size)
        assertFalse(f.toSpecLine().substringAfter("|prof=").contains("&"))
        // both: two regions
        val both = extrude(s, listOf(doubleArrayOf(10.0, 10.0), doubleArrayOf(30.0, 10.0)))
        assertEquals(2, Project(name = "t", features = listOf(s, both)).linked().features[1].sketchParts().size)
        // a point in no profile any more falls back to the default ones
        val lost = extrude(s, listOf(doubleArrayOf(-50.0, -50.0)))
        assertEquals(20.0, Project(name = "t", features = listOf(s, lost)).linked().features[1].n("x"), 1e-9)
    }

    @Test
    fun editingTheSketchChangesTheExtrude() {
        val s = sketchFeature(plate())
        val e = extrude(s, emptyList())
        var p = Project(name = "t", features = listOf(s, e)).linked()
        // the rectangle moved 100 mm along X
        val moved = s.copy(str = s.str + (SK_KEY to plate().translated(100.0, 0.0).encode()))
        p = p.copy(features = listOf(moved, p.features[1])).linked()
        assertEquals(120.0, p.features[1].n("x"), 1e-9)
        // the sketch deleted: the shape stays as it was
        val gone = p.withoutFeature(0).linked()
        assertEquals(120.0, gone.features[0].n("x"), 1e-9)
    }

    @Test
    fun directionsOnAFace() {
        val base = Feature.create("box", mapOf("w" to 40.0, "d" to 20.0, "h" to 10.0)).copy(str = mapOf(FACE_KEY to GROUND, "op" to "add"))
        val s = sketchFeature(plate().translated(-20.0, -10.0), base.id)
        fun z(dir: String, op: String) = Project(name = "t", features = listOf(base, s, extrude(s, emptyList(), 6.0, op, dir)))
            .linked().placed().features[2].n("z")
        assertEquals(10.0, z("up", "add"), 1e-9)
        assertEquals(4.0, z("down", "sub"), 1e-9)
        assertEquals(7.0, z("sym", "add"), 1e-9)
        // the sketch lies on the top face
        val p = Project(name = "t", features = listOf(base, s)).placed()
        assertEquals(10.0, p.faceTop(1)!!, 1e-9)
    }

    @Test
    fun extrudeTheTopFaceOfAShape() {
        val base = Feature.create("box", mapOf("w" to 40.0, "d" to 20.0, "h" to 10.0)).copy(str = mapOf(FACE_KEY to GROUND, "op" to "add"))
        val e = Feature.create("sketch", mapOf("h" to 5.0), mapOf("op" to "add", DIR_KEY to "up", SKREF_KEY to base.id, FACE_KEY to base.id))
        val p = Project(name = "t", features = listOf(base, e)).linked().placed()
        val f = p.features[1]
        // the whole top face, standing on it
        assertEquals(0.0, f.n("x"), 1e-9)
        assertEquals(10.0, f.n("z"), 1e-9)
        assertEquals(base.id, f.faceId)
        val outline = f.sketchParts().single()
        assertEquals(40.0, outline.maxOf { it[0] } - outline.minOf { it[0] }, 1e-9)
        assertTrue(p.toSpec().lines()[1].contains("|prof="))
        // nothing but sketches: no solid to build
        assertTrue(Project(name = "t", features = emptyList()).profileSketch(0) == null)
    }

    @Test
    fun sketchSurvivesSaving() {
        val s = sketchFeature(plate())
        val e = extrude(s, listOf(doubleArrayOf(30.0, 10.0)))
        val p = Project(name = "t", features = listOf(s, e)).linked()
        // linking again changes nothing (what is stored is what is built)
        val q = p.linked().placed().linked()
        assertEquals(p.toSpec(), q.toSpec())
        assertTrue(q.features[0].summary().contains("プロファイル 2"))
    }
}

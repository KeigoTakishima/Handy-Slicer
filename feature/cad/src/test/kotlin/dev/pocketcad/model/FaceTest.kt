package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Placement faces: shapes made with a tool stay on the face they were put on. */
class FaceTest {
    private fun line(p: Project, i: Int): Map<String, String> =
        p.toSpec().lines()[i].split('|').drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }

    private val base = Feature.create("box", mapOf("h" to 10.0), mapOf(FACE_KEY to GROUND))
    private fun on(type: String, face: Feature, num: Map<String, Double> = emptyMap(), op: String = "add") =
        Feature.create(type, num + mapOf("z" to 999.0, "rx" to 30.0), mapOf(FACE_KEY to face.id, "op" to op))

    @Test fun standsOnTheTopFace() {
        val c = on("cylinder", base)
        val p = Project(name = "t", features = listOf(base, c))
        assertEquals("10", line(p, 1)["z"])
        assertEquals("0", line(p, 1)["rx"]) // not tilted off the face
        assertEquals("0", line(p, 0)["z"])  // the base stands on the XY plane
    }

    @Test fun followsTheFaceWhenItMoves() {
        val c = on("cylinder", base)
        val taller = base.copy(num = base.num + ("h" to 25.5))
        val p = Project(name = "t", features = listOf(taller, c))
        assertEquals("25.5", line(p, 1)["z"])
        // and a shape on that shape follows too
        val top = on("box", c, mapOf("h" to 3.0))
        val q = Project(name = "t", features = listOf(taller, c, top))
        assertEquals("35.5", line(q, 2)["z"]) // 25.5 + cylinder 10
    }

    @Test fun cutsGoDownIntoTheFace() {
        val cut = on("box", base, mapOf("h" to 4.0), op = "sub")
        val p = Project(name = "t", features = listOf(base, cut))
        assertEquals("6", line(p, 1)["z"])
    }

    @Test fun heightAndTiltAreLocked() {
        val c = on("cylinder", base)
        assertEquals(setOf("z", "rx", "ry"), c.lockedKeys())
        assertEquals(setOf("x", "y"), c.movableAxes().keys)
        assertTrue(Feature.create("cylinder").lockedKeys().isEmpty()) // free features from older versions
    }

    @Test fun newShapesGoOnTheHighestTopFace() {
        val c = on("cylinder", base, mapOf("h" to 30.0))
        val p = Project(name = "t", features = listOf(base, c))
        assertEquals(c.id, p.topFaceId())
        assertEquals(GROUND, Project(name = "t", features = emptyList()).topFaceId())
        assertEquals("#1 直方体 の上面", p.faceLabel(1))
    }

    @Test fun deletedFaceKeepsThePartInPlace() {
        val c = on("cylinder", base)
        val placed = Project(name = "t", features = listOf(base, c)).placed()
        val gone = placed.copy(features = listOf(placed.features[1]))
        assertEquals("10", line(gone, 0)["z"])
        assertFalse(gone.features[0].faceId.isEmpty()) // still fixed
    }

    @Test fun absolutePositionUsesTheFace() {
        val c = on("cylinder", base, mapOf("x" to 3.0))
        val p = Project(name = "t", features = listOf(base, c))
        val a = p.absPosition(1)!!
        assertEquals(3.0, a[0], 1e-9); assertEquals(10.0, a[2], 1e-9)
    }
}

package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * 1.18: references to the part kept as "edge / face k of feature F" and looked up again when the part changes,
 * so sketches (and faces things stand on) follow it.
 */
class FollowTest {
    private fun p3(x: Double, y: Double, z: Double) = doubleArrayOf(x, y, z)

    /** A box's own shape as the core would list it: its top edges (numbered) and its +X face. */
    private fun box(w: Double, d: Double, h: Double): ToolGeom {
        val x = w / 2; val y = d / 2
        val edges = listOf(
            listOf(p3(-x, -y, h), p3(x, -y, h)),   // 0: front top edge
            listOf(p3(x, -y, h), p3(x, y, h)),     // 1: right top edge
            listOf(p3(x, y, h), p3(-x, y, h)),     // 2
            listOf(p3(-x, y, h), p3(-x, -y, h)),   // 3
        )
        val faces = listOf(ToolFace(p3(1.0, 0.0, 0.0), p3(x, 0.0, h / 2), listOf(p3(x, -y, 0.0), p3(x, y, 0.0), p3(x, y, h), p3(x, -y, h))))
        return ToolGeom(edges, faces)
    }

    private fun geom(t: ToolGeom) = PartGeom(t.edges, listOf(t))

    @Test fun sketchPointsFollowTheCornerTheyWereMeasuredFrom() {
        val b = Feature.create("box", mapOf("w" to 40.0, "d" to 20.0, "h" to 10.0))
        // a sketch on the top: a line whose start is 5 mm right of the box's front right corner
        var s = Sketch()
        val (s1, c) = s.fixedPoint(20.0, -10.0, "${b.id}:e:0:b"); s = s1
        val (s2, a) = s.withPoint(25.0, -10.0); s = s2
        val (s3, e) = s.withPoint(35.0, 0.0); s = s3.addLine(a, e, infer = false)
        s = s.setDistance(c, a, SkCon.DX, 5.0)!!.setDistance(c, a, SkCon.DY, 0.0)!!
        val sk = Feature.create("sk", strs = mapOf(SK_KEY to s.encode(), FACE_KEY to b.id))
        val p = Project(name = "t", features = listOf(b, sk))
        // as it was: nothing moves, the same project comes back
        assertSame(p, p.resolveRefs { _, _ -> geom(box(40.0, 20.0, 10.0)) })
        // the box 50 wide: the corner is at X 25, the line's start at 30
        val q = p.resolveRefs { _, j -> if (j == 1) geom(box(50.0, 20.0, 10.0)) else null }
        val out = q.features[1].sketch()!!
        assertEquals(25.0, out.xy(c)[0], 1e-6)
        assertEquals(30.0, out.xy(a)[0], 1e-6)
        assertEquals(-10.0, out.xy(a)[1], 1e-6)
        // the references are stored with the sketch
        assertEquals("${b.id}:e:0:b", Sketch.decode(out.encode()).pts.first { it.id == c }.src)
        // looked up again: settled
        assertSame(q, q.resolveRefs { _, j -> if (j == 1) geom(box(50.0, 20.0, 10.0)) else null })
        // the box gone: the point stays where it was
        val r = q.copy(features = listOf(Feature.create("box"), q.features[1])).resolveRefs { _, _ -> geom(box(60.0, 20.0, 10.0)) }
        assertEquals(25.0, r.features[1].sketch()!!.xy(c)[0], 1e-6)
    }

    @Test fun aSketchOnASideFaceMovesWithTheFace() {
        val b = Feature.create("box", mapOf("w" to 40.0, "d" to 20.0, "h" to 10.0))
        for (off in listOf(0.0, 5.0)) {
            val pl = Plane.facing(p3(20.0 + off, 0.0, 5.0), p3(1.0, 0.0, 0.0))
            val sk = Feature.create("sk", strs = mapOf(SK_KEY to Sketch().encode(), FACE_KEY to pl.encode(),
                FREF_KEY to "${b.id}:f:0:${specNum(off)}"))
            val p = Project(name = "t", features = listOf(b, sk))
            assertSame(p, p.resolveRefs { _, _ -> geom(box(40.0, 20.0, 10.0)) })
            val q = p.resolveRefs { _, _ -> geom(box(50.0, 20.0, 10.0)) }
            val moved = q.features[1].plane!!
            assertEquals(25.0 + off, moved.o[0], 1e-6)
            // only along the normal: the sketch's own X / Y stay
            assertEquals(pl.o[1], moved.o[1], 1e-9); assertEquals(pl.o[2], moved.o[2], 1e-9)
            assertEquals(pl.u[1], moved.u[1], 1e-9)
        }
    }

    @Test fun referencesOfferedAreThoseThePartShows() {
        val b = Feature.create("box", mapOf("w" to 40.0, "d" to 20.0, "h" to 10.0))
        val t = box(40.0, 20.0, 10.0)
        // a circle edge of a cylinder (r 5 at 10, 0) the part shows
        val circle = (0..32).map { k -> val a = 2 * Math.PI * k / 32; p3(10 + 5 * cos(a), 5 * sin(a), 10.0) }
        val cyl = ToolGeom(listOf(circle), emptyList())
        val c = Feature.create("cylinder")
        val p = Project(name = "t", features = listOf(b, c))
        // the part shows the box's top edges 0 and 1 only, and the circle
        val g = PartGeom(listOf(t.edges[0], t.edges[1], circle), listOf(t, cyl))
        val (pts, lines) = p.sketchRefs(g, Plane.level(10.0), 2)
        assertEquals(2, lines.size)
        assertTrue(pts.any { it.key == "${c.id}:e:0:c" && it.xy[0] == 10.0 && it.xy[1] == 0.0 })
        assertTrue(pts.any { it.key == "${b.id}:e:0:a" && it.xy[0] == -20.0 })
        // each place once
        assertEquals(pts.size, pts.map { "${it.xy[0]},${it.xy[1]}" }.toSet().size)
        assertNotNull(circleOf(circle))
        assertNull(circleOf(listOf(p3(0.0, 0.0, 0.0), p3(1.0, 0.0, 0.0), p3(2.0, 0.0, 0.0))))
        // the face of the box a point of its +X side lies in
        assertEquals("${b.id}:0", p.faceRefAt(p3(20.0, 3.0, 2.0), p3(1.0, 0.0, 0.0), g, 2))
        assertNull(p.faceRefAt(p3(20.0, 30.0, 2.0), p3(1.0, 0.0, 0.0), g, 2))
    }

    @Test fun shellFacesGoToTheCoreAsFeatureNumbers() {
        val b = Feature.create("box")
        val sh = Feature.create("shell", strs = mapOf(SFACES_KEY to "${b.id}:3;gone:1"))
        val p = Project(name = "t", features = listOf(b, sh))
        assertTrue(p.toSpec().lines()[1].contains("|faces=@0:3"))
        assertTrue(!p.toSpec().lines()[1].contains("gone"))
        assertEquals(listOf(b.id to 3, "gone" to 1), sh.shellFaces())
        assertTrue(!sh.choiceShown("open"))
    }
}

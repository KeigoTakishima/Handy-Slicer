package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.17: reference points and lines in a sketch (the origin, the part's corners and edges projected onto it) that
 * never move, dimensions and constraints to them, and points kept level / one above the other.
 */
class SketchRefTest {
    @Test fun dimensionFromTheOriginMovesOnlyTheSketch() {
        var s = Sketch()
        val (s1, a) = s.withPoint(5.0, 5.0); s = s1
        val (s2, b) = s.withPoint(15.0, 5.0); s = s2.addLine(a, b)
        val (s3, o) = s.fixedPoint(0.0, 0.0); s = s3
        assertTrue(s.isFixed(o))
        // the same place gives the same reference point
        assertEquals(o, s.fixedPoint(0.0, 0.0).second)
        s = s.setDistance(o, a, SkCon.DX, 8.0)!!
        assertEquals(8.0, s.xy(a)[0], 1e-6)
        assertEquals(0.0, s.xy(o)[0], 1e-9)
        // changing it again keeps the origin where it is (even when the sketch point would be held)
        val c = s.cons.first { it.kind == SkCon.DX }
        s = s.setConstraintValue(c.id, 12.5)!!
        assertEquals(12.5, s.xy(a)[0], 1e-6)
        assertEquals(0.0, s.xy(o)[0], 1e-9)
    }

    @Test fun pointsCanBeKeptLevelOrOneAboveTheOther() {
        var s = Sketch()
        val (s1, a) = s.withPoint(3.0, 4.0); s = s1
        val (s2, b) = s.withPoint(10.0, 9.0); s = s2.addLine(a, b, infer = false)
        val (s3, r) = s.fixedPoint(20.0, 0.0); s = s3
        // a level with the part's corner r: r stays, a goes down to it
        s = s.constrain(SkCon.HORIZ, p = r, q = a)!!
        assertEquals(0.0, s.xy(a)[1], 1e-6)
        assertEquals(20.0, s.xy(r)[0], 1e-9)
        // b straight above a
        s = s.constrain(SkCon.VERT, p = a, q = b)!!
        assertEquals(s.xy(a)[0], s.xy(b)[0], 1e-6)
        assertEquals(0.0, s.xy(a)[1], 1e-6)
        // the marks sit between the two points
        val marks = s.constraintMarks().map { it.text }
        assertTrue("┅" in marks && "┇" in marks)
        // dragging b keeps it above a
        s = s.moveTo(mapOf(b to doubleArrayOf(7.0, 12.0)))!!
        assertEquals(s.xy(a)[0], s.xy(b)[0], 1e-6)
        // the same point twice is no constraint
        assertNull(s.constrain(SkCon.HORIZ, p = a, q = a))
    }

    @Test fun referenceLinesMakeNoProfileButCanBeMeasuredFrom() {
        var s = Sketch()
        val (s1, a) = s.withPoint(0.0, 0.0); s = s1
        val (s2, c) = s.withPoint(10.0, 10.0); s = s2.addRect(a, c)
        // an edge of the part across the rectangle
        val (s3, e) = s.refLine(doubleArrayOf(-20.0, 5.0), doubleArrayOf(30.0, 5.0)); s = s3
        assertTrue(s.ent(e)!!.ref)
        assertEquals(e, s.refLine(doubleArrayOf(30.0, 5.0), doubleArrayOf(-20.0, 5.0)).second)
        assertEquals(1, s.regions().size)
        // the corner of the rectangle 3 mm from that edge (the edge stays)
        s = s.setPointLine(a, e, 3.0)!!
        assertEquals(2.0, s.xy(a)[1], 1e-6)
        val r = s.ent(e)!!
        assertEquals(5.0, s.xy(r.a)[1], 1e-9); assertEquals(5.0, s.xy(r.b)[1], 1e-9)
        // no length written for it, it cannot be trimmed, and it is no profile
        assertTrue(s.labels().none { it.tag == "e:$e" })
        assertNull(s.trim(e, 20.0, 5.0))
        assertEquals(1, s.regions().size)
    }

    @Test fun coincidentWithAReferenceKeepsTheReference() {
        var s = Sketch()
        val (s1, a) = s.withPoint(3.0, 4.0); s = s1
        val (s2, b) = s.withPoint(10.0, 4.0); s = s2.addLine(a, b)
        val (s3, r) = s.fixedPoint(1.0, 1.0); s = s3
        s = s.mergePoints(a, r)!!
        assertTrue(s.pts.any { it.id == r && it.fix })
        assertTrue(s.pts.none { it.id == a })
        assertEquals(r, s.ents.first().a)
        val (s4, r2) = s.fixedPoint(9.0, 9.0)
        assertNull(s4.mergePoints(r, r2))
    }

    @Test fun referencesAreStoredAndDroppedWhenUnused() {
        var s = Sketch()
        val (s1, a) = s.withPoint(5.0, 5.0); s = s1
        val (s2, b) = s.withPoint(15.0, 5.0); s = s2.addLine(a, b)
        val (s3, o) = s.fixedPoint(0.0, 0.0); s = s3
        val (s4, unused) = s.fixedPoint(7.0, 7.0); s = s4
        val (s5, e) = s.refLine(doubleArrayOf(0.0, -3.0), doubleArrayOf(20.0, -3.0)); s = s5
        s = s.setDistance(o, a, SkCon.DY, 5.0)!!
        val back = Sketch.decode(s.encode())
        assertTrue(back.isFixed(o))
        assertTrue(back.ent(e)!!.ref)
        val clean = back.cleanup()
        assertTrue(clean.pts.any { it.id == o })
        assertTrue(clean.pts.none { it.id == unused })
        assertNotNull(clean.ent(e))
        // without the dimension the origin point goes too
        val noDim = clean.removeConstraint(clean.cons.first { it.kind == SkCon.DY }.id).cleanup()
        assertTrue(noDim.pts.none { it.id == o })
        // deleting the reference line takes its points with it
        val noRef = clean.deleteEnt(e)
        assertTrue(noRef.pts.count { it.fix } == 1)
        // dragging a line of the part does nothing
        assertTrue(clean.dragPoints(clean.ent(e)!!).isEmpty())
    }
}

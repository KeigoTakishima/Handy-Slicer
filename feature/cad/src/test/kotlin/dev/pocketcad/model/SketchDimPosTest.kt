package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.59 dimensions moved by dragging, and the lines that show what they measure. */
class SketchDimPosTest {
    private fun near(a: DoubleArray, x: Double, y: Double) = Math.abs(a[0] - x) < 1e-6 && Math.abs(a[1] - y) < 1e-6
    private fun hasLine(ls: List<Pair<DoubleArray, DoubleArray>>, x0: Double, y0: Double, x1: Double, y1: Double) =
        ls.any { (a, b) -> (near(a, x0, y0) && near(b, x1, y1)) || (near(a, x1, y1) && near(b, x0, y0)) }

    /** two points (0,0) and (20,10) with a 水平距離 between them */
    private fun dx(): Pair<Sketch, String> {
        var s = Sketch()
        val (s1, p) = s.withPoint(0.0, 0.0); s = s1
        val (s2, q) = s.withPoint(20.0, 10.0); s = s2
        s = s.setDistance(p, q, SkCon.DX, 20.0)!!
        return s to "c:${s.cons.last { it.kind == SkCon.DX }.id}"
    }

    @Test fun aHorizontalDistanceReachesBothPoints() {
        val (s, tag) = dx()
        val ls = s.dimLines()
        // the dimension line at the first point's height, and an extension line down from the second point to it
        assertTrue(hasLine(ls, 0.0, 0.0, 20.0, 0.0))
        assertTrue(hasLine(ls, 20.0, 10.0, 20.0, 0.0))
        val l = s.labels().first { it.tag == tag }
        assertEquals(10.0, l.x, 1e-9); assertEquals(0.0, l.y, 1e-9)
    }

    @Test fun movedItsDimensionLineGoesWithTheValue() {
        val (s0, tag) = dx()
        val s = s0.withDimPos(tag, 3.0, -5.0)
        val l = s.labels().first { it.tag == tag }
        assertEquals(13.0, l.x, 1e-9); assertEquals(-5.0, l.y, 1e-9)
        val ls = s.dimLines()
        // extension lines from both points down to y = -5, the dimension line between them
        assertTrue(hasLine(ls, 0.0, 0.0, 0.0, -5.0))
        assertTrue(hasLine(ls, 20.0, 10.0, 20.0, -5.0))
        assertTrue(hasLine(ls, 0.0, -5.0, 20.0, -5.0))
        // it goes along when the points move
        val moved = s.translated(5.0, 5.0)
        assertTrue(hasLine(moved.dimLines(), 5.0, 0.0, 25.0, 0.0))
    }

    @Test fun aLineLengthMovedOffTheLineGetsExtensionLines() {
        var s = Sketch()
        val (s1, a) = s.withPoint(0.0, 0.0); s = s1
        val (s2, b) = s.withPoint(0.0, 30.0); s = s2.addLine(a, b, false)
        val tag = "e:${s.ents.last().id}"
        assertTrue(s.dimLines().isEmpty())  // written on the line itself
        // along the line +Y, across it -X: moved 8 mm to the left
        s = s.withDimPos(tag, 0.0, 8.0)
        val p = s.dimPlace(tag)!!
        assertEquals(-8.0, p[0], 1e-9); assertEquals(15.0, p[1], 1e-9)
        val ls = s.dimLines()
        assertTrue(hasLine(ls, 0.0, 0.0, -8.0, 0.0))
        assertTrue(hasLine(ls, 0.0, 30.0, -8.0, 30.0))
        assertTrue(hasLine(ls, -8.0, 0.0, -8.0, 30.0))
    }

    @Test fun aCircleMovedOutHasALineThroughItsCentre() {
        var s = Sketch()
        val (s1, o) = s.withPoint(0.0, 0.0); s = s1.addCircle(o, 5.0)
        val tag = "e:${s.ents.last().id}"
        s = s.withDimPos(tag, 10.0, -5.0)  // from the top (0, 5) to (10, 0)
        val ls = s.dimLines()
        assertTrue(hasLine(ls, -5.0, 0.0, 10.0, 0.0))
    }

    @Test fun keptAndReadBack() {
        val (s0, tag) = dx()
        val s = s0.withDimPos(tag, 3.0, -5.0)
        val back = Sketch.decode(s.encode())
        assertEquals(s.dimPos, back.dimPos)
        assertNotNull(back.dimPlace(tag))
        // a sketch with none moved is stored as before
        assertTrue(!s0.encode().contains("D:"))
        // moved back to its place: forgotten
        assertTrue(s.withDimPos(tag, 0.0, 0.0).dimPos.isEmpty())
    }
}

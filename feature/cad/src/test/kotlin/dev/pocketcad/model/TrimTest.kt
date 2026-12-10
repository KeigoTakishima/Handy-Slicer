package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** トリム: parts of curves between crossings (1.13). */
class TrimTest {
    private fun line(s0: Sketch, x0: Double, y0: Double, x1: Double, y1: Double): Sketch {
        val (s1, a) = s0.withPoint(x0, y0)
        val (s2, b) = s1.withPoint(x1, y1)
        return s2.addLine(a, b, false)
    }

    private fun rect(x0: Double, y0: Double, x1: Double, y1: Double): Sketch {
        val (s1, a) = Sketch().withPoint(x0, y0)
        val (s2, c) = s1.withPoint(x1, y1)
        return s2.addRect(a, c)
    }

    @Test
    fun lineWithNothingCrossingIsDeleted() {
        val s = line(Sketch(), 0.0, 0.0, 10.0, 0.0)
        assertEquals(0, s.trim(s.ents[0].id, 5.0, 0.0)!!.ents.size)
    }

    @Test
    fun endOfALineUpToTheCrossing() {
        // a cross: trimming the right arm leaves the line ending on the other one, which is split there
        var s = line(Sketch(), -10.0, 0.0, 10.0, 0.0)
        s = line(s, 0.0, -10.0, 0.0, 10.0)
        val h = s.ents[0].id
        val t = s.trim(h, 6.0, 0.0)!!
        val hl = t.ent(h)!!
        assertEquals(0.0, t.xy(hl.b)[0], 1e-9)
        assertEquals(-10.0, t.xy(hl.a)[0], 1e-9)
        // the vertical line is split at the crossing: 3 lines, sharing the point
        assertEquals(3, t.ents.size)
        assertTrue(t.ents.count { it.a == hl.b || it.b == hl.b } == 3)
    }

    @Test
    fun middleOfALineBetweenTwoCrossings() {
        var s = line(Sketch(), 0.0, 0.0, 30.0, 0.0)
        s = line(s, 10.0, -5.0, 10.0, 5.0)
        s = line(s, 20.0, -5.0, 20.0, 5.0)
        val h = s.ents[0].id
        val t = s.trim(h, 15.0, 0.0)!!
        val lines = t.ents.filter { e -> t.xy(e.a)[1] == 0.0 && t.xy(e.b)[1] == 0.0 }
        // 0..10 and 20..30 are left
        assertEquals(2, lines.size)
        assertEquals(listOf(10.0, 10.0), lines.map { Math.abs(t.xy(it.b)[0] - t.xy(it.a)[0]) })
    }

    @Test
    fun circleBecomesAnArc() {
        // a ⌀20 circle on the rectangle's top side: trimming the part inside leaves an arc over the top
        val r = rect(-20.0, -10.0, 20.0, 0.0)
        val (s1, c) = r.withPoint(0.0, 0.0)
        val s = s1.addCircle(c, 10.0)
        val circle = s.ents.last().id
        val t = s.trim(circle, 0.0, -10.0)!!
        val arc = t.ent(circle)!!
        assertEquals(SkKind.ARC, arc.kind)
        assertEquals(10.0, t.arcMid(arc)[1], 1e-6) // the top half is left
        // and the rectangle's top side inside the arc: the shape is now a rectangle with a dome
        val top = t.ents.first { e -> e.kind == SkKind.LINE && Math.abs(t.xy(e.a)[1]) < 1e-9 && Math.abs(t.xy(e.b)[1]) < 1e-9 &&
            Math.min(t.xy(e.a)[0], t.xy(e.b)[0]) < 0 && Math.max(t.xy(e.a)[0], t.xy(e.b)[0]) > 0 }
        val u = t.trim(top.id, 0.0, 0.0)
        assertNotNull(u)
        assertEquals(1, u!!.regions().size)
        assertEquals(40.0 * 10 + Math.PI * 100 / 2, Math.abs(u.regions()[0].outer.poly.let { polygonArea(it) }), 1.0)
    }
}

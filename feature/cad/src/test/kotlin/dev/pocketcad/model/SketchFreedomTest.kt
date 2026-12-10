package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.55 which points and curves the dimensions and constraints hold where they are. */
class SketchFreedomTest {
    private fun rect(): Pair<Sketch, Int> {
        var s = Sketch()
        val (s1, a) = s.withPoint(0.0, 0.0); s = s1
        val (s2, c) = s.withPoint(20.0, 10.0); s = s2.addRect(a, c)
        return s to a
    }

    @Test fun aRectangleIsHeldByItsPlaceAndSize() {
        var (s, a) = rect()
        // only 水平 / 垂直: it can move and change size (4 ways)
        var f = s.freedom()
        assertEquals(4, f.dof)
        assertTrue(f.points.isEmpty())
        // its corner placed: 2 ways left (width and height); that corner is held
        s = s.setPosition(a, 0.0, 0.0)!!
        f = s.freedom()
        assertEquals(2, f.dof)
        assertEquals(setOf(a), f.points)
        // width and height: everything held
        val lines = s.ents.filter { it.kind == SkKind.LINE }
        val h = lines.first { val p = s.xy(it.a); val q = s.xy(it.b); Math.abs(p[1] - q[1]) < 1e-9 }
        val v = lines.first { val p = s.xy(it.a); val q = s.xy(it.b); Math.abs(p[0] - q[0]) < 1e-9 }
        s = s.setSize(h.id, 20.0)!!.setSize(v.id, 10.0)!!
        f = s.freedom()
        assertEquals(0, f.dof)
        assertTrue(f.full)
        assertEquals(s.pts.map { it.id }.toSet(), f.points)
        assertEquals(lines.map { it.id }.toSet(), f.ents)
    }

    @Test fun aCircleNeedsItsCentreAndSize() {
        var s = Sketch()
        val (s1, o) = s.withPoint(5.0, 5.0); s = s1.addCircle(o, 3.0)
        val circle = s.ents.last()
        s = s.setPosition(o, 5.0, 5.0)!!
        var f = s.freedom()
        assertTrue(o in f.points)
        assertFalse(circle.id in f.ents)  // its size can still change
        s = s.setSize(circle.id, 6.0)!!
        f = s.freedom()
        assertTrue(circle.id in f.ents)
        assertEquals(0, f.dof)
    }

    @Test fun aDimensionIsDescribedAndListedOnItsLine() {
        var (s, _) = rect()
        val line = s.ents.first { it.kind == SkKind.LINE }
        s = s.setSize(line.id, 25.0)!!
        val mine = s.consOn("e:${line.id}")
        val dim = mine.first { it.isDimension }
        val text = s.describe(dim)
        assertTrue(text, text.startsWith("長さ 25（線 25 mm"))
    }
}

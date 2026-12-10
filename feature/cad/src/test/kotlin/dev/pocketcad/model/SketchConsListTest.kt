package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.53 拘束の削除: every geometric constraint has its own mark (not on top of another) and a line in the list. */
class SketchConsListTest {
    @Test fun everyConstraintHasAMarkOfItsOwn() {
        var s = Sketch()
        val (s1, a) = s.withPoint(0.0, 0.0); s = s1
        val (s2, c) = s.withPoint(20.0, 10.0); s = s2.addRect(a, c)
        val (s3, o) = s.withPoint(50.0, 0.0); s = s3
        val (s4, v) = s.withPoint(60.0, 0.0); s = s4.addPolygon(o, v, 6)
        val geo = s.geometricCons()
        assertTrue(geo.any { it.kind == SkCon.CONCYC })
        val marks = s.constraintMarks()
        assertEquals(geo.map { "c:${it.id}" }.toSet(), marks.map { it.tag }.toSet())
        // no two marks at the same place
        val places = marks.map { Math.round(it.x * 100) to Math.round(it.y * 100) }
        assertEquals(places.size, places.toSet().size)
        assertTrue(geo.all { s.describe(it).isNotEmpty() && !s.describe(it).contains("?") })
    }

    @Test fun theConstraintsOfALineOrAPoint() {
        var s = Sketch()
        val (s1, a) = s.withPoint(0.0, 0.0); s = s1
        val (s2, c) = s.withPoint(20.0, 10.0); s = s2.addRect(a, c)
        val line = s.ents.first()
        val mine = s.geometricCons("e:${line.id}")
        assertTrue(mine.isNotEmpty())
        assertTrue(mine.all { line.id in it.curves })
        assertTrue(s.geometricCons().size >= mine.size)
        val after = s.removeConstraint(mine[0].id)
        assertEquals(s.cons.size - 1, after.cons.size)
    }
}

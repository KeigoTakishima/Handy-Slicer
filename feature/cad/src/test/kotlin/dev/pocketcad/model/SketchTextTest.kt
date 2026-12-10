package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.45 文字: letter outlines in a sketch (a letter O: an outer loop and a hole). */
class SketchTextTest {
    private fun ring(r: Double, n: Int = 24) = (0 until n).map { val a = 2 * Math.PI * it / n; doubleArrayOf(r * Math.cos(a), r * Math.sin(a)) }

    @Test fun outlinesMakeAProfileWithItsHole() {
        val s = Sketch().addOutlines(listOf(ring(5.0), ring(3.0)))
        assertEquals(48, s.ents.size)
        assertTrue(s.ents.all { it.txt && it.kind == SkKind.LINE })
        // one profile: the ring (the inner loop is its hole)
        val outer = s.regions().filter { it.depth % 2 == 0 }
        assertEquals(1, outer.size)
        assertEquals(1, outer[0].holes.size)
        // no dimension written on the letters, their points not shown one by one
        assertTrue(s.labels().isEmpty())
        assertEquals(48, s.textPoints().size)
        assertTrue(s.lineMids().isEmpty())
    }

    @Test fun aTextIsMovedResizedAndDeletedAsAWhole() {
        // two texts and a circle
        var s = Sketch().addOutlines(listOf(ring(5.0), ring(3.0))).addOutlines(listOf(ring(2.0, 8).map { doubleArrayOf(it[0] + 20, it[1]) }))
        val (s1, c) = s.withPoint(-20.0, 0.0); s = s1.addCircle(c, 4.0)
        assertEquals(setOf(1, 2), s.ents.map { it.tg }.filter { it > 0 }.toSet())
        assertEquals(1, s.groupAt(0.5, 4.0)); assertEquals(2, s.groupAt(20.0, 0.0)); assertEquals(null, s.groupAt(-20.0, 0.0))
        // moved: only its own points
        val m = s.moveGroup(1, 3.0, -2.0)
        assertEquals(listOf(-2.0, -7.0, 8.0, 3.0), m.groupBox(1)!!.toList().map { Math.round(it * 1e6) / 1e6 })
        assertEquals(s.groupBox(2)!!.toList(), m.groupBox(2)!!.toList())
        // twice as large about its middle
        val b = s.scaleGroup(1, 2.0).groupBox(1)!!
        assertEquals(-10.0, b[0], 1e-6); assertEquals(10.0, b[2], 1e-6)
        // deleted: its lines and points go, the rest stays
        val d = s.deleteGroup(1)
        assertTrue(d.ents.none { it.tg == 1 })
        assertEquals(9, d.ents.size)
        assertEquals(s.pts.size - 48, d.pts.size)
    }

    @Test fun keptWhenStored() {
        val s = Sketch().addOutlines(listOf(ring(5.0, 8))).let { it.withPoint(20.0, 0.0).first }
        val back = Sketch.decode(s.encode())
        assertEquals(s.ents, back.ents)
        assertTrue(back.ents.all { it.txt })
        // a reference line keeps its flag (and is not text)
        val r = Sketch().refLine(doubleArrayOf(0.0, 0.0), doubleArrayOf(1.0, 0.0)).first
        val rb = Sketch.decode(r.encode())
        assertTrue(rb.ents.single().ref && !rb.ents.single().txt)
    }
}

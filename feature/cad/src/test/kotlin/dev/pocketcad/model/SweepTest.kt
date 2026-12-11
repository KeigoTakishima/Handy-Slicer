package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.60 スイープ: from the profiles of one sketch (入口) to those of another (出口) along an S curve. */
class SweepTest {
    private fun circle(x: Double, y: Double, r: Double): Sketch {
        val (s, c) = Sketch().withPoint(x, y)
        return s.addCircle(c, r)
    }

    @Test
    fun specHasBothEndsWithTheirPlanes() {
        // 入口 on the XY plane, 出口 on a level plane 30 up and moved sideways: an S between them
        val a = Feature.create("sk", strs = mapOf(SK_KEY to circle(0.0, 0.0, 5.0).encode(), FACE_KEY to GROUND))
        val up = Plane.level(30.0)
        val b = Feature.create("sk", strs = mapOf(SK_KEY to circle(20.0, 0.0, 3.0).encode(), FACE_KEY to up.encode()))
        val sw = Feature.create("sweep", mapOf("s" to 70.0), mapOf("op" to "add", SKREF_KEY to a.id, SK2REF_KEY to b.id))
        val p = Project(name = "t", features = listOf(a, b, sw))
        val line = p.toSpec().lines()[2]
        assertTrue(line, line.startsWith("sweep|") && line.contains("|s=70") && line.contains("|prof=c,0,0,5") && line.contains("|prof2=c,20,0,3"))
        assertEquals("0,0,0,1,0,0,0,1,0", line.substringAfter("|spl=").substringBefore("|"))
        assertEquals("0,0,30,1,0,0,0,1,0", line.substringAfter("|spl2=").substringBefore("|"))
        // both sketches count as used
        assertEquals(listOf(2), p.usersOf(0))
        assertEquals(listOf(2), p.usersOf(1))
        assertEquals("S字 70%", sw.summary().substringBefore(" ["))
    }

    @Test
    fun missingExitGivesAnEmptyProfile() {
        val a = Feature.create("sk", strs = mapOf(SK_KEY to circle(0.0, 0.0, 5.0).encode(), FACE_KEY to GROUND))
        val sw = Feature.create("sweep", strs = mapOf("op" to "add", SKREF_KEY to a.id, SK2REF_KEY to "gone"))
        val line = Project(name = "t", features = listOf(a, sw)).toSpec().lines()[1]
        assertTrue(line, line.contains("|prof2=|"))
    }
}

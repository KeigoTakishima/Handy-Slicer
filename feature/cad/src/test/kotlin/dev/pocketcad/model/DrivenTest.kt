package dev.pocketcad.model

import dev.pocketcad.gl.Camera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 従動寸法 / 駆動寸法 of a sketch, and the free orbit of the view (1.15). */
class DrivenTest {
    private fun line(): Pair<Sketch, Pair<Int, Int>> {
        val (s1, a) = Sketch().withPoint(0.0, 0.0)
        val (s2, b) = s1.withPoint(10.0, 0.0)
        return s2.addLine(a, b, false) to (a to b)
    }

    @Test
    fun drivenDimensionOnlyMeasures() {
        val (s0, ab) = line()
        val (a, b) = ab
        val s = s0.setDistance(a, b, SkCon.DIST, 10.0)!!
        val id = s.cons.last().id
        val d = s.withDriving(id, false)!!
        assertFalse(d.isDriving(id))
        assertTrue(d.labels().any { it.text == "(10)" })
        // the point moves freely, and the dimension follows it
        val moved = d.setPosition(b, 25.0, 0.0)!!
        assertEquals(25.0, moved.xy(b)[0], 1e-6)
        assertTrue(moved.labels().any { it.text == "(25)" })
        // saved and read back
        assertFalse(Sketch.decode(moved.encode()).isDriving(id))
        // driving again: holds the value it measures now
        val back = moved.withDriving(id, true)!!
        assertTrue(back.isDriving(id))
        assertTrue(back.labels().any { it.text == "25" })
        // setting the value of a driven one makes it driving
        val set = moved.setConstraintValue(id, 30.0)
        assertNotNull(set)
        assertEquals(30.0, set!!.xy(b)[0] - set.xy(a)[0], 1e-6)
        assertTrue(set.isDriving(id))
    }

    @Test
    fun curveSizesAreDrivenUntilSet() {
        val (s0, _) = line()
        val e = s0.ents[0].id
        assertFalse(s0.isDriving(-1, e))
        assertTrue(s0.labels().any { it.text == "(10)" })
        val s = s0.setSize(e, 12.0)!!
        assertTrue(s.isDriving(-1, e))
        assertTrue(s.labels().any { it.text == "12" })
    }

    @Test
    fun viewTurnsOverTheTop() {
        val c = Camera().apply { yaw = -90f; pitch = 90f }
        c.orbit(0f, 50f) // down past the top
        // over the top: the view is upside down now (1.34: kept as a twist of 180°, not a pitch past 90°)
        org.junit.Assert.assertTrue(c.upDir()[2] < 0f)  // the model's Z points down the screen
        assertEquals(70f, c.elevation(), 1e-3f)
        val (y, p) = c.upright()
        assertEquals(90f, y, 1e-3f); assertEquals(70f, p, 1e-3f)
        // the same eye position either way
        val e1 = c.eyeDir(); val c2 = Camera().apply { yaw = y; pitch = p }; val e2 = c2.eyeDir()
        for (i in 0..2) assertEquals(e1[i], e2[i], 1e-5f)
    }
}

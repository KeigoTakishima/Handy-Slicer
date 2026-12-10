package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 回転, the signed distance of 押し出し and midpoints (1.11). */
class RevolveTest {
    private fun rect(x0: Double, y0: Double, x1: Double, y1: Double): Sketch {
        var s = Sketch()
        val (s1, a) = s.withPoint(x0, y0); s = s1
        val (s2, c) = s.withPoint(x1, y1)
        return s2.addRect(a, c)
    }

    @Test
    fun revolveTakesTheLongSideAsAxis() {
        val sk = rect(10.0, 0.0, 30.0, 5.0)
        val axis = defaultAxis(sk, sk.regions())
        assertTrue(axis.startsWith("e:"))
        val e = axisEnds(sk, axis)
        // a long side: 20 long
        assertEquals(20.0, Math.hypot(e[2] - e[0], e[3] - e[1]), 1e-9)
        val s = Feature.create("sk", strs = mapOf(SK_KEY to sk.encode(), FACE_KEY to GROUND))
        val r = Feature.create("revolve", mapOf("ang" to 360.0), mapOf("op" to "add", SKREF_KEY to s.id, RAX_KEY to axis, FACE_KEY to GROUND))
        val line = Project(name = "t", features = listOf(s, r)).toSpec().lines()[1]
        assertTrue(line, line.startsWith("revolve|") && line.contains("|prof=") && line.contains("|axis="))
        // the axis is given around the shape's position (20, 2.5)
        val ax = line.substringAfter("|axis=").substringBefore("|").split(",").map { it.toDouble() }
        assertTrue(ax.all { kotlin.math.abs(it) <= 10.0 + 1e-9 })
    }

    @Test
    fun axisFallsBackToTheOriginAxes() {
        var s = Sketch()
        val (s1, c) = s.withPoint(0.0, 10.0); s = s1.addCircle(c, 3.0)
        assertEquals("x", defaultAxis(s, s.regions()))
        var t = Sketch()
        val (t1, d) = t.withPoint(10.0, 0.0); t = t1.addCircle(d, 3.0)
        assertEquals("y", defaultAxis(t, t.regions()))
    }

    @Test
    fun signedDistance() {
        val base = Feature.create("box").copy(str = mapOf(FACE_KEY to GROUND, "op" to "add"))
        val up = Feature.create("sketch", mapOf("h" to 6.0), mapOf("op" to "add", DIR_KEY to "up", FACE_KEY to base.id))
        assertEquals(6.0, up.shown("h"), 1e-9)
        val down = up.copy(str = up.str + (DIR_KEY to "down"))
        assertEquals(-6.0, down.shown("h"), 1e-9)
        val sym = up.copy(str = up.str + (DIR_KEY to "sym"))
        assertEquals(6.0, sym.shown("h"), 1e-9)
    }

    @Test
    fun midpointStaysInTheMiddle() {
        val sk = rect(0.0, 0.0, 40.0, 20.0)
        val bottom = sk.ents.first { e -> sk.xy(e.a)[1] == 0.0 && sk.xy(e.b)[1] == 0.0 }
        val (s2, m) = sk.midPoint(bottom.id)!!
        assertEquals(20.0, s2.xy(m)[0], 1e-9)
        // same line again: the same point
        assertEquals(m, s2.midPoint(bottom.id)!!.second)
        // the rectangle 60 wide: the midpoint follows
        val wider = s2.setSize(bottom.id, 60.0)!!
        val a = wider.xy(bottom.a); val b = wider.xy(bottom.b)
        assertEquals((a[0] + b[0]) / 2, wider.xy(m)[0], 1e-6)
        // kept by cleanup (no curve uses it, its constraint does)
        assertTrue(wider.cleanup().pts.any { it.id == m })
        assertTrue(wider.constraintMarks().any { it.text == "◇" })
    }
}

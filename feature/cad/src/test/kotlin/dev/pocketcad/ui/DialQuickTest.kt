package dev.pocketcad.ui

import dev.pocketcad.model.ParamKind
import dev.pocketcad.model.SkKind
import dev.pocketcad.model.Sketch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** 1.41: the dial's three resolutions, and 円・長方形・スロット put with one tap. */
class DialQuickTest {
    private fun t(v: Double, level: Int, n: Int, kind: ParamKind = ParamKind.LENGTH) = DialMath.target(v, kind, level, n)

    @Test fun wholeMillimetresFromWhereItIs() {
        // 5.55 in 1 mm: 6, 7 up and 5, 4 down
        assertEquals(6.0, t(5.55, 0, 1), 1e-9); assertEquals(7.0, t(5.55, 0, 2), 1e-9)
        assertEquals(5.0, t(5.55, 0, -1), 1e-9); assertEquals(4.0, t(5.55, 0, -2), 1e-9)
        // on a whole number it goes on by one
        assertEquals(6.0, t(5.0, 0, 1), 1e-9); assertEquals(4.0, t(5.0, 0, -1), 1e-9)
        assertEquals(5.55, t(5.55, 0, 0), 1e-9)
        assertEquals(-2.0, t(-1.3, 0, -1), 1e-9); assertEquals(-1.0, t(-1.3, 0, 1), 1e-9)
    }

    @Test fun finerStepsGoOnFromTheValue() {
        assertEquals(5.65, t(5.55, 1, 1), 1e-9); assertEquals(5.35, t(5.55, 1, -2), 1e-9)
        assertEquals(5.56, t(5.55, 2, 1), 1e-9); assertEquals(5.52, t(5.55, 2, -3), 1e-9)
        // angles: 5°, 1°, 0.1°
        assertEquals(35.0, t(32.0, 0, 1, ParamKind.ANGLE), 1e-9); assertEquals(32.1, t(32.0, 2, 1, ParamKind.ANGLE), 1e-9)
        assertEquals(listOf(1.0), DialMath.steps(ParamKind.COUNT))
    }

    @Test fun oneTapShapes() {
        val c = quickShape(Sketch(), SkTool.CIRCLE, doubleArrayOf(3.0, 4.0), mapOf("dia" to 12.5))!!
        val circle = c.ents.single { it.kind == SkKind.CIRCLE }
        assertEquals(6.25, circle.r, 1e-9)
        assertEquals(listOf(3.0, 4.0), c.xy(circle.c).toList())

        val r = quickShape(Sketch(), SkTool.RECT, doubleArrayOf(0.0, 0.0), mapOf("rw" to 30.0, "rh" to 8.0))!!
        assertEquals(4, r.ents.count { it.kind == SkKind.LINE })
        assertEquals(-15.0, r.pts.minOf { it.x }, 1e-9); assertEquals(15.0, r.pts.maxOf { it.x }, 1e-9)
        assertEquals(-4.0, r.pts.minOf { it.y }, 1e-9); assertEquals(4.0, r.pts.maxOf { it.y }, 1e-9)

        // a slot 20 long and 6 wide: the arc centres 7 off the middle, radius 3
        val s = quickShape(Sketch(), SkTool.SLOT, doubleArrayOf(10.0, 0.0), mapOf("sl" to 20.0, "sw" to 6.0))!!
        val arcs = s.ents.filter { it.kind == SkKind.ARC }
        assertEquals(2, arcs.size)
        arcs.forEach { val c = s.xy(it.c); val a = s.xy(it.a); assertEquals(3.0, Math.hypot(a[0] - c[0], a[1] - c[1]), 1e-9) }
        assertEquals(listOf(3.0, 17.0), arcs.map { s.xy(it.c)[0] }.sorted())
        assertNotNull(s.regions().firstOrNull())
    }
}

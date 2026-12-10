package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Sketches: curves on shared points, the solver that keeps constraints, and the profiles they enclose. */
class SketchTest {
    private fun pt(s: Sketch, x: Double, y: Double): Pair<Sketch, Int> = s.withPoint(x, y)

    private fun rect(x0: Double, y0: Double, x1: Double, y1: Double, s0: Sketch = Sketch()): Sketch {
        val (s1, a) = pt(s0, x0, y0)
        val (s2, c) = pt(s1, x1, y1)
        return s2.addRect(a, c)
    }

    @Test fun rectangleIsOneProfile() {
        val s = rect(0.0, 0.0, 20.0, 10.0)
        assertEquals(4, s.ents.size)
        assertEquals(4, s.cons.size) // 2 horizontal, 2 vertical
        val r = s.regions()
        assertEquals(1, r.size)
        assertEquals(200.0, r[0].outer.area, 1e-6)
        assertEquals(4, s.profText().split(';').size)
        // drawn the other way round it is the same profile
        assertEquals(1, rect(20.0, 10.0, 0.0, 0.0).regions().size)
    }

    @Test fun circleInsideIsAHole() {
        var s = rect(0.0, 0.0, 40.0, 20.0)
        val (s1, c) = pt(s, 10.0, 10.0)
        s = s1.addCircle(c, 3.0)
        val r = s.regions()
        assertEquals(2, r.size)
        val sel = s.selectedRegions()
        assertEquals(1, sel.size)
        assertEquals(1, sel[0].holes.size)
        assertTrue(s.profText().contains("&c,10,10,3"))
        // a tap inside the circle adds it as a profile of its own
        val t = s.toggleRegion(10.0, 10.0)
        assertEquals(2, t.selectedRegions().size)
        // a tap in the plate leaves it out
        val u = t.toggleRegion(30.0, 10.0)
        assertEquals(1, u.selectedRegions().size)
        // a shape drawn afterwards is in by default; the plate stays out
        val (u1, c2) = pt(u, 60.0, 10.0)
        val v = u1.addCircle(c2, 4.0)
        assertEquals(2, v.selectedRegions().size)
        assertEquals(listOf(true, false), listOf(v.selectedRegions().any { it.contains(60.0, 10.0) }, v.selectedRegions().any { it.contains(30.0, 10.0) }))
        // and back in
        assertEquals(3, v.toggleRegion(30.0, 10.0).selectedRegions().size)
    }

    @Test fun lineSplitsARectangle() {
        var s = rect(0.0, 0.0, 20.0, 10.0)
        val (s1, a) = pt(s, 10.0, 0.0)
        // the split points must be shared: build two rectangles side by side instead
        s = rect(0.0, 0.0, 10.0, 10.0)
        val b = s.pts.first { it.x == 10.0 && it.y == 0.0 }.id
        val d = s.pts.first { it.x == 10.0 && it.y == 10.0 }.id
        var (s2, e) = pt(s, 20.0, 0.0)
        var (s3, f) = pt(s2, 20.0, 10.0)
        s = s3.addLine(b, e).addLine(e, f).addLine(f, d)
        assertEquals(2, s.regions().size)
        assertEquals(2, s.selectedRegions().size)
        assertNotNull(s1); assertTrue(a > 0)
    }

    @Test fun dimensionsKeepTheShape() {
        val s = rect(0.0, 0.0, 20.0, 10.0)
        val bottom = s.ents.first { it.kind == SkKind.LINE && s.xy(it.a)[1] == 0.0 && s.xy(it.b)[1] == 0.0 }
        val t = s.setSize(bottom.id, 30.0)!!
        val xs = t.pts.map { it.x }
        assertEquals(30.0, xs.max() - xs.min(), 1e-6)
        assertEquals(10.0, t.pts.maxOf { it.y } - t.pts.minOf { it.y }, 1e-6)
        assertEquals(300.0, t.regions()[0].outer.area, 1e-4)
        // the start of the line stays
        assertEquals(0.0, t.xy(bottom.a)[0], 1e-6)
        // a second, conflicting length on the top edge is refused
        val top = t.ents.first { it.kind == SkKind.LINE && t.xy(it.a)[1] == 10.0 && t.xy(it.b)[1] == 10.0 }
        assertNull(t.setSize(top.id, 12.0))
        // the same value is fine
        assertNotNull(t.setSize(top.id, 30.0))
        // a corner moved to a position, the rectangle follows
        val u = t.setPosition(bottom.a, 5.0, 2.0)!!
        assertEquals(listOf(5.0, 2.0), u.xy(bottom.a).toList())
        assertEquals(30.0, u.sizeOf(u.ent(bottom.id)!!), 1e-6)
    }

    @Test fun arcsAndCircles() {
        var s = Sketch()
        val (s1, a) = pt(s, 0.0, 0.0)
        val (s2, b) = pt(s1, 20.0, 0.0)
        s = s2.addLine(a, b)
        s = s.addArc3(b, a, 10.0, 10.0)!!
        val r = s.regions()
        assertEquals(1, r.size)
        assertEquals(Math.PI * 100 / 2, r[0].outer.area, 2.0)
        assertTrue(s.profText().split(';').any { it.split(',').size == 4 })
        val arc = s.ents.first { it.kind == SkKind.ARC }
        assertEquals(10.0, s.sizeOf(arc), 1e-6)
        val t = s.setSize(arc.id, 15.0)!!
        assertEquals(15.0, t.sizeOf(t.ent(arc.id)!!), 1e-5)
        assertNull(s.addArc3(a, b, 10.0, 0.0)) // in a line
        // circle diameter
        val (s3, c) = pt(Sketch(), 0.0, 0.0)
        val circ = s3.addCircle(c, 5.0)
        val e = circ.ents[0]
        assertEquals(10.0, circ.sizeOf(e), 1e-9)
        assertEquals(14.0, circ.setSize(e.id, 14.0)!!.sizeOf(circ.setSize(e.id, 14.0)!!.ents[0]), 1e-6)
    }

    @Test fun deleteAndStore() {
        val s = rect(0.0, 0.0, 20.0, 10.0)
        val gone = s.deleteEnt(s.ents[0].id)
        assertEquals(3, gone.ents.size)
        assertEquals(0, gone.regions().size)
        assertEquals(3, gone.cons.size)
        val back = Sketch.decode(s.toggleRegion(5.0, 5.0).encode())
        assertEquals(s.pts.size, back.pts.size)
        assertEquals(s.ents, back.ents)
        assertEquals(s.cons, back.cons)
        // a point and everything on it
        val p = s.ents[0].a
        assertEquals(2, s.deletePoint(p).ents.size)
        // distances between points
        val d = s.setDistance(s.ents[0].a, s.ents[1].b, SkCon.DX, 25.0)!!
        val c = d.cons.last()
        assertEquals(25.0, abs(d.measure(c)), 1e-6)
        assertTrue(d.labels().any { it.text == "↔25" })
    }

    @Test fun featureBuildsFromTheSketch() {
        val s = rect(-10.0, -5.0, 10.0, 5.0)
        val f = Feature.create("sketch", mapOf("h" to 4.0), mapOf(SK_KEY to s.encode()))
        val line = f.toSpecLine()
        assertTrue(line, line.contains("|prof=-10,-5;10,-5;10,5;-10,5") || line.contains("|prof="))
        assertEquals(1, f.sketchParts().size)
        // a 1.6 outline opens as lines
        val old = Feature.create("sketch", strs = mapOf(PTS_KEY to "0,0;10,0;0,10"))
        assertEquals(3, old.sketch()!!.ents.size)
        assertEquals(1, old.sketch()!!.regions().size)
    }

    private fun line(s0: Sketch, x0: Double, y0: Double, x1: Double, y1: Double): Pair<Sketch, Int> {
        val (s1, a) = pt(s0, x0, y0)
        val (s2, b) = pt(s1, x1, y1)
        val s3 = s2.addLine(a, b, false)
        return s3 to s3.ents.last().id
    }

    @Test fun geometricConstraints() {
        var (s, l1) = line(Sketch(), 0.0, 0.0, 10.0, 1.0)
        val (s2, l2) = line(s, 0.0, 5.0, 8.0, 7.0); s = s2
        val par = s.constrain(SkCon.PARALLEL, l1, l2)!!
        assertEquals(0.0, Math.sin(par.lineAngle(par.ent(l1)!!, par.ent(l2)!!)), 1e-6)
        val perp = s.constrain(SkCon.PERP, l1, l2)!!
        assertEquals(1.0, abs(Math.sin(perp.lineAngle(perp.ent(l1)!!, perp.ent(l2)!!))), 1e-6)
        val eq = s.constrain(SkCon.EQUAL, l1, l2)!!
        assertEquals(eq.sizeOf(eq.ent(l1)!!), eq.sizeOf(eq.ent(l2)!!), 1e-5)
        // the first line keeps its place
        assertEquals(10.0, par.xy(par.ent(l1)!!.b)[0], 1e-6)
        // angle between two lines, then the spacing of parallel lines
        val ang = s.setAngle(l1, l2, 30.0)!!
        assertEquals(30.0, abs(Math.toDegrees(ang.lineAngle(ang.ent(l1)!!, ang.ent(l2)!!))), 1e-5)
        assertTrue(ang.labels().any { it.text == "∠30°" })
        val sp = s.setLineLine(l1, l2, 4.0)!!
        val b = sp.ent(l2)!!
        assertEquals(4.0, abs(sp.pointLine(sp.xy(b.a), sp.ent(l1)!!)), 1e-6)
        assertEquals(4.0, abs(sp.pointLine(sp.xy(b.b), sp.ent(l1)!!)), 1e-6)
        // wrong curves are refused
        assertNull(s.constrain(SkCon.TANGENT, l1, l2))
    }

    @Test fun tangentAndPointOnCurve() {
        var (s, l) = line(Sketch(), -10.0, 6.0, 10.0, 6.0)
        val (s1, c) = pt(s, 0.0, 0.0)
        s = s1.addCircle(c, 4.0)
        val circ = s.ents.last().id
        val t = s.constrain(SkCon.TANGENT, l, circ)!!
        assertEquals(t.radiusOf(t.ent(circ)!!), abs(t.pointLine(t.xy(c), t.ent(l)!!)), 1e-6)
        val (s2, p) = pt(t, 3.0, 2.0)
        val on = s2.constrain(SkCon.ON, l, p = p)!!
        assertEquals(0.0, on.pointLine(on.xy(p), on.ent(l)!!), 1e-6)
        val onC = s2.constrain(SkCon.ON, circ, p = p)!!
        assertEquals(onC.radiusOf(onC.ent(circ)!!), Math.hypot(onC.xy(p)[0] - onC.xy(c)[0], onC.xy(p)[1] - onC.xy(c)[1]), 1e-6)
        assertTrue(t.constraintMarks().any { it.text == "⌒" })
    }

    @Test fun polygonAndSlot() {
        val (s0, c) = pt(Sketch(), 0.0, 0.0)
        val (s1, v) = pt(s0, 10.0, 0.0)
        val hex = s1.addPolygon(c, v, 6)
        assertEquals(6, hex.ents.size)
        assertEquals(1, hex.regions().size)
        val side = hex.ents[0]
        val big = hex.setSize(side.id, 20.0)!!
        assertTrue(big.ents.all { abs(big.sizeOf(it) - 20.0) < 1e-5 })
        // corners stay on one circle around the centre
        val rs = big.ents.map { Math.hypot(big.xy(it.a)[0] - big.xy(c)[0], big.xy(it.a)[1] - big.xy(c)[1]) }
        assertEquals(rs.min(), rs.max(), 1e-5)
        assertEquals(7, big.cleanup().pts.size) // the centre is kept
        val (s2, a) = pt(Sketch(), 0.0, 0.0)
        val (s3, b) = pt(s2, 20.0, 0.0)
        val slot = s3.addSlot(a, b, 3.0)
        assertEquals(4, slot.ents.size)
        val r = slot.regions()
        assertEquals(1, r.size)
        assertEquals(20.0 * 6 + Math.PI * 9, r[0].outer.area, 0.5)
        val arc = slot.ents.first { it.kind == SkKind.ARC }
        val wide = slot.setSize(arc.id, 5.0)!!
        assertTrue(wide.ents.filter { it.kind == SkKind.ARC }.all { abs(wide.radiusOf(it) - 5.0) < 1e-5 })
        assertEquals(1, wide.regions().size)
    }

    @Test fun dragAndMerge() {
        val s = rect(0.0, 0.0, 20.0, 10.0)
        val corner = s.pts.first { it.x == 20.0 && it.y == 10.0 }.id
        val moved = s.moveTo(mapOf(corner to doubleArrayOf(30.0, 15.0)))!!
        assertEquals(listOf(30.0, 15.0), moved.xy(corner).toList())
        // still a rectangle
        assertEquals(1, moved.regions().size)
        assertEquals(4, moved.pts.map { it.x }.distinct().size + moved.pts.map { it.y }.distinct().size)
        // a circle dragged by its centre keeps its size
        val (s1, c) = pt(Sketch(), 0.0, 0.0)
        val circ = s1.addCircle(c, 3.0)
        val m2 = circ.moveTo(mapOf(c to doubleArrayOf(5.0, 5.0)))!!
        assertEquals(listOf(5.0, 5.0), m2.xy(c).toList()); assertEquals(3.0, m2.ents[0].r, 1e-9)
        // a fixed point does not follow the finger
        val fixed = s.setPosition(corner, 20.0, 10.0)!!
        val tried = fixed.moveTo(mapOf(corner to doubleArrayOf(40.0, 40.0)))
        assertTrue(tried == null || abs(tried.xy(corner)[0] - 20.0) < 1e-6)
        // 一致: an open chain closed by joining its ends
        var (t, l1) = line(Sketch(), 0.0, 0.0, 10.0, 0.0)
        val a = t.ent(l1)!!.b
        val (t2, q) = pt(t, 5.0, 8.0); t = t2.addLine(a, q, false)
        val (t3, z) = pt(t, 0.5, 0.3); t = t3.addLine(q, z, false)
        assertEquals(0, t.regions().size)
        val joined = t.mergePoints(t.ent(l1)!!.a, z)!!
        assertEquals(1, joined.regions().size)
        assertEquals(3, joined.pts.size)
    }

    @Test fun equalCirclesAndConcentric() {
        val (s1, c1) = pt(Sketch(), 0.0, 0.0)
        val (s2, c2) = pt(s1.addCircle(c1, 5.0), 20.0, 3.0)
        val s3 = s2.addCircle(c2, 8.0)
        val e1 = s3.ents[0].id; val e2 = s3.ents[1].id
        // 等しい: the second circle takes the first one's radius
        val eq = s3.constrain(SkCon.EQUAL, e1, e2)!!
        assertEquals(eq.radiusOf(eq.ent(e1)!!), eq.radiusOf(eq.ent(e2)!!), 1e-6)
        assertEquals(5.0, eq.radiusOf(eq.ent(e1)!!), 1e-6)
        // 同心: one centre (the first circle's), the radii unchanged
        val cc = s3.mergePoints(s3.ent(e1)!!.c, s3.ent(e2)!!.c)!!
        assertEquals(cc.ent(e1)!!.c, cc.ent(e2)!!.c)
        assertEquals(0.0, cc.xy(cc.ent(e2)!!.c)[0], 1e-6)
        assertEquals(8.0, cc.radiusOf(cc.ent(e2)!!), 1e-6)
    }
}

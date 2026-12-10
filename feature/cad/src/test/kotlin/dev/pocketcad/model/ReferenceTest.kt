package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Position references: "measure this feature's position from that feature's reference point". */
class ReferenceTest {
    private fun box(x: Double = 0.0, y: Double = 0.0, z: Double = 0.0) =
        Feature.create("box", mapOf("x" to x, "y" to y, "z" to z))

    private fun line(p: Project, i: Int): Map<String, String> =
        p.toSpec().lines()[i].split('|').drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }

    private fun proj(vararg f: Feature) = Project(name = "t", features = f.toList())

    @Test fun originIsDefault() {
        val p = proj(box(10.0), box(5.0, 6.0, 7.0))
        assertEquals("5", line(p, 1)["x"]); assertEquals("6", line(p, 1)["y"]); assertEquals("7", line(p, 1)["z"])
        assertTrue(p.refOrigin(1).all { it == 0.0 })
    }

    @Test fun offsetFromReferenceFeature() {
        val a = box(10.0, 20.0, 0.0)
        val b = box(1.0, 2.0, 3.0).let { it.copy(str = it.str + (REF_KEY to a.id)) }
        val p = proj(a, b)
        assertEquals("11", line(p, 1)["x"]); assertEquals("22", line(p, 1)["y"]); assertEquals("3", line(p, 1)["z"])
        assertEquals(listOf(11.0, 22.0, 3.0), p.absPosition(1)!!.toList())
    }

    @Test fun chainedReferences() {
        val a = box(10.0)
        val b = box(5.0).let { it.copy(str = it.str + (REF_KEY to a.id)) }
        val c = box(0.1, 0.0, 2.0).let { it.copy(str = it.str + (REF_KEY to b.id)) }
        assertEquals("15.1", line(proj(a, b, c), 2)["x"])
        // order in the list does not matter
        assertEquals("15.1", line(proj(c, b, a), 0)["x"])
    }

    @Test fun cycleFallsBackToOrigin() {
        val a0 = box(1.0); val b0 = box(2.0)
        val a = a0.copy(str = a0.str + (REF_KEY to b0.id))
        val b = b0.copy(str = b0.str + (REF_KEY to a0.id))
        val p = proj(a, b)
        p.toSpec() // must not loop
        assertTrue(p.refBroken(0) || p.refBroken(1))
    }

    @Test fun switchingReferenceKeepsThePartInPlace() {
        val a = box(10.0, 20.0, 5.0)
        val p0 = proj(a, box(3.0, 4.0, 15.0))
        val p1 = p0.withReference(1, a.id)
        assertEquals(p0.toSpec(), p1.toSpec())                 // nothing moved
        assertEquals(-7.0, p1.features[1].n("x"), 1e-12)       // values are now relative
        assertEquals(10.0, p1.features[1].n("z"), 1e-12)
        val p2 = p1.withReference(1, "")
        assertEquals(p0.toSpec(), p2.toSpec())
        assertEquals(3.0, p2.features[1].n("x"), 1e-12)
    }

    @Test fun movingTheReferenceMovesDependents() {
        val a = box(0.0)
        val p = proj(a, box(5.0)).withReference(1, a.id)
        val moved = p.copy(features = listOf(p.features[0].copy(num = p.features[0].num + ("x" to 12.3)), p.features[1]))
        assertEquals("17.3", line(moved, 1)["x"])
    }

    @Test fun holeMeasuredFromFeature() {
        val a = box(10.0, 20.0, 0.0)
        val hz = Feature.create("hole", mapOf("a" to 1.0, "b" to 2.0)).let { it.copy(str = it.str + (REF_KEY to a.id)) }
        assertEquals("11", line(proj(a, hz), 1)["a"]); assertEquals("22", line(proj(a, hz), 1)["b"])
        val hx = Feature.create("hole", mapOf("a" to 1.0, "b" to 2.0), mapOf("axis" to "x", REF_KEY to a.id))
        assertEquals("21", line(proj(a, hx), 1)["a"]); assertEquals("2", line(proj(a, hx), 1)["b"]) // Y, Z
    }

    @Test fun deletingTheReferenceKeepsDependentsInPlace() {
        val a = box(10.0)
        val b = box(5.0, 0.0, 0.0).let { it.copy(str = it.str + (REF_KEY to a.id)) }
        val c = box(1.0).let { it.copy(str = it.str + (REF_KEY to b.id)) }
        val p = proj(a, b, c)
        val before = line(p, 2)["x"]
        val q = p.withoutFeature(1)                       // remove b: c re-attaches to a
        assertEquals(2, q.features.size)
        assertEquals(before, line(q, 1)["x"])
        assertEquals(a.id, q.features[1].refId)
        val r = q.withoutFeature(0)                       // remove a: c goes back to the origin
        assertEquals(before, line(r, 0)["x"])
        assertEquals("", r.features[0].refId)
    }

    @Test fun candidatesExcludeSelfAndDependents() {
        val a = box(); val b = box().let { it.copy(str = it.str + (REF_KEY to a.id)) }
        val p = proj(a, b, Feature.create("fillet"))
        assertFalse(1 in p.refCandidates(0))   // b depends on a
        assertEquals(listOf(0), p.refCandidates(1))
        assertFalse(2 in p.refCandidates(0))   // fillet has no position
    }

    @Test fun holeCentreAsReference() {
        val h = Feature.create("hole", mapOf("a" to 12.0, "b" to 7.0))            // circle centre at X12 Y7
        val c = Feature.create("cylinder", mapOf("x" to 3.0, "y" to -2.0, "z" to 10.0), mapOf(REF_KEY to h.id))
        val p = proj(box(), h, c)
        assertTrue(1 in p.refCandidates(2))
        assertEquals("15", line(p, 2)["x"]); assertEquals("5", line(p, 2)["y"]); assertEquals("10", line(p, 2)["z"])
        assertEquals("◎ #2 穴の中心", p.refLabel(1))
        // switching to the hole's centre keeps the cylinder where it is
        val q = proj(box(), h, Feature.create("cylinder", mapOf("x" to 15.0, "y" to 5.0))).withReference(2, h.id)
        assertEquals(3.0, q.features[2].n("x"), 1e-9); assertEquals(-2.0, q.features[2].n("y"), 1e-9)
        assertEquals("15", line(q, 2)["x"])
    }

    @Test fun roundShapesAreLabelledAsCentres() {
        val p = proj(box(), Feature.create("cylinder"), Feature.create("slot"))
        assertEquals("#1 直方体 (底面の中心)", p.refLabel(0))
        assertEquals("◎ #2 円柱の中心", p.refLabel(1))
        assertEquals("#3 長穴形状 (中心)", p.refLabel(2))
    }

    @Test fun dragAxes() {
        assertEquals(0, box().dragAxis("w")); assertEquals(1, box().dragAxis("d")); assertEquals(2, box().dragAxis("h"))
        assertEquals(null, Feature.create("cylinder").dragAxis("dia"))
        assertEquals(1, Feature.create("hole", strs = mapOf("axis" to "x")).dragAxis("a"))
    }
}

package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.abs

/** 1.31: アセンブリの拘束 (Creo's 一致・距離・平行・法線・中心). */
class AsmConstraintTest {
    private val a = AsmItem(id = "A", partId = "p")
    private fun plane(ox: Double, oy: Double, oz: Double, dx: Double, dy: Double, dz: Double) = AsmGeo(1, listOf(ox, oy, oz), listOf(dx, dy, dz))
    private fun axis(ox: Double, oy: Double, oz: Double, dx: Double, dy: Double, dz: Double, r: Double = 3.0) = AsmGeo(2, listOf(ox, oy, oz), listOf(dx, dy, dz), r)

    private fun world(it: AsmItem, x: Double, y: Double, z: Double) = applyMat(it.matrix(), x, y, z)
    private fun dir(it: AsmItem, x: Double, y: Double, z: Double): DoubleArray {
        val m = it.matrix()
        return doubleArrayOf(m[0] * x + m[1] * y + m[2] * z, m[4] * x + m[5] * y + m[6] * z, m[8] * x + m[9] * y + m[10] * z)
    }

    @Test fun matrixAndAnglesRoundTrip() {
        val it = AsmItem(partId = "p", x = 1.0, y = 2.0, z = 3.0, rx = 30.0, ry = -40.0, rz = 75.0)
        val back = AsmSolver.itemOf(it, it.matrix())
        val m1 = it.matrix(); val m2 = back.matrix()
        for (k in 0 until 12) assertEquals("$k", m1[k], m2[k], 1e-9)
    }

    @Test fun coincidentFacesSitOnEachOther() {
        // A: a 10 mm high box at the origin (its top face). B: elsewhere, upside down, its bottom face picked
        val b = AsmItem(id = "B", partId = "q", x = 50.0, y = 20.0, z = -7.0, rx = 180.0)
        val c = AsmConstraint(type = "coincident", a = "A", ga = plane(0.0, 0.0, 10.0, 0.0, 0.0, 1.0), b = "B", gb = plane(0.0, 0.0, 0.0, 0.0, 0.0, -1.0))
        val r = AsmSolver.solve(listOf(a, b), listOf(c)).first { it.id == "B" }
        // B's bottom in A's top plane, facing down onto it
        assertEquals(10.0, world(r, 0.0, 0.0, 0.0)[2], 1e-9)
        assertEquals(-1.0, dir(r, 0.0, 0.0, -1.0)[2], 1e-9)
        // nothing else moved across the plane
        assertEquals(50.0, world(r, 0.0, 0.0, 0.0)[0], 1e-9)
        // A stays
        assertEquals(a, AsmSolver.solve(listOf(a, b), listOf(c)).first { it.id == "A" })
    }

    @Test fun distanceKeepsTheFacesApart() {
        val b = AsmItem(id = "B", partId = "q", x = 50.0)
        val c = AsmConstraint(type = "distance", a = "A", ga = plane(0.0, 0.0, 10.0, 0.0, 0.0, 1.0), b = "B", gb = plane(0.0, 0.0, 0.0, 0.0, 0.0, -1.0), value = 5.0)
        val r = AsmSolver.solve(listOf(a, b), listOf(c)).first { it.id == "B" }
        assertEquals(15.0, world(r, 0.0, 0.0, 0.0)[2], 1e-9)
    }

    @Test fun centeredPutsTheAxesOnOneLine() {
        // A: a hole along Z through (10, 5); B: a pin along its own X, somewhere else and tilted
        val b = AsmItem(id = "B", partId = "q", x = 40.0, y = -3.0, z = 8.0, rz = 20.0)
        val c = AsmConstraint(type = "centered", a = "A", ga = axis(10.0, 5.0, 0.0, 0.0, 0.0, 1.0), b = "B", gb = axis(0.0, 0.0, 0.0, 1.0, 0.0, 0.0))
        val r = AsmSolver.solve(listOf(a, b), listOf(c)).first { it.id == "B" }
        val d = dir(r, 1.0, 0.0, 0.0)
        assertEquals(1.0, abs(d[2]), 1e-9)  // along Z now
        val p = world(r, 0.0, 0.0, 0.0)
        assertEquals(10.0, p[0], 1e-9); assertEquals(5.0, p[1], 1e-9)  // on A's axis
        // and coincident axes do the same
        val c2 = c.copy(type = "coincident")
        val r2 = AsmSolver.solve(listOf(a, b), listOf(c2)).first { it.id == "B" }
        assertEquals(10.0, world(r2, 0.0, 0.0, 0.0)[0], 1e-9)
    }

    @Test fun normalAndParallel() {
        val b = AsmItem(id = "B", partId = "q", x = 30.0, rx = 25.0, ry = 10.0)
        val n = AsmConstraint(type = "normal", a = "A", ga = plane(0.0, 0.0, 0.0, 0.0, 0.0, 1.0), b = "B", gb = plane(0.0, 0.0, 0.0, 0.0, 0.0, 1.0))
        val rn = AsmSolver.solve(listOf(a, b), listOf(n)).first { it.id == "B" }
        assertEquals(0.0, dir(rn, 0.0, 0.0, 1.0)[2], 1e-9)
        val p = n.copy(type = "parallel")
        val rp = AsmSolver.solve(listOf(a, b), listOf(p)).first { it.id == "B" }
        assertEquals(1.0, abs(dir(rp, 0.0, 0.0, 1.0)[2]), 1e-9)
    }

    @Test fun twoConstraintsTogether() {
        // a pin (axis Z, its end face at z = 0 facing down) into a hole (axis Z through (10, 0)) and onto a face at z = 4
        val b = AsmItem(id = "B", partId = "q", x = 40.0, y = 12.0, z = 9.0, rx = 15.0)
        val cs = listOf(
            AsmConstraint(type = "centered", a = "A", ga = axis(10.0, 0.0, 0.0, 0.0, 0.0, 1.0), b = "B", gb = axis(0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
            AsmConstraint(type = "coincident", a = "A", ga = plane(0.0, 0.0, 4.0, 0.0, 0.0, 1.0), b = "B", gb = plane(0.0, 0.0, 0.0, 0.0, 0.0, -1.0)),
        )
        val r = AsmSolver.solve(listOf(a, b), cs).first { it.id == "B" }
        val p = world(r, 0.0, 0.0, 0.0)
        assertEquals(10.0, p[0], 1e-6); assertEquals(0.0, p[1], 1e-6); assertEquals(4.0, p[2], 1e-6)
    }

    @Test fun whichFacesEachTakes() {
        val pl = plane(0.0, 0.0, 0.0, 0.0, 0.0, 1.0); val ax = axis(0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
        assertNull(AsmConstraint.check("coincident", pl, pl)); assertNull(AsmConstraint.check("coincident", ax, ax))
        assertNotNull(AsmConstraint.check("coincident", pl, ax))
        assertNotNull(AsmConstraint.check("centered", pl, pl)); assertNull(AsmConstraint.check("centered", ax, ax))
        assertNotNull(AsmConstraint.check("distance", ax, ax))
    }
}

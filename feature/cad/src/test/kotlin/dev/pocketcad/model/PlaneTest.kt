package dev.pocketcad.model

import dev.pocketcad.gl.Camera
import dev.pocketcad.ui.CadTools
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sketches and shapes on flat faces in any direction (1.14). */
class PlaneTest {
    private fun near(a: DoubleArray, b: DoubleArray, tol: Double = 1e-6) {
        for (i in a.indices) assertEquals("[$i] ${a.toList()} vs ${b.toList()}", b[i], a[i], tol)
    }

    @Test
    fun anglesRoundTrip() {
        for (a in listOf(doubleArrayOf(10.0, 20.0, 30.0), doubleArrayOf(-50.0, 80.0, 170.0), doubleArrayOf(0.0, 90.0, 45.0), doubleArrayOf(0.0, -90.0, -30.0))) {
            val r = Plane.rotMatrix(a[0], a[1], a[2])
            val b = Plane.eulerOf(r)
            val r2 = Plane.rotMatrix(b[0], b[1], b[2])
            for (i in 0..2) near(r2[i], r[i], 1e-6)
        }
    }

    @Test
    fun faceAxes() {
        // a face looking along +X: sketch X runs along +Y, sketch Y up
        val p = Plane.facing(doubleArrayOf(23.0, 5.0, 7.0), doubleArrayOf(1.0, 0.0, 0.0))
        near(p.u, doubleArrayOf(0.0, 1.0, 0.0)); near(p.v, doubleArrayOf(0.0, 0.0, 1.0)); near(p.o, doubleArrayOf(23.0, 0.0, 0.0))
        near(p.toWorld(4.0, 6.0, 1.0), doubleArrayOf(24.0, 4.0, 6.0))
        near(p.toLocal(doubleArrayOf(24.0, 4.0, 6.0)), doubleArrayOf(4.0, 6.0, 1.0))
        // looking down: X stays, Y turns over
        val d = Plane.facing(doubleArrayOf(1.0, 2.0, 0.0), doubleArrayOf(0.0, 0.0, -1.0))
        near(d.u, doubleArrayOf(1.0, 0.0, 0.0)); near(d.v, doubleArrayOf(0.0, -1.0, 0.0))
        // a level face up is the same as the level plane
        assertTrue(Plane.facing(doubleArrayOf(3.0, 3.0, 46.0), doubleArrayOf(0.0, 0.0, 1.0)) == Plane.level(46.0))
        // saved and read back
        val e = Plane.facing(doubleArrayOf(1.0, 2.0, 3.0), doubleArrayOf(1.0, 1.0, 0.5))
        val back = Plane.decode(e.encode())
        assertNotNull(back)
        near(back!!.n, e.n, 1e-5); near(back.o, e.o, 1e-5)
    }

    @Test
    fun cameraLooksStraightAtTheFace() {
        for (n in listOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, -1.0, 0.0), doubleArrayOf(0.0, 0.0, -1.0), doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.6, 0.0, 0.8))) {
            val pl = Plane.facing(doubleArrayOf(0.0, 0.0, 0.0), n)
            val (y, p) = Camera.anglesFacing(n)
            val cam = Camera().apply { yaw = y; pitch = p }
            val eye = cam.eyeDir().map { it.toDouble() }.toDoubleArray()
            near(eye, pl.n, 1e-5)
            // the plane's Y is up on screen
            near(cam.upDir().map { it.toDouble() }.toDoubleArray(), pl.v, 1e-5)
        }
    }

    @Test
    fun boxOnASideFace() {
        // a 40 × 20 × 10 box; a 直方体 put on its +X face (x = 20) at (y 2, z 5), 6 high
        val base = Feature.create("box", mapOf("w" to 40.0, "d" to 20.0, "h" to 10.0)).copy(str = mapOf(FACE_KEY to GROUND, "op" to "add"))
        val pl = Plane.facing(doubleArrayOf(20.0, 0.0, 5.0), doubleArrayOf(1.0, 0.0, 0.0))
        val face = TopFace(pl.encode(), -1, 0.0, listOf(listOf(doubleArrayOf(-10.0, 0.0), doubleArrayOf(10.0, 0.0), doubleArrayOf(10.0, 10.0), doubleArrayOf(-10.0, 10.0))),
            pl.toWorld(0.0, 5.0), "+X", pl)
        val f = CadTools.newFeature(CadTools.byId("box"), face, doubleArrayOf(2.0, 5.0)).let { it.copy(num = it.num + ("h" to 6.0)) }
        val p = Project(name = "t", features = listOf(base, f)).placed()
        val g = p.features[1]
        assertEquals(0.0, g.n("z"), 1e-9) // stands on the face
        val line = p.toSpec().lines()[1]
        fun v(k: String) = line.substringAfter("|$k=").substringBefore('|').toDouble()
        // world: on x = 20, at y 2, z 5; turned so its height runs along +X
        assertEquals(20.0, v("x"), 1e-6); assertEquals(2.0, v("y"), 1e-6); assertEquals(5.0, v("z"), 1e-6)
        val top = g.toWorld(p.absPosition(1)!!, doubleArrayOf(0.0, 0.0, 6.0))
        near(top, doubleArrayOf(26.0, 2.0, 5.0))
        // the position is measured on the face, from its origin
        assertTrue(p.refCandidates(1).isEmpty())
        assertEquals(setOf("x", "y"), g.movableAxes().keys)
    }

    @Test
    fun holeGoesIntoTheFace() {
        val pl = Plane.facing(doubleArrayOf(0.0, -10.0, 5.0), doubleArrayOf(0.0, -1.0, 0.0))
        val face = TopFace(pl.encode(), -1, 0.0, emptyList(), pl.toWorld(0.0, 5.0), "front", pl)
        val f = CadTools.newFeature(CadTools.byId("hole"), face, doubleArrayOf(3.0, 4.0), depth = 20.0)
        assertEquals("sub", f.s("op"))
        assertEquals("cylinder", f.type)
        assertEquals("穴", CadTools.nameOf(f))
        val p = Project(name = "t", features = listOf(f)).placed()
        assertEquals(-20.0, p.features[0].n("z"), 1e-9)
        // the far end of the hole is 20 mm behind the face (towards +Y)
        val bottom = p.features[0].toWorld(p.absPosition(0)!!, doubleArrayOf(0.0, 0.0, 0.0))
        near(bottom, doubleArrayOf(pl.toWorld(3.0, 4.0)[0], 10.0, 4.0))
    }

    @Test
    fun partFacesAreOfferedOnce() {
        // a box from the core: its top face (z 10) and its +X face
        val raw = floatArrayOf(
            0f, 0f, 1f, 0f, 0f, 10f, 1f, 4f, -20f, -10f, 10f, 20f, -10f, 10f, 20f, 10f, 10f, -20f, 10f, 10f,
            1f, 0f, 0f, 20f, 0f, 5f, 1f, 4f, 20f, -10f, 0f, 20f, 10f, 0f, 20f, 10f, 10f, 20f, -10f, 10f,
        )
        val faces = parsePartFaces(raw)
        assertEquals(2, faces.size)
        assertTrue(faces[1].contains(0.0, 5.0))
        val base = Feature.create("box", mapOf("w" to 40.0, "d" to 20.0, "h" to 10.0)).copy(str = mapOf(FACE_KEY to GROUND, "op" to "add"))
        val c = Project(name = "t", features = listOf(base)).faceCandidates(null, faces)
        // XY, YZ, ZX planes, the box's top face (follows the box), the +X face; the core's top face is not repeated
        assertEquals(5, c.size)
        assertEquals(listOf("XY 面 (Z 0)", "YZ 面 (X 0)", "ZX 面 (Y 0)"), c.take(3).map { it.label })
        assertEquals("+X 向きの面 (X 20)", c[4].label)
    }

    @Test
    fun originPlanesAndOffset() {
        val c = Project(name = "t", features = emptyList()).faceCandidates(null, emptyList())
        val yz = c[1].plane
        val zx = c[2].plane
        // YZ: sketch X = world Y, sketch Y = world Z; ZX: sketch X = world X, sketch Y = world Z (seen from the front)
        assertArrayEquals(doubleArrayOf(0.0, 3.0, 4.0), yz.toWorld(3.0, 4.0), 1e-9)
        assertArrayEquals(doubleArrayOf(3.0, 0.0, 4.0), zx.toWorld(3.0, 4.0), 1e-9)
        assertTrue(c[1].weak && c[2].weak && !c[0].weak)
        assertEquals("YZ 面 (X 0)", Plane.axisName(yz))
        // オフセット: moved along the normal, a fixed plane named by where it is
        val off = c[0].offset(5.0)
        assertEquals("XY 面 (Z 5)", Plane.axisName(off.plane))
        assertArrayEquals(doubleArrayOf(1.0, 2.0, 5.0), Plane.decode(off.id)!!.toWorld(1.0, 2.0), 1e-9)
        assertEquals("YZ 面 (X 7.5)", Plane.axisName(c[1].offset(7.5).plane))
        assertEquals("ZX 面 (Y 2)", Plane.axisName(c[2].offset(-2.0).plane))
        // 1.40: the chips name the plane where it now is
        assertEquals("XY 面 (Z 5)", off.label)
        assertEquals("ZX 面 (Y 2)", c[2].offset(-2.0).label)
        assertEquals("YZ 面 (X -3)", c[1].offset(-3.0).label)
    }
}

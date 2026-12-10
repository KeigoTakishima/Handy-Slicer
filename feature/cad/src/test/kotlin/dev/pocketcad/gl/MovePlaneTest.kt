package dev.pocketcad.gl

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.tan

class MovePlaneTest {
    private fun cam(p: ViewPreset) = Camera().apply { onModel(doubleArrayOf(-20.0, -10.0, 0.0, 20.0, 10.0, 10.0)); preset(p) }
    private fun perPx(c: Camera, h: Float) = 2f * c.dist * tan(Math.toRadians(c.fov / 2.0)).toFloat() / h

    @Test fun planeFollowsView() {
        assertArrayEquals(intArrayOf(0, 1), cam(ViewPreset.TOP).autoPlane())
        assertArrayEquals(intArrayOf(0, 1), cam(ViewPreset.ISO).autoPlane())
        assertArrayEquals(intArrayOf(0, 2), cam(ViewPreset.FRONT).autoPlane())
        assertArrayEquals(intArrayOf(1, 2), cam(ViewPreset.RIGHT).autoPlane())
    }

    @Test fun frontViewRightIsXUpIsZ() {
        val c = cam(ViewPreset.FRONT); val h = 1000f
        val (x, z) = c.dragOnPlane(100f, -50f, 0, 2, h)
        assertEquals(100 * perPx(c, h).toDouble(), x, 1e-3)
        assertEquals(50 * perPx(c, h).toDouble(), z, 1e-3)
    }

    @Test fun topViewRightIsXUpIsY() {
        val c = cam(ViewPreset.TOP); val h = 1000f
        val (x, y) = c.dragOnPlane(0f, -80f, 0, 1, h)
        assertEquals(0.0, x, 0.05)
        assertEquals(80 * perPx(c, h).toDouble(), y, 0.05)
    }

    @Test fun isoDragMovesBothAxes() {
        val c = cam(ViewPreset.ISO)
        val (x, y) = c.dragOnPlane(100f, 0f, 0, 1, 1000f)
        assertTrue(x > 0 && y > 0) // screen right in the iso view runs between +X and +Y
    }

    @Test fun edgeOnPlaneStillMoves() {
        val c = cam(ViewPreset.FRONT) // XY plane seen edge-on
        val (x, y) = c.dragOnPlane(100f, 0f, 0, 1, 1000f)
        assertTrue(x > 0)
        assertEquals(0.0, y, 1e-6)
    }
}

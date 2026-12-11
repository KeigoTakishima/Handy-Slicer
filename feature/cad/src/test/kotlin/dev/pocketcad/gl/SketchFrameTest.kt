package dev.pocketcad.gl

import org.junit.Assert.assertArrayEquals
import org.junit.Test

/** A sketch opens looking straight at its plane from the view nearest the one it was picked from. */
class SketchFrameTest {
    private val x = doubleArrayOf(1.0, 0.0, 0.0)
    private val y = doubleArrayOf(0.0, 1.0, 0.0)
    private val z = doubleArrayOf(0.0, 0.0, 1.0)

    private fun frame(yaw: Float, pitch: Float) = Camera().apply { this.yaw = yaw; this.pitch = pitch; roll = 0f }.let { it.eyeDir() to it.upDir() }

    @Test fun fromFrontAboveTheLevelPlaneIsSeenFromAboveWithYUp() {
        val (e0, u0) = frame(-90f, 45f) // in front, 45° above
        val (e, u) = Camera.sketchFrame(e0, u0, z, x, y)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f), e, 1e-5f)
        assertArrayEquals(floatArrayOf(0f, 1f, 0f), u, 1e-5f)
    }

    @Test fun fromBehindAboveTheLevelPlaneKeepsTheFarSideUp() {
        val (e0, u0) = frame(90f, 45f) // behind, 45° above
        val (e, u) = Camera.sketchFrame(e0, u0, z, x, y)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f), e, 1e-5f)
        assertArrayEquals(floatArrayOf(0f, -1f, 0f), u, 1e-5f)
    }

    @Test fun fromBelowTheLevelPlaneIsSeenFromBelow() {
        val (e0, u0) = frame(-90f, -45f)
        val (e, _) = Camera.sketchFrame(e0, u0, z, x, y)
        assertArrayEquals(floatArrayOf(0f, 0f, -1f), e, 1e-5f)
    }

    @Test fun aFrontFaceFromAboveIsSeenFromTheFrontUpright() {
        val n = doubleArrayOf(0.0, -1.0, 0.0) // the face looking at the viewer in front
        val (e0, u0) = frame(-90f, 45f)
        val (e, u) = Camera.sketchFrame(e0, u0, n, x, z)
        assertArrayEquals(floatArrayOf(0f, -1f, 0f), e, 1e-5f)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f), u, 1e-5f)
    }
}

package dev.pocketcad.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** 1.34: a drag turns the view about the screen's axes (a sideways drag never spins the part about the line of sight). */
class OrbitTest {
    private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    @Test fun fromTheFrontSidewaysTurnsAboutTheVertical() {
        val c = Camera().apply { yaw = -90f; pitch = 0f; roll = 0f }
        c.orbit(100f, 0f)
        assertEquals(-130f, c.yaw, 1e-3f)
        assertEquals(0f, c.pitch, 1e-3f)
        assertEquals(0f, c.roll, 1e-3f)
    }

    @Test fun fromTheFrontUpDownTilts() {
        val c = Camera().apply { yaw = -90f; pitch = 0f }
        c.orbit(0f, 50f)
        assertEquals(20f, c.pitch, 1e-3f)
        assertEquals(-90f, c.yaw, 1e-3f)
    }

    @Test fun lookingStraightDownSidewaysMovesTheLineOfSight() {
        val c = Camera().apply { yaw = -90f; pitch = 90f; roll = 0f }
        val e0 = c.eyeDir(); val u0 = c.upDir()
        c.orbit(100f, 0f)
        val e1 = c.eyeDir(); val u1 = c.upDir()
        // the line of sight has turned by 40° (before: it stayed and the part spun about it)
        assertEquals(Math.cos(Math.toRadians(40.0)).toFloat(), dot(e0, e1), 1e-3f)
        // about the screen's up axis: up stays
        assertEquals(1f, dot(u0, u1), 1e-3f)
        assertTrue(abs(c.pitch) < 89f)
    }

    @Test fun upAndSightStayAtRightAnglesAfterManyDrags() {
        val c = Camera().apply { yaw = -55f; pitch = 28f }
        repeat(50) { c.orbit(37f, -23f); c.orbit(-11f, 41f) }
        val e = c.eyeDir(); val u = c.upDir()
        assertEquals(0f, dot(e, u), 1e-3f)
        assertEquals(1f, dot(u, u), 1e-3f)
        // and the angles say the same view again
        val e2 = e.copyOf(); val u2 = u.copyOf()
        c.setFrom(e2, u2)
        assertEquals(1f, dot(c.eyeDir(), e), 1e-4f)
        assertEquals(1f, dot(c.upDir(), u), 1e-3f)
    }
}

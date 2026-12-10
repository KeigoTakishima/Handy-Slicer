package dev.pocketcad.gl

import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.35: ▲ ▼ ◀ ▶ turn the view 90° about the screen's axes; going to a view is one shortest turn. */
class StepViewTest {
    private fun same(a: FloatArray, b: FloatArray, msg: String) { for (i in 0..2) assertEquals(msg, b[i], a[i], 1e-4f) }
    private val X = floatArrayOf(1f, 0f, 0f); private val Y = floatArrayOf(0f, 1f, 0f); private val Z = floatArrayOf(0f, 0f, 1f)
    private fun neg(a: FloatArray) = floatArrayOf(-a[0], -a[1], -a[2])

    @Test fun fromTheFront() {
        val c = Camera().apply { yaw = -90f; pitch = 0f }
        c.stepFrame(0).let { (e, u) -> same(e, Z, "▲ top"); same(u, Y, "▲ up") }
        c.stepFrame(1).let { (e, u) -> same(e, neg(Z), "▼ bottom"); same(u, neg(Y), "▼ up") }
        c.stepFrame(2).let { (e, u) -> same(e, neg(X), "◀ left"); same(u, Z, "◀ up") }
        c.stepFrame(3).let { (e, u) -> same(e, X, "▶ right"); same(u, Z, "▶ up") }
    }

    @Test fun fromAboveRightTurnsAboutTheScreensVertical() {
        // looking down, +Y up on screen, +X to the right
        val c = Camera().apply { yaw = -90f; pitch = 90f }
        c.stepFrame(3).let { (e, u) -> same(e, X, "▶ the right side comes to the front"); same(u, Y, "screen up stays") }
        c.stepFrame(0).let { (e, u) -> same(e, Y, "▲ the back"); same(u, neg(Z), "▲ up") }
        // nearly from above: the same
        val c2 = Camera().apply { yaw = -88f; pitch = 86f }
        c2.stepFrame(3).let { (e, _) -> same(e, X, "nearly above ▶") }
    }

    @Test fun theTurnOnTheWayNeverSpinsAboutTheLineOfSight() {
        // from above to the right side: half way the eye is between the two, up still +Y
        val (e0, u0) = Camera.frameOf(-90f, 90f, 0f)
        val (e, u) = Camera.slerpFrame(e0, u0, X, Y, 0.5f)
        val s = Math.sqrt(0.5).toFloat()
        same(e, floatArrayOf(s, 0f, s), "half way")
        same(u, Y, "up kept")
        // the ends
        Camera.slerpFrame(e0, u0, X, Y, 1f).let { (e1, u1) -> same(e1, X, "end"); same(u1, Y, "end up") }
    }

    @Test fun setFromFollowsTheFrame() {
        val c = Camera()
        c.setFrom(X, Y)
        same(c.eyeDir(), X, "eye"); same(c.upDir(), Y, "up")
    }
}

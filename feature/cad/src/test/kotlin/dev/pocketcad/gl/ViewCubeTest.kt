package dev.pocketcad.gl

import dev.pocketcad.model.SkCon
import dev.pocketcad.model.Sketch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** The 90° arrows of the view cube, and 一致 with the sketch origin. */
class ViewCubeTest {
    private fun cam(yaw: Float, pitch: Float) = Camera().apply { this.yaw = yaw; this.pitch = pitch }

    @Test
    fun arrowsFromTheFront() {
        val front = cam(-90f, 0f)
        assertEquals(-90f to 90f, front.stepTarget(0))  // ▲ top
        assertEquals(-90f to -90f, front.stepTarget(1)) // ▼ bottom
        assertEquals(-180f to 0f, front.stepTarget(2))    // ◀ left
        assertEquals(0f to 0f, front.stepTarget(3))       // ▶ right
    }

    @Test
    fun arrowsSnapToTheNearestFace() {
        // a little off the right view: ▶ goes on to the back
        assertEquals(90f to 0f, cam(8f, 12f).stepTarget(3))
        // from the top: ▲ back, ▼ front
        assertEquals(90f to 0f, cam(-90f, 89.9f).stepTarget(0))
        assertEquals(0f to 0f, cam(-30f, 70f).stepTarget(1)) // the screen turns with the yaw
    }

    @Test
    fun pointAndLineOntoTheOrigin() {
        var s = Sketch()
        val (s1, a) = s.withPoint(3.0, 4.0); s = s1
        val (s2, b) = s.withPoint(10.0, 4.0); s = s2.addLine(a, b, infer = false)
        val p = s.setPosition(a, 0.0, 0.0)!!
        assertEquals(0.0, p.xy(a)[0], 1e-6); assertEquals(0.0, p.xy(a)[1], 1e-6)
        val line = s.ents.first().id
        val q = s.onOrigin(line)
        assertNotNull(q)
        assertEquals(0.0, q!!.pointLine(doubleArrayOf(0.0, 0.0), q.ent(line)!!), 1e-6)
        assertEquals(1, q.cons.count { it.kind == SkCon.ON })
    }
}

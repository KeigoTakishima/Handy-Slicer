package io.github.keigotakishima.handyslicer.core.math

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MathTest {
    private fun assertVec(expected: Vec3, actual: Vec3, eps: Float = 1e-4f) {
        assertTrue(abs(expected.x - actual.x) < eps && abs(expected.y - actual.y) < eps && abs(expected.z - actual.z) < eps, "expected $expected but was $actual")
    }

    @Test
    fun quatRotatesAroundZ() {
        val q = Quat.fromAxisAngleDegrees(Vec3.UNIT_Z, 90f)
        assertVec(Vec3(0f, 1f, 0f), q.rotate(Vec3.UNIT_X))
    }

    @Test
    fun eulerRoundTrip() {
        val e = Vec3(30f, -20f, 45f)
        assertVec(e, Quat.fromEulerDegrees(e).toEulerDegrees(), 1e-2f)
    }

    @Test
    fun fromToMapsDirection() {
        val from = Vec3(0.3f, 0.5f, 0.8f).normalized()
        val to = Vec3(0f, 0f, -1f)
        assertVec(to, Quat.fromTo(from, to).rotate(from))
        assertVec(Vec3.UNIT_Z, Quat.fromTo(-Vec3.UNIT_Z, Vec3.UNIT_Z).rotate(-Vec3.UNIT_Z))
    }

    @Test
    fun matrixMatchesQuatAndInverse() {
        val q = Quat.fromEulerDegrees(Vec3(10f, 20f, 30f))
        val m = Mat4.compose(Vec3(5f, 6f, 7f), q, Vec3(2f, 2f, 2f))
        val p = Vec3(1f, 2f, 3f)
        assertVec(q.rotate(p * 2f) + Vec3(5f, 6f, 7f), m.transformPoint(p))
        assertVec(p, m.inverse().transformPoint(m.transformPoint(p)))
    }

    @Test
    fun rayHitsBoxAndTriangle() {
        val ray = Ray(Vec3(0f, 0f, 10f), Vec3(0f, 0f, -1f))
        assertEquals(9f, assertNotNull(ray.intersect(Aabb(Vec3(-1f, -1f, -1f), Vec3(1f, 1f, 1f)))), 1e-4f)
        val tri = floatArrayOf(-1f, -1f, 0f, 1f, -1f, 0f, 0f, 1f, 0f)
        assertEquals(10f, assertNotNull(ray.intersectTriangle(tri, 0)), 1e-4f)
        assertNull(Ray(Vec3(5f, 5f, 10f), Vec3(0f, 0f, -1f)).intersectTriangle(tri, 0))
    }
}

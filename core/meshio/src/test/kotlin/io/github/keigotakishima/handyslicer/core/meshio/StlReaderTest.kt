package io.github.keigotakishima.handyslicer.core.meshio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class StlReaderTest {

    /** 10x20x30 mm の直方体（12 三角形）。 */
    private val boxTriangles: List<FloatArray> = run {
        val x = 10f; val y = 20f; val z = 30f
        val v = arrayOf(
            floatArrayOf(0f, 0f, 0f), floatArrayOf(x, 0f, 0f), floatArrayOf(x, y, 0f), floatArrayOf(0f, y, 0f),
            floatArrayOf(0f, 0f, z), floatArrayOf(x, 0f, z), floatArrayOf(x, y, z), floatArrayOf(0f, y, z),
        )
        val f = arrayOf(
            intArrayOf(0, 2, 1), intArrayOf(0, 3, 2), intArrayOf(4, 5, 6), intArrayOf(4, 6, 7),
            intArrayOf(0, 1, 5), intArrayOf(0, 5, 4), intArrayOf(1, 2, 6), intArrayOf(1, 6, 5),
            intArrayOf(2, 3, 7), intArrayOf(2, 7, 6), intArrayOf(3, 0, 4), intArrayOf(3, 4, 7),
        )
        f.map { t -> floatArrayOf(*v[t[0]], *v[t[1]], *v[t[2]]) }
    }

    private fun binaryStl(header: String = "binary"): ByteArray {
        val buf = ByteBuffer.allocate(84 + 50 * boxTriangles.size).order(ByteOrder.LITTLE_ENDIAN)
        val h = header.toByteArray().copyOf(80)
        buf.put(h)
        buf.putInt(boxTriangles.size)
        for (t in boxTriangles) {
            repeat(3) { buf.putFloat(0f) }
            for (c in t) buf.putFloat(c)
            buf.putShort(0)
        }
        return buf.array()
    }

    private fun asciiStl(): ByteArray = buildString {
        appendLine("solid box")
        for (t in boxTriangles) {
            appendLine("  facet normal 0 0 0")
            appendLine("    outer loop")
            for (i in 0 until 3) appendLine("      vertex ${t[i * 3]} ${t[i * 3 + 1]} ${t[i * 3 + 2]}")
            appendLine("    endloop")
            appendLine("  endfacet")
        }
        appendLine("endsolid box")
    }.toByteArray()

    @Test
    fun readsBinary() {
        val mesh = StlReader.read(binaryStl())
        assertEquals(12, mesh.triangleCount)
        assertEquals(10f, mesh.bounds.size.x, 1e-4f)
        assertEquals(20f, mesh.bounds.size.y, 1e-4f)
        assertEquals(30f, mesh.bounds.size.z, 1e-4f)
        assertEquals(0f, mesh.bounds.center.x, 1e-4f) // 中心が原点に正規化される
    }

    @Test
    fun readsBinaryWhoseHeaderStartsWithSolid() {
        assertEquals(12, StlReader.read(binaryStl(header = "solid but actually binary")).triangleCount)
    }

    @Test
    fun readsAscii() {
        val mesh = StlReader.read(asciiStl())
        assertEquals(12, mesh.triangleCount)
        assertEquals(30f, mesh.bounds.size.z, 1e-4f)
    }

    @Test
    fun rejectsGarbage() {
        assertFailsWith<MeshFormatException> { StlReader.read("hello".toByteArray()) }
    }
}

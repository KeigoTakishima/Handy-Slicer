package io.github.keigotakishima.handyslicer.render

import kotlin.math.hypot
import kotlin.math.min

/**
 * Orientation marks on the plate: X / Y / Z axes at the origin (front left) with their letters, and "FRONT" in front of
 * the plate. Triangles as position + normal (6 floats per vertex), each part with its color.
 */
internal object PlateMarks {
    private val RED = floatArrayOf(0.98f, 0.36f, 0.36f, 1f)
    private val GREEN = floatArrayOf(0.40f, 0.90f, 0.45f, 1f)
    private val BLUE = floatArrayOf(0.40f, 0.62f, 1f, 1f)
    private val LABEL = floatArrayOf(0.80f, 0.83f, 0.88f, 1f)

    /** Strokes of letters in a 1 × 1 box (x right, y up). */
    private val FONT: Map<Char, List<FloatArray>> = mapOf(
        'X' to listOf(floatArrayOf(0f, 0f, 1f, 1f), floatArrayOf(0f, 1f, 1f, 0f)),
        'Y' to listOf(floatArrayOf(0f, 1f, 0.5f, 0.5f, 1f, 1f), floatArrayOf(0.5f, 0.5f, 0.5f, 0f)),
        'Z' to listOf(floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)),
        'F' to listOf(floatArrayOf(0f, 0f, 0f, 1f, 1f, 1f), floatArrayOf(0f, 0.52f, 0.75f, 0.52f)),
        'R' to listOf(floatArrayOf(0f, 0f, 0f, 1f, 0.8f, 1f, 1f, 0.85f, 1f, 0.67f, 0.8f, 0.52f, 0f, 0.52f), floatArrayOf(0.45f, 0.52f, 1f, 0f)),
        'O' to listOf(floatArrayOf(0.22f, 0f, 0.78f, 0f, 1f, 0.22f, 1f, 0.78f, 0.78f, 1f, 0.22f, 1f, 0f, 0.78f, 0f, 0.22f, 0.22f, 0f)),
        'N' to listOf(floatArrayOf(0f, 0f, 0f, 1f, 1f, 0f, 1f, 1f)),
        'T' to listOf(floatArrayOf(0f, 1f, 1f, 1f), floatArrayOf(0.5f, 1f, 0.5f, 0f)),
    )

    fun build(bedX: Float, bedY: Float): List<Pair<FloatArray, FloatArray>> {
        val len = (min(bedX, bedY) * 0.14f).coerceIn(15f, 40f)
        val t = 0.9f // axis thickness
        val size = len * 0.26f // letter size
        val stroke = size * 0.14f
        val z = 0.08f

        val x = ArrayList<Float>(); val y = ArrayList<Float>(); val zz = ArrayList<Float>(); val front = ArrayList<Float>()
        box(x, 0f, -t / 2, 0f, len, t / 2, t)
        box(y, -t / 2, 0f, 0f, t / 2, len, t)
        box(zz, -t / 2, -t / 2, 0f, t / 2, t / 2, len)
        // letters just past the tips: X and Y lying on the plate, Z standing, facing the front
        text(x, "X", len + size * 0.35f, -size / 2, size, stroke) { u, v -> floatArrayOf(u, v, z) }
        text(y, "Y", -size / 2, len + size * 0.35f, size, stroke) { u, v -> floatArrayOf(u, v, z) }
        text(zz, "Z", -size / 2, len + size * 0.35f, size, stroke, flat = false) { u, v -> floatArrayOf(u, 0f, v) }
        val word = "FRONT"
        val fs = (bedX * 0.045f).coerceIn(5f, 12f)
        val w = word.length * fs * 0.95f
        text(front, word, bedX / 2 - w / 2, -fs * 1.7f, fs, fs * 0.14f, advance = fs * 0.95f, glyphWidth = fs * 0.7f) { u, v -> floatArrayOf(u, v, z) }
        return listOf(x.toFloatArray() to RED, y.toFloatArray() to GREEN, zz.toFloatArray() to BLUE, front.toFloatArray() to LABEL)
    }

    private fun text(
        out: ArrayList<Float>, s: String, x0: Float, y0: Float, size: Float, stroke: Float,
        advance: Float = size, glyphWidth: Float = size * 0.75f, flat: Boolean = true,
        place: (Float, Float) -> FloatArray,
    ) {
        for ((i, c) in s.withIndex()) {
            val gx = x0 + i * advance
            for (line in FONT[c] ?: continue) {
                for (k in 0 until line.size / 2 - 1) {
                    val ax = gx + line[2 * k] * glyphWidth; val ay = y0 + line[2 * k + 1] * size
                    val bx = gx + line[2 * k + 2] * glyphWidth; val by = y0 + line[2 * k + 3] * size
                    segment(out, ax, ay, bx, by, stroke, flat, place)
                }
            }
        }
    }

    /** A stroke from a to b, [w] wide, its ends pushed out by half that so the joints close. */
    private fun segment(out: ArrayList<Float>, ax: Float, ay: Float, bx: Float, by: Float, w: Float, flat: Boolean, place: (Float, Float) -> FloatArray) {
        val l = hypot(bx - ax, by - ay)
        if (l < 1e-4f) return
        val dx = (bx - ax) / l * w / 2; val dy = (by - ay) / l * w / 2
        val nx = -dy; val ny = dx
        val p = listOf(
            place(ax - dx + nx, ay - dy + ny), place(bx + dx + nx, by + dy + ny),
            place(bx + dx - nx, by + dy - ny), place(ax - dx - nx, ay - dy - ny),
        )
        val n = if (flat) floatArrayOf(0f, 0f, 1f) else floatArrayOf(0f, -1f, 0f)
        for (i in intArrayOf(0, 1, 2, 0, 2, 3)) { out.addAll(p[i].toList()); out.addAll(n.toList()) }
    }

    private fun box(out: ArrayList<Float>, x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float) {
        fun quad(a: FloatArray, b: FloatArray, c: FloatArray, d: FloatArray, n: FloatArray) {
            for (v in listOf(a, b, c, a, c, d)) { out.addAll(v.toList()); out.addAll(n.toList()) }
        }
        val p = { x: Float, y: Float, z: Float -> floatArrayOf(x, y, z) }
        quad(p(x0, y0, z1), p(x1, y0, z1), p(x1, y1, z1), p(x0, y1, z1), floatArrayOf(0f, 0f, 1f))
        quad(p(x0, y0, z0), p(x1, y0, z0), p(x1, y0, z1), p(x0, y0, z1), floatArrayOf(0f, -1f, 0f))
        quad(p(x0, y1, z0), p(x1, y1, z0), p(x1, y1, z1), p(x0, y1, z1), floatArrayOf(0f, 1f, 0f))
        quad(p(x0, y0, z0), p(x0, y1, z0), p(x0, y1, z1), p(x0, y0, z1), floatArrayOf(-1f, 0f, 0f))
        quad(p(x1, y0, z0), p(x1, y1, z0), p(x1, y1, z1), p(x1, y0, z1), floatArrayOf(1f, 0f, 0f))
    }
}

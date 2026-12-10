package dev.pocketcad.data

import android.graphics.Bitmap
import dev.pocketcad.core.NativeCad
import dev.pocketcad.model.Project
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** A part's surface as triangles (px py pz nx ny nz per vertex), its edges (segments) and bounds. */
class PartMesh(val tris: FloatArray, val edges: FloatArray, val bbox: DoubleArray)

/** A part drawn in an assembly or a preview: its mesh, placement (3 × 4 row-major) and colour. */
class Placed(val mesh: PartMesh, val mat: DoubleArray, val colour: Int)

/** Colours of the parts of an assembly (in turn). */
val PART_COLOURS = intArrayOf(
    0xFFF5A338.toInt(), 0xFF61A8F5.toInt(), 0xFF8FD18F.toInt(), 0xFFE88C9E.toInt(),
    0xFFC9A6F0.toInt(), 0xFFE6D66E.toInt(), 0xFF6FD0D0.toInt(), 0xFFB8B8B8.toInt(),
)

val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)

/**
 * Builds parts outside the editor (assemblies, previews) on one thread of their own, and keeps the meshes of the
 * parts as they were last saved.
 */
object PartGeometry {
    val dispatcher = Dispatchers.Default.limitedParallelism(1)
    private val cache = HashMap<String, Pair<Long, PartMesh?>>()
    private val errors = HashMap<String, String>()

    /** The mesh of [p] (null if it does not build); call on [dispatcher]. */
    fun mesh(p: Project): PartMesh? {
        cache[p.id]?.let { (t, m) -> if (t == p.updated) return m }
        val h = NativeCad.build(p.toSpec())
        val m = if (h == 0L) {
            errors[p.id] = NativeCad.lastError()
            null
        } else try {
            val inf = NativeCad.info(h)
            val bbox = inf.copyOfRange(0, 6)
            val diag = sqrt((bbox[3] - bbox[0]).let { it * it } + (bbox[4] - bbox[1]).let { it * it } + (bbox[5] - bbox[2]).let { it * it })
            val a = NativeCad.mesh(h, (diag * 0.0015).coerceIn(0.01, 0.5), 0.3)
            if (a[0].isEmpty()) null else PartMesh(a[0], a[1], bbox)
        } finally {
            NativeCad.release(h)
        }
        cache[p.id] = p.updated to m
        return m
    }

    /** A native handle of [p] (the caller releases it), 0 if it does not build; call on [dispatcher]. */
    fun handle(p: Project): Long = NativeCad.build(p.toSpec())

    fun error(id: String): String? = errors[id]

    // ---------------------------------------------------------------- preview images
    /**
     * The parts drawn from the front right, a little above (as the 3D views start), shaded, into a square image of
     * [size] pixels with a transparent background.
     */
    fun render(parts: List<Placed>, size: Int = 320): Bitmap? {
        if (parts.isEmpty()) return null
        val ss = 2  // drawn twice as large, then scaled down (smooth edges)
        val n = size * ss
        // view: turned about Z by yaw, then tilted by pitch
        val yaw = Math.toRadians(-35.0); val pitch = Math.toRadians(32.0)
        val cy = cos(yaw); val sy = sin(yaw); val cp = cos(pitch); val sp = sin(pitch)
        // camera axes in world: right r, up u, towards the eye e
        val r = doubleArrayOf(cy, sy, 0.0)
        val e = doubleArrayOf(sy * cp, -cy * cp, sp)
        val u = doubleArrayOf(-sy * sp, cy * sp, cp)
        var x0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
        val views = parts.map { pl ->
            val t = pl.mesh.tris
            val m = pl.mat
            val v = FloatArray(t.size)
            var i = 0
            while (i < t.size) {
                val px = t[i].toDouble(); val py = t[i + 1].toDouble(); val pz = t[i + 2].toDouble()
                val wx = m[0] * px + m[1] * py + m[2] * pz + m[3]
                val wy = m[4] * px + m[5] * py + m[6] * pz + m[7]
                val wz = m[8] * px + m[9] * py + m[10] * pz + m[11]
                val nx0 = t[i + 3].toDouble(); val ny0 = t[i + 4].toDouble(); val nz0 = t[i + 5].toDouble()
                val nx = m[0] * nx0 + m[1] * ny0 + m[2] * nz0
                val ny = m[4] * nx0 + m[5] * ny0 + m[6] * nz0
                val nz = m[8] * nx0 + m[9] * ny0 + m[10] * nz0
                val sx = wx * r[0] + wy * r[1] + wz * r[2]
                val syv = wx * u[0] + wy * u[1] + wz * u[2]
                val d = wx * e[0] + wy * e[1] + wz * e[2]
                v[i] = sx.toFloat(); v[i + 1] = syv.toFloat(); v[i + 2] = d.toFloat()
                v[i + 3] = (nx * r[0] + ny * r[1] + nz * r[2]).toFloat()
                v[i + 4] = (nx * u[0] + ny * u[1] + nz * u[2]).toFloat()
                v[i + 5] = (nx * e[0] + ny * e[1] + nz * e[2]).toFloat()
                x0 = min(x0, sx); x1 = max(x1, sx); y0 = min(y0, syv); y1 = max(y1, syv)
                i += 6
            }
            v
        }
        if (x0 > x1) return null
        val sc = 0.88 * n / max(1e-6, max(x1 - x0, y1 - y0))
        val ox = n / 2.0 - (x0 + x1) / 2 * sc
        val oy = n / 2.0 + (y0 + y1) / 2 * sc
        val px = IntArray(n * n)
        val depth = FloatArray(n * n) { -Float.MAX_VALUE }
        // light from the eye, a little from above and the left
        val lx = -0.35; val ly = 0.55; val lz = 0.76
        for ((k, v) in views.withIndex()) {
            val col = parts[k].colour
            val cr = (col shr 16) and 255; val cg = (col shr 8) and 255; val cb = col and 255
            var i = 0
            while (i + 17 < v.size) {
                val ax = (ox + v[i] * sc).toFloat(); val ay = (oy - v[i + 1] * sc).toFloat(); val az = v[i + 2]
                val bx = (ox + v[i + 6] * sc).toFloat(); val by = (oy - v[i + 7] * sc).toFloat(); val bz = v[i + 8]
                val qx = (ox + v[i + 12] * sc).toFloat(); val qy = (oy - v[i + 13] * sc).toFloat(); val qz = v[i + 14]
                // flat shade from the mean normal (facing the eye: both sides lit)
                var nx = v[i + 3] + v[i + 9] + v[i + 15]; var ny = v[i + 4] + v[i + 10] + v[i + 16]; var nz = v[i + 5] + v[i + 11] + v[i + 17]
                val nl = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6f)
                nx /= nl; ny /= nl; nz /= nl
                if (nz < 0) { nx = -nx; ny = -ny; nz = -nz }
                val dif = max(0.0, nx * lx + ny * ly + nz * lz)
                val sh = 0.38 + 0.62 * dif
                val c = (0xFF shl 24) or ((cr * sh).toInt().coerceIn(0, 255) shl 16) or ((cg * sh).toInt().coerceIn(0, 255) shl 8) or (cb * sh).toInt().coerceIn(0, 255)
                fill(px, depth, n, ax, ay, az, bx, by, bz, qx, qy, qz, c)
                i += 18
            }
        }
        val big = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
        val out = Bitmap.createScaledBitmap(big, size, size, true)
        if (out !== big) big.recycle()
        return out
    }

    private fun fill(px: IntArray, depth: FloatArray, n: Int,
                     ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, cx: Float, cy: Float, cz: Float, c: Int) {
        val minX = max(0, kotlin.math.floor(min(ax, min(bx, cx))).toInt()); val maxX = min(n - 1, kotlin.math.ceil(max(ax, max(bx, cx))).toInt())
        val minY = max(0, kotlin.math.floor(min(ay, min(by, cy))).toInt()); val maxY = min(n - 1, kotlin.math.ceil(max(ay, max(by, cy))).toInt())
        if (minX > maxX || minY > maxY) return
        val area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
        if (kotlin.math.abs(area) < 1e-6f) return
        for (y in minY..maxY) {
            val fy = y + 0.5f
            for (x in minX..maxX) {
                val fx = x + 0.5f
                val w0 = ((bx - fx) * (cy - fy) - (by - fy) * (cx - fx)) / area
                val w1 = ((cx - fx) * (ay - fy) - (cy - fy) * (ax - fx)) / area
                val w2 = 1 - w0 - w1
                if (w0 < 0 || w1 < 0 || w2 < 0) continue
                val z = w0 * az + w1 * bz + w2 * cz
                val id = y * n + x
                if (z > depth[id]) { depth[id] = z; px[id] = c }
            }
        }
    }

    /** Writes [b] as PNG to [f]. */
    fun save(b: Bitmap, f: File) {
        val tmp = File(f.path + ".tmp")
        tmp.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }
}

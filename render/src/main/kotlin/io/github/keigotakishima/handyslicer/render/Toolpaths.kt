package io.github.keigotakishima.handyslicer.render

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import io.github.keigotakishima.handyslicer.core.math.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Extrusion kinds as Bambu Studio labels them in the G-code ("; FEATURE: ..."), with preview colors. */
enum class ToolpathFeature(val gcodeName: String, val label: String, val rgb: Int) {
    OUTER_WALL("Outer wall", "外壁", 0xFF7F2A),
    INNER_WALL("Inner wall", "内壁", 0xFFE14D),
    OVERHANG_WALL("Overhang wall", "オーバーハング壁", 0x3D6BFF),
    SPARSE_INFILL("Sparse infill", "インフィル", 0xB5363D),
    SOLID_INFILL("Internal solid infill", "内部ソリッド", 0x9B4CD9),
    TOP_SURFACE("Top surface", "トップ面", 0xF2594B),
    BOTTOM_SURFACE("Bottom surface", "ボトム面", 0x6E8CF2),
    BRIDGE("Bridge", "ブリッジ", 0x4DA6B3),
    GAP_INFILL("Gap infill", "隙間充填", 0xF2F2F2),
    IRONING("Ironing", "アイロン", 0xFF9EA0),
    SUPPORT("Support", "サポート", 0x3DCC66),
    SUPPORT_INTERFACE("Support interface", "サポート接触面", 0x1F8C4A),
    SKIRT_BRIM("Brim", "ブリム / スカート", 0x00B3B3),
    PRIME_TOWER("Prime tower", "プライムタワー", 0xB3A68C),
    OTHER("Custom", "その他", 0x8C8C8C),

    /** Not an extrusion: a marker where the filament is pulled back (negative E). */
    RETRACTION("Retraction", "リトラクション", 0xFF3DD5),

    /** Not an extrusion: the travel at the end of an outer wall into the part (between "; HS_SEAM_TUCK" markers). */
    SEAM_TUCK("Seam tuck", "シームタック移動", 0x00E5FF),

    /** Not an extrusion: any other move without extruding. */
    TRAVEL("Travel", "移動", 0x7F9CFF);

    companion object {
        fun fromGcode(name: String): ToolpathFeature = when (name.trim()) {
            "Outer wall" -> OUTER_WALL
            "Inner wall" -> INNER_WALL
            "Overhang wall" -> OVERHANG_WALL
            "Sparse infill" -> SPARSE_INFILL
            "Internal solid infill", "Floating vertical shell" -> SOLID_INFILL
            "Top surface" -> TOP_SURFACE
            "Bottom surface" -> BOTTOM_SURFACE
            "Bridge" -> BRIDGE
            "Gap infill" -> GAP_INFILL
            "Ironing", "Support ironing" -> IRONING
            "Support", "Support transition" -> SUPPORT
            "Support interface" -> SUPPORT_INTERFACE
            "Brim", "Skirt" -> SKIRT_BRIM
            "Prime tower", "Flush" -> PRIME_TOWER
            else -> OTHER
        }
    }
}

/**
 * Extrusion moves of a G-code file as triangles, grouped by layer.
 *
 * Each segment becomes a bead: a flat top and two rounded-looking sides (line width wide, layer height tall).
 * Vertex layout: position (3 floats), normal (3 bytes, normalized), feature index (1 byte), pad (8 bytes) = 24 bytes.
 */
class Toolpaths(
    val vertices: ByteBuffer,
    /** Vertex index where each layer ends (exclusive). */
    val layerEnds: IntArray,
    /** Print height of each layer (mm). */
    val layerZ: FloatArray,
    val features: Set<ToolpathFeature>,
    /** Vertex index where each drawn G-code move (a line that extrudes or retracts) ends (exclusive). */
    val moveEnds: IntArray = IntArray(0),
    /** Where each move's line starts in [file] (bytes). */
    val moveOffsets: LongArray = LongArray(0),
    /** Nozzle position after each move (x, y, z). */
    val movePositions: FloatArray = FloatArray(0),
    /** Number of moves up to the end of each layer. */
    val layerMoveEnds: IntArray = IntArray(0),
    val file: File? = null,
) {
    val layerCount: Int get() = layerEnds.size

    /** What is printed (every bead), for 全体表示; null when there is nothing. */
    val bounds: io.github.keigotakishima.handyslicer.core.math.Aabb? by lazy {
        val n = vertexCount
        if (n == 0) return@lazy null
        val b = vertices.duplicate().order(vertices.order())
        var x0 = Float.POSITIVE_INFINITY; var y0 = x0; var z0 = x0
        var x1 = Float.NEGATIVE_INFINITY; var y1 = x1; var z1 = x1
        for (i in 0 until n) {
            val o = i * BYTES_PER_VERTEX
            val x = b.getFloat(o); val y = b.getFloat(o + 4); val z = b.getFloat(o + 8)
            if (x < x0) x0 = x; if (x > x1) x1 = x
            if (y < y0) y0 = y; if (y > y1) y1 = y
            if (z < z0) z0 = z; if (z > z1) z1 = z
        }
        io.github.keigotakishima.handyslicer.core.math.Aabb(Vec3(x0, y0, z0), Vec3(x1, y1, z1))
    }
    val vertexCount: Int get() = layerEnds.lastOrNull() ?: 0

    /** First move of [layer] and the move after its last. */
    fun movesOf(layer: Int): IntRange {
        val start = if (layer <= 0) 0 else layerMoveEnds[layer - 1]
        return start until layerMoveEnds[layer]
    }

    /** The G-code line of [move] (null if the file is gone). */
    fun lineOf(move: Int): String? {
        val f = file ?: return null
        if (move !in moveOffsets.indices) return null
        return runCatching {
            java.io.RandomAccessFile(f, "r").use { r ->
                r.seek(moveOffsets[move])
                val buf = ByteArray(200)
                val n = r.read(buf)
                if (n <= 0) null else String(buf, 0, n, Charsets.ISO_8859_1).substringBefore('\n').trimEnd('\r')
            }
        }.getOrNull()
    }

    companion object {
        const val BYTES_PER_VERTEX = 24
        private const val VERTICES_PER_SEGMENT = 18
        private const val RETRACTION_VERTICES = 24

        fun parse(file: File): Toolpaths = Parser().run(file)
    }

    private class Parser {
        var out = ByteBuffer.allocateDirect(1 shl 22).order(ByteOrder.nativeOrder())
        val layerEnds = ArrayList<Int>()
        val layerZ = ArrayList<Float>()
        val features = HashSet<ToolpathFeature>()

        var x = 0f; var y = 0f; var z = 0f; var e = 0f
        var absXyz = true
        var absE = false
        var feature = ToolpathFeature.OTHER
        var width = 0.42f
        var height = 0.2f
        var vertexCount = 0
        var layerHasExtrusion = false
        var retracted = false
        var currentLayerZ = 0f
        var tuck = false

        val moveEnds = IntList()
        val moveOffsets = LongList()
        val movePositions = FloatList()
        val layerMoveEnds = ArrayList<Int>()
        var lineOffset = 0L

        fun run(file: File): Toolpaths {
            // read by hand to know where each line starts (for showing a move's G-code)
            java.io.FileInputStream(file).use { input ->
                val buf = ByteArray(1 shl 16)
                var carry = ByteArray(0)
                var pos = 0L // file offset of buf[0] minus carry.size
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    val data = if (carry.isEmpty()) buf else carry + buf.copyOf(n)
                    val len = if (carry.isEmpty()) n else data.size
                    var start = 0
                    for (i in 0 until len) {
                        if (data[i] == '\n'.code.toByte()) {
                            lineOffset = pos + start
                            line(String(data, start, i - start, Charsets.ISO_8859_1).trimEnd('\r'))
                            start = i + 1
                        }
                    }
                    pos += start
                    carry = data.copyOfRange(start, len)
                }
                if (carry.isNotEmpty()) {
                    lineOffset = pos
                    line(String(carry, Charsets.ISO_8859_1).trimEnd('\r'))
                }
            }
            endLayer()
            // Markers after the last printed layer (end G-code) are dropped.
            out.limit((layerEnds.lastOrNull() ?: 0) * BYTES_PER_VERTEX)
            out.position(0)
            val moves = layerMoveEnds.lastOrNull() ?: 0
            return Toolpaths(
                out, layerEnds.toIntArray(), layerZ.toFloatArray(), features,
                moveEnds.toArray(moves), moveOffsets.toArray(moves), movePositions.toArray(moves * 3),
                layerMoveEnds.toIntArray(), file,
            )
        }

        fun line(raw: String) {
            if (raw.isEmpty()) return
            if (raw[0] == ';') {
                comment(raw)
                return
            }
            val code = raw.substringBefore(';').trim()
            if (code.isEmpty()) return
            val cmd = code.substringBefore(' ')
            when (cmd) {
                "G0", "G1" -> move(code, false, false)
                "G2" -> move(code, true, true)
                "G3" -> move(code, true, false)
                "G90" -> absXyz = true
                "G91" -> absXyz = false
                "M82" -> absE = true
                "M83" -> absE = false
                "G92" -> param(code, 'E')?.let { e = it }
            }
        }

        fun comment(c: String) {
            when {
                c.startsWith("; FEATURE:") -> feature = ToolpathFeature.fromGcode(c.substring(10))
                c.startsWith("; CHANGE_LAYER") -> endLayer()
                c.startsWith("; HS_SEAM_TUCK_END") -> tuck = false
                c.startsWith("; HS_SEAM_TUCK") -> tuck = true
                c.startsWith("; LAYER_HEIGHT:") -> c.substring(15).trim().toFloatOrNull()?.let { height = it }
                c.startsWith("; LINE_WIDTH:") -> c.substring(13).trim().toFloatOrNull()?.let { width = it }
            }
        }

        fun endLayer() {
            if (!layerHasExtrusion) return
            layerEnds += vertexCount
            layerMoveEnds += moveEnds.size
            layerZ += currentLayerZ
            layerHasExtrusion = false
        }

        fun move(code: String, arc: Boolean, clockwise: Boolean) {
            val px = param(code, 'X'); val py = param(code, 'Y'); val pz = param(code, 'Z'); val pe = param(code, 'E')
            val nx = if (px == null) x else if (absXyz) px else x + px
            val ny = if (py == null) y else if (absXyz) py else y + py
            val nz = if (pz == null) z else if (absXyz) pz else z + pz
            val de = when {
                pe == null -> 0f
                absE -> (pe - e).also { e = pe }
                else -> pe
            }
            val before = vertexCount
            // One marker per retraction, even when a wipe spreads it over several moves.
            if (de < 0f && !retracted) {
                retracted = true
                retractionMarker(x, y, z)
            } else if (de > 0f) {
                retracted = false
            }
            if (de > 0f && (nx != x || ny != y)) {
                if (arc) {
                    val i = param(code, 'I') ?: 0f
                    val j = param(code, 'J') ?: 0f
                    arcSegments(x, y, nx, ny, x + i, y + j, clockwise, nz)
                } else {
                    segment(x, y, nx, ny, nz)
                }
            } else if (de <= 0f && (nx != x || ny != y) && (layerHasExtrusion || layerZ.isNotEmpty())) {
                travel(x, y, nx, ny, nz)
            }
            x = nx; y = ny; z = nz
            if (vertexCount != before) {
                moveEnds.add(vertexCount); moveOffsets.add(lineOffset)
                movePositions.add(x); movePositions.add(y); movePositions.add(z)
            }
        }

        fun arcSegments(x0: Float, y0: Float, x1: Float, y1: Float, cx: Float, cy: Float, cw: Boolean, zz: Float) {
            val r = hypot(x0 - cx, y0 - cy)
            val a0 = atan2(y0 - cy, x0 - cx)
            var a1 = atan2(y1 - cy, x1 - cx)
            if (cw) { if (a1 >= a0) a1 -= (2 * Math.PI).toFloat() } else { if (a1 <= a0) a1 += (2 * Math.PI).toFloat() }
            val sweep = a1 - a0
            // pieces fine enough that the chord is within 5 µm of the arc (at most 5 degrees): arcs of big round parts read round
            val step = minOf(Math.toRadians(5.0), 2 * kotlin.math.acos((1 - 0.005 / r.coerceAtLeast(0.01f)).coerceIn(-1.0, 1.0)))
            val n = ceil(abs(sweep) / step).toInt().coerceIn(1, 512)
            var px = x0; var py = y0
            for (k in 1..n) {
                val a = a0 + sweep * k / n
                val qx = if (k == n) x1 else cx + r * cos(a)
                val qy = if (k == n) y1 else cy + r * sin(a)
                segment(px, py, qx, qy, zz)
                px = qx; py = qy
            }
        }

        /** A move without extrusion: a thin ribbon a little above the nozzle height, so it shows over the beads. */
        fun travel(x0: Float, y0: Float, x1: Float, y1: Float, zz: Float) {
            val f = feature; val w = width; val h = height
            feature = if (tuck) ToolpathFeature.SEAM_TUCK else ToolpathFeature.TRAVEL
            width = if (tuck) 0.22f else 0.12f
            height = 0.06f
            segment(x0, y0, x1, y1, zz + 0.12f, extrusion = false)
            feature = f; width = w; height = h
        }

        fun segment(x0: Float, y0: Float, x1: Float, y1: Float, zz: Float, extrusion: Boolean = true) {
            val len = hypot(x1 - x0, y1 - y0)
            if (len < 1e-4f) return
            features += feature
            if (extrusion) {
                layerHasExtrusion = true
                currentLayerZ = zz
            }
            ensure(VERTICES_PER_SEGMENT)
            val dx = (x1 - x0) / len; val dy = (y1 - y0) / len
            // Unit vector across the line.
            val sx = -dy
            val sy = dx
            val hw = width / 2f
            val ti = hw * 0.72f
            val top = zz
            val bottom = zz - height
            val f = feature.ordinal
            // Where this segment goes on from the last one (same line, turning less than 90 degrees), both meet at a
            // mitred joint with the averaged normals: the wall is one continuous, smoothly shaded surface.
            var msx = sx; var msy = sy // offset direction at the start (scaled for the mitre)
            var nsx = sx; var nsy = sy // normal direction at the start
            // otherwise the ends are pushed out a little, so separate lines still meet without notches
            val ext = minOf(hw * 0.8f, len * 0.5f)
            var startExt = ext
            if (chainEnd == vertexCount && chainFeature == feature && chainZ == zz &&
                abs(chainX - x0) < 1e-3f && abs(chainY - y0) < 1e-3f && chainSx * sx + chainSy * sy > 0.05f
            ) {
                val ax = chainSx + sx; val ay = chainSy + sy
                val al = hypot(ax, ay)
                nsx = ax / al; nsy = ay / al
                val k = 1f / maxOf(nsx * sx + nsy * sy, 0.7f)
                msx = nsx * k; msy = nsy * k
                startExt = 0f
                // the previous segment's end moves to the joint and gets the same normals
                val c = chainStart
                setPos(c + 1, x0 + msx * ti, y0 + msy * ti, top)
                setPos(c + 2, x0 - msx * ti, y0 - msy * ti, top)
                setPos(c + 4, x0 - msx * ti, y0 - msy * ti, top)
                for ((block, side) in listOf(6 to 1f, 12 to -1f)) {
                    val v = c + block
                    setPos(v + 1, x0 + side * msx * ti, y0 + side * msy * ti, top)
                    setPos(v + 2, x0 + side * msx * hw, y0 + side * msy * hw, bottom)
                    setPos(v + 4, x0 + side * msx * hw, y0 + side * msy * hw, bottom)
                    setNormal(v + 1, side * nsx * 0.5f, side * nsy * 0.5f, 0.87f)
                    setNormal(v + 2, side * nsx, side * nsy, -0.1f)
                    setNormal(v + 4, side * nsx, side * nsy, -0.1f)
                }
            }
            chainStart = vertexCount; chainEnd = vertexCount + VERTICES_PER_SEGMENT
            chainX = x1; chainY = y1; chainZ = zz; chainFeature = feature; chainSx = sx; chainSy = sy
            val px = x0 - dx * startExt; val py = y0 - dy * startExt
            val ex = x1 + dx * ext; val ey = y1 + dy * ext
            // A bead: flat top a little narrower than the line, and its two sides down to the layer below, with
            // normals bending from up to sideways so it reads rounded (as Bambu Studio). No bottom: it is hidden.
            quad(
                px + msx * ti, py + msy * ti, top, ex + sx * ti, ey + sy * ti, top,
                ex - sx * ti, ey - sy * ti, top, px - msx * ti, py - msy * ti, top,
                0f, 0f, 1f, f,
            )
            for (side in floatArrayOf(1f, -1f)) {
                val nx = sx * side; val ny = sy * side
                val mx = nsx * side; val my = nsy * side
                val ix0 = px + side * msx * ti; val iy0 = py + side * msy * ti
                val ox0 = px + side * msx * hw; val oy0 = py + side * msy * hw
                val ix1 = ex + nx * ti; val iy1 = ey + ny * ti
                val ox1 = ex + nx * hw; val oy1 = ey + ny * hw
                // one sloped side from the top's edge out to the bead's full width at the bottom
                vertex(ix0, iy0, top, mx * 0.5f, my * 0.5f, 0.87f, f); vertex(ix1, iy1, top, nx * 0.5f, ny * 0.5f, 0.87f, f); vertex(ox1, oy1, bottom, nx, ny, -0.1f, f)
                vertex(ix0, iy0, top, mx * 0.5f, my * 0.5f, 0.87f, f); vertex(ox1, oy1, bottom, nx, ny, -0.1f, f); vertex(ox0, oy0, bottom, mx, my, -0.1f, f)
            }
        }

        fun setPos(v: Int, px: Float, py: Float, pz: Float) {
            val o = v * BYTES_PER_VERTEX
            out.putFloat(o, px); out.putFloat(o + 4, py); out.putFloat(o + 8, pz)
        }

        // the last segment drawn, for smooth shading across its joint with the next one
        var chainStart = -1; var chainEnd = -1
        var chainX = 0f; var chainY = 0f; var chainZ = 0f; var chainSx = 0f; var chainSy = 0f
        var chainFeature = ToolpathFeature.OTHER

        fun setNormal(v: Int, nx: Float, ny: Float, nz: Float) {
            val o = v * BYTES_PER_VERTEX + 12
            out.put(o, (nx * 127f).toInt().toByte()); out.put(o + 1, (ny * 127f).toInt().toByte()); out.put(o + 2, (nz * 127f).toInt().toByte())
        }

        /** A small octahedron (8 triangles) centered at the nozzle position. */
        fun retractionMarker(cx: Float, cy: Float, cz: Float) {
            features += ToolpathFeature.RETRACTION
            ensure(RETRACTION_VERTICES)
            val r = 0.35f
            val f = ToolpathFeature.RETRACTION.ordinal
            val n = 0.57735f
            for (sx in floatArrayOf(-1f, 1f)) for (sy in floatArrayOf(-1f, 1f)) for (sz in floatArrayOf(-1f, 1f)) {
                vertex(cx + sx * r, cy, cz, sx * n, sy * n, sz * n, f)
                vertex(cx, cy + sy * r, cz, sx * n, sy * n, sz * n, f)
                vertex(cx, cy, cz + sz * r, sx * n, sy * n, sz * n, f)
            }
        }

        fun quad(
            ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float,
            cx: Float, cy: Float, cz: Float, dx: Float, dy: Float, dz: Float,
            nx: Float, ny: Float, nz: Float, f: Int,
        ) {
            vertex(ax, ay, az, nx, ny, nz, f); vertex(bx, by, bz, nx, ny, nz, f); vertex(cx, cy, cz, nx, ny, nz, f)
            vertex(ax, ay, az, nx, ny, nz, f); vertex(cx, cy, cz, nx, ny, nz, f); vertex(dx, dy, dz, nx, ny, nz, f)
        }

        fun vertex(px: Float, py: Float, pz: Float, nx: Float, ny: Float, nz: Float, f: Int) {
            out.putFloat(px).putFloat(py).putFloat(pz)
            out.put((nx * 127f).toInt().toByte()).put((ny * 127f).toInt().toByte()).put((nz * 127f).toInt().toByte())
            out.put(f.toByte())
            out.putLong(0L) // pad to BYTES_PER_VERTEX (12 + 3 + 1 + 8 = 24)
            vertexCount++
        }

        fun ensure(vertices: Int) {
            if (out.remaining() >= vertices * BYTES_PER_VERTEX) return
            val bigger = ByteBuffer.allocateDirect(out.capacity() * 2).order(ByteOrder.nativeOrder())
            out.flip()
            bigger.put(out)
            out = bigger
        }

        /** Value of the G-code word [letter] (e.g. 'X' in "G1 X10.5"), or null. */
        fun param(code: String, letter: Char): Float? {
            var i = code.indexOf(' ')
            while (i >= 0 && i < code.length) {
                while (i < code.length && code[i] == ' ') i++
                if (i >= code.length) return null
                val end = code.indexOf(' ', i).let { if (it < 0) code.length else it }
                if (code[i] == letter) return code.substring(i + 1, end).toFloatOrNull()
                i = end
            }
            return null
        }
    }
}

private class IntList {
    var a = IntArray(1024); var size = 0
    fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
    fun toArray(n: Int) = a.copyOf(minOf(n, size))
}

private class LongList {
    var a = LongArray(1024); var size = 0
    fun add(v: Long) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
    fun toArray(n: Int) = a.copyOf(minOf(n, size))
}

private class FloatList {
    var a = FloatArray(3072); var size = 0
    fun add(v: Float) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
    fun toArray(n: Int) = a.copyOf(minOf(n, size))
}

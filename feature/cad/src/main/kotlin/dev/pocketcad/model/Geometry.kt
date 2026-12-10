package dev.pocketcad.model

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A flat face a new shape or sketch can be put on: the XY plane ([GROUND]), the top face of a shape (its id),
 * or any flat face of the part ([PLANE_PREFIX]..., a fixed plane). [parts] are its outlines as closed
 * polygons in the X/Y of [plane] (holes too: inside = in an odd number of them); [centre] is a world point.
 */
data class TopFace(
    val id: String,
    val index: Int,
    val z: Double,
    val parts: List<List<DoubleArray>>,
    val centre: DoubleArray,
    val label: String,
    val plane: Plane = Plane.level(z),
    /** A plane of the origin (YZ / ZX): in the 3D view a tap picks it only where no other face is. */
    val weak: Boolean = false,
) {
    /** The same face moved [d] mm along its normal (a fixed plane: the sketch plane オフセット). */
    fun offset(d: Double): TopFace {
        if (d == 0.0) return this
        val n = plane.n
        val pl = Plane(DoubleArray(3) { plane.o[it] + n[it] * d }, plane.u, plane.v)
        return copy(id = pl.encode(), z = roundMm(z + n[2] * d), centre = DoubleArray(3) { centre[it] + n[it] * d },
            // 1.40: a plane of the origin is named where it now is ("ZX 面 (Y -5)": its normal is -Y)
            label = if (index < 0 && Regex("^(XY|YZ|ZX) 面 \\(").containsMatchIn(label)) Plane.axisName(pl) ?: label
                else "$label + ${fmt(d, 1)} mm", plane = pl)
    }

    fun contains(x: Double, y: Double): Boolean = parts.count { inside(it, x, y) } % 2 == 1

    private fun inside(poly: List<DoubleArray>, x: Double, y: Double): Boolean {
        var c = false
        var j = poly.lastIndex
        for (i in poly.indices) {
            val a = poly[i]; val b = poly[j]
            if ((a[1] > y) != (b[1] > y) && x < (b[0] - a[0]) * (y - a[1]) / (b[1] - a[1]) + a[0]) c = !c
            j = i
        }
        return c
    }
}

/** A dimension drawn in the 3D view: the line [a]-[b], extension lines ([ext], in pairs), and its text. */
data class Dim(
    val a: DoubleArray,
    val b: DoubleArray,
    val key: String,
    val text: String,
    val ext: List<DoubleArray> = emptyList(),
)

/** Shapes whose top is a flat face that can carry other shapes. */
private val FACE_TYPES = setOf("box", "cylinder", "tube", "cone", "polygon", "slot", "sketch")

/** Name of value [key] as shown to the user: the height of a cut is its depth. */
fun Feature.label(key: String): String {
    val l = def.param(key)?.label ?: key
    if (type == "pattern" && (key == "ca" || key == "cb")) {
        val names = when (s("axis")) { "x" -> "Y" to "Z"; "y" -> "X" to "Z"; else -> "X" to "Y" }
        return "中心 " + if (key == "ca") names.first else names.second
    }
    if (type == "pattern" && key == "n") return "個数"
    return if (key == "h" && s("op") == "sub") "深さ" else if (key == "h" && type == "sketch") "距離" else l
}

/** Short form of a label for the 3D view ("幅 (X)" → "幅"). */
fun shortLabel(l: String) = l.replace(Regex(" \\(.*\\)"), "")

private fun rot(v: DoubleArray, axis: Int, deg: Double): DoubleArray {
    if (abs(deg) < 1e-12) return v
    val r = Math.toRadians(deg)
    val c = cos(r); val s = sin(r)
    val u = (axis + 1) % 3; val w = (axis + 2) % 3
    val o = v.copyOf()
    o[u] = v[u] * c - v[w] * s
    o[w] = v[u] * s + v[w] * c
    return o
}

/** World point of [local] (relative to the feature's reference point) for a feature at [origin], turned like the core does (X, then Y, then Z). */
fun Feature.toWorld(origin: DoubleArray, local: DoubleArray): DoubleArray {
    val a = worldAngles()
    var v = rot(local, 0, a[0])
    v = rot(v, 1, a[1])
    v = rot(v, 2, a[2])
    return doubleArrayOf(origin[0] + v[0], origin[1] + v[1], origin[2] + v[2])
}

/** The feature's turn as the core gets it: on a fixed plane its own turn followed by the plane's. */
fun Feature.worldAngles(): DoubleArray {
    val own = doubleArrayOf(n("rx"), n("ry"), n("rz"))
    return plane?.worldAngles(own) ?: own
}

private fun flat(deg: Double) = abs(((deg % 360) + 360) % 360) < 1e-6

private fun circle(r: Double, n: Int = 32) = (0 until n).map {
    val a = 2 * Math.PI * it / n
    doubleArrayOf(r * cos(a), r * sin(a))
}

/** Outline of a shape's top face in its own X/Y (null if it has none). */
fun Feature.topOutline(): List<DoubleArray>? = when (type) {
    "sketch" -> sketchParts().firstOrNull()
    "box" -> { val w = n("w") / 2; val d = n("d") / 2
        listOf(doubleArrayOf(-w, -d), doubleArrayOf(w, -d), doubleArrayOf(w, d), doubleArrayOf(-w, d)) }
    "cylinder" -> circle(n("dia") / 2)
    "tube" -> circle(n("od") / 2)
    "cone" -> if (n("d2") > 0.01) circle(n("d2") / 2) else null
    "polygon" -> { val k = n("sides").toInt().coerceAtLeast(3); val r = n("dia") / 2
        (0 until k).map { val a = 2 * Math.PI * it / k + Math.PI / 2; doubleArrayOf(r * cos(a), r * sin(a)) } }
    "slot" -> { val r = n("w") / 2; val s = max(0.0, n("l") / 2 - r)
        (0..12).map { val a = -Math.PI / 2 + Math.PI * it / 12; doubleArrayOf(s + r * cos(a), r * sin(a)) } +
            (0..12).map { val a = Math.PI / 2 + Math.PI * it / 12; doubleArrayOf(-s + r * cos(a), r * sin(a)) } }
    else -> null
}

/** Offsets of the pattern copies (the core repeats along world X and Y). */
private fun Feature.patternOffsets(): List<DoubleArray> {
    val na = Math.round(n("na")).toInt().coerceIn(1, 50)
    val nb = Math.round(n("nb")).toInt().coerceIn(1, 50)
    return (0 until na).flatMap { i -> (0 until nb).map { j -> doubleArrayOf(n("pa") * i, n("pb") * j) } }
}

/**
 * Faces a new shape can be put on, in tree order: the XY plane (not for cuts, which would cut nothing) and
 * the flat top face of every shown, added shape. [bbox] (of the part so far) sizes the XY plane.
 */
fun Project.topFaces(bbox: DoubleArray?, forCut: Boolean = false, typeName: (Feature) -> String = { it.def.label }): List<TopFace> {
    val q = placed()
    val out = ArrayList<TopFace>()
    if (!forCut) {
        val b = bbox ?: doubleArrayOf(-20.0, -20.0, 0.0, 20.0, 20.0, 0.0)
        val m = max(10.0, max(b[3] - b[0], b[4] - b[1]) * 0.35)
        val x0 = minOf(b[0], 0.0) - m; val x1 = maxOf(b[3], 0.0) + m
        val y0 = minOf(b[1], 0.0) - m; val y1 = maxOf(b[4], 0.0) + m
        out += TopFace(GROUND, -1, 0.0,
            listOf(listOf(doubleArrayOf(x0, y0), doubleArrayOf(x1, y0), doubleArrayOf(x1, y1), doubleArrayOf(x0, y1))),
            doubleArrayOf(0.0, 0.0, 0.0), "XY 面 (Z 0)")
    }
    for (j in q.features.indices) {
        val g = q.features[j]
        if (!g.enabled || g.type !in FACE_TYPES || g.s("op") != "add") continue
        if (!flat(g.n("rx")) || !flat(g.n("ry"))) continue
        val outlines = if (g.type == "sketch") g.sketchParts() else listOfNotNull(g.topOutline())
        if (outlines.isEmpty()) continue
        val p = q.absPosition(j) ?: continue
        val top = g.n("h")
        val parts = g.patternOffsets().flatMap { off ->
            outlines.map { outline ->
                outline.map { (x, y) ->
                    val w = g.toWorld(p, doubleArrayOf(x, y, top))
                    doubleArrayOf(w[0] + off[0], w[1] + off[1])
                }
            }
        }
        out += TopFace(g.id, j, roundMm(p[2] + top), parts, doubleArrayOf(p[0], p[1], roundMm(p[2] + top)),
            "#${j + 1} ${typeName(g)} の上面")
    }
    return out
}

/**
 * The flat faces of the part from the core (see NativeCad.faces): each on its own fixed plane, with its
 * outlines in that plane's X/Y. Labels are made by [faceCandidates].
 */
fun parsePartFaces(v: FloatArray): List<TopFace> {
    val out = ArrayList<TopFace>()
    var k = 0
    fun next() = v[k++].toDouble()
    try {
        while (k + 7 <= v.size) {
            val n = doubleArrayOf(next(), next(), next())
            val c = doubleArrayOf(next(), next(), next())
            val loops = next().toInt()
            val plane = Plane.facing(c, n)
            val parts = (0 until loops).map {
                val m = next().toInt()
                (0 until m).map { val q = plane.toLocal(doubleArrayOf(next(), next(), next())); doubleArrayOf(q[0], q[1]) }
            }
            out += TopFace(plane.encode(), -1, 0.0, parts, c, "", plane)
        }
    } catch (_: IndexOutOfBoundsException) {
    }
    return out
}

/**
 * Faces offered for a sketch or a 穴 / 直方体 / 円柱: the XY plane and the top faces of the shapes (these
 * follow their shape when it changes), then every other flat face of the part, in any direction (fixed planes).
 */
fun Project.faceCandidates(bbox: DoubleArray?, part: List<TopFace>, typeName: (Feature) -> String = { it.def.label }): List<TopFace> {
    val tops = topFaces(bbox, false, typeName)
    val out = ArrayList<TopFace>()
    out += tops.take(1)
    // the YZ and ZX planes of the origin, after the XY plane
    if (tops.firstOrNull()?.id == GROUND) {
        val b = bbox ?: doubleArrayOf(-20.0, -20.0, 0.0, 20.0, 20.0, 20.0)
        val m = max(10.0, max(b[3] - b[0], max(b[4] - b[1], b[5] - b[2])) * 0.35)
        for (ax in 0..1) {
            val nrm = if (ax == 0) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, -1.0, 0.0)
            val pl = Plane.facing(doubleArrayOf(0.0, 0.0, 0.0), nrm)
            // corners of the box (and the origin) in the plane's X/Y, with a margin
            val pts = listOf(doubleArrayOf(b[0], b[1], b[2]), doubleArrayOf(b[3], b[4], b[5]), doubleArrayOf(0.0, 0.0, 0.0)).map { pl.toLocal(it) }
            val x0 = pts.minOf { it[0] } - m; val x1 = pts.maxOf { it[0] } + m
            val y0 = pts.minOf { it[1] } - m; val y1 = pts.maxOf { it[1] } + m
            out += TopFace(pl.encode(), -1, 0.0,
                listOf(listOf(doubleArrayOf(x0, y0), doubleArrayOf(x1, y0), doubleArrayOf(x1, y1), doubleArrayOf(x0, y1))),
                doubleArrayOf(0.0, 0.0, 0.0), if (ax == 0) "YZ 面 (X 0)" else "ZX 面 (Y 0)", pl, weak = true)
        }
    }
    out += tops.drop(1)
    val names = HashMap<String, Int>()
    for (f in part) {
        val pl = f.plane
        // a level face already offered as a top face (or the XY plane) is not offered twice
        if (pl.isLevel && tops.any { t -> abs(t.z - pl.o[2]) < 1e-3 && t.contains(f.centre[0], f.centre[1]) }) continue
        if (out.any { it.id == f.id && it.contains(pl.toLocal(f.centre)[0], pl.toLocal(f.centre)[1]) }) continue
        val n = pl.n
        val ax = (0..2).firstOrNull { abs(n[it]) > 0.999 }
        val base = Plane.directionName(n) + "の面" + (ax?.let { " (${"XYZ"[it]} ${fmt(roundMm(f.centre[it]), 1)})" } ?: "")
        val k = (names[base] ?: 0) + 1
        names[base] = k
        out += f.copy(label = if (k == 1) base else "$base #$k")
    }
    return out
}

/** Distance along [d] from [o] to the nearest triangle of [tris] (px py pz nx ny nz per vertex), or null. */
fun rayDepth(tris: FloatArray, o: DoubleArray, d: DoubleArray): Double? {
    var best = Double.MAX_VALUE
    var k = 0
    while (k + 17 < tris.size) {
        val ax = tris[k].toDouble(); val ay = tris[k + 1].toDouble(); val az = tris[k + 2].toDouble()
        val e1x = tris[k + 6] - ax; val e1y = tris[k + 7] - ay; val e1z = tris[k + 8] - az
        val e2x = tris[k + 12] - ax; val e2y = tris[k + 13] - ay; val e2z = tris[k + 14] - az
        k += 18
        val px = d[1] * e2z - d[2] * e2y; val py = d[2] * e2x - d[0] * e2z; val pz = d[0] * e2y - d[1] * e2x
        val det = e1x * px + e1y * py + e1z * pz
        if (abs(det) < 1e-12) continue
        val inv = 1.0 / det
        val sx = o[0] - ax; val sy = o[1] - ay; val sz = o[2] - az
        val u = (sx * px + sy * py + sz * pz) * inv
        if (u < 0 || u > 1) continue
        val qx = sy * e1z - sz * e1y; val qy = sz * e1x - sx * e1z; val qz = sx * e1y - sy * e1x
        val v = (d[0] * qx + d[1] * qy + d[2] * qz) * inv
        if (v < 0 || u + v > 1) continue
        val t = (e2x * qx + e2y * qy + e2z * qz) * inv
        if (t > 1e-6 && t < best) best = t
    }
    return if (best == Double.MAX_VALUE) null else best
}

// ---------------------------------------------------------------- dimensions

private fun add(a: DoubleArray, b: DoubleArray, k: Double = 1.0) = doubleArrayOf(a[0] + b[0] * k, a[1] + b[1] * k, a[2] + b[2] * k)
private fun dist(a: DoubleArray, b: DoubleArray) = sqrt((0..2).sumOf { (a[it] - b[it]) * (a[it] - b[it]) })

/**
 * Point feature i's position is measured from (the origin or the centre of its reference), for the
 * highlight in the 3D view.
 */
fun Project.refPoint(i: Int): DoubleArray = placed().refOrigin(i)

/**
 * Dimensions from the reference point to feature i, one per position value that can be changed ("X 12.3"),
 * drawn on the plane the feature moves on. [level] puts them at that height along the axis that is not
 * moved (e.g. a hole's face); otherwise the feature's own. A thin leader joins the reference point when it
 * lies off that plane.
 */
fun Project.positionDims(i: Int, level: Double? = null): List<Dim> {
    val q = placed()
    val f = q.features.getOrNull(i) ?: return emptyList()
    val p = q.absPosition(i) ?: return emptyList()
    val r = q.refOrigin(i)
    val axes = f.movableAxes().entries.sortedBy { it.value }
    if (axes.isEmpty()) return emptyList()
    f.plane?.let { pl ->
        // on a fixed plane: from its origin along its X, then its Y
        val o = pl.toWorld(0.0, 0.0, f.n("z"))
        val mid = pl.toWorld(f.n("x"), 0.0, f.n("z"))
        return listOfNotNull(
            Dim(o, mid, "x", "X ${fmt(f.n("x"))}").takeIf { dist(o, mid) > 1e-6 },
            Dim(mid, p, "y", "Y ${fmt(f.n("y"))}").takeIf { dist(mid, p) > 1e-6 },
        )
    }
    val moved = axes.map { it.value }.toSet()
    val end = p.copyOf()
    val start = r.copyOf()
    for (a in 0..2) if (a !in moved) {
        level?.let { end[a] = it }
        start[a] = end[a]
    }
    val out = ArrayList<Dim>()
    if (dist(start, r) > 1e-6) out += Dim(r, start, "", "")
    var cur = start
    for ((k, ax) in axes) {
        val next = cur.copyOf().also { it[ax] = end[ax] }
        if (dist(cur, next) > 1e-6) out += Dim(cur, next, k, "${"XYZ"[ax]} ${fmt(f.n(k))}")
        cur = next
    }
    return out
}

/**
 * Dimensions of feature i's sizes (width, depth, height, diameter, pattern pitch ...) along the edges they
 * measure, a little outside the shape with extension lines.
 */
fun Project.sizeDims(i: Int, level: Double? = null): List<Dim> {
    val q = placed()
    val f = q.features.getOrNull(i) ?: return emptyList()
    val p = q.absPosition(i) ?: return emptyList()
    if (!f.hasPlacement) return holeDims(f, p, level)
    val big = listOf("w", "d", "h", "dia", "od", "d1", "d2", "l", "dmaj").maxOf { if (f.def.param(it) != null) f.n(it) else 0.0 }
    val g = max(1.5, big * 0.12)
    val out = ArrayList<Dim>()
    fun w(x: Double, y: Double, z: Double) = f.toWorld(p, doubleArrayOf(x, y, z))
    fun text(k: String) = "${shortLabel(f.label(k))} ${fmt(f.n(k))}"
    /** edge e1-e2 (local), drawn moved by g along local direction (ox, oy, oz). */
    fun edge(k: String, e1: DoubleArray, e2: DoubleArray, ox: Double, oy: Double, oz: Double) {
        val l = sqrt(ox * ox + oy * oy + oz * oz)
        val o = if (l < 1e-9) doubleArrayOf(0.0, 0.0, 0.0) else doubleArrayOf(ox / l * g, oy / l * g, oz / l * g)
        val a = w(e1[0] + o[0], e1[1] + o[1], e1[2] + o[2])
        val b = w(e2[0] + o[0], e2[1] + o[1], e2[2] + o[2])
        val ext = if (l < 1e-9) emptyList() else listOf(
            w(e1[0], e1[1], e1[2]), w(e1[0] + o[0] * 1.2, e1[1] + o[1] * 1.2, e1[2] + o[2] * 1.2),
            w(e2[0], e2[1], e2[2]), w(e2[0] + o[0] * 1.2, e2[1] + o[1] * 1.2, e2[2] + o[2] * 1.2))
        out += Dim(a, b, k, text(k), ext)
    }
    fun v(x: Double, y: Double, z: Double) = doubleArrayOf(x, y, z)
    val h = f.n("h")
    when (f.type) {
        "box" -> {
            val x = f.n("w") / 2; val y = f.n("d") / 2
            edge("w", v(-x, -y, h), v(x, -y, h), 0.0, -1.0, 0.0)
            edge("d", v(x, -y, h), v(x, y, h), 1.0, 0.0, 0.0)
            edge("h", v(x, -y, 0.0), v(x, -y, h), 1.0, -1.0, 0.0)
        }
        "cylinder", "tube", "polygon" -> {
            val r = (if (f.type == "tube") f.n("od") else f.n("dia")) / 2
            if (f.type == "polygon") edge("dia", v(0.0, -r, h), v(0.0, r, h), 0.0, 0.0, 0.0)
            else edge(if (f.type == "tube") "od" else "dia", v(-r, 0.0, h), v(r, 0.0, h), 0.0, 0.0, 0.0)
            if (f.type == "tube") { val ri = f.n("id") / 2; if (ri > 0) edge("id", v(-ri, 0.0, h), v(ri, 0.0, h), 0.0, 0.0, 1.0) }
            edge("h", v(r, 0.0, 0.0), v(r, 0.0, h), 1.0, 0.0, 0.0)
        }
        "cone" -> {
            val r1 = f.n("d1") / 2; val r2 = f.n("d2") / 2
            edge("d1", v(-r1, 0.0, 0.0), v(r1, 0.0, 0.0), 0.0, 0.0, 0.0)
            if (r2 > 0) edge("d2", v(-r2, 0.0, h), v(r2, 0.0, h), 0.0, 0.0, 0.0)
            val r = max(r1, r2)
            edge("h", v(r, 0.0, 0.0), v(r, 0.0, h), 1.0, 0.0, 0.0)
        }
        "slot" -> {
            val l = f.n("l") / 2; val ww = f.n("w") / 2
            edge("l", v(-l, 0.0, h), v(l, 0.0, h), 0.0, 0.0, 0.0)
            edge("w", v(0.0, -ww, h), v(0.0, ww, h), 0.0, 0.0, 0.0)
            edge("h", v(l, 0.0, 0.0), v(l, 0.0, h), 1.0, 0.0, 0.0)
        }
        "sketch" -> {
            val pts = f.sketchParts().flatten()
            if (pts.size >= 3) {
                val x0 = pts.minOf { it[0] }; val x1 = pts.maxOf { it[0] }
                val y0 = pts.minOf { it[1] }; val y1 = pts.maxOf { it[1] }
                // overall size of the outline (not a value of its own), then the height at a corner
                out += Dim(w(x0, y0 - g, h), w(x1, y0 - g, h), "@w", "幅 ${fmt(x1 - x0)}")
                out += Dim(w(x1 + g, y0, h), w(x1 + g, y1, h), "@d", "奥行 ${fmt(y1 - y0)}")
                val c = pts.maxByOrNull { it[0] - it[1] }!!
                edge("h", v(c[0], c[1], 0.0), v(c[0], c[1], h), 1.0, -1.0, 0.0)
            }
        }
        "sphere" -> { val r = f.n("dia") / 2; edge("dia", v(-r, 0.0, 0.0), v(r, 0.0, 0.0), 0.0, 0.0, 0.0) }
        "torus" -> {
            val r = f.n("dmaj") / 2; val m = f.n("dmin") / 2
            edge("dmaj", v(-r, 0.0, 0.0), v(r, 0.0, 0.0), 0.0, 0.0, 0.0)
            edge("dmin", v(r - m, 0.0, 0.0), v(r + m, 0.0, 0.0), 0.0, 0.0, 1.0)
        }
    }
    // pattern pitch, along world X / Y from the first copy
    val top = doubleArrayOf(p[0], p[1], p[2] + (f.topOffset() ?: 0.0))
    if (f.n("na") > 1.5) out += Dim(top, add(top, doubleArrayOf(f.n("pa"), 0.0, 0.0)), "pa", "間隔 ${fmt(f.n("pa"))}")
    if (f.n("nb") > 1.5) out += Dim(top, add(top, doubleArrayOf(0.0, f.n("pb"), 0.0)), "pb", "間隔 ${fmt(f.n("pb"))}")
    return out
}

/** Diameter of a hole (older parts), across its circle on the plane it moves on. */
private fun holeDims(f: Feature, p: DoubleArray, level: Double?): List<Dim> {
    if (f.type != "hole") return emptyList()
    val (a, b) = holeAxes(f.s("axis"))
    level?.let { p[3 - a - b] = it }
    val r = f.n("dia") / 2
    val p1 = p.copyOf().also { it[a] -= r }
    val p2 = p.copyOf().also { it[a] += r }
    return listOf(Dim(p1, p2, "dia", "${shortLabel(f.label("dia"))} ${fmt(f.n("dia"))}"))
}

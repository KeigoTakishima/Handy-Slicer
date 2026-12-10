package dev.pocketcad.model

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/*
 * References to the part that follow it when it changes (1.18). A point, line or face of the part is not kept by
 * where it is, but as "edge k / face k of feature F's own shape" (the shape the feature adds or cuts, before the
 * booleans; the core numbers its edges and faces the same way every time). Each time the part is rebuilt the
 * references are looked up again, so a sketch dimensioned from a corner of a box moves with that corner when
 * the box gets wider, and a sketch on a side face moves with the face.
 *
 * Keys: "<feature id>:e:<k>:a" / ":b" (the ends of edge k), "<feature id>:e:<k>:c" (centre of circle edge k),
 * "<feature id>:f:<k>" (flat face k).
 */

/** A flat face of a feature's own shape: outward normal [n], centre [c], outer loop (world). */
class ToolFace(val n: DoubleArray, val c: DoubleArray, val outer: List<DoubleArray>)

/** A feature's own shape as the core lists it: its edges (points along each, world) and flat faces. */
class ToolGeom(val edges: List<List<DoubleArray>>, val faces: List<ToolFace>)

/** The part made by the features before some feature: its edges and flat faces, and each of those features' own shape. */
class PartGeom(val edges: List<List<DoubleArray>>, val tools: List<ToolGeom?>, val faces: List<TopFace> = emptyList())

/** A point the sketch can refer to: [key] (see above) and where it is in the sketch. */
class RefPt(val key: String, val xy: DoubleArray)

/** A straight edge the sketch can refer to: the keys of its ends and where they are in the sketch. */
class RefLn(val keyA: String, val keyB: String, val a: DoubleArray, val b: DoubleArray)

/** The face a feature is put on, as a reference: "<feature id>:f:<k>:<offset>" (see [Project.resolveRefs]). */
const val FREF_KEY = "fref"
/** Faces a 中空化 leaves open: "<feature id>:<k>;..." (flat face k of that feature's own shape). */
const val SFACES_KEY = "sfaces"

fun parseToolFaces(v: FloatArray): List<ToolFace> {
    val out = ArrayList<ToolFace>()
    var k = 0
    fun next() = v[k++].toDouble()
    try {
        while (k + 7 <= v.size) {
            val n = doubleArrayOf(next(), next(), next())
            val c = doubleArrayOf(next(), next(), next())
            val loops = next().toInt()
            var outer: List<DoubleArray> = emptyList()
            for (l in 0 until loops) {
                val m = next().toInt()
                val pts = (0 until m).map { doubleArrayOf(next(), next(), next()) }
                if (l == 0) outer = pts
            }
            out += ToolFace(n, c, outer)
        }
    } catch (_: IndexOutOfBoundsException) {
    }
    return out
}

private fun d3(a: DoubleArray, b: DoubleArray) = sqrt((0..2).sumOf { (a[it] - b[it]) * (a[it] - b[it]) })
private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
private fun sub(a: DoubleArray, b: DoubleArray) = DoubleArray(3) { a[it] - b[it] }
private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

/** Distance from [p] to the polyline [l]. */
fun distToPolyline(l: List<DoubleArray>, p: DoubleArray): Double {
    var best = Double.MAX_VALUE
    for (k in 0 until l.size - 1) {
        val a = l[k]; val d = sub(l[k + 1], a)
        val l2 = dot(d, d)
        val t = if (l2 < 1e-18) 0.0 else (dot(sub(p, a), d) / l2).coerceIn(0.0, 1.0)
        best = minOf(best, d3(DoubleArray(3) { a[it] + d[it] * t }, p))
    }
    return best
}

/** Circle through the points of a curved edge: centre, normal, radius; null if they are not on one circle. */
fun circleOf(pts: List<DoubleArray>): Triple<DoubleArray, DoubleArray, Double>? {
    if (pts.size < 3) return null
    val a = pts[0]; val b = pts[pts.size / 3]; val c = pts[2 * pts.size / 3]
    val ab = sub(b, a); val ac = sub(c, a)
    val n = cross(ab, ac)
    val nn = dot(n, n)
    if (nn < 1e-12) return null
    // circumcentre of a, b, c
    val t1 = cross(n, ab); val t2 = cross(ac, n)
    val o = DoubleArray(3) { a[it] + (dot(ac, ac) * t1[it] + dot(ab, ab) * t2[it]) / (2 * nn) }
    val r = d3(o, a)
    val un = n.map { it / sqrt(nn) }.toDoubleArray()
    val ok = pts.all { abs(d3(it, o) - r) < maxOf(1e-3, r * 1e-3) && abs(dot(sub(it, o), un)) < 1e-3 }
    return if (ok && r > 1e-4) Triple(o, un, r) else null
}

/** World position of point reference [key] in [g] (the part before the feature that uses it), or null if it is gone. */
fun Project.refPoint(key: String, g: PartGeom): DoubleArray? {
    val parts = key.split(':')
    if (parts.size != 4 || parts[1] != "e") return null
    val i = indexOfId(parts[0])
    val edge = g.tools.getOrNull(i)?.edges?.getOrNull(parts[2].toIntOrNull() ?: return null) ?: return null
    return when (parts[3]) {
        "a" -> edge.first()
        "b" -> edge.last()
        "c" -> circleOf(edge)?.first
        else -> null
    }
}

/** Face reference [key] ("<id>:f:<k>", anything after ignored) in [g], or null if it is gone. */
fun Project.refFace(key: String, g: PartGeom): ToolFace? {
    val parts = key.split(':')
    if (parts.size < 3 || parts[1] != "f") return null
    val i = indexOfId(parts[0])
    return g.tools.getOrNull(i)?.faces?.getOrNull(parts[2].toIntOrNull() ?: return null)
}

/** True if [p] (world) lies on tool face [f]: in its plane and inside its outer loop. */
fun ToolFace.holds(p: DoubleArray, tol: Double = 1e-4): Boolean {
    if (abs(dot(sub(p, c), n)) > tol || outer.size < 3) return false
    val pl = Plane.facing(c, n)
    val poly = outer.map { pl.toLocal(it).let { q -> doubleArrayOf(q[0], q[1]) } }
    val q = pl.toLocal(p)
    return insidePoly(poly, q[0], q[1]) || poly.indices.any { k ->
        val a = poly[k]; val b = poly[(k + 1) % poly.size]
        distToPolyline(listOf(doubleArrayOf(a[0], a[1], 0.0), doubleArrayOf(b[0], b[1], 0.0)), doubleArrayOf(q[0], q[1], 0.0)) < tol
    }
}

/**
 * The face of some feature's own shape (before [upTo], the newest first) that a flat face of the part with
 * normal [n] through [p] lies in, as "<feature id>:<k>"; null if none.
 */
fun Project.faceRefAt(p: DoubleArray, n: DoubleArray, g: PartGeom, upTo: Int): String? {
    for (i in (minOf(upTo, g.tools.size) - 1) downTo 0) {
        val t = g.tools[i] ?: continue
        t.faces.forEachIndexed { k, f -> if (dot(f.n, n) > 0.9999 && f.holds(p)) return "${features[i].id}:$k" }
    }
    return null
}

/**
 * What a sketch on [pl] can refer to on the part [g] made by the features before [upTo]: the corners and circle
 * centres, and the straight edges, of the features' own shapes that the part still shows (seen straight onto
 * the plane, each place once; the newest feature first).
 */
fun Project.sketchRefs(g: PartGeom, pl: Plane, upTo: Int): Pair<List<RefPt>, List<RefLn>> {
    val pts = ArrayList<RefPt>()
    val lines = ArrayList<RefLn>()
    fun loc(p: DoubleArray) = pl.toLocal(p).let { doubleArrayOf(roundMm(it[0]), roundMm(it[1])) }
    fun near(a: DoubleArray, b: DoubleArray) = hypot(a[0] - b[0], a[1] - b[1]) < 1e-3
    val ends = g.edges.flatMap { listOf(it.first(), it.last()) }
    fun shown(p: DoubleArray) = ends.any { d3(it, p) < 1e-3 }
    fun onPart(p: DoubleArray) = g.edges.any { distToPolyline(it, p) < 1e-3 }
    for (i in (minOf(upTo, g.tools.size) - 1) downTo 0) {
        val t = g.tools[i] ?: continue
        val id = features[i].id
        t.edges.forEachIndexed { k, e ->
            if (e.size == 2) {
                val a = e[0]; val b = e[1]
                for ((p, s) in listOf(a to "a", b to "b")) {
                    if (!shown(p)) continue
                    val xy = loc(p)
                    if (pts.none { near(it.xy, xy) }) pts += RefPt("$id:e:$k:$s", xy)
                }
                val mid = DoubleArray(3) { (a[it] + b[it]) / 2 }
                val la = loc(a); val lb = loc(b)
                if (!near(la, lb) && onPart(mid) &&
                    lines.none { (near(it.a, la) && near(it.b, lb)) || (near(it.a, lb) && near(it.b, la)) }) {
                    lines += RefLn("$id:e:$k:a", "$id:e:$k:b", la, lb)
                }
            } else {
                // a circle (or arc) the part still shows: its centre, when seen as a circle
                val (o, cn, r) = circleOf(e) ?: return@forEachIndexed
                if (abs(dot(cn, pl.n)) < 0.9999) return@forEachIndexed
                val seen = g.edges.any { fe -> fe.size > 2 && fe.all { q -> abs(d3(q, o) - r) < maxOf(1e-3, r * 1e-3) && abs(dot(sub(q, o), cn)) < 1e-3 } }
                if (!seen) return@forEachIndexed
                val xy = loc(o)
                if (pts.none { near(it.xy, xy) }) pts += RefPt("$id:e:$k:c", xy)
            }
        }
    }
    return pts to lines
}

/** The sketch with its reference points moved to where [resolve] (key → world point) finds them now, on [pl]. */
fun Sketch.withRefs(pl: Plane, resolve: (String) -> DoubleArray?): Sketch {
    val moves = HashMap<Int, DoubleArray>()
    for (p in pts) {
        if (!p.fix || p.src.isEmpty()) continue
        val w = resolve(p.src) ?: continue // gone: it stays where it was
        val q = pl.toLocal(w)
        // (stored rounded to 1e-6: smaller differences are no move, so looking up again settles)
        if (abs(q[0] - p.x) > 1e-5 || abs(q[1] - p.y) > 1e-5) moves[p.id] = doubleArrayOf(q[0], q[1])
    }
    if (moves.isEmpty()) return this
    var s = this
    for ((id, q) in moves) s = s.movePoint(id, q[0], q[1])
    // the rest follows its dimensions and constraints; if it cannot, the references still move
    return s.solve() ?: s
}

/**
 * Looks every reference up again on the part as it is now ([geomOf]: the part before feature j), in order: the
 * face a feature is on (its plane moves along its normal with the face), then the points of the sketches. Returns
 * the same project when nothing moved.
 */
fun Project.resolveRefs(geomOf: (Project, Int) -> PartGeom?): Project {
    var q = this
    for (j in features.indices) {
        val f = q.features[j]
        val fref = f.str[FREF_KEY]
        val sk = if (f.type == "sk") f.sketch() else null
        val needs = (fref != null && f.plane != null) || (sk != null && sk.pts.any { it.fix && it.src.isNotEmpty() })
        if (!needs) continue
        val g = geomOf(q, j) ?: continue
        var nf = f
        if (fref != null) {
            val pl = f.plane
            val face = q.refFace(fref, g)
            val off = fref.split(':').getOrNull(3)?.toDoubleOrNull() ?: 0.0
            if (pl != null && face != null && dot(face.n, pl.n) > 0.9999) {
                val delta = dot(sub(face.c, pl.o), pl.n) + off
                if (abs(delta) > 1e-5) {
                    val moved = Plane(DoubleArray(3) { pl.o[it] + pl.n[it] * delta }, pl.u, pl.v)
                    nf = nf.copy(str = nf.str + (FACE_KEY to moved.encode()))
                }
            }
        }
        if (sk != null) {
            val pl = q.copy(features = q.features.toMutableList().also { it[j] = nf }).facePlane(j) ?: Plane.level(0.0)
            val out = sk.withRefs(pl) { key -> q.refPoint(key, g) }
            if (out !== sk) nf = nf.copy(str = nf.str + (SK_KEY to out.encode()))
        }
        if (nf != f) q = q.copy(features = q.features.toMutableList().also { it[j] = nf })
    }
    return if (q.features == features) this else q
}

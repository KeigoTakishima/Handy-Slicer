package dev.pocketcad.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * A 2D sketch on a face, made like the sketches of desktop CAD (Fusion): points shared by the curves that
 * meet there, lines, circles and arcs, and constraints (horizontal, vertical, and dimensions) kept by a small
 * solver. The closed regions it forms are the profiles that are extruded.
 */

enum class SkKind { LINE, CIRCLE, ARC }

/**
 * A point; [fix]: a reference that the sketch does not move (the origin, or a point of the part projected onto
 * the sketch); [src]: which point of the part it is (see Refs.kt), looked up again when the part changes.
 */
data class SkPt(val id: Int, val x: Double, val y: Double, val fix: Boolean = false, val src: String = "")

/**
 * A curve. LINE: from point [a] to point [b]. CIRCLE: centre point [c], radius [r]. ARC: centre [c], from
 * [a] to [b] counter-clockwise (its radius is |a - c|).
 */
data class SkEnt(val id: Int, val kind: SkKind, val a: Int = -1, val b: Int = -1, val c: Int = -1, val r: Double = 0.0,
    /** A reference line (an edge of the part projected onto the sketch, on fixed points): no profile, only for dimensions and constraints. */
    val ref: Boolean = false,
    /**
     * 1.45: a line of the outline of a 文字 (text): no dimension written on it, its points not shown.
     * 1.46: which 文字 (1, 2 ...): one text is picked, moved, resized and deleted as a whole; 0: not a text.
     */
    val tg: Int = 0) {
    val txt: Boolean get() = tg > 0
}

/**
 * Kinds of constraint: HORIZ / VERT (line [e], or points [p] and [q] level / one above the other); LENGTH (line), DIAMETER (circle or arc), RADIUS (arc);
 * DX / DY (signed X / Y distance from point [p] to point [q]); DIST (distance [p]-[q]); FIXX / FIXY (position of [p]);
 * PARALLEL / PERP (lines [e] and [e2]); EQUAL (two lines, or two circles / arcs); TANGENT (line [e] touches
 * circle / arc [e2]); ON (point [p] on curve [e]); ANGLE (degrees from line [e] to line [e2], signed);
 * PLDIST (signed distance of point [p] from line [e]); CONCYC (point [q] as far from [p] as point [e2]: the
 * corners of a polygon on its circle).
 */
enum class SkCon { HORIZ, VERT, LENGTH, DIAMETER, RADIUS, DX, DY, DIST, FIXX, FIXY, PARALLEL, PERP, EQUAL, TANGENT, ON, ANGLE, PLDIST, CONCYC,
    /** Point [p] is the midpoint of line [e]. */
    MIDPT }

data class SkConstraint(
    val id: Int, val kind: SkCon, val e: Int = -1, val p: Int = -1, val q: Int = -1, val v: Double = 0.0, val e2: Int = -1,
    /** 従動寸法: only shows what the sketch measures (it does not hold anything); otherwise a 駆動寸法. */
    val ref: Boolean = false,
) {
    /** A value the user set (shown as a number), as opposed to a geometric condition. */
    val isDimension: Boolean get() = kind in DIMENSIONS
    /** Curves it refers to. */
    val curves: List<Int> get() = listOf(e, if (kind == SkCon.CONCYC) -1 else e2).filter { it >= 0 }
    /** Points it refers to. */
    val points: List<Int> get() = listOf(p, q, if (kind == SkCon.CONCYC) e2 else -1).filter { it >= 0 }

    companion object {
        val DIMENSIONS = setOf(SkCon.LENGTH, SkCon.DIAMETER, SkCon.RADIUS, SkCon.DX, SkCon.DY, SkCon.DIST, SkCon.FIXX,
            SkCon.FIXY, SkCon.ANGLE, SkCon.PLDIST)
    }
}

/** A part of a loop: from point [from] to point [to], straight or along [arc]. */
data class SkSeg(val from: Int, val to: Int, val arc: SkEnt? = null)

/** A closed loop: the segments in order (counter-clockwise), or a whole [circle]; [poly] approximates it. */
class SkLoop(val segs: List<SkSeg>, val circle: SkEnt?, val poly: List<DoubleArray>, val comp: Int) {
    val area: Double = polygonArea(poly)
    fun contains(x: Double, y: Double) = insidePoly(poly, x, y)
}

/** A profile: the area inside [outer] and outside its [holes]. [depth] = how many other loops it lies in. */
class SkRegion(val outer: SkLoop, val holes: List<SkLoop>, val depth: Int) {
    fun contains(x: Double, y: Double) = outer.contains(x, y) && holes.none { it.contains(x, y) }

    /** A point well inside the region (for remembering which regions are chosen). */
    fun interiorPoint(): DoubleArray {
        val ys = outer.poly.map { it[1] }
        val y0 = ys.min(); val y1 = ys.max()
        var best: DoubleArray? = null
        var bestW = -1.0
        for (f in listOf(0.5, 0.35, 0.65, 0.2, 0.8, 0.1, 0.9)) {
            val y = y0 + (y1 - y0) * f
            val xs = ArrayList<Double>()
            for (l in listOf(outer) + holes) crossings(l.poly, y, xs)
            xs.sort()
            var i = 0
            while (i + 1 < xs.size) {
                val w = xs[i + 1] - xs[i]
                val mx = (xs[i] + xs[i + 1]) / 2
                if (w > bestW && contains(mx, y)) { bestW = w; best = doubleArrayOf(mx, y) }
                i++
            }
        }
        return best ?: outer.poly.first()
    }
}

/** One value written next to the sketch: of a curve ("e:<id>") or of a constraint ("c:<id>"). */
data class SkLabel(val tag: String, val x: Double, val y: Double, val text: String, val driven: Boolean)

/** 1.53 the marks and names of the geometric constraints */
private val MARK = mapOf(SkCon.HORIZ to "━", SkCon.VERT to "┃", SkCon.PARALLEL to "∥", SkCon.PERP to "⊥", SkCon.EQUAL to "=",
    SkCon.TANGENT to "⌒", SkCon.ON to "●", SkCon.MIDPT to "◇", SkCon.CONCYC to "○")
val CON_NAME = mapOf(SkCon.HORIZ to "水平", SkCon.VERT to "垂直", SkCon.PARALLEL to "平行", SkCon.PERP to "直交", SkCon.EQUAL to "等しい",
    SkCon.TANGENT to "正接", SkCon.ON to "一致", SkCon.MIDPT to "中点", SkCon.CONCYC to "同じ円上")
private val NAME = CON_NAME
/** 1.55 the names of the dimensions */
val DIM_NAME = mapOf(SkCon.LENGTH to "長さ", SkCon.DIAMETER to "直径", SkCon.RADIUS to "半径", SkCon.DX to "水平距離",
    SkCon.DY to "垂直距離", SkCon.DIST to "距離", SkCon.FIXX to "X 位置", SkCon.FIXY to "Y 位置", SkCon.ANGLE to "角度",
    SkCon.PLDIST to "点と線の距離")

/** 1.55 one equation of a sketch: the values it uses and its residual */
private class SkEq(v: IntArray, val f: (DoubleArray) -> Double) { val vars = v.distinct().toIntArray() }

/** 1.55 the points and curves held where they are by the dimensions and constraints, and the ways left to move */
data class SkFreedom(val points: Set<Int>, val ents: Set<Int>, val dof: Int) {
    val full: Boolean get() = dof == 0
}

data class Sketch(
    val pts: List<SkPt> = emptyList(),
    val ents: List<SkEnt> = emptyList(),
    val cons: List<SkConstraint> = emptyList(),
    val next: Int = 1,
    /** Points inside the chosen profiles; empty = the default (the outer ones, and islands in their holes). */
    val sel: List<DoubleArray> = emptyList(),
    /** Points inside profiles left out with the profile tool (others follow the default, also ones drawn later). */
    val excl: List<DoubleArray> = emptyList(),
    /**
     * 1.59 dimensions moved by dragging their value ("e:<curve>" / "c:<constraint>"): how far from their own place,
     * along what they measure and across it (mm), so they go along when the sketch changes.
     */
    val dimPos: Map<String, Pair<Double, Double>> = emptyMap(),
) {
    fun pt(id: Int): SkPt = pts.first { it.id == id }
    fun xy(id: Int): DoubleArray = pt(id).let { doubleArrayOf(it.x, it.y) }
    fun ent(id: Int): SkEnt? = ents.firstOrNull { it.id == id }
    fun con(id: Int): SkConstraint? = cons.firstOrNull { it.id == id }
    val isEmpty: Boolean get() = ents.isEmpty()

    // ---------------------------------------------------------------- making curves
    /** A new point at (x, y), and its id. */
    fun withPoint(x: Double, y: Double): Pair<Sketch, Int> =
        copy(pts = pts + SkPt(next, r6(x), r6(y)), next = next + 1) to next

    private fun addEnt(e: SkEnt): Sketch = copy(ents = ents + e.copy(id = next), next = next + 1)

    /** A fixed reference point at (x, y): the one already there, or a new one. */
    fun fixedPoint(x: Double, y: Double, src: String = ""): Pair<Sketch, Int> {
        pts.firstOrNull { it.fix && abs(it.x - x) < 1e-6 && abs(it.y - y) < 1e-6 && (it.src == src || it.src.isEmpty() || src.isEmpty()) }?.let { p ->
            // the same place: that point (now also knowing which point of the part it is)
            return (if (p.src.isEmpty() && src.isNotEmpty()) copy(pts = pts.map { if (it.id == p.id) it.copy(src = src) else it }) else this) to p.id
        }
        return copy(pts = pts + SkPt(next, r6(x), r6(y), fix = true, src = src), next = next + 1) to next
    }

    /** A reference line from (a) to (b) on fixed points: the one already there, or a new one. */
    fun refLine(a: DoubleArray, b: DoubleArray, srcA: String = "", srcB: String = ""): Pair<Sketch, Int> {
        var (s, pa) = fixedPoint(a[0], a[1], srcA)
        val (s2, pb) = s.fixedPoint(b[0], b[1], srcB); s = s2
        if (pa == pb) return s to -1
        s.ents.firstOrNull { it.ref && setOf(it.a, it.b) == setOf(pa, pb) }?.let { return s to it.id }
        s = s.addEnt(SkEnt(0, SkKind.LINE, a = pa, b = pb, ref = true))
        return s to s.lastEntId()
    }

    /** True for a reference (fixed) point. */
    fun isFixed(id: Int): Boolean = pts.firstOrNull { it.id == id }?.fix == true
    private fun addCon(c: SkConstraint): Sketch = copy(cons = cons + c.copy(id = next), next = next + 1)
    private fun lastEntId() = ents.last().id

    /**
     * Line from point [a] to point [b]. A line that is nearly horizontal or vertical becomes exactly so (its end
     * point moves, unless it is shared) and keeps it as a constraint.
     */
    fun addLine(a: Int, b: Int, infer: Boolean = true): Sketch {
        if (a == b) return this
        var s = this
        val pa = xy(a); val pb = xy(b)
        val dx = pb[0] - pa[0]; val dy = pb[1] - pa[1]
        val shared = ents.any { it.a == b || it.b == b || it.c == b }
        var kind: SkCon? = null
        if (infer && abs(dy) <= abs(dx) * 0.07) kind = SkCon.HORIZ
        else if (infer && abs(dx) <= abs(dy) * 0.07) kind = SkCon.VERT
        if (kind != null) {
            val exact = if (kind == SkCon.HORIZ) abs(dy) < 1e-9 else abs(dx) < 1e-9
            if (!exact && !shared) s = s.movePoint(b, if (kind == SkCon.VERT) pa[0] else pb[0], if (kind == SkCon.HORIZ) pa[1] else pb[1])
            else if (!exact) kind = null
        }
        s = s.addEnt(SkEnt(0, SkKind.LINE, a = a, b = b))
        if (kind != null) s = s.addCon(SkConstraint(0, kind, e = s.lastEntId()))
        return s
    }

    /** Rectangle with corners at points [a] and [c] (opposite corners), its sides kept horizontal and vertical. */
    fun addRect(a: Int, c: Int): Sketch {
        val pa = xy(a); val pc = xy(c)
        if (abs(pa[0] - pc[0]) < 1e-6 || abs(pa[1] - pc[1]) < 1e-6) return this
        var (s, b) = withPoint(pc[0], pa[1])
        val (s2, d) = s.withPoint(pa[0], pc[1]); s = s2
        s = s.addLine(a, b, false); s = s.addCon(SkConstraint(0, SkCon.HORIZ, e = s.lastEntId()))
        s = s.addLine(b, c, false); s = s.addCon(SkConstraint(0, SkCon.VERT, e = s.lastEntId()))
        s = s.addLine(c, d, false); s = s.addCon(SkConstraint(0, SkCon.HORIZ, e = s.lastEntId()))
        s = s.addLine(d, a, false); s = s.addCon(SkConstraint(0, SkCon.VERT, e = s.lastEntId()))
        return s
    }

    fun addCircle(c: Int, r: Double): Sketch = if (r < 1e-6) this else addEnt(SkEnt(0, SkKind.CIRCLE, c = c, r = r6(r)))

    /** Arc from point [a] to point [b] through (mx, my) (three-point arc); null if the three are in a line. */
    fun addArc3(a: Int, b: Int, mx: Double, my: Double): Sketch? {
        val pa = xy(a); val pb = xy(b)
        val c = circumcentre(pa, doubleArrayOf(mx, my), pb) ?: return null
        var (s, ci) = withPoint(c[0], c[1])
        val sab = sweep(c, pa, pb); val sam = sweep(c, pa, doubleArrayOf(mx, my))
        s = if (sam < sab) s.addEnt(SkEnt(0, SkKind.ARC, a = a, b = b, c = ci)) else s.addEnt(SkEnt(0, SkKind.ARC, a = b, b = a, c = ci))
        // keep the ends on the circle when the arc is changed later
        return s
    }

    /**
     * 1.45 文字: closed outlines (the letters of a text, see TextOutline) added at once as loops of lines on
     * points of their own, marked [SkEnt.txt]. Holes of letters (A, O, 日 ...) are loops inside, as with any
     * sketch (inside = in an odd number of loops).
     */
    fun addOutlines(loops: List<List<DoubleArray>>): Sketch {
        val np = ArrayList(pts); val ne = ArrayList(ents)
        var n = next
        val g = (ents.maxOfOrNull { it.tg } ?: 0) + 1
        for (l0 in loops) {
            val l = if (l0.size > 1 && Math.hypot(l0[0][0] - l0.last()[0], l0[0][1] - l0.last()[1]) < 1e-9) l0.dropLast(1) else l0
            if (l.size < 3) continue
            val ids = l.map { q -> np += SkPt(n, r6(q[0]), r6(q[1])); n++ }
            for (i in ids.indices) { ne += SkEnt(n, SkKind.LINE, a = ids[i], b = ids[(i + 1) % ids.size], tg = g); n++ }
        }
        return copy(pts = np, ents = ne, next = n)
    }

    // ---------------------------------------------------------------- 1.46: a 文字 as a whole
    /** Points of 文字 [g]. */
    fun groupPoints(g: Int): Set<Int> = ents.filter { it.tg == g }.flatMap { listOf(it.a, it.b) }.toSet()

    /** The box around 文字 [g]: x0, y0, x1, y1 (null if there is none). */
    fun groupBox(g: Int): DoubleArray? {
        val ps = groupPoints(g).mapNotNull { id -> pts.firstOrNull { it.id == id } }
        if (ps.isEmpty()) return null
        return doubleArrayOf(ps.minOf { it.x }, ps.minOf { it.y }, ps.maxOf { it.x }, ps.maxOf { it.y })
    }

    /** The 文字 whose box holds (x, y) (the smallest one), or null. */
    fun groupAt(x: Double, y: Double): Int? = ents.map { it.tg }.filter { it > 0 }.distinct()
        .mapNotNull { g -> groupBox(g)?.let { g to it } }
        .filter { (_, b) -> x >= b[0] && x <= b[2] && y >= b[1] && y <= b[3] }
        .minByOrNull { (_, b) -> (b[2] - b[0]) * (b[3] - b[1]) }?.first

    /** 文字 [g] moved by (dx, dy). */
    fun moveGroup(g: Int, dx: Double, dy: Double): Sketch {
        val ids = groupPoints(g)
        return copy(pts = pts.map { if (it.id in ids) it.copy(x = r6(it.x + dx), y = r6(it.y + dy)) else it })
    }

    /** 文字 [g] made [f] times as large, about the middle of its box. */
    fun scaleGroup(g: Int, f: Double): Sketch {
        val b = groupBox(g) ?: return this
        if (f <= 0) return this
        val cx = (b[0] + b[2]) / 2; val cy = (b[1] + b[3]) / 2
        val ids = groupPoints(g)
        return copy(pts = pts.map { if (it.id in ids) it.copy(x = r6(cx + (it.x - cx) * f), y = r6(cy + (it.y - cy) * f)) else it })
    }

    /** 文字 [g] taken out (its lines and points). */
    fun deleteGroup(g: Int): Sketch {
        val gone = ents.filter { it.tg == g }.map { it.id }.toSet()
        if (gone.isEmpty()) return this
        val left = ents.filter { it.id !in gone }
        val used = left.flatMap { listOf(it.a, it.b, it.c) }.toSet()
        val ps = groupPoints(g).filter { it !in used }.toSet()
        return copy(ents = left, pts = pts.filter { it.id !in ps },
            cons = cons.filter { c -> c.curves.none { it in gone } && c.points.none { it in ps } })
    }

    /** Points only on lines of 文字 (not shown or picked one by one). */
    fun textPoints(): Set<Int> {
        val other = ents.filter { !it.txt }.flatMap { listOf(it.a, it.b, it.c) }.toSet()
        return ents.filter { it.txt }.flatMap { listOf(it.a, it.b) }.filter { it !in other }.toSet()
    }

    fun movePoint(id: Int, x: Double, y: Double): Sketch = copy(pts = pts.map { if (it.id == id) it.copy(x = r6(x), y = r6(y)) else it })

    // ---------------------------------------------------------------- deleting
    /** Removes curve [id], the constraints on it, and points nothing uses any more (except [keep]). */
    fun deleteEnt(id: Int, keep: Set<Int> = emptySet()): Sketch {
        val s = copy(ents = ents.filter { it.id != id }, cons = cons.filter { id !in it.curves })
        return s.cleanup(keep)
    }

    /** Removes point [id] with every curve that uses it. */
    fun deletePoint(id: Int, keep: Set<Int> = emptySet()): Sketch {
        var s = this
        for (e in ents.filter { it.a == id || it.b == id || it.c == id }) s = s.deleteEnt(e.id, keep)
        s = s.copy(cons = s.cons.filter { id !in it.points }, pts = s.pts.filter { it.id != id })
        return s
    }

    fun removeConstraint(id: Int): Sketch = copy(cons = cons.filter { it.id != id })

    /** Drops points no curve uses (and constraints on them), except those in [keep]. */
    fun cleanup(keep: Set<Int> = emptySet()): Sketch {
        // twice: a reference point kept only by a constraint that is dropped goes too
        return cleanupOnce(keep).cleanupOnce(keep)
    }

    private fun cleanupOnce(keep: Set<Int>): Sketch {
        val used = HashSet<Int>(keep)
        // reference points stay while a constraint or dimension uses them
        for (c in cons) for (p in c.points) if (isFixed(p)) used += p
        for (e in ents) { used += e.a; used += e.b; used += e.c }
        // the centre of a polygon stays while its corners do
        for (c in cons) if (c.kind == SkCon.CONCYC && c.q in used) used += c.p
        val ids = ents.map { it.id }.toSet()
        // points made for a midpoint, or put on a curve (e.g. the origin a line goes through), stay with that curve
        for (c in cons) if ((c.kind == SkCon.MIDPT || c.kind == SkCon.ON) && c.e in ids) used += c.p
        return copy(pts = pts.filter { it.id in used },
            cons = cons.filter { c -> c.points.all { it in used } && c.curves.all { it in ids } })
    }

    // ---------------------------------------------------------------- dimensions
    /** Current value of curve [e]'s size: a line's length, a circle's diameter, an arc's radius. */
    fun sizeOf(e: SkEnt): Double = when (e.kind) {
        SkKind.LINE -> dist(xy(e.a), xy(e.b))
        SkKind.CIRCLE -> e.r * 2
        SkKind.ARC -> dist(xy(e.a), xy(e.c))
    }

    fun sizeKind(e: SkEnt): SkCon = when (e.kind) { SkKind.LINE -> SkCon.LENGTH; SkKind.CIRCLE -> SkCon.DIAMETER; SkKind.ARC -> SkCon.RADIUS }

    /** Current value a constraint measures (for showing and editing it). */
    fun measure(c: SkConstraint): Double = when (c.kind) {
        SkCon.LENGTH, SkCon.DIAMETER, SkCon.RADIUS -> ent(c.e)?.let { sizeOf(it) } ?: 0.0
        SkCon.DX -> xy(c.q)[0] - xy(c.p)[0]
        SkCon.DY -> xy(c.q)[1] - xy(c.p)[1]
        SkCon.DIST -> dist(xy(c.p), xy(c.q))
        SkCon.FIXX -> xy(c.p)[0]
        SkCon.FIXY -> xy(c.p)[1]
        SkCon.ANGLE -> ent(c.e)?.let { a -> ent(c.e2)?.let { b -> Math.toDegrees(lineAngle(a, b)) } } ?: 0.0
        SkCon.PLDIST -> ent(c.e)?.let { pointLine(xy(c.p), it) } ?: 0.0
        else -> 0.0
    }

    private fun dir(e: SkEnt): DoubleArray { val a = xy(e.a); val b = xy(e.b); return doubleArrayOf(b[0] - a[0], b[1] - a[1]) }

    /** Signed angle from line [a] to line [b] (radians). */
    fun lineAngle(a: SkEnt, b: SkEnt): Double {
        val u = dir(a); val w = dir(b)
        return atan2(u[0] * w[1] - u[1] * w[0], u[0] * w[0] + u[1] * w[1])
    }

    /** Signed distance of point [q] from line [e] (positive on its left). */
    fun pointLine(q: DoubleArray, e: SkEnt): Double {
        val a = xy(e.a); val u = dir(e); val l = hypot(u[0], u[1])
        return if (l < 1e-12) 0.0 else (u[0] * (q[1] - a[1]) - u[1] * (q[0] - a[0])) / l
    }

    /** Radius of a circle or arc. */
    fun radiusOf(e: SkEnt): Double = if (e.kind == SkKind.CIRCLE) e.r else dist(xy(e.a), xy(e.c))

    // ---------------------------------------------------------------- geometric constraints
    /**
     * Adds a geometric constraint ([SkCon.HORIZ] ... [SkCon.ON]) and solves; the first curve stays where it is
     * as far as it can. Null if the curves do not suit it or the sketch cannot take it.
     */
    fun constrain(kind: SkCon, e: Int = -1, e2: Int = -1, p: Int = -1, q: Int = -1): Sketch? {
        val a = ent(e); val b = ent(e2)
        val ok = when (kind) {
            // a line, or two points (level / one above the other)
            SkCon.HORIZ, SkCon.VERT -> if (a == null) p >= 0 && q >= 0 && p != q && pts.any { it.id == p } && pts.any { it.id == q } else a.kind == SkKind.LINE
            SkCon.PARALLEL, SkCon.PERP -> a?.kind == SkKind.LINE && b?.kind == SkKind.LINE && e != e2
            SkCon.EQUAL -> a != null && b != null && e != e2 && ((a.kind == SkKind.LINE) == (b.kind == SkKind.LINE))
            SkCon.TANGENT -> a?.kind == SkKind.LINE && b != null && b.kind != SkKind.LINE
            SkCon.ON -> a != null && p >= 0 && p != a.a && p != a.b && p != a.c
            else -> false
        }
        if (!ok) return null
        val c = SkConstraint(0, kind, e = e, e2 = if (kind == SkCon.ON) -1 else e2, p = p, q = if (a == null) q else -1)
        if (cons.any { it.kind == kind && it.e == c.e && it.e2 == c.e2 && ((it.p == c.p && it.q == c.q) || (a == null && it.p == c.q && it.q == c.p)) }) return this
        // 等しい with a circle second: it takes the first one's radius at once (the first keeps its size)
        val base = if (kind == SkCon.EQUAL && a != null && b != null && b.kind == SkKind.CIRCLE && a.kind != SkKind.LINE)
            copy(ents = ents.map { if (it.id == b.id) it.copy(r = r6(radiusOf(a))) else it }) else this
        val s = base.addCon(c)
        // the first curve (or point) stays where it is
        val keep = a?.let { listOf(it.a, it.b, it.c).filter { id -> id >= 0 } } ?: listOf(p)
        return s.solve(keep.associateWith { 25.0 }, keep.toSet()) ?: s.solve(keep.associateWith { 25.0 }) ?: s.solve()
    }

    /** Makes point [q] the same point as [p] (一致): curves on [q] then use [p]. */
    fun mergePoints(p: Int, q: Int): Sketch? {
        if (p == q) return this
        // a reference point stays (two of them cannot be made one)
        if (isFixed(q)) return if (isFixed(p)) null else mergePoints(q, p)
        fun m(id: Int) = if (id == q) p else id
        var s = copy(
            ents = ents.map { it.copy(a = m(it.a), b = m(it.b), c = m(it.c)) },
            cons = cons.map { it.copy(p = m(it.p), q = m(it.q), e2 = if (it.kind == SkCon.CONCYC) m(it.e2) else it.e2) },
        )
        // a line whose ends met disappears
        for (e in s.ents.filter { it.kind == SkKind.LINE && it.a == it.b }) s = s.copy(ents = s.ents.filter { it.id != e.id }, cons = s.cons.filter { e.id !in it.curves })
        val target = xy(p)
        s = s.copy(pts = s.pts.filter { it.id != q })
        return s.solve(mapOf(p to 25.0)) ?: s.movePoint(p, target[0], target[1]).solve()
    }

    /** Angle from line [e] to line [e2] in degrees (the sign of the current angle is kept). */
    fun setAngle(e: Int, e2: Int, deg: Double): Sketch? {
        val a = ent(e) ?: return null; val b = ent(e2) ?: return null
        if (a.kind != SkKind.LINE || b.kind != SkKind.LINE || e == e2) return null
        val sign = if (lineAngle(a, b) < 0) -1.0 else 1.0
        val s = copy(cons = cons.filter { !(it.kind == SkCon.ANGLE && setOf(it.e, it.e2) == setOf(e, e2)) })
            .addCon(SkConstraint(0, SkCon.ANGLE, e = e, e2 = e2, v = sign * abs(deg)))
        return s.solve(mapOf(a.a to 25.0, a.b to 25.0), setOf(a.a, a.b)) ?: s.solve(mapOf(a.a to 25.0, a.b to 25.0)) ?: s.solve()
    }

    /** Distance of point [p] from line [e] (on the side it is on now). */
    fun setPointLine(p: Int, e: Int, v: Double): Sketch? {
        val l = ent(e) ?: return null
        if (l.kind != SkKind.LINE || p == l.a || p == l.b) return null
        val sign = if (pointLine(xy(p), l) < 0) -1.0 else 1.0
        val s = copy(cons = cons.filter { !(it.kind == SkCon.PLDIST && it.p == p && it.e == e) })
            .addCon(SkConstraint(0, SkCon.PLDIST, e = e, p = p, v = sign * abs(v)))
        return s.solve(mapOf(l.a to 25.0, l.b to 25.0), setOf(l.a, l.b)) ?: s.solve(mapOf(l.a to 25.0, l.b to 25.0)) ?: s.solve()
    }

    /** Spacing of two lines: they become parallel, [e2] at distance [v] from [e]. */
    fun setLineLine(e: Int, e2: Int, v: Double): Sketch? {
        val b = ent(e2) ?: return null
        val s = (if (cons.any { it.kind == SkCon.PARALLEL && setOf(it.e, it.e2) == setOf(e, e2) }) this
            else addCon(SkConstraint(0, SkCon.PARALLEL, e = e, e2 = e2)))
        return s.setPointLine(b.a, e, v)
    }

    // ---------------------------------------------------------------- moving by dragging
    /**
     * Puts points where the finger took them ([to]: point id to x, y) and lets the rest follow the
     * constraints. Null if the constraints do not let them go there.
     */
    fun moveTo(to: Map<Int, DoubleArray>): Sketch? {
        var s = this
        for ((id, q) in to) s = s.movePoint(id, q[0], q[1])
        return s.solve(to.keys.associateWith { 25.0 }, to.keys) ?: s.solve(to.keys.associateWith { 25.0 })
    }

    /** Points that move together when curve [e] is dragged (a circle by its centre, an arc whole). */
    /**
     * A point at the middle of line [e], kept there (MIDPT): the one already made for it, or a new one.
     * Constraints and dimensions then use it like any point.
     */
    fun midPoint(e: Int): Pair<Sketch, Int>? {
        val en = ent(e)?.takeIf { it.kind == SkKind.LINE } ?: return null
        cons.firstOrNull { it.kind == SkCon.MIDPT && it.e == e }?.let { return this to it.p }
        val a = xy(en.a); val b = xy(en.b)
        val (s1, p) = withPoint((a[0] + b[0]) / 2, (a[1] + b[1]) / 2)
        return s1.addCon(SkConstraint(0, SkCon.MIDPT, e = e, p = p)) to p
    }

    /** Middles of the lines (where a midpoint can be picked). */
    fun lineMids(): List<Pair<Int, DoubleArray>> = ents.filter { it.kind == SkKind.LINE && !it.txt }.map { en ->
        val a = xy(en.a); val b = xy(en.b)
        en.id to doubleArrayOf((a[0] + b[0]) / 2, (a[1] + b[1]) / 2)
    }

    // ---------------------------------------------------------------- trim (as in Fusion)
    /** Whether point [p] (on the full line / circle of [e]) lies on the part of [e] that is drawn. */
    private fun onExtent(e: SkEnt, p: DoubleArray): Boolean = when (e.kind) {
        SkKind.LINE -> {
            val a = xy(e.a); val b = xy(e.b)
            val dx = b[0] - a[0]; val dy = b[1] - a[1]
            val l2 = dx * dx + dy * dy
            val t = if (l2 < 1e-18) 0.0 else ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / l2
            t >= -1e-9 && t <= 1 + 1e-9
        }
        SkKind.CIRCLE -> true
        SkKind.ARC -> {
            val c = xy(e.c); val a = xy(e.a)
            Math.hypot(p[0] - a[0], p[1] - a[1]) < 1e-7 || sweep(c, a, p) <= sweep(c, a, xy(e.b)) + 1e-9
        }
    }

    private fun centreR(e: SkEnt): Pair<DoubleArray, Double> = xy(e.c) to radiusOf(e)

    /** Points where curves [e] and [o] cross or touch (on the parts of both that are drawn). */
    private fun meet(e: SkEnt, o: SkEnt): List<DoubleArray> {
        val raw: List<DoubleArray> = when {
            e.kind == SkKind.LINE && o.kind == SkKind.LINE -> {
                val a = xy(e.a); val b = xy(e.b); val c = xy(o.a); val d = xy(o.b)
                val r = doubleArrayOf(b[0] - a[0], b[1] - a[1]); val s = doubleArrayOf(d[0] - c[0], d[1] - c[1])
                val den = r[0] * s[1] - r[1] * s[0]
                if (abs(den) < 1e-12) emptyList()
                else { val t = ((c[0] - a[0]) * s[1] - (c[1] - a[1]) * s[0]) / den; listOf(doubleArrayOf(a[0] + r[0] * t, a[1] + r[1] * t)) }
            }
            e.kind == SkKind.LINE || o.kind == SkKind.LINE -> {
                val l = if (e.kind == SkKind.LINE) e else o
                val k = if (e.kind == SkKind.LINE) o else e
                val a = xy(l.a); val b = xy(l.b); val (c, r) = centreR(k)
                val dx = b[0] - a[0]; val dy = b[1] - a[1]
                val fx = a[0] - c[0]; val fy = a[1] - c[1]
                val qa = dx * dx + dy * dy; val qb = 2 * (fx * dx + fy * dy); val qc = fx * fx + fy * fy - r * r
                val disc = qb * qb - 4 * qa * qc
                if (qa < 1e-18 || disc < -1e-9) emptyList()
                else {
                    val sq = sqrt(max(0.0, disc))
                    listOf((-qb - sq) / (2 * qa), (-qb + sq) / (2 * qa)).distinct().map { t -> doubleArrayOf(a[0] + dx * t, a[1] + dy * t) }
                }
            }
            else -> {
                val (c1, r1) = centreR(e); val (c2, r2) = centreR(o)
                val d = Math.hypot(c2[0] - c1[0], c2[1] - c1[1])
                if (d < 1e-12 || d > r1 + r2 + 1e-9 || d < abs(r1 - r2) - 1e-9) emptyList()
                else {
                    val a = (r1 * r1 - r2 * r2 + d * d) / (2 * d)
                    val h = sqrt(max(0.0, r1 * r1 - a * a))
                    val mx = c1[0] + a * (c2[0] - c1[0]) / d; val my = c1[1] + a * (c2[1] - c1[1]) / d
                    listOf(doubleArrayOf(mx + h * (c2[1] - c1[1]) / d, my - h * (c2[0] - c1[0]) / d),
                        doubleArrayOf(mx - h * (c2[1] - c1[1]) / d, my + h * (c2[0] - c1[0]) / d))
                }
            }
        }
        return raw.filter { onExtent(e, it) && onExtent(o, it) }
    }

    /** Where [e] is crossed by the other curves: (position along e, point, the other curve). */
    private fun crossingsOf(e: SkEnt): List<Triple<Double, DoubleArray, Int>> {
        val out = ArrayList<Triple<Double, DoubleArray, Int>>()
        for (o in ents) if (o.id != e.id) for (p in meet(e, o)) out += Triple(paramOf(e, p), p, o.id)
        return out
    }

    /** Position of point [p] along [e]: 0..1 on a line, the angle on a circle, the sweep from the start on an arc. */
    private fun paramOf(e: SkEnt, p: DoubleArray): Double = when (e.kind) {
        SkKind.LINE -> {
            val a = xy(e.a); val b = xy(e.b)
            val dx = b[0] - a[0]; val dy = b[1] - a[1]
            ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / max(1e-18, dx * dx + dy * dy)
        }
        SkKind.CIRCLE -> { val c = xy(e.c); val t = atan2(p[1] - c[1], p[0] - c[0]); if (t < 0) t + 2 * PI else t }
        SkKind.ARC -> { val a = xy(e.a); if (Math.hypot(p[0] - a[0], p[1] - a[1]) < 1e-7) 0.0 else sweep(xy(e.c), a, p) }
    }

    /** The point at (x, y): one already there, or a new one. */
    private fun pointAt(x: Double, y: Double): Pair<Sketch, Int> =
        pts.firstOrNull { Math.hypot(it.x - x, it.y - y) < 1e-6 }?.let { this to it.id } ?: withPoint(x, y)

    private fun replaceEnt(e: SkEnt): Sketch = copy(ents = ents.map { if (it.id == e.id) e else it })

    /** Line [id] split at point [p] (on it, not at an end): it ends there and a new line goes on from there. */
    private fun splitLine(id: Int, p: Int): Sketch {
        val o = ent(id) ?: return this
        if (o.kind != SkKind.LINE || p == o.a || p == o.b) return this
        var s = copy(cons = cons.filter { !(it.e == id && it.kind in SPLIT_DROPS) && !(it.e2 == id && it.kind == SkCon.EQUAL) })
            .replaceEnt(o.copy(b = p)).addEnt(SkEnt(0, SkKind.LINE, a = p, b = o.b))
        val n = s.lastEntId()
        for (c in cons.filter { it.e == id && (it.kind == SkCon.HORIZ || it.kind == SkCon.VERT) }) s = s.addCon(c.copy(id = 0, e = n))
        return s
    }

    /** A new end [p] of a trimmed curve, where curve [other] crosses it: kept on it (a line there is split). */
    private fun joinAt(p: Int, other: Int): Sketch {
        val o = ent(other) ?: return this
        if (o.kind != SkKind.LINE) return if (p == o.a || p == o.b) this else addCon(SkConstraint(0, SkCon.ON, e = other, p = p))
        // the piece of that line the point lies inside (it may have been split already)
        val q = xy(p)
        val piece = ents.firstOrNull { e ->
            e.kind == SkKind.LINE && e.a != p && e.b != p &&
                insideSegment(xy(e.a), xy(e.b), q) && (e.id == other || collinear(e, o))
        } ?: return this
        return splitLine(piece.id, p)
    }

    private fun collinear(e: SkEnt, o: SkEnt): Boolean {
        val a = xy(o.a); val b = xy(o.b)
        val l = Math.hypot(b[0] - a[0], b[1] - a[1]).coerceAtLeast(1e-12)
        fun off(q: DoubleArray) = abs((b[0] - a[0]) * (q[1] - a[1]) - (b[1] - a[1]) * (q[0] - a[0])) / l
        return off(xy(e.a)) < 1e-6 && off(xy(e.b)) < 1e-6
    }

    private fun insideSegment(a: DoubleArray, b: DoubleArray, q: DoubleArray): Boolean {
        val dx = b[0] - a[0]; val dy = b[1] - a[1]
        val l2 = dx * dx + dy * dy
        if (l2 < 1e-18) return false
        val t = ((q[0] - a[0]) * dx + (q[1] - a[1]) * dy) / l2
        val d = abs(dx * (q[1] - a[1]) - dy * (q[0] - a[0])) / Math.sqrt(l2)
        return t > 1e-9 && t < 1 - 1e-9 && d < 1e-6
    }

    /**
     * トリム: removes the part of curve [eId] at (x, y) between the curves that cross it (or up to its end). A
     * curve nothing crosses is deleted; a circle becomes an arc; the new ends stay on the crossing curves.
     */
    fun trim(eId: Int, x: Double, y: Double): Sketch? {
        val e = ent(eId)?.takeIf { !it.ref } ?: return null
        val tap = doubleArrayOf(x, y)
        // the size of a trimmed line is no longer what its dimension said
        var s = copy(cons = cons.filter { !(it.e == eId && it.kind in SPLIT_DROPS) && !(it.e2 == eId && it.kind == SkCon.EQUAL) })
        val xs = crossingsOf(e)
        when (e.kind) {
            SkKind.LINE, SkKind.ARC -> {
                val end = if (e.kind == SkKind.LINE) 1.0 else sweep(xy(e.c), xy(e.a), xy(e.b))
                val inner = xs.filter { it.first > 1e-6 * max(1.0, end) && it.first < end - 1e-6 * max(1.0, end) }.sortedBy { it.first }
                val tt = paramOf(e, tap).coerceIn(0.0, end)
                val lo = inner.lastOrNull { it.first < tt }; val hi = inner.firstOrNull { it.first > tt }
                if (lo == null && hi == null) return deleteEnt(eId)
                when {
                    lo == null -> {
                        val (s1, p) = s.pointAt(hi!!.second[0], hi.second[1])
                        s = s1.replaceEnt(e.copy(a = p)).joinAt(p, hi.third)
                    }
                    hi == null -> {
                        val (s1, p) = s.pointAt(lo.second[0], lo.second[1])
                        s = s1.replaceEnt(e.copy(b = p)).joinAt(p, lo.third)
                    }
                    else -> {
                        val (s1, p1) = s.pointAt(lo.second[0], lo.second[1])
                        val (s2, p2) = s1.pointAt(hi.second[0], hi.second[1])
                        s = s2.replaceEnt(e.copy(b = p1)).addEnt(SkEnt(0, e.kind, a = p2, b = e.b, c = e.c))
                        val n = s.lastEntId()
                        for (c in cons.filter { it.e == eId && (it.kind == SkCon.HORIZ || it.kind == SkCon.VERT) }) s = s.addCon(c.copy(id = 0, e = n))
                        s = s.joinAt(p1, lo.third).joinAt(p2, hi.third)
                    }
                }
            }
            SkKind.CIRCLE -> {
                val angs = xs.sortedBy { it.first }.fold(ArrayList<Triple<Double, DoubleArray, Int>>()) { l, q ->
                    if (l.isEmpty() || q.first - l.last().first > 1e-7) l += q; l
                }
                if (angs.size >= 2 && angs.last().first - angs.first().first > 2 * PI - 1e-7) angs.removeAt(angs.lastIndex)
                if (angs.size < 2) return deleteEnt(eId)
                val tt = paramOf(e, tap)
                // the crossing before and after the tap, going round
                val before = angs.lastOrNull { it.first < tt } ?: angs.last()
                val after = angs.firstOrNull { it.first > tt } ?: angs.first()
                val (s1, pa) = s.pointAt(after.second[0], after.second[1])
                val (s2, pb) = s1.pointAt(before.second[0], before.second[1])
                // what is left goes on from the crossing after the tap round to the one before it
                s = s2.replaceEnt(SkEnt(eId, SkKind.ARC, a = pa, b = pb, c = e.c)).joinAt(pa, after.third).joinAt(pb, before.third)
            }
        }
        return s.cleanup()
    }

    /** Curve [e] goes through the origin (a fixed point at 0, 0 is added for it). */
    fun onOrigin(e: Int): Sketch? {
        val (s1, p) = withPoint(0.0, 0.0)
        return s1.setPosition(p, 0.0, 0.0)?.constrain(SkCon.ON, e, p = p)
    }

    fun dragPoints(e: SkEnt): List<Int> = listOf(e.a, e.b, e.c).filter { it >= 0 && !isFixed(it) }

    // ---------------------------------------------------------------- more shapes
    /** Regular polygon with [n] corners around point [c], one corner at point [v]: equal sides on one circle. */
    fun addPolygon(c: Int, v: Int, n: Int): Sketch {
        if (n < 3 || c == v) return this
        val pc = xy(c); val pv = xy(v)
        val r = dist(pc, pv); if (r < 1e-6) return this
        val t0 = atan2(pv[1] - pc[1], pv[0] - pc[0])
        var s = this
        val ids = ArrayList<Int>(); ids += v
        for (k in 1 until n) {
            val t = t0 + 2 * PI * k / n
            val (s2, id) = s.withPoint(pc[0] + r * cos(t), pc[1] + r * sin(t)); s = s2; ids += id
        }
        val lines = ArrayList<Int>()
        for (k in 0 until n) { s = s.addLine(ids[k], ids[(k + 1) % n], false); lines += s.lastEntId() }
        for (k in 1 until n) s = s.addCon(SkConstraint(0, SkCon.EQUAL, e = lines[0], e2 = lines[k]))
        for (k in 1 until n) s = s.addCon(SkConstraint(0, SkCon.CONCYC, p = c, q = ids[k], e2 = v))
        return s
    }

    /** Slot from centre [a] to centre [b], [r] wide on each side: two half circles joined by tangent lines. */
    fun addSlot(a: Int, b: Int, r: Double): Sketch {
        val pa = xy(a); val pb = xy(b)
        val l = dist(pa, pb); if (l < 1e-6 || r < 1e-6) return this
        val nx = -(pb[1] - pa[1]) / l * r; val ny = (pb[0] - pa[0]) / l * r
        var s = this
        val (s1, a1) = s.withPoint(pa[0] + nx, pa[1] + ny); s = s1
        val (s2, a2) = s.withPoint(pa[0] - nx, pa[1] - ny); s = s2
        val (s3, b1) = s.withPoint(pb[0] + nx, pb[1] + ny); s = s3
        val (s4, b2) = s.withPoint(pb[0] - nx, pb[1] - ny); s = s4
        s = s.addEnt(SkEnt(0, SkKind.ARC, a = a1, b = a2, c = a)); val arcA = s.lastEntId()
        s = s.addEnt(SkEnt(0, SkKind.ARC, a = b2, b = b1, c = b)); val arcB = s.lastEntId()
        s = s.addLine(a2, b2, false); val l1 = s.lastEntId()
        s = s.addLine(b1, a1, false); val l2 = s.lastEntId()
        s = s.addCon(SkConstraint(0, SkCon.TANGENT, e = l1, e2 = arcA)).addCon(SkConstraint(0, SkCon.TANGENT, e = l1, e2 = arcB))
            .addCon(SkConstraint(0, SkCon.TANGENT, e = l2, e2 = arcA)).addCon(SkConstraint(0, SkCon.TANGENT, e = l2, e2 = arcB))
            .addCon(SkConstraint(0, SkCon.EQUAL, e = arcA, e2 = arcB))
        return s
    }

    /**
     * Marks of the geometric constraints (━ ┃ ∥ ⊥ = ⌒ ● ◇ ○), for seeing and deleting them. 1.53: every one has a
     * mark (also ○, a polygon's corner on its circle), and the marks on one curve or point are set side by side
     * instead of on top of each other (each can be tapped).
     */
    fun constraintMarks(): List<SkLabel> {
        // how far apart the marks of one point are: a share of the sketch's size
        var x0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
        for (q in pts) { x0 = minOf(x0, q.x); x1 = maxOf(x1, q.x); y0 = minOf(y0, q.y); y1 = maxOf(y1, q.y) }
        val gap = if (x0 > x1) 1.0 else maxOf(0.5, 0.05 * maxOf(x1 - x0, y1 - y0))
        val used = HashMap<String, Int>()
        fun next(key: String): Int { val i = used[key] ?: 0; used[key] = i + 1; return i }
        return cons.filter { !it.isDimension }.mapNotNull { c ->
            val pair = (c.kind == SkCon.HORIZ || c.kind == SkCon.VERT) && c.e < 0
            val text = if (pair) (if (c.kind == SkCon.HORIZ) "┅" else "┇") else MARK[c.kind] ?: "?"
            val at: DoubleArray = when {
                (c.kind == SkCon.HORIZ || c.kind == SkCon.VERT) && c.e < 0 && c.p >= 0 && c.q >= 0 -> {
                    // two points: the mark between them
                    val a = xy(c.p); val b = xy(c.q)
                    val i = next("pp:${minOf(c.p, c.q)}:${maxOf(c.p, c.q)}")
                    doubleArrayOf((a[0] + b[0]) / 2 + i * gap, (a[1] + b[1]) / 2)
                }
                c.kind == SkCon.CONCYC -> {
                    if (pts.none { it.id == c.q }) return@mapNotNull null
                    val a = xy(c.q); val i = next("p:${c.q}")
                    doubleArrayOf(a[0] + (i + 1) * gap * 0.6, a[1] + gap * 0.6)
                }
                c.kind == SkCon.ON || c.kind == SkCon.MIDPT -> {
                    if (pts.none { it.id == c.p }) return@mapNotNull null
                    val a = xy(c.p); val i = next("p:${c.p}")
                    doubleArrayOf(a[0] + i * gap, a[1])
                }
                else -> {
                    val e = ent(c.e) ?: return@mapNotNull null
                    val i = next("e:${e.id}")
                    when (e.kind) {
                        SkKind.LINE -> {
                            val a = xy(e.a); val b = xy(e.b)
                            val t = 0.3 + 0.15 * (i % 4)
                            val len = kotlin.math.hypot(b[0] - a[0], b[1] - a[1]).coerceAtLeast(1e-9)
                            // past four: a row further out from the line
                            val off = (i / 4) * gap
                            doubleArrayOf(a[0] + (b[0] - a[0]) * t - (b[1] - a[1]) / len * off, a[1] + (b[1] - a[1]) * t + (b[0] - a[0]) / len * off)
                        }
                        SkKind.CIRCLE -> xy(e.c).let { o -> val ang = -Math.PI / 2 + i * 0.45; doubleArrayOf(o[0] + e.r * kotlin.math.cos(ang), o[1] + e.r * kotlin.math.sin(ang)) }
                        SkKind.ARC -> arcMid(e).let { m -> doubleArrayOf(m[0] + i * gap, m[1]) }
                    }
                }
            }
            SkLabel("c:${c.id}", at[0], at[1], text, false)
        }
    }

    /** 1.55 the constraints and dimensions on curve or point [tag] ("e:3", "p:5"), or all of them (null). */
    fun consOn(tag: String? = null): List<SkConstraint> {
        if (tag == null) return cons
        val id = tag.substringAfter(':').toIntOrNull() ?: return emptyList()
        return if (tag.startsWith("e:")) cons.filter { id in it.curves } else cons.filter { id in it.points }
    }

    /** 1.53 the geometric constraints on curve or point [tag] ("e:3", "p:5"), or all of them (null). */
    fun geometricCons(tag: String? = null): List<SkConstraint> {
        val g = cons.filter { !it.isDimension }
        if (tag == null) return g
        val id = tag.substringAfter(':').toIntOrNull() ?: return emptyList()
        return if (tag.startsWith("e:")) g.filter { id in it.curves } else g.filter { id in it.points }
    }

    /** 1.53 a constraint in words: "平行（線 20 mm と 線 35 mm）". */
    /** 1.55 a curve in words: "線 20 mm [-5, 5]" (the middle of the line in brackets), "円 Ø10", "円弧 R5". */
    fun curveName(id: Int): String = ent(id)?.let { e ->
        when (e.kind) {
            SkKind.LINE -> { val m = xy(e.a).let { a -> xy(e.b).let { b -> doubleArrayOf((a[0] + b[0]) / 2, (a[1] + b[1]) / 2) } }
                "線 ${fmt1(sizeOf(e))} mm [${fmt1(m[0])}, ${fmt1(m[1])}]" }
            SkKind.CIRCLE -> xy(e.c).let { o -> "円 Ø${fmt1(sizeOf(e))} [${fmt1(o[0])}, ${fmt1(o[1])}]" }
            SkKind.ARC -> xy(e.c).let { o -> "円弧 R${fmt1(sizeOf(e))} [${fmt1(o[0])}, ${fmt1(o[1])}]" }
        }
    } ?: "?"

    /** 1.55 a point in words: "点 (3, 4)". */
    fun pointName(id: Int): String = if (pts.none { it.id == id }) "?" else xy(id).let { "点 (${fmt1(it[0])}, ${fmt1(it[1])})" }

    fun describe(c: SkConstraint): String {
        fun curve(id: Int) = curveName(id)
        fun point(id: Int) = pointName(id)
        val what = when {
            c.kind == SkCon.CONCYC -> "${point(c.q)} を ${point(c.p)} の円上に"
            c.e < 0 && c.p >= 0 && c.q >= 0 -> "${point(c.p)} と ${point(c.q)}"
            c.e < 0 && c.p >= 0 -> point(c.p)
            c.kind == SkCon.ON || c.kind == SkCon.MIDPT || c.kind == SkCon.PLDIST -> "${point(c.p)} と ${curve(c.e)}"
            c.e2 >= 0 -> "${curve(c.e)} と ${curve(c.e2)}"
            else -> curve(c.e)
        }
        // 1.55 a dimension: its name and value ((…) when it only measures)
        if (c.isDimension) {
            val v = fmt1(if (c.kind == SkCon.ANGLE) abs(c.v) else abs(c.v)) + if (c.kind == SkCon.ANGLE) "°" else ""
            val shown = if (c.kind == SkCon.DIAMETER) "Ø$v" else if (c.kind == SkCon.RADIUS) "R$v" else v
            return "${DIM_NAME[c.kind] ?: c.kind.name} ${if (c.ref) "($shown)" else shown}（$what）"
        }
        return "${NAME[c.kind] ?: c.kind.name}（$what）"
    }

    private fun fmt1(v: Double): String = String.format(java.util.Locale.US, "%.1f", v).removeSuffix(".0")

    /** Sets the size of curve [e] (and keeps it); null if the sketch cannot take it (conflicting constraints). */
    fun setSize(e: Int, v: Double): Sketch? {
        val en = ent(e) ?: return null
        if (v <= 0) return null
        val kind = sizeKind(en)
        val s = copy(cons = cons.filter { !(it.e == e && it.kind == kind) }).addCon(SkConstraint(0, kind, e = e, v = v))
        // the start of a line stays, its end moves; a circle keeps its centre
        val anchor = when (en.kind) { SkKind.LINE -> en.a; SkKind.CIRCLE, SkKind.ARC -> en.c }
        return s.solve(mapOf(anchor to 25.0), setOf(anchor)) ?: s.solve(mapOf(anchor to 25.0))
    }

    /** Sets the position of point [p] (X and/or Y), kept as a constraint. */
    fun setPosition(p: Int, x: Double?, y: Double?): Sketch? {
        var s = copy(cons = cons.filter { !(it.p == p && ((x != null && it.kind == SkCon.FIXX) || (y != null && it.kind == SkCon.FIXY))) })
        if (x != null) s = s.addCon(SkConstraint(0, SkCon.FIXX, p = p, v = x))
        if (y != null) s = s.addCon(SkConstraint(0, SkCon.FIXY, p = p, v = y))
        // the other points keep their place as far as they can
        return s.solve(pts.filter { it.id != p }.associate { it.id to 25.0 })
    }

    /** Distance from point [p] to point [q] (DX / DY / DIST), kept as a constraint; [q] moves. */
    fun setDistance(p: Int, q: Int, kind: SkCon, v: Double): Sketch? {
        if (p == q) return null
        val cur = when (kind) { SkCon.DX -> xy(q)[0] - xy(p)[0]; SkCon.DY -> xy(q)[1] - xy(p)[1]; else -> 1.0 }
        val value = if (kind == SkCon.DIST) abs(v) else if (cur < 0) -abs(v) else abs(v)
        val s = copy(cons = cons.filter { !(it.kind == kind && ((it.p == p && it.q == q) || (it.p == q && it.q == p))) })
            .addCon(SkConstraint(0, kind, p = p, q = q, v = value))
        return s.solve(mapOf(p to 25.0), setOf(p)) ?: s.solve(mapOf(p to 25.0))
    }

    /** Changes the value of dimension [id] (keeping its sign for X / Y distances). */
    fun setConstraintValue(id: Int, v: Double): Sketch? {
        val c0 = con(id) ?: return null
        if (c0.ref) return copy(cons = cons.map { if (it.id == id) it.copy(ref = false, v = measure(c0)) else it }).setConstraintValue(id, v)
        val c = c0
        if (c.kind == SkCon.LENGTH || c.kind == SkCon.DIAMETER || c.kind == SkCon.RADIUS) return setSize(c.e, v)
        if (c.kind == SkCon.ANGLE) return removeConstraint(id).setAngle(c.e, c.e2, v)
        if (c.kind == SkCon.PLDIST) return removeConstraint(id).setPointLine(c.p, c.e, v)
        val value = when (c.kind) { SkCon.DX, SkCon.DY -> if (c.v < 0) -abs(v) else abs(v); SkCon.DIST -> abs(v); else -> v }
        val s = copy(cons = cons.map { if (it.id == id) it.copy(v = value) else it })
        if (c.kind == SkCon.FIXX || c.kind == SkCon.FIXY) return s.solve(pts.filter { it.id != c.p }.associate { it.id to 25.0 })
        return s.solve(mapOf(c.p to 25.0), setOf(c.p)) ?: s.solve(mapOf(c.p to 25.0))
    }

    /** Values shown next to the sketch: every curve's size, and the distances and positions set. */
    fun labels(): List<SkLabel> {
        val out = ArrayList<SkLabel>()
        // (driven = a 駆動寸法 that holds the value; the others are 従動寸法, written in brackets)
        fun br(t: String, driving: Boolean) = if (driving) t else "($t)"
        for (e in ents) {
            if (e.ref || e.txt) continue
            val driven = cons.any { it.e == e.id && it.kind == sizeKind(e) && !it.ref }
            when (e.kind) {
                SkKind.LINE -> {
                    val a = xy(e.a); val b = xy(e.b)
                    out += SkLabel("e:${e.id}", (a[0] + b[0]) / 2, (a[1] + b[1]) / 2, br(fmt(sizeOf(e)), driven), driven)
                }
                SkKind.CIRCLE -> { val c = xy(e.c); out += SkLabel("e:${e.id}", c[0], c[1] + e.r, br("⌀${fmt(e.r * 2)}", driven), driven) }
                SkKind.ARC -> {
                    val m = arcMid(e)
                    out += SkLabel("e:${e.id}", m[0], m[1], br("R${fmt(sizeOf(e))}", driven), driven)
                }
            }
        }
        for (c in cons) {
            val text = when (c.kind) {
                SkCon.DX -> "↔${fmt(abs(measure(c)))}"
                SkCon.DY -> "↕${fmt(abs(measure(c)))}"
                SkCon.DIST -> fmt(measure(c))
                SkCon.FIXX -> "X${fmt(measure(c))}"
                SkCon.FIXY -> "Y${fmt(measure(c))}"
                SkCon.ANGLE -> "∠${fmt(abs(measure(c)))}°"
                SkCon.PLDIST -> "↦${fmt(abs(measure(c)))}"
                else -> continue
            }
            val p = if (c.p >= 0) xy(c.p) else doubleArrayOf(0.0, 0.0)
            val at = when (c.kind) {
                SkCon.DX -> doubleArrayOf((p[0] + xy(c.q)[0]) / 2, p[1])
                SkCon.DY -> doubleArrayOf(p[0], (p[1] + xy(c.q)[1]) / 2)
                SkCon.DIST -> xy(c.q).let { q -> doubleArrayOf((p[0] + q[0]) / 2, (p[1] + q[1]) / 2) }
                SkCon.ANGLE -> {
                    val a = ent(c.e)!!; val b = ent(c.e2)!!
                    val m1 = xy(a.a).let { u -> xy(a.b).let { w -> doubleArrayOf((u[0] + w[0]) / 2, (u[1] + w[1]) / 2) } }
                    val m2 = xy(b.a).let { u -> xy(b.b).let { w -> doubleArrayOf((u[0] + w[0]) / 2, (u[1] + w[1]) / 2) } }
                    doubleArrayOf((m1[0] + m2[0]) / 2, (m1[1] + m2[1]) / 2)
                }
                SkCon.PLDIST -> foot(c).let { f -> doubleArrayOf((p[0] + f[0]) / 2, (p[1] + f[1]) / 2) }
                else -> p
            }
            out += SkLabel("c:${c.id}", at[0], at[1], br(text, !c.ref), !c.ref)
        }
        // 1.59 the dimensions moved by dragging
        return if (dimPos.isEmpty()) out else out.map { l -> if (l.tag in dimPos) dimPlace(l.tag)?.let { q -> l.copy(x = q[0], y = q[1]) } ?: l else l }
    }

    // ---------------------------------------------------------------- 1.59 where dimensions are drawn
    /**
     * A dimension's geometry: its own place [anchor], the direction it measures along [dir]; [kind] 0 a distance
     * between the points [ends], 1 a circle's diameter, 2 an arc's radius ([centre], [r]), 3 a value at a place
     * (an angle, a position).
     */
    class DimGeom(val anchor: DoubleArray, val dir: DoubleArray, val ends: List<DoubleArray>, val kind: Int,
                  val centre: DoubleArray? = null, val r: Double = 0.0)

    fun dimGeom(tag: String): DimGeom? {
        val id = tag.substringAfter(':').toIntOrNull() ?: return null
        val xAxis = doubleArrayOf(1.0, 0.0)
        fun mid(a: DoubleArray, b: DoubleArray) = doubleArrayOf((a[0] + b[0]) / 2, (a[1] + b[1]) / 2)
        fun unit(a: DoubleArray, b: DoubleArray): DoubleArray? {
            val l = dist(a, b)
            return if (l < 1e-9) null else doubleArrayOf((b[0] - a[0]) / l, (b[1] - a[1]) / l)
        }
        if (tag.startsWith("e:")) {
            val e = ent(id) ?: return null
            if (e.ref || e.txt) return null
            return when (e.kind) {
                SkKind.LINE -> { val a = xy(e.a); val b = xy(e.b); DimGeom(mid(a, b), unit(a, b) ?: xAxis, listOf(a, b), 0) }
                SkKind.CIRCLE -> { val c = xy(e.c); DimGeom(doubleArrayOf(c[0], c[1] + e.r), xAxis, emptyList(), 1, c, e.r) }
                SkKind.ARC -> { val c = xy(e.c); DimGeom(arcMid(e), xAxis, emptyList(), 2, c, sizeOf(e)) }
            }
        }
        if (!tag.startsWith("c:")) return null
        val c = con(id) ?: return null
        return when (c.kind) {
            SkCon.DX -> { val p = xy(c.p); val q = xy(c.q); DimGeom(doubleArrayOf((p[0] + q[0]) / 2, p[1]), xAxis, listOf(p, q), 0) }
            SkCon.DY -> { val p = xy(c.p); val q = xy(c.q); DimGeom(doubleArrayOf(p[0], (p[1] + q[1]) / 2), doubleArrayOf(0.0, 1.0), listOf(p, q), 0) }
            SkCon.DIST -> { val p = xy(c.p); val q = xy(c.q); DimGeom(mid(p, q), unit(p, q) ?: xAxis, listOf(p, q), 0) }
            SkCon.PLDIST -> {
                val p = xy(c.p); val f = foot(c)
                // a point on its line: across the line
                val d = unit(p, f) ?: ent(c.e)?.let { e -> unit(xy(e.a), xy(e.b)) }?.let { u -> doubleArrayOf(-u[1], u[0]) } ?: xAxis
                DimGeom(mid(p, f), d, listOf(p, f), 0)
            }
            SkCon.ANGLE -> {
                val a = ent(c.e) ?: return null; val b = ent(c.e2) ?: return null
                DimGeom(mid(mid(xy(a.a), xy(a.b)), mid(xy(b.a), xy(b.b))), xAxis, emptyList(), 3)
            }
            SkCon.FIXX, SkCon.FIXY -> DimGeom(xy(c.p), xAxis, emptyList(), 3)
            else -> null
        }
    }

    /** How far dimension [tag] is moved from its own place (along what it measures, across it). */
    fun dimOffset(tag: String): Pair<Double, Double> = dimPos[tag] ?: (0.0 to 0.0)

    /** Where the value of dimension [tag] is written. */
    fun dimPlace(tag: String): DoubleArray? {
        val g = dimGeom(tag) ?: return null
        val (u, w) = dimOffset(tag)
        return doubleArrayOf(g.anchor[0] + g.dir[0] * u - g.dir[1] * w, g.anchor[1] + g.dir[1] * u + g.dir[0] * w)
    }

    /** Dimension [tag] moved (u along what it measures, w across it, from its own place). */
    fun withDimPos(tag: String, u: Double, w: Double): Sketch =
        copy(dimPos = if (abs(u) < 1e-6 && abs(w) < 1e-6) dimPos - tag else dimPos + (tag to (r6(u) to r6(w))))

    /** True if dimension [id] (or the size of curve [e] when [id] < 0) holds its value (駆動寸法). */
    fun isDriving(id: Int, e: Int = -1): Boolean {
        if (id >= 0) return con(id)?.let { !it.ref } == true
        val en = ent(e) ?: return false
        return cons.any { it.e == en.id && it.kind == sizeKind(en) && !it.ref }
    }

    /** Dimension [id] as a 従動寸法 (only measuring), or back to a 駆動寸法 at the value it measures now. */
    fun withDriving(id: Int, driving: Boolean): Sketch? {
        val c = con(id) ?: return null
        if (!driving) return copy(cons = cons.map { if (it.id == id) it.copy(ref = true) else it })
        val s = copy(cons = cons.map { if (it.id == id) it.copy(ref = false, v = measure(c)) else it })
        return s.solve(pts.associate { it.id to 25.0 })
    }

    /** Lines drawn for the distances set (point to point). */
    /**
     * 1.59 the lines that show what each dimension measures: from the points of a distance, extension lines out to its
     * dimension line (where its value is written); for a diameter / radius moved away, a line through the centre out
     * to it; for an angle or a position moved away, a line back to its place.
     */
    fun dimLines(): List<Pair<DoubleArray, DoubleArray>> {
        val out = ArrayList<Pair<DoubleArray, DoubleArray>>()
        val pointDims = setOf(SkCon.DX, SkCon.DY, SkCon.DIST, SkCon.PLDIST)
        val tags = (cons.filter { it.kind in pointDims }.map { "c:${it.id}" } + dimPos.keys).distinct()
        for (tag in tags) {
            val g = dimGeom(tag) ?: continue
            val moved = tag in dimPos
            val (u, w) = dimOffset(tag)
            val d = g.dir; val n = doubleArrayOf(-d[1], d[0])
            val pos = doubleArrayOf(g.anchor[0] + d[0] * u + n[0] * w, g.anchor[1] + d[1] * u + n[1] * w)
            fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1]
            when (g.kind) {
                0 -> {
                    // (the size of a line not moved: written on the line itself)
                    if (tag.startsWith("e:") && !moved) continue
                    val across = dot(g.anchor, n) + w
                    fun at(t: Double) = doubleArrayOf(d[0] * t + n[0] * across, d[1] * t + n[1] * across)
                    val ts = g.ends.map { dot(it, d) }
                    for ((e, t) in g.ends.zip(ts)) { val f = at(t); if (dist(e, f) > 1e-6) out += e to f }
                    val lo = minOf(ts.min(), dot(pos, d)); val hi = maxOf(ts.max(), dot(pos, d))
                    if (hi - lo > 1e-6) out += at(lo) to at(hi)
                }
                1, 2 -> {
                    if (!moved) continue
                    val c = g.centre ?: continue
                    val l = dist(c, pos)
                    if (l < 1e-6) continue
                    val v = doubleArrayOf((pos[0] - c[0]) / l, (pos[1] - c[1]) / l)
                    val far = maxOf(l, g.r)
                    val from = if (g.kind == 1) doubleArrayOf(c[0] - v[0] * g.r, c[1] - v[1] * g.r) else c
                    out += from to doubleArrayOf(c[0] + v[0] * far, c[1] + v[1] * far)
                }
                else -> if (moved && dist(g.anchor, pos) > 1e-6) out += g.anchor to pos
            }
        }
        return out
    }

    /** Foot of the perpendicular from a PLDIST constraint's point to its line. */
    private fun foot(c: SkConstraint): DoubleArray {
        val e = ent(c.e)!!; val a = xy(e.a); val u = dir(e); val q = xy(c.p)
        val l2 = u[0] * u[0] + u[1] * u[1]
        val t = if (l2 < 1e-18) 0.0 else ((q[0] - a[0]) * u[0] + (q[1] - a[1]) * u[1]) / l2
        return doubleArrayOf(a[0] + u[0] * t, a[1] + u[1] * t)
    }

    // ---------------------------------------------------------------- solving
    /**
     * Moves the points (and circle radii) as little as possible so every constraint holds; [weights] makes
     * some points stay (a larger weight moves less). Null if it cannot be done.
     */
    fun solve(weights: Map<Int, Double> = emptyMap(), anchors: Set<Int> = emptySet()): Sketch? {
        val np = pts.size
        val circles = ents.filter { it.kind == SkKind.CIRCLE }
        val n = np * 2 + circles.size
        val idx = HashMap<Int, Int>(); pts.forEachIndexed { i, p -> idx[p.id] = i }
        val rIdx = HashMap<Int, Int>(); circles.forEachIndexed { i, c -> rIdx[c.id] = np * 2 + i }
        val x0 = DoubleArray(n)
        pts.forEachIndexed { i, p -> x0[2 * i] = p.x; x0[2 * i + 1] = p.y }
        circles.forEachIndexed { i, c -> x0[np * 2 + i] = c.r }
        val w = DoubleArray(n) { 1.0 }
        for ((id, v) in weights) idx[id]?.let { w[2 * it] = v; w[2 * it + 1] = v }
        val eqs = equations(idx, rIdx, x0, anchors)
        return solveWith(eqs, x0, w, np, circles.size, rIdx)
    }

    /** The equations of the sketch (each as the values it uses and its residual), with the points [anchors] held. */
    private fun equations(idx: Map<Int, Int>, rIdx: Map<Int, Int>, x0: DoubleArray, anchors: Set<Int>): ArrayList<SkEq> {
        // each value once, even when two curves share a point
        val eqs = ArrayList<SkEq>()
        fun Eq(v: IntArray, f: (DoubleArray) -> Double) = SkEq(v, f)
        fun px(id: Int) = 2 * idx[id]!!
        fun py(id: Int) = 2 * idx[id]!! + 1
        fun d(v: DoubleArray, a: Int, b: Int) = hypot(v[px(b)] - v[px(a)], v[py(b)] - v[py(a)])
        for (e in ents) if (e.kind == SkKind.ARC && e.a in idx && e.b in idx && e.c in idx) {
            eqs += Eq(intArrayOf(px(e.a), py(e.a), px(e.b), py(e.b), px(e.c), py(e.c))) { v -> d(v, e.c, e.a) - d(v, e.c, e.b) }
        }
        // points held where they are for this change, and the reference points always
        for (id in anchors + pts.filter { it.fix }.map { it.id }) if (id in idx) {
            val ax = x0[px(id)]; val ay = x0[py(id)]
            eqs += Eq(intArrayOf(px(id))) { v -> v[px(id)] - ax }
            eqs += Eq(intArrayOf(py(id))) { v -> v[py(id)] - ay }
        }
        for (c in cons) {
            if (c.ref) continue // 従動寸法: holds nothing
            val e = c.e.takeIf { it >= 0 }?.let { ent(it) }
            when (c.kind) {
                SkCon.HORIZ -> if (e != null) eqs += Eq(intArrayOf(py(e.a), py(e.b))) { v -> v[py(e.b)] - v[py(e.a)] }
                    else if (c.p in idx && c.q in idx) eqs += Eq(intArrayOf(py(c.p), py(c.q))) { v -> v[py(c.q)] - v[py(c.p)] }
                SkCon.VERT -> if (e != null) eqs += Eq(intArrayOf(px(e.a), px(e.b))) { v -> v[px(e.b)] - v[px(e.a)] }
                    else if (c.p in idx && c.q in idx) eqs += Eq(intArrayOf(px(c.p), px(c.q))) { v -> v[px(c.q)] - v[px(c.p)] }
                SkCon.LENGTH -> if (e != null) eqs += Eq(intArrayOf(px(e.a), py(e.a), px(e.b), py(e.b))) { v -> d(v, e.a, e.b) - c.v }
                SkCon.DIAMETER, SkCon.RADIUS -> if (e != null) {
                    val k = if (c.kind == SkCon.DIAMETER) 2.0 else 1.0
                    if (e.kind == SkKind.CIRCLE) { val ri = rIdx[e.id]!!; eqs += Eq(intArrayOf(ri)) { v -> k * v[ri] - c.v } }
                    else eqs += Eq(intArrayOf(px(e.a), py(e.a), px(e.c), py(e.c))) { v -> k * d(v, e.c, e.a) - c.v }
                }
                SkCon.DX -> eqs += Eq(intArrayOf(px(c.p), px(c.q))) { v -> v[px(c.q)] - v[px(c.p)] - c.v }
                SkCon.DY -> eqs += Eq(intArrayOf(py(c.p), py(c.q))) { v -> v[py(c.q)] - v[py(c.p)] - c.v }
                SkCon.DIST -> eqs += Eq(intArrayOf(px(c.p), py(c.p), px(c.q), py(c.q))) { v -> d(v, c.p, c.q) - c.v }
                SkCon.FIXX -> eqs += Eq(intArrayOf(px(c.p))) { v -> v[px(c.p)] - c.v }
                SkCon.FIXY -> eqs += Eq(intArrayOf(py(c.p))) { v -> v[py(c.p)] - c.v }
                SkCon.MIDPT -> if (e != null && e.kind == SkKind.LINE) {
                    eqs += Eq(intArrayOf(px(c.p), px(e.a), px(e.b))) { v -> 2 * v[px(c.p)] - v[px(e.a)] - v[px(e.b)] }
                    eqs += Eq(intArrayOf(py(c.p), py(e.a), py(e.b))) { v -> 2 * v[py(c.p)] - v[py(e.a)] - v[py(e.b)] }
                }
                else -> geomEq(c, e, ::px, ::py, rIdx)?.let { (vars, f) -> eqs += Eq(vars, f) }
            }
        }
        return eqs
    }

    private fun solveWith(eqs: List<SkEq>, x0: DoubleArray, w: DoubleArray, np: Int, nCircles: Int, rIdx: Map<Int, Int>): Sketch? {
        val circles = (0 until nCircles)
        val x = x0.copyOf()
        val m = eqs.size
        if (m > 0) {
            var ok = false
            for (iter in 0 until 80) {
                val r = DoubleArray(m) { eqs[it].f(x) }
                if (r.all { abs(it) < 1e-9 }) { ok = true; break }
                // Jacobian (each equation touches a few values)
                val jac = Array(m) { DoubleArray(eqs[it].vars.size) }
                for (i in 0 until m) for ((k, vi) in eqs[i].vars.withIndex()) {
                    val h = 1e-7 * max(1.0, abs(x[vi]))
                    val keep = x[vi]
                    x[vi] = keep + h; val fp = eqs[i].f(x)
                    x[vi] = keep - h; val fm = eqs[i].f(x)
                    x[vi] = keep
                    jac[i][k] = (fp - fm) / (2 * h)
                }
                // smallest weighted change: dx = -W⁻¹ Jᵀ (J W⁻¹ Jᵀ + λ)⁻¹ r
                val a = Array(m) { DoubleArray(m) }
                for (i in 0 until m) for (j in 0 until m) {
                    var sum = 0.0
                    val vi = eqs[i].vars; val vj = eqs[j].vars
                    for (ki in vi.indices) for (kj in vj.indices) if (vi[ki] == vj[kj]) sum += jac[i][ki] * jac[j][kj] / w[vi[ki]]
                    a[i][j] = sum
                }
                for (i in 0 until m) a[i][i] += 1e-10
                val y = solveLinear(a, r) ?: break
                for (i in 0 until m) for ((k, vi) in eqs[i].vars.withIndex()) x[vi] -= jac[i][k] * y[i] / w[vi]
            }
            if (!ok && eqs.any { abs(it.f(x)) > 1e-6 }) return null
            if (circles.any { x[np * 2 + it] <= 0 }) return null
        }
        return copy(
            pts = pts.mapIndexed { i, p -> p.copy(x = r6(x[2 * i]), y = r6(x[2 * i + 1])) },
            ents = ents.map { e -> rIdx[e.id]?.let { e.copy(r = r6(x[it])) } ?: e },
        )
    }

    /**
     * 1.55 which points and curves the dimensions and constraints hold where they are (確定), and how many ways the
     * sketch can still move (自由度). Found from the equations' Jacobian: a value is held when no movement that keeps
     * every equation (the Jacobian's null space) changes it.
     */
    fun freedom(): SkFreedom {
        val np = pts.size
        val circles = ents.filter { it.kind == SkKind.CIRCLE }
        val n = np * 2 + circles.size
        if (n == 0) return SkFreedom(emptySet(), emptySet(), 0)
        val idx = HashMap<Int, Int>(); pts.forEachIndexed { i, p -> idx[p.id] = i }
        val rIdx = HashMap<Int, Int>(); circles.forEachIndexed { i, c -> rIdx[c.id] = np * 2 + i }
        val x = DoubleArray(n)
        pts.forEachIndexed { i, p -> x[2 * i] = p.x; x[2 * i + 1] = p.y }
        circles.forEachIndexed { i, c -> x[np * 2 + i] = c.r }
        val eqs = runCatching { equations(idx, rIdx, x, emptySet()) }.getOrElse { return SkFreedom(emptySet(), emptySet(), n) }
        val m = eqs.size
        // the Jacobian, each row scaled to its largest value
        val a = Array(m) { DoubleArray(n) }
        for (i in 0 until m) {
            for (vi in eqs[i].vars) {
                val h = 1e-7 * max(1.0, abs(x[vi]))
                val keep = x[vi]
                x[vi] = keep + h; val fp = eqs[i].f(x)
                x[vi] = keep - h; val fm = eqs[i].f(x)
                x[vi] = keep
                a[i][vi] = (fp - fm) / (2 * h)
            }
            val big = a[i].maxOf { abs(it) }
            if (big > 0) for (j in 0 until n) a[i][j] /= big
        }
        // reduced row echelon form: the pivot columns, and the free ones (each a way to move)
        val pivotCol = IntArray(m) { -1 }
        var row = 0
        val tol = 1e-7
        for (col in 0 until n) {
            if (row >= m) break
            var best = row
            for (r in row + 1 until m) if (abs(a[r][col]) > abs(a[best][col])) best = r
            if (abs(a[best][col]) < tol) continue
            val t = a[best]; a[best] = a[row]; a[row] = t
            val pv = a[row][col]
            for (j in 0 until n) a[row][j] /= pv
            for (r in 0 until m) if (r != row) {
                val k = a[r][col]
                if (k != 0.0) for (j in 0 until n) a[r][j] -= k * a[row][j]
            }
            pivotCol[row] = col
            row++
        }
        val rank = row
        val isPivot = BooleanArray(n)
        for (r in 0 until rank) isPivot[pivotCol[r]] = true
        // a free value moves; a pivot value moves when a free one changes it
        val moves = BooleanArray(n) { !isPivot[it] }
        for (r in 0 until rank) for (j in 0 until n) if (!isPivot[j] && abs(a[r][j]) > 1e-6) { moves[pivotCol[r]] = true; break }
        val held = pts.filterIndexed { i, _ -> !moves[2 * i] && !moves[2 * i + 1] }.map { it.id }.toSet()
        val heldEnts = ents.filter { e ->
            when (e.kind) {
                SkKind.LINE -> e.a in held && e.b in held
                SkKind.CIRCLE -> e.c in held && rIdx[e.id]?.let { !moves[it] } == true
                SkKind.ARC -> e.a in held && e.b in held && e.c in held
            }
        }.map { it.id }.toSet()
        return SkFreedom(held, heldEnts, n - rank)
    }

    /** Equation of a geometric constraint or angle / point-line dimension: the values it uses and its residual. */
    private fun geomEq(
        c: SkConstraint, e: SkEnt?, px: (Int) -> Int, py: (Int) -> Int, rIdx: Map<Int, Int>,
    ): Pair<IntArray, (DoubleArray) -> Double>? {
        val e2 = if (c.kind == SkCon.CONCYC) null else c.e2.takeIf { it >= 0 }?.let { ent(it) }
        fun pv(id: Int) = intArrayOf(px(id), py(id))
        fun vars(en: SkEnt): IntArray = when (en.kind) {
            SkKind.LINE -> pv(en.a) + pv(en.b)
            SkKind.CIRCLE -> pv(en.c) + intArrayOf(rIdx[en.id]!!)
            SkKind.ARC -> pv(en.a) + pv(en.c)
        }
        fun rad(v: DoubleArray, en: SkEnt) = if (en.kind == SkKind.CIRCLE) v[rIdx[en.id]!!]
            else hypot(v[px(en.a)] - v[px(en.c)], v[py(en.a)] - v[py(en.c)])
        fun d(v: DoubleArray, en: SkEnt) = doubleArrayOf(v[px(en.b)] - v[px(en.a)], v[py(en.b)] - v[py(en.a)])
        fun len(u: DoubleArray) = max(1e-12, hypot(u[0], u[1]))
        /** signed distance of (x, y) from line en */
        fun side(v: DoubleArray, en: SkEnt, x: Double, y: Double): Double {
            val u = d(v, en)
            return (u[0] * (y - v[py(en.a)]) - u[1] * (x - v[px(en.a)])) / len(u)
        }
        return when (c.kind) {
            SkCon.PARALLEL -> if (e == null || e2 == null) null else (vars(e) + vars(e2)) to { v: DoubleArray ->
                val u = d(v, e); val w = d(v, e2); (u[0] * w[1] - u[1] * w[0]) / (len(u) * len(w)) }
            SkCon.PERP -> if (e == null || e2 == null) null else (vars(e) + vars(e2)) to { v: DoubleArray ->
                val u = d(v, e); val w = d(v, e2); (u[0] * w[0] + u[1] * w[1]) / (len(u) * len(w)) }
            SkCon.EQUAL -> if (e == null || e2 == null) null else (vars(e) + vars(e2)) to { v: DoubleArray ->
                if (e.kind == SkKind.LINE) len(d(v, e)) - len(d(v, e2)) else rad(v, e) - rad(v, e2) }
            SkCon.TANGENT -> if (e == null || e2 == null) null else (vars(e) + vars(e2)) to { v: DoubleArray ->
                abs(side(v, e, v[px(e2.c)], v[py(e2.c)])) - rad(v, e2) }
            SkCon.ON -> if (e == null) null else (vars(e) + pv(c.p)) to { v: DoubleArray ->
                if (e.kind == SkKind.LINE) side(v, e, v[px(c.p)], v[py(c.p)])
                else hypot(v[px(c.p)] - v[px(e.c)], v[py(c.p)] - v[py(e.c)]) - rad(v, e) }
            SkCon.ANGLE -> if (e == null || e2 == null) null else (vars(e) + vars(e2)) to { v: DoubleArray ->
                val u = d(v, e); val w = d(v, e2)
                var a = atan2(u[0] * w[1] - u[1] * w[0], u[0] * w[0] + u[1] * w[1]) - Math.toRadians(c.v)
                while (a > PI) a -= 2 * PI
                while (a < -PI) a += 2 * PI
                a }
            SkCon.PLDIST -> if (e == null) null else (vars(e) + pv(c.p)) to { v: DoubleArray -> side(v, e, v[px(c.p)], v[py(c.p)]) - c.v }
            SkCon.CONCYC -> (pv(c.p) + pv(c.q) + pv(c.e2)) to { v: DoubleArray ->
                hypot(v[px(c.q)] - v[px(c.p)], v[py(c.q)] - v[py(c.p)]) - hypot(v[px(c.e2)] - v[px(c.p)], v[py(c.e2)] - v[py(c.p)]) }
            else -> null
        }
    }

    // ---------------------------------------------------------------- geometry of curves
    fun arcMid(e: SkEnt): DoubleArray {
        val c = xy(e.c); val a = xy(e.a)
        val t = atan2(a[1] - c[1], a[0] - c[0]) + sweep(c, a, xy(e.b)) / 2
        val r = dist(c, a)
        return doubleArrayOf(c[0] + r * cos(t), c[1] + r * sin(t))
    }

    /** Points along curve [e] (for drawing and picking). */
    fun tessellate(e: SkEnt): List<DoubleArray> = when (e.kind) {
        SkKind.LINE -> listOf(xy(e.a), xy(e.b))
        SkKind.CIRCLE -> { val c = xy(e.c); (0..48).map { val t = 2 * PI * it / 48; doubleArrayOf(c[0] + e.r * cos(t), c[1] + e.r * sin(t)) } }
        SkKind.ARC -> arcPoints(e, false)
    }

    private fun arcPoints(e: SkEnt, reverse: Boolean): List<DoubleArray> {
        val c = xy(e.c); val a = xy(e.a); val b = xy(e.b)
        val r = dist(c, a)
        val t0 = atan2(a[1] - c[1], a[0] - c[0])
        val sw = sweep(c, a, b)
        val k = max(4, (sw / (2 * PI) * 48).toInt())
        val l = (0..k).map { val t = t0 + sw * it / k; doubleArrayOf(c[0] + r * cos(t), c[1] + r * sin(t)) }.toMutableList()
        l[0] = a; l[l.lastIndex] = b
        return if (reverse) l.reversed() else l
    }

    /** Distance from (x, y) to curve [e]. */
    fun distanceTo(e: SkEnt, x: Double, y: Double): Double {
        val l = tessellate(e)
        var best = Double.MAX_VALUE
        for (i in 0 until l.size - 1) best = min(best, segDist(l[i], l[i + 1], x, y))
        return best
    }

    fun nearestPoint(x: Double, y: Double, tol: Double, exclude: Set<Int> = emptySet()): Int? =
        pts.filter { it.id !in exclude }.minByOrNull { hypot(it.x - x, it.y - y) }?.takeIf { hypot(it.x - x, it.y - y) <= tol }?.id

    fun nearestEnt(x: Double, y: Double, tol: Double, refs: Boolean = true): Int? =
        ents.filter { refs || !it.ref }.minByOrNull { distanceTo(it, x, y) }?.takeIf { distanceTo(it, x, y) <= tol }?.id

    // ---------------------------------------------------------------- profiles
    /** Closed loops: circles, and the faces enclosed by lines and arcs that meet at shared points. */
    fun loops(): List<SkLoop> {
        // reference lines make no profiles
        val ents = this.ents.filter { !it.ref }
        val out = ArrayList<SkLoop>()
        // components (points joined by curves), to tell nested loops from neighbouring ones
        val parent = HashMap<Int, Int>()
        fun find(a: Int): Int { var x = a; while (parent[x] != null && parent[x] != x) x = parent[x]!!; return x }
        fun union(a: Int, b: Int) { parent.putIfAbsent(a, a); parent.putIfAbsent(b, b); parent[find(a)] = find(b) }
        for (e in ents) when (e.kind) { SkKind.LINE, SkKind.ARC -> union(e.a, e.b); SkKind.CIRCLE -> union(e.c, e.c) }
        for (e in ents.filter { it.kind == SkKind.CIRCLE }) {
            out += SkLoop(emptyList(), e, tessellate(e).dropLast(1), 100000 + e.id)
        }
        // curves with both ends on other curves (dangling ones cut off)
        var edges = ents.filter { it.kind != SkKind.CIRCLE && it.a != it.b }
        while (true) {
            val deg = HashMap<Int, Int>()
            for (e in edges) { deg[e.a] = (deg[e.a] ?: 0) + 1; deg[e.b] = (deg[e.b] ?: 0) + 1 }
            val keep = edges.filter { (deg[it.a] ?: 0) >= 2 && (deg[it.b] ?: 0) >= 2 }
            if (keep.size == edges.size) break
            edges = keep
        }
        // half-edges with the direction they leave their start point
        class Half(val e: SkEnt, val rev: Boolean) {
            val from: Int get() = if (rev) e.b else e.a
            val to: Int get() = if (rev) e.a else e.b
        }
        fun angle(h: Half): Double {
            val f = xy(h.from)
            if (h.e.kind == SkKind.LINE) { val t = xy(h.to); return atan2(t[1] - f[1], t[0] - f[0]) }
            val c = xy(h.e.c)
            // tangent: counter-clockwise along the arc from a, clockwise from b
            return if (!h.rev) atan2(f[0] - c[0], -(f[1] - c[1])) else atan2(-(f[0] - c[0]), f[1] - c[1])
        }
        val halves = edges.flatMap { listOf(Half(it, false), Half(it, true)) }
        val outgoing = halves.groupBy { it.from }.mapValues { (_, l) -> l.sortedBy { angle(it) } }
        val used = HashSet<Half>()
        for (h0 in halves) {
            if (h0 in used) continue
            val cycle = ArrayList<Half>()
            var h = h0
            var guard = 0
            while (h !in used && guard++ < 10000) {
                used += h; cycle += h
                // next: the curve just clockwise from the way back, at the end point
                val around = outgoing[h.to] ?: break
                val back = around.indexOfFirst { it.e.id == h.e.id && it.rev != h.rev }
                h = around[(back - 1 + around.size) % around.size]
            }
            if (h != h0 || cycle.size < 2) continue
            val segs = cycle.map { SkSeg(it.from, it.to, if (it.e.kind == SkKind.ARC) it.e else null) }
            val poly = ArrayList<DoubleArray>()
            for (c in cycle) {
                val p = if (c.e.kind == SkKind.ARC) arcPoints(c.e, c.rev) else listOf(xy(c.from), xy(c.to))
                poly += p.dropLast(1)
            }
            val loop = SkLoop(segs, null, poly, find(cycle[0].from))
            if (loop.area > 1e-6) out += loop // bounded faces go counter-clockwise
        }
        return out
    }

    /** The profiles: each loop minus the loops of other shapes directly inside it. */
    fun regions(): List<SkRegion> {
        val ls = loops()
        fun inside(g: SkLoop, f: SkLoop) = g !== f && g.comp != f.comp && abs(g.area) < abs(f.area) && g.poly.all { f.contains(it[0], it[1]) }
        val depth = ls.associateWith { g -> ls.count { f -> inside(g, f) } }
        return ls.map { f ->
            val d = depth[f]!!
            SkRegion(f, ls.filter { g -> inside(g, f) && depth[g] == d + 1 }, d)
        }
    }

    /** Profiles to extrude: those holding a point of [sel], or by default the outer ones (and islands in their holes). */
    fun selectedRegions(all: List<SkRegion> = regions()): List<SkRegion> = all.filter { isSelected(it) }

    private fun isSelected(r: SkRegion): Boolean =
        sel.any { r.contains(it[0], it[1]) } || (r.depth % 2 == 0 && excl.none { r.contains(it[0], it[1]) })

    /** Chooses or leaves out the profile at (x, y). */
    fun toggleRegion(x: Double, y: Double): Sketch {
        val all = regions()
        val hit = all.filter { it.contains(x, y) }.minByOrNull { abs(it.outer.area) } ?: return this
        val p = hit.interiorPoint()
        return if (isSelected(hit)) {
            // left out: no longer forced in, and kept out if it would be in by default
            val s = copy(sel = sel.filter { !hit.contains(it[0], it[1]) })
            if (s.isSelected(hit)) s.copy(excl = s.excl + p) else s
        } else {
            val s = copy(excl = excl.filter { !hit.contains(it[0], it[1]) })
            if (s.isSelected(hit)) s else s.copy(sel = s.sel + p)
        }
    }

    /**
     * The chosen profiles for the geometry core: regions "/", loops "&" (outer first), parts ";" — a line from
     * "x,y", an arc from "x,y" through "mx,my", or a whole circle "c,cx,cy,r".
     */
    fun profText(): String = selectedRegions().joinToString("/") { r ->
        (listOf(r.outer) + r.holes).joinToString("&") { l -> loopText(l) }
    }

    private fun loopText(l: SkLoop): String {
        l.circle?.let { c -> val p = xy(c.c); return "c,${specNum(p[0])},${specNum(p[1])},${specNum(c.r)}" }
        return l.segs.joinToString(";") { s ->
            val p = xy(s.from)
            if (s.arc == null) "${specNum(p[0])},${specNum(p[1])}"
            else {
                val m = arcMid(s.arc)
                "${specNum(p[0])},${specNum(p[1])},${specNum(m[0])},${specNum(m[1])}"
            }
        }
    }

    /** Outlines of the chosen profiles (outer loops), for the face on top of the shape. */
    fun outlines(): List<List<DoubleArray>> = selectedRegions().map { it.outer.poly }

    /** The same sketch with exactly [chosen] (of [all]) as its profiles. */
    fun onlyRegions(chosen: List<SkRegion>, all: List<SkRegion> = regions()): Sketch =
        copy(sel = chosen.map { it.interiorPoint() }, excl = all.filter { r -> chosen.none { it === r } }.map { it.interiorPoint() })

    /** The same sketch moved by (dx, dy). */
    fun translated(dx: Double, dy: Double): Sketch = copy(
        pts = pts.map { it.copy(x = r6(it.x + dx), y = r6(it.y + dy)) },
        cons = cons.map { when (it.kind) { SkCon.FIXX -> it.copy(v = r6(it.v + dx)); SkCon.FIXY -> it.copy(v = r6(it.v + dy)); else -> it } },
        sel = sel.map { doubleArrayOf(it[0] + dx, it[1] + dy) },
        excl = excl.map { doubleArrayOf(it[0] + dx, it[1] + dy) },
    )

    // ---------------------------------------------------------------- storing
    fun encode(): String = buildString {
        append("v1\n")
        append("P:").append(pts.joinToString(";") { "${it.id},${specNum(it.x)},${specNum(it.y)}" + (if (it.fix) ",1" else "") + (if (it.fix && it.src.isNotEmpty()) ",${it.src}" else "") }).append('\n')
        append("E:").append(ents.joinToString(";") { "${it.id},${it.kind.ordinal},${it.a},${it.b},${it.c},${specNum(it.r)}" + (if (it.ref || it.txt) (if (it.ref) ",1" else ",0") else "") + (if (it.txt) ",${it.tg}" else "") }).append('\n')
        append("C:").append(cons.joinToString(";") { "${it.id},${it.kind.ordinal},${it.e},${it.p},${it.q},${specNum(it.v)},${it.e2}" + if (it.ref) ",1" else "" }).append('\n')
        append("S:").append(sel.joinToString(";") { "${specNum(it[0])},${specNum(it[1])}" }).append('\n')
        append("X:").append(excl.joinToString(";") { "${specNum(it[0])},${specNum(it[1])}" }).append('\n')
        append("N:").append(next)
        // 1.59 dimensions moved (only those still there)
        val moved = dimPos.filterKeys { dimGeom(it) != null }
        if (moved.isNotEmpty()) append("\nD:").append(moved.entries.joinToString(";") { (t, o) -> "${t.replace(":", "")},${specNum(o.first)},${specNum(o.second)}" })
    }

    companion object {
        fun decode(t: String): Sketch {
            val parts = t.lines().associate { l -> l.substringBefore(':') to l.substringAfter(':', "") }
            fun rows(k: String) = (parts[k] ?: "").split(';').filter { it.isNotBlank() }.map { it.split(',') }
            val pts = rows("P").map { SkPt(it[0].toInt(), it[1].toDouble(), it[2].toDouble(), fix = it.getOrNull(3) == "1", src = it.getOrNull(4) ?: "") }
            val ents = rows("E").map { SkEnt(it[0].toInt(), SkKind.entries[it[1].toInt()], it[2].toInt(), it[3].toInt(), it[4].toInt(), it[5].toDouble(),
                ref = it.getOrNull(6) == "1", tg = it.getOrNull(7)?.toIntOrNull() ?: 0) }
            val cons = rows("C").map { SkConstraint(it[0].toInt(), SkCon.entries[it[1].toInt()], it[2].toInt(), it[3].toInt(), it[4].toInt(),
                it[5].toDouble(), it.getOrNull(6)?.toIntOrNull() ?: -1, ref = it.getOrNull(7) == "1") }
            val sel = rows("S").map { doubleArrayOf(it[0].toDouble(), it[1].toDouble()) }
            val next = parts["N"]?.trim()?.toIntOrNull() ?: ((pts.map { it.id } + ents.map { it.id } + cons.map { it.id }).maxOrNull() ?: 0) + 1
            val excl = rows("X").map { doubleArrayOf(it[0].toDouble(), it[1].toDouble()) }
            val dimPos = rows("D").mapNotNull { r ->
                val t = r[0]; if (t.length < 2 || r.size < 3) return@mapNotNull null
                "${t[0]}:${t.substring(1)}" to (r[1].toDouble() to r[2].toDouble())
            }.toMap()
            return Sketch(pts, ents, cons, next, sel, excl, dimPos)
        }

        /** A closed polyline (free outlines of version 1.6) as lines. */
        /** Closed outlines (e.g. a shape's top face), each a loop of lines. */
        fun fromPolylines(ps: List<List<DoubleArray>>): Sketch {
            var s = Sketch()
            for (p0 in ps) {
                val p = if (p0.size > 1 && Math.hypot(p0[0][0] - p0.last()[0], p0[0][1] - p0.last()[1]) < 1e-9) p0.dropLast(1) else p0
                if (p.size < 3) continue
                val ids = p.map { q -> s.withPoint(q[0], q[1]).also { s = it.first }.second }
                for (i in ids.indices) s = s.addLine(ids[i], ids[(i + 1) % ids.size], false)
            }
            return s
        }

        fun fromPolyline(p: List<DoubleArray>): Sketch {
            var s = Sketch()
            val ids = p.map { q -> s.withPoint(q[0], q[1]).also { s = it.first }.second }
            for (i in ids.indices) s = s.addLine(ids[i], ids[(i + 1) % ids.size], false)
            return s
        }
    }
}

/** Constraints that no longer hold for a line that is trimmed or split. */
private val SPLIT_DROPS = setOf(SkCon.LENGTH, SkCon.MIDPT, SkCon.EQUAL)

// ---------------------------------------------------------------- helpers
private fun r6(v: Double): Double { val r = Math.round(v * 1e6) / 1e6; return if (abs(r) < 1e-12) 0.0 else r }
private fun dist(a: DoubleArray, b: DoubleArray) = hypot(b[0] - a[0], b[1] - a[1])

/** Counter-clockwise angle from a to b around c, in (0, 2π]. */
fun sweep(c: DoubleArray, a: DoubleArray, b: DoubleArray): Double {
    var s = atan2(b[1] - c[1], b[0] - c[0]) - atan2(a[1] - c[1], a[0] - c[0])
    while (s <= 1e-12) s += 2 * PI
    while (s > 2 * PI) s -= 2 * PI
    return s
}

fun circumcentre(a: DoubleArray, b: DoubleArray, c: DoubleArray): DoubleArray? {
    val d = 2 * (a[0] * (b[1] - c[1]) + b[0] * (c[1] - a[1]) + c[0] * (a[1] - b[1]))
    if (abs(d) < 1e-9) return null
    val a2 = a[0] * a[0] + a[1] * a[1]; val b2 = b[0] * b[0] + b[1] * b[1]; val c2 = c[0] * c[0] + c[1] * c[1]
    return doubleArrayOf((a2 * (b[1] - c[1]) + b2 * (c[1] - a[1]) + c2 * (a[1] - b[1])) / d,
        (a2 * (c[0] - b[0]) + b2 * (a[0] - c[0]) + c2 * (b[0] - a[0])) / d)
}

private fun segDist(a: DoubleArray, b: DoubleArray, x: Double, y: Double): Double {
    val dx = b[0] - a[0]; val dy = b[1] - a[1]
    val l2 = dx * dx + dy * dy
    val t = if (l2 < 1e-18) 0.0 else (((x - a[0]) * dx + (y - a[1]) * dy) / l2).coerceIn(0.0, 1.0)
    return hypot(a[0] + t * dx - x, a[1] + t * dy - y)
}

fun insidePoly(poly: List<DoubleArray>, x: Double, y: Double): Boolean {
    var c = false
    var j = poly.lastIndex
    for (i in poly.indices) {
        val a = poly[i]; val b = poly[j]
        if ((a[1] > y) != (b[1] > y) && x < (b[0] - a[0]) * (y - a[1]) / (b[1] - a[1]) + a[0]) c = !c
        j = i
    }
    return c
}

private fun crossings(poly: List<DoubleArray>, y: Double, out: MutableList<Double>) {
    var j = poly.lastIndex
    for (i in poly.indices) {
        val a = poly[i]; val b = poly[j]
        if ((a[1] > y) != (b[1] > y)) out += (b[0] - a[0]) * (y - a[1]) / (b[1] - a[1]) + a[0]
        j = i
    }
}

/** Solves a·y = r (Gaussian elimination); null if it has no solution. */
private fun solveLinear(a: Array<DoubleArray>, r: DoubleArray): DoubleArray? {
    val n = r.size
    val m = Array(n) { i -> a[i].copyOf() }
    val v = r.copyOf()
    for (col in 0 until n) {
        var piv = col
        for (i in col + 1 until n) if (abs(m[i][col]) > abs(m[piv][col])) piv = i
        if (abs(m[piv][col]) < 1e-14) continue
        val t = m[piv]; m[piv] = m[col]; m[col] = t
        val tv = v[piv]; v[piv] = v[col]; v[col] = tv
        for (i in 0 until n) if (i != col) {
            val f = m[i][col] / m[col][col]
            if (f == 0.0) continue
            for (k in col until n) m[i][k] -= f * m[col][k]
            v[i] -= f * v[col]
        }
    }
    return DoubleArray(n) { if (abs(m[it][it]) < 1e-14) 0.0 else v[it] / m[it][it] }
}

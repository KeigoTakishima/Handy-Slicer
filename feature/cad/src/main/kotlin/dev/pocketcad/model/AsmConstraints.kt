package dev.pocketcad.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * A face picked for a constraint, in its part's own frame: a plane ([kind] 1: a point on it and its outward normal)
 * or the axis of a cylinder ([kind] 2: a point on the axis, its direction, the radius).
 */
data class AsmGeo(
    val kind: Int, val o: List<Double>, val d: List<Double>, val r: Double = 0.0,
    /** 1.32: what was picked (0 a face, 1 a circular edge, 2 a straight edge) and where (the part's frame) */
    val sub: Int = 0, val at: List<Double>? = null,
) {
    val isPlane get() = kind == 1
    val isAxis get() = kind == 2
    /** What it is, for the person. */
    val name: String get() = when {
        sub == 1 -> "円のエッジ (半径 ${fmt(r)} mm)"
        sub == 2 -> "直線のエッジ"
        kind == 1 -> "平らな面"
        kind == 2 -> "円筒の面 (半径 ${fmt(r)} mm)"
        else -> "曲面"
    }
    fun toJson(): JSONObject = JSONObject().put("k", kind).put("o", JSONArray(o)).put("d", JSONArray(d)).put("r", r).put("s", sub)
        .apply { at?.let { put("at", JSONArray(it)) } }

    companion object {
        fun fromJson(o: JSONObject) = AsmGeo(o.getInt("k"), (0 until 3).map { o.getJSONArray("o").getDouble(it) },
            (0 until 3).map { o.getJSONArray("d").getDouble(it) }, o.optDouble("r", 0.0), o.optInt("s", 0),
            o.optJSONArray("at")?.let { a -> (0 until 3).map { a.getDouble(it) } })
    }
}

/**
 * アセンブリの拘束 (as Creo's): [a] (item id, face [ga]) stays, [b] (item id, face [gb]) is moved.
 *  - 一致 (coincident): faces against each other in one plane, or axes on one line;
 *  - 距離 (distance): faces against each other [value] mm apart;
 *  - 平行 (parallel): faces / axes parallel;
 *  - 法線 (normal): faces / axes at right angles;
 *  - 中心 (centered): round faces on one axis (concentric).
 */
data class AsmConstraint(
    val id: String = UUID.randomUUID().toString(),
    val type: String,
    val a: String, val ga: AsmGeo,
    val b: String, val gb: AsmGeo,
    val value: Double = 0.0,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("type", type).put("a", a).put("ga", ga.toJson())
        .put("b", b).put("gb", gb.toJson()).put("v", value)

    companion object {
        val TYPES = listOf("coincident" to "一致", "distance" to "距離", "parallel" to "平行", "normal" to "法線", "centered" to "中心")
        fun label(type: String) = TYPES.firstOrNull { it.first == type }?.second ?: type

        fun fromJson(o: JSONObject) = AsmConstraint(o.optString("id", UUID.randomUUID().toString()), o.getString("type"),
            o.getString("a"), AsmGeo.fromJson(o.getJSONObject("ga")), o.getString("b"), AsmGeo.fromJson(o.getJSONObject("gb")), o.optDouble("v", 0.0))

        /** Whether a constraint takes these faces: null if fine, else why not. */
        fun check(type: String, ga: AsmGeo, gb: AsmGeo): String? = when (type) {
            "coincident" -> if ((ga.isPlane && gb.isPlane) || (ga.isAxis && gb.isAxis)) null else "一致: 平らな面どうし、または円筒の面・円や直線のエッジどうしを選んでください"
            "distance" -> if (ga.isPlane && gb.isPlane) null else "距離: 平らな面どうしを選んでください"
            "parallel", "normal" -> if ((ga.isPlane || ga.isAxis) && (gb.isPlane || gb.isAxis)) null else "平らな面・円筒の面・エッジを選んでください"
            "centered" -> if (ga.isAxis && gb.isAxis) null else "中心: 円筒の面か円のエッジ (穴・軸) どうしを選んでください"
            else -> "不明な拘束です"
        }
    }
}

/** Places the items as the constraints say (each moving its [AsmConstraint.b] item), a few rounds for chains. */
object AsmSolver {
    private fun mul(m: DoubleArray, v: List<Double>, w: Double) = doubleArrayOf(
        m[0] * v[0] + m[1] * v[1] + m[2] * v[2] + m[3] * w,
        m[4] * v[0] + m[5] * v[1] + m[6] * v[2] + m[7] * w,
        m[8] * v[0] + m[9] * v[1] + m[10] * v[2] + m[11] * w,
    )
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun norm(a: DoubleArray): DoubleArray { val l = sqrt(dot(a, a)); return if (l < 1e-12) a else doubleArrayOf(a[0] / l, a[1] / l, a[2] / l) }
    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    private fun neg(a: DoubleArray) = doubleArrayOf(-a[0], -a[1], -a[2])
    private val I3 = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    /** The rotation (3 × 3 row-major) turning unit [u] onto unit [v] the shortest way. */
    fun rotation(u: DoubleArray, v: DoubleArray): DoubleArray {
        val c = dot(u, v).coerceIn(-1.0, 1.0)
        var ax = cross(u, v)
        if (sqrt(dot(ax, ax)) < 1e-9) {
            if (c > 0) return I3
            // half a turn about an axis across u
            ax = cross(u, if (abs(u[0]) < 0.9) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, 1.0, 0.0))
        }
        ax = norm(ax)
        val s = sqrt(1 - c * c); val t = 1 - c
        val x = ax[0]; val y = ax[1]; val z = ax[2]
        return doubleArrayOf(t * x * x + c, t * x * y - s * z, t * x * z + s * y,
            t * x * y + s * z, t * y * y + c, t * y * z - s * x,
            t * x * z - s * y, t * y * z + s * x, t * z * z + c)
    }

    /** [m] (3 × 4) turned by [r] about [pivot], then moved by [mv]. */
    private fun turned(m: DoubleArray, r: DoubleArray, pivot: DoubleArray, mv: DoubleArray): DoubleArray {
        val o = DoubleArray(12)
        val tp = doubleArrayOf(m[3] - pivot[0], m[7] - pivot[1], m[11] - pivot[2])
        for (i in 0 until 3) {
            for (j in 0 until 3) o[i * 4 + j] = r[i * 3] * m[j] + r[i * 3 + 1] * m[4 + j] + r[i * 3 + 2] * m[8 + j]
            o[i * 4 + 3] = r[i * 3] * tp[0] + r[i * 3 + 1] * tp[1] + r[i * 3 + 2] * tp[2] + pivot[i] + mv[i]
        }
        return o
    }

    /** [it] placed by matrix [m] (rotation Rz · Ry · Rx, angles in degrees, as [AsmItem.matrix]). */
    fun itemOf(it: AsmItem, m: DoubleArray): AsmItem {
        val ry = asin((-m[8]).coerceIn(-1.0, 1.0))
        val rx: Double; val rz: Double
        if (abs(cos(ry)) > 1e-6) { rx = atan2(m[9], m[10]); rz = atan2(m[4], m[0]) } else { rx = atan2(-m[6], m[5]); rz = 0.0 }
        // (+ 0.0: no "-0" shown)
        return it.copy(x = m[3] + 0.0, y = m[7] + 0.0, z = m[11] + 0.0, rx = Math.toDegrees(rx) + 0.0, ry = Math.toDegrees(ry) + 0.0, rz = Math.toDegrees(rz) + 0.0)
    }

    /** The move putting point [p] onto the line through [o] along unit [d] (across the line only). */
    private fun axisMove(o: DoubleArray, d: DoubleArray, p: DoubleArray): DoubleArray {
        val v = doubleArrayOf(p[0] - o[0], p[1] - o[1], p[2] - o[2])
        val k = dot(v, d)
        return doubleArrayOf(-(v[0] - k * d[0]), -(v[1] - k * d[1]), -(v[2] - k * d[2]))
    }

    /** The items with the constraints applied. */
    fun solve(items: List<AsmItem>, cs: List<AsmConstraint>): List<AsmItem> {
        if (cs.isEmpty()) return items
        val byId = items.associateBy { it.id }.toMutableMap()
        repeat(4) {
            for (c in cs) {
                val ia = byId[c.a] ?: continue
                val ib = byId[c.b] ?: continue
                if (ia.id == ib.id || AsmConstraint.check(c.type, c.ga, c.gb) != null) continue
                val ma = ia.matrix(); val mb = ib.matrix()
                val pa = mul(ma, c.ga.o, 1.0); val na = norm(mul(ma, c.ga.d, 0.0))
                val pb = mul(mb, c.gb.o, 1.0); val nb = norm(mul(mb, c.gb.d, 0.0))
                // the direction B's face / axis is to take
                val same = if (dot(na, nb) >= 0) na else neg(na)
                val target = when (c.type) {
                    "coincident", "distance" -> if (c.ga.isPlane) neg(na) else same  // faces against each other
                    "normal" -> {
                        val k = dot(nb, na)
                        val p = doubleArrayOf(nb[0] - k * na[0], nb[1] - k * na[1], nb[2] - k * na[2])
                        if (sqrt(dot(p, p)) < 1e-9) norm(cross(na, if (abs(na[0]) < 0.9) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, 1.0, 0.0))) else norm(p)
                    }
                    else -> same  // parallel, centered
                }
                var m2 = turned(mb, rotation(nb, target), pb, doubleArrayOf(0.0, 0.0, 0.0))
                val pb2 = mul(m2, c.gb.o, 1.0)
                // then moved: onto A's plane (at the distance) or onto A's axis
                val mv = when {
                    (c.type == "coincident" || c.type == "distance") && c.ga.isPlane -> {
                        val want = if (c.type == "distance") c.value else 0.0
                        val cur = dot(doubleArrayOf(pb2[0] - pa[0], pb2[1] - pa[1], pb2[2] - pa[2]), na)
                        doubleArrayOf(na[0] * (want - cur), na[1] * (want - cur), na[2] * (want - cur))
                    }
                    c.type == "coincident" || c.type == "centered" -> axisMove(pa, na, pb2)
                    else -> doubleArrayOf(0.0, 0.0, 0.0)
                }
                m2 = turned(m2, I3, pb2, mv)
                byId[ib.id] = itemOf(ib, m2)
            }
        }
        return items.map { byId[it.id] ?: it }
    }
}

package dev.pocketcad.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin

/**
 * One part placed in an assembly: the part (by id), moved by [x] [y] [z] (mm) after being turned by [rx], [ry],
 * [rz] (degrees, about X, then Y, then Z, through the part's origin).
 */
data class AsmItem(
    val id: String = UUID.randomUUID().toString(),
    val partId: String,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
    val rx: Double = 0.0,
    val ry: Double = 0.0,
    val rz: Double = 0.0,
) {
    /** The placement as a 3 × 4 row-major matrix (rotation | translation). */
    fun matrix(): DoubleArray {
        val a = Math.toRadians(rx); val b = Math.toRadians(ry); val c = Math.toRadians(rz)
        val ca = cos(a); val sa = sin(a); val cb = cos(b); val sb = sin(b); val cc = cos(c); val sc = sin(c)
        // R = Rz · Ry · Rx
        return doubleArrayOf(
            cc * cb, cc * sb * sa - sc * ca, cc * sb * ca + sc * sa, x,
            sc * cb, sc * sb * sa + cc * ca, sc * sb * ca - cc * sa, y,
            -sb, cb * sa, cb * ca, z,
        )
    }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("part", partId)
        .put("x", x).put("y", y).put("z", z).put("rx", rx).put("ry", ry).put("rz", rz)

    companion object {
        fun fromJson(o: JSONObject) = AsmItem(
            id = o.optString("id", UUID.randomUUID().toString()), partId = o.getString("part"),
            x = o.optDouble("x", 0.0), y = o.optDouble("y", 0.0), z = o.optDouble("z", 0.0),
            rx = o.optDouble("rx", 0.0), ry = o.optDouble("ry", 0.0), rz = o.optDouble("rz", 0.0),
        )
    }
}

/** An assembly: parts (saved on their own) placed together. */
data class Assembly(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val items: List<AsmItem> = emptyList(),
    val updated: Long = System.currentTimeMillis(),
    /** 拘束 (as Creo's): how the items are put together */
    val constraints: List<AsmConstraint> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("updated", updated)
        .put("kind", "assembly").put("items", JSONArray().apply { items.forEach { put(it.toJson()) } })
        .put("constraints", JSONArray().apply { constraints.forEach { put(it.toJson()) } })

    companion object {
        fun fromJson(o: JSONObject): Assembly {
            val a = o.optJSONArray("items") ?: JSONArray()
            return Assembly(
                id = o.getString("id"), name = o.optString("name", "アセンブリ"),
                items = (0 until a.length()).map { AsmItem.fromJson(a.getJSONObject(it)) },
                updated = o.optLong("updated", 0L),
                constraints = o.optJSONArray("constraints")?.let { c -> (0 until c.length()).map { AsmConstraint.fromJson(c.getJSONObject(it)) } } ?: emptyList(),
            )
        }
    }
}

/** 3 × 4 row-major placement applied to a point. */
fun applyMat(m: DoubleArray, x: Double, y: Double, z: Double) = doubleArrayOf(
    m[0] * x + m[1] * y + m[2] * z + m[3],
    m[4] * x + m[5] * y + m[6] * z + m[7],
    m[8] * x + m[9] * y + m[10] * z + m[11],
)

package dev.pocketcad.ui

import dev.pocketcad.model.DIR_KEY
import dev.pocketcad.model.FACE_KEY
import dev.pocketcad.model.Feature
import dev.pocketcad.model.GROUND
import dev.pocketcad.model.SK_KEY
import dev.pocketcad.model.Sketch
import dev.pocketcad.model.TopFace
import dev.pocketcad.model.topOutline

/** A button of the tool bar at the bottom of the editor: which feature it makes, and how. */
data class CadTool(val id: String, val label: String, val type: String) {
    /** Tools that change the whole part instead of putting a shape on a face. */
    val isModifier: Boolean get() = id in setOf("fillet", "chamfer", "shell")
    /** スケッチ: a face is chosen, then the sketch is drawn on it (a feature of its own, as in Fusion). */
    val isSketch: Boolean get() = id == "sketch"
    /** Tools whose shape is given by a profile ([isSketch] of older parts: the outline sketched first). */
    val usesProfile: Boolean get() = id == "extrude"
    /** 穴・直方体・円柱: put straight on a face, no sketch; size, position and height are changed afterwards. */
    val isQuick: Boolean get() = id in QUICK
}

private val QUICK = setOf("hole", "box", "cylinder")

/** Outline of 押し出し, and the feature type it becomes. */
enum class Profile(val label: String, val type: String) {
    RECT("四角", "box"),
    CIRCLE("円", "cylinder"),
    SLOT("スロット", "slot"),
    POLYGON("多角形", "polygon"),
    SKETCH("スケッチ", "sketch");

    companion object {
        fun of(f: Feature): Profile? = entries.firstOrNull { it.type == f.type }
    }
}

/** What 押し出し does with the part, named as in Fusion: 結合 (add), 切り取り (cut), 交差 (keep the common part). */
val OPERATIONS = listOf("add" to "結合", "sub" to "切り取り", "int" to "交差")

object CadTools {
    val all = listOf(
        CadTool("sketch", "スケッチ", "sk"),
        CadTool("extrude", "押し出し", "sketch"),
        CadTool("hole", "穴", "cylinder"),
        CadTool("box", "直方体", "box"),
        CadTool("cylinder", "円柱", "cylinder"),
        CadTool("revolve", "回転", "revolve"),
        CadTool("sweep", "スイープ", "sweep"),
        CadTool("tube", "パイプ", "tube"),
        CadTool("cone", "円錐", "cone"),
        CadTool("sphere", "球", "sphere"),
        CadTool("torus", "トーラス", "torus"),
        CadTool("pattern", "パターン", "pattern"),
        CadTool("fillet", "丸め", "fillet"),
        CadTool("chamfer", "面取り", "chamfer"),
        CadTool("shell", "中空化", "shell"),
        CadTool("import", "読み込み", "import"),
        CadTool("measure", "計測", "measure"),
    )

    /**
     * 1.43: the tools on the tool bar. 穴・直方体・円柱・パイプ・円錐・球・トーラス are not offered any more (shapes are
     * sketched and extruded); features made with them in older parts are still shown and changed as before.
     */
    private val hidden = setOf("hole", "box", "cylinder", "tube", "cone", "sphere", "torus")
    val toolbar = all.filter { it.id !in hidden }

    fun byId(id: String) = all.first { it.id == id }

    /** Tool a feature is edited with (for the title of the tool screen). */
    fun forFeature(f: Feature): CadTool = when {
        f.type == "sk" -> byId("sketch")
        f.type == "hole" -> byId("extrude") // holes of older parts
        f.type == "box" -> byId("box")
        f.type == "cylinder" -> byId(if (f.s("op") == "sub") "hole" else "cylinder")
        Profile.of(f) != null -> byId("extrude")
        else -> all.firstOrNull { it.type == f.type } ?: byId("extrude")
    }

    /** "押し出し (円)", "押し出し (スケッチ・切り取り)": the tool, the outline and the operation if not 結合. */
    fun nameOf(f: Feature): String {
        val t = forFeature(f)
        if (f.type == "sk") return "スケッチ"
        if (f.type == "pattern") return if (f.isCircular) "パターン (円形)" else "パターン (直線)"
        if (f.isLinked) {
            val op = OPERATIONS.firstOrNull { it.first == f.s("op") && it.first != "add" }?.second
            return if (op != null) "${t.label} ($op)" else t.label
        }
        if (t.isQuick) {
            // a 穴 says nothing more; a 直方体 / 円柱 its operation if not 結合
            val op = OPERATIONS.firstOrNull { it.first == f.s("op") && it.first != "add" }?.second
            return if (op != null && t.id != "hole") "${t.label} ($op)" else t.label
        }
        val p = Profile.of(f) ?: return if (f.type == "hole") "${t.label} (穴)" else t.label
        val op = OPERATIONS.firstOrNull { it.first == f.s("op") && it.first != "add" }?.second
        return "${t.label} (${p.label}${if (op != null) "・$op" else ""})"
    }

    /**
     * The feature [t] makes on [face], centred at [at] (x, y) or at the face's centre, with the outline
     * [profile] ([sketch]: the full sketch, in world X/Y) and operation [op]. It is fixed to the face: added
     * shapes go up from it, cuts down into it (the round one through to the XY plane) — or up, on the XY plane.
     */
    fun newFeature(
        t: CadTool, face: TopFace?, at: DoubleArray? = null,
        profile: Profile = Profile.RECT, sketch: Sketch? = null, op: String = "add",
        /** Depth of a 穴 (through the part from [at]); null = a default. */
        depth: Double? = null,
    ): Feature {
        // 丸め / 面取り: the edges are picked in the 3D view (none yet)
        // (中空化: the faces left open, picked in the 3D view too)
        if (t.isModifier) return Feature.create(t.type, strs = if (t.type == "shell") mapOf(dev.pocketcad.model.SFACES_KEY to "") else mapOf(dev.pocketcad.model.EDGES_KEY to ""))
        // the face's centre in its own X/Y
        val c = face?.let { it.plane.toLocal(it.centre) }
        var x = rnd(at?.get(0) ?: c?.get(0) ?: 0.0)
        var y = rnd(at?.get(1) ?: c?.get(1) ?: 0.0)
        if (t.isQuick) {
            val ground = face == null || face.id == GROUND
            val num = when (t.id) {
                "box" -> mapOf("w" to 20.0, "d" to 20.0, "h" to 10.0)
                "cylinder" -> mapOf("dia" to 20.0, "h" to 10.0)
                else -> mapOf("dia" to 5.0, "h" to rnd(depth ?: 10.0).coerceAtLeast(0.1))
            }
            val hole = t.id == "hole"
            // a 穴 goes into the face (from the XY plane: up into the part), the others stand on it
            val dir = if (hole && !ground) "down" else "up"
            val f = Feature.create(t.type, mapOf("x" to x, "y" to y) + num, mapOf("op" to (if (hole) "sub" else "add"), DIR_KEY to dir))
            return f.copy(str = f.str + (FACE_KEY to (face?.id ?: GROUND)))
        }
        val fz = face?.z ?: 0.0
        val cut = op == "sub"
        val ground = face == null || face.id == GROUND
        // depth of a cut: through for the round one, otherwise up to 5 mm; 5 mm up from the XY plane
        val depth = if (ground) 5.0 else if (profile == Profile.CIRCLE) fz else minOf(5.0, fz)
        val h = if (cut) depth else 10.0
        val extra = HashMap<String, String>()
        extra["op"] = op
        if (cut && ground) extra[DIR_KEY] = "up"
        val num: Map<String, Double> = when {
            !t.usesProfile -> emptyMap()
            profile == Profile.RECT -> if (cut) mapOf("w" to 10.0, "d" to 10.0) else if (ground) mapOf("w" to 40.0, "d" to 20.0) else mapOf("w" to 20.0, "d" to 20.0)
            profile == Profile.CIRCLE -> mapOf("dia" to if (cut) 5.0 else 20.0)
            profile == Profile.SLOT -> if (cut) mapOf("l" to 15.0, "w" to 5.0) else mapOf("l" to 30.0, "w" to 10.0)
            profile == Profile.POLYGON -> mapOf("sides" to 6.0, "dia" to if (cut) 10.0 else 20.0)
            else -> {
                // the sketch is kept around the middle of its profiles, which becomes the shape's position
                val sk = sketch ?: Sketch()
                val pts = sk.outlines().flatten().ifEmpty { sk.pts.map { doubleArrayOf(it.x, it.y) } }
                if (pts.isNotEmpty()) {
                    x = rnd((pts.minOf { it[0] } + pts.maxOf { it[0] }) / 2)
                    y = rnd((pts.minOf { it[1] } + pts.maxOf { it[1] }) / 2)
                }
                extra[SK_KEY] = sk.translated(-x, -y).encode()
                emptyMap()
            }
        } + (if (t.usesProfile) mapOf("h" to h) else emptyMap())
        val type = if (t.usesProfile) profile.type else t.type
        val f = Feature.create(type, mapOf("x" to x, "y" to y) + num, if (t.usesProfile) extra else emptyMap())
        return f.copy(str = f.str + (FACE_KEY to (face?.id ?: GROUND)))
    }

    /** Outline of [profile] as [newFeature] would make it at [at], in world X/Y (for the preview). */
    fun previewOutline(t: CadTool, face: TopFace?, at: DoubleArray, profile: Profile, op: String): List<DoubleArray> {
        if (profile == Profile.SKETCH) return emptyList()
        val f = newFeature(t, face, at, profile, null, op)
        val o = f.topOutline() ?: return emptyList()
        return o.map { doubleArrayOf(it[0] + f.n("x"), it[1] + f.n("y")) }
    }

    private fun rnd(v: Double) = Math.round(v * 10.0) / 10.0
}

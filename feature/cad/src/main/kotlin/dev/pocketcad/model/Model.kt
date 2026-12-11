package dev.pocketcad.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToLong

enum class ParamKind { LENGTH, ANGLE, COUNT }

data class ParamDef(
    val key: String,
    val label: String,
    val default: Double,
    val kind: ParamKind = ParamKind.LENGTH,
    val min: Double? = null,
    val hint: String? = null,
)

data class ChoiceDef(
    val key: String,
    val label: String,
    val options: List<Pair<String, String>>, // value to label
    val default: String,
)

data class ParamGroup(val title: String, val params: List<ParamDef>)

data class FeatureType(
    val id: String,
    val label: String,
    val groups: List<ParamGroup>,
    val choices: List<ChoiceDef> = emptyList(),
) {
    val params: List<ParamDef> get() = groups.flatMap { it.params }
    fun param(key: String) = params.firstOrNull { it.key == key }
}

object FeatureTypes {
    private val opChoice = ChoiceDef(
        "op", "操作",
        listOf("add" to "結合", "sub" to "切り取り", "int" to "交差"), "add",
    )
    /** 1.39: where a 押し出し ends: its distance, a face of the part (面まで), or through all of it (全貫通, cuts) */
    private val endChoice = ChoiceDef(
        "end", "終端",
        listOf("dist" to "距離", "face" to "面まで", "all" to "全貫通"), "dist",
    )
    private fun placement() = ParamGroup(
        "位置・回転",
        listOf(
            ParamDef("x", "X 位置", 0.0), ParamDef("y", "Y 位置", 0.0), ParamDef("z", "Z 位置", 0.0),
            ParamDef("rx", "X 軸回転", 0.0, ParamKind.ANGLE),
            ParamDef("ry", "Y 軸回転", 0.0, ParamKind.ANGLE),
            ParamDef("rz", "Z 軸回転", 0.0, ParamKind.ANGLE),
        ),
    )
    private fun pattern(a: String, b: String) = ParamGroup(
        "パターン (繰り返し)",
        listOf(
            ParamDef("na", "$a 方向の数", 1.0, ParamKind.COUNT, 1.0),
            ParamDef("pa", "$a 方向の間隔", 10.0),
            ParamDef("nb", "$b 方向の数", 1.0, ParamKind.COUNT, 1.0),
            ParamDef("pb", "$b 方向の間隔", 10.0),
        ),
    )
    private fun dims(vararg p: ParamDef) = ParamGroup("寸法", p.toList())
    private fun len(key: String, label: String, def: Double, min: Double = 0.01) =
        ParamDef(key, label, def, ParamKind.LENGTH, min)

    private val edgeSel = ChoiceDef(
        "sel", "対象の辺",
        listOf(
            "vertical" to "縦の辺", "top" to "上面の辺", "bottom" to "底面の辺",
            "topbottom" to "上面+底面", "circle" to "円形の辺", "all" to "すべて",
        ),
        "vertical",
    )

    val all: List<FeatureType> = listOf(
        FeatureType("box", "直方体",
            listOf(dims(len("w", "幅 (X)", 40.0), len("d", "奥行 (Y)", 20.0), len("h", "高さ (Z)", 10.0)),
                placement(), pattern("X", "Y")), listOf(opChoice)),
        FeatureType("cylinder", "円柱",
            listOf(dims(len("dia", "直径", 20.0), len("h", "高さ", 10.0)), placement(), pattern("X", "Y")),
            listOf(opChoice)),
        FeatureType("tube", "パイプ",
            listOf(dims(len("od", "外径", 20.0), len("id", "内径", 14.0, 0.0), len("h", "高さ", 10.0)),
                placement(), pattern("X", "Y")), listOf(opChoice)),
        FeatureType("sphere", "球",
            listOf(dims(len("dia", "直径", 20.0)), placement(), pattern("X", "Y")), listOf(opChoice)),
        FeatureType("cone", "円錐",
            listOf(dims(len("d1", "下の直径", 20.0, 0.0), len("d2", "上の直径", 0.0, 0.0), len("h", "高さ", 20.0)),
                placement(), pattern("X", "Y")), listOf(opChoice)),
        FeatureType("torus", "トーラス",
            listOf(dims(len("dmaj", "中心径", 30.0), len("dmin", "太さ", 6.0)), placement(), pattern("X", "Y")),
            listOf(opChoice)),
        FeatureType("polygon", "多角柱",
            listOf(dims(ParamDef("sides", "辺の数", 6.0, ParamKind.COUNT, 3.0), len("dia", "外接円の直径", 20.0),
                len("h", "高さ", 10.0)), placement(), pattern("X", "Y")), listOf(opChoice)),
        FeatureType("slot", "長穴形状",
            listOf(dims(len("l", "長さ (X)", 30.0), len("w", "幅 (Y)", 10.0), len("h", "高さ", 5.0)),
                placement(), pattern("X", "Y")), listOf(opChoice)),
        // a sketch on a face (no solid of its own): curves whose closed profiles 押し出し turns into shapes
        FeatureType("sk", "スケッチ", listOf(ParamGroup("スケッチ", emptyList()))),
        // profiles of a sketch turned about an axis in the sketch plane
        FeatureType("revolve", "回転",
            listOf(dims(ParamDef("ang", "角度", 360.0, ParamKind.ANGLE, 1.0)), placement(), pattern("X", "Y")), listOf(opChoice)),
        // 1.60: from the profiles of one sketch (入口) to those of another (出口) along an S curve made from the two
        // (it leaves and reaches each square to its sketch; S字の強さ = how far, in % of the distance between them)
        FeatureType("sweep", "スイープ",
            listOf(ParamGroup("スイープ", listOf(ParamDef("s", "S字の強さ (%)", 50.0, ParamKind.COUNT, 0.0)))), listOf(opChoice)),
        FeatureType("sketch", "スケッチ形状",
            listOf(dims(len("h", "高さ", 10.0)), placement(), pattern("X", "Y")), listOf(opChoice, endChoice)),
        FeatureType("hole", "穴",
            listOf(
                ParamGroup("穴", listOf(
                    len("dia", "穴径", 3.2),
                    ParamDef("depth", "深さ (0=貫通)", 0.0, ParamKind.LENGTH, 0.0),
                    ParamDef("cbd", "座ぐり径 (0=なし)", 0.0, ParamKind.LENGTH, 0.0),
                    ParamDef("cbh", "座ぐり深さ", 0.0, ParamKind.LENGTH, 0.0),
                )),
                ParamGroup("位置", listOf(ParamDef("a", "位置 1", 0.0), ParamDef("b", "位置 2", 0.0))),
                pattern("位置1", "位置2"),
            ),
            listOf(ChoiceDef("axis", "穴の向き",
                listOf("z" to "上から (Z)", "x" to "右から (X)", "y" to "奥から (Y)"), "z"))),
        FeatureType("fillet", "フィレット (丸め)",
            listOf(dims(len("r", "半径", 2.0))), listOf(edgeSel)),
        FeatureType("chamfer", "面取り",
            listOf(dims(len("r", "面取り量", 1.0), ParamDef("ang", "角度", 45.0, ParamKind.ANGLE, 1.0))),
            listOf(edgeSel, ChoiceDef("side", "距離を測る面", listOf("a" to "面 A", "b" to "面 B"), "a"))),
        // copies of other features (shapes, 押し出し, holes) in a row / grid or around an axis
        FeatureType("pattern", "パターン",
            listOf(ParamGroup("パターン", listOf(
                ParamDef("n1", "方向 1 の数", 3.0, ParamKind.COUNT, 1.0),
                ParamDef("d1", "方向 1 の間隔", 20.0),
                ParamDef("n2", "方向 2 の数", 1.0, ParamKind.COUNT, 1.0),
                ParamDef("d2", "方向 2 の間隔", 20.0),
                ParamDef("n", "数", 6.0, ParamKind.COUNT, 1.0),
                ParamDef("ang", "角度", 360.0, ParamKind.ANGLE, 1.0),
                ParamDef("ca", "中心 1", 0.0),
                ParamDef("cb", "中心 2", 0.0),
            ))),
            listOf(
                ChoiceDef("kind", "種類", listOf("lin" to "直線 (矩形)", "circ" to "円形"), "lin"),
                ChoiceDef("dir1", "方向 1", listOf("x" to "X", "y" to "Y", "z" to "Z"), "x"),
                ChoiceDef("dir2", "方向 2", listOf("x" to "X", "y" to "Y", "z" to "Z"), "y"),
                ChoiceDef("axis", "軸", listOf("z" to "Z 軸", "x" to "X 軸", "y" to "Y 軸"), "z"),
            )),
        // a STEP / STL file (copied into the app): centred on the Z axis, standing on the XY plane
        FeatureType("import", "読み込み",
            listOf(ParamGroup("倍率", listOf(ParamDef("scale", "倍率 (%)", 100.0, ParamKind.COUNT, 1.0))), placement()),
            listOf(opChoice)),
        FeatureType("shell", "シェル (中空化)",
            listOf(dims(len("t", "肉厚", 2.0))),
            listOf(ChoiceDef("open", "開口面", listOf("top" to "上面", "bottom" to "底面"), "top"))),
    )

    fun byId(id: String): FeatureType = all.first { it.id == id }

    /** Explains what "位置 1 / 位置 2" mean for the chosen hole axis. */
    fun holeAxisHint(axis: String): String = when (axis) {
        "x" -> "位置1 = Y, 位置2 = Z (右側 +X の面から開ける)"
        "y" -> "位置1 = X, 位置2 = Z (奥側 +Y の面から開ける)"
        else -> "位置1 = X, 位置2 = Y (上面から開ける)"
    }
}

data class Feature(
    val id: String = UUID.randomUUID().toString(),
    val type: String,
    val num: Map<String, Double>,
    val str: Map<String, String>,
    val enabled: Boolean = true,
) {
    val def: FeatureType get() = FeatureTypes.byId(type)

    fun n(key: String): Double = num[key] ?: def.param(key)?.default ?: 0.0
    fun s(key: String): String = str[key] ?: def.choices.firstOrNull { it.key == key }?.default ?: ""

    fun summary(): String {
        val t = def
        if (type == "pattern") {
            val n = patternSources().size
            return if (isCircular) "円形 ${fmt(n("n"), 0)} 個・${fmt(n("ang"))}°・対象 $n"
            else "直線 ${fmt(n("n1"), 0)} × ${fmt(n("n2"), 0)}・間隔 ${fmt(n("d1"))} / ${fmt(n("d2"))} mm・対象 $n"
        }
        if (type == "import") return "${str[IMPORT_NAME_KEY] ?: "ファイル"}・${fmt(n("scale"), 0)}%" + when (s("op")) { "sub" -> " [削除]"; "int" -> " [共通]"; else -> "" }
        if (type == "sk") {
            val sk = sketch() ?: return "スケッチ"
            val n = sk.ents.filter { !it.ref }.groupingBy { it.kind }.eachCount()
            return "線 ${n[SkKind.LINE] ?: 0}・円 ${n[SkKind.CIRCLE] ?: 0}・円弧 ${n[SkKind.ARC] ?: 0}・プロファイル ${sk.regions().size}"
        }
        if (isLinked) {
            val op = when (s("op")) { "sub" -> "・切り取り"; "int" -> "・交差"; else -> "" }
            if (type == "sweep") return "S字 ${fmt(n("s"), 0)}%$op"
            return if (type == "revolve") "角度 ${fmt(n("ang"))}°$op" else "距離 ${fmt(shown("h"))} mm$op"
        }
        val main = t.groups.first().params.take(3).joinToString(" × ") { fmt(n(it.key)) }
        val op = when (s("op")) { "sub" -> " [削除]"; "int" -> " [共通]"; else -> "" }
        return "${t.label} $main$op"
    }

    /** パターン: around an axis (円形) rather than in a row / grid (直線). */
    val isCircular: Boolean get() = type == "pattern" && s("kind") == "circ"

    /** Ids of the features a パターン copies. */
    fun patternSources(): List<String> = (str[SRC_KEY] ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }

    /** Values of a パターン that belong to its kind (直線: counts and spacings; 円形: count, angle, centre). */
    fun paramShown(key: String): Boolean = when {
        type != "pattern" -> true
        key in setOf("n1", "d1", "n2", "d2") -> !isCircular
        key in setOf("ca", "cb") -> isCircular && (str[CREF_KEY] ?: "").isEmpty()
        else -> isCircular
    }

    /** 中空化 with faces picked in the 3D view: (feature id, face number) of each open face. */
    fun shellFaces(): List<Pair<String, Int>> = (str[SFACES_KEY] ?: "").split(';').mapNotNull { q ->
        val id = q.substringBeforeLast(':', ""); val k = q.substringAfterLast(':').toIntOrNull()
        if (id.isEmpty() || k == null) null else id to k
    }

    /** Choices of a パターン that belong to its kind (the axis only around a centre picked by its values). */
    fun choiceShown(key: String): Boolean = when {
        // 中空化 whose faces are picked in the 3D view: no 開口面 choice
        key == "open" -> !str.containsKey(SFACES_KEY)
        // 終端: a 押し出し on a face
        key == "end" -> onFace && hasPlacement
        type != "pattern" -> true
        key == "dir1" || key == "dir2" -> !isCircular
        key == "axis" -> isCircular && (str[CREF_KEY] ?: "").isEmpty()
        else -> true
    }

    /** Id of the feature whose reference point this feature's position is measured from ("" = origin). */
    val refId: String get() = str[REF_KEY] ?: ""

    /** Primitives have an X/Y/Z placement; holes are placed by two coordinates on the hole axis' plane. */
    val hasPlacement: Boolean get() = def.param("x") != null && def.param("z") != null
    val isPositioned: Boolean get() = hasPlacement || type == "hole"
    /** Shapes whose reference point is the centre of a circle (base circle, hole, sphere/torus centre). */
    val isRound: Boolean get() = type in ROUND_TYPES

    /**
     * Placement face, fixed when the feature is made with a tool: [GROUND] = the XY plane at Z 0, otherwise
     * the id of the feature whose top face it stands on ("" = free, as in parts from older versions).
     */
    val faceId: String get() = str[FACE_KEY] ?: ""
    val onFace: Boolean get() = faceId.isNotEmpty()

    /** The fixed plane the feature is on (a flat face picked on the part), or null; x, y, z are then along it. */
    val plane: Plane? get() = if (faceId.startsWith(PLANE_PREFIX)) Plane.decode(faceId) else null

    /**
     * Which way the shape goes from its placement face: up (stands on it) or down (into it). Without a stored
     * choice added shapes go up and cuts go down, as in parts from older versions.
     */
    val goesDown: Boolean get() = when (str[DIR_KEY]) {
        "down" -> true
        "up", "sym" -> false
        // a cut goes into the face it is on; on the XY plane that is upward, into the part from below
        else -> s("op") == "sub" && faceId != GROUND
    }

    /** Half on each side of the placement face (対称). */
    val symmetric: Boolean get() = str[DIR_KEY] == "sym"

    /** How far below its face the shape starts: its height when going down, half of it when symmetric. */
    fun belowFace(): Double = if (symmetric) n("h") / 2 else if (goesDown) n("h") else 0.0

    /** A 押し出し of profiles of a sketch feature ([SKREF_KEY]); its outline and position follow that sketch. */
    val isLinked: Boolean get() = (type == "sketch" || type == "revolve" || type == "sweep") && str[SKREF_KEY] != null

    /**
     * The height is shown and changed with a sign instead of up / down: negative goes down from the face
     * (except 対称, where it is the whole height).
     */
    val signedH: Boolean get() = onFace && hasPlacement && def.param("h") != null && !symmetric

    /** Value [key] as shown: the height negative when it goes down from the face (see [signedH]). */
    fun shown(key: String): Double = if (key == "h" && signedH && goesDown) -n("h") else n(key)

    /** Points inside the profiles of the linked sketch that are extruded (world X/Y). */
    fun profilePoints(): List<DoubleArray> = parsePoints(str[PSEL_KEY] ?: "")

    /** Outline of a free sketch of version 1.6 in the feature's own X/Y, around its reference point. */
    fun sketchPoints(): List<DoubleArray> = parsePoints(str[PTS_KEY] ?: "")

    /** The sketch of a sketched shape, in its own X/Y (around its reference point). */
    fun sketch(): Sketch? = if (type != "sketch" && type != "sk" && type != "revolve" && type != "sweep") null
    else str[SK_KEY]?.let { runCatching { Sketch.decode(it) }.getOrNull() }
        ?: sketchPoints().takeIf { it.size >= 3 }?.let { Sketch.fromPolyline(it) }

    /** Outer outlines of the profiles a sketched shape extrudes, in its own X/Y. */
    fun sketchParts(): List<List<DoubleArray>> =
        if (str[SK_KEY] != null) sketch()?.outlines().orEmpty() else listOfNotNull(sketchPoints().takeIf { it.size >= 3 })

    /** Values the placement face fixes: the height (Z) and the tilt off the face (X/Y rotation). */
    fun lockedKeys(): Set<String> = when {
        // a 押し出し sits where its sketch is: moving it means changing the sketch
        isLinked -> setOf("x", "y", "z", "rx", "ry", "rz")
        onFace && hasPlacement -> setOf("z", "rx", "ry")
        else -> emptySet()
    }

    /** Position keys that can be changed: on a face only the two directions along it. */
    fun movableAxes(): Map<String, Int> = positionAxes() - lockedKeys()

    /** Height of the top face above the reference point, for shapes that have one. */
    fun topOffset(): Double? = when (type) {
        "box", "cylinder", "tube", "cone", "polygon", "slot", "sketch" -> n("h")
        "sphere" -> n("dia") / 2
        "torus" -> n("dmin") / 2
        else -> null
    }

    /** Position keys of this feature and the world axis (0=X, 1=Y, 2=Z) each one runs along. */
    fun positionAxes(): Map<String, Int> = when {
        hasPlacement -> mapOf("x" to 0, "y" to 1, "z" to 2)
        type == "hole" -> holeAxes(s("axis")).let { (a, b) -> mapOf("a" to a, "b" to b) }
        else -> emptyMap()
    }

    /** World axis a parameter moves along when dragged in the 3D view, or null if it has none. */
    fun dragAxis(key: String): Int? {
        if (plane != null) return null // its axes are not the world's
        positionAxes()[key]?.let { return it }
        if (type == "hole") return null
        return when (key) {
            "w" -> if (type == "slot") 1 else 0
            "l" -> 0
            "d" -> if (type == "box") 1 else null
            "h" -> 2
            else -> null
        }
    }

    fun toSpecLine(offset: Map<String, Double> = emptyMap(), extra: String = ""): String {
        // a sketch makes no solid: the core skips it (kept in the spec so feature numbers line up)
        if (type == "sk") return "sk|enabled=0"
        val sb = StringBuilder(type)
        sb.append("|enabled=").append(if (enabled) 1 else 0)
        // on a fixed plane the position and turn are along it: the core gets them in world axes
        val world = HashMap<String, Double>()
        plane?.let { pl ->
            val w = pl.toWorld(n("x"), n("y"), n("z"))
            val a = pl.worldAngles(doubleArrayOf(n("rx"), n("ry"), n("rz")))
            world += mapOf("x" to w[0], "y" to w[1], "z" to w[2], "rx" to a[0], "ry" to a[1], "rz" to a[2])
        }
        for (p in def.params) sb.append('|').append(p.key).append('=').append(specNum(world[p.key] ?: (n(p.key) + (offset[p.key] ?: 0.0))))
        for (c in def.choices) sb.append('|').append(c.key).append('=').append(s(c.key))
        str[EDGES_KEY]?.let { sb.append("|edges=").append(it) }
        if (type == "revolve") {
            sb.append("|prof=").append(sketch()?.profText() ?: "").append("|axis=").append(str[AXIS_KEY] ?: "")
            if (str[FLIP_KEY] == "1") sb.append("|flip=rev")
        }
        if (type == "sweep") {
            // the profiles of 入口 and 出口, each in its sketch's X/Y with its plane (world)
            val exit = str[SK2_KEY]?.let { runCatching { Sketch.decode(it) }.getOrNull() }
            sb.append("|prof=").append(sketch()?.profText() ?: "").append("|spl=").append((str[SPL_KEY] ?: "").removePrefix(PLANE_PREFIX))
                .append("|prof2=").append(exit?.profText() ?: "").append("|spl2=").append((str[SPL2_KEY] ?: "").removePrefix(PLANE_PREFIX))
        }
        if (type == "import") sb.append("|file=").append(ImportFiles.path(str[IMPORT_FILE_KEY] ?: ""))
        if (type == "sketch") {
            // 1.39 終端: the way it goes and, for 面まで, the face (world point and normal)
            sb.append("|edir=").append(if (symmetric) "sym" else if (goesDown) "down" else "up")
            str[UPTO_KEY]?.let { if (s("end") == "face") sb.append("|upto=").append(it) }
            val sk = str[SK_KEY]
            if (sk != null) sb.append("|prof=").append(sketch()?.profText() ?: "")
            else sb.append('|').append(PTS_KEY).append('=').append(str[PTS_KEY] ?: "")
        }
        sb.append(extra)
        return sb.toString()
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("type", type)
        put("enabled", enabled)
        put("num", JSONObject().apply { num.forEach { (k, v) -> put(k, v) } })
        put("str", JSONObject().apply { str.forEach { (k, v) -> put(k, v) } })
    }

    companion object {
        fun create(type: String, overrides: Map<String, Double> = emptyMap(), strs: Map<String, String> = emptyMap()): Feature {
            val t = FeatureTypes.byId(type)
            val num = t.params.associate { it.key to it.default } + overrides
            val str = t.choices.associate { it.key to it.default } + strs
            return Feature(type = type, num = num, str = str)
        }

        fun fromJson(o: JSONObject): Feature {
            val num = mutableMapOf<String, Double>()
            o.optJSONObject("num")?.let { n -> n.keys().forEach { k -> num[k] = n.getDouble(k) } }
            val str = mutableMapOf<String, String>()
            o.optJSONObject("str")?.let { s -> s.keys().forEach { k -> str[k] = s.getString(k) } }
            return Feature(
                id = o.optString("id", UUID.randomUUID().toString()),
                type = o.getString("type"), num = num, str = str,
                enabled = o.optBoolean("enabled", true),
            )
        }
    }
}

data class Project(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val features: List<Feature>,
    val updated: Long = System.currentTimeMillis(),
) {
    /** Spec for the geometry core: positions measured from a feature are turned into absolute ones here. */
    fun toSpec(): String {
        val q = linked().placed()
        return q.features.indices.joinToString("\n") { i ->
            val f = q.features[i]
            val o = q.refOrigin(i)
            val extra = when {
                f.type == "pattern" -> q.patternSpec(i)
                // 中空化: its open faces as "face k of feature j"
                f.str.containsKey(SFACES_KEY) -> "|faces=@" + f.shellFaces().mapNotNull { (id, k) ->
                    q.indexOfId(id).takeIf { it in 0 until i }?.let { "$it:$k" } }.joinToString(";")
                else -> ""
            }
            cutPastFace(f).toSpecLine(f.positionAxes().mapValues { (_, axis) -> o[axis] }, extra)
        }
    }

    /**
     * 1.39: a cut on a face reaches [CUT_PAST] mm out of the face (where there is nothing to cut): a cut ending
     * exactly on the face (rounded to 0.001 mm, or a face picked on the part) could leave a thin skin there.
     * The depth stays as it is.
     */
    private fun cutPastFace(f: Feature): Feature {
        if (f.s("op") != "sub" || !f.onFace || !f.hasPlacement || f.def.param("h") == null || f.symmetric || !f.enabled) return f
        val num = f.num + ("h" to f.n("h") + CUT_PAST) + (if (f.goesDown) emptyMap() else mapOf("z" to f.n("z") - CUT_PAST))
        return f.copy(num = num)
    }

    /** Features a パターン at [i] can copy: shapes, 押し出し / 回転 and holes before it. */
    fun patternCandidates(i: Int): List<Int> = (0 until minOf(i, features.size)).filter { features[it].type in PATTERN_TYPES }

    /**
     * What the core needs of パターン [i] beyond its values: the indices of the features it copies, the two
     * directions of a 直線 one, and the centre and axis of a 円形 one (world).
     */
    private fun patternSpec(i: Int): String {
        val f = features[i]
        val src = f.patternSources().map { indexOfId(it) }.filter { it >= 0 }
        val (c, a) = patternAxis(i)
        val u = axisVec(f.s("dir1")); val v = axisVec(f.s("dir2"))
        val nums = mapOf("ux" to u[0], "uy" to u[1], "uz" to u[2], "vx" to v[0], "vy" to v[1], "vz" to v[2],
            "cx" to c[0], "cy" to c[1], "cz" to c[2], "ax" to a[0], "ay" to a[1], "az" to a[2])
        return "|src=@" + src.joinToString(",") + nums.entries.joinToString("") { "|${it.key}=${specNum(it.value)}" }
    }

    /**
     * Centre and axis direction (world) a 円形 パターン [i] turns about: the centre of a round feature (◎, and
     * its own axis), or the X / Y / Z axis through the point given by its values.
     */
    fun patternAxis(i: Int): Pair<DoubleArray, DoubleArray> {
        val f = features[i]
        val j = indexOfId(f.str[CREF_KEY] ?: "")
        if (j in 0 until i) {
            val g = features[j]
            val pos = placed().absPosition(j)
            if (pos != null) {
                val dir = g.plane?.n ?: if (g.type == "hole") axisVec(g.s("axis")) else doubleArrayOf(0.0, 0.0, 1.0)
                return pos to dir
            }
        }
        val a = f.n("ca"); val b = f.n("cb")
        return when (f.s("axis")) {
            "x" -> doubleArrayOf(0.0, a, b) to doubleArrayOf(1.0, 0.0, 0.0)
            "y" -> doubleArrayOf(a, 0.0, b) to doubleArrayOf(0.0, 1.0, 0.0)
            else -> doubleArrayOf(a, b, 0.0) to doubleArrayOf(0.0, 0.0, 1.0)
        }
    }

    /** Round features before パターン [i] whose centre it can turn about. */
    fun patternCentres(i: Int): List<Int> = (0 until minOf(i, features.size)).filter { features[it].isRound && features[it].isPositioned }

    /**
     * Puts every feature that has a placement face onto it: added shapes stand on the face, cuts go down
     * into it by their height, and they are not tilted off it. Runs in order, so a face that moves (e.g. the
     * base gets taller) takes everything standing on it along.
     */
    fun placed(): Project {
        if (features.none { it.onFace && it.hasPlacement }) return this
        val list = features.toMutableList()
        var p = this
        for (i in list.indices) {
            val f = list[i]
            if (!f.onFace || !f.hasPlacement) continue
            val face = p.faceTop(i) ?: continue // face deleted or moved after it: stays where it is
            val z = face - f.belowFace() - p.refOrigin(i)[2]
            list[i] = f.copy(num = f.num + mapOf("z" to roundMm(z), "rx" to 0.0, "ry" to 0.0))
            p = copy(features = list.toList())
        }
        return p
    }

    /**
     * Copies into every 押し出し the profiles it extrudes from its sketch (see [Feature.isLinked]), with the
     * sketch's face, centred on the chosen profiles. A 押し出し whose sketch is gone (or comes after it) keeps
     * the shape it had.
     */
    fun linked(): Project {
        if (features.none { it.isLinked }) return this
        val list = features.toMutableList()
        for (i in list.indices) {
            val f = list[i]
            if (!f.isLinked) continue
            val j = indexOfId(f.str[SKREF_KEY] ?: "")
            if (j !in 0 until i) continue
            val s = list[j]
            // a sketch's profiles, or the top face of a shape (as Fusion extrudes a face)
            val sk = copy(features = list).profileSketch(j) ?: continue
            val all = sk.regions()
            val chosen = chosenRegions(sk, f.profilePoints(), all)
            if (chosen.isEmpty()) continue
            val only = sk.onlyRegions(chosen, all)
            if (f.type == "sweep") {
                // no placement of its own: both ends stay where they are on their planes
                val q = copy(features = list)
                val k = indexOfId(f.str[SK2REF_KEY] ?: "")
                val sk2 = if (k in 0 until i && k != j) q.profileSketch(k) else null
                val all2 = sk2?.regions().orEmpty()
                val exit = sk2?.takeIf { all2.isNotEmpty() }?.let { it.onlyRegions(chosenRegions(it, parsePoints(f.str[PSEL2_KEY] ?: ""), all2), all2) }
                list[i] = f.copy(str = f.str + mapOf(SK_KEY to only.encode(), REF_KEY to "",
                    SPL_KEY to (q.profilePlane(j) ?: Plane.level(0.0)).encode(),
                    SK2_KEY to (exit?.encode() ?: ""), SPL2_KEY to ((if (exit != null) q.profilePlane(k) else null) ?: Plane.level(0.0)).encode()))
                continue
            }
            val pts = only.outlines().flatten()
            val x = roundMm((pts.minOf { it[0] } + pts.maxOf { it[0] }) / 2)
            val y = roundMm((pts.minOf { it[1] } + pts.maxOf { it[1] }) / 2)
            val axis = if (f.type == "revolve") {
                // the axis as two points, around the shape's position
                val ends = axisEnds(sk, f.str[RAX_KEY] ?: "x")
                mapOf(AXIS_KEY to listOf(ends[0] - x, ends[1] - y, ends[2] - x, ends[3] - y).joinToString(",") { specNum(roundMm(it)) })
            } else emptyMap()
            list[i] = f.copy(
                num = f.num + mapOf("x" to x, "y" to y, "rx" to 0.0, "ry" to 0.0, "rz" to 0.0),
                str = f.str + mapOf(SK_KEY to only.translated(-x, -y).encode(), FACE_KEY to (if (s.type == "sk") s.faceId else s.id), REF_KEY to "") + axis,
            )
        }
        return copy(features = list)
    }

    /**
     * What feature [j] offers 押し出し / 回転 as profiles, in world X/Y: a sketch's curves, or the outline of a
     * shape's flat top face (null if it has neither).
     */
    fun profileSketch(j: Int): Sketch? {
        val g = features.getOrNull(j) ?: return null
        if (g.type == "sk") return g.sketch()
        val face = topFaces(null).firstOrNull { it.id == g.id } ?: return null
        return Sketch.fromPolylines(face.parts).takeIf { it.ents.isNotEmpty() }
    }

    /** World Z of the profiles of feature [j] (see [profileSketch]). */
    fun profileZ(j: Int): Double? {
        val g = features.getOrNull(j) ?: return null
        return if (g.type == "sk") placed().faceTop(j) else topFaces(null).firstOrNull { it.id == g.id }?.z
    }

    /** Plane of the profiles of feature [j] (see [profileSketch]). */
    fun profilePlane(j: Int): Plane? {
        val g = features.getOrNull(j) ?: return null
        return if (g.type == "sk") facePlane(j) else profileZ(j)?.let { Plane.level(it) }
    }

    /** Plane of the face feature i is on: the XY plane, a level top face, or a fixed plane. */
    fun facePlane(i: Int): Plane? {
        val f = features.getOrNull(i) ?: return null
        f.plane?.let { return it }
        return placed().faceTop(i)?.let { Plane.level(it) }
    }

    /** Indices of the 押し出し features made from sketch feature [j]. */
    fun usersOf(j: Int): List<Int> {
        val id = features.getOrNull(j)?.id ?: return emptyList()
        return features.indices.filter { features[it].isLinked && (features[it].str[SKREF_KEY] == id || features[it].str[SK2REF_KEY] == id) }
    }

    /** World Z of the face feature i is placed on, or null if it has none or that feature is gone. */
    fun faceTop(i: Int): Double? {
        val f = features.getOrNull(i) ?: return null
        if (f.faceId == GROUND) return 0.0
        if (f.plane != null) return 0.0 // along its own plane
        val j = indexOfId(f.faceId)
        if (j < 0 || j >= i) return null
        val g = features[j]
        val top = g.topOffset() ?: return null
        return refOrigin(j)[2] + g.n("z") + top
    }

    /** "#1 押し出し の上面" / "XY 面 (Z 0)": what feature i stands on. */
    fun faceLabel(i: Int, typeName: (Feature) -> String = { it.def.label }): String {
        val f = features[i]
        if (f.faceId == GROUND) return "XY 面 (Z 0)"
        f.plane?.let { return Plane.axisName(it) ?: "部品の面 (${Plane.directionName(it.n)})" }
        val j = indexOfId(f.faceId)
        return if (j in 0 until i) "#${j + 1} ${typeName(features[j])} の上面" else "元の面 (形状は削除済み)"
    }

    /** The face a new feature is put on: the highest top face of the added shapes, or the XY plane. */
    fun topFaceId(): String {
        var best = GROUND
        var bestZ = Double.NEGATIVE_INFINITY
        val q = placed()
        for (j in q.features.indices) {
            val g = q.features[j]
            if (!g.enabled || g.s("op") != "add" || !g.hasPlacement) continue
            val top = g.topOffset() ?: continue
            val z = q.refOrigin(j)[2] + g.n("z") + top
            if (z > bestZ + 1e-9) { bestZ = z; best = g.id }
        }
        return best
    }

    fun indexOfId(id: String): Int = if (id.isEmpty()) -1 else features.indexOfFirst { it.id == id }

    /**
     * World position of the point feature i's position is measured from: the origin, or the reference
     * point (X/Y/Z) of its reference feature, followed through chains. Missing references and cycles
     * fall back to the origin.
     */
    fun refOrigin(i: Int, seen: Set<Int> = emptySet()): DoubleArray {
        val f = features.getOrNull(i) ?: return DoubleArray(3)
        if (f.plane != null) return DoubleArray(3)
        val j = indexOfId(f.refId)
        if (j < 0 || j == i || j in seen || !features[j].isPositioned || features[j].plane != null) return DoubleArray(3)
        val base = refOrigin(j, seen + i)
        val g = features[j]
        // a hole gives the centre of its circle on its own plane; along the hole axis it adds nothing
        for ((k, axis) in g.positionAxes()) base[axis] += g.n(k)
        return base
    }

    /** True if the reference of feature i is set but cannot be used (deleted, cyclic, not placeable). */
    fun refBroken(i: Int): Boolean {
        val f = features.getOrNull(i) ?: return false
        if (f.refId.isEmpty()) return false
        val j = indexOfId(f.refId)
        return j < 0 || j == i || !features[j].isPositioned || dependsOn(j, i)
    }

    /** True if feature j's position is (directly or through a chain) measured from feature i. */
    fun dependsOn(j: Int, i: Int): Boolean {
        var k = j
        val seen = HashSet<Int>()
        while (k >= 0 && seen.add(k)) {
            if (k == i) return true
            k = indexOfId(features[k].refId)
        }
        return false
    }

    /** Features that feature i may measure its position from. */
    fun refCandidates(i: Int): List<Int> =
        if (features.getOrNull(i)?.plane != null) emptyList()
        else features.indices.filter { j -> j != i && features[j].isPositioned && features[j].plane == null && !dependsOn(j, i) }

    /**
     * How feature j appears as a reference: round shapes and holes give the centre of their circle
     * ("◎ #2 円柱の中心"), the others their reference point.
     */
    fun refLabel(j: Int, typeName: (Feature) -> String = { it.def.label }): String {
        val g = features[j]
        val name = "#${j + 1} ${typeName(g)}"
        return when {
            g.isRound -> "◎ ${name}の中心"
            g.type == "box" -> "$name (底面の中心)"
            else -> "$name (中心)"
        }
    }

    /** Absolute world position of feature i's reference point (null for features without one). */
    fun absPosition(i: Int): DoubleArray? = placed().absPositionAsIs(i)

    private fun absPositionAsIs(i: Int): DoubleArray? {
        val f = features.getOrNull(i) ?: return null
        if (!f.isPositioned) return null
        f.plane?.let { return it.toWorld(f.n("x"), f.n("y"), f.n("z")) }
        val o = refOrigin(i)
        val p = o.copyOf()
        for ((k, axis) in f.positionAxes()) p[axis] = o[axis] + f.n(k)
        return p
    }

    /**
     * Changes what feature i's position is measured from (refId "" = origin), keeping the part where it is:
     * the position values are converted so the absolute position does not change.
     */
    fun withReference(i: Int, refId: String): Project {
        val f = features.getOrNull(i) ?: return this
        if (!f.isPositioned) return this
        val oldO = refOrigin(i)
        val list = features.toMutableList()
        list[i] = f.copy(str = f.str + (REF_KEY to refId))
        val tmp = copy(features = list)
        val newO = tmp.refOrigin(i)
        val num = f.num.toMutableMap()
        for ((k, axis) in f.positionAxes()) num[k] = roundMm(f.n(k) + oldO[axis] - newO[axis])
        list[i] = list[i].copy(num = num)
        return copy(features = list)
    }

    /**
     * Removes feature i. Features measured from it are re-attached to its own reference with their
     * values adjusted, so nothing else moves.
     */
    fun withoutFeature(i: Int): Project {
        val gone = features.getOrNull(i) ?: return this
        var p = this
        for (k in features.indices) {
            if (k != i && features[k].refId == gone.id) {
                val up = gone.refId.takeIf { p.indexOfId(it) >= 0 && !p.refBroken(i) } ?: ""
                p = p.withReference(k, up)
            }
        }
        return p.copy(features = p.features.toMutableList().apply { removeAt(i) })
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("format", "pocketcad/1")
        put("id", id)
        put("name", name)
        put("updated", updated)
        put("features", JSONArray().apply { features.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JSONObject): Project {
            val arr = o.getJSONArray("features")
            val feats = (0 until arr.length()).map { Feature.fromJson(arr.getJSONObject(it)) }
            return Project(o.getString("id"), o.getString("name"), feats, o.optLong("updated"))
        }
    }
}

const val REF_KEY = "ref"
/** Ids of the features a パターン copies: "id,id". */
const val SRC_KEY = "src"
/** Id of the round feature a 円形 パターン turns about ("" = its own centre values). */
const val CREF_KEY = "cref"

/** Feature types a パターン can copy. */
val PATTERN_TYPES = setOf("box", "cylinder", "tube", "sphere", "cone", "torus", "polygon", "slot", "sketch", "revolve", "hole")

/** Unit vector of world axis "x" / "y" / "z". */
fun axisVec(k: String): DoubleArray = when (k) {
    "x" -> doubleArrayOf(1.0, 0.0, 0.0)
    "y" -> doubleArrayOf(0.0, 1.0, 0.0)
    else -> doubleArrayOf(0.0, 0.0, 1.0)
}
const val FACE_KEY = "on"
/** 読み込み: the file's name in the app (imports/<id>.<ext>), and the name it had */
const val IMPORT_FILE_KEY = "file"
const val IMPORT_NAME_KEY = "fname"

/** Where 読み込み keeps the STEP / STL files it was given (set when the app starts). */
object ImportFiles {
    @Volatile var dir: String = ""
    fun path(name: String): String = if (name.isEmpty()) "" else "$dir/$name"
    val extensions = listOf("step", "stp", "stl")
}
const val GROUND = "@xy"
/** Way from the placement face: "up" or "down" (absent = up for shapes, down for cuts). */
const val DIR_KEY = "dir"
/** Points of a free sketch: "x,y;x,y;..." relative to the feature's position. */
const val PTS_KEY = "pts"
/** The sketch of a sketched shape (see [Sketch.encode]). */
const val SK_KEY = "sk"
/** Id of the sketch feature a 押し出し is made from. */
const val SKREF_KEY = "skref"
/** スイープ: id of the sketch with the profiles it ends at (出口), and points inside the ones chosen. */
const val SK2REF_KEY = "skref2"
const val PSEL2_KEY = "psel2"
/** スイープ (filled in by [Project.linked]): plane of the 入口 profiles, the 出口 profiles and their plane. */
const val SPL_KEY = "spl"
const val SK2_KEY = "sk2"
const val SPL2_KEY = "spl2"
/** 1.39 面まで: the face a 押し出し goes up to, "ox,oy,oz,nx,ny,nz" (world) */
const val UPTO_KEY = "upto"
/** How far a cut reaches out of its face (mm), see [Project.toSpec]. */
const val CUT_PAST = 0.01
/** Edges a 丸め / 面取り is applied to, picked in the 3D view: a point on each, "x,y,z;x,y,z" (absent = older 対象の辺). */
const val EDGES_KEY = "edges"
/** Points inside the profiles of that sketch that the 押し出し uses: "x,y;x,y" (world X/Y). */
const val PSEL_KEY = "psel"

/** Axis of a 回転 (see [Feature.isLinked]): "x" / "y" (through the origin) or "e:<id>", a line of the sketch. */
const val RAX_KEY = "rax"
/** The axis as the core gets it: "x1,y1,x2,y2" around the shape's position (set by [Project.linked]). */
const val AXIS_KEY = "axis"
/** "1": a 回転 goes the other way round its axis. */
const val FLIP_KEY = "flip"

/** Ends (x1, y1, x2, y2) of axis [key] (see [RAX_KEY]) in the sketch's X/Y; a missing line falls back to X. */
fun axisEnds(sk: Sketch, key: String): DoubleArray {
    if (key == "y") return doubleArrayOf(0.0, 0.0, 0.0, 1.0)
    val e = if (key.startsWith("e:")) key.substring(2).toIntOrNull()?.let { sk.ent(it) }?.takeIf { it.kind == SkKind.LINE } else null
    if (e == null) return doubleArrayOf(0.0, 0.0, 1.0, 0.0)
    val a = sk.xy(e.a); val b = sk.xy(e.b)
    return doubleArrayOf(a[0], a[1], b[0], b[1])
}

/** A good axis for turning [chosen]: the longest line with all of them on one side, else X or Y through the origin. */
fun defaultAxis(sk: Sketch, chosen: List<SkRegion>): String {
    val poly = chosen.flatMap { it.outer.poly }
    fun oneSide(a: DoubleArray, b: DoubleArray): Boolean {
        var pos = false; var neg = false
        for (q in poly) {
            val c = (b[0] - a[0]) * (q[1] - a[1]) - (b[1] - a[1]) * (q[0] - a[0])
            if (c > 1e-6) pos = true
            if (c < -1e-6) neg = true
        }
        return !(pos && neg)
    }
    sk.ents.filter { it.kind == SkKind.LINE }
        .sortedByDescending { val a = sk.xy(it.a); val b = sk.xy(it.b); Math.hypot(b[0] - a[0], b[1] - a[1]) }
        .firstOrNull { oneSide(sk.xy(it.a), sk.xy(it.b)) }?.let { return "e:${it.id}" }
    return if (oneSide(doubleArrayOf(0.0, 0.0), doubleArrayOf(1.0, 0.0))) "x" else "y"
}

/** Profiles of [sk] that hold one of [points]; when none does (or none is given), the default ones. */
fun chosenRegions(sk: Sketch, points: List<DoubleArray>, all: List<SkRegion> = sk.regions()): List<SkRegion> {
    val hit = all.filter { r -> points.any { r.contains(it[0], it[1]) } }
    return hit.ifEmpty { all.filter { it.depth % 2 == 0 } }
}

fun pointsText(pts: List<DoubleArray>): String = pts.joinToString(";") { "${specNum(it[0])},${specNum(it[1])}" }

fun parsePoints(t: String): List<DoubleArray> = t.split(';').mapNotNull { q ->
    val xy = q.split(',')
    if (xy.size != 2) return@mapNotNull null
    val x = xy[0].trim().toDoubleOrNull() ?: return@mapNotNull null
    val y = xy[1].trim().toDoubleOrNull() ?: return@mapNotNull null
    doubleArrayOf(x, y)
}

/** True if two edges of the closed outline cross (it would not make a valid face). */
fun selfIntersects(pts: List<DoubleArray>): Boolean {
    val n = pts.size
    if (n < 4) return false
    fun cross(o: DoubleArray, a: DoubleArray, b: DoubleArray) = (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
    for (i in 0 until n) for (j in i + 1 until n) {
        if (j == i + 1 || (i == 0 && j == n - 1)) continue // neighbours share a corner
        val a = pts[i]; val b = pts[(i + 1) % n]; val c = pts[j]; val d = pts[(j + 1) % n]
        val d1 = cross(c, d, a); val d2 = cross(c, d, b); val d3 = cross(a, b, c); val d4 = cross(a, b, d)
        if (((d1 > 0) != (d2 > 0)) && ((d3 > 0) != (d4 > 0)) && d1 != 0.0 && d2 != 0.0 && d3 != 0.0 && d4 != 0.0) return true
    }
    return false
}

/** Signed area of a closed outline (positive = counter-clockwise). */
fun polygonArea(pts: List<DoubleArray>): Double {
    var a = 0.0
    for (i in pts.indices) { val p = pts[i]; val q = pts[(i + 1) % pts.size]; a += p[0] * q[1] - q[0] * p[1] }
    return a / 2
}

val ROUND_TYPES = setOf("cylinder", "tube", "cone", "polygon", "sphere", "torus", "hole")

/** World axes (0=X, 1=Y, 2=Z) of a hole's "位置 1" and "位置 2" for each hole direction. */
fun holeAxes(axis: String): Pair<Int, Int> = when (axis) {
    "x" -> 1 to 2
    "y" -> 0 to 2
    else -> 0 to 1
}

/** Rounds to 0.001 so repeated ±0.1 steps never accumulate floating point noise. */
fun roundMm(v: Double): Double {
    val r = (v * 1000.0).roundToLong() / 1000.0
    return if (abs(r) < 1e-9) 0.0 else r
}

fun specNum(v: Double): String = String.format(Locale.US, "%.6f", v).trimEnd('0').trimEnd('.')

fun fmt(v: Double, maxDecimals: Int = 2): String {
    val s = String.format(Locale.US, "%.${maxDecimals}f", v)
    return if (s.contains('.')) s.trimEnd('0').trimEnd('.') else s
}

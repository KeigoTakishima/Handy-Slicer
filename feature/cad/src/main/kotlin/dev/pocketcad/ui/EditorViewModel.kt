package dev.pocketcad.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.pocketcad.core.NativeCad
import dev.pocketcad.data.Exporter
import dev.pocketcad.data.ProjectStore
import dev.pocketcad.model.Feature
import dev.pocketcad.model.FeatureTypes
import dev.pocketcad.model.fmt
import dev.pocketcad.model.ParamKind
import dev.pocketcad.model.Project
import dev.pocketcad.model.SK_KEY
import dev.pocketcad.model.SKREF_KEY
import dev.pocketcad.model.UPTO_KEY
import dev.pocketcad.model.PSEL_KEY
import dev.pocketcad.model.DIR_KEY
import dev.pocketcad.model.FACE_KEY
import dev.pocketcad.model.GROUND
import dev.pocketcad.model.chosenRegions
import dev.pocketcad.model.RAX_KEY
import dev.pocketcad.model.axisEnds
import dev.pocketcad.model.defaultAxis
import dev.pocketcad.model.pointsText
import dev.pocketcad.gl.ProfileShape
import dev.pocketcad.gl.SketchCurves
import dev.pocketcad.model.TopFace
import dev.pocketcad.model.label
import dev.pocketcad.model.positionDims
import dev.pocketcad.model.refPoint
import dev.pocketcad.model.roundMm
import dev.pocketcad.gl.SketchShape
import dev.pocketcad.gl.ViewLabel
import dev.pocketcad.model.SkCon
import dev.pocketcad.model.SkKind
import dev.pocketcad.model.Sketch
import dev.pocketcad.model.SkFreedom
import dev.pocketcad.model.sizeDims
import dev.pocketcad.model.topFaces
import dev.pocketcad.model.Plane
import dev.pocketcad.model.FREF_KEY
import dev.pocketcad.model.PartGeom
import dev.pocketcad.model.RefLn
import dev.pocketcad.model.RefPt
import dev.pocketcad.model.SFACES_KEY
import dev.pocketcad.model.ToolGeom
import dev.pocketcad.model.faceRefAt
import dev.pocketcad.model.parseToolFaces
import dev.pocketcad.model.resolveRefs
import dev.pocketcad.model.sketchRefs
import dev.pocketcad.model.faceCandidates
import dev.pocketcad.model.parsePartFaces
import dev.pocketcad.model.rayDepth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** [owners] (1.54): per triangle the feature that made its face (-1 not known), or null. */
class MeshPayload(val tris: FloatArray, val edges: FloatArray, val bbox: DoubleArray, val version: Int, val owners: FloatArray? = null)

data class BuildInfo(
    val bbox: DoubleArray,
    val volume: Double,
    val valid: Boolean,
    val solids: Int,
    val buildMs: Long,
)

data class EditorState(
    val project: Project? = null,
    val selected: Int = 0,
    val step: Double = 0.1,
    val busy: Boolean = false,
    val info: BuildInfo? = null,
    val error: String? = null,
    val errorFeature: Int = -1,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val message: String? = null,
    /** The value currently being adjusted (kept when switching features if the new one has it too). */
    val activeParam: String? = null,
    /** The tool screen in use (making or changing one feature), or null on the main screen. */
    val session: ToolSession? = null,
    /** Position value the dial moves in the position mode (x/y/z, or a/b of a hole); null = the first. */
    val posAxis: String? = null,
    /** The feature tree is shown (hidden by default, opened with the ツリー button). */
    val showTree: Boolean = false,
    /** 1.54 the feature tapped on the part: its row in the tree and its faces in the view are highlighted (-1: none) */
    val treeHl: Int = -1,
    /** A tool waiting for the face its shape is put on (chosen before the shape is made). */
    val facePick: CadTool? = null,
    /** スケッチ: how far (mm) the sketch plane is moved off the chosen face, along its normal. */
    val faceOffset: Double = 0.0,
    /** 1.41: 円・長方形・スロット are put with one tap at the size set first ([skSizes]); false: drawn with 2 points as before. */
    val skQuick: Boolean = true,
    /** Sizes (mm) of the one-tap shapes: dia (円), rw / rh (長方形 幅 / 高さ), sl / sw (スロット 全長 / 幅). */
    val skSizes: Map<String, Double> = QUICK_SIZES,
    /** The size the dial changes. */
    val skSizeKey: String = "dia",
    /** 1.45 文字: the text, its 書体 (see [TEXT_FONTS]); its height is skSizes["th"]. */
    val skText: String = "ABC",
    val skFont: Int = 0,
    /** Move toggle of the tool screen: one finger on the model moves the feature (X and Y together). */
    val moveMode: Boolean = false,
    /** 押し出し after the face is chosen: the outline being sketched on it. */
    val sketch: SketchDraft? = null,
    /** A value being typed in (opened by tapping a dimension in the 3D view). */
    val dimEdit: DimEdit? = null,
    /** 丸め / 面取り open: the edges of the part before it, to pick from. */
    val edgeCands: List<PickEdge> = emptyList(),
    /** The flat faces of the part as built (any direction), offered for sketches and 穴 / 直方体 / 円柱. */
    val partFaces: List<TopFace> = emptyList(),
    /** 中空化 open: the flat faces of the part before it, to pick the open ones from. */
    val shellCands: List<ShellCand> = emptyList(),
    /** Faces the shape being changed can be put on (配置面): the planes of the origin, faces of the part before it. */
    val placeCands: List<TopFace> = emptyList(),
    /** 計測 open: what was tapped and what it measures (null = not measuring). */
    val measure: MeasureState? = null,
)

/** A tap of 計測: a vertex (0), edge (1) or face (2) of the part, at point [p]. */
class MeasurePick(val type: Int, val p: DoubleArray)

/**
 * 計測: the part's edges (to snap to), up to two picks and what they measure: [lines] to show, the shortest
 * distance between the picks ([from]-[to]) drawn as a dimension.
 */
data class MeasureState(
    val edges: List<List<DoubleArray>> = emptyList(),
    val picks: List<MeasurePick> = emptyList(),
    val lines: List<String> = emptyList(),
    val from: DoubleArray? = null,
    val to: DoubleArray? = null,
    val dist: Double? = null,
)

/** An edge of the part that can be picked: its middle (kept to find it again) and points along it. */
class PickEdge(val mid: DoubleArray, val pts: List<DoubleArray>)

/** Tools of the sketch (as in Fusion). */
enum class SkTool(val label: String, val short: String) {
    LINE("線", "線"), RECT("長方形", "四角"), CIRCLE("円", "円"), ARC("3点円弧", "円弧"), POLYGON("多角形", "多角"),
    SLOT("スロット", "長穴"), TEXT("文字", "文字"), SELECT("選択", "選択"), TRIM("トリム", "トリム"), DIM("寸法", "寸法"), CONSTRAIN("拘束", "拘束"),
    PROFILE("プロファイル", "範囲");

    val draws: Boolean get() = this in setOf(LINE, RECT, CIRCLE, ARC, POLYGON, SLOT, TEXT)

    /** Its icon (see ToolGlyph). */
    val icon: String get() = when (this) {
        POLYGON -> "polygon"; SLOT -> "slot"; TEXT -> "sk_text"
        else -> "sk_" + name.lowercase().let { if (it == "rect") "rect" else it }
    }
}

/** Constraints of the 拘束 tool, and how many curves / points each takes. */
enum class SkRule(val label: String, val kind: SkCon?) {
    COINCIDENT("一致", null), HORIZ("水平", SkCon.HORIZ), VERT("垂直", SkCon.VERT), PARALLEL("平行", SkCon.PARALLEL),
    PERP("直交", SkCon.PERP), TANGENT("正接", SkCon.TANGENT), EQUAL("等しい", SkCon.EQUAL),
    /** two circles / arcs on one centre (their centre points become one) */
    CONCENTRIC("同心", null);

    /** Its icon (see ToolGlyph). */
    val icon: String get() = "con_" + name.lowercase().let { if (it == "horiz") "horiz" else it }
}

/**
 * Step 1 of 押し出し: the cross-section sketched on [face] ([sk], world X/Y) with [skTool]. [pending]: points
 * tapped for the curve being drawn; [picks]: curves ("e:<id>") or points ("p:<id>") tapped for a dimension or
 * constraint; [picked]: the curve or point chosen with 選択. [editIndex] >= 0: the sketch of that feature is
 * being changed.
 */
/** 1.41: the sizes the one-tap 円・長方形・スロット start with (mm). */
val QUICK_SIZES = mapOf("dia" to 10.0, "rw" to 20.0, "rh" to 10.0, "sl" to 20.0, "sw" to 6.0, "th" to 5.0)

/** The sizes of one-tap tool [t], with their names. */
fun quickKeys(t: SkTool): List<Pair<String, String>> = when (t) {
    SkTool.CIRCLE -> listOf("dia" to "直径")
    SkTool.RECT -> listOf("rw" to "幅", "rh" to "高さ")
    SkTool.SLOT -> listOf("sl" to "全長", "sw" to "幅")
    SkTool.TEXT -> listOf("th" to "高さ")
    else -> emptyList()
}

data class SketchDraft(
    val tool: CadTool, val face: TopFace, val at: DoubleArray, val profile: Profile = Profile.SKETCH,
    val op: String = "add",
    val sk: Sketch = Sketch(),
    val skTool: SkTool = SkTool.LINE,
    val pending: List<Int> = emptyList(),
    val picked: String? = null,
    val history: List<Sketch> = emptyList(),
    val editIndex: Int = -1,
    val picks: List<String> = emptyList(),
    val rule: SkRule = SkRule.COINCIDENT,
    val sides: Int = 6,
    /** The outline of a shape of version 1.7/1.8 (kept inside it) instead of a スケッチ feature. */
    val legacy: Boolean = false,
    /** A dimension being changed with the dial below the sketch (SkSize or SkDim). */
    val adjust: DimEdit? = null,
    /** Corners (and circle centres) of the part projected onto the sketch, with which they are: dimensions and constraints can use them. */
    val refPts: List<RefPt> = emptyList(),
    /** Straight edges of the part projected onto the sketch. */
    val refLines: List<RefLn> = emptyList(),
    /** オフセット of the plane from the face it was picked on (kept with the face it follows). */
    val faceOff: Double = 0.0,
    /** 1.55 the tree of constraints below the sketch: null closed, "*" all, or those of one curve / point ("e:3") */
    val consTree: String? = null,
    /** 1.55 the constraint picked in the tree (its curves and points lit in the sketch), -1 none */
    val litCon: Int = -1,
    /** 1.55 the curve or point picked in the tree ("e:3", "p:5"), lit in the sketch */
    val litTag: String? = null,
)

/** A flat face of the part a 中空化 can leave open: the face, and which face of which feature it is ("<id>:<k>", null if none). */
class ShellCand(val face: TopFace, val key: String?)

/** A profile 押し出し can use: region [region] of sketch feature [sketchId], [point] inside it. */
class ProfilePick(val sketchId: String, val region: Int, val point: DoubleArray, val shape: ProfileShape)

/** What a number dialog changes. */
sealed class DimEdit {
    /** Value [key] of the selected feature. */
    data class Value(val key: String) : DimEdit()
    /** Size of sketch curve [e] (length, diameter, radius). */
    data class SkSize(val e: Int) : DimEdit()
    /** Sketch dimension or constraint [id]. */
    data class SkDim(val id: Int) : DimEdit()
    /** A new distance between sketch points [p] and [q]. */
    data class SkPair(val p: Int, val q: Int) : DimEdit()
    /** Position (X: axis 0, Y: axis 1) of sketch point [p]. */
    data class SkPos(val p: Int, val axis: Int) : DimEdit()
    /** A new angle from line [e] to line [e2]. */
    data class SkAngle(val e: Int, val e2: Int) : DimEdit()
    /** A new distance of point [p] from line [e]. */
    data class SkPointLine(val p: Int, val e: Int) : DimEdit()
    /** 1.46: the height of 文字 [g] (its whole box), changed by scaling it. */
    data class SkText(val g: Int) : DimEdit()
    /** A new spacing of (parallel) lines [e] and [e2]. */
    data class SkLineLine(val e: Int, val e2: Int) : DimEdit()
    /** 1.53 the list of the geometric constraints on curve / point [tag] ("e:3", "p:5"), or all (null), to delete them. */
    data class SkCons(val tag: String?) : DimEdit()
}

/**
 * Making or changing feature [index] with a tool. [snapshot] and [undoMark] are the state before it, so
 * ✕ puts everything back; undo inside the tool goes no further back than [undoMark].
 */
data class ToolSession(
    val index: Int, val tool: CadTool, val isNew: Boolean, val snapshot: Project, val undoMark: Int,
    /** Opened from the tree: the tree comes back when the tool closes. */
    val fromTree: Boolean = false,
)

/** One thing the tool screen can change: a value, or the position ([POS]) moved on a plane. */
data class Mode(val key: String, val label: String)

const val POS = "@pos"

/** The sketch's origin as a pick of the 拘束 tool. */
const val ORIGIN = "o:0"

/** Repeat values (X/Y 数・間隔): not offered any more, only shown for older parts that use them. */
val PATTERN_KEYS = setOf("na", "pa", "nb", "pb")

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModel(app: Application) : AndroidViewModel(app) {
    private val store = ProjectStore(app)
    private val cadDispatcher = Dispatchers.Default.limitedParallelism(1)

    private val _state = MutableStateFlow(EditorState())
    val state: StateFlow<EditorState> = _state.asStateFlow()

    private val _mesh = MutableStateFlow<MeshPayload?>(null)
    val mesh: StateFlow<MeshPayload?> = _mesh.asStateFlow()

    private var handle = 0L
    private var builtSpec: String? = null
    private var buildJob: Job? = null
    private var saveJob: Job? = null
    private var meshVersion = 0

    private val undo = ArrayDeque<Project>()
    private val redo = ArrayDeque<Project>()
    private var lastEditKey: String? = null
    private var lastEditTime = 0L

    fun open(id: String) {
        val p = store.load(id) ?: return
        undo.clear(); redo.clear()
        builtSpec = null
        buildJob?.cancel()
        _mesh.value = null // so the 3D view frames the newly opened part, not the previous one
        val sel = p.features.lastIndex.coerceAtLeast(0)
        val keep = _state.value
        _state.value = EditorState(project = p, selected = sel, showTree = keep.showTree,
            activeParam = keepActive(p, sel, null))
        rebuild(immediate = true)
    }

    // ---------- editing ----------
    private fun commit(newProject: Project, editKey: String? = null, newSelected: Int? = null) {
        val cur = _state.value.project ?: return
        val now = System.currentTimeMillis()
        // consecutive edits of the same value (e.g. holding the + button) become one undo step
        val coalesce = editKey != null && editKey == lastEditKey && (dragging || now - lastEditTime < 1500)
        if (!coalesce) {
            undo.addLast(cur)
            if (undo.size > 200) undo.removeFirst()
        }
        redo.clear()
        lastEditKey = editKey
        lastEditTime = now
        // values fixed by a placement face are stored as they are built
        val p = newProject.linked().placed().copy(updated = now)
        _state.update {
            val sel = (newSelected ?: it.selected).coerceIn(0, max(0, p.features.lastIndex))
            it.copy(
                project = p,
                selected = sel,
                activeParam = keepActive(p, sel, it.activeParam),
                canUndo = undo.size > (it.session?.undoMark ?: 0), canRedo = false,
            )
        }
        scheduleSave()
        rebuild()
    }

    private fun updateFeature(index: Int, editKey: String?, f: (Feature) -> Feature) {
        val p = _state.value.project ?: return
        if (index !in p.features.indices) return
        val list = p.features.toMutableList()
        list[index] = f(list[index])
        commit(p.copy(features = list), editKey)
    }

    fun setStep(step: Double) = _state.update { it.copy(step = step) }

    fun select(i: Int) = _state.update { it.copy(selected = i, activeParam = keepActive(it.project, i, it.activeParam)) }

    /** Keeps the adjusted value when the feature has it, otherwise picks the feature's first mode. */
    private fun keepActive(p: Project?, i: Int, cur: String?): String? {
        val f = p?.features?.getOrNull(i) ?: return cur
        val m = modesOf(f)
        return if (cur != null && m.any { it.key == cur }) cur else m.firstOrNull()?.key
    }

    /** Picks the mode; leaving the position also turns the move toggle off. */
    fun setActiveParam(key: String) = _state.update { it.copy(activeParam = key, moveMode = it.moveMode && key == POS) }

    /** Move toggle: on = one finger moves the feature on its face (and the position mode is shown). */
    fun setMoveMode(on: Boolean) = _state.update { st ->
        val f = st.project?.features?.getOrNull(st.selected)
        if (on && (f == null || f.movableAxes().isEmpty())) st
        else st.copy(moveMode = on, activeParam = if (on) POS else st.activeParam)
    }

    /**
     * What the tool screen can change, in the order of the mode picker: the size values, then the position
     * (X/Y/Z, or the two hole coordinates, moved together on a plane), then rotation and pattern.
     */
    fun modesOf(f: Feature): List<Mode> {
        val pos = f.positionAxes().keys
        val locked = f.lockedKeys()
        val first = f.def.groups.first().params.filter { it.key !in pos && f.paramShown(it.key) }.map { Mode(it.key, f.label(it.key)) }
        val pattern = f.n("na") > 1 || f.n("nb") > 1
        val rest = f.def.groups.drop(1).flatMap { it.params }
            .filter { it.key !in pos && it.key !in locked && (pattern || it.key !in PATTERN_KEYS) }
            .map { Mode(it.key, f.label(it.key)) }
        return first + (if (f.movableAxes().isNotEmpty()) listOf(Mode(POS, "位置")) else emptyList()) + rest
    }

    // ---------- tool screen ----------
    fun toggleTree() = _state.update { it.copy(showTree = !it.showTree) }

    /**
     * 1.54 the part was tapped on a face feature [index] made: that feature is highlighted in the tree (opened
     * if closed) and its faces in the view; tapping it again, or beside the part, clears it.
     */
    fun tapPart(index: Int) {
        val st = _state.value
        val p = st.project ?: return
        if (index !in p.features.indices || index == st.treeHl) {
            _state.update { it.copy(treeHl = -1) }
            return
        }
        _state.update { it.copy(treeHl = index, showTree = true) }
    }

    /**
     * A tool button: shapes and cuts first ask for the face they go on ([facePick]); the tools that change the
     * whole part, and the first shape of an empty part (on the XY plane), start at once.
     */
    fun startTool(tool: CadTool) {
        val p = _state.value.project ?: return
        if (_state.value.session != null) return
        if (tool.isModifier) return create(tool, null, null)
        if (tool.id == "pattern") return startPattern(tool)
        if (tool.id == "measure") return startMeasure()
        if (tool.id == "extrude" || tool.id == "revolve") return startExtrude(tool)
        if (tool.id == "sweep") return startSweep(tool)
        // 1.40: a sketch of an empty part also asks for its plane (XY / YZ / ZX, with an オフセット)
        if (p.features.isEmpty() && !tool.isSketch) {
            val ground = faces(tool).firstOrNull() ?: return
            return create(tool, ground, null)
        }
        _state.update { it.copy(facePick = tool, showTree = false, faceOffset = 0.0,
            message = if (p.features.isEmpty()) "XY・YZ・ZX のどの面に描くか選んでください (オフセットで面をずらせます)" else it.message) }
    }

    // ---------- 計測 ----------
    /** 計測: vertices, edges and faces of the part are tapped; one shows what it is, two their distance and angle. */
    fun startMeasure() {
        val p = _state.value.project ?: return
        if (_state.value.session != null || _state.value.sketch != null) return
        if (p.features.none { it.enabled && it.type != "sk" } || _state.value.error != null) {
            _state.update { it.copy(message = "計測する形状がありません") }
            return
        }
        _state.update { it.copy(measure = MeasureState(), showTree = false) }
        viewModelScope.launch {
            val edges = withContext(cadDispatcher) { partGeom(p, p.features.size)?.edges.orEmpty() }
            _state.update { st -> st.measure?.let { st.copy(measure = it.copy(edges = edges)) } ?: st }
        }
    }

    fun closeMeasure() = _state.update { it.copy(measure = null) }

    fun clearMeasure() = _state.update { st -> st.measure?.let { st.copy(measure = it.copy(picks = emptyList(), lines = emptyList(), from = null, to = null, dist = null)) } ?: st }

    /** A tap of 計測: added as the second pick, or as the first again after two. */
    fun measurePick(type: Int, p: DoubleArray) {
        val m = _state.value.measure ?: return
        val picks = (if (m.picks.size >= 2) emptyList() else m.picks) + MeasurePick(type, p)
        _state.update { it.copy(measure = m.copy(picks = picks, lines = listOf("計測中…"), from = null, to = null, dist = null)) }
        viewModelScope.launch {
            val json = withContext(cadDispatcher) {
                if (handle == 0L) null
                else runCatching { NativeCad.measure(handle, picks.flatMap { listOf(it.type.toDouble(), it.p[0], it.p[1], it.p[2]) }.toDoubleArray()) }.getOrNull()
            }
            val res = measureLines(json)
            _state.update { st ->
                val cur = st.measure ?: return@update st
                if (cur.picks != picks) st else st.copy(measure = cur.copy(lines = res.lines, from = res.from, to = res.to, dist = res.dist))
            }
        }
    }

    private class MeasureOut(val lines: List<String>, val from: DoubleArray?, val to: DoubleArray?, val dist: Double?)

    /** The JSON of NativeCad.measure as lines to read. */
    private fun measureLines(json: String?): MeasureOut {
        if (json == null) return MeasureOut(listOf("計測できませんでした"), null, null, null)
        val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return MeasureOut(listOf("計測できませんでした"), null, null, null)
        o.optString("error").takeIf { it.isNotEmpty() }?.let { return MeasureOut(listOf(it), null, null, null) }
        val out = ArrayList<String>()
        fun pt(a: org.json.JSONArray?) = a?.let { doubleArrayOf(it.getDouble(0), it.getDouble(1), it.getDouble(2)) }
        val picks = o.optJSONArray("picks") ?: org.json.JSONArray()
        for (i in 0 until picks.length()) {
            val k = picks.getJSONObject(i)
            val n = "${i + 1}: "
            out += n + when (k.optString("kind")) {
                "vertex" -> pt(k.optJSONArray("point"))!!.let { "点  X ${fmt(it[0])}  Y ${fmt(it[1])}  Z ${fmt(it[2])}" }
                "edge" -> "辺  長さ ${fmt(k.optDouble("length"))} mm" + when (k.optString("curve")) {
                    "circle" -> "・半径 ${fmt(k.optDouble("radius"))} (直径 ${fmt(2 * k.optDouble("radius"))}) mm"
                    "line" -> "・直線"
                    else -> ""
                }
                else -> "面  面積 ${fmt(k.optDouble("area"))} mm²" + when (k.optString("surface")) {
                    "cylinder" -> "・円筒 半径 ${fmt(k.optDouble("radius"))} (直径 ${fmt(2 * k.optDouble("radius"))}) mm"
                    "plane" -> "・平面"
                    else -> ""
                }
            }
        }
        var from: DoubleArray? = null; var to: DoubleArray? = null; var dist: Double? = null
        if (o.has("distance")) {
            dist = o.getDouble("distance")
            from = pt(o.optJSONArray("p1")); to = pt(o.optJSONArray("p2"))
            out += "距離 ${fmt(dist)} mm  (X ${fmt(o.optDouble("dx"))}・Y ${fmt(o.optDouble("dy"))}・Z ${fmt(o.optDouble("dz"))})"
        }
        if (o.has("centres")) out += "中心間 ${fmt(o.getDouble("centres"))} mm"
        if (o.has("angle")) out += "角度 ${fmt(o.getDouble("angle"))}°"
        if (picks.length() == 1) out += "もう 1 つタップすると距離と角度"
        return MeasureOut(out, from, to, dist)
    }

    /** True when a tool can be started now (none is open). */
    fun canStartTool(): Boolean = _state.value.project != null && _state.value.session == null

    // ---------- 読み込み: a STEP / STL file ----------
    /**
     * The file at [uri] is copied into the app (imports/) and added as a 読み込み feature, centred on the Z axis
     * and standing on the XY plane; its size, position and turn are then changed as with the other shapes.
     */
    fun importFile(uri: Uri) {
        val p = _state.value.project ?: return
        if (_state.value.session != null) return
        val app = getApplication<Application>()
        _state.update { it.copy(message = "ファイルを読み込んでいます…") }
        viewModelScope.launch {
            val res = withContext(cadDispatcher) {
                runCatching {
                    var shown = "ファイル"
                    app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0)?.let { shown = it }
                    }
                    val ext = shown.substringAfterLast('.', "").lowercase()
                    if (ext !in dev.pocketcad.model.ImportFiles.extensions)
                        error("STEP (.step / .stp) か STL (.stl) のファイルを選んでください")
                    val dir = java.io.File(dev.pocketcad.model.ImportFiles.dir.ifEmpty { java.io.File(app.filesDir, "imports").path }).apply { mkdirs() }
                    dev.pocketcad.model.ImportFiles.dir = dir.path
                    val name = java.util.UUID.randomUUID().toString() + "." + ext
                    val f = java.io.File(dir, name)
                    (app.contentResolver.openInputStream(uri) ?: error("ファイルを開けませんでした")).use { inp ->
                        f.outputStream().use { inp.copyTo(it) }
                    }
                    // read once here: a file that cannot be used is not added
                    val h = NativeCad.build("import|file=" + f.path)
                    if (h == 0L) {
                        val e = NativeCad.lastError()
                        f.delete()
                        error(e.ifEmpty { "ファイルを読み込めませんでした" })
                    }
                    NativeCad.release(h)
                    name to shown
                }
            }
            res.fold(
                onSuccess = { (name, shown) ->
                    val cur = _state.value.project ?: p
                    if (_state.value.session != null) return@fold
                    val feat = Feature.create("import", strs = mapOf(dev.pocketcad.model.IMPORT_FILE_KEY to name,
                        dev.pocketcad.model.IMPORT_NAME_KEY to shown, "op" to "add"))
                    lastEditKey = null
                    commit(cur.copy(features = cur.features + feat), newSelected = cur.features.size)
                    val s = ToolSession(cur.features.size, CadTools.byId("import"), true, cur, undo.size)
                    _state.update { it.copy(session = s, showTree = false, canUndo = false, moveMode = false, posAxis = null,
                        activeParam = modesOf(feat).firstOrNull()?.key, edgeCands = emptyList(), message = "「$shown」を読み込みました") }
                },
                onFailure = { e -> _state.update { it.copy(message = e.message ?: "ファイルを読み込めませんでした") } },
            )
        }
    }

    /** オフセット of the sketch plane while choosing the face. */
    fun setFaceOffset(v: Double) = _state.update { it.copy(faceOffset = roundMm(v.coerceIn(-10000.0, 10000.0))) }

    /** Faces the shape of [tool] can be put on: the XY plane, the top faces of the shapes, every flat face of the part. */
    fun faces(tool: CadTool): List<TopFace> {
        val st = _state.value
        val p = st.project ?: return emptyList()
        val all = p.faceCandidates(st.info?.bbox, if (st.error == null) st.partFaces else emptyList()) { CadTools.forFeature(it).label }
        // a sketch on an offset plane: every face shown (and picked) moved off by it
        return if (tool.isSketch && st.facePick == tool && st.faceOffset != 0.0) all.map { it.offset(st.faceOffset) } else all
    }

    /** A face was chosen (tapped at [at], or from the list when [at] is null): the shape is made on it. */
    fun pickFace(index: Int, at: DoubleArray? = null) {
        val tool = _state.value.facePick ?: return
        val face = faces(tool).getOrNull(index)
        if (face == null) {
            _state.update { it.copy(message = "形状の上面か XY 面をタップしてください") }
            return
        }
        // a tap puts it where the finger was (in the face's own X/Y), on whole millimetres
        val xy = at?.let { face.plane.toLocal(it) }?.let { doubleArrayOf(Math.round(it[0]).toDouble(), Math.round(it[1]).toDouble()) }
        _state.update { it.copy(facePick = null) }
        if (tool.isSketch) startSketch(tool, face, xy) else create(tool, face, xy)
    }

    fun cancelFacePick() = _state.update { it.copy(facePick = null) }

    // ---------- 押し出し: profiles of a sketch → distance, direction, operation ----------
    /**
     * 押し出し (as in Fusion): uses the profiles of a sketch. The newest sketch not used yet is taken with its
     * outer profiles chosen; taps in the 3D view then add or leave out profiles (also of other sketches).
     */
    private fun startExtrude(tool: CadTool) {
        val p = _state.value.project ?: return
        val revolve = tool.id == "revolve"
        // 1.39: a sketch another feature uses is not offered again
        val cands = p.features.indices.filter { p.features[it].type == "sk" && p.features[it].sketch()?.regions()?.isNotEmpty() == true && p.usersOf(it).isEmpty() }
        val top = p.topFaceId().takeIf { it != GROUND }?.let { p.indexOfId(it) }?.takeIf { it >= 0 && p.profileSketch(it) != null }
        if (cands.isEmpty() && top == null) {
            val used = p.features.any { it.type == "sk" }
            _state.update { it.copy(message = if (used) "使っていないスケッチがありません。新しく「スケッチ」で閉じた形を描いてください (他の機能で使ったスケッチは選べません)"
                else "${tool.label}する断面がありません。先に「スケッチ」で閉じた形 (長方形・円など) を描いてください") }
            return
        }
        // the newest sketch not used yet; without one the highest top face of the part
        val j = cands.lastOrNull() ?: top!!
        val s = p.features[j]
        val sk = p.profileSketch(j)!!
        val regs = sk.regions().filter { it.depth % 2 == 0 }
        val pts = regs.map { it.interiorPoint() }
        val common = mapOf("op" to "add", SKREF_KEY to s.id, PSEL_KEY to pointsText(pts), FACE_KEY to (if (s.type == "sk") s.faceId else s.id))
        val f = if (revolve) Feature.create("revolve", mapOf("ang" to 360.0), common + (RAX_KEY to defaultAxis(sk, regs)))
        else Feature.create("sketch", mapOf("h" to 10.0), common + (DIR_KEY to "up"))
        lastEditKey = null
        commit(p.copy(features = p.features + f), newSelected = p.features.size)
        val sess = ToolSession(p.features.size, tool, true, p, undo.size)
        _state.update { it.copy(session = sess, showTree = false, canUndo = false, moveMode = false, posAxis = null,
            activeParam = if (revolve) "ang" else "h") }
    }

    // ---------- 1.60 スイープ: from the profiles of one sketch (入口) to those of another (出口) along an S curve ----------
    /** Sketches a スイープ at [idx] can start or end at: closed shapes before it, not used by another feature. */
    fun sweepCandidates(p: Project, idx: Int): List<Int> = (0 until minOf(idx, p.features.size)).filter { j ->
        val g = p.features[j]
        g.type == "sk" && g.enabled && g.sketch()?.regions()?.isNotEmpty() == true && p.usersOf(j).all { it == idx }
    }

    private fun startSweep(tool: CadTool) {
        val p = _state.value.project ?: return
        val cands = sweepCandidates(p, p.features.size)
        if (cands.size < 2) {
            _state.update { it.copy(message = "スイープには断面のスケッチが 2 つ要ります。入口と出口の閉じた形 (円・長方形など) を別々の面にスケッチしてください") }
            return
        }
        // the two newest: the older one is 入口, the newer 出口
        val a = p.features[cands[cands.size - 2]]; val b = p.features[cands.last()]
        fun outer(g: Feature) = pointsText(g.sketch()!!.regions().filter { it.depth % 2 == 0 }.map { it.interiorPoint() })
        val f = Feature.create("sweep", mapOf("s" to 50.0), mapOf("op" to "add", SKREF_KEY to a.id, PSEL_KEY to outer(a),
            dev.pocketcad.model.SK2REF_KEY to b.id, dev.pocketcad.model.PSEL2_KEY to outer(b)))
        lastEditKey = null
        commit(p.copy(features = p.features + f), newSelected = p.features.size)
        val sess = ToolSession(p.features.size, tool, true, p, undo.size)
        _state.update { it.copy(session = sess, showTree = false, canUndo = false, moveMode = false, posAxis = null, activeParam = "s") }
    }

    /** The 入口 ([exit] false) or 出口 of the スイープ being changed: sketch [id], with its outer profiles (swapped if it was the other end). */
    fun setSweepEnd(exit: Boolean, id: String) {
        val s = _state.value.session ?: return
        val p = _state.value.project ?: return
        val g = p.features.getOrNull(p.indexOfId(id)) ?: return
        val pts = pointsText(g.sketch()?.regions().orEmpty().filter { it.depth % 2 == 0 }.map { it.interiorPoint() })
        val k1 = if (exit) dev.pocketcad.model.SK2REF_KEY else SKREF_KEY; val p1 = if (exit) dev.pocketcad.model.PSEL2_KEY else PSEL_KEY
        val k2 = if (exit) SKREF_KEY else dev.pocketcad.model.SK2REF_KEY; val p2 = if (exit) PSEL_KEY else dev.pocketcad.model.PSEL2_KEY
        updateFeature(s.index, null) { f ->
            if (f.type != "sweep" || f.str[k1] == id) return@updateFeature f
            // the sketch of the other end: the two change places
            val swap = if (f.str[k2] == id) mapOf(k2 to (f.str[k1] ?: ""), p2 to (f.str[p1] ?: "")) else emptyMap()
            f.copy(str = f.str + mapOf(k1 to id, p1 to pts) + swap)
        }
    }

    // ---------- パターン ----------
    /** パターン: copies of the selected shape (or the newest one that can be copied), 3 in a row along X to start with. */
    private fun startPattern(tool: CadTool) {
        val st = _state.value
        val p = st.project ?: return
        val cands = p.patternCandidates(p.features.size)
        if (cands.isEmpty()) {
            _state.update { it.copy(message = "パターンにする形状がありません。先に形状や押し出し・穴を作ってください") }
            return
        }
        val j = st.selected.takeIf { it in cands } ?: cands.last()
        val f = Feature.create("pattern", strs = mapOf(dev.pocketcad.model.SRC_KEY to p.features[j].id))
        lastEditKey = null
        commit(p.copy(features = p.features + f), newSelected = p.features.size)
        val s = ToolSession(p.features.size, tool, true, p, undo.size)
        _state.update { it.copy(session = s, showTree = false, canUndo = false, moveMode = false, posAxis = null,
            activeParam = modesOf(f).firstOrNull()?.key, edgeCands = emptyList()) }
    }

    /** A feature is added to the パターン being changed, or left out (one at least stays). */
    fun togglePatternSource(id: String) {
        val s = _state.value.session ?: return
        val f = _state.value.project?.features?.getOrNull(s.index)?.takeIf { it.type == "pattern" } ?: return
        val cur = f.patternSources()
        val next = if (id in cur) cur - id else cur + id
        if (next.isEmpty()) {
            _state.update { it.copy(message = "パターンにする形状を 1 つ以上選んでください") }
            return
        }
        updateFeature(s.index, null) { it.copy(str = it.str + (dev.pocketcad.model.SRC_KEY to next.joinToString(","))) }
    }

    /** The centre a 円形 パターン turns about: a round feature's centre (and axis), or "" = its own values. */
    fun setPatternCentre(id: String) {
        val s = _state.value.session ?: return
        updateFeature(s.index, null) { if (it.type == "pattern") it.copy(str = it.str + (dev.pocketcad.model.CREF_KEY to id)) else it }
    }

    /** The axis of the 回転 being changed: "x", "y" or "e:<id>" (a line of its sketch). */
    fun setAxis(key: String) {
        val s = _state.value.session ?: return
        updateFeature(s.index, null) { if (it.type == "revolve") it.copy(str = it.str + (RAX_KEY to key)) else it }
    }

    /**
     * While a 回転 is open: its axis in the 3D view (two world points, drawn long) and a mark on every line of
     * its sketch that can be the axis instead (tap to choose).
     */
    fun axisView(st: EditorState): Pair<Pair<DoubleArray, DoubleArray>?, List<ViewLabel>> {
        val s = st.session ?: return null to emptyList()
        if (st.sketch != null) return null to emptyList()
        val p = st.project ?: return null to emptyList()
        // 中空化: a mark on every flat face (開 = left open)
        p.features.getOrNull(s.index)?.takeIf { it.str.containsKey(SFACES_KEY) }?.let { _ ->
            val chosen = shellChosen(st)
            return null to st.shellCands.mapIndexed { i, c ->
                val on = i in chosen
                ViewLabel(c.face.centre, if (on) "開" else "○", if (on) 0xFFFFB74D.toInt() else 0xFF9DF5B4.toInt(), on,
                    full = "面 ${i + 1}" + if (on) " 開口" else "", tag = "sf:$i", hidden = true)
            }
        }
        // 1.39 面まで: a mark on every flat face (止 = where it stops)
        p.features.getOrNull(s.index)?.takeIf { it.type == "sketch" && it.s("end") == "face" }?.let { _ ->
            val chosen = upToChosen(st)
            return null to st.shellCands.mapIndexed { i, c ->
                val on = i in chosen
                ViewLabel(c.face.centre, if (on) "止" else "○", if (on) 0xFFFFB74D.toInt() else 0xFF9DF5B4.toInt(), on,
                    full = "面 ${i + 1}" + if (on) " ここまで" else "", tag = "up:$i", hidden = true)
            }
        }
        // a 円形 パターン: the axis it turns about
        p.features.getOrNull(s.index)?.takeIf { it.isCircular }?.let { _ ->
            val (c, a) = p.patternAxis(s.index)
            return (c to DoubleArray(3) { c[it] + a[it] * 10 }) to emptyList()
        }
        val f = p.features.getOrNull(s.index)?.takeIf { it.type == "revolve" && it.isLinked } ?: return null to emptyList()
        val j = p.indexOfId(f.str[SKREF_KEY] ?: "")
        val sk = p.profileSketch(j) ?: return null to emptyList()
        val pl = p.profilePlane(j) ?: Plane.level(0.0)
        val key = f.str[RAX_KEY] ?: "x"
        val ends = axisEnds(sk, key)
        val marks = sk.ents.filter { it.kind == SkKind.LINE }.map { e ->
            val a = sk.xy(e.a); val b = sk.xy(e.b)
            val on = key == "e:${e.id}"
            ViewLabel(pl.toWorld((a[0] + b[0]) / 2, (a[1] + b[1]) / 2), if (on) "軸" else "○",
                if (on) 0xFFFFB74D.toInt() else 0xFF9DF5B4.toInt(), on, below = true,
                full = if (on) "回転の軸" else "軸にする線 ${e.id}", tag = "ax:e:${e.id}")
        }
        return (pl.toWorld(ends[0], ends[1]) to pl.toWorld(ends[2], ends[3])) to marks
    }

    /** Profiles offered while a 押し出し is open: every region of the sketches before it, the used ones chosen. */
    fun profilesFor(st: EditorState): List<ProfilePick> {
        val s = st.session ?: return emptyList()
        if (st.sketch != null) return emptyList()
        val p = st.project ?: return emptyList()
        val f = p.features.getOrNull(s.index) ?: return emptyList()
        if (!f.isLinked) return emptyList()
        val q = p.placed()
        val out = ArrayList<ProfilePick>()
        for (j in 0 until s.index) {
            val g = p.features[j]
            val mine = g.id == f.str[SKREF_KEY]
            val exitEnd = f.type == "sweep" && g.id == f.str[dev.pocketcad.model.SK2REF_KEY]
            if (!g.enabled && !mine) continue
            // 1.39: a sketch another feature is made from is not offered
            if (g.type == "sk" && !mine && p.usersOf(j).any { it != s.index }) continue
            // sketches, and the flat top faces of the shapes (as in Fusion)
            val sk = (if (g.type == "sk") g.sketch() else if (g.s("op") == "add") q.profileSketch(j) else null) ?: continue
            val all = sk.regions()
            if (all.isEmpty()) continue
            val pl = q.profilePlane(j) ?: Plane.level(0.0)
            val chosen = if (mine) chosenRegions(sk, f.profilePoints(), all)
                else if (exitEnd) chosenRegions(sk, dev.pocketcad.model.parsePoints(f.str[dev.pocketcad.model.PSEL2_KEY] ?: ""), all) else emptyList()
            all.forEachIndexed { k, r ->
                out += ProfilePick(g.id, k, r.interiorPoint(),
                    ProfileShape(pl, listOf(r.outer.poly) + r.holes.map { it.poly }, chosen.any { it === r }, r.interiorPoint()))
            }
        }
        return out
    }

    /** A profile was tapped in the 3D view: added to the 押し出し or left out (one of another sketch: that sketch is used). */
    fun tapProfile(index: Int) {
        val st = _state.value
        val s = st.session ?: return
        val p = st.project ?: return
        val f = p.features.getOrNull(s.index) ?: return
        if (!f.isLinked) return
        val pr = profilesFor(st).getOrNull(index) ?: return
        val cur = f.str[SKREF_KEY] ?: ""
        if (f.type == "sweep") {
            // a profile of 入口 or 出口 is added or left out; other sketches are chosen in the 入口 / 出口 rows
            val exit = pr.sketchId == f.str[dev.pocketcad.model.SK2REF_KEY]
            if (!exit && pr.sketchId != cur) {
                _state.update { it.copy(message = "入口・出口にするスケッチは下の「入口」「出口」で選んでください") }
                return
            }
            val sk = p.profileSketch(p.indexOfId(pr.sketchId)) ?: return
            val all = sk.regions()
            val pk = if (exit) dev.pocketcad.model.PSEL2_KEY else PSEL_KEY
            val chosen = chosenRegions(sk, dev.pocketcad.model.parsePoints(f.str[pk] ?: ""), all)
            val r = all.getOrNull(pr.region) ?: return
            val next = if (chosen.any { it === r }) chosen.filter { it !== r } else chosen + r
            if (next.isEmpty()) { _state.update { it.copy(message = "断面を 1 つ以上選んでください") }; return }
            updateFeature(s.index, null) { it.copy(str = it.str + (pk to pointsText(next.map { q -> q.interiorPoint() }))) }
            return
        }
        if (pr.sketchId != cur && f.type == "revolve") {
            // another sketch: its profile, about an axis that suits it
            val sk = p.profileSketch(p.indexOfId(pr.sketchId)) ?: return
            val r = sk.regions().getOrNull(pr.region) ?: return
            updateFeature(s.index, null) {
                it.copy(str = it.str + mapOf(SKREF_KEY to pr.sketchId, PSEL_KEY to pointsText(listOf(pr.point)), RAX_KEY to defaultAxis(sk, listOf(r))))
            }
            return
        }
        val pts: List<DoubleArray> = if (pr.sketchId != cur) listOf(pr.point) else {
            val sk = p.profileSketch(p.indexOfId(cur)) ?: return
            val all = sk.regions()
            val chosen = chosenRegions(sk, f.profilePoints(), all)
            val r = all.getOrNull(pr.region) ?: return
            val next = if (chosen.any { it === r }) chosen.filter { it !== r } else chosen + r
            if (next.isEmpty()) {
                _state.update { it.copy(message = "断面を 1 つ以上選んでください") }
                return
            }
            next.map { it.interiorPoint() }
        }
        updateFeature(s.index, null) { it.copy(str = it.str + mapOf(SKREF_KEY to pr.sketchId, PSEL_KEY to pointsText(pts))) }
    }

    /** Finished sketches not used by a 押し出し yet, drawn as thin curves (as Fusion shows them). */
    fun sketchCurves(st: EditorState): List<SketchCurves> {
        val p = st.project ?: return emptyList()
        if (st.sketch != null) return emptyList()
        val q = p.placed()
        return p.features.indices.filter { p.features[it].type == "sk" && p.features[it].enabled && p.usersOf(it).isEmpty() }
            .mapNotNull { j ->
                val sk = p.features[j].sketch() ?: return@mapNotNull null
                SketchCurves(q.facePlane(j) ?: Plane.level(0.0), sk.ents.map { sk.tessellate(it) })
            }
    }

    // ---------- step 1 of 押し出し: the sketch on the chosen face ----------
    private fun startSketch(tool: CadTool, face: TopFace, at: DoubleArray?) {
        val c = at ?: face.plane.toLocal(face.centre).let { doubleArrayOf(roundMm(it[0]), roundMm(it[1])) }
        _state.update { it.copy(facePick = null, showTree = false, sketch = SketchDraft(tool, face, c, faceOff = it.faceOffset)) }
        loadSketchRefs(_state.value.project?.features?.size ?: 0)
    }

    /**
     * Loads the edges of the part made by the features before [upTo] and projects them onto the sketch plane:
     * their corners and circle centres, and their straight parts, become what dimensions and constraints can
     * be measured from (as Fusion projects them).
     */
    private fun loadSketchRefs(upTo: Int) {
        val p = _state.value.project ?: return
        val d = _state.value.sketch ?: return
        if (p.features.take(upTo).none { it.enabled && it.type != "sk" }) return
        val pl = d.face.plane
        val faceId = d.face.id
        viewModelScope.launch {
            val refs = withContext(cadDispatcher) { partGeom(p, upTo)?.let { g -> p.sketchRefs(g, pl, upTo) } } ?: return@launch
            _state.update { st -> st.sketch?.takeIf { it.face.id == faceId }?.let { st.copy(sketch = it.copy(refPts = refs.first, refLines = refs.second)) } ?: st }
        }
    }

    // ---------- the part before a feature (for references that follow the part) ----------
    private val geomCache = object : LinkedHashMap<String, PartGeom>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PartGeom>?) = size > 12
    }

    /**
     * (On the core's thread.) The part made by the features of [p] before [upTo]: its edges and flat faces, and
     * each feature's own shape, numbered as references use them. Kept for the same features, so looking the
     * references up again is quick while nothing before them changes.
     */
    private fun partGeom(p: Project, upTo: Int): PartGeom? {
        val q = p.copy(features = p.features.take(upTo))
        val spec = q.toSpec()
        synchronized(geomCache) { geomCache[spec] }?.let { return it }
        val g = if (q.features.none { it.enabled && it.type != "sk" }) PartGeom(emptyList(), List(upTo) { null }) else {
            val h = NativeCad.build(spec)
            if (h == 0L) return null
            try {
                PartGeom(
                    parseEdges(NativeCad.edges(h)).map { it.pts },
                    (0 until upTo).map { i -> ToolGeom(parseEdges(NativeCad.toolEdges(h, i)).map { it.pts }, parseToolFaces(NativeCad.toolFaces(h, i))) },
                    runCatching { parsePartFaces(NativeCad.faces(h)) }.getOrDefault(emptyList()),
                )
            } finally { NativeCad.release(h) }
        }
        synchronized(geomCache) { geomCache[spec] = g }
        return g
    }

    /**
     * Feature [index] was put on a face of the part (a fixed plane, [off] mm off the face): which face of which
     * feature that is, kept with it so the plane follows the face when the part changes.
     */
    private fun attachFaceRef(index: Int, off: Double) {
        val p = _state.value.project ?: return
        val f = p.features.getOrNull(index) ?: return
        val pl = f.plane ?: return
        if (f.str.containsKey(FREF_KEY)) return
        val id = f.id
        viewModelScope.launch {
            val key = withContext(cadDispatcher) {
                partGeom(p, index)?.let { g -> p.faceRefAt(DoubleArray(3) { pl.o[it] - pl.n[it] * off }, pl.n, g, index) }
            } ?: return@launch
            val ref = key.substringBeforeLast(':') + ":f:" + key.substringAfterLast(':') + ":" + dev.pocketcad.model.specNum(off)
            _state.update { st ->
                val q = st.project ?: return@update st
                val i = q.indexOfId(id)
                if (i < 0) st else st.copy(project = q.copy(features = q.features.toMutableList().also { it[i] = it[i].copy(str = it[i].str + (FREF_KEY to ref)) }))
            }
            scheduleSave()
        }
    }

    private fun updateDraft(f: (SketchDraft) -> SketchDraft) = _state.update { st -> st.sketch?.let { st.copy(sketch = f(it)) } ?: st }

    /** Picks a sketch tool; a curve left half-drawn is dropped. */
    fun setSkTool(t: SkTool) = updateDraft { it.copy(skTool = t, pending = emptyList(), picks = emptyList(), picked = null, adjust = null, sk = it.sk.cleanup()) }
    fun setRule(r: SkRule) = updateDraft { it.copy(rule = r, picks = emptyList()) }
    fun setSides(n: Int) = updateDraft { it.copy(sides = n.coerceIn(3, 24)) }

    // ---------- 1.41: one-tap 円・長方形・スロット ----------
    fun setSkQuick(on: Boolean) {
        updateDraft { it.copy(pending = emptyList()) }
        _state.update { it.copy(skQuick = on) }
    }

    /** The size the dial changes ([key] of [QUICK_SIZES]). */
    fun setSkSizeKey(key: String) = _state.update { it.copy(skSizeKey = key) }

    /** Size [key] of the one-tap shapes, at least 0.01 mm (a slot at least as long as it is wide). */
    fun setSkSize(key: String, v: Double) = _state.update { st ->
        var m = st.skSizes + (key to roundMm(v).coerceIn(0.01, 10000.0))
        if (key == "sw") m = m + ("sl" to maxOf(m["sl"] ?: 0.0, m["sw"]!!))
        if (key == "sl") m = m + ("sw" to minOf(m["sw"] ?: 0.0, m["sl"]!!))
        st.copy(skSizes = m)
    }

    /** 1.45 文字: the text put with the next tap, and its 書体. */
    fun setSkText(t: String) = _state.update { it.copy(skText = t.replace("\n", " ").take(60)) }
    fun cycleSkFont() = _state.update { it.copy(skFont = (it.skFont + 1) % TEXT_FONTS.size) }

    private var sizeDialStart = 0.0
    fun beginSizeDial(key: String): Boolean { sizeDialStart = _state.value.skSizes[_state.value.skSizeKey] ?: return false; return true }
    fun sizeDialTo(delta: Double) = setSkSize(_state.value.skSizeKey, sizeDialStart + delta)

    /** A changed sketch, undoable with 元に戻す of the sketch. */
    private fun SketchDraft.withSk(sk: Sketch, pending: List<Int> = this.pending): SketchDraft =
        if (sk === this.sk) copy(pending = pending) else copy(sk = sk, pending = pending, history = (history + this.sk).takeLast(100))

    /** Point at (x, y): an existing one within [tol], or a new one on the grid. */
    private fun snap(sk: Sketch, hit: DoubleArray, tol: Double, exclude: Set<Int> = emptySet()): Pair<Sketch, Int> {
        sk.nearestPoint(hit[0], hit[1], tol, exclude)?.let { return sk to it }
        val g = gridFor(tol)
        val x = Math.round(hit[0] / g) * g; val y = Math.round(hit[1] / g) * g
        sk.pts.firstOrNull { kotlin.math.abs(it.x - x) < 1e-9 && kotlin.math.abs(it.y - y) < 1e-9 }?.let { return sk to it.id }
        return sk.withPoint(x, y)
    }

    private fun snapXY(sk: Sketch, hit: DoubleArray, tol: Double, exclude: Set<Int> = emptySet()): DoubleArray {
        sk.nearestPoint(hit[0], hit[1], tol, exclude)?.let { return sk.xy(it) }
        val g = gridFor(tol)
        return doubleArrayOf(Math.round(hit[0] / g) * g, Math.round(hit[1] / g) * g)
    }

    /** Grid the taps land on: 1 mm, finer when zoomed in. */
    private fun gridFor(tol: Double) = if (tol >= 2.0) 1.0 else if (tol >= 0.6) 0.5 else 0.1

    /** The point (close) or else the curve under a tap, as "p:<id>" / "e:<id>". */
    private fun itemAt(sk: Sketch, hit: DoubleArray, tol: Double, origin: Boolean = false): String? =
        sk.nearestPoint(hit[0], hit[1], tol * 0.5)?.let { "p:$it" }
            ?: (if (origin && nearOrigin(hit, tol)) ORIGIN else null)
            ?: sk.nearestEnt(hit[0], hit[1], tol)?.let { "e:$it" }

    /**
     * 1.46 選択: as [itemAt], but a 文字 is one item ("t:<g>"): a tap on one of its lines or points, or inside
     * its box, picks the whole text.
     */
    private fun selectAt(sk: Sketch, hit: DoubleArray, tol: Double): String? {
        val it0 = itemAt(sk, hit, tol)
        if (it0 != null && it0.startsWith("e:")) sk.ent(idOf(it0))?.takeIf { it.txt }?.let { return "t:${it.tg}" }
        if (it0 != null && it0.startsWith("p:")) {
            val id = idOf(it0)
            sk.ents.firstOrNull { it.txt && (it.a == id || it.b == id) }?.let { return "t:${it.tg}" }
        }
        return it0 ?: sk.groupAt(hit[0], hit[1])?.let { "t:$it" }
    }

    /** 1.46: the height of 文字 [g] goes on the dial. */
    fun adjustText(g: Int) = updateDraft { it.copy(adjust = DimEdit.SkText(g)) }

    private fun nearOrigin(hit: DoubleArray, tol: Double) = Math.hypot(hit[0], hit[1]) < tol * 0.6

    /** The middle of a line under a tap, as "m:<line id>" (for constraints and dimensions). */
    private fun midAt(sk: Sketch, hit: DoubleArray, tol: Double): String? =
        sk.lineMids().filter { Math.hypot(it.second[0] - hit[0], it.second[1] - hit[1]) < tol * 0.45 }
            .minByOrNull { Math.hypot(it.second[0] - hit[0], it.second[1] - hit[1]) }?.let { "m:${it.first}" }

    /** A projected point of the part under a tap, as "r:<its number in refPts>". */
    private fun refPointAt(d: SketchDraft, hit: DoubleArray, tol: Double): String? =
        d.refPts.indices.filter { Math.hypot(d.refPts[it].xy[0] - hit[0], d.refPts[it].xy[1] - hit[1]) < tol }
            .minByOrNull { Math.hypot(d.refPts[it].xy[0] - hit[0], d.refPts[it].xy[1] - hit[1]) }?.let { "r:$it" }

    /** A projected straight edge of the part under a tap, as "rl:<its number in refLines>". */
    private fun refLineAt(d: SketchDraft, hit: DoubleArray, tol: Double): String? {
        fun dist(l: RefLn): Double {
            val a = l.a; val b = l.b
            val dx = b[0] - a[0]; val dy = b[1] - a[1]
            val l2 = dx * dx + dy * dy
            val t = if (l2 < 1e-18) 0.0 else (((hit[0] - a[0]) * dx + (hit[1] - a[1]) * dy) / l2).coerceIn(0.0, 1.0)
            return Math.hypot(a[0] + dx * t - hit[0], a[1] + dy * t - hit[1])
        }
        return d.refLines.indices.filter { dist(d.refLines[it]) < tol }.minByOrNull { dist(d.refLines[it]) }?.let { "rl:$it" }
    }

    /**
     * What a tap of the dimension / constraint tools picks: a point of the sketch, a projected point of the part,
     * the origin, the middle of a line, a curve, a projected edge (in that order).
     */
    private fun pickAt(d: SketchDraft, hit: DoubleArray, tol: Double): String? {
        val sk = d.sk
        return sk.nearestPoint(hit[0], hit[1], tol * 0.5)?.let { "p:$it" }
            ?: refPointAt(d, hit, tol * 0.5)
            ?: (if (nearOrigin(hit, tol)) ORIGIN else null)
            ?: midAt(sk, hit, tol)
            ?: sk.nearestEnt(hit[0], hit[1], tol)?.let { "e:$it" }
            ?: refLineAt(d, hit, tol * 0.7)
    }

    /**
     * Picks made real in the sketch: midpoints ("m:") become points kept at the middle of their lines, projected
     * points ("r:") and edges ("rl:") of the part fixed reference points and lines, and (with [origin]) the
     * origin a fixed point at 0, 0.
     */
    private fun realize(sk: Sketch, picks: List<String>, origin: Boolean = false, d: SketchDraft? = null): Pair<Sketch, List<String>>? {
        var s = sk
        val out = picks.map { pk ->
            when {
                pk.startsWith("m:") -> { val (s2, p) = s.midPoint(idOf(pk)) ?: return null; s = s2; "p:$p" }
                pk.startsWith("r:") -> {
                    // a point of the part: kept with which point it is, so it follows the part
                    val r = d?.refPts?.getOrNull(idOf(pk)) ?: return null
                    val (s2, p) = s.fixedPoint(r.xy[0], r.xy[1], r.key); s = s2; "p:$p"
                }
                pk.startsWith("rl:") -> {
                    val r = d?.refLines?.getOrNull(idOf(pk)) ?: return null
                    val (s2, e) = s.refLine(r.a, r.b, r.keyA, r.keyB)
                    if (e < 0) return null
                    s = s2; "e:$e"
                }
                pk == ORIGIN && origin -> { val (s2, p) = s.fixedPoint(0.0, 0.0); s = s2; "p:$p" }
                else -> pk
            }
        }
        return s to out
    }

    private fun idOf(item: String) = item.substringAfter(':').toInt()


    /**
     * A tap on the face's plane while sketching ([tol]: how far a tap may be from a point or curve, in mm;
     * [label]: the number under the finger, if any): draws with the sketch tool, picks, dimensions, constrains.
     */
    fun sketchTap(hit: DoubleArray, tol: Double, label: String? = null) {
        val d = _state.value.sketch ?: return
        if (label != null) {
            // a number was tapped: it opens, unless a curve or point lies right under the finger
            val close = tol * 0.35
            val onCurve = (d.skTool == SkTool.SELECT || d.skTool == SkTool.CONSTRAIN || d.skTool == SkTool.DIM || d.picks.isNotEmpty()) &&
                (d.sk.nearestPoint(hit[0], hit[1], close) != null || d.sk.nearestEnt(hit[0], hit[1], close) != null ||
                    (d.skTool != SkTool.SELECT && midAt(d.sk, hit, tol * 0.8) != null))
            if (!onCurve) { tapLabel(label); return }
        }
        var msg: String? = null
        var edit: DimEdit? = null
        val sk = d.sk
        // 1.41: one tap puts a 円・長方形・スロット at the size set, centred where the finger was (snapped)
        val nd: SketchDraft = if (d.skTool == SkTool.TEXT) {
            val st = _state.value
            val loops = if (st.skText.isBlank()) emptyList() else TextOutline.loops(st.skText, st.skFont, st.skSizes["th"] ?: 5.0)
            if (loops.isEmpty()) { msg = "文字を入れてください"; d }
            else {
                // centred where the finger was (on the grid)
                val c = snapXY(sk, hit, tol)
                d.withSk(sk.addOutlines(loops.map { l -> l.map { doubleArrayOf(roundMm(it[0] + c[0]), roundMm(it[1] + c[1])) } }), emptyList())
            }
        } else if (_state.value.skQuick && quickKeys(d.skTool).isNotEmpty())
            quickShape(sk, d.skTool, snapXY(sk, hit, tol), _state.value.skSizes)?.let { d.withSk(it, emptyList()) } ?: d
        else when (d.skTool) {
            SkTool.LINE -> {
                val (s1, p) = snap(sk, hit, tol, setOfNotNull(d.pending.lastOrNull()))
                if (d.pending.isEmpty()) d.withSk(s1, listOf(p))
                else {
                    val a = d.pending.last()
                    if (p == a) d
                    else {
                        val s2 = s1.addLine(a, p)
                        // back at the first point: the chain is closed
                        d.withSk(s2, if (p == d.pending.first() && d.pending.size >= 2) emptyList() else d.pending + p)
                    }
                }
            }
            SkTool.RECT -> {
                val (s1, p) = snap(sk, hit, tol, d.pending.toSet())
                if (d.pending.isEmpty()) d.withSk(s1, listOf(p))
                else if (p == d.pending[0]) d
                else d.withSk(s1.addRect(d.pending[0], p), emptyList())
            }
            SkTool.CIRCLE -> {
                if (d.pending.isEmpty()) { val (s1, c) = snap(sk, hit, tol); d.withSk(s1, listOf(c)) }
                else {
                    val c = sk.xy(d.pending[0]); val q = snapXY(sk, hit, tol, setOf(d.pending[0]))
                    val r = Math.hypot(q[0] - c[0], q[1] - c[1])
                    if (r < 1e-6) d else d.withSk(sk.addCircle(d.pending[0], r), emptyList())
                }
            }
            SkTool.ARC -> when (d.pending.size) {
                0 -> snap(sk, hit, tol).let { (s1, a) -> d.withSk(s1, listOf(a)) }
                1 -> snap(sk, hit, tol, d.pending.toSet()).let { (s1, b) -> if (b == d.pending[0]) d else d.withSk(s1, d.pending + b) }
                else -> {
                    val m = snapXY(sk, hit, tol, d.pending.toSet())
                    val s2 = sk.addArc3(d.pending[0], d.pending[1], m[0], m[1])
                    if (s2 == null) { msg = "3 点が一直線上です"; d } else d.withSk(s2, emptyList())
                }
            }
            SkTool.POLYGON -> {
                // centre, then a corner
                val (s1, p) = snap(sk, hit, tol, d.pending.toSet())
                if (d.pending.isEmpty()) d.withSk(s1, listOf(p))
                else if (p == d.pending[0]) d
                else d.withSk(s1.addPolygon(d.pending[0], p, d.sides), emptyList())
            }
            SkTool.SLOT -> when (d.pending.size) {
                // the two centres, then how wide
                0 -> snap(sk, hit, tol).let { (s1, a) -> d.withSk(s1, listOf(a)) }
                1 -> snap(sk, hit, tol, d.pending.toSet()).let { (s1, b) -> if (b == d.pending[0]) d else d.withSk(s1, d.pending + b) }
                else -> {
                    val a = sk.xy(d.pending[0]); val b = sk.xy(d.pending[1]); val q = snapXY(sk, hit, tol, d.pending.toSet())
                    val l = Math.hypot(b[0] - a[0], b[1] - a[1])
                    val r = kotlin.math.abs((b[0] - a[0]) * (q[1] - a[1]) - (b[1] - a[1]) * (q[0] - a[0])) / l
                    if (r < 0.05) d else d.withSk(sk.addSlot(d.pending[0], d.pending[1], roundMm(r)), emptyList())
                }
            }
            SkTool.SELECT -> d.copy(picked = selectAt(sk, hit, tol))
            SkTool.TRIM -> {
                // the part of the curve under the finger, up to where other curves cross it
                val e = sk.nearestEnt(hit[0], hit[1], tol, refs = false)
                val out = e?.let { sk.trim(it, hit[0], hit[1]) }
                if (out == null) d else d.withSk(out, emptyList()).copy(picked = null, adjust = null)
            }
            SkTool.DIM -> {
                val item = pickAt(d, hit, tol)
                val first = d.picks.firstOrNull()
                when {
                    item == null -> d.copy(picks = emptyList())
                    first == null -> {
                        val e = if (item.startsWith("e:")) sk.ent(idOf(item)) else null
                        // a circle or arc opens at once; a line or point waits for a second pick
                        if (e != null && e.kind != SkKind.LINE) d.copy(picks = emptyList(), adjust = DimEdit.SkSize(e.id))
                        else d.copy(picks = listOf(item))
                    }
                    else -> {
                        // the dimension is made with the value it has now; the dial then changes it
                        val made = newDim(sk, first, item, d)
                        if (made == null) { msg = "この組み合わせの寸法は付けられません"; d.copy(picks = emptyList()) }
                        else d.withSk(made.first).copy(picks = emptyList(), adjust = made.second)
                    }
                }
            }
            SkTool.CONSTRAIN -> {
                // the origin can be picked too (also where a point lies on it, by tapping it a second time)
                var item = pickAt(d, hit, tol)
                if (item != null && item == d.picks.firstOrNull() && nearOrigin(hit, tol)) item = ORIGIN
                if (item == null) d.copy(picks = emptyList())
                else {
                    val picks = d.picks + item
                    // 水平 / 垂直: a line alone, or two points (also the origin, or a point of the part)
                    val hv = d.rule == SkRule.HORIZ || d.rule == SkRule.VERT
                    val need = if (hv && (picks[0].startsWith("e:") || picks[0].startsWith("rl:"))) 1 else 2
                    if (picks.size < need) d.copy(picks = picks)
                    else {
                        val out = realize(sk, picks, origin = hv, d = d)?.let { (s2, ps) -> applyRule(s2, d.rule, ps) }
                        if (out == null) { msg = "この組み合わせには「${d.rule.label}」を付けられません (ほかの拘束と合わない場合も)"; d.copy(picks = emptyList()) }
                        else d.withSk(out).copy(picks = emptyList())
                    }
                }
            }
            SkTool.PROFILE -> d.withSk(sk.toggleRegion(hit[0], hit[1]))
        }
        _state.update { it.copy(sketch = nd, message = msg ?: it.message, dimEdit = edit ?: it.dimEdit) }
    }

    /**
     * A new dimension from two picks, kept at the value it has now (point-point: horizontal or vertical when the
     * points line up, else straight), and what the dial then changes. The same line twice: its length.
     */
    private fun newDim(sk0: Sketch, a: String, b: String, d: SketchDraft): Pair<Sketch, DimEdit>? {
        val (sk, ps) = realize(sk0, listOf(a, b), origin = true, d = d) ?: return null
        val e = dimFor(sk, ps[0], ps[1]) ?: return null
        val out: Sketch? = when (e) {
            is DimEdit.SkSize -> return sk to e
            is DimEdit.SkPair -> {
                val pa = sk.xy(e.p); val pb = sk.xy(e.q)
                val dx = kotlin.math.abs(pb[0] - pa[0]); val dy = kotlin.math.abs(pb[1] - pa[1])
                when {
                    dy < 1e-6 -> sk.setDistance(e.p, e.q, SkCon.DX, dx)
                    dx < 1e-6 -> sk.setDistance(e.p, e.q, SkCon.DY, dy)
                    else -> sk.setDistance(e.p, e.q, SkCon.DIST, Math.hypot(dx, dy))
                }
            }
            is DimEdit.SkAngle -> {
                val l1 = sk.ent(e.e) ?: return null; val l2 = sk.ent(e.e2) ?: return null
                sk.setAngle(e.e, e.e2, kotlin.math.abs(Math.toDegrees(sk.lineAngle(l1, l2))))
            }
            is DimEdit.SkPointLine -> {
                val l = sk.ent(e.e) ?: return null
                sk.setPointLine(e.p, e.e, kotlin.math.abs(sk.pointLine(sk.xy(e.p), l)))
            }
            is DimEdit.SkLineLine -> {
                val l1 = sk.ent(e.e) ?: return null; val l2 = sk.ent(e.e2) ?: return null
                sk.setLineLine(e.e, e.e2, kotlin.math.abs(sk.pointLine(sk.xy(l2.a), l1)))
            }
            else -> null
        }
        out ?: return null
        val added = out.cons.filter { it.isDimension && sk.con(it.id) == null }.maxByOrNull { it.id } ?: return null
        return (out.withDriving(added.id, false) ?: out) to DimEdit.SkDim(added.id)
    }

    /** ⇄ on the dial of a point-to-point distance: straight → horizontal → vertical, at the value it has now. */
    fun cycleDistKind() = updateDraft { d ->
        val a = d.adjust as? DimEdit.SkDim ?: return@updateDraft d
        val c = d.sk.con(a.id) ?: return@updateDraft d
        val next = when (c.kind) { SkCon.DIST -> SkCon.DX; SkCon.DX -> SkCon.DY; SkCon.DY -> SkCon.DIST; else -> return@updateDraft d }
        val pa = d.sk.xy(c.p); val pb = d.sk.xy(c.q)
        val v = when (next) { SkCon.DX -> kotlin.math.abs(pb[0] - pa[0]); SkCon.DY -> kotlin.math.abs(pb[1] - pa[1]); else -> Math.hypot(pb[0] - pa[0], pb[1] - pa[1]) }
        if (v < 1e-6) return@updateDraft d.copy(adjust = a) // nothing to measure that way
        val base = d.sk.removeConstraint(a.id)
        val out = base.setDistance(c.p, c.q, next, v) ?: return@updateDraft d
        val nc = out.cons.filter { it.isDimension && base.con(it.id) == null }.maxByOrNull { it.id } ?: return@updateDraft d
        d.withSk(out.copy(cons = out.cons.map { if (it.id == nc.id) it.copy(id = a.id) else it }))
    }

    /** Whether the dimension on the dial holds its value (駆動寸法) or only measures (従動寸法). */
    fun adjustDriving(d: SketchDraft): Boolean = when (val a = d.adjust) {
        is DimEdit.SkSize -> d.sk.isDriving(-1, a.e)
        is DimEdit.SkDim -> d.sk.isDriving(a.id)
        else -> false
    }

    /** 駆動 ⇄ 従動 of the dimension on the dial: a 従動寸法 frees the sketch, a 駆動寸法 holds the value it measures now. */
    fun toggleDriving() {
        val d = _state.value.sketch ?: return
        val sk = d.sk
        val driving = adjustDriving(d)
        val out: Sketch? = when (val a = d.adjust) {
            is DimEdit.SkSize -> {
                val en = sk.ent(a.e) ?: return
                if (driving) sk.copy(cons = sk.cons.filter { !(it.e == en.id && it.kind == sk.sizeKind(en)) })
                else sk.setSize(en.id, sk.sizeOf(en))
            }
            is DimEdit.SkDim -> sk.withDriving(a.id, !driving)
            else -> return
        }
        if (out == null) {
            _state.update { it.copy(message = "駆動寸法にできません (ほかの駆動寸法・拘束と合いません)。どれかを従動寸法にしてください") }
            return
        }
        updateDraft { it.withSk(out) }
    }

    /** The dial for the size of curve [e] (its length, diameter or radius). */
    fun adjustSize(e: Int) = updateDraft { it.copy(adjust = DimEdit.SkSize(e)) }

    /** The dimension two picks make: point-point, point-line, line-line (spacing or angle), the same line twice = its length. */
    private fun dimFor(sk: Sketch, a: String, b: String): DimEdit? {
        val ia = idOf(a); val ib = idOf(b)
        val pa = a.startsWith("p:"); val pb = b.startsWith("p:")
        fun line(id: Int) = sk.ent(id)?.takeIf { it.kind == SkKind.LINE }
        // a reference (the origin, the part) stays where it is: it goes first, and two of them cannot be measured
        val fixA = if (pa) sk.isFixed(ia) else sk.ent(ia)?.ref == true
        val fixB = if (pb) sk.isFixed(ib) else sk.ent(ib)?.ref == true
        if (fixA && fixB) return null
        return when {
            pa && pb -> if (ia == ib) null else if (fixB) DimEdit.SkPair(ib, ia) else DimEdit.SkPair(ia, ib)
            pa && !pb -> line(ib)?.let { DimEdit.SkPointLine(ia, it.id) }
            !pa && pb -> line(ia)?.let { DimEdit.SkPointLine(ib, it.id) }
            ia == ib -> line(ia)?.takeIf { !it.ref }?.let { DimEdit.SkSize(it.id) }
            else -> {
                var l1 = line(ia) ?: return null; var l2 = line(ib) ?: return null
                if (fixB) { val t = l1; l1 = l2; l2 = t }
                if (kotlin.math.abs(kotlin.math.sin(sk.lineAngle(l1, l2))) < 0.03) DimEdit.SkLineLine(l1.id, l2.id) else DimEdit.SkAngle(l1.id, l2.id)
            }
        }
    }

    /** Applies a constraint of the 拘束 tool to the picks; null if they do not suit it. */
    private fun applyRule(sk: Sketch, r: SkRule, picks: List<String>): Sketch? {
        if (picks.any { it == ORIGIN }) {
            // 一致 with the origin: a point is put on it, a line or circle goes through it
            if (r != SkRule.COINCIDENT) return null
            val other = picks.firstOrNull { it != ORIGIN } ?: return null
            return if (other.startsWith("p:")) sk.setPosition(idOf(other), 0.0, 0.0) else sk.onOrigin(idOf(other))
        }
        val ids = picks.map { idOf(it) }
        val isP = picks.map { it.startsWith("p:") }
        return when (r) {
            // a line, or two points level / one above the other (a reference point first: it stays)
            SkRule.HORIZ, SkRule.VERT -> when {
                !isP[0] -> if (picks.size == 1) sk.constrain(r.kind!!, ids[0]) else null
                picks.size < 2 || !isP[1] -> null
                sk.isFixed(ids[1]) -> sk.constrain(r.kind!!, p = ids[1], q = ids[0])
                else -> sk.constrain(r.kind!!, p = ids[0], q = ids[1])
            }
            SkRule.COINCIDENT -> when {
                isP[0] && isP[1] -> sk.mergePoints(ids[0], ids[1])
                isP[0] -> sk.constrain(SkCon.ON, ids[1], p = ids[0])
                isP[1] -> sk.constrain(SkCon.ON, ids[0], p = ids[1])
                else -> null
            }
            SkRule.TANGENT -> {
                if (isP[0] || isP[1]) return null
                // the line first
                val first = sk.ent(ids[0]) ?: return null
                if (first.kind == SkKind.LINE) sk.constrain(SkCon.TANGENT, ids[0], ids[1]) else sk.constrain(SkCon.TANGENT, ids[1], ids[0])
            }
            SkRule.CONCENTRIC -> {
                if (isP[0] || isP[1]) return null
                val a = sk.ent(ids[0]) ?: return null
                val b = sk.ent(ids[1]) ?: return null
                if (a.kind == SkKind.LINE || b.kind == SkKind.LINE || a.id == b.id || a.c < 0 || b.c < 0) return null
                sk.mergePoints(a.c, b.c)
            }
            else -> if (isP[0] || isP[1]) null else sk.constrain(r.kind!!, ids[0], ids[1])
        }
    }

    // ---------- moving curves and points by dragging (選択) ----------
    private var dragBase: Sketch? = null
    private var dragFrom: DoubleArray? = null
    private var dragPts: Map<Int, DoubleArray> = emptyMap()
    private var dragMain = -1
    private var dragTol = 1.0
    private var dragText = 0
    /** 1.59 the dimension being moved (its tag), else null */
    private var dragLabel: String? = null

    /**
     * A finger goes down while sketching: true if it is on a point or curve that the 選択 tool can drag, or (1.59,
     * also with 寸法) on the value of a dimension, which then moves.
     */
    fun sketchDragStart(hit: DoubleArray, tol: Double, label: String? = null): Boolean {
        val d = _state.value.sketch ?: return false
        dragLabel = null
        if (label != null && (d.skTool == SkTool.SELECT || d.skTool == SkTool.DIM) && d.sk.dimGeom(label) != null &&
            d.sk.labels().any { it.tag == label }) {
            dragLabel = label
            dragBase = d.sk; dragFrom = hit; dragTol = tol
            return true
        }
        if (d.skTool != SkTool.SELECT) return false
        val item = selectAt(d.sk, hit, tol) ?: return false
        // 1.46: a 文字 moves as a whole
        if (item.startsWith("t:")) {
            dragText = idOf(item)
            dragBase = d.sk; dragFrom = hit; dragTol = tol
            updateDraft { it.copy(picked = item) }
            return true
        }
        dragText = 0
        val ids = (if (item.startsWith("p:")) listOf(idOf(item)).filter { !d.sk.isFixed(it) } else d.sk.ent(idOf(item))?.let { d.sk.dragPoints(it) } ?: return false)
        if (ids.isEmpty()) return false // a reference point / line of the part stays
        dragBase = d.sk; dragFrom = hit; dragTol = tol
        dragPts = ids.associateWith { d.sk.xy(it) }
        // the point that lands on the grid: the dragged point, a circle's centre, or a line's start
        dragMain = d.sk.ent(idOf(item)).let { e -> if (item.startsWith("p:") || e == null) idOf(item) else if (e.c >= 0) e.c else e.a }
        updateDraft { it.copy(picked = item) }
        return true
    }

    /** The finger moved to [hit]: the dragged points follow it (on the grid), the rest follows the constraints. */
    fun sketchDragTo(hit: DoubleArray) {
        val base = dragBase ?: return; val from = dragFrom ?: return
        dragLabel?.let { tag ->
            val g = base.dimGeom(tag) ?: return
            val (u0, w0) = base.dimOffset(tag)
            val mx = hit[0] - from[0]; val my = hit[1] - from[1]
            val u = u0 + mx * g.dir[0] + my * g.dir[1]
            val w = w0 - mx * g.dir[1] + my * g.dir[0]
            updateDraft { it.copy(sk = base.withDimPos(tag, u, w)) }
            return
        }
        if (dragText > 0) {
            val g = gridFor(dragTol)
            val dx = Math.round((hit[0] - from[0]) / g) * g; val dy = Math.round((hit[1] - from[1]) / g) * g
            updateDraft { it.copy(sk = base.moveGroup(dragText, dx, dy)) }
            return
        }
        val main = dragPts[dragMain] ?: return
        val g = gridFor(dragTol)
        val tx = Math.round((main[0] + hit[0] - from[0]) / g) * g; val ty = Math.round((main[1] + hit[1] - from[1]) / g) * g
        val dx = tx - main[0]; val dy = ty - main[1]
        val moved = base.moveTo(dragPts.mapValues { (_, q) -> doubleArrayOf(q[0] + dx, q[1] + dy) }) ?: return
        updateDraft { it.copy(sk = moved) }
    }

    /** The finger lifted: the whole drag is one step of the sketch's 元に戻す. */
    fun sketchDragEnd() {
        val base = dragBase ?: return
        dragBase = null; dragFrom = null; dragLabel = null
        updateDraft { d -> if (d.sk == base) d else d.copy(history = (d.history + base).takeLast(100)) }
    }

    /** 元に戻す of the sketch: the change before the last one. */
    fun undoSketch() = updateDraft { d ->
        if (d.history.isEmpty()) d.copy(pending = emptyList(), picks = emptyList())
        else d.copy(sk = d.history.last(), history = d.history.dropLast(1), pending = emptyList(), picks = emptyList(), picked = null)
            .let { n -> if (adjustValue(n) == null) n.copy(adjust = null) else n }
    }

    // ---------- the dial of a sketch dimension ----------
    private var skDialBase: Sketch? = null
    private var skDialStart = 0.0

    /** Current value of the dimension being changed with the dial (null if it is gone). */
    fun adjustValue(d: SketchDraft): Double? = when (val a = d.adjust) {
        is DimEdit.SkSize -> d.sk.ent(a.e)?.let { d.sk.sizeOf(it) }
        is DimEdit.SkDim -> d.sk.con(a.id)?.let { kotlin.math.abs(d.sk.measure(it)) }
        is DimEdit.SkText -> d.sk.groupBox(a.g)?.let { roundMm(it[3] - it[1]) }
        else -> null
    }

    fun adjustIsAngle(d: SketchDraft): Boolean = (d.adjust as? DimEdit.SkDim)?.let { d.sk.con(it.id)?.kind == SkCon.ANGLE } == true

    private fun applyAdjust(sk: Sketch, e: DimEdit, v: Double): Sketch? = when (e) {
        is DimEdit.SkSize -> sk.setSize(e.e, v)
        is DimEdit.SkDim -> sk.setConstraintValue(e.id, v)
        is DimEdit.SkText -> sk.groupBox(e.g)?.let { b -> (b[3] - b[1]).takeIf { it > 1e-9 }?.let { sk.scaleGroup(e.g, v / it) } }
        else -> null
    }

    /** The dial of the sketch dimension starts turning: the whole turn is one step of the sketch's 元に戻す. */
    @Suppress("UNUSED_PARAMETER")
    fun beginSkDial(key: String): Boolean {
        val d = _state.value.sketch ?: return false
        skDialStart = adjustValue(d) ?: return false
        skDialBase = d.sk
        return true
    }

    /** The dial is [delta] (mm or °) from where it started. */
    fun skDialTo(delta: Double) {
        val base = skDialBase ?: return
        val d = _state.value.sketch ?: return
        val e = d.adjust ?: return
        // 1.41: the dial gives the value itself (whole mm, or 0.1 / 0.01 mm on from where it was)
        val v = roundMm(skDialStart + delta).coerceAtLeast(0.01)
        var out = applyAdjust(base, e, v)
        if (out == null) {
            if (_state.value.message == null) _state.update { it.copy(message = "この値にできません (ほかの駆動寸法・拘束と合いません)。どれかを従動寸法にしてください") }
            return
        }
        // a dimension that is set again comes back under a new id: give it its old one, so the dial keeps it
        if (e is DimEdit.SkDim && out.con(e.id) == null) {
            val nc = out.cons.filter { it.isDimension && base.con(it.id) == null }.maxByOrNull { it.id }
            if (nc != null) out = out.copy(cons = out.cons.map { if (it.id == nc.id) it.copy(id = e.id) else it })
        }
        updateDraft { it.copy(sk = out) }
    }

    fun endSkDial() {
        val base = skDialBase ?: return
        skDialBase = null
        updateDraft { d -> if (d.sk == base) d else d.copy(history = (d.history + base).takeLast(100)) }
    }

    fun closeAdjust() = updateDraft { it.copy(adjust = null) }

    /** Deletes the curve or point chosen with 選択 (with the dimensions on it). */
    fun deletePicked() = updateDraft { d ->
        val t = d.picked ?: return@updateDraft d
        val id = idOf(t)
        val sk = if (t.startsWith("t:")) d.sk.deleteGroup(id) else if (t.startsWith("p:")) d.sk.deletePoint(id) else d.sk.deleteEnt(id)
        d.withSk(sk, emptyList()).copy(picked = null).let { n -> if (adjustValue(n) == null) n.copy(adjust = null) else n }
    }

    /** ✕ of the sketch: back to choosing the face (or to step 2 when the sketch of a shape was being changed). */
    fun cancelSketch() = _state.update { st ->
        val d = st.sketch ?: return@update st
        val back = d.editIndex < 0 && (st.project?.features?.size ?: 0) > 0 && !d.legacy
        st.copy(sketch = null, facePick = if (back) d.tool else null)
    }

    /**
     * 次へ: the sketch is finished. The shape is made from its profiles and step 2 opens (distance, direction,
     * operation); for a shape being changed its sketch is replaced.
     */
    fun runSketch() {
        val d = _state.value.sketch ?: return
        val sk = d.sk.cleanup()
        val p0 = _state.value.project ?: return
        if (p0.features.getOrNull(d.editIndex)?.type == "sk") {
            // a sketch feature: its curves change, and the 押し出し made from it follow
            _state.update { it.copy(sketch = null) }
            updateFeature(d.editIndex, null) { it.copy(str = it.str + (SK_KEY to sk.encode())) }
            return
        }
        if (!d.legacy) {
            if (sk.ents.isEmpty()) {
                _state.update { it.copy(message = "まだ何も描かれていません。線や円を描いてから終了してください") }
                return
            }
            val f = Feature.create("sk", strs = mapOf(SK_KEY to sk.encode(), FACE_KEY to d.face.id))
            lastEditKey = null
            _state.update { it.copy(sketch = null) }
            commit(p0.copy(features = p0.features + f), newSelected = p0.features.size)
            if (!d.face.weak) attachFaceRef(p0.features.size, d.faceOff)
            // (no message when it worked: it covered the tool bar)
            if (sk.regions().isEmpty()) _state.update { it.copy(message = "閉じた形がないため押し出しには使えません") }
            return
        }
        if (sk.selectedRegions().isEmpty()) {
            _state.update { it.copy(message = "閉じた形 (プロファイル) がありません。線を閉じるか円を描いてください") }
            return
        }
        if (d.editIndex >= 0) {
            val p = _state.value.project ?: return
            val abs = p.absPosition(d.editIndex) ?: return
            _state.update { it.copy(sketch = null) }
            updateFeature(d.editIndex, null) { it.copy(str = it.str + (SK_KEY to sk.translated(-abs[0], -abs[1]).encode())) }
            return
        }
        _state.update { it.copy(sketch = null) }
        create(d.tool, d.face, d.at, Profile.SKETCH, sk, "add")
    }

    /** ◀ スケッチ in step 2: the sketch of the shape opens again on its face. */
    fun editSketch(index: Int) {
        val p = _state.value.project ?: return
        val f = p.features.getOrNull(index) ?: return
        if (f.type == "sk") return openSketch(index)
        if (f.isLinked) {
            val j = p.indexOfId(f.str[SKREF_KEY] ?: "")
            if (j in 0 until index && p.features[j].type == "sk") openSketch(j)
            else if (j in 0 until index) _state.update { it.copy(message = "形状の面から作っています (スケッチはありません)") }
            else _state.update { it.copy(message = "元のスケッチが見つかりません (削除されたか、後ろに移動されています)") }
            return
        }
        val sk = f.sketch() ?: return
        val abs = p.absPosition(index) ?: return
        val tool = CadTools.byId("extrude")
        val z = p.placed().faceTop(index) ?: abs[2]
        val face = faces(tool).firstOrNull { it.id == f.faceId }
            ?: TopFace(f.faceId, -1, z, emptyList(), doubleArrayOf(abs[0], abs[1], z), p.faceLabel(index) { CadTools.forFeature(it).label })
        _state.update {
            it.copy(sketch = SketchDraft(tool, face, doubleArrayOf(abs[0], abs[1]), Profile.SKETCH, f.s("op"),
                sk.translated(abs[0], abs[1]), SkTool.SELECT, editIndex = index, legacy = true), moveMode = false)
        }
    }

    /** Opens sketch feature [j] for drawing on its face again. */
    private fun openSketch(j: Int) {
        val p = _state.value.project ?: return
        val f = p.features.getOrNull(j) ?: return
        val sk = f.sketch() ?: return
        val tool = CadTools.byId("sketch")
        val pl = p.facePlane(j) ?: Plane.level(0.0)
        val face = faces(tool).firstOrNull { it.id == f.faceId }
            ?: TopFace(f.faceId, -1, pl.o[2], emptyList(), pl.o, p.faceLabel(j) { CadTools.forFeature(it).label }, pl)
        _state.update {
            it.copy(sketch = SketchDraft(tool, face, doubleArrayOf(0.0, 0.0), sk = sk, skTool = SkTool.SELECT, editIndex = j),
                moveMode = false, showTree = false, selected = if (it.session == null) j else it.selected)
        }
        loadSketchRefs(j)
    }

    /** What the 3D view shows of the sketch: curves, points, chosen profiles, dimensions (and constraints with 拘束). */
    fun sketchShape(d: SketchDraft): SketchShape {
        val pl = d.face.plane
        val sk = d.sk
        val marked = (listOfNotNull(d.picked) + d.picks)
        // (a picked 文字: all its lines)
        val pickedE = marked.filter { it.startsWith("e:") }.map { idOf(it) }.toSet() +
            marked.filter { it.startsWith("t:") }.flatMap { t -> sk.ents.filter { e -> e.tg == idOf(t) }.map { it.id } }
        val pickedP = marked.filter { it.startsWith("p:") }.map { idOf(it) }
        // 1.55 curves and points held where they are by the dimensions and constraints: white; the others yellow
        val fr = freedomOf(sk)
        val lines = sk.ents.filter { it.id !in pickedE && !it.ref && it.id !in fr.ents }.map { sk.tessellate(it) }
        val heldLines = sk.ents.filter { it.id !in pickedE && !it.ref && it.id in fr.ents }.map { sk.tessellate(it) }
        val pickedRefs = marked.filter { it.startsWith("r:") }.mapNotNull { d.refPts.getOrNull(idOf(it)) }.map { r -> listOf(r.xy, r.xy) } +
            marked.filter { it.startsWith("rl:") }.mapNotNull { d.refLines.getOrNull(idOf(it)) }.map { l -> listOf(l.a, l.b) }
        // the part's corners and edges, shown while dimensions or constraints are added
        val offerRefs = d.skTool == SkTool.DIM || d.skTool == SkTool.CONSTRAIN
        val refLines = sk.ents.filter { it.ref && it.id !in pickedE }.map { sk.tessellate(it) } +
            (if (offerRefs) d.refLines.map { listOf(it.a, it.b) } else emptyList())
        val refPts = sk.pts.filter { it.fix }.map { doubleArrayOf(it.x, it.y) } + (if (offerRefs) d.refPts.map { it.xy } else emptyList())
        val origin = doubleArrayOf(0.0, 0.0)
        val mids = sk.lineMids().toMap()
        val picked = pickedE.mapNotNull { sk.ent(it) }.map { sk.tessellate(it) } + pickedP.map { id -> sk.xy(id).let { c -> listOf(c, c) } } +
            (if (ORIGIN in marked) listOf(listOf(origin, origin)) else emptyList()) +
            marked.filter { it.startsWith("m:") }.mapNotNull { mids[idOf(it)] }.map { c -> listOf(c, c) } + pickedRefs
        // the dimension being changed with the dial
        val adj = when (val a = d.adjust) { is DimEdit.SkSize -> "e:${a.e}"; is DimEdit.SkDim -> "c:${a.id}"; else -> null }
        val regions = sk.regions()
        // a sketch shows all its closed profiles; 押し出し picks from them
        val sel = if (d.legacy) sk.selectedRegions(regions) else regions
        val fills = sel.map { r -> (listOf(r.outer) + r.holes).map { it.poly } }
        val marks = if (d.skTool == SkTool.CONSTRAIN || d.consTree != null) sk.constraintMarks() else emptyList()
        // 1.55 the constraint picked in the tree: its mark / value cyan, its curves and points lit
        // (a length, diameter or radius is written as the curve's size: "e:<curve>")
        val litLabel = sk.con(d.litCon)?.let { c -> if (c.kind == SkCon.LENGTH || c.kind == SkCon.DIAMETER || c.kind == SkCon.RADIUS) "e:${c.e}" else "c:${c.id}" }
        val labels = (sk.labels() + marks).map { l ->
            ViewLabel(pl.toWorld(l.x, l.y), l.text,
                if (l.tag == litLabel) 0xFF4DD8FF.toInt() else if (l.tag == adj) 0xFFFFB74D.toInt() else if (l.driven) 0xFFFFFFFF.toInt() else if (l.tag.startsWith("c:")) 0xFF7CE0A0.toInt() else 0xFFB8BCC4.toInt(),
                l.driven || l.tag == adj || l.tag == litLabel, tag = l.tag, full = if (l.tag.startsWith("c:") && !l.driven) "拘束 ${l.text}" else null)
        } + (if (d.skTool == SkTool.CONSTRAIN || d.skTool == SkTool.DIM) listOf(ViewLabel(pl.toWorld(0.0, 0.0), "原点", 0xFF7CE0A0.toInt(), false, below = true)) else emptyList())
        val n = sk.ents.filter { !it.ref }.groupingBy { it.kind }.eachCount()
        val geo = sk.cons.count { !it.isDimension && it.kind != SkCon.CONCYC }
        val desc = "スケッチ 線 ${n[SkKind.LINE] ?: 0}・円 ${n[SkKind.CIRCLE] ?: 0}・円弧 ${n[SkKind.ARC] ?: 0}・プロファイル ${if (d.legacy) "${sel.size}/" else ""}${regions.size}・拘束 $geo" +
            (if (sk.cons.any { it.isDimension }) "・寸法 " + sk.labels().filter { it.driven }.joinToString(" ") { it.text } else "")
        // (the many points of a 文字 are not shown)
        val tp = sk.textPoints()
        val points = sk.pts.filter { !it.fix && it.id !in tp && it.id !in fr.points }.map { doubleArrayOf(it.x, it.y) } + (if (offerRefs) listOf(origin) else emptyList())
        val heldPoints = sk.pts.filter { !it.fix && it.id !in tp && it.id in fr.points }.map { doubleArrayOf(it.x, it.y) }
        // 1.55 what the tree points at
        fun shapeOf(tag: String): List<List<DoubleArray>> {
            val id = tag.substringAfter(':').toIntOrNull() ?: return emptyList()
            return if (tag.startsWith("e:")) listOfNotNull(sk.ent(id)?.let { sk.tessellate(it) })
                else if (sk.pts.any { it.id == id }) sk.xy(id).let { c -> listOf(listOf(c, c)) } else emptyList()
        }
        val lit = d.litTag?.let { shapeOf(it) } ?: sk.con(d.litCon)?.let { c -> c.curves.flatMap { shapeOf("e:$it") } + c.points.flatMap { shapeOf("p:$it") } } ?: emptyList()
        // middles of the lines, where the dimension and constraint tools can pick them
        val midMarks = if (d.skTool == SkTool.CONSTRAIN || d.skTool == SkTool.DIM) mids.values.toList() else emptyList()
        return SketchShape(pl, lines, picked, points, d.pending.map { sk.xy(it) }, fills,
            sk.dimLines(), labels, desc, midMarks, refLines, refPts, heldLines = heldLines, heldPoints = heldPoints, lit = lit)
    }

    // ---------- values typed in after tapping a dimension ----------
    /** A dimension in the 3D view was tapped ([tag]: a value of the feature, or "e:"/"c:" of the sketch). */
    fun tapLabel(tag: String) {
        if (tag.startsWith("pf:")) { tag.substring(3).toIntOrNull()?.let { tapProfile(it) }; return }
        if (tag.startsWith("ax:")) { setAxis(tag.substring(3)); return }
        if (tag.startsWith("eg:")) { tag.substring(3).toIntOrNull()?.let { tapEdge(it) }; return }
        if (tag.startsWith("sf:")) { tag.substring(3).toIntOrNull()?.let { tapShellFace(it) }; return }
        if (tag.startsWith("up:")) { tag.substring(3).toIntOrNull()?.let { tapUpToFace(it) }; return }
        val st = _state.value
        val d = st.sketch
        if (d != null) {
            val id = tag.substringAfter(':').toIntOrNull() ?: return
            val e = when { tag.startsWith("e:") -> DimEdit.SkSize(id); tag.startsWith("c:") -> DimEdit.SkDim(id); else -> null } ?: return
            // a constraint mark asks whether to delete it; a dimension gets the dial (its value can be typed from there)
            if (e is DimEdit.SkDim && d.sk.con(id)?.isDimension != true) _state.update { it.copy(dimEdit = e) }
            else updateDraft { it.copy(adjust = e) }
            return
        }
        val f = st.project?.features?.getOrNull(st.selected) ?: return
        if (st.session == null) return
        if (tag in f.positionAxes()) {
            _state.update { it.copy(activeParam = POS, posAxis = tag, dimEdit = DimEdit.Value(tag)) }
        } else if (f.def.param(tag) != null) {
            _state.update { it.copy(activeParam = tag, moveMode = false, dimEdit = DimEdit.Value(tag)) }
        }
    }

    fun openDimEdit(e: DimEdit) = _state.update { it.copy(dimEdit = e) }

    // ---------- 1.55 the tree of constraints and dimensions ----------
    /** Opens the tree below the sketch: all ([tag] null) or those of one curve / point; toggles it when open. */
    fun openConsTree(tag: String?) = updateDraft {
        val want = tag ?: "*"
        if (it.consTree == want) it.copy(consTree = null, litCon = -1, litTag = null)
        else it.copy(consTree = want, litCon = -1, litTag = tag)
    }
    fun closeConsTree() = updateDraft { it.copy(consTree = null, litCon = -1, litTag = null) }
    /** A constraint picked in the tree: its curves and points lit in the sketch (again: unlit). */
    fun lightCon(id: Int) = updateDraft { it.copy(litCon = if (it.litCon == id) -1 else id, litTag = null) }
    /** A curve or point picked in the tree: lit in the sketch (again: unlit). */
    fun lightTag(tag: String) = updateDraft { it.copy(litTag = if (it.litTag == tag) null else tag, litCon = -1) }

    private var freeSk: Sketch? = null
    private var freeOf: SkFreedom? = null
    /** Which points and curves are held where they are (kept for the last sketch asked: drawn on every change). */
    @Synchronized fun freedomOf(sk: Sketch): SkFreedom {
        if (sk === freeSk) freeOf?.let { return it }
        val f = runCatching { sk.freedom() }.getOrElse { SkFreedom(emptySet(), emptySet(), -1) }
        freeSk = sk; freeOf = f
        return f
    }
    fun closeDimEdit() = _state.update { it.copy(dimEdit = null) }

    /** 1.53 deletes geometric constraint [id] of the sketch (the list stays open). */
    fun deleteConstraint(id: Int) {
        val d = _state.value.sketch ?: return
        if (d.sk.con(id) == null) return
        _state.update { it.copy(sketch = d.withSk(d.sk.removeConstraint(id)).copy(adjust = null, litCon = if (d.litCon == id) -1 else d.litCon)) }
    }

    /** 1.53 deletes every geometric constraint in [ids]. */
    fun deleteConstraints(ids: List<Int>) {
        val d = _state.value.sketch ?: return
        val set = ids.toSet()
        _state.update { it.copy(sketch = d.withSk(d.sk.copy(cons = d.sk.cons.filter { c -> c.id !in set })).copy(adjust = null), dimEdit = null) }
    }

    /** OK of the number dialog: [choice] picks X / Y / straight distance for a new point-to-point dimension. */
    fun applyDim(value: Double, choice: Int = 0) {
        val st = _state.value
        val e = st.dimEdit ?: return
        if (e is DimEdit.Value) {
            _state.update { it.copy(dimEdit = null) }
            setValue(st.selected, e.key, value)
            return
        }
        val d = st.sketch ?: return
        val sk = d.sk
        val out: Sketch? = when (e) {
            is DimEdit.SkSize -> sk.setSize(e.e, value)
            is DimEdit.SkDim -> sk.setConstraintValue(e.id, value)
            is DimEdit.SkPair -> sk.setDistance(e.p, e.q, listOf(SkCon.DX, SkCon.DY, SkCon.DIST)[choice], value)
            is DimEdit.SkPos -> if (e.axis == 0) sk.setPosition(e.p, value, null) else sk.setPosition(e.p, null, value)
            is DimEdit.SkAngle -> sk.setAngle(e.e, e.e2, value)
            is DimEdit.SkPointLine -> sk.setPointLine(e.p, e.e, value)
            is DimEdit.SkLineLine -> sk.setLineLine(e.e, e.e2, value)
            is DimEdit.SkText -> sk.groupBox(e.g)?.let { b -> (b[3] - b[1]).takeIf { it > 1e-9 }?.let { sk.scaleGroup(e.g, value / it) } }
            else -> null
        }
        if (out == null) {
            _state.update { it.copy(message = "その寸法にはできません (ほかの寸法・拘束と合いません)") }
            return
        }
        // a new dimension goes on the dial, so it can be fine-tuned right away
        val added = out.cons.filter { it.isDimension && sk.con(it.id) == null }.maxByOrNull { it.id }
        // (not a point's X / Y typed in: its buttons stay)
        val adjust = if (e is DimEdit.SkPos) d.adjust else added?.let { DimEdit.SkDim(it.id) } ?: (if (e is DimEdit.SkSize || e is DimEdit.SkDim || e is DimEdit.SkText) e else d.adjust)
        _state.update { it.copy(dimEdit = null, sketch = d.withSk(out).copy(adjust = adjust)) }
    }

    /** 削除 in the dialog of a sketch dimension or constraint: it is no longer kept. */
    fun removeDim() = removeSkDim(_state.value.dimEdit)

    /** ✕ next to the dial: the dimension on it is deleted. */
    fun removeAdjust() = removeSkDim(_state.value.sketch?.adjust)

    private fun removeSkDim(edit: DimEdit?) {
        val st = _state.value
        val d = st.sketch ?: return
        val sk = when (val e = edit) {
            is DimEdit.SkDim -> d.sk.removeConstraint(e.id)
            is DimEdit.SkSize -> d.sk.ent(e.e)?.let { en -> d.sk.copy(cons = d.sk.cons.filter { !(it.e == en.id && it.kind == d.sk.sizeKind(en)) }) }
            else -> null
        } ?: return
        _state.update { it.copy(dimEdit = null, sketch = d.withSk(sk).copy(adjust = null)) }
    }

    /** Makes the feature of [tool] (added at the end) on [face] and opens the tool screen for it. */
    private fun create(tool: CadTool, face: TopFace?, at: DoubleArray?, profile: Profile = Profile.RECT,
                       sketch: Sketch? = null, op: String = "add") {
        val p = _state.value.project ?: return
        // a 穴 goes through the part from where it is put (as far as the part reaches behind the face)
        val depth = if (tool.id == "hole" && face != null && face.id != GROUND) {
            val c = at ?: face.plane.toLocal(face.centre)
            val o = face.plane.toWorld(c[0], c[1], -1e-3)
            _mesh.value?.tris?.let { t -> rayDepth(t, o, DoubleArray(3) { -face.plane.n[it] }) }?.let { Math.ceil(it * 10 - 1e-6) / 10 }
        } else null
        val f = CadTools.newFeature(tool, face, at, profile, sketch, op, depth)
        lastEditKey = null
        commit(p.copy(features = p.features + f), newSelected = p.features.size)
        if (face != null && !face.weak) attachFaceRef(p.features.size, 0.0)
        // adding the feature is not undone inside the tool (✕ does that)
        val s = ToolSession(p.features.size, tool, true, p, undo.size)
        _state.update { it.copy(session = s, showTree = false, canUndo = false, moveMode = false, posAxis = null, activeParam = modesOf(f).firstOrNull()?.key,
            edgeCands = emptyList()) }
        if (f.str.containsKey(dev.pocketcad.model.EDGES_KEY)) loadEdges(p.features.size)
        if (f.str.containsKey(SFACES_KEY)) loadShellFaces(p.features.size)
        if (placeable(f)) loadPlaceCands(p.features.size)
    }

    // ---------- 配置面: the plane a 直方体 / 円柱 / 穴 / 押し出し (矩形・円 ...) is put on ----------
    /** True for a shape made straight on a face (not from a sketch): its face can be changed. */
    fun placeable(f: Feature): Boolean =
        f.onFace && !f.isLinked && f.hasPlacement && f.type !in setOf("sk", "sketch", "pattern", "revolve", "hole")

    private fun loadPlaceCands(index: Int) {
        val p = _state.value.project ?: return
        val bbox = _state.value.info?.bbox
        _state.update { it.copy(placeCands = emptyList()) }
        viewModelScope.launch {
            val list = withContext(cadDispatcher) {
                val q = p.copy(features = p.features.take(index))
                val faces = if (q.features.any { it.enabled && it.type != "sk" }) partGeom(p, index)?.faces.orEmpty() else emptyList()
                runCatching { q.faceCandidates(bbox, faces) { CadTools.forFeature(it).label } }.getOrDefault(emptyList())
            }
            _state.update { st -> if (st.session?.index == index) st.copy(placeCands = list) else st }
        }
    }

    /** True when feature [f] is on face [c] (a fixed plane: the same plane, also after it followed the part). */
    fun isPlacedOn(f: Feature, c: TopFace): Boolean {
        if (f.faceId == c.id) return true
        val a = f.plane ?: return false
        val b = Plane.decode(c.id) ?: return false
        return Plane.dot(a.n, b.n) > 1 - 1e-9 && kotlin.math.abs(Plane.dot(a.o, a.n) - Plane.dot(b.o, b.n)) < 1e-6
    }

    /**
     * Moves shape [index] onto face [c]: between the planes of the origin it keeps its X/Y, onto another face it
     * goes to the face's centre; a 穴-like cut goes into the face (up from the XY plane).
     */
    fun setPlacement(index: Int, c: TopFace) {
        val p = _state.value.project ?: return
        val f = p.features.getOrNull(index) ?: return
        if (!placeable(f) || isPlacedOn(f, c)) return
        fun origin(id: String) = id == GROUND || (Plane.decode(id)?.let { kotlin.math.abs(Plane.dot(it.o, it.n)) < 1e-9 && it.u.indices.all { k -> kotlin.math.abs(it.n[k]) < 1e-9 || kotlin.math.abs(kotlin.math.abs(it.n[k]) - 1) < 1e-9 } } ?: false)
        val tool = CadTools.forFeature(f)
        val nf = CadTools.newFeature(tool, c, null, Profile.of(f) ?: Profile.RECT, null, f.s("op"))
        val keep = origin(f.faceId) && origin(c.id)
        updateFeature(index, null) { g ->
            val num = g.num + mapOf("x" to (if (keep) g.n("x") else nf.n("x")), "y" to (if (keep) g.n("y") else nf.n("y")),
                "z" to (g.def.param("z")?.default ?: 0.0))
            var str = g.str - FREF_KEY + (FACE_KEY to c.id)
            val dir = if (tool.isQuick && tool.id != "hole") g.str[DIR_KEY] ?: nf.str[DIR_KEY] else nf.str[DIR_KEY]
            str = if (dir != null) str + (DIR_KEY to dir) else str - DIR_KEY
            g.copy(num = num, str = str)
        }
        if (!c.weak) attachFaceRef(index, 0.0)
        _state.update { it.copy(message = "配置面: ${c.label}") }
    }

    // ---------- 中空化: open faces picked in the 3D view ----------
    /** Loads the flat faces of the part before 中空化 [index], each with which face of which feature it is. */
    private fun loadShellFaces(index: Int) {
        val p = _state.value.project ?: return
        _state.update { it.copy(shellCands = emptyList()) }
        viewModelScope.launch {
            val list = withContext(cadDispatcher) {
                val g = partGeom(p, index) ?: return@withContext emptyList()
                g.faces.map { tf -> ShellCand(tf, p.faceRefAt(tf.centre, tf.plane.n, g, index)) }
            }
            _state.update { st -> if (st.session?.index == index) st.copy(shellCands = list) else st }
        }
    }

    /** 中空化 being changed: its candidate faces (tapped in the 3D view) and the ones left open. */
    fun shellView(st: EditorState): Pair<List<dev.pocketcad.gl.FaceShape>, Set<Int>> {
        val s = st.session ?: return emptyList<dev.pocketcad.gl.FaceShape>() to emptySet()
        if (st.sketch != null) return emptyList<dev.pocketcad.gl.FaceShape>() to emptySet()
        val f = st.project?.features?.getOrNull(s.index) ?: return emptyList<dev.pocketcad.gl.FaceShape>() to emptySet()
        if (f.type == "sketch" && f.s("end") == "face") return st.shellCands.map { dev.pocketcad.gl.FaceShape(it.face.parts, it.face.plane, "", it.face.centre) } to upToChosen(st)
        if (!f.str.containsKey(SFACES_KEY)) return emptyList<dev.pocketcad.gl.FaceShape>() to emptySet()
        return st.shellCands.map { dev.pocketcad.gl.FaceShape(it.face.parts, it.face.plane, "", it.face.centre) } to shellChosen(st)
    }

    /** 1.39 面まで: the face (of [st.shellCands]) the 押し出し being changed goes up to. */
    fun upToChosen(st: EditorState): Set<Int> {
        val f = st.session?.let { st.project?.features?.getOrNull(it.index) } ?: return emptySet()
        val w = f.str[UPTO_KEY]?.split(',')?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 6 } ?: return emptySet()
        val i = st.shellCands.indexOfFirst { c ->
            val pl = c.face.plane
            val d = (c.face.centre[0] - w[0]) * w[3] + (c.face.centre[1] - w[1]) * w[4] + (c.face.centre[2] - w[2]) * w[5]
            kotlin.math.abs(d) < 1e-3 && pl.n[0] * w[3] + pl.n[1] * w[4] + pl.n[2] * w[5] > 0.9999
        }
        return if (i >= 0) setOf(i) else emptySet()
    }

    /** 面まで: face [i] of [EditorState.shellCands] is where the 押し出し stops. */
    fun tapUpToFace(i: Int) {
        val st = _state.value
        val s = st.session ?: return
        val c = st.shellCands.getOrNull(i) ?: return
        val pl = c.face.plane
        val o = c.face.centre
        val v = listOf(o[0], o[1], o[2], pl.n[0], pl.n[1], pl.n[2]).joinToString(",") { dev.pocketcad.model.specNum(it) }
        updateFeature(s.index, null) { it.copy(str = it.str + (UPTO_KEY to v)) }
        _state.update { it.copy(message = "面まで: 面 ${i + 1} で止めます") }
    }

    /** Faces of [st.shellCands] that the 中空化 being changed leaves open. */
    fun shellChosen(st: EditorState): Set<Int> {
        val f = st.session?.let { st.project?.features?.getOrNull(it.index) } ?: return emptySet()
        if (!f.str.containsKey(SFACES_KEY)) return emptySet()
        val keys = f.shellFaces().map { "${it.first}:${it.second}" }.toSet()
        return st.shellCands.indices.filter { st.shellCands[it].key in keys }.toSet()
    }

    /** A face was tapped: left open, or closed again. */
    fun tapShellFace(i: Int) {
        val st = _state.value
        val s = st.session ?: return
        // 1.39: the faces offered for 面まで come here too
        val cur = st.project?.features?.getOrNull(s.index)
        if (cur != null && cur.type == "sketch" && cur.s("end") == "face") return tapUpToFace(i)
        if (cur == null || !cur.str.containsKey(SFACES_KEY)) return
        val c = st.shellCands.getOrNull(i) ?: return
        val key = c.key ?: run { _state.update { it.copy(message = "この面は選べません") }; return }
        updateFeature(s.index, null) { f ->
            val cur = f.shellFaces().map { "${it.first}:${it.second}" }
            f.copy(str = f.str + (SFACES_KEY to (if (key in cur) cur - key else cur + key).joinToString(";")))
        }
    }

    // ---------- 丸め / 面取り: edges picked in the 3D view ----------
    /** Loads the edges of the part as it is before feature [index] (built apart), for picking. */
    private fun loadEdges(index: Int) {
        val p = _state.value.project ?: return
        val spec = p.copy(features = p.features.take(index)).toSpec()
        viewModelScope.launch {
            val list = withContext(cadDispatcher) {
                val h = NativeCad.build(spec)
                if (h == 0L) emptyList() else try { parseEdges(NativeCad.edges(h)) } finally { NativeCad.release(h) }
            }
            _state.update { st -> if (st.session?.index == index) st.copy(edgeCands = list) else st }
        }
    }

    private fun parseEdges(v: FloatArray): List<PickEdge> {
        val out = ArrayList<PickEdge>()
        var i = 0
        while (i + 4 <= v.size) {
            val n = v[i].toInt()
            val mid = doubleArrayOf(v[i + 1].toDouble(), v[i + 2].toDouble(), v[i + 3].toDouble())
            i += 4
            if (i + 3 * n > v.size) break
            out += PickEdge(mid, (0 until n).map { k -> doubleArrayOf(v[i + 3 * k].toDouble(), v[i + 3 * k + 1].toDouble(), v[i + 3 * k + 2].toDouble()) })
            i += 3 * n
        }
        return out
    }

    private fun edgePoints(f: Feature): List<DoubleArray> =
        (f.str[dev.pocketcad.model.EDGES_KEY] ?: "").split(';').mapNotNull { q ->
            val t = q.split(',').mapNotNull { it.trim().toDoubleOrNull() }
            if (t.size == 3) doubleArrayOf(t[0], t[1], t[2]) else null
        }

    private fun distToEdge(e: PickEdge, p: DoubleArray): Double {
        var best = Double.MAX_VALUE
        for (k in 0 until e.pts.size - 1) {
            val a = e.pts[k]; val b = e.pts[k + 1]
            val d = DoubleArray(3) { b[it] - a[it] }
            val l2 = d[0] * d[0] + d[1] * d[1] + d[2] * d[2]
            val t = if (l2 < 1e-18) 0.0 else (((p[0] - a[0]) * d[0] + (p[1] - a[1]) * d[1] + (p[2] - a[2]) * d[2]) / l2).coerceIn(0.0, 1.0)
            best = min(best, Math.sqrt((0..2).sumOf { (a[it] + d[it] * t - p[it]).let { v -> v * v } }))
        }
        return best
    }

    /** For each picked point, the edge it is on (as the core finds it): their indices in [EditorState.edgeCands]. */
    private fun chosenEdges(st: EditorState, f: Feature): List<Pair<DoubleArray, Int>> {
        val c = st.edgeCands
        if (c.isEmpty()) return emptyList()
        val all = c.flatMap { it.pts }
        val diag = Math.sqrt((0..2).sumOf { k -> (all.maxOf { it[k] } - all.minOf { it[k] }).let { it * it } })
        val tol = max(0.5, diag * 0.02)
        return edgePoints(f).mapNotNull { p ->
            val i = c.indices.minByOrNull { distToEdge(c[it], p) } ?: return@mapNotNull null
            if (distToEdge(c[i], p) < tol) p to i else null
        }
    }

    /** What the 3D view shows of the edges while a 丸め / 面取り is open: all of them, and the chosen ones. */
    fun edgeView(st: EditorState): Triple<List<List<DoubleArray>>, List<DoubleArray>, Set<Int>> {
        val s = st.session ?: return Triple(emptyList(), emptyList(), emptySet())
        val f = st.project?.features?.getOrNull(s.index)
        if (f == null || !f.str.containsKey(dev.pocketcad.model.EDGES_KEY) || st.edgeCands.isEmpty()) return Triple(emptyList(), emptyList(), emptySet())
        return Triple(st.edgeCands.map { it.pts }, st.edgeCands.map { it.mid }, chosenEdges(st, f).map { it.second }.toSet())
    }

    /** How many edges are chosen. */
    fun edgeCount(st: EditorState): Int {
        val f = st.session?.let { st.project?.features?.getOrNull(it.index) } ?: return 0
        return chosenEdges(st, f).map { it.second }.toSet().size
    }

    /** An edge was tapped: chosen, or left out again. */
    fun tapEdge(i: Int) {
        val st = _state.value
        val s = st.session ?: return
        val f = st.project?.features?.getOrNull(s.index) ?: return
        val e = st.edgeCands.getOrNull(i) ?: return
        val chosen = chosenEdges(st, f)
        val pts = if (chosen.any { it.second == i }) chosen.filter { it.second != i }.map { it.first } else chosen.map { it.first } + listOf(e.mid)
        val text = pts.joinToString(";") { p -> p.joinToString(",") { dev.pocketcad.model.specNum(roundMm(it)) } }
        updateFeature(s.index, null) { it.copy(str = it.str + (dev.pocketcad.model.EDGES_KEY to text)) }
    }

    /** Opens the tool screen for an existing feature (from the tree). */
    fun editFeature(i: Int) {
        val p = _state.value.project ?: return
        val f = p.features.getOrNull(i) ?: return
        if (_state.value.session != null) return
        if (f.type == "sk") return openSketch(i)
        lastEditKey = null
        _state.update {
            it.copy(session = ToolSession(i, CadTools.forFeature(f), false, p, undo.size, fromTree = it.showTree), selected = i,
                activeParam = keepActive(p, i, null), showTree = false, canUndo = false, canRedo = false, moveMode = false, posAxis = null)
        }
        redo.clear()
        _state.update { it.copy(edgeCands = emptyList(), shellCands = emptyList(), placeCands = emptyList()) }
        if (f.str.containsKey(dev.pocketcad.model.EDGES_KEY)) loadEdges(i)
        if (f.str.containsKey(SFACES_KEY) || (f.type == "sketch" && f.s("end") == "face")) loadShellFaces(i)
        if (placeable(f)) loadPlaceCands(i)
    }

    /** ✓: keeps what the tool made and goes back to the main screen. */
    fun applyTool() {
        lastEditKey = null
        _state.update { it.copy(session = null, moveMode = false, showTree = it.session?.fromTree == true, canUndo = undo.isNotEmpty(), edgeCands = emptyList()) }
    }

    /** ✕: puts the part back as it was before the tool screen opened. */
    fun cancelTool() {
        val s = _state.value.session ?: return
        val keep = s.undoMark - (if (s.isNew) 1 else 0)
        while (undo.size > keep) undo.removeLast()
        redo.clear()
        lastEditKey = null
        _state.update {
            it.copy(project = s.snapshot, session = null, showTree = s.fromTree, moveMode = false, edgeCands = emptyList(),
                selected = it.selected.coerceIn(0, max(0, s.snapshot.features.lastIndex)),
                canUndo = undo.isNotEmpty(), canRedo = false)
        }
        scheduleSave(); rebuild()
    }

    // ---------- dragging a value in the 3D view ----------
    private var dragging = false
    private var dragStart = 0.0

    /** Starts a drag of the active value; the whole drag becomes one undo step. */
    fun beginDrag(): Boolean {
        val s = _state.value
        val f = s.project?.features?.getOrNull(s.selected) ?: return false
        val key = s.activeParam ?: return false
        if (key == POS || f.def.param(key) == null) return false
        dragStart = f.shown(key)
        lastEditKey = null
        dragging = true
        return true
    }

    /**
     * Updates the active value during a drag. [mm] is the finger travel in model millimetres along the
     * value's axis, [px] the travel in screen pixels. Lengths move in exact 0.1 mm steps.
     */
    fun dragBy(mm: Double, px: Double) {
        if (!dragging) return
        val s = _state.value
        val f = s.project?.features?.getOrNull(s.selected) ?: return
        val key = s.activeParam ?: return
        val def = f.def.param(key) ?: return
        val delta = when (def.kind) {
            ParamKind.LENGTH -> Math.round(mm / 0.1) * 0.1
            ParamKind.ANGLE -> Math.round(px / 6.0).toDouble()       // 1° per 6 px
            ParamKind.COUNT -> Math.round(px / 60.0).toDouble()      // 1 per 60 px
        }
        val target = roundMm(dragStart + delta)
        if (target != f.shown(key)) setValue(s.selected, key, target)
    }

    // ---------- the dial below the 3D view ----------
    private var dialKey: String? = null

    /** Starts turning the dial for value [key] of the selected feature; the whole turn is one undo step. */
    fun beginDial(key: String): Boolean {
        val s = _state.value
        val f = s.project?.features?.getOrNull(s.selected) ?: return false
        if (f.def.param(key) == null) return false
        dialKey = key
        dragStart = f.shown(key)
        lastEditKey = null
        dragging = true
        return true
    }

    /** Sets the dial's value to the start value plus [delta] (mm, ° or count). */
    fun dialTo(delta: Double) {
        if (!dragging) return
        val s = _state.value
        val f = s.project?.features?.getOrNull(s.selected) ?: return
        val key = dialKey ?: return
        val def = f.def.param(key) ?: return
        val target = if (def.kind == ParamKind.COUNT) Math.round(dragStart + delta).toDouble() else roundMm(dragStart + delta)
        if (target != f.shown(key)) setValue(s.selected, key, target)
    }

    /** Which position value (x/y/z or the hole's a/b) the dial moves in the position mode. */
    fun setPosAxis(key: String) = _state.update { it.copy(posAxis = key) }

    fun posAxisOf(s: EditorState): String? {
        val f = s.project?.features?.getOrNull(s.selected) ?: return null
        val keys = f.movableAxes().entries.sortedBy { it.value }.map { it.key }
        return s.posAxis?.takeIf { it in keys } ?: keys.firstOrNull()
    }

    fun endDrag() {
        dragging = false
        lastEditKey = null
    }

    // ---------- moving the selected feature on a plane ----------
    private var moveStart: Map<String, Double> = emptyMap()

    /** Starts moving the selected feature; the whole drag becomes one undo step. */
    fun beginMove(): Boolean {
        val s = _state.value
        val f = s.project?.features?.getOrNull(s.selected) ?: return false
        val axes = f.movableAxes()
        if (axes.isEmpty()) return false
        moveStart = axes.keys.associateWith { f.n(it) }
        lastEditKey = null
        dragging = true
        return true
    }

    /**
     * Moves the selected feature by [mmA] along world axis [axA] and [mmB] along [axB] from where the drag
     * started, in exact 0.1 mm steps. Both values change in one edit.
     */
    fun moveBy(axA: Int, mmA: Double, axB: Int, mmB: Double) {
        if (!dragging) return
        val s = _state.value
        val idx = s.selected
        val f = s.project?.features?.getOrNull(idx) ?: return
        val changes = HashMap<String, Double>()
        for ((k, ax) in f.movableAxes()) {
            val mm = when (ax) { axA -> mmA; axB -> mmB; else -> continue }
            val start = moveStart[k] ?: continue
            val v = roundMm(start + Math.round(mm / 0.1) * 0.1)
            if (v != f.n(k)) changes[k] = v
        }
        if (changes.isEmpty()) return
        updateFeature(idx, "$idx/move") { it.copy(num = it.num + changes) }
    }

    /**
     * The plane a shape on a face is dragged on in the 3D view (its handle, or the move mode): the face, through
     * the shape's position; x / y of the shape run along its X / Y. Null for shapes not on a face.
     */
    fun moveFrame(s: EditorState): Plane? {
        val p = s.project ?: return null
        val f = p.features.getOrNull(s.selected) ?: return null
        if (s.session == null || !f.onFace || !f.hasPlacement || f.isLinked || f.movableAxes().isEmpty()) return null
        f.plane?.let { return it }
        val pos = p.absPosition(s.selected) ?: return null
        return Plane.level(pos[2])
    }

    /** 反転: the shape goes the other way from its face (up ⇄ down, the operation stays); a 回転 the other way round. */
    fun flipDirection(index: Int) = updateFeature(index, null) { f ->
        if (f.type == "revolve") f.copy(str = f.str + (dev.pocketcad.model.FLIP_KEY to if (f.str[dev.pocketcad.model.FLIP_KEY] == "1") "0" else "1"))
        else if (f.symmetric) f
        else f.copy(str = f.str + (DIR_KEY to if (f.goesDown) "up" else "down"))
    }

    /** Plane the feature moves on: its face (XY), a hole's own face; null = chosen from the view. */
    fun movePlaneFor(s: EditorState): IntArray? {
        val f = s.project?.features?.getOrNull(s.selected) ?: return null
        if (f.onFace && f.hasPlacement) return intArrayOf(0, 1)
        if (f.type != "hole") return null
        val (a, b) = dev.pocketcad.model.holeAxes(f.s("axis"))
        return intArrayOf(a, b)
    }

    /** Absolute position of the selected feature's reference point, for the marker in the 3D view. */
    fun markerFor(s: EditorState): Pair<DoubleArray, Int?>? {
        val p = s.project ?: return null
        val f = p.features.getOrNull(s.selected) ?: return null
        val pos = p.absPosition(s.selected) ?: return null
        if (f.type == "hole") {
            // put the marker on the face the hole starts from
            val b = s.info?.bbox
            val axis = when (f.s("axis")) { "x" -> 0; "y" -> 1; else -> 2 }
            if (b != null) pos[axis] = b[axis + 3]
        }
        val key = if (s.activeParam == POS) posAxisOf(s) else s.activeParam
        return pos to key?.let { f.dragAxis(it) }
    }

    /**
     * Centres the selected feature's position can be measured from (feature index, world position, axis of
     * the circle), drawn as rings in the 3D view while the position is being changed; a tap on one picks it.
     */
    fun refPoints(s: EditorState): List<Triple<Int, DoubleArray, Int>> {
        val p = s.project ?: return emptyList()
        if (s.session == null || s.activeParam != POS) return emptyList()
        return p.refCandidates(s.selected).mapNotNull { j ->
            val pos = p.absPosition(j) ?: return@mapNotNull null
            val g = p.features[j]
            val axis = if (g.type == "hole") {
                val ax = when (g.s("axis")) { "x" -> 0; "y" -> 1; else -> 2 }
                s.info?.bbox?.let { pos[ax] = it[ax + 3] } // on the face the hole starts from
                ax
            } else 2
            Triple(j, pos, axis)
        }
    }

    /** Height of an older hole's face along its axis (the side of the part it is drilled from). */
    private fun holeLevel(s: EditorState, f: Feature): Double? {
        if (f.type != "hole") return null
        val ax = when (f.s("axis")) { "x" -> 0; "y" -> 1; else -> 2 }
        return s.info?.bbox?.get(ax + 3)
    }

    /**
     * What the 3D view shows of the feature being changed: its dimensions (the value being changed
     * highlighted; the position ones when the position is) and the point the position is measured from.
     */
    fun dimsFor(s: EditorState): Triple<List<Pair<dev.pocketcad.model.Dim, Boolean>>, DoubleArray?, String> {
        val p = s.project
        val f = p?.features?.getOrNull(s.selected)
        if (s.session == null || p == null || f == null || !f.isPositioned) return Triple(emptyList(), null, "")
        val level = holeLevel(s, f)
        val key = s.activeParam
        val dims = p.sizeDims(s.selected, level).map { it to (it.key == key) } +
            p.positionDims(s.selected, level).map { it to (key == POS && it.key.isNotEmpty()) }
        val ref = p.refPoint(s.selected).let { r ->
            if (level != null) r.also { it[when (f.s("axis")) { "x" -> 0; "y" -> 1; else -> 2 }] = level } else r
        }
        val j = if (p.refBroken(s.selected)) -1 else p.indexOfId(f.refId)
        val name = if (j >= 0) p.refLabel(j) { CadTools.forFeature(it).label } else "原点"
        return Triple(dims, ref, name)
    }

    /** Measures feature [index]'s position from feature [refId] ("" = origin) without moving it. */
    fun setReference(index: Int, refId: String) {
        val p = _state.value.project ?: return
        commit(p.withReference(index, refId))
    }

    /** Step for one press of ±, depending on the value kind. */
    fun stepFor(kind: ParamKind, step: Double): Double = when (kind) {
        ParamKind.LENGTH -> step
        ParamKind.ANGLE -> when (step) { 0.1 -> 1.0; 1.0 -> 15.0; else -> 90.0 }
        ParamKind.COUNT -> 1.0
    }

    fun nudge(index: Int, key: String, direction: Int) {
        val p = _state.value.project ?: return
        val feat = p.features.getOrNull(index) ?: return
        val def = feat.def.param(key) ?: return
        val d = stepFor(def.kind, _state.value.step) * direction
        val v = feat.shown(key) + d
        setValue(index, key, if (def.kind == ParamKind.LENGTH) Math.round(v * 10) / 10.0 else v)
    }

    fun setValue(index: Int, key: String, raw: Double) {
        val p = _state.value.project ?: return
        val feat = p.features.getOrNull(index) ?: return
        val def = feat.def.param(key) ?: return
        if (key == "ang" && feat.type == "chamfer") {
            updateFeature(index, "$index/$key") { it.copy(num = it.num + (key to roundMm(raw).coerceIn(1.0, 89.0))) }
            return
        }
        if (key == "ang" && (feat.type == "revolve" || feat.type == "pattern")) {
            updateFeature(index, "$index/$key") { it.copy(num = it.num + (key to roundMm(raw).coerceIn(1.0, 360.0))) }
            return
        }
        if (key == "h" && feat.signedH) {
            // the sign is the direction: negative goes down from the face (into the part: a cut, as in Fusion)
            val r = roundMm(raw)
            val down = if (r == 0.0) feat.goesDown else r < 0
            val mag = max(0.1, kotlin.math.abs(r))
            updateFeature(index, "$index/$key") { f ->
                var str = f.str + (DIR_KEY to if (down) "down" else "up")
                if (down != f.goesDown && f.faceId != GROUND && f.def.choices.any { it.key == "op" }) {
                    if (down && f.s("op") == "add") str = str + ("op" to "sub")
                    if (!down && f.s("op") == "sub") str = str + ("op" to "add")
                }
                f.copy(num = f.num + (key to mag), str = str)
            }
            return
        }
        var v = if (def.kind == ParamKind.COUNT) Math.round(raw).toDouble() else roundMm(raw)
        def.min?.let { v = max(it, v) }
        if (def.kind == ParamKind.ANGLE) v = roundMm(((v % 360) + 360) % 360).let { if (it > 180) it - 360 else it }
        if (def.kind == ParamKind.COUNT) v = min(v, 50.0)
        updateFeature(index, "$index/$key") { it.copy(num = it.num + (key to v)) }
    }

    /**
     * A choice of the feature. Turning a shape on a face of the part into it (↓) makes it a cut, and back up a
     * join, as Fusion does when the distance goes into the body.
     */
    fun setChoice(index: Int, key: String, value: String) {
        setChoice0(index, key, value)
        // 面まで: the flat faces of the part, to tap the one it goes up to
        if (key == "end" && value == "face") {
            loadShellFaces(index)
            val f = _state.value.project?.features?.getOrNull(index)
            if (f?.str?.get(UPTO_KEY) == null) _state.update { it.copy(message = "止める面を 3D ビューでタップしてください") }
        }
    }

    private fun setChoice0(index: Int, key: String, value: String) = updateFeature(index, null) { f ->
        var str = f.str + (key to value)
        if (key == DIR_KEY && f.onFace && f.faceId != GROUND && f.def.choices.any { it.key == "op" }) {
            if (value == "down" && f.s("op") == "add") str = str + ("op" to "sub")
            if (value == "up" && f.s("op") == "sub") str = str + ("op" to "add")
        }
        f.copy(str = str)
    }

    fun toggleEnabled(index: Int) = updateFeature(index, null) { it.copy(enabled = !it.enabled) }

    fun addFeature(type: String) {
        val p = _state.value.project ?: return
        val f = defaultFeatureFor(type, p)
        val list = p.features.toMutableList()
        val at = (_state.value.selected + 1).coerceIn(0, list.size)
        list.add(at, f)
        commit(p.copy(features = list), newSelected = at)
    }

    /** Places a new feature sensibly relative to the current part (e.g. holes on the top). */
    private fun defaultFeatureFor(type: String, p: Project): Feature {
        val info = _state.value.info
        val f = Feature.create(type)
        if (info == null) return f
        val b = info.bbox
        return when (type) {
            "hole" -> f.copy(num = f.num + mapOf("a" to roundMm((b[0] + b[3]) / 2), "b" to roundMm((b[1] + b[4]) / 2)))
            "box", "cylinder", "tube", "polygon", "slot", "cone" ->
                if (p.features.isEmpty()) f else f.copy(num = f.num + mapOf("z" to roundMm(b[5])))
            else -> f
        }
    }

    fun removeFeature(index: Int) {
        val p = _state.value.project ?: return
        if (index !in p.features.indices) return
        commit(p.withoutFeature(index), newSelected = index - 1)
    }

    fun moveFeature(index: Int, delta: Int) {
        val p = _state.value.project ?: return
        val to = index + delta
        if (index !in p.features.indices || to !in p.features.indices) return
        val list = p.features.toMutableList()
        val f = list.removeAt(index)
        list.add(to, f)
        commit(p.copy(features = list), newSelected = to)
    }

    fun duplicateFeature(index: Int) {
        val p = _state.value.project ?: return
        val f = p.features.getOrNull(index) ?: return
        val list = p.features.toMutableList()
        list.add(index + 1, f.copy(id = java.util.UUID.randomUUID().toString()))
        commit(p.copy(features = list), newSelected = index + 1)
    }

    fun rename(name: String) {
        val p = _state.value.project ?: return
        if (name.isBlank()) return
        commit(p.copy(name = name.trim()))
    }

    fun undo() {
        val cur = _state.value.project ?: return
        if (undo.size <= (_state.value.session?.undoMark ?: 0)) return
        val prev = undo.removeLastOrNull() ?: return
        redo.addLast(cur)
        lastEditKey = null
        _state.update {
            it.copy(project = prev, selected = it.selected.coerceIn(0, max(0, prev.features.lastIndex)),
                activeParam = keepActive(prev, it.selected.coerceIn(0, max(0, prev.features.lastIndex)), it.activeParam),
                canUndo = undo.size > (it.session?.undoMark ?: 0), canRedo = true)
        }
        scheduleSave(); rebuild()
    }

    fun redo() {
        val cur = _state.value.project ?: return
        val next = redo.removeLastOrNull() ?: return
        undo.addLast(cur)
        lastEditKey = null
        _state.update {
            it.copy(project = next, selected = it.selected.coerceIn(0, max(0, next.features.lastIndex)),
                activeParam = keepActive(next, it.selected.coerceIn(0, max(0, next.features.lastIndex)), it.activeParam),
                canUndo = undo.size > (it.session?.undoMark ?: 0), canRedo = redo.isNotEmpty())
        }
        scheduleSave(); rebuild()
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    // ---------- build ----------
    /**
     * Rebuilds the part. While values keep changing (dial, held ±) every finished build is shown at once and
     * the next one starts from the newest values, so the 3D view follows in real time instead of waiting
     * for the changes to stop.
     */
    private fun rebuild(immediate: Boolean = false) {
        val p = _state.value.project ?: return
        if (p.toSpec() == builtSpec) return
        if (buildJob?.isActive == true) return // the running loop picks up the newest values
        buildJob = viewModelScope.launch {
            if (!immediate) delay(16)
            _state.update { it.copy(busy = true) }
            while (true) {
                val cur = _state.value.project ?: break
                if (cur.toSpec() == builtSpec) break
                // references to the part (sketch points, faces things are put on) are looked up again first
                val resolved = withContext(cadDispatcher) { runCatching { cur.resolveRefs { q, j -> partGeom(q, j) } }.getOrDefault(cur) }
                if (resolved !== cur) {
                    var applied = false
                    _state.update { st -> if (st.project === cur) { applied = true; st.copy(project = resolved) } else st }
                    if (!applied) continue // changed meanwhile: again with the newest
                    scheduleSave()
                }
                val spec = resolved.toSpec()
                if (spec == builtSpec) break
                val res = withContext(cadDispatcher) { runBuild(spec) }
                builtSpec = spec
                _state.update { it.copy(info = if (res.empty) null else res.info ?: it.info, error = res.error, errorFeature = res.errorFeature,
                    partFaces = if (res.mesh != null) res.faces else it.partFaces) }
                res.mesh?.let { _mesh.value = it }
            }
            _state.update { it.copy(busy = false) }
        }
    }

    private class Result(val info: BuildInfo?, val mesh: MeshPayload?, val error: String?, val errorFeature: Int, val empty: Boolean = false,
                         val faces: List<TopFace> = emptyList())

    private fun runBuild(spec: String): Result {
        if (spec.lines().none { it.isNotBlank() && !it.contains("|enabled=0") }) {
            val old = handle
            handle = 0L
            if (old != 0L) NativeCad.release(old)
            return Result(null, MeshPayload(FloatArray(0), FloatArray(0), doubleArrayOf(-20.0, -20.0, 0.0, 20.0, 20.0, 0.0), ++meshVersion),
                null, -1, empty = true)
        }
        val t0 = System.currentTimeMillis()
        val h = NativeCad.build(spec)
        if (h == 0L) return Result(null, null, NativeCad.lastError(), NativeCad.lastErrorFeature())
        val inf = NativeCad.info(h)
        val bbox = inf.copyOfRange(0, 6)
        val diag = sqrt((bbox[3] - bbox[0]).let { it * it } + (bbox[4] - bbox[1]).let { it * it } +
            (bbox[5] - bbox[2]).let { it * it })
        val lin = (diag * 0.0015).coerceIn(0.01, 0.5)
        val m = NativeCad.mesh(h, lin, 0.3)
        val old = handle
        handle = h
        if (old != 0L) NativeCad.release(old)
        val info = BuildInfo(bbox, inf[6], inf[10] > 0.5, inf[8].toInt(), System.currentTimeMillis() - t0)
        val faces = runCatching { parsePartFaces(NativeCad.faces(h)) }.getOrDefault(emptyList())
        return Result(info, MeshPayload(m[0], m[1], bbox, ++meshVersion, m.getOrNull(2)?.takeIf { it.size * 18 == m[0].size }), null, -1, faces = faces)
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(400)
            saveNow()
        }
    }

    private suspend fun saveNow() {
        val p = _state.value.project ?: return
        withContext(Dispatchers.IO) { store.save(p) }
    }

    // ---------- export ----------
    /** Exports to Downloads/PocketCAD. Returns the file name for the UI. */
    fun export(format: String, share: Boolean, onShare: (Intent) -> Unit) {
        val p = _state.value.project ?: return
        if (_state.value.error != null || handle == 0L) {
            _state.update { it.copy(message = "エラーを直してから出力してください") }
            return
        }
        viewModelScope.launch {
            buildJob?.join()
            val app = getApplication<Application>()
            val ext = if (format == "step") "step" else "stl"
            val name = Exporter.safeName(p.name) + "." + ext
            val msg = withContext(cadDispatcher) {
                val dir = File(app.cacheDir, "export").apply { mkdirs() }
                val tmp = File(dir, name)
                val err = if (ext == "step") NativeCad.exportStep(handle, tmp.absolutePath)
                else NativeCad.exportStl(handle, tmp.absolutePath)
                if (err.isNotEmpty()) return@withContext Pair(err, null as Uri?)
                try {
                    val mime = if (ext == "step") "application/step" else "model/stl"
                    val uri = Exporter.copyToDownloads(app, tmp, name, mime)
                    Pair("ダウンロード/PocketCAD/$name に保存しました", uri)
                } catch (e: Exception) {
                    Pair("保存に失敗しました: ${e.message}", null)
                }
            }
            _state.update { it.copy(message = msg.first) }
            val uri = msg.second
            if (share && uri != null) {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = if (ext == "step") "application/step" else "model/stl"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                onShare(Intent.createChooser(intent, "$name を共有"))
            }
        }
    }

    fun showMessage(m: String) = _state.update { it.copy(message = m) }

    fun flush() {
        viewModelScope.launch { saveNow() }
    }

    override fun onCleared() {
        val p = _state.value.project
        if (p != null) runCatching { store.save(p) }
        if (handle != 0L) NativeCad.release(handle)
        super.onCleared()
    }

    companion object {
        val featureMenu = FeatureTypes.all
    }
}

/** 1.41: a 円 (diameter), 長方形 (width × height) or スロット (overall length × width) centred on [c]. */
fun quickShape(sk: Sketch, t: SkTool, c: DoubleArray, sizes: Map<String, Double>): Sketch? {
    fun size(k: String) = sizes[k] ?: QUICK_SIZES[k]!!
    return when (t) {
        SkTool.CIRCLE -> {
            val (s1, p) = sk.pts.firstOrNull { kotlin.math.abs(it.x - c[0]) < 1e-9 && kotlin.math.abs(it.y - c[1]) < 1e-9 }?.let { sk to it.id } ?: sk.withPoint(c[0], c[1])
            s1.addCircle(p, size("dia") / 2)
        }
        SkTool.RECT -> {
            val w = size("rw") / 2; val h = size("rh") / 2
            val (s1, a) = sk.withPoint(roundMm(c[0] - w), roundMm(c[1] - h))
            val (s2, b) = s1.withPoint(roundMm(c[0] + w), roundMm(c[1] + h))
            s2.addRect(a, b)
        }
        SkTool.SLOT -> {
            val wd = size("sw"); val l = maxOf(size("sl"), wd)
            val half = (l - wd) / 2
            if (half < 1e-6) return quickShape(sk, SkTool.CIRCLE, c, mapOf("dia" to wd))
            val (s1, a) = sk.withPoint(roundMm(c[0] - half), c[1])
            val (s2, b) = s1.withPoint(roundMm(c[0] + half), c[1])
            s2.addSlot(a, b, roundMm(wd / 2))
        }
        else -> null
    }
}

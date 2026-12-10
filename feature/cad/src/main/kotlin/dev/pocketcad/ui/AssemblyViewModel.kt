package dev.pocketcad.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.pocketcad.core.NativeCad
import dev.pocketcad.data.AssemblyStore
import dev.pocketcad.data.Exporter
import dev.pocketcad.data.PART_COLOURS
import dev.pocketcad.data.PartGeometry
import dev.pocketcad.data.PartMesh
import dev.pocketcad.data.Placed
import dev.pocketcad.data.ProjectStore
import dev.pocketcad.data.Thumbs
import dev.pocketcad.model.AsmItem
import dev.pocketcad.model.Assembly
import dev.pocketcad.model.Project
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

data class AsmState(
    val asm: Assembly? = null,
    /** the parts saved on the phone (by id) */
    val parts: Map<String, Project> = emptyMap(),
    /** what the 3D view draws: one per item whose part builds (same order as [drawn]) */
    val placed: List<Placed> = emptyList(),
    /** item index of each [placed] */
    val drawn: List<Int> = emptyList(),
    val loading: Boolean = false,
    val selected: Int = -1,
    val step: Double = 1.0,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val message: String? = null,
    /** world bounds of everything: x0 y0 z0 x1 y1 z1 */
    val bounds: DoubleArray? = null,
    /**
     * 拘束 mode: the type being made, the faces / edges picked (at most one per part, two parts: the one placed
     * first stays, the other moves), the constraint being changed (or null: a new one), the distance for 距離,
     * what a tap picks (0 face or edge, 1 faces only, 2 edges only)
     */
    val cMode: Boolean = false,
    val cType: String = "coincident",
    val cPicks: List<CPick> = emptyList(),
    val cEdit: String? = null,
    val cValue: Double = 0.0,
    val cFilter: Int = 0,
    /** what the 3D view draws over the parts: the picks */
    val highlights: List<dev.pocketcad.gl.AsmHl> = emptyList(),
)

/** A face / edge picked on item [item] for a constraint, with what the view highlights (the part's own frame). */
class CPick(val item: String, val geo: dev.pocketcad.model.AsmGeo, val tris: FloatArray, val segs: FloatArray)

/** Colours of the picks: the part that stays, the part that moves, a pick still alone. */
const val HL_FIXED = 0x4FC3F7
const val HL_MOVED = 0xFFA040
const val HL_ALONE = 0xFFE066

/**
 * アセンブリ: parts placed together. Each item is a saved part, moved by X / Y / Z (mm) and turned about X / Y / Z
 * (degrees). The parts stay parts: changing one changes it in every assembly that uses it.
 */
class AssemblyViewModel(app: Application) : AndroidViewModel(app) {
    private val store = AssemblyStore(app)
    private val projects = ProjectStore(app)
    private val thumbs = Thumbs(app)
    private val _state = MutableStateFlow(AsmState())
    val state: StateFlow<AsmState> = _state
    private val meshes = HashMap<String, PartMesh?>()
    private val undo = ArrayDeque<Assembly>()
    private val redo = ArrayDeque<Assembly>()
    private var saveJob: Job? = null

    /** Opens [id] (again: parts may have changed since). */
    fun open(id: String) {
        val a = store.load(id) ?: return
        val parts = projects.list().associateBy { it.id }
        if (_state.value.asm?.id != id) { undo.clear(); redo.clear() }
        _state.update { it.copy(asm = a, parts = parts, selected = it.selected.takeIf { s -> s in a.items.indices } ?: -1,
            canUndo = undo.isNotEmpty(), canRedo = redo.isNotEmpty()) }
        meshes.clear()
        refresh()
    }

    /** Meshes of the parts in use, then what the view draws. */
    private fun refresh() {
        val a = _state.value.asm ?: return
        val parts = _state.value.parts
        val need = a.items.map { it.partId }.distinct().filter { !meshes.containsKey(it) }
        if (need.isEmpty()) return place()
        _state.update { it.copy(loading = true) }
        viewModelScope.launch {
            withContext(PartGeometry.dispatcher) {
                for (pid in need) meshes[pid] = parts[pid]?.let { PartGeometry.mesh(it) }
            }
            _state.update { it.copy(loading = false) }
            place()
        }
    }

    private fun place() {
        val a = _state.value.asm ?: return
        val placed = ArrayList<Placed>()
        val drawn = ArrayList<Int>()
        // 拘束 mode: the constraint being made applied (a preview), until it is added
        val items = preview(_state.value) ?: a.items
        for ((i, it) in items.withIndex()) {
            val m = meshes[it.partId] ?: continue
            placed += Placed(m, it.matrix(), PART_COLOURS[i % PART_COLOURS.size])
            drawn += i
        }
        val st = _state.value
        val order = a.items.map { it.id }
        val hl = st.cPicks.mapNotNull { p ->
            val k = drawn.indexOf(order.indexOf(p.item)).takeIf { it >= 0 } ?: return@mapNotNull null
            val c = when {
                st.cPicks.size < 2 -> HL_ALONE
                order.indexOf(p.item) == st.cPicks.minOf { order.indexOf(it.item) } -> HL_FIXED
                else -> HL_MOVED
            }
            dev.pocketcad.gl.AsmHl(k, p.tris, p.segs, c)
        }
        _state.update { it.copy(placed = placed, drawn = drawn, bounds = boundsOf(placed), highlights = hl) }
    }

    /** The items with the constraint being made applied, or null (none, or it does not take those faces). */
    private fun preview(st: AsmState): List<AsmItem>? {
        val a = st.asm ?: return null
        val c = draft(st) ?: return null
        if (dev.pocketcad.model.AsmConstraint.check(c.type, c.ga, c.gb) != null) return null
        return dev.pocketcad.model.AsmSolver.solve(a.items, a.constraints.filter { it.id != st.cEdit } + c)
    }

    /** The constraint the picks make: the part placed first stays (a), the other moves (b); null without two picks. */
    fun draft(st: AsmState = _state.value): dev.pocketcad.model.AsmConstraint? {
        val a = st.asm ?: return null
        if (st.cPicks.size < 2) return null
        val order = a.items.map { it.id }
        val (p, q) = st.cPicks.sortedBy { order.indexOf(it.item) }
        return dev.pocketcad.model.AsmConstraint(id = st.cEdit ?: java.util.UUID.randomUUID().toString(), type = st.cType,
            a = p.item, ga = p.geo, b = q.item, gb = q.geo, value = if (st.cType == "distance") st.cValue else 0.0)
    }

    private fun boundsOf(ps: List<Placed>): DoubleArray? {
        if (ps.isEmpty()) return null
        val o = doubleArrayOf(Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
        for (p in ps) {
            val b = p.mesh.bbox; val m = p.mat
            for (i in 0 until 8) {
                val x = if (i and 1 == 0) b[0] else b[3]; val y = if (i and 2 == 0) b[1] else b[4]; val z = if (i and 4 == 0) b[2] else b[5]
                val w = dev.pocketcad.model.applyMat(m, x, y, z)
                for (k in 0 until 3) { o[k] = min(o[k], w[k]); o[k + 3] = max(o[k + 3], w[k]) }
            }
        }
        return o
    }

    /** World bounds of item [i] (null while its part has no mesh). */
    private fun itemBounds(a: Assembly, i: Int): DoubleArray? {
        val it = a.items.getOrNull(i) ?: return null
        val m = meshes[it.partId] ?: return null
        return boundsOf(listOf(Placed(m, it.matrix(), 0)))
    }

    // ---------------------------------------------------------------- changes
    private fun change(f: (Assembly) -> Assembly) {
        val a = _state.value.asm ?: return
        val f0 = f(a)
        // the constraints placing the items (Creo's: each moves its second part)
        val b = f0.copy(items = dev.pocketcad.model.AsmSolver.solve(f0.items, f0.constraints), updated = System.currentTimeMillis())
        if (b.items == a.items && b.name == a.name && b.constraints == a.constraints) return
        if (gestureBase == null) {
            undo.addLast(a)
            if (undo.size > 100) undo.removeFirst()
            redo.clear()
        }
        _state.update { it.copy(asm = b, canUndo = undo.isNotEmpty() || gestureBase != null, canRedo = false) }
        refresh()
        scheduleSave()
    }

    fun undo() {
        val a = _state.value.asm ?: return
        val b = undo.removeLastOrNull() ?: return
        redo.addLast(a)
        _state.update { it.copy(asm = b.copy(updated = System.currentTimeMillis()), canUndo = undo.isNotEmpty(), canRedo = true,
            selected = it.selected.takeIf { s -> s in b.items.indices } ?: -1) }
        refresh(); scheduleSave()
    }

    fun redo() {
        val a = _state.value.asm ?: return
        val b = redo.removeLastOrNull() ?: return
        undo.addLast(a)
        _state.update { it.copy(asm = b.copy(updated = System.currentTimeMillis()), canUndo = true, canRedo = redo.isNotEmpty(),
            selected = it.selected.takeIf { s -> s in b.items.indices } ?: -1) }
        refresh(); scheduleSave()
    }

    // ---- a drag or a dial: one undo step from its start
    private var gestureBase: Assembly? = null
    private var gestureStart: AsmItem? = null

    private fun beginGesture() {
        if (gestureBase != null) endGesture()
        gestureBase = _state.value.asm
        gestureStart = _state.value.asm?.items?.getOrNull(_state.value.selected)
    }

    private fun endGesture() {
        val b = gestureBase ?: return
        gestureBase = null; gestureStart = null
        if (_state.value.asm != b) {
            undo.addLast(b)
            if (undo.size > 100) undo.removeFirst()
            redo.clear()
            _state.update { it.copy(canUndo = true, canRedo = false) }
        }
    }

    /** The chosen part dragged in the view: phase 0 start, 1 moved by [d] (mm, since the start), 2 end. */
    fun dragPart(phase: Int, d: DoubleArray) {
        when (phase) {
            0 -> beginGesture()
            1 -> {
                val s0 = gestureStart ?: return
                updateItem { it.copy(x = snap(s0.x + d[0]), y = snap(s0.y + d[1]), z = snap(s0.z + d[2])) }
            }
            else -> endGesture()
        }
    }

    /** The dial of [key] (x, y, z: mm; rx, ry, rz: degrees) starts turning. */
    fun beginDial(key: String): Boolean {
        if (_state.value.asm?.items?.getOrNull(_state.value.selected) == null) return false
        beginGesture()
        return true
    }

    /** [steps] (mm / °) from the value at the start of the turn. */
    fun dialTo(key: String, steps: Double) {
        val s0 = gestureStart ?: return
        when (key) {
            "x" -> setPos("x", s0.x + steps); "y" -> setPos("y", s0.y + steps); "z" -> setPos("z", s0.z + steps)
            "rx" -> setRot("x", s0.rx + steps); "ry" -> setRot("y", s0.ry + steps); "rz" -> setRot("z", s0.rz + steps)
        }
    }

    fun endDial() = endGesture()

    fun select(i: Int) = _state.update { it.copy(selected = i) }
    fun setStep(s: Double) = _state.update { it.copy(step = s) }
    fun rename(n: String) = change { it.copy(name = n.trim().ifEmpty { it.name }) }
    fun consumeMessage() = _state.update { it.copy(message = null) }

    /** Adds part [partId], standing on the ground to the right of what is there. */
    fun addPart(partId: String) {
        val p = _state.value.parts[partId] ?: return
        viewModelScope.launch {
            val m = withContext(PartGeometry.dispatcher) { PartGeometry.mesh(p) }
            meshes[partId] = m
            val a = _state.value.asm ?: return@launch
            val all = boundsOf(_state.value.placed)
            val b = m?.bbox
            val x = if (all != null && b != null) snap(all[3] + 5 - b[0]) else 0.0
            val z = if (b != null) snap(-b[2]) else 0.0  // standing on the ground (Z = 0)
            change { it.copy(items = it.items + AsmItem(partId = partId, x = x, z = z)) }
            _state.update { it.copy(selected = a.items.size, message = if (m == null) "「${p.name}」は形状にエラーがあるため表示できません" else null) }
        }
    }

    // 1.41: 0.01 mm (the dial's finest step)
    private fun snap(v: Double) = (v * 100).roundToLong() / 100.0

    private fun updateItem(f: (AsmItem) -> AsmItem) {
        val i = _state.value.selected
        change { a -> if (i !in a.items.indices) a else a.copy(items = a.items.mapIndexed { k, it -> if (k == i) f(it) else it }) }
    }

    /** Moves the chosen part along [axis] (x / y / z) by [d] mm. */
    fun move(axis: String, d: Double) = updateItem {
        when (axis) { "x" -> it.copy(x = snap(it.x + d)); "y" -> it.copy(y = snap(it.y + d)); else -> it.copy(z = snap(it.z + d)) }
    }

    fun setPos(axis: String, v: Double) = updateItem {
        when (axis) { "x" -> it.copy(x = snap(v)); "y" -> it.copy(y = snap(v)); else -> it.copy(z = snap(v)) }
    }

    private fun norm(a: Double): Double { var v = a % 360; if (v > 180) v -= 360; if (v <= -180) v += 360; return snap(v) }

    /** Turns the chosen part about [axis] by [deg]. */
    fun rotate(axis: String, deg: Double) = updateItem {
        when (axis) { "x" -> it.copy(rx = norm(it.rx + deg)); "y" -> it.copy(ry = norm(it.ry + deg)); else -> it.copy(rz = norm(it.rz + deg)) }
    }

    fun setRot(axis: String, v: Double) = updateItem {
        when (axis) { "x" -> it.copy(rx = norm(v)); "y" -> it.copy(ry = norm(v)); else -> it.copy(rz = norm(v)) }
    }

    /** The chosen part down onto the ground (Z = 0 under its lowest point). */
    fun ground() {
        val a = _state.value.asm ?: return
        val i = _state.value.selected
        val b = itemBounds(a, i) ?: return
        updateItem { it.copy(z = snap(it.z - b[2])) }
    }

    /** A copy of the chosen part beside it. */
    fun duplicate() {
        val a = _state.value.asm ?: return
        val i = _state.value.selected
        val it = a.items.getOrNull(i) ?: return
        val b = itemBounds(a, i)
        val dx = if (b != null) snap(b[3] - b[0] + 5) else 10.0
        change { x -> x.copy(items = x.items + it.copy(id = java.util.UUID.randomUUID().toString(), x = snap(it.x + dx))) }
        _state.update { s -> s.copy(selected = a.items.size) }
    }

    fun deleteSelected() {
        val i = _state.value.selected
        change { a -> if (i !in a.items.indices) a else a.copy(items = a.items.filterIndexed { k, _ -> k != i }) }
        _state.update { it.copy(selected = -1) }
    }

    // ---------------------------------------------------------------- 拘束 (constraints, as Creo's)
    private val handles = HashMap<String, Pair<Long, Long>>()  // part id -> (part's updated, native handle)

    fun startConstraint() { _state.update { it.copy(cMode = true, cPicks = emptyList(), cEdit = null, selected = -1) }; place() }
    fun endConstraint() { _state.update { it.copy(cMode = false, cPicks = emptyList(), cEdit = null) }; place() }
    fun setConstraintType(t: String) { _state.update { it.copy(cType = t) }; place() }
    fun setConstraintValue(v: Double) { _state.update { it.copy(cValue = v) }; place() }
    fun setPickFilter(f: Int) = _state.update { it.copy(cFilter = f) }
    /** The picks dropped (start again). */
    fun clearPicks() { _state.update { it.copy(cPicks = emptyList()) }; place() }
    /** Stops changing a constraint (it stays as it was). */
    fun cancelEdit() { _state.update { it.copy(cPicks = emptyList(), cEdit = null) }; place() }

    private suspend fun handleOf(part: Project): Long = withContext(PartGeometry.dispatcher) {
        handles[part.id]?.takeIf { it.first == part.updated }?.second ?: run {
            handles[part.id]?.second?.let { NativeCad.release(it) }
            val nh = PartGeometry.handle(part)
            if (nh != 0L) handles[part.id] = part.updated to nh
            nh
        }
    }

    /** The face / edge near [at] on [part] (see [NativeCad.pickInfo]), or null. */
    private suspend fun pickOn(item: AsmItem, part: Project, at: DoubleArray, tol: Double, filter: Int): CPick? {
        val h = handleOf(part)
        if (h == 0L) return null
        val v = withContext(PartGeometry.dispatcher) { NativeCad.pickInfo(h, at[0], at[1], at[2], tol, filter) }
        if (v.size < 11) return null
        val nt = v[9].toInt(); val ns = v[10].toInt()
        val tris = FloatArray(nt * 9) { v[11 + it].toFloat() }
        val segs = FloatArray(ns * 6) { v[11 + nt * 9 + it].toFloat() }
        val geo = dev.pocketcad.model.AsmGeo(v[0].toInt(), listOf(v[1], v[2], v[3]), listOf(v[4], v[5], v[6]), v[7], v[8].toInt(), at.toList())
        return CPick(item.id, geo, tris, segs)
    }

    /**
     * A tap in 拘束 mode on item [drawnIndex] at [local] (its own frame; [tol]: about 10 dp there in mm): the face or
     * edge there becomes that part's pick (tapped again: another face of it). A third part takes the place of the
     * part picked earlier. Which part stays is the order they were placed in, not the order of the taps.
     */
    fun pickFace(drawnIndex: Int, local: DoubleArray?, tol: Double = 1.0) {
        val st = _state.value
        val a = st.asm ?: return
        if (drawnIndex < 0 || local == null) return
        val item = a.items.getOrNull(st.drawn.getOrElse(drawnIndex) { -1 }) ?: return
        val part = st.parts[item.partId] ?: return
        viewModelScope.launch {
            val p = pickOn(item, part, local, tol, _state.value.cFilter) ?: return@launch
            if (p.geo.kind == 0) { _state.update { it.copy(message = "平らな面・円筒の面・円や直線のエッジを選んでください") }; return@launch }
            val cur = _state.value.cPicks
            val next = when {
                cur.any { it.item == item.id } -> cur.filter { it.item != item.id } + p  // that part: another face
                cur.size < 2 -> cur + p
                else -> cur.drop(1) + p  // a third part: in place of the one picked earlier
            }
            _state.update { it.copy(cPicks = next) }
            place()
        }
    }

    /** Why the picks do not make the constraint (null: they do, or not two yet). */
    fun draftProblem(st: AsmState = _state.value): String? {
        val c = draft(st) ?: return null
        return dev.pocketcad.model.AsmConstraint.check(c.type, c.ga, c.gb)
    }

    /** Adds the constraint the picks make (or changes the one being changed). */
    fun commitConstraint() {
        val st = _state.value
        val c = draft(st) ?: return
        if (dev.pocketcad.model.AsmConstraint.check(c.type, c.ga, c.gb) != null) return
        val edit = st.cEdit
        change { a -> a.copy(constraints = if (edit != null) a.constraints.map { if (it.id == edit) c else it } else a.constraints + c) }
        val moved = st.parts[st.asm?.items?.firstOrNull { it.id == c.b }?.partId]?.name ?: ""
        _state.update { it.copy(cPicks = emptyList(), cEdit = null,
            message = "${dev.pocketcad.model.AsmConstraint.label(c.type)} を${if (edit != null) "変更" else "追加"}しました ($moved を動かしました)") }
        place()
    }

    /** Changes constraint [id]: its faces picked again (highlighted), to be swapped by tapping. */
    fun editConstraint(id: String) {
        val st = _state.value
        val a = st.asm ?: return
        val c = a.constraints.firstOrNull { it.id == id } ?: return
        _state.update { it.copy(cEdit = id, cType = c.type, cValue = if (c.type == "distance") c.value else it.cValue,
            cPicks = listOf(CPick(c.a, c.ga, FloatArray(0), FloatArray(0)), CPick(c.b, c.gb, FloatArray(0), FloatArray(0)))) }
        place()
        // their highlights, from where they were picked (1.32 on)
        viewModelScope.launch {
            val ps = listOf(c.a to c.ga, c.b to c.gb).map { (iid, g) ->
                val item = a.items.firstOrNull { it.id == iid }
                val part = item?.let { st.parts[it.partId] }
                val at = g.at
                if (item == null || part == null || at == null) CPick(iid, g, FloatArray(0), FloatArray(0))
                else pickOn(item, part, at.toDoubleArray(), 1e9, if (g.sub == 0) 1 else 2)?.let { CPick(iid, g, it.tris, it.segs) }
                    ?: CPick(iid, g, FloatArray(0), FloatArray(0))
            }
            if (_state.value.cEdit == id && _state.value.cPicks.map { it.geo } == ps.map { it.geo }) {
                _state.update { it.copy(cPicks = ps) }
                place()
            }
        }
    }

    fun removeConstraint(id: String) {
        change { a -> a.copy(constraints = a.constraints.filter { it.id != id }) }
        if (_state.value.cEdit == id) cancelEdit()
    }

    fun setDistance(id: String, v: Double) = change { a -> a.copy(constraints = a.constraints.map { if (it.id == id) it.copy(value = v) else it }) }

    override fun onCleared() {
        handles.values.forEach { NativeCad.release(it.second) }
        handles.clear()
        super.onCleared()
    }

    // ---------------------------------------------------------------- saving
    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch { delay(400); saveNow() }
    }

    private fun saveNow() { _state.value.asm?.let { store.save(it) } }

    /** Saves now (leaving the screen), and its preview image. */
    fun flush() {
        saveJob?.cancel()
        saveNow()
        val a = _state.value.asm ?: return
        val ps = _state.value.placed
        viewModelScope.launch {
            withContext(PartGeometry.dispatcher) {
                val b = PartGeometry.render(ps)
                if (b != null) PartGeometry.save(b, thumbs.file(a.id)) else thumbs.delete(a.id)
            }
        }
    }

    // ---------------------------------------------------------------- export
    /** STEP (with the assembly structure: each part named, placed as instances) or STL (all in one) to Downloads/PocketCAD. */
    fun export(format: String, share: Boolean, onShare: (Intent) -> Unit) {
        val a = _state.value.asm ?: return
        val parts = _state.value.parts
        if (a.items.isEmpty()) { _state.update { it.copy(message = "部品がありません") }; return }
        val app = getApplication<Application>()
        viewModelScope.launch {
            val ext = if (format == "step") "step" else "stl"
            val name = Exporter.safeName(a.name) + "." + ext
            val res: Pair<String, Uri?> = withContext(PartGeometry.dispatcher) {
                val used = a.items.map { it.partId }.distinct().filter { parts[it] != null }
                val handles = LongArray(used.size)
                try {
                    for ((k, pid) in used.withIndex()) {
                        handles[k] = PartGeometry.handle(parts[pid]!!)
                        if (handles[k] == 0L) return@withContext Pair("「${parts[pid]!!.name}」の形状にエラーがあります", null)
                    }
                    val items = a.items.filter { it.partId in used }
                    val mats = items.flatMap { it.matrix().toList() }.toDoubleArray()
                    val dir = File(app.cacheDir, "export").apply { mkdirs() }
                    val tmp = File(dir, name)
                    val err = if (ext == "step") {
                        NativeCad.exportStepAssembly(handles, used.map { parts[it]!!.name }.toTypedArray(),
                            items.map { used.indexOf(it.partId) }.toIntArray(), mats, a.name, tmp.absolutePath)
                    } else {
                        val each = items.map { handles[used.indexOf(it.partId)] }.toLongArray()
                        val h = NativeCad.assemble(each, mats)
                        if (h == 0L) "まとめられませんでした" else try { NativeCad.exportStl(h, tmp.absolutePath) } finally { NativeCad.release(h) }
                    }
                    if (err.isNotEmpty()) return@withContext Pair(err, null)
                    val uri = Exporter.copyToDownloads(app, tmp, name, if (ext == "step") "application/step" else "model/stl")
                    Pair("ダウンロード/PocketCAD/$name に保存しました", uri)
                } catch (e: Exception) {
                    Pair("保存に失敗しました: ${e.message}", null)
                } finally {
                    handles.filter { it != 0L }.forEach { NativeCad.release(it) }
                }
            }
            _state.update { it.copy(message = res.first) }
            val uri = res.second
            if (share && uri != null) {
                onShare(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = if (ext == "step") "application/step" else "model/stl"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, name))
            }
        }
    }
}

package io.github.keigotakishima.handyslicer.feature.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.keigotakishima.handyslicer.core.arrange.Arrange
import io.github.keigotakishima.handyslicer.core.arrange.Placement
import io.github.keigotakishima.handyslicer.core.math.Quat
import io.github.keigotakishima.handyslicer.core.math.Vec3
import io.github.keigotakishima.handyslicer.core.meshio.StlReader
import io.github.keigotakishima.handyslicer.core.model.ModelObject
import io.github.keigotakishima.handyslicer.core.model.PrinterProfile
import io.github.keigotakishima.handyslicer.core.model.Scene
import io.github.keigotakishima.handyslicer.render.OrbitCamera
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream

enum class EditTool(val label: String) { MOVE("移動"), ROTATE("回転"), SCALE("拡大縮小"), LAY_ON_FACE("面で置く") }

/** One value a tool changes, e.g. the X position. */
enum class ToolParam(val tool: EditTool, val label: String, val unit: String, val step: Float) {
    X(EditTool.MOVE, "X 位置", "mm", 0.5f),
    Y(EditTool.MOVE, "Y 位置", "mm", 0.5f),
    RX(EditTool.ROTATE, "X 軸回転", "°", 1f),
    RY(EditTool.ROTATE, "Y 軸回転", "°", 1f),
    RZ(EditTool.ROTATE, "Z 軸回転", "°", 1f),
    PERCENT(EditTool.SCALE, "倍率", "%", 1f),
    SX(EditTool.SCALE, "幅 (X)", "mm", 0.5f),
    SY(EditTool.SCALE, "奥行 (Y)", "mm", 0.5f),
    SZ(EditTool.SCALE, "高さ (Z)", "mm", 0.5f);

    companion object {
        fun of(tool: EditTool) = entries.filter { it.tool == tool }
    }
}

/** 読み込むファイル 1 つ（Android の Uri などに依存しない形）。 */
class ImportSource(val fileName: String, val open: () -> InputStream)

data class EditorUiState(
    val scene: Scene = Scene(),
    val selectedId: Long? = null,
    /** The open tool screen, or null on the main screen. */
    val activeTool: EditTool? = null,
    val param: ToolParam = ToolParam.X,
    val uniformScale: Boolean = true,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
) {
    val selected: ModelObject? get() = selectedId?.let(scene::find)
    val layOnFaceMode: Boolean get() = activeTool == EditTool.LAY_ON_FACE

    /** 造形範囲からはみ出している部品。 */
    val outsideIds: Set<Long> get() = scene.objects.filterNot { Placement.isInsideBed(it, scene.printer) }.map { it.id }.toSet()
}

/**
 * プレート編集画面の状態と操作。
 * 編集はすべて core/arrange の純粋関数で新しい Scene を作り、履歴に積む。
 */
class EditorViewModel : ViewModel() {

    private val _state = MutableStateFlow(EditorUiState())
    val state: StateFlow<EditorUiState> = _state.asStateFlow()

    /** 画面回転などでビューが作り直されても視点を保つ。 */
    var savedCamera: OrbitCamera? = null

    private val history = History<Scene>(limit = 50)
    private var nextColor = 0
    private var dragStartScene: Scene? = null
    /** Undo depth when the tool screen opened: ✕ goes back to it. */
    private var toolMark = 0
    private var dialStart: Pair<Scene, Float>? = null

    private val current get() = _state.value

    private fun commit(newScene: Scene, selectedId: Long? = current.selectedId) {
        if (newScene == current.scene && selectedId == current.selectedId) return
        if (newScene != current.scene) history.push(current.scene)
        _state.update {
            it.copy(scene = newScene, selectedId = selectedId, canUndo = history.canUndo, canRedo = history.canRedo)
        }
    }

    private fun updateSelected(op: (ModelObject) -> ModelObject) {
        val sel = current.selected ?: return
        commit(current.scene.replace(op(sel)))
    }

    // ---- 読み込み ----

    fun import(sources: List<ImportSource>) {
        if (sources.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            var scene = current.scene
            var lastId: Long? = null
            val errors = ArrayList<String>()
            for (src in sources) {
                if (!src.fileName.endsWith(".stl", ignoreCase = true)) {
                    errors += "${src.fileName}: STL 以外の形式にはまだ対応していません"
                    continue
                }
                try {
                    val mesh = withContext(Dispatchers.IO) {
                        val bytes = src.open().use { it.readBytes() }
                        StlReader.read(bytes)
                    }
                    val obj = ModelObject(
                        id = ModelObject.newId(),
                        name = uniqueName(scene, src.fileName.substringBeforeLast('.')),
                        mesh = mesh,
                        colorIndex = nextColor++,
                    )
                    val placed = withContext(Dispatchers.Default) { Arrange.placeAtFreeSpot(scene, obj) }
                    scene = scene.add(placed)
                    lastId = placed.id
                } catch (e: OutOfMemoryError) {
                    errors += "${src.fileName}: ファイルが大きすぎます"
                } catch (e: Exception) {
                    errors += "${src.fileName}: ${e.message ?: "読み込みに失敗しました"}"
                }
            }
            _state.update { it.copy(busy = false) }
            commit(scene, lastId ?: current.selectedId)
            val ok = sources.size - errors.size
            val msg = buildString {
                if (ok > 0) append("${ok} 個の部品を追加しました")
                if (errors.isNotEmpty()) {
                    if (isNotEmpty()) append("\n")
                    append(errors.joinToString("\n"))
                }
            }
            _state.update { it.copy(message = msg) }
        }
    }

    private fun uniqueName(scene: Scene, base: String): String {
        val names = scene.objects.map { it.name }.toSet()
        if (base !in names) return base
        var i = 2
        while ("$base ($i)" in names) i++
        return "$base ($i)"
    }

    // ---- 選択・ドラッグ ----

    fun onTap(objectId: Long?, triangle: Int) {
        if (current.layOnFaceMode) {
            if (objectId != null && triangle >= 0) {
                val o = current.scene.find(objectId) ?: return
                // stays in the tool: another face can be tried, ✓ keeps it, ✕ goes back
                commit(current.scene.replace(Placement.layOnFace(o, triangle)), objectId)
            }
            return
        }
        _state.update { it.copy(selectedId = objectId) }
    }

    fun select(objectId: Long?) = _state.update { it.copy(selectedId = objectId) }

    fun onDragStart(objectId: Long) {
        dragStartScene = current.scene
        _state.update { it.copy(selectedId = objectId) }
    }

    fun onDrag(objectId: Long, dx: Float, dy: Float) {
        val o = current.scene.find(objectId) ?: return
        // ドラッグ中は履歴に積まない（指を離したときに 1 回分として積む）
        _state.update { it.copy(scene = it.scene.replace(Placement.moveBy(o, dx, dy))) }
    }

    fun onDragEnd(@Suppress("UNUSED_PARAMETER") objectId: Long) {
        val start = dragStartScene ?: return
        dragStartScene = null
        if (start != current.scene) {
            history.push(start)
            _state.update { it.copy(canUndo = history.canUndo, canRedo = history.canRedo) }
        }
    }

    // ---- 変形 ----

    // ---- tool screens ----

    /** Opens [tool] for the selected part (the only part if nothing is selected). */
    fun startTool(tool: EditTool) {
        if (current.scene.objects.isEmpty()) return
        if (tool != EditTool.LAY_ON_FACE && current.selected == null) {
            val only = current.scene.objects.singleOrNull()
            if (only == null) {
                _state.update { it.copy(message = "部品をタップして選んでから「${tool.label}」を押してください") }
                return
            }
            _state.update { it.copy(selectedId = only.id) }
        }
        toolMark = history.undoDepth
        _state.update { it.copy(activeTool = tool, param = ToolParam.of(tool).firstOrNull() ?: it.param) }
    }

    /** ✓: keeps the changes. */
    fun applyTool() = _state.update { it.copy(activeTool = null) }

    /** ✕: drops the changes made since the tool opened. */
    fun cancelTool() {
        var scene = current.scene
        while (history.undoDepth > toolMark) scene = history.undo(scene) ?: break
        history.clearRedo()
        _state.update { it.copy(scene = scene, activeTool = null, canUndo = history.canUndo, canRedo = history.canRedo) }
    }

    fun setParam(p: ToolParam) = _state.update { it.copy(param = p) }

    /** Current value of [p] for the selected part. */
    fun valueOf(p: ToolParam): Float {
        val o = current.selected ?: return 0f
        return when (p) {
            ToolParam.X -> o.transform.position.x
            ToolParam.Y -> o.transform.position.y
            ToolParam.RX -> o.transform.rotation.toEulerDegrees()[0]
            ToolParam.RY -> o.transform.rotation.toEulerDegrees()[1]
            ToolParam.RZ -> o.transform.rotation.toEulerDegrees()[2]
            ToolParam.PERCENT -> o.transform.scale[0] * 100f
            ToolParam.SX -> o.scaledSize[0]
            ToolParam.SY -> o.scaledSize[1]
            ToolParam.SZ -> o.scaledSize[2]
        }
    }

    private fun withValue(o: ModelObject, p: ToolParam, v: Float): ModelObject = when (p) {
        ToolParam.X -> Placement.setPositionXY(o, v, o.transform.position.y)
        ToolParam.Y -> Placement.setPositionXY(o, o.transform.position.x, v)
        ToolParam.RX, ToolParam.RY, ToolParam.RZ ->
            Placement.setRotationEuler(o, o.transform.rotation.toEulerDegrees().with(p.ordinal - ToolParam.RX.ordinal, v))
        ToolParam.PERCENT -> {
            val f = (v / 100f).coerceIn(0.001f, 1000f)
            val s = o.transform.scale
            Placement.setScale(o, s * (f / s[0]))
        }
        ToolParam.SX, ToolParam.SY, ToolParam.SZ -> {
            val axis = p.ordinal - ToolParam.SX.ordinal
            val base = o.mesh.bounds.size[axis]
            if (base <= 0f || v <= 0f) o else {
                val f = v / base
                val s = o.transform.scale
                Placement.setScale(o, if (current.uniformScale) s * (f / s[axis]) else s.with(axis, f))
            }
        }
    }

    /** Sets [p] to [v] (one undo step). */
    fun setValue(p: ToolParam, v: Float) = updateSelected { withValue(it, p, v) }

    /** −/+ buttons: [steps] steps of [p]. */
    fun nudge(p: ToolParam, steps: Int) = setValue(p, snap(valueOf(p) + steps * p.step, p.step))

    fun beginDial(p: ToolParam) {
        dialStart = current.scene to valueOf(p)
    }

    /** Dial moved [steps] since [beginDial]: changes the part without an undo step each time. */
    fun dialTo(p: ToolParam, steps: Int) {
        val (_, v0) = dialStart ?: return
        val sel = current.selected ?: return
        val v = snap(v0 + steps * p.step, p.step)
        _state.update { it.copy(scene = it.scene.replace(withValue(sel, p, v))) }
    }

    fun endDial() {
        val (start, _) = dialStart ?: return
        dialStart = null
        if (start != current.scene) {
            history.push(start)
            _state.update { it.copy(canUndo = history.canUndo, canRedo = history.canRedo) }
        }
    }

    private fun snap(v: Float, step: Float) = Math.round(v / step) * step

    fun setPosition(x: Float? = null, y: Float? = null) = updateSelected {
        Placement.setPositionXY(it, x ?: it.transform.position.x, y ?: it.transform.position.y)
    }

    fun setRotation(axis: Int, degrees: Float) = updateSelected {
        val e = it.transform.rotation.toEulerDegrees()
        Placement.setRotationEuler(it, e.with(axis, degrees))
    }

    fun rotateBy(axis: Int, degrees: Float) = updateSelected {
        val a = when (axis) { 0 -> Vec3.UNIT_X; 1 -> Vec3.UNIT_Y; else -> Vec3.UNIT_Z }
        Placement.rotateBy(it, a, degrees)
    }

    fun resetRotation() = updateSelected {
        Placement.dropToBed(it.copy(transform = it.transform.copy(rotation = Quat.IDENTITY)))
    }

    fun setUniformScale(enabled: Boolean) = _state.update { it.copy(uniformScale = enabled) }

    /** 拡大率（%）を設定。均等モードなら 3 軸とも同じ倍率で変える。 */
    fun setScalePercent(axis: Int, percent: Float) = updateSelected {
        val f = (percent / 100f).coerceIn(0.001f, 1000f)
        val s = it.transform.scale
        val ns = if (current.uniformScale) {
            val ratio = f / s[axis]
            s * ratio
        } else {
            s.with(axis, f)
        }
        Placement.setScale(it, ns)
    }

    /** 寸法（mm）を設定。 */
    fun setSize(axis: Int, mm: Float) = updateSelected {
        val base = it.mesh.bounds.size[axis]
        if (base <= 0f || mm <= 0f) return@updateSelected it
        val f = mm / base
        val s = it.transform.scale
        val ns = if (current.uniformScale) s * (f / s[axis]) else s.with(axis, f)
        Placement.setScale(it, ns)
    }

    fun resetScale() = updateSelected { Placement.setScale(it, Vec3.ONE) }

    fun toggleLayOnFace() = if (current.layOnFaceMode) applyTool() else startTool(EditTool.LAY_ON_FACE)

    // ---- 部品の追加・削除・整列 ----

    fun arrangeAll() {
        if (current.scene.objects.isEmpty()) return
        commit(Arrange.arrange(current.scene))
    }

    fun centerSelected() = updateSelected { Placement.centerOnBed(it, current.scene.printer) }

    fun duplicateSelected() {
        val sel = current.selected ?: return
        val copy = sel.copy(id = ModelObject.newId(), name = uniqueName(current.scene, sel.name))
        val placed = Arrange.placeAtFreeSpot(current.scene, copy)
        commit(current.scene.add(placed), placed.id)
    }

    fun deleteSelected() {
        val sel = current.selected ?: return
        commit(current.scene.remove(sel.id), null)
    }

    fun deleteAll() {
        if (current.scene.objects.isEmpty()) return
        commit(current.scene.copy(objects = emptyList()), null)
    }

    fun selectPrinter(printer: PrinterProfile) {
        if (printer == current.scene.printer) return
        commit(current.scene.copy(printer = printer))
    }

    // ---- 履歴 ----

    fun undo() {
        val prev = history.undo(current.scene) ?: return
        applyHistory(prev)
    }

    fun redo() {
        val next = history.redo(current.scene) ?: return
        applyHistory(next)
    }

    private fun applyHistory(scene: Scene) {
        val sel = current.selectedId?.takeIf { scene.find(it) != null }
        _state.update { it.copy(scene = scene, selectedId = sel, canUndo = history.canUndo, canRedo = history.canRedo) }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }
}

/** 元に戻す / やり直しの履歴。 */
class History<T>(private val limit: Int) {
    private val undoStack = ArrayDeque<T>()
    private val redoStack = ArrayDeque<T>()

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()
    val undoDepth get() = undoStack.size

    fun clearRedo() = redoStack.clear()

    fun push(state: T) {
        undoStack.addLast(state)
        if (undoStack.size > limit) undoStack.removeFirst()
        redoStack.clear()
    }

    fun undo(current: T): T? {
        val prev = undoStack.removeLastOrNull() ?: return null
        redoStack.addLast(current)
        return prev
    }

    fun redo(current: T): T? {
        val next = redoStack.removeLastOrNull() ?: return null
        undoStack.addLast(current)
        return next
    }
}

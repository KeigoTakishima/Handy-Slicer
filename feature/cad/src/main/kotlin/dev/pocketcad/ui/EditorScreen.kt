package dev.pocketcad.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.pocketcad.gl.CadStage
import dev.pocketcad.gl.CadView
import dev.pocketcad.gl.DimShape
import dev.pocketcad.gl.FaceShape
import dev.pocketcad.gl.ViewPreset
import dev.pocketcad.model.Feature
import dev.pocketcad.model.FeatureTypes
import dev.pocketcad.model.ParamKind
import dev.pocketcad.model.TopFace
import dev.pocketcad.model.Project
import dev.pocketcad.model.fmt
import dev.pocketcad.model.DIR_KEY
import dev.pocketcad.model.SKREF_KEY
import dev.pocketcad.model.chosenRegions
import dev.pocketcad.model.SkCon
import dev.pocketcad.model.SkKind
import dev.pocketcad.model.SkFreedom
import dev.pocketcad.model.holeAxes
import dev.pocketcad.model.label

private val PANEL = Color(0xCC1F2023)
private val PANEL_STRONG = Color(0xEB1F2023)
private val HINT = Color(0xFFB8BCC4)
private val AXES = arrayOf("X", "Y", "Z")

/** Finger travel per mode when switching modes with an up/down swipe. */
private val PICK_STEP = 28.dp

@Composable
fun EditorScreen(vm: EditorViewModel, onBack: () -> Unit, onPrint: () -> Unit = {}) {
    val st by vm.state.collectAsState()
    val mesh by vm.mesh.collectAsState()
    val project = st.project ?: return
    val context = LocalContext.current
    var renaming by remember { mutableStateOf(false) }
    var cadView by remember { mutableStateOf<CadView?>(null) }
    val prefs = remember { context.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE) }
    // share of the height used by the feature tree when it is shown, changed with its handle
    var treeFrac by remember { mutableFloatStateOf(prefs.getFloat("treeFrac", 0.38f)) }

    BackHandler(enabled = st.session != null) { vm.cancelTool() }
    BackHandler(enabled = st.facePick != null) { vm.cancelFacePick() }
    BackHandler(enabled = st.sketch != null) { vm.cancelSketch() }
    BackHandler(enabled = st.session == null && st.showTree) { vm.toggleTree() }
    BackHandler(enabled = st.measure != null) { vm.closeMeasure() }

    QuickMessage(st.message) { vm.clearMessage() }
    // orange marker at the feature being changed; cyan rings at the centres the position can be measured from
    LaunchedEffect(st.selected, st.activeParam, st.project, st.info, st.session, st.facePick, st.faceOffset, st.moveMode, st.posAxis, st.sketch, st.edgeCands, st.shellCands, st.measure, st.treeHl, cadView) {
        val v = cadView ?: return@LaunchedEffect
        if (st.session == null) v.setMarker(null, null) else {
            val m = vm.markerFor(st)
            v.setMarker(m?.first, m?.second, vm.movePlaneFor(st))
        }
        v.setRefPoints(vm.refPoints(st).map { it.second to it.third })
        // faces to put a new shape on
        val tool = st.facePick
        val sk = st.sketch
        v.setFaces(when {
            sk != null -> listOf(sk.face).map { FaceShape(it.parts, it.plane, it.label, it.centre) }
            tool == null -> emptyList()
            else -> vm.faces(tool).map { FaceShape(it.parts, it.plane, it.label, it.centre, it.weak) }
        })
        // the outline being sketched on that face
        v.setSketch(sk?.let { vm.sketchShape(it) })
        // sketching: seen through a parallel (telecentric) projection
        v.setOrtho(sk != null)
        // 押し出し: the profiles it can use; elsewhere the finished sketches as thin curves
        v.setProfiles(vm.profilesFor(st).map { it.shape })
        v.setSketchCurves(vm.sketchCurves(st))
        // 回転: its axis and the lines that can be it
        vm.axisView(st).let { (ax, marks) -> v.setAxis(ax, marks) }
        // 丸め / 面取り: the edges to pick
        vm.edgeView(st).let { (lines, mids, chosen) -> v.setEdges(lines, mids, chosen) }
        // 中空化: the faces to leave open, tapped directly
        vm.shellView(st).let { (faces, chosen) -> v.setShellFaces(faces, chosen) }
        // sketching: no tilting off the sketch plane
        v.planeLock = sk != null
        v.labelTaps = sk == null || sk.skTool == SkTool.SELECT || sk.skTool == SkTool.DIM || sk.skTool == SkTool.CONSTRAIN
        // dimensions and the reference point of the feature being changed
        val (dims, ref, refName) = vm.dimsFor(st)
        val sel = project.features.getOrNull(st.selected)
        val refAxis = if (sel?.type == "hole") when (sel.s("axis")) { "x" -> 0; "y" -> 1; else -> 2 } else 2
        val ms = st.measure
        if (ms != null) {
            // 計測: the shortest distance between the two picks as a dimension
            val a = ms.from; val b = ms.to; val dd = ms.dist
            v.setDims(if (a != null && b != null && dd != null && dd > 1e-6) listOf(DimShape(a, b, emptyList(), fmt(dd) + " mm", true)) else emptyList(), null)
        } else v.setDims(dims.map { (d, on) -> DimShape(d.a, d.b, d.ext, d.text, on, d.key) }, ref, refAxis, refName)
        v.setMeasure(ms != null, ms?.edges.orEmpty(), ms?.picks.orEmpty().map { it.p })
        v.moveMode = st.session != null && st.moveMode
        // a shape on a face is dragged on it by the handle at its position (no mode to switch)
        v.setMoveFrame(vm.moveFrame(st))
        v.toolMode = st.session != null || tool != null || sk != null || st.measure != null
        // 1.54 main screen: a tap on the part highlights the feature that made that face (tree + view)
        v.partTaps = !v.toolMode
        v.setPartHighlight(if (v.partTaps) st.treeHl else -1)
    }

    // a full sketch is drawn looking straight at the face
    val sketching = st.sketch != null
    val sketchFace = st.sketch?.face?.id
    LaunchedEffect(sketchFace, cadView) {
        val pl = st.sketch?.face?.plane ?: return@LaunchedEffect
        cadView?.let { it.fitView(); it.lookAtSketch(pl) }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val totalPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val session = st.session
        Column(Modifier.fillMaxSize()) {
            val picking = st.facePick
            val sketch = st.sketch
            if (sketch != null) SketchTopBar(vm, sketch)
            else if (picking != null) FacePickTopBar(picking)
            else if (session == null) MainTopBar(vm, st, project, onBack, onRename = { renaming = true }, onPrint = onPrint)
            else ToolTopBar(vm, st, project, session)
            ViewArea(vm, st, project, Modifier.fillMaxWidth().weight(1f),
                meshUpdate = { it.setMeshIfNew(mesh) }, onCreated = { cadView = it },
                onPreset = { cadView?.setView(it) }, cadView = cadView)
            if (sketch != null) {
                SketchPanel(vm, sketch)
            } else if (picking != null) {
                FacePickPanel(vm, picking, vm.faces(picking))
            } else if (session == null) {
                if (st.showTree) {
                    // handle: drag to change the height of the tree
                    Box(
                        Modifier.fillMaxWidth().height(22.dp).background(MaterialTheme.colorScheme.surfaceVariant)
                            .semantics { contentDescription = "ツリーの高さ調整" }
                            .draggable(
                                orientation = Orientation.Vertical,
                                state = rememberDraggableState { d -> treeFrac = (treeFrac - d / totalPx).coerceIn(0.15f, 0.7f) },
                                onDragStopped = { prefs.edit().putFloat("treeFrac", treeFrac).apply() },
                            ),
                        contentAlignment = Alignment.Center,
                    ) { Box(Modifier.size(56.dp, 5.dp).background(Color.Gray, RoundedCornerShape(3.dp))) }
                    Box(Modifier.fillMaxWidth().height(with(LocalDensity.current) { (totalPx * treeFrac).toDp() })) {
                        TreePanel(vm, st, project)
                    }
                }
                val ms = st.measure
                if (ms != null) MeasurePanel(vm, ms) else ToolBar(vm)
            } else {
                ToolPanel(vm, st, project, session)
            }
        }
    }
    }

    st.dimEdit?.let { DimDialog(vm, st, project, it) }
    if (renaming) {
        TextInputDialog("名前の変更", project.name, onDismiss = { renaming = false }) {
            vm.rename(it); renaming = false
        }
    }
}

// ---------------------------------------------------------------- top bars
@Composable
private fun MainTopBar(vm: EditorViewModel, st: EditorState, project: Project, onBack: () -> Unit, onRename: () -> Unit, onPrint: () -> Unit) {
    var exportMenu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TopIconButton("‹", "一覧に戻る", onBack)
        Text(project.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 17.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f).clickable(onClick = onRename).padding(horizontal = 4.dp))
        TopIconButton("↶", "元に戻す", vm::undo, enabled = st.canUndo)
        TopIconButton("↷", "やり直す", vm::redo, enabled = st.canRedo)
        TopPill("ツリー", vm::toggleTree, selected = st.showTree)
        Box {
            TopPill("出力", { exportMenu = true }, primary = true)
            DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                val share: (android.content.Intent) -> Unit = { context.startActivity(it) }
                DropdownMenuItem(text = { Text("STEP を保存") }, onClick = { exportMenu = false; vm.export("step", false, share) })
                DropdownMenuItem(text = { Text("STL を保存") }, onClick = { exportMenu = false; vm.export("stl", false, share) })
                DropdownMenuItem(text = { Text("STEP を保存して共有") }, onClick = { exportMenu = false; vm.export("step", true, share) })
                DropdownMenuItem(text = { Text("STL を保存して共有") }, onClick = { exportMenu = false; vm.export("stl", true, share) })
                DropdownMenuItem(text = { Text("スライサーへ送る…") }, onClick = {
                    exportMenu = false
                    if (st.error != null) vm.showMessage("エラーを直してから送ってください") else onPrint()
                })
            }
        }
    }
}

@Composable
private fun FacePickTopBar(tool: CadTool) {
    Row(
        Modifier.fillMaxWidth().height(60.dp).padding(start = 16.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolGlyph(tool.id, 24.dp)
        Text(if (tool.isSketch) "スケッチ: 描く面を選ぶ" else "${tool.label}: 配置する面を選ぶ", fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 12.dp))
    }
}

/** Before a shape is made: the faces it can go on, as a list (the 3D view shows them too, tap one there). */
@Composable
private fun FacePickPanel(vm: EditorViewModel, tool: CadTool, faces: List<TopFace>) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(top = 8.dp)) {
        Text(if (tool.isSketch) "スケッチを描く面 (緑) をタップするか、下の一覧から選んでください。"
            else "緑の面をタップすると、その位置に${tool.label}を作ります。下の一覧から選ぶと面の中心に作ります。",
            fontSize = 12.sp, color = HINT, modifier = Modifier.padding(horizontal = 14.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            faces.forEachIndexed { i, f ->
                FilterChip(selected = false, onClick = { vm.pickFace(i) }, label = { Text(f.label) },
                    modifier = Modifier.semantics { contentDescription = "面 ${f.label}" })
            }
        }
        if (tool.isSketch) OffsetRow(vm)
        Row(
            Modifier.fillMaxWidth().height(68.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundAction(check = false, onClick = vm::cancelFacePick)
            Text(if (tool.isSketch) "面を選ぶとスケッチを始めます" else "面を選ぶと作成します", fontSize = 13.sp, color = HINT, modifier = Modifier.padding(start = 14.dp))
        }
    }
}

/**
 * 1.41: the size a 円 / 長方形 / スロット is put at with one tap: a button per size (the one the dial changes is
 * highlighted; tapping it again types the value), the dial, and 2 点 to draw it with two points as before.
 */
@Composable
private fun QuickSizeRow(vm: EditorViewModel, st: EditorState, keys: List<Pair<String, String>>) {
    val key = st.skSizeKey.takeIf { k -> keys.any { it.first == k } } ?: keys.first().first
    if (key != st.skSizeKey) LaunchedEffect(key) { vm.setSkSizeKey(key) }
    var typing by remember { mutableStateOf<String?>(null) }
    Row(
        Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        SmallButton("2 点", "2 点で描く") { vm.setSkQuick(false) }
        for ((k, name) in keys) {
            val v = st.skSizes[k] ?: QUICK_SIZES[k]!!
            val on = k == key
            Column(
                Modifier.clip(RoundedCornerShape(10.dp))
                    .background(if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { if (on) typing = k else vm.setSkSizeKey(k) }
                    .semantics { contentDescription = "$name ${fmt(v, 3)} mm"; selected = on }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(name, fontSize = 10.sp, color = HINT)
                Text(fmt(v), fontSize = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
            }
        }
        Dial(
            key = "quick_$key", value = st.skSizes[key] ?: QUICK_SIZES[key]!!, kind = ParamKind.LENGTH,
            description = "大きさの目盛り", onStart = vm::beginSizeDial, onSteps = vm::sizeDialTo, onEnd = {},
            modifier = Modifier.weight(1f), height = 46.dp,
        )
    }
    typing?.let { k ->
        val name = keys.firstOrNull { it.first == k }?.second ?: ""
        TextInputDialog(name + " (mm)", fmt(st.skSizes[k] ?: 0.0, 3), onDismiss = { typing = null }) { s ->
            s.trim().replace(',', '.').toDoubleOrNull()?.let { vm.setSkSize(k, it) }
            typing = null
        }
    }
}

/**
 * 1.45 文字: the text (tap to type it), its 書体 (tap to change), its height (大文字の高さ) on the dial;
 * a tap in the sketch puts it there, centred.
 */
@Composable
private fun TextRow(vm: EditorViewModel, st: EditorState) {
    var typing by remember { mutableStateOf(false) }
    var typingH by remember { mutableStateOf(false) }
    val h = st.skSizes["th"] ?: 5.0
    Row(
        Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Column(
            Modifier.widthIn(min = 56.dp, max = 110.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable { typing = true }.semantics { contentDescription = "文字 ${st.skText}" }.padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text("文字", fontSize = 10.sp, color = HINT)
            Text(st.skText.ifEmpty { "(なし)" }, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        SmallButton(TEXT_FONTS[st.skFont].first, "書体 ${TEXT_FONTS[st.skFont].first} (タップで切替)") { vm.cycleSkFont() }
        Column(
            Modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
                .clickable { typingH = true }.semantics { contentDescription = "高さ ${fmt(h, 3)} mm" }
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("高さ", fontSize = 10.sp, color = HINT)
            Text(fmt(h), fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Dial(
            key = "quick_th", value = h, kind = ParamKind.LENGTH, description = "大きさの目盛り",
            onStart = { vm.setSkSizeKey("th"); vm.beginSizeDial("th") }, onSteps = vm::sizeDialTo, onEnd = {},
            modifier = Modifier.weight(1f), height = 46.dp,
        )
    }
    if (typing) TextInputDialog("文字", st.skText, onDismiss = { typing = false }) { vm.setSkText(it); typing = false }
    if (typingH) TextInputDialog("文字の高さ (mm)", fmt(h, 3), onDismiss = { typingH = false }) { s ->
        s.trim().replace(',', '.').toDoubleOrNull()?.let { vm.setSkSize("th", it) }
        typingH = false
    }
}

/** オフセット of the sketch plane: how far off the chosen face it is (a value, its dial, ± for the other side). */
@Composable
private fun OffsetRow(vm: EditorViewModel) {
    val st by vm.state.collectAsState()
    val off = st.faceOffset
    var typing by remember { mutableStateOf(false) }
    var start by remember { mutableStateOf(0.0) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("オフセット", fontSize = 12.sp, color = HINT)
        ValueBox(fmt(off) + " mm", "オフセットの値 ${fmt(off, 3)}", Modifier.width(80.dp), height = 44.dp) { typing = true }
        SmallButton("±", "オフセットの向きを反転") { vm.setFaceOffset(-off) }
        Dial(
            key = "faceOffset", value = off, kind = ParamKind.LENGTH, description = "オフセットの目盛り",
            onStart = { start = vm.state.value.faceOffset; true }, onSteps = { d -> vm.setFaceOffset(start + d) }, onEnd = {},
            modifier = Modifier.weight(1f), height = 44.dp,
        )
    }
    if (typing) {
        var text by remember { mutableStateOf(if (off == 0.0) "" else fmt(off)) }
        val parsed = text.trim().replace(',', '.').toDoubleOrNull()
        val focus = remember { androidx.compose.ui.focus.FocusRequester() }
        LaunchedEffect(Unit) { kotlinx.coroutines.delay(100); runCatching { focus.requestFocus() } }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { typing = false },
            title = { Text("オフセット") },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true, isError = parsed == null, suffix = { Text("mm") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Text),
                    modifier = Modifier.focusRequester(focus).semantics { contentDescription = "オフセット の入力" },
                )
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { parsed?.let { vm.setFaceOffset(it) }; typing = false }, enabled = parsed != null) { Text("OK") } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { typing = false }) { Text("キャンセル") } },
        )
    }
}

@Composable
private fun SketchTopBar(vm: EditorViewModel, d: SketchDraft) {
    Row(
        Modifier.fillMaxWidth().height(60.dp).padding(start = 16.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TopIconButton("✕", "スケッチをキャンセル", vm::cancelSketch)
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(if (d.legacy) "#${d.editIndex + 1} の断面スケッチ" else if (d.editIndex >= 0) "#${d.editIndex + 1} スケッチを編集" else "スケッチ",
                fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // 1.55 whether everything is held where it is (white) or not yet (yellow)
            val free = freeCount(d, vm.freedomOf(d.sk))
            Text(if (free == 0) "すべて確定" else "未確定 $free 点", fontSize = 11.sp, maxLines = 1,
                color = if (free == 0) Color(0xFFEEF0F3) else Color(0xFFFFD64F),
                modifier = Modifier.semantics { contentDescription = if (free == 0) "スケッチ すべて確定" else "スケッチ 未確定 $free 点" })
        }
        TopPill("拘束", { vm.openConsTree(null) }, selected = d.consTree != null, description = "拘束の一覧")
        TopIconButton("↶", "スケッチを元に戻す", vm::undoSketch, enabled = d.history.isNotEmpty() || d.pending.isNotEmpty())
        TopPill(if (d.legacy) "完了 ✓" else "終了 ✓", vm::runSketch, primary = true, description = "スケッチを終了")
    }
}

/**
 * Step 1 of 押し出し: the cross-section is sketched on the face with lines, rectangles, circles, arcs,
 * polygons and slots, given dimensions and constraints; 次へ goes on to step 2 (distance and operation).
 */
@Composable
private fun SketchPanel(vm: EditorViewModel, d: SketchDraft) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(top = 6.dp, bottom = 2.dp)) {
        if (d.consTree != null) ConsTree(vm, d)
        val hint = when (d.skTool) {
            SkTool.LINE -> if (d.pending.isEmpty()) "始点をタップ (近くの点にはくっつきます)" else "次の点をタップ・始点をタップで閉じる・ツールを押し直すと終了"
            SkTool.RECT -> if (d.pending.isEmpty()) "長方形の角をタップ" else "対角の角をタップ"
            SkTool.CIRCLE -> if (d.pending.isEmpty()) "円の中心をタップ" else "円周の位置をタップ"
            SkTool.ARC -> when (d.pending.size) { 0 -> "円弧の始点をタップ"; 1 -> "円弧の終点をタップ"; else -> "円弧が通る点をタップ" }
            SkTool.POLYGON -> if (d.pending.isEmpty()) "多角形の中心をタップ" else "角の位置をタップ"
            SkTool.SLOT -> when (d.pending.size) { 0 -> "スロットの一方の中心をタップ"; 1 -> "もう一方の中心をタップ"; else -> "幅の位置をタップ" }
            SkTool.TEXT -> "タップした位置に文字を置きます"
            SkTool.SELECT -> "タップで選択 → 削除。線・円・点をドラッグで移動。数字をタップで寸法を変更"
            SkTool.TRIM -> "消す部分をタップ (交点と交点の間、または交点から端まで。交わる線がなければ全体)"
            SkTool.DIM -> if (d.picks.isEmpty()) "線・円・点・中点 (◇)・原点・部品の角や辺 (紫) をタップ (円はすぐ、ほかは 2 つめで距離や角度)" else "2 つめをタップ (同じ線をもう一度で長さ・原点や部品の角・辺も可)"
            SkTool.CONSTRAIN -> "「${d.rule.label}」: " + when (d.rule) {
                SkRule.HORIZ, SkRule.VERT -> if (d.picks.isEmpty()) "線、または点をタップ (点は 2 つめの点・原点・部品の角とそろえる)" else "そろえる 2 つめの点・原点・部品の角 (紫) をタップ"
                SkRule.COINCIDENT -> "点か線の中点 (◇) をタップ → 重ねる点・中点・線・円か原点をタップ"
                SkRule.TANGENT -> "線と円 (円弧) をタップ"
                SkRule.EQUAL -> if (d.picks.isEmpty()) "線か円 (円弧) をタップ" else "2 つめの線 (長さが等しく)、または円・円弧 (半径が等しく) をタップ"
                SkRule.CONCENTRIC -> if (d.picks.isEmpty()) "円か円弧をタップ" else "中心をそろえる円・円弧をタップ"
                else -> if (d.picks.isEmpty()) "1 つめをタップ" else "2 つめをタップ"
            } + "・緑の記号をタップか「一覧」で拘束を削除"
            SkTool.PROFILE -> "閉じた領域をタップで押し出す/外すを切り替え (オレンジが押し出す範囲)"
        }
        // one row of fixed height (the 3D view keeps its size and zoom while drawing): the dial of a dimension,
        // what the tool needs, or the hint
        val adjust = d.adjust
        val adjValue = vm.adjustValue(d)
        val st by vm.state.collectAsState()
        val qk = quickKeys(d.skTool)
        if (adjust == null && d.skTool == SkTool.TEXT) {
            TextRow(vm, st)
        } else if (adjust == null && st.skQuick && qk.isNotEmpty()) {
            QuickSizeRow(vm, st, qk)
        } else if (adjust != null && adjValue != null) {
            Row(
                Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val angle = vm.adjustIsAngle(d)
                val kind = when (adjust) {
                    is DimEdit.SkSize -> d.sk.ent(adjust.e)?.let { d.sk.sizeKind(it) }
                    is DimEdit.SkDim -> d.sk.con(adjust.id)?.kind
                    else -> null
                }
                if (adjust is DimEdit.SkText) {
                    Text("文字の\n高さ", fontSize = 12.sp, color = HINT, maxLines = 2, modifier = Modifier.width(44.dp))
                } else if (kind == SkCon.DIST || kind == SkCon.DX || kind == SkCon.DY) {
                    // straight → horizontal → vertical
                    SmallButton((SK_KIND_NAMES[kind] ?: "") + " ⇄", "寸法の向きを切替") { vm.cycleDistKind() }
                } else Text(SK_KIND_NAMES[kind] ?: "寸法", fontSize = 12.sp, color = HINT, maxLines = 2, modifier = Modifier.width(44.dp))
                ValueBox(fmt(adjValue) + if (angle) "°" else "", "寸法の値 ${fmt(adjValue, 3)}", Modifier.width(70.dp), height = 44.dp) {
                    vm.openDimEdit(adjust)
                }
                // 駆動 (holds the value) ⇄ 従動 (only measures, in brackets)
                if (adjust !is DimEdit.SkText) {
                    val driving = vm.adjustDriving(d)
                    SmallButton(if (driving) "駆動" else "従動", if (driving) "駆動寸法 (タップで従動寸法に)" else "従動寸法 (タップで駆動寸法に)") { vm.toggleDriving() }
                    SmallButton("✕", "寸法を削除", danger = true) { vm.removeAdjust() }
                }
                Dial(
                    key = adjust.toString(), value = adjValue, kind = if (angle) ParamKind.ANGLE else ParamKind.LENGTH,
                    description = "寸法の目盛り", onStart = vm::beginSkDial, onSteps = vm::skDialTo, onEnd = vm::endSkDial,
                    modifier = Modifier.weight(1f), height = 46.dp,
                )
                SmallButton("✕", "寸法の調整を閉じる") { vm.closeAdjust() }
            }
        } else Row(
            Modifier.fillMaxWidth().height(54.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                // 1.46: a 文字 as a whole: its height (on the dial) and 削除; it is dragged to move it
                d.skTool == SkTool.SELECT && d.picked?.startsWith("t:") == true -> {
                    val g = d.picked.substringAfter(':').toInt()
                    val b = d.sk.groupBox(g)
                    Text("文字", fontSize = 13.sp)
                    if (b != null) SmallButton("高さ ${fmt(b[3] - b[1])} mm", "選んだ文字の高さ") { vm.adjustText(g) }
                    SmallButton("削除", "選んだものを削除", danger = true) { vm.deletePicked() }
                    Text("ドラッグで移動", fontSize = 11.sp, color = HINT)
                }
                d.skTool == SkTool.SELECT && d.picked != null -> {
                    val id = d.picked.substringAfter(':').toInt()
                    if (d.picked.startsWith("p:")) {
                        val q = d.sk.xy(id)
                        Text("点", fontSize = 13.sp)
                        SmallButton("X ${fmt(q[0])}", "点の X 位置") { vm.openDimEdit(DimEdit.SkPos(id, 0)) }
                        SmallButton("Y ${fmt(q[1])}", "点の Y 位置") { vm.openDimEdit(DimEdit.SkPos(id, 1)) }
                    } else d.sk.ent(id)?.let { e ->
                        val name = when (e.kind) { SkKind.LINE -> "線"; SkKind.CIRCLE -> "円"; SkKind.ARC -> "円弧" }
                        Text(name, fontSize = 13.sp)
                        SmallButton(fmt(d.sk.sizeOf(e)) + " mm", "選んだ${name}の寸法") { vm.adjustSize(id) }
                    }
                    // 1.53 its constraints, to delete them (1.55 in the tree, with its dimensions)
                    val nc = d.sk.consOn(d.picked).size
                    if (nc > 0) SmallButton("拘束 $nc", "選んだものの拘束") { vm.openConsTree(d.picked) }
                    SmallButton("削除", "選んだものを削除", danger = true) { vm.deletePicked() }
                }
                // 1.41: back to one tap at a size
                quickKeys(d.skTool).isNotEmpty() -> {
                    SmallButton("1 タップ", "1 タップで置く") { vm.setSkQuick(true) }
                    Text(hint, fontSize = 12.sp, color = HINT, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(300.dp))
                }
                d.skTool == SkTool.POLYGON -> {
                    Text("辺の数", fontSize = 13.sp)
                    SmallButton("−", "辺を減らす", enabled = d.sides > 3) { vm.setSides(d.sides - 1) }
                    Text("${d.sides}", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { contentDescription = "辺の数 ${d.sides}" })
                    SmallButton("+", "辺を増やす", enabled = d.sides < 24) { vm.setSides(d.sides + 1) }
                }
                d.skTool == SkTool.CONSTRAIN -> {
                    // 1.53 all the constraints, to delete them
                    SmallButton("一覧 ${d.sk.cons.size}", "拘束の一覧を開く") { vm.openConsTree(null) }
                    for (r in SkRule.entries) {
                        FilterChip(selected = d.rule == r, onClick = { vm.setRule(r) }, label = { Text(r.label) },
                            leadingIcon = { ToolGlyph(r.icon, 18.dp) },
                            modifier = Modifier.semantics { contentDescription = "拘束 ${r.label}" })
                    }
                }
                d.skTool == SkTool.DIM && d.picks.size == 1 && d.picks[0].startsWith("e:") -> {
                    val id = d.picks[0].substringAfter(':').toInt()
                    SmallButton("この線の長さ", "この線の長さ") { vm.adjustSize(id) }
                    Text(hint, fontSize = 11.sp, color = HINT, maxLines = 2)
                }
                else -> Text(hint, fontSize = 12.sp, color = HINT, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(380.dp))
            }
        }
        // the tools in one row at the bottom (taps work by the screen edge; the dial above stays clear of the
        // system's swipe gestures there)
        // the tools share the whole width
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (t in SkTool.entries.filter { it.draws }) SkChip(t, d.skTool == t) { vm.setSkTool(t) }
            Box(Modifier.padding(horizontal = 2.dp).width(1.dp).height(30.dp).background(HINT.copy(alpha = 0.5f)))
            // profiles are chosen in 押し出し; only the outline kept inside an older shape picks them here
            for (t in SkTool.entries.filter { !it.draws && (d.legacy || it != SkTool.PROFILE) }) SkChip(t, d.skTool == t) { vm.setSkTool(t) }
        }
    }
}

/** 1.55 points not held where they are (the many points of a 文字 and the part's fixed points not counted) */
private fun freeCount(d: SketchDraft, fr: SkFreedom): Int {
    val tp = d.sk.textPoints()
    return d.sk.pts.count { !it.fix && it.id !in tp && it.id !in fr.points }
}

/**
 * 1.55 the constraints and dimensions as a tree below the sketch: one branch per curve or point (white ● held where it
 * is, yellow ○ not yet), its constraints and dimensions under it. A row lights what it is about in the sketch
 * (cyan), each constraint has 削除.
 */
@Composable
private fun ConsTree(vm: EditorViewModel, d: SketchDraft) {
    val sk = d.sk
    val fr = vm.freedomOf(sk)
    val only = d.consTree?.takeIf { it != "*" }
    val tp = sk.textPoints()
    val nodes = buildList {
        for (e in sk.ents) if (!e.ref && !e.txt) add("e:${e.id}")
        for (p in sk.pts) if (!p.fix && p.id !in tp && sk.cons.any { p.id in it.points }) add("p:${p.id}")
    }.filter { only == null || it == only }
    var open by remember(d.consTree) { mutableStateOf(if (only != null) setOf(only) else emptySet()) }
    val total = if (only == null) sk.cons.size else sk.consOn(only).size
    val white = Color(0xFFEEF0F3); val yellow = Color(0xFFFFD64F); val cyan = Color(0x334DD8FF)
    Column(Modifier.fillMaxWidth().height(260.dp).padding(horizontal = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text((if (only == null) "拘束と寸法" else "選んだものの拘束") + "（$total）", fontSize = 14.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.semantics { contentDescription = "拘束ツリー $total 件" })
            Text("● 確定", fontSize = 11.sp, color = white)
            Text("○ 未確定", fontSize = 11.sp, color = yellow)
            Spacer(Modifier.weight(1f))
            if (only == null) SmallButton(if (open.size < nodes.size) "全部開く" else "たたむ", "ツリーをすべて開く/たたむ") {
                open = if (open.size < nodes.size) nodes.toSet() else emptySet()
            }
            if (only != null) SmallButton("すべて", "すべての拘束を表示") { vm.openConsTree(null) }
            SmallButton("✕", "拘束の一覧を閉じる") { vm.closeConsTree() }
        }
        if (nodes.isEmpty()) Text("線や円を描くとここに並びます", fontSize = 12.sp, color = HINT)
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            items(nodes, key = { it }) { tag ->
                val id = tag.substringAfter(':').toInt()
                val held = if (tag.startsWith("e:")) id in fr.ents else id in fr.points
                val list = sk.consOn(tag)
                val name = if (tag.startsWith("e:")) sk.curveName(id) else sk.pointName(id)
                val expanded = tag in open
                Row(
                    Modifier.fillMaxWidth().background(if (d.litTag == tag) cyan else Color.Transparent, RoundedCornerShape(6.dp))
                        .clickable {
                            open = if (expanded) open - tag else open + tag
                            vm.lightTag(tag)
                        }
                        .semantics(mergeDescendants = true) { contentDescription = "ツリー $name ${if (held) "確定" else "未確定"} 拘束 ${list.size}" }
                        .padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(if (list.isEmpty()) " " else if (expanded) "▾" else "▸", fontSize = 13.sp, color = HINT, modifier = Modifier.width(12.dp))
                    Text(if (held) "●" else "○", fontSize = 13.sp, color = if (held) white else yellow)
                    Text(name, fontSize = 13.sp, color = if (held) white else yellow, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (held) "確定" else "未確定", fontSize = 11.sp, color = HINT)
                    Text("${list.size}", fontSize = 12.sp, color = HINT, modifier = Modifier.width(20.dp))
                }
                if (expanded) for (c in list) {
                    val text = sk.describe(c)
                    Row(
                        Modifier.fillMaxWidth().padding(start = 26.dp)
                            .background(if (d.litCon == c.id) cyan else Color.Transparent, RoundedCornerShape(6.dp))
                            .clickable { vm.lightCon(c.id) },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(if (c.isDimension) "寸" else "拘", fontSize = 11.sp, color = if (c.isDimension) Color(0xFFB8BCC4) else Color(0xFF7CE0A0))
                        Text(text, fontSize = 12.sp, modifier = Modifier.weight(1f).semantics { contentDescription = "拘束 $text" }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        SmallButton("削除", "$text を削除", danger = true) { vm.deleteConstraint(c.id) }
                    }
                }
            }
        }
    }
}

private val SK_KIND_NAMES = mapOf(SkCon.LENGTH to "線の長さ", SkCon.DIAMETER to "直径", SkCon.RADIUS to "半径", SkCon.DX to "水平距離",
    SkCon.DY to "垂直距離", SkCon.DIST to "距離", SkCon.FIXX to "X 位置", SkCon.FIXY to "Y 位置", SkCon.ANGLE to "角度",
    SkCon.PLDIST to "点と線の距離")

/** A sketch tool: a short name (so all tools fit in one row), the full one for screen readers. */
@Composable
private fun RowScope.SkChip(t: SkTool, selected: Boolean, onClick: () -> Unit) =
    SketchTile(t.short, t.icon, "スケッチツール ${t.label}", selected, Modifier.weight(1f), onClick)

@Composable
private fun ChipRow(title: String, content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, fontSize = 12.sp, color = HINT)
        content()
    }
}

/** Number dialog for a dimension tapped in the 3D view (a value of the feature, or of the sketch). */
@Composable
private fun DimDialog(vm: EditorViewModel, st: EditorState, project: Project, e: DimEdit) {
    if (e is DimEdit.Value) {
        val f = project.features.getOrNull(st.selected) ?: return
        val name = f.positionAxes()[e.key]?.let { "${AXES[it]} 位置" } ?: f.label(e.key)
        NumberDialog(name, f.shown(e.key), onDismiss = vm::closeDimEdit, onOk = { vm.applyDim(it) })
        return
    }
    val d = st.sketch ?: return
    val sk = d.sk
    val kindName = mapOf(SkCon.LENGTH to "線の長さ", SkCon.DIAMETER to "直径", SkCon.RADIUS to "半径", SkCon.DX to "水平距離",
        SkCon.DY to "垂直距離", SkCon.DIST to "距離", SkCon.FIXX to "X 位置", SkCon.FIXY to "Y 位置", SkCon.ANGLE to "角度",
        SkCon.PLDIST to "点と線の距離")
    when (e) {
        is DimEdit.SkSize -> {
            val en = sk.ent(e.e) ?: return vm.closeDimEdit()
            val kind = sk.sizeKind(en)
            SketchNumberDialog(kindName[kind]!!, { sk.sizeOf(en) }, emptyList(),
                removable = sk.cons.any { it.e == en.id && it.kind == kind }, vm)
        }
        is DimEdit.SkDim -> {
            val c = sk.con(e.id) ?: return vm.closeDimEdit()
            if (!c.isDimension) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = vm::closeDimEdit,
                    title = { Text("拘束「${dev.pocketcad.model.CON_NAME[c.kind] ?: ""}」") },
                    text = { Text(sk.describe(c) + "\nこの拘束を削除しますか") },
                    confirmButton = { androidx.compose.material3.TextButton(onClick = vm::removeDim) { Text("拘束を削除") } },
                    dismissButton = { androidx.compose.material3.TextButton(onClick = vm::closeDimEdit) { Text("キャンセル") } },
                )
            } else {
                SketchNumberDialog(kindName[c.kind] ?: "寸法", { kotlin.math.abs(sk.measure(c)) }, emptyList(), removable = true, vm,
                    unit = if (c.kind == SkCon.ANGLE) "°" else "mm")
            }
        }
        is DimEdit.SkCons -> {
            // 1.53 the constraints (of what is chosen, or all), each with 削除
            val list = sk.geometricCons(e.tag)
            val what = when { e.tag == null -> "すべての拘束"; e.tag.startsWith("p:") -> "選んだ点の拘束"; else -> "選んだ線の拘束" }
            androidx.compose.material3.AlertDialog(
                onDismissRequest = vm::closeDimEdit,
                title = { Text("$what（${list.size}）") },
                text = {
                    if (list.isEmpty()) Text("拘束はありません")
                    else Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                        list.forEachIndexed { i, c ->
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                                Text(sk.describe(c), fontSize = 13.sp, modifier = Modifier.weight(1f).semantics { contentDescription = "拘束 ${i + 1} ${sk.describe(c)}" })
                                androidx.compose.material3.TextButton(onClick = { vm.deleteConstraint(c.id) },
                                    modifier = Modifier.semantics { contentDescription = "拘束 ${i + 1} を削除" }) { Text("削除", color = Color(0xFFFF8A80)) }
                            }
                        }
                    }
                },
                confirmButton = { androidx.compose.material3.TextButton(onClick = vm::closeDimEdit) { Text("閉じる") } },
                dismissButton = {
                    if (list.size > 1) androidx.compose.material3.TextButton(onClick = { vm.deleteConstraints(list.map { it.id }) },
                        modifier = Modifier.semantics { contentDescription = "拘束をすべて削除" }) { Text("すべて削除", color = Color(0xFFFF8A80)) }
                },
            )
        }
        is DimEdit.SkAngle -> {
            val a = sk.ent(e.e) ?: return vm.closeDimEdit(); val b = sk.ent(e.e2) ?: return vm.closeDimEdit()
            SketchNumberDialog("角度", { kotlin.math.abs(Math.toDegrees(sk.lineAngle(a, b))) }, emptyList(), false, vm, unit = "°")
        }
        is DimEdit.SkPointLine -> {
            val l = sk.ent(e.e) ?: return vm.closeDimEdit()
            SketchNumberDialog("点と線の距離", { kotlin.math.abs(sk.pointLine(sk.xy(e.p), l)) }, emptyList(), false, vm)
        }
        is DimEdit.SkLineLine -> {
            val a = sk.ent(e.e) ?: return vm.closeDimEdit(); val b = sk.ent(e.e2) ?: return vm.closeDimEdit()
            SketchNumberDialog("線と線の間隔", { kotlin.math.abs(sk.pointLine(sk.xy(b.a), a)) }, emptyList(), false, vm)
        }
        is DimEdit.SkPair -> {
            val a = sk.xy(e.p); val b = sk.xy(e.q)
            SketchNumberDialog("点と点の寸法", { i ->
                when (i) { 0 -> kotlin.math.abs(b[0] - a[0]); 1 -> kotlin.math.abs(b[1] - a[1]); else -> Math.hypot(b[0] - a[0], b[1] - a[1]) }
            }, listOf("水平", "垂直", "直線"), removable = false, vm)
        }
        is DimEdit.SkPos -> SketchNumberDialog(if (e.axis == 0) "点の X 位置" else "点の Y 位置", { sk.xy(e.p)[e.axis] }, emptyList(), false, vm)
        is DimEdit.SkText -> SketchNumberDialog("文字の高さ", { sk.groupBox(e.g)?.let { it[3] - it[1] } ?: 0.0 }, emptyList(), false, vm)
        else -> {}
    }
}

@Composable
private fun SketchNumberDialog(title: String, value: (Int) -> Double, choices: List<String>, removable: Boolean, vm: EditorViewModel,
                               unit: String = "mm") {
    var choice by remember { mutableIntStateOf(0) }
    var text by remember(choice) { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(fmt(value(choice), 3),
        androidx.compose.ui.text.TextRange(0, fmt(value(choice), 3).length))) }
    val parsed = text.text.replace(',', '.').trim().toDoubleOrNull()
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = vm::closeDimEdit,
        title = { Text(title) },
        text = {
            Column {
                if (choices.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        choices.forEachIndexed { i, c ->
                            FilterChip(selected = choice == i, onClick = { choice = i }, label = { Text(c) },
                                modifier = Modifier.semantics { contentDescription = "寸法の向き $c" })
                        }
                    }
                }
                androidx.compose.material3.OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true, isError = parsed == null,
                    suffix = { Text(unit) },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
                    modifier = Modifier.focusRequester(focus).semantics { contentDescription = "$title の入力" },
                )
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { parsed?.let { vm.applyDim(it, choice) } }, enabled = parsed != null) { Text("OK") } },
        dismissButton = {
            Row {
                if (removable) androidx.compose.material3.TextButton(onClick = vm::removeDim) { Text("寸法を削除") }
                androidx.compose.material3.TextButton(onClick = vm::closeDimEdit) { Text("キャンセル") }
            }
        },
    )
}

@Composable
private fun ToolTopBar(vm: EditorViewModel, st: EditorState, project: Project, s: ToolSession) {
    Row(
        Modifier.fillMaxWidth().height(60.dp).padding(start = 16.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ToolGlyph(s.tool.id, 24.dp)
        val f = project.features.getOrNull(s.index)
        val name = f?.let { CadTools.nameOf(it) } ?: s.tool.label
        val title = if (s.isNew) name else "#${s.index + 1} $name を編集"
        Column(Modifier.weight(1f).padding(start = 6.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // the face it is put on: fixed when the feature was made
            if (f != null && f.onFace) {
                Text("配置面: " + (if (f.type == "hole") "部品の上面" else project.faceLabel(s.index) { CadTools.forFeature(it).label }) + " (固定)",
                    fontSize = 11.sp, color = HINT, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        TopIconButton("↶", "元に戻す", vm::undo, enabled = st.canUndo)
        TopIconButton("↷", "やり直す", vm::redo, enabled = st.canRedo)
    }
}

// ---------------------------------------------------------------- 3D view
@Composable
private fun ViewArea(
    vm: EditorViewModel, st: EditorState, project: Project, modifier: Modifier,
    meshUpdate: (CadView) -> Unit, onCreated: (CadView) -> Unit, onPreset: (ViewPreset) -> Unit,
    cadView: CadView?,
) {
    // camera angles, for the view cube
    // (kept apart so a turn of the view redraws only the cube, not the whole screen)
    val angles = remember { CamAngles() }
    val sel = project.features.getOrNull(st.selected)
    val modes = sel?.let { vm.modesOf(it) }.orEmpty()
    val density = LocalDensity.current
    val stepPx = with(density) { PICK_STEP.toPx() }
    // mode switching by an up/down swipe: the list shows while the finger is down
    var picking by remember { mutableStateOf(false) }
    var pickAnchor by remember { mutableIntStateOf(0) }
    val latestModes by rememberUpdatedState(modes)
    val latestActive by rememberUpdatedState(st.activeParam)
    val latestRefs by rememberUpdatedState(vm.refPoints(st).map { it.first })
    val latestProject by rememberUpdatedState(project)
    val latestSelected by rememberUpdatedState(st.selected)

    fun pickStart() {
        pickAnchor = latestModes.indexOfFirst { it.key == latestActive }.coerceAtLeast(0)
        picking = true
    }
    fun pickTo(dy: Float) {
        val m = latestModes
        if (m.isEmpty()) return
        val i = (pickAnchor + Math.round(dy / stepPx)).coerceIn(0, m.lastIndex)
        if (m[i].key != latestActive) vm.setActiveParam(m[i].key)
    }

    Box(modifier) {
        AndroidView(
            factory = { ctx ->
                CadStage(ctx).also { stage ->
                    val v = stage.cad
                    onCreated(v)
                    v.onAngles = { y, p, r -> angles.yaw = y; angles.pitch = p; angles.roll = r }
                    v.toolListener = object : CadView.ToolListener {
                        override fun onTapPoint(index: Int) {
                            val j = latestRefs.getOrNull(index) ?: return
                            vm.setReference(latestSelected, latestProject.features[j].id)
                        }
                        override fun onTapFace(index: Int, hit: DoubleArray?) = vm.pickFace(index, hit)
                        override fun onMoveStart() = vm.beginMove()
                        override fun onMove(axA: Int, mmA: Double, axB: Int, mmB: Double) = vm.moveBy(axA, mmA, axB, mmB)
                        override fun onMoveEnd() = vm.endDrag()
                        override fun onTapSketch(hit: DoubleArray, tol: Double, label: String?) = vm.sketchTap(hit, tol, label)
                        override fun onTapLabel(tag: String) = vm.tapLabel(tag)
                        override fun onSketchDragStart(hit: DoubleArray, tol: Double, label: String?) = vm.sketchDragStart(hit, tol, label)
                        override fun onSketchDrag(hit: DoubleArray) = vm.sketchDragTo(hit)
                        override fun onSketchDragEnd() = vm.sketchDragEnd()
                        override fun onTapProfile(index: Int) = vm.tapProfile(index)
                        override fun onTapEdge(index: Int) = vm.tapEdge(index)
                        override fun onTapShellFace(index: Int) = vm.tapShellFace(index)
                        override fun onMeasurePick(type: Int, p: DoubleArray) = vm.measurePick(type, p)
                        override fun onTapPart(index: Int) = vm.tapPart(index)
                    }
                }
            },
            update = { meshUpdate(it.cad) },
            modifier = Modifier.fillMaxSize(),
        )
        // size of the part, top left
        // (in the tool screen below the value at the top)
        Column(Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = if (st.session != null) 70.dp else 8.dp)) {
            st.info?.let { inf ->
                val b = inf.bbox
                // 1.41: the volume is not shown (only read out, for checks); a bad shape still says so
                Column(Modifier.background(PANEL, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp)
                    .semantics { contentDescription = "体積 ${fmt(inf.volume / 1000.0, 3)} cm³" }) {
                    Text("W ${fmt(b[3] - b[0])} × D ${fmt(b[4] - b[1])} × H ${fmt(b[5] - b[2])} mm", fontSize = 12.sp)
                    if (!inf.valid) Text("⚠ 形状チェック NG", fontSize = 11.sp, color = HINT)
                }
            }
            if (st.busy) CircularProgressIndicator(Modifier.padding(6.dp).size(18.dp), strokeWidth = 2.dp)
        }
        st.error?.let { err ->
            val where = if (st.errorFeature >= 0) "#${st.errorFeature + 1} " else ""
            Text("⚠ $where$err", color = Color.White, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 58.dp, start = 12.dp, end = 12.dp)
                    .background(MaterialTheme.colorScheme.error.copy(alpha = 0.9f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp))
        }
        val session = st.session
        if (session != null && sel != null) {
            if (modes.isNotEmpty()) ValuePill(st, project, sel, modes, Modifier.align(Alignment.TopCenter).padding(top = 8.dp))
            ModeStrip(vm, modes, st.activeParam, stepPx, onPickStart = ::pickStart, onPick = ::pickTo,
                onPickEnd = { picking = false }, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp, top = 120.dp))  // 1.41: below the view cube
            if (picking) ModePicker(sel, modes, st.activeParam, Modifier.align(Alignment.Center))
            // only while the position is being changed
            if (st.activeParam == POS && sel.movableAxes().isNotEmpty()) {
                MoveToggle(st.moveMode, onChange = vm::setMoveMode, modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp))
            }
        }
        // 1.41: the view cube top right (out of the way of the part): faces, 90° arrows
        // (in the tool screen below the value at the top); 1.42: home in its bottom left corner, fit in its bottom right
        val viewBtn: @Composable (String, String, ViewPreset, Modifier) -> Unit = { label, desc, p, m ->
            Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary,
                modifier = m.clip(RoundedCornerShape(8.dp)).clickable { onPreset(p) }
                    .semantics { contentDescription = desc }
                    .padding(horizontal = 5.dp, vertical = 4.dp))
        }
        val cubeAt = Modifier.align(Alignment.TopEnd).padding(end = 6.dp, top = if (st.session != null) 64.dp else 6.dp)
        if (st.sketch == null) {
            Box(cubeAt) {
                LiveViewCube(angles,
                    onView = { y, p -> cadView?.animateTo(y, p) },
                    onStep = { cadView?.stepView(it) },
                    onTurn = { cadView?.turnView(it) })
                viewBtn("⌂", "ホームビュー", ViewPreset.ISO, Modifier.align(Alignment.BottomStart).padding(1.dp))
                viewBtn("全体", "全体表示", ViewPreset.FIT, Modifier.align(Alignment.BottomEnd).padding(1.dp))
            }
        } else {
            // sketching: the view stays on the sketch plane, only 全体
            viewBtn("全体", "全体表示", ViewPreset.FIT, cubeAt.background(PANEL, RoundedCornerShape(10.dp)))
        }
    }
}

/** 回転 | 移動: what one finger on the model does in the tool screen. */
@Composable
private fun MoveToggle(move: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier) {
    val sc = MaterialTheme.colorScheme
    Row(modifier.background(PANEL_STRONG, RoundedCornerShape(22.dp)).padding(3.dp)) {
        for ((on, label) in listOf(false to "⟲ 回転", true to "✥ 移動")) {
            val sel = move == on
            Text(
                label, fontSize = 14.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                color = if (sel) sc.onPrimary else Color.White,
                modifier = Modifier.clip(RoundedCornerShape(19.dp))
                    .background(if (sel) sc.primary else Color.Transparent)
                    .clickable { onChange(on) }
                    .semantics { contentDescription = if (on) "移動モード" else "回転モード"; selected = sel }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            )
        }
    }
}

/** Text of a mode's current value ("40.2 mm", "X 10  Y 0  Z 5"). */
private fun valueText(f: Feature, key: String?): String {
    if (key == null) return ""
    if (key == POS) return posParts(f).joinToString("  ") { (_, name, v) -> "$name ${fmt(v, 2)}" }
    val p = f.def.param(key) ?: return ""
    val unit = when (p.kind) { ParamKind.LENGTH -> " mm"; ParamKind.ANGLE -> "°"; ParamKind.COUNT -> "" }
    return fmt(f.shown(key), if (p.kind == ParamKind.COUNT) 0 else 2) + unit
}

/** Position values of a feature as (key, axis name, value), in X/Y/Z order. */
private fun posParts(f: Feature): List<Triple<String, String, Double>> =
    f.movableAxes().entries.sortedBy { it.value }.map { (k, ax) -> Triple(k, AXES[ax], f.n(k)) }

/** "幅 (X)  40.2 mm" at the top of the view: what a sideways drag changes right now. */
@Composable
private fun ValuePill(st: EditorState, project: Project, f: Feature, modes: List<Mode>, modifier: Modifier) {
    val key = st.activeParam
    val label = modes.firstOrNull { it.key == key }?.label ?: ""
    val ref = if (key == POS) project.indexOfId(f.refId).takeIf { it >= 0 && !project.refBroken(st.selected) } else null
    val desc = if (key == POS) "位置 " + posParts(f).joinToString(" ") { (_, n, v) -> "$n ${fmt(v, 3)}" }
    else "値 $label ${fmt(f.shown(key ?: ""), 3)}"
    Column(
        modifier.background(PANEL_STRONG, RoundedCornerShape(50)).semantics(mergeDescendants = true) { contentDescription = desc }
            .padding(horizontal = 18.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Color.White, fontSize = 14.sp)
            Spacer(Modifier.width(10.dp))
            Text(valueText(f, key), color = MaterialTheme.colorScheme.primary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        if (key == POS) {
            Text(if (ref != null) "${project.refLabel(ref) { CadTools.forFeature(it).label }} から" else "原点から", fontSize = 11.sp, color = HINT)
        }
    }
}

/**
 * The modes along the right edge of the view. Swiping up/down on it switches the mode (also while the
 * position is being moved, when a swipe on the model moves the part); tapping a name picks it.
 */
@Composable
private fun ModeStrip(
    vm: EditorViewModel, modes: List<Mode>, active: String?, stepPx: Float,
    onPickStart: () -> Unit, onPick: (Float) -> Unit, onPickEnd: () -> Unit, modifier: Modifier,
) {
    val latestStart by rememberUpdatedState(onPickStart)
    val latestPick by rememberUpdatedState(onPick)
    val latestEnd by rememberUpdatedState(onPickEnd)
    Column(
        modifier.width(84.dp).background(PANEL, RoundedCornerShape(12.dp))
            .semantics { contentDescription = "モード切替 (上下にスワイプ)" }
            .pointerInput(Unit) {
                var dy = 0f
                detectVerticalDragGestures(
                    onDragStart = { dy = 0f; latestStart() },
                    onDragEnd = { latestEnd() },
                    onDragCancel = { latestEnd() },
                    onVerticalDrag = { ch, d -> dy += d; ch.consume(); latestPick(dy) },
                )
            }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("▲", fontSize = 10.sp, color = HINT)
        for (m in modes) {
            val on = m.key == active
            Text(
                m.label.replace(" (0=貫通)", "").replace(" (0=なし)", "").replace(" 方向の", " "),
                fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                color = if (on) MaterialTheme.colorScheme.onPrimary else Color.White.copy(alpha = 0.8f),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 1.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .clickable { vm.setActiveParam(m.key) }
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
        Text("▼", fontSize = 10.sp, color = HINT)
    }
}

/** List shown in the middle while swiping up/down; the highlighted row is the mode under the finger. */
@Composable
private fun ModePicker(f: Feature, modes: List<Mode>, active: String?, modifier: Modifier) {
    Column(modifier.width(240.dp).background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(12.dp)).padding(vertical = 6.dp)) {
        for (m in modes) {
            val on = m.key == active
            Row(
                Modifier.fillMaxWidth().height(36.dp)
                    .background(if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.9f) else Color.Transparent)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val fg = if (on) MaterialTheme.colorScheme.onPrimary else Color.White
                Text(m.label, color = fg, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1)
                Text(valueText(f, m.key), color = fg, fontSize = 13.sp, maxLines = 1)
            }
        }
    }
}

// ---------------------------------------------------------------- bottom: tool bar, tree
@Composable
private fun ToolBar(vm: EditorViewModel) {
    // 読み込み: a STEP / STL file picked from the phone
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.importFile(uri) }
    // seven tiles across the screen (the others are scrolled to)
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        val tileW = (maxWidth - 4.dp) / 7
        LazyRow(
            Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            items(CadTools.toolbar) { t ->
                ToolTile(t.label, t.id, width = tileW, onClick = {
                    if (t.id == "import") { if (vm.canStartTool()) picker.launch(arrayOf("*/*")) } else vm.startTool(t)
                })
            }
        }
    }
}

/** 計測: what to tap, the values measured, クリア and 閉じる. */
@Composable
private fun MeasurePanel(vm: EditorViewModel, ms: MeasureState) {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ToolGlyph("measure", 22.dp)
            Text("計測", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 6.dp).weight(1f))
            SmallButton("クリア", "計測をクリア", enabled = ms.picks.isNotEmpty()) { vm.clearMeasure() }
            Spacer(Modifier.width(8.dp))
            SmallButton("閉じる", "計測を閉じる") { vm.closeMeasure() }
        }
        if (ms.picks.isEmpty()) {
            Text(if (ms.edges.isEmpty()) "形状を読み込み中…" else "頂点・辺・面をタップ (2 つで距離・角度)", fontSize = 12.sp, color = HINT)
        }
        for (l in ms.lines) Text(l, fontSize = 13.sp, modifier = Modifier.semantics { contentDescription = "計測 $l" })
    }
}

/** The feature tree (hidden until ツリー is pressed): tap a row to change that feature. */
@Composable
private fun TreePanel(vm: EditorViewModel, st: EditorState, project: Project) {
    if (project.features.isEmpty()) {
        Text("「スケッチ」で断面を描き、「押し出し」で立体にします", color = HINT, modifier = Modifier.padding(16.dp))
        return
    }
    // 1.54 the feature tapped on the part: its row is scrolled to and highlighted
    val list = rememberLazyListState()
    LaunchedEffect(st.treeHl) { if (st.treeHl in project.features.indices) list.animateScrollToItem(st.treeHl) }
    LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), state = list, contentPadding = PaddingValues(vertical = 4.dp)) {
        itemsIndexed(project.features, key = { _, f -> f.id }) { i, f ->
            val err = i == st.errorFeature
            val tool = CadTools.forFeature(f)
            val hl = i == st.treeHl
            Row(
                Modifier.fillMaxWidth()
                    .let { if (hl) it.background(Color(0x40FF9E38)).border(2.dp, Color(0xFFFF9E38)) else it }
                    .semantics { if (hl) stateDescription = "ハイライト中" }
                    .clickable { vm.editFeature(i) }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(TileBottom), contentAlignment = Alignment.Center) {
                    ToolGlyph(tool.id, 22.dp)
                }
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = "#${i + 1} ${CadTools.nameOf(f)} を編集" }) {
                    Text("#${i + 1} ${CadTools.nameOf(f)}" + if (!f.enabled) " (非表示)" else "", fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = when { err -> MaterialTheme.colorScheme.error; !f.enabled -> Color.Gray; else -> Color.Unspecified })
                    Text(f.summary(), fontSize = 11.sp, color = HINT, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                SmallButton(if (f.enabled) "表示" else "隠す", "#${i + 1} の表示切替") { vm.toggleEnabled(i) }
                SmallButton("▲", "#${i + 1} を上へ", enabled = i > 0) { vm.moveFeature(i, -1) }
                SmallButton("▼", "#${i + 1} を下へ", enabled = i < project.features.lastIndex) { vm.moveFeature(i, 1) }
                SmallButton("複製", "#${i + 1} を複製") { vm.duplicateFeature(i) }
                SmallButton("削除", "#${i + 1} を削除", danger = true) { vm.removeFeature(i) }
            }
        }
    }
}

@Composable
private fun SmallButton(text: String, description: String, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
    Text(
        text, fontSize = 12.sp,
        color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(horizontal = 8.dp, vertical = 8.dp)
            .let { if (enabled) it else it.then(Modifier) },
        maxLines = 1,
    )
}

// ---------------------------------------------------------------- bottom: tool screen
@Composable
private fun ToolPanel(vm: EditorViewModel, st: EditorState, project: Project, s: ToolSession) {
    val idx = st.selected
    val f = project.features.getOrNull(idx) ?: return
    val modes = vm.modesOf(f)
    val key = st.activeParam
    var menu by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(top = 2.dp)) {
        if (f.isLinked) {
            // the profiles it extrudes: picked in the 3D view
            val j = project.indexOfId(f.str[SKREF_KEY] ?: "")
            val sk = if (j in 0 until idx) project.profileSketch(j) else null
            val all = sk?.regions().orEmpty()
            val n = if (sk != null) chosenRegions(sk, f.profilePoints(), all).size else 0
            val fromSketch = project.features.getOrNull(j)?.type == "sk"
            val src = if (fromSketch) "#${j + 1} スケッチ" else project.features.getOrNull(j)?.let { "#${j + 1} ${CadTools.nameOf(it)} の上面" } ?: ""
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("断面", fontSize = 12.sp, color = HINT)
                Text(if (sk != null) "$src・$n / ${all.size} 個" else "断面がありません", fontSize = 14.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).semantics { contentDescription = "断面 $n/${all.size}" })
                if (sk != null && fromSketch) SmallButton("スケッチを編集", "スケッチを編集") { vm.editSketch(idx) }
            }
        } else if (f.type == "sketch") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                SmallButton("断面スケッチを編集", "スケッチを編集") { vm.editSketch(idx) }
            }
        }
        // choices of the feature (operation, hole direction, edges ...); a hole on a face keeps its direction
        if (f.str.containsKey(dev.pocketcad.model.EDGES_KEY)) {
            // 丸め / 面取り: the edges are picked in the 3D view
            val n = vm.edgeCount(st)
            Row(
                Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("辺", fontSize = 12.sp, color = HINT)
                Text("$n 本", fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.semantics { contentDescription = "辺 $n 本" })
                Text(if (st.edgeCands.isEmpty()) "辺を読み込み中…" else "3D の辺を直接タップで選択・もう一度で解除", fontSize = 11.sp, color = HINT)
            }
        }
        if (f.type == "pattern") PatternRows(vm, project, idx, f)
        // 配置面: the plane the shape stands on (XY / YZ / ZX, or a face of the part before it)
        if (vm.placeable(f)) {
            // the face it is on is scrolled into sight
            val listState = androidx.compose.foundation.lazy.rememberLazyListState()
            val sel = st.placeCands.indexOfFirst { vm.isPlacedOn(f, it) }
            LaunchedEffect(st.placeCands, sel) { if (sel >= 0) listState.scrollToItem(sel) }
            LazyRow(
                Modifier.fillMaxWidth().height(40.dp),
                state = listState,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item { Text("配置面", fontSize = 12.sp, color = HINT) }
                if (st.placeCands.isEmpty()) item { Text(project.faceLabel(idx) { CadTools.nameOf(it) }, fontSize = 13.sp) }
                items(st.placeCands) { c ->
                    FilterChip(selected = vm.isPlacedOn(f, c), onClick = { vm.setPlacement(idx, c) }, label = { Text(c.label) },
                        modifier = Modifier.semantics { contentDescription = "配置面 ${c.label}" })
                }
            }
        }
        // choices of the feature (operation, hole direction, edges of older parts ...); a hole on a face keeps its direction
        for (c in f.def.choices.filter { f.choiceShown(it.key) && !(f.onFace && it.key == "axis") && !(it.key == "sel" && f.str.containsKey(dev.pocketcad.model.EDGES_KEY)) &&
                !(it.key == "side" && kotlin.math.abs(f.n("ang") - 45) < 1e-9) }) {
            Row(
                Modifier.fillMaxWidth().height(40.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(c.label, fontSize = 12.sp, color = HINT)
                // 全貫通 only cuts
                c.options.filter { (value, _) -> !(c.key == "end" && value == "all" && f.s("op") != "sub") }.forEach { (value, label) ->
                    FilterChip(selected = f.s(c.key) == value, onClick = { vm.setChoice(idx, c.key, value) }, label = { Text(label) },
                        modifier = Modifier.semantics { contentDescription = "${c.label} $label" })
                }
                // 反転: the other way from the face, keeping the operation
                if (c.key == "op" && f.onFace && f.hasPlacement && f.def.param("h") != null && !f.symmetric) {
                    FilterChip(selected = false, onClick = { vm.flipDirection(idx) }, label = { Text("⇅ 反転") },
                        modifier = Modifier.semantics { contentDescription = "方向を反転" })
                }
                // the direction is the sign of the distance (− goes down from the face); 対称 goes both ways
                if (c.key == "op" && f.onFace && f.hasPlacement && f.def.param("h") != null) {
                    FilterChip(selected = f.symmetric,
                        onClick = { vm.setChoice(idx, DIR_KEY, if (f.symmetric) (if (f.s("op") == "sub" && f.faceId != dev.pocketcad.model.GROUND) "down" else "up") else "sym") },
                        label = { Text("⇕ 対称") }, modifier = Modifier.semantics { contentDescription = "⇕ 対称" })
                }
            }
        }
        if (f.type == "revolve" && f.isLinked) {
            // the axis: X or Y through the origin, or a line of the sketch (its ○ in the 3D view)
            val axisKey = f.str[dev.pocketcad.model.RAX_KEY] ?: "x"
            Row(
                Modifier.fillMaxWidth().height(40.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("軸", fontSize = 12.sp, color = HINT)
                for ((k, label) in listOf("x" to "X 軸", "y" to "Y 軸")) {
                    FilterChip(selected = axisKey == k, onClick = { vm.setAxis(k) }, label = { Text(label) },
                        modifier = Modifier.semantics { contentDescription = "回転軸 $label" })
                }
                FilterChip(selected = axisKey.startsWith("e:"), onClick = {}, label = { Text("スケッチの線") })
                FilterChip(selected = f.str[dev.pocketcad.model.FLIP_KEY] == "1", onClick = { vm.flipDirection(idx) }, label = { Text("⇅ 反転") },
                    modifier = Modifier.semantics { contentDescription = "回転方向を反転" })
                Text("3D の ○ をタップ", fontSize = 11.sp, color = HINT)
            }
        }
        if (f.type == "sweep") {
            // 1.60 the sketches it starts (入口) and ends (出口) at
            val cands = vm.sweepCandidates(project, idx)
            for ((exit, title) in listOf(false to "入口", true to "出口")) {
                val cur = f.str[if (exit) dev.pocketcad.model.SK2REF_KEY else SKREF_KEY] ?: ""
                ChipRow(title) {
                    for (j in cands) {
                        val g = project.features[j]
                        val name = "#${j + 1} スケッチ"
                        FilterChip(selected = g.id == cur, onClick = { vm.setSweepEnd(exit, g.id) }, label = { Text(name) },
                            modifier = Modifier.semantics { contentDescription = "スイープの$title $name" })
                    }
                }
            }
        }
        if (key == POS) {
            // what the position is measured from: the origin, the centre of a circle, or another feature
            val cur = if (project.refBroken(idx)) -1 else project.indexOfId(f.refId)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("基準", fontSize = 12.sp, color = HINT)
                FilterChip(selected = cur < 0, onClick = { vm.setReference(idx, "") }, label = { Text("原点") })
                for (j in project.refCandidates(idx)) {
                    FilterChip(selected = j == cur, onClick = { vm.setReference(idx, project.features[j].id) },
                        label = { Text(project.refLabel(j) { CadTools.forFeature(it).label }) })
                }
            }
            // which axis the dial moves
            val axisKey = vm.posAxisOf(st)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            ) {
                Text("動かす向き", fontSize = 12.sp, color = HINT)
                for ((k, name, v) in posParts(f)) {
                    FilterChip(selected = k == axisKey, onClick = { vm.setPosAxis(k) },
                        label = { Text("$name ${fmt(v, 2)}") },
                        modifier = Modifier.semantics { contentDescription = "$name 方向に動かす" })
                }
            }
            if (axisKey != null) {
                val name = AXES[f.positionAxes()[axisKey] ?: 0]
                ValueRow(vm, idx, f, axisKey, "$name 位置", ParamKind.LENGTH) { typing = axisKey }
            }
        } else if (key != null && f.def.param(key) != null) {
            val p = f.def.param(key)!!
            ValueRow(vm, idx, f, key, f.label(key), p.kind) { typing = key }
        }
        if (f.type == "hole" && !f.onFace) {
            Text(FeatureTypes.holeAxisHint(f.s("axis")), fontSize = 11.sp, color = HINT,
                modifier = Modifier.padding(horizontal = 12.dp))
        }
        if (st.moveMode) {
            Text("モデルを 1 本指でドラッグして X・Y を同時に移動・◎ をタップで基準に", fontSize = 11.sp, color = HINT,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 12.dp))
        }
        // ✕   [mode ▾]   ✓
        Row(
            Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundAction(check = false, onClick = vm::cancelTool)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Box {
                    // スイープ has no value of its own: just its name
                    if (modes.isEmpty()) Text(CadTools.nameOf(f), fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    else ActionPill(modes.firstOrNull { it.key == key }?.label ?: "", if (key == POS) "" else valueText(f, key)) { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        for (m in modes) {
                            DropdownMenuItem(
                                text = { Text("${m.label}   ${valueText(f, m.key)}") },
                                onClick = { vm.setActiveParam(m.key); menu = false },
                            )
                        }
                    }
                }
            }
            RoundAction(check = true, onClick = vm::applyTool)
        }
    }
    typing?.let { k ->
        val label = f.label(k)
        val axisName = f.positionAxes()[k]?.let { "${AXES[it]} 位置" }
        NumberDialog(axisName ?: label, f.shown(k), onDismiss = { typing = null }, onOk = { vm.setValue(idx, k, it); typing = null })
    }
}

/** パターン: the features it copies, and (円形) the centre it turns about. */
@Composable
private fun PatternRows(vm: EditorViewModel, project: Project, idx: Int, f: Feature) {
    val src = f.patternSources()
    ChipRow("対象") {
        for (j in project.patternCandidates(idx)) {
            val g = project.features[j]
            val name = "#${j + 1} ${CadTools.nameOf(g)}"
            FilterChip(selected = g.id in src, onClick = { vm.togglePatternSource(g.id) }, label = { Text(name) },
                modifier = Modifier.semantics { contentDescription = "パターンの対象 $name" })
        }
    }
    if (f.isCircular) {
        val cref = f.str[dev.pocketcad.model.CREF_KEY] ?: ""
        ChipRow("中心") {
            FilterChip(selected = cref.isEmpty(), onClick = { vm.setPatternCentre("") }, label = { Text("軸と座標") },
                modifier = Modifier.semantics { contentDescription = "パターンの中心 軸と座標" })
            for (j in project.patternCentres(idx)) {
                val name = project.refLabel(j) { CadTools.forFeature(it).label }
                FilterChip(selected = project.features[j].id == cref, onClick = { vm.setPatternCentre(project.features[j].id) },
                    label = { Text(name) }, modifier = Modifier.semantics { contentDescription = "パターンの中心 $name" })
            }
        }
    }
}

/** − [value] + and the dial below them, for value [key] ([label] names it). */
@Composable
private fun ValueRow(vm: EditorViewModel, idx: Int, f: Feature, key: String, label: String, kind: ParamKind, onType: () -> Unit) {
    val stepText = when (kind) { ParamKind.LENGTH -> "0.1 mm"; ParamKind.ANGLE -> "1°"; ParamKind.COUNT -> "1" }
    val unit = when (kind) { ParamKind.LENGTH -> " mm"; ParamKind.ANGLE -> "°"; ParamKind.COUNT -> "" }
    // − [value] + and the dial in one row
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        RepeatButton("−", "$label を $stepText 減らす", { vm.nudge(idx, key, -1) }, Modifier.size(44.dp))
        ValueBox(fmt(f.shown(key), if (kind == ParamKind.COUNT) 0 else 2) + unit, "$label の値 ${fmt(f.shown(key), 3)}",
            Modifier.width(86.dp), height = 44.dp, onClick = onType)
        RepeatButton("+", "$label を $stepText 増やす", { vm.nudge(idx, key, 1) }, Modifier.size(44.dp))
        Dial(
            key = key, value = f.shown(key), kind = kind, description = "$label の目盛り",
            onStart = vm::beginDial, onSteps = vm::dialTo, onEnd = vm::endDrag,
            modifier = Modifier.weight(1f), height = 50.dp,
        )
    }
}

@Composable
private fun ValueBox(text: String, description: String, modifier: Modifier, height: androidx.compose.ui.unit.Dp = 52.dp, onClick: () -> Unit) {
    Box(
        modifier.height(height).clip(RoundedCornerShape(10.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
}

package dev.pocketcad.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.pocketcad.data.PartGeometry
import dev.pocketcad.data.Placed
import dev.pocketcad.data.Thumbs
import dev.pocketcad.gl.AsmView
import dev.pocketcad.model.Project
import dev.pocketcad.model.fmt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private val HINT = Color(0xFF9AA0A8)

/** The preview image of [id] (a part or an assembly), or a blank tile while there is none. */
@Composable
fun ThumbImage(file: File, stamp: Long, size: Dp, desc: String) {
    val bmp by produceState<android.graphics.Bitmap?>(null, file.path, stamp) {
        value = withContext(Dispatchers.IO) { if (file.exists()) runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull() else null }
    }
    Box(Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(Color(0xFF17181B)).semantics { contentDescription = desc },
        contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize())
        else Text("…", color = HINT, fontSize = 12.sp)
    }
}

/** A 3D view of [parts] filling a dialog: turn, zoom, move; 閉じる. */
@Composable
fun PreviewDialog(title: String, sub: String, parts: List<Placed>?, error: String?, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(sub, fontSize = 12.sp, color = HINT)
                    }
                    TextButton(onClick = onDismiss, modifier = Modifier.semantics { contentDescription = "プレビューを閉じる" }) { Text("閉じる") }
                }
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    when {
                        error != null -> Text(error, color = Color(0xFFFF8A80), modifier = Modifier.align(Alignment.Center).padding(24.dp))
                        parts == null -> Text("読み込み中…", color = HINT, modifier = Modifier.align(Alignment.Center))
                        else -> AndroidView(factory = { AsmView(it).apply { contentDescription = "プレビュー 3D" } },
                            modifier = Modifier.fillMaxSize(), update = { it.setParts(parts, -1) })
                    }
                    Text("1 本指で回転・2 本指で拡大と移動・ダブルタップで全体", fontSize = 11.sp, color = HINT,
                        modifier = Modifier.align(Alignment.BottomStart).padding(10.dp))
                }
            }
        }
    }
}

@Composable
fun AssemblyScreen(vm: AssemblyViewModel, onBack: () -> Unit, onEditPart: (String) -> Unit) {
    val st by vm.state.collectAsState()
    val a = st.asm ?: return
    val context = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var showTree by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Pair<String, String>?>(null) }  // (kind, axis) typed in
    BackHandler(enabled = st.selected >= 0) { vm.select(-1) }
    BackHandler(enabled = st.selected < 0) { onBack() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            // top bar
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "戻る" }) { Text("‹", fontSize = 24.sp) }
                Column(Modifier.weight(1f).clickable { renaming = true }) {
                    Text(a.name, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Text("アセンブリ", fontSize = 11.sp, color = HINT)
                }
                TextButton(onClick = vm::undo, enabled = st.canUndo, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                    modifier = Modifier.widthIn(min = 36.dp).semantics { contentDescription = "元に戻す" }) { Text("↶", fontSize = 20.sp) }
                TextButton(onClick = vm::redo, enabled = st.canRedo, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                    modifier = Modifier.widthIn(min = 36.dp).semantics { contentDescription = "やり直し" }) { Text("↷", fontSize = 20.sp) }
                TextButton(onClick = { showTree = !showTree }, modifier = Modifier.semantics { contentDescription = "ツリー " + if (showTree) "閉じる" else "開く" }) {
                    Text("ツリー", color = if (showTree) Color(0xFFFFC04D) else MaterialTheme.colorScheme.primary)
                }
                TextButton(onClick = { exporting = true }, modifier = Modifier.semantics { contentDescription = "出力" }) { Text("出力") }
            }
            // the 3D view
            Box(Modifier.fillMaxWidth().weight(1f)) {
                var view by remember { mutableStateOf<AsmView?>(null) }
                AndroidView(
                    factory = { AsmView(it).also { v -> view = v } },
                    modifier = Modifier.fillMaxSize(),
                    update = { v ->
                        // 拘束 mode: a tap picks a face; otherwise it picks a part
                        v.onPick = { k -> if (!st.cMode) vm.select(if (k >= 0) st.drawn.getOrElse(k) { -1 } else -1) }
                        v.onPickAt = { k, p, tol -> if (st.cMode) vm.pickFace(k, p, tol) }
                        // the chosen part follows the finger (seen from above: across the ground; from the side: up / down too)
                        v.dragPart = if (!st.cMode && st.selected >= 0) st.drawn.indexOf(st.selected) else -1
                        v.onPartDrag = { phase, d -> vm.dragPart(phase, d) }
                        v.setParts(st.placed, st.drawn.indexOf(st.selected))
                        v.setHighlights(st.highlights)
                    },
                )
                val b = st.bounds
                val info = if (b == null) "部品 ${a.items.size} 個" else
                    "部品 ${a.items.size} 個 ・ W ${fmt(b[3] - b[0])} × D ${fmt(b[4] - b[1])} × H ${fmt(b[5] - b[2])} mm"
                Text(info, fontSize = 12.sp, color = HINT, modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                    .semantics { contentDescription = "アセンブリ情報 $info" })
                Box(Modifier.align(Alignment.TopEnd).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xCC26282D))
                    .clickable { view?.fit() }.semantics { contentDescription = "全体表示" }.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text("全体", fontSize = 13.sp, color = Color(0xFF9DF5B4))
                }
                if (st.loading) Text("部品を読み込み中…", fontSize = 12.sp, color = HINT, modifier = Modifier.align(Alignment.Center))
                if (showTree && a.items.isNotEmpty()) ModelTree(vm, st, Modifier.align(Alignment.TopStart).padding(top = 34.dp, start = 6.dp))
                if (a.items.isEmpty()) Text("「＋ 部品を追加」で、保存してある部品を並べます", fontSize = 13.sp, color = HINT,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp))
            }
            // the panel
            val sel = a.items.getOrNull(st.selected)
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (st.cMode) {
                    ConstraintPanel(vm, st)
                } else if (sel == null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("部品をタップして選択", fontSize = 12.sp, color = HINT, modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = vm::startConstraint, enabled = a.items.size >= 2, modifier = Modifier.semantics { contentDescription = "拘束" }) { Text("拘束") }
                        Spacer(Modifier.width(6.dp))
                        OutlinedButton(onClick = { adding = true }, modifier = Modifier.semantics { contentDescription = "部品を追加" }) { Text("＋ 部品を追加") }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        a.items.forEachIndexed { i, it ->
                            val name = st.parts[it.partId]?.name ?: "(削除された部品)"
                            FilterChip(selected = false, onClick = { vm.select(i) }, label = { Text(name) },
                                leadingIcon = { Box(Modifier.size(10.dp).background(Color(dev.pocketcad.data.PART_COLOURS[i % dev.pocketcad.data.PART_COLOURS.size]), RoundedCornerShape(2.dp))) },
                                modifier = Modifier.semantics { contentDescription = "部品 ${i + 1} $name" })
                        }
                    }
                } else {
                    val i = st.selected
                    val name = st.parts[sel.partId]?.name ?: "(削除された部品)"
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(14.dp).background(Color(dev.pocketcad.data.PART_COLOURS[i % dev.pocketcad.data.PART_COLOURS.size]), RoundedCornerShape(3.dp)))
                        Text("  $name", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f).semantics { contentDescription = "選択中 $name" })
                        TextButton(onClick = { vm.select(-1) }, modifier = Modifier.semantics { contentDescription = "選択を解除" }) { Text("✕") }
                    }
                    // 位置: X / Y / Z each on a dial (as the part's dimensions; tap the value to type it); the part can be dragged too
                    for (ax in listOf("x", "y", "z")) {
                        val v = when (ax) { "x" -> sel.x; "y" -> sel.y; else -> sel.z }
                        val A = ax.uppercase()
                        DialRow(A, fmt(v) + " mm", "位置 $A ${fmt(v)}", { editing = "pos" to ax }) {
                            Dial(key = "asm_$ax", value = v, kind = dev.pocketcad.model.ParamKind.LENGTH, description = "位置 $A の目盛り",
                                onStart = { vm.beginDial(ax) }, onSteps = { n -> vm.dialTo(ax, n) }, onEnd = vm::endDial,
                                modifier = Modifier.weight(1f), height = 40.dp)
                        }
                    }
                    // 回転: the axis chosen, its dial (1°, 5°) and ±90°
                    var rax by remember { mutableStateOf("z") }
                    val rv = when (rax) { "x" -> sel.rx; "y" -> sel.ry; else -> sel.rz }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("回転", fontSize = 12.sp, color = HINT, modifier = Modifier.width(30.dp))
                        for (ax in listOf("x", "y", "z")) {
                            val r = when (ax) { "x" -> sel.rx; "y" -> sel.ry; else -> sel.rz }
                            FilterChip(selected = rax == ax, onClick = { rax = ax }, label = { Text("${ax.uppercase()} ${fmt(r)}°", fontSize = 12.sp) },
                                modifier = Modifier.semantics { contentDescription = "回転 ${ax.uppercase()} ${fmt(r)}" })
                        }
                        StepButton("↺", "${rax.uppercase()} 軸で −90° 回転") { vm.rotate(rax, -90.0) }
                        StepButton("↻", "${rax.uppercase()} 軸で +90° 回転") { vm.rotate(rax, 90.0) }
                    }
                    DialRow("${rax.uppercase()}°", fmt(rv) + "°", "回転値 ${rax.uppercase()} ${fmt(rv)}", { editing = "rot" to rax }) {
                        Dial(key = "asm_r$rax", value = rv, kind = dev.pocketcad.model.ParamKind.ANGLE, description = "回転 ${rax.uppercase()} の目盛り",
                            onStart = { vm.beginDial("r$rax") }, onSteps = { n -> vm.dialTo("r$rax", n) }, onEnd = vm::endDial,
                            modifier = Modifier.weight(1f), height = 40.dp)
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = vm::ground, modifier = Modifier.semantics { contentDescription = "床に置く" }) { Text("床に置く") }
                        OutlinedButton(onClick = vm::duplicate, modifier = Modifier.semantics { contentDescription = "複製" }) { Text("複製") }
                        OutlinedButton(onClick = { onEditPart(sel.partId) }, enabled = st.parts[sel.partId] != null,
                            modifier = Modifier.semantics { contentDescription = "部品を編集" }) { Text("部品を編集") }
                        OutlinedButton(onClick = vm::deleteSelected, modifier = Modifier.semantics { contentDescription = "アセンブリから外す" }) {
                            Text("外す", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }

    if (adding) {
        val thumbs = remember { Thumbs(context) }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("部品を追加") },
            text = {
                if (st.parts.isEmpty()) Text("部品がまだありません。先に「部品」で作ってください。")
                else LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(st.parts.values.sortedByDescending { it.updated }, key = { it.id }) { p ->
                        Row(Modifier.fillMaxWidth().clickable { adding = false; vm.addPart(p.id) }.padding(vertical = 6.dp)
                            .semantics { contentDescription = "追加 ${p.name}" }, verticalAlignment = Alignment.CenterVertically) {
                            ThumbImage(thumbs.file(p.id), p.updated, 48.dp, "")
                            Text("  ${p.name}", fontSize = 15.sp)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { adding = false }) { Text("閉じる") } },
        )
    }
    if (exporting) {
        AlertDialog(
            onDismissRequest = { exporting = false },
            title = { Text("出力") },
            text = {
                Column {
                    Text("STEP はアセンブリの構成 (部品名と配置) のまま、STL は全体を 1 つにまとめて保存します。", fontSize = 13.sp, color = HINT)
                    for ((f, l) in listOf("step" to "STEP", "stl" to "STL")) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { exporting = false; vm.export(f, false) {} }, modifier = Modifier.semantics { contentDescription = "$l で保存" }) { Text("$l で保存") }
                            TextButton(onClick = { exporting = false; vm.export(f, true) { context.startActivity(it) } }) { Text("$l を共有") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { exporting = false }) { Text("閉じる") } },
        )
    }
    if (renaming) TextInputDialog("名前の変更", a.name, onDismiss = { renaming = false }) { vm.rename(it); renaming = false }
    editing?.let { (kind, ax) ->
        val sel = a.items.getOrNull(st.selected)
        if (sel == null) { editing = null; return@let }
        val cur = if (kind == "pos") when (ax) { "x" -> sel.x; "y" -> sel.y; else -> sel.z } else when (ax) { "x" -> sel.rx; "y" -> sel.ry; else -> sel.rz }
        TextInputDialog(if (kind == "pos") "位置 ${ax.uppercase()} (mm)" else "回転 ${ax.uppercase()} (°)", fmt(cur), onDismiss = { editing = null }) { t ->
            t.trim().replace(',', '.').toDoubleOrNull()?.let { v -> if (kind == "pos") vm.setPos(ax, v) else vm.setRot(ax, v) }
            editing = null
        }
    }
    QuickMessage(st.message) { vm.consumeMessage() }
}

/**
 * 1.33 拘束のツリー (as Creo's model tree): the assembly, its parts in the order they were placed, and under each
 * part the constraints that place it (the part it is put against, what was picked on each). A part with none
 * stays where it was put (the first part: the base). Tap a part to choose it, a constraint to change it.
 */
@Composable
private fun ModelTree(vm: AssemblyViewModel, st: AsmState, modifier: Modifier) {
    val a = st.asm ?: return
    val names = a.items.associate { it.id to (st.parts[it.partId]?.name ?: "(削除された部品)") }
    Column(modifier.width(250.dp).heightIn(max = 380.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xE626282D))
        .verticalScroll(rememberScrollState()).padding(vertical = 6.dp).semantics { contentDescription = "拘束のツリー" }) {
        Text("▣ ${a.name}", fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
        a.items.forEachIndexed { i, it ->
            val mine = a.constraints.withIndex().filter { (_, c) -> c.b == it.id }
            val colour = Color(dev.pocketcad.data.PART_COLOURS[i % dev.pocketcad.data.PART_COLOURS.size])
            val chosen = !st.cMode && st.selected == i
            Row(Modifier.fillMaxWidth().background(if (chosen) Color(0x333FD873) else Color.Transparent)
                .clickable { if (st.cMode) vm.endConstraint(); vm.select(i) }.padding(start = 12.dp, end = 8.dp, top = 5.dp, bottom = 5.dp)
                .semantics { contentDescription = "ツリー 部品 ${i + 1} ${names[it.id]}" }, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(colour, RoundedCornerShape(2.dp)))
                Text("  ${names[it.id]}", fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1)
                val state = when {
                    mine.isNotEmpty() -> "拘束 ${mine.size}"
                    a.constraints.any { c -> c.a == it.id } -> if (i == 0) "基準" else "固定"
                    else -> "未拘束"
                }
                Text(state, fontSize = 11.sp, color = HINT)
            }
            for ((k, c) in mine) {
                val l = dev.pocketcad.model.AsmConstraint.label(c.type)
                val editing = st.cEdit == c.id
                Column(Modifier.fillMaxWidth().background(if (editing) Color(0x333FD873) else Color.Transparent)
                    .clickable { if (!st.cMode) vm.startConstraint(); vm.editConstraint(c.id) }
                    .padding(start = 30.dp, end = 8.dp, top = 3.dp, bottom = 3.dp)
                    .semantics { contentDescription = "ツリー 拘束 ${k + 1} $l" }) {
                    Text("└ $l" + (if (c.type == "distance") " ${fmt(c.value)} mm" else "") + "  → ${names[c.a]}", fontSize = 12.sp,
                        color = Color(0xFFFFA040), maxLines = 1)
                    Text("    ${c.gb.name} ↔ ${c.ga.name}", fontSize = 10.sp, color = HINT, maxLines = 1)
                }
            }
        }
        if (a.constraints.isEmpty()) Text("拘束はまだありません", fontSize = 11.sp, color = HINT, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
    }
}

/** A value (tap: type it) and its dial, in one row. */
@Composable
private fun DialRow(label: String, value: String, desc: String, onType: () -> Unit, dial: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(30.dp))
        Box(Modifier.width(88.dp).height(40.dp).clip(RoundedCornerShape(10.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp)).clickable(onClick = onType)
            .semantics { contentDescription = desc }, contentAlignment = Alignment.Center) {
            Text(value, fontSize = 14.sp)
        }
        dial()
    }
}

/**
 * 拘束 (as Creo's): the type (一致・距離・平行・法線・中心), what a tap picks (面 / エッジ), the two parts' picks
 * (highlighted in the view; tap another face of a part to change its pick, as often as needed), the result shown
 * before it is added, and the constraints made (tap one to change its faces; each can be taken off).
 */
@Composable
private fun ConstraintPanel(vm: AssemblyViewModel, st: AsmState) {
    val a = st.asm ?: return
    var editing by remember { mutableStateOf<String?>(null) }  // the 距離 being typed (constraint id, or "new")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (st.cEdit != null) "拘束の変更" else "拘束", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        TextButton(onClick = vm::endConstraint, modifier = Modifier.semantics { contentDescription = "拘束を終わる" }) { Text("完了") }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((t, l) in dev.pocketcad.model.AsmConstraint.TYPES) {
            FilterChip(selected = st.cType == t, onClick = { vm.setConstraintType(t) }, label = { Text(l) },
                modifier = Modifier.semantics { contentDescription = "拘束 $l" })
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("選ぶもの", fontSize = 12.sp, color = HINT)
        for ((f, l) in listOf(0 to "自動", 1 to "面だけ", 2 to "エッジだけ")) {
            FilterChip(selected = st.cFilter == f, onClick = { vm.setPickFilter(f) }, label = { Text(l) },
                modifier = Modifier.semantics { contentDescription = "選ぶもの $l" })
        }
    }
    if (st.cType == "distance") Row(verticalAlignment = Alignment.CenterVertically) {
        Text("距離", fontSize = 13.sp, modifier = Modifier.width(40.dp))
        StepButton("−", "距離を減らす") { vm.setConstraintValue(st.cValue - 1) }
        Text("${fmt(st.cValue)} mm", fontSize = 14.sp, modifier = Modifier.width(84.dp).clickable { editing = "new" }
            .semantics { contentDescription = "距離 ${fmt(st.cValue)}" }, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        StepButton("+", "距離を増やす") { vm.setConstraintValue(st.cValue + 1) }
    }
    // the two picks: the part placed first stays (blue), the other moves (orange)
    val names = a.items.associate { it.id to (st.parts[it.partId]?.name ?: "?") }
    val order = a.items.map { it.id }
    val picks = st.cPicks.sortedBy { order.indexOf(it.item) }
    @Composable
    fun pickLine(label: String, colour: Int, p: CPick?) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(Color(0xFF000000.toInt() or colour), RoundedCornerShape(3.dp)))
            Text("  $label: " + (p?.let { "${names[it.item]} の${it.geo.name}" } ?: "（面かエッジをタップ）"), fontSize = 13.sp,
                modifier = Modifier.semantics { contentDescription = "拘束の選択 $label " + (p?.geo?.name ?: "なし") })
        }
    }
    if (picks.size < 2) {
        pickLine("1 つめ", HL_ALONE, picks.getOrNull(0))
        Text("2 つの部品の面 (またはエッジ) をタップします。順番はどちらからでもよく、先に配置した部品が固定、後の部品が動きます。" +
            "同じ部品の別の面をタップすると選び直せます。", fontSize = 12.sp, color = HINT)
    } else {
        pickLine("固定", HL_FIXED, picks[0])
        pickLine("動かす", HL_MOVED, picks[1])
    }
    val problem = vm.draftProblem(st)
    if (problem != null) Text(problem, fontSize = 12.sp, color = MaterialTheme.colorScheme.error,
        modifier = Modifier.semantics { contentDescription = "拘束の問題 $problem" })
    else if (picks.size == 2) Text("配置を表示しています。よければ「${if (st.cEdit != null) "変更" else "追加"}」", fontSize = 12.sp, color = Color(0xFFFFC04D))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Button(onClick = vm::commitConstraint, enabled = picks.size == 2 && problem == null,
            modifier = Modifier.semantics { contentDescription = "拘束を確定" }) { Text(if (st.cEdit != null) "変更" else "追加") }
        OutlinedButton(onClick = vm::clearPicks, enabled = st.cPicks.isNotEmpty(), modifier = Modifier.semantics { contentDescription = "選択をやり直す" }) { Text("選び直す") }
        if (st.cEdit != null) TextButton(onClick = vm::cancelEdit, modifier = Modifier.semantics { contentDescription = "変更をやめる" }) { Text("やめる") }
    }
    Column(Modifier.heightIn(max = 130.dp).verticalScroll(rememberScrollState())) {
        a.constraints.forEachIndexed { i, c ->
            Row(verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.background(if (st.cEdit == c.id) Color(0x333FD873) else Color.Transparent, RoundedCornerShape(6.dp))) {
                val l = dev.pocketcad.model.AsmConstraint.label(c.type)
                Text("${i + 1}. $l: ${names[c.a]} ↔ ${names[c.b]}" + if (c.type == "distance") "  ${fmt(c.value)} mm" else "", fontSize = 13.sp,
                    modifier = Modifier.weight(1f).clickable { vm.editConstraint(c.id) }.padding(vertical = 6.dp)
                        .semantics { contentDescription = "拘束 ${i + 1} $l" })
                if (c.type == "distance") TextButton(onClick = { editing = c.id }, modifier = Modifier.semantics { contentDescription = "拘束 ${i + 1} の距離" }) { Text("距離") }
                TextButton(onClick = { vm.removeConstraint(c.id) }, modifier = Modifier.semantics { contentDescription = "拘束 ${i + 1} を削除" }) {
                    Text("削除", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    editing?.let { id ->
        val cur = if (id == "new") st.cValue else a.constraints.firstOrNull { it.id == id }?.value ?: 0.0
        TextInputDialog("距離 (mm)", fmt(cur), onDismiss = { editing = null }) { t ->
            t.trim().replace(',', '.').toDoubleOrNull()?.let { v -> if (id == "new") vm.setConstraintValue(v) else vm.setDistance(id, v) }
            editing = null
        }
    }
}

@Composable
private fun StepButton(text: String, desc: String, onClick: () -> Unit) {
    Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF2C2E33)).clickable(onClick = onClick)
        .semantics { contentDescription = desc }, contentAlignment = Alignment.Center) {
        Text(text, fontSize = 18.sp, color = Color(0xFF9DF5B4))
    }
}

/** What a preview of a part shows: its mesh (null + error if it does not build). */
suspend fun partPreview(p: Project): Pair<List<Placed>?, String?> = withContext(PartGeometry.dispatcher) {
    val m = PartGeometry.mesh(p)
    if (m == null) null to ("形状にエラーがあります: " + (PartGeometry.error(p.id) ?: ""))
    else listOf(Placed(m, dev.pocketcad.data.IDENTITY, dev.pocketcad.data.PART_COLOURS[0])) to null
}

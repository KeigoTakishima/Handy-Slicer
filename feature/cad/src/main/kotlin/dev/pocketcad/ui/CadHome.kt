package dev.pocketcad.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pocketcad.data.AssemblyStore
import dev.pocketcad.data.PART_COLOURS
import dev.pocketcad.data.PartGeometry
import dev.pocketcad.data.Placed
import dev.pocketcad.data.ProjectStore
import dev.pocketcad.data.Thumbs
import dev.pocketcad.model.Assembly
import dev.pocketcad.data.Templates
import dev.pocketcad.model.Project
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The CAD part of Handy Slicer (from PocketCAD): parts, assemblies and their editors. Printing goes through Handy
 * Slicer: the parts are written as STL and handed to [onSendToSlicer], which puts them on the slicer's plate.
 * Its start screen is the app's top (新規作成 / 読み込み / スライス / プリンター): everything else goes back to it,
 * and the back key there leaves the app. [onMonitor] opens the printer's monitor.
 */
@Composable
fun CadApp(onSendToSlicer: (List<java.io.File>) -> Unit, onMonitor: () -> Unit = {}) {
    val vm: EditorViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val ctx = LocalContext.current
    remember { dev.pocketcad.model.ImportFiles.dir = java.io.File(ctx.filesDir, "imports").apply { mkdirs() }.path }
    // save the part when the app goes to the background
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) vm.flush() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var openAsm by rememberSaveable { mutableStateOf<String?>(null) }
    // a part opened from an assembly: back returns to the assembly
    var fromAsm by rememberSaveable { mutableStateOf(false) }
    // the start screen's 部品 / アセンブリ, kept while a part or an assembly is open
    var showAssemblies by rememberSaveable { mutableStateOf(false) }
    val avm: AssemblyViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    var sendError by remember { mutableStateOf<String?>(null) }
    fun send(parts: List<Project>) {
        if (sending) return
        sending = true
        scope.launch {
            val r = SlicerHandoff.writeStl(ctx, parts)
            sending = false
            if (r.files.isNotEmpty()) onSendToSlicer(r.files)
            sendError = r.error
        }
    }
    if (sending) {
        AlertDialog(onDismissRequest = {}, title = { Text("スライサーへ送っています") },
            text = { Text("部品を STL にしています…") }, confirmButton = {})
    }
    sendError?.let { e ->
        AlertDialog(onDismissRequest = { sendError = null }, title = { Text("送れなかった部品があります") },
            text = { Text(e) }, confirmButton = { TextButton(onClick = { sendError = null }) { Text("閉じる") } })
    }
    val id = openId
    val asmId = openAsm
    if (id == null && asmId != null) {
        androidx.compose.runtime.LaunchedEffect(asmId) { avm.open(asmId) }
        BackHandler { avm.flush(); openAsm = null }
        AssemblyScreen(avm, onBack = { avm.flush(); openAsm = null },
            onEditPart = { pid -> avm.flush(); vm.open(pid); fromAsm = true; openId = pid })
        return
    }
    if (id == null) {
        ProjectListScreen(onOpen = { pid -> vm.open(pid); fromAsm = false; openId = pid }, onOpenAssembly = { aid -> openAsm = aid },
            showAssemblies = showAssemblies, onKind = { showAssemblies = it },
            onPrint = { ids -> val store = ProjectStore(ctx); send(ids.mapNotNull { store.load(it) }) },
            onPrinter = onMonitor,
            // 読み込み (STEP / STL): a new part named after the file, made of it (a 読み込み feature), opened to place and size it
            onImport = { uri, shown ->
                val p = dev.pocketcad.data.Templates.create(0, shown.substringBeforeLast('.').ifBlank { "読み込み" })
                ProjectStore(ctx).save(p)
                showAssemblies = false
                vm.open(p.id); fromAsm = false; openId = p.id
                vm.importFile(uri)
            })
    } else {
        androidx.compose.runtime.LaunchedEffect(id) {
            if (vm.state.value.project?.id != id) vm.open(id) // e.g. after the process was recreated
        }
        val close = {
            vm.flush()
            openId = null
            if (!fromAsm) openAsm = null
            fromAsm = false
        }
        BackHandler { close() }
        EditorScreen(vm, onBack = { close() }, onPrint = { vm.flush(); vm.state.value.project?.let { send(listOf(it)) } })
    }
}

/** Writes parts as STL files for the slicer. */
object SlicerHandoff {
    class Result(val files: List<java.io.File>, val error: String?)

    suspend fun writeStl(ctx: android.content.Context, parts: List<Project>): Result =
        kotlinx.coroutines.withContext(PartGeometry.dispatcher) {
            val dir = java.io.File(ctx.cacheDir, "cad_to_slicer").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val files = mutableListOf<java.io.File>()
            val errors = mutableListOf<String>()
            val used = HashSet<String>()
            for (p in parts) {
                var base = p.name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "part" }
                var n = 2
                val stem = base
                while (!used.add(base)) base = "$stem ($n)".also { n++ }
                val f = java.io.File(dir, "$base.stl")
                val h = PartGeometry.handle(p)
                if (h == 0L) { errors += "${p.name}: 形状を作れません (${dev.pocketcad.core.NativeCad.lastError()})"; continue }
                try {
                    val e = dev.pocketcad.core.NativeCad.exportStl(h, f.absolutePath)
                    if (e.isEmpty() && f.length() > 0) files += f else errors += "${p.name}: ${e.ifEmpty { "STL を書けません" }}"
                } finally {
                    dev.pocketcad.core.NativeCad.release(h)
                }
            }
            Result(files, errors.takeIf { it.isNotEmpty() }?.joinToString("\n"))
        }
}

/** 部品 (parts) or アセンブリ (assemblies): what the start screen lists. */
private enum class ListKind { PARTS, ASSEMBLIES }

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ProjectListScreen(onOpen: (String) -> Unit, onOpenAssembly: (String) -> Unit = {}, showAssemblies: Boolean = false, onKind: (Boolean) -> Unit = {},
                      onPrint: (List<String>) -> Unit = {}, onPrinter: () -> Unit = {},
                      onImport: (android.net.Uri, String) -> Unit = { _, _ -> }) {
    val context = LocalContext.current
    val store = remember { ProjectStore(context) }
    val asmStore = remember { AssemblyStore(context) }
    val thumbs = remember { Thumbs(context) }
    val kind = if (showAssemblies) ListKind.ASSEMBLIES else ListKind.PARTS
    var projects by remember { mutableStateOf(store.list()) }
    var assemblies by remember { mutableStateOf(asmStore.list()) }
    var creating by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Project?>(null) }
    var asmMenuFor by remember { mutableStateOf<Assembly?>(null) }
    var deleting by remember { mutableStateOf<Project?>(null) }
    var deletingAsm by remember { mutableStateOf<Assembly?>(null) }
    var renaming by remember { mutableStateOf<Project?>(null) }
    var renamingAsm by remember { mutableStateOf<Assembly?>(null) }
    var preview by remember { mutableStateOf<Triple<String, String, Pair<List<Placed>?, String?>>?>(null) }
    var thumbVersion by remember { mutableIntStateOf(0) }
    val df = remember { SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.JAPAN) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // 3D 印刷: choosing the parts to put on the plate (in order of the taps)
    var choosing by rememberSaveable { mutableStateOf(false) }
    var chosen by remember { mutableStateOf(listOf<String>()) }
    BackHandler(enabled = choosing) { choosing = false; chosen = emptyList() }
    // 読み込み: the STEP / STL file picked from the phone
    var importError by remember { mutableStateOf<String?>(null) }
    val importPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        var shown = ""
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { shown = it }
        }
        if (shown.substringAfterLast('.', "").lowercase() !in dev.pocketcad.model.ImportFiles.extensions)
            importError = "STEP (.step / .stp) か STL (.stl) のファイルを選んでください"
        else onImport(uri, shown)
    }
    importError?.let { e ->
        AlertDialog(onDismissRequest = { importError = null }, title = { Text("読み込めません") }, text = { Text(e) },
            confirmButton = { TextButton(onClick = { importError = null }) { Text("閉じる") } })
    }

    // preview images: made in the background for what has none or changed since
    androidx.compose.runtime.LaunchedEffect(projects, assemblies) {
        val byId = projects.associateBy { it.id }
        for (p in projects) {
            if (thumbs.isFresh(p.id, p.updated)) continue
            kotlinx.coroutines.withContext(PartGeometry.dispatcher) {
                val m = PartGeometry.mesh(p)
                val b = m?.let { PartGeometry.render(listOf(Placed(it, dev.pocketcad.data.IDENTITY, PART_COLOURS[0]))) }
                if (b != null) PartGeometry.save(b, thumbs.file(p.id))
            }
            thumbVersion++
        }
        for (a in assemblies) {
            val newest = maxOf(a.updated, a.items.maxOfOrNull { byId[it.partId]?.updated ?: 0L } ?: 0L)
            if (thumbs.isFresh(a.id, newest)) continue
            kotlinx.coroutines.withContext(PartGeometry.dispatcher) {
                val ps = a.items.mapIndexedNotNull { i, it -> byId[it.partId]?.let { p -> PartGeometry.mesh(p) }?.let { m -> Placed(m, it.matrix(), PART_COLOURS[i % PART_COLOURS.size]) } }
                val b = PartGeometry.render(ps)
                if (b != null) PartGeometry.save(b, thumbs.file(a.id))
            }
            thumbVersion++
        }
    }

    fun showPreview(p: Project) {
        preview = Triple(p.name, "部品 ・ ${p.features.size} 個の機能", null to null)
        scope.launch { val r = partPreview(p); preview = preview?.copy(third = r) }
    }

    fun showPreview(a: Assembly) {
        preview = Triple(a.name, "アセンブリ ・ 部品 ${a.items.size} 個", null to null)
        scope.launch {
            val byId = projects.associateBy { it.id }
            val ps = kotlinx.coroutines.withContext(PartGeometry.dispatcher) {
                a.items.mapIndexedNotNull { i, it -> byId[it.partId]?.let { p -> PartGeometry.mesh(p) }?.let { m -> Placed(m, it.matrix(), PART_COLOURS[i % PART_COLOURS.size]) } }
            }
            preview = preview?.copy(third = (if (ps.isEmpty()) null else ps) to (if (ps.isEmpty()) "表示できる部品がありません" else null))
        }
    }

    Scaffold(
        // the top of the app: nothing to go back to, except from choosing the parts for スライス
        topBar = { TopAppBar(title = { Text("Handy Slicer CAD") }, navigationIcon = {
            if (choosing) TextButton(onClick = { choosing = false; chosen = emptyList() },
                modifier = Modifier.semantics { contentDescription = "選ぶのをやめる" }) { Text("←", fontSize = 20.sp) } }) },
        bottomBar = {
            if (choosing) androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${chosen.size} 個を選択", fontSize = 15.sp, modifier = Modifier.weight(1f).semantics { contentDescription = "選択 ${chosen.size} 個" })
                    TextButton(onClick = { choosing = false; chosen = emptyList() }) { Text("キャンセル") }
                    androidx.compose.material3.Button(onClick = { val ids = chosen; choosing = false; chosen = emptyList(); onPrint(ids) },
                        enabled = chosen.isNotEmpty(), modifier = Modifier.semantics { contentDescription = "プレートへ" }) { Text("スライサーへ") }
                }
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            // 1.46: what to work on (部品 / アセンブリ), then the three things to do, all as the same tiles
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((k, l) in listOf(ListKind.PARTS to "部品", ListKind.ASSEMBLIES to "アセンブリ")) {
                    val on = kind == k
                    androidx.compose.material3.Surface(
                        onClick = { onKind(k == ListKind.ASSEMBLIES) },
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
                        color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.weight(1f).androidxSemantics("表示 $l" + if (on) " 選択中" else ""),
                    ) {
                        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Text(l, fontSize = 15.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                            Text("  " + (if (k == ListKind.PARTS) "${projects.size}" else "${assemblies.size}"), fontSize = 12.sp, color = Color.Gray)
                        }
                    }
                }
            }
            if (!choosing) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HomeTile("＋", "＋ 新規作成", if (kind == ListKind.PARTS) "部品を作る" else "アセンブリを作る", "新規作成", true) { creating = true }
                    HomeTile("⇩", "読み込み", "STEP・STL から部品", "STEP / STL を読み込む", true) {
                        importPicker.launch(arrayOf("*/*"))
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HomeTile("▦", "スライス", "部品をプレートへ", "スライサーへ送る (部品を選ぶ)", projects.isNotEmpty()) {
                        if (kind != ListKind.PARTS) onKind(false)
                        choosing = true; chosen = emptyList()
                    }
                    HomeTile("◉", "プリンター", "状態・印刷のモニター", "プリンターのモニター", true, onPrinter)
                }
            }
            if (kind == ListKind.PARTS) {
                if (choosing) Text("プレートに載せる部品をタップして選んでください (複数可)", fontSize = 13.sp, color = Color.Gray,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                if (projects.isEmpty()) {
                    Column(Modifier.fillMaxSize().padding(24.dp)) {
                        Text("部品がまだありません。", fontSize = 18.sp)
                        Text("「＋ 新規作成」から始めてください。テンプレートも選べます。", color = Color.Gray)
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(projects, key = { it.id }) { p ->
                            val on = p.id in chosen
                            Card(Modifier.fillMaxWidth().combinedClickable(
                                onClick = { if (choosing) chosen = if (on) chosen - p.id else chosen + p.id else onOpen(p.id) },
                                onLongClick = { if (!choosing) menuFor = p }),
                                colors = if (on) androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                                else androidx.compose.material3.CardDefaults.cardColors()) {
                                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (choosing) androidx.compose.material3.Checkbox(checked = on, onCheckedChange = { chosen = if (on) chosen - p.id else chosen + p.id },
                                        modifier = Modifier.semantics { contentDescription = "選ぶ ${p.name}" + if (on) " 選択中" else "" })
                                    ThumbImage(thumbs.file(p.id), p.updated + thumbVersion, 64.dp, "プレビュー画像 ${p.name}")
                                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                        Text(p.name, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                        Text("${p.features.size} 個の機能 ・ ${df.format(Date(p.updated))}", fontSize = 13.sp, color = Color.Gray)
                                    }
                                    TextButton(onClick = { menuFor = p }) { Text("…", fontSize = 20.sp) }
                                }
                            }
                        }
                    }
                }
            } else {
                if (assemblies.isEmpty()) {
                    Column(Modifier.fillMaxSize().padding(24.dp)) {
                        Text("アセンブリがまだありません。", fontSize = 18.sp)
                        Text("「＋ 新規作成」で作り、保存してある部品を並べて組み合わせます。", color = Color.Gray)
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(assemblies, key = { it.id }) { a ->
                            Card(Modifier.fillMaxWidth().combinedClickable(onClick = { onOpenAssembly(a.id) }, onLongClick = { asmMenuFor = a })) {
                                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    ThumbImage(thumbs.file(a.id), a.updated + thumbVersion, 64.dp, "プレビュー画像 ${a.name}")
                                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                        Text(a.name, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                        Text("部品 ${a.items.size} 個 ・ ${df.format(Date(a.updated))}", fontSize = 13.sp, color = Color.Gray)
                                    }
                                    TextButton(onClick = { asmMenuFor = a }) { Text("…", fontSize = 20.sp) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (creating && kind == ListKind.ASSEMBLIES) {
        TextInputDialog("新しいアセンブリ", "アセンブリ${assemblies.size + 1}", onDismiss = { creating = false }) { n ->
            val a = Assembly(name = n.trim())
            asmStore.save(a)
            creating = false
            assemblies = asmStore.list()
            onOpenAssembly(a.id)
        }
    }
    if (creating && kind == ListKind.PARTS) {
        var name by remember { mutableStateOf("部品${projects.size + 1}") }
        var tpl by remember { mutableIntStateOf(0) }
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text("新規作成") },
            text = {
                Column {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("名前") },
                        singleLine = true)
                    Text("テンプレート", Modifier.padding(top = 10.dp), color = Color.Gray)
                    Templates.names.forEachIndexed { i, t ->
                        Row(Modifier.fillMaxWidth().clickable { tpl = i }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.RadioButton(selected = tpl == i, onClick = { tpl = i })
                            Text(t)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val p = Templates.create(tpl, name.trim())
                    store.save(p)
                    creating = false
                    onOpen(p.id)
                }) { Text("作成") }
            },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("キャンセル") } },
        )
    }

    menuFor?.let { p ->
        AlertDialog(
            onDismissRequest = { menuFor = null },
            title = { Text(p.name) },
            text = {
                Column {
                    TextButton(onClick = { menuFor = null; showPreview(p) }) { Text("プレビュー") }
                    TextButton(onClick = { menuFor = null; renaming = p }) { Text("名前を変更") }
                    TextButton(onClick = {
                        store.save(p.copy(id = java.util.UUID.randomUUID().toString(), name = p.name + " のコピー",
                            updated = System.currentTimeMillis()))
                        projects = store.list(); menuFor = null
                    }) { Text("複製") }
                    TextButton(onClick = { menuFor = null; deleting = p }) {
                        Text("削除", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { menuFor = null }) { Text("閉じる") } },
        )
    }
    renaming?.let { p ->
        TextInputDialog("名前の変更", p.name, onDismiss = { renaming = null }) {
            store.save(p.copy(name = it.trim(), updated = System.currentTimeMillis()))
            projects = store.list(); renaming = null
        }
    }
    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("削除しますか？") },
            text = {
                val users = remember(p.id) { asmStore.usersOf(p.id) }
                Text("「${p.name}」を削除します。元に戻せません。" +
                    if (users.isEmpty()) "" else "\nアセンブリ ${users.size} 個 (${users.joinToString("、") { it.name }}) で使われています。そこからも消えます。")
            },
            confirmButton = {
                TextButton(onClick = { store.delete(p.id); thumbs.delete(p.id); projects = store.list(); deleting = null }) {
                    Text("削除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("キャンセル") } },
        )
    }
    asmMenuFor?.let { a ->
        AlertDialog(
            onDismissRequest = { asmMenuFor = null },
            title = { Text(a.name) },
            text = {
                Column {
                    TextButton(onClick = { asmMenuFor = null; showPreview(a) }) { Text("プレビュー") }
                    TextButton(onClick = { asmMenuFor = null; renamingAsm = a }) { Text("名前を変更") }
                    TextButton(onClick = {
                        asmStore.save(a.copy(id = java.util.UUID.randomUUID().toString(), name = a.name + " のコピー", updated = System.currentTimeMillis()))
                        assemblies = asmStore.list(); asmMenuFor = null
                    }) { Text("複製") }
                    TextButton(onClick = { asmMenuFor = null; deletingAsm = a }) { Text("削除", color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { asmMenuFor = null }) { Text("閉じる") } },
        )
    }
    renamingAsm?.let { a ->
        TextInputDialog("名前の変更", a.name, onDismiss = { renamingAsm = null }) {
            asmStore.save(a.copy(name = it.trim(), updated = System.currentTimeMillis()))
            assemblies = asmStore.list(); renamingAsm = null
        }
    }
    deletingAsm?.let { a ->
        AlertDialog(
            onDismissRequest = { deletingAsm = null },
            title = { Text("削除しますか？") },
            text = { Text("アセンブリ「${a.name}」を削除します。元に戻せません。部品は消えません。") },
            confirmButton = {
                TextButton(onClick = { asmStore.delete(a.id); thumbs.delete(a.id); assemblies = asmStore.list(); deletingAsm = null }) {
                    Text("削除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deletingAsm = null }) { Text("キャンセル") } },
        )
    }
    preview?.let { (t, sub, r) ->
        PreviewDialog(t, sub, r.first, r.second, onDismiss = { preview = null })
    }
}

private fun Modifier.androidxSemantics(desc: String) = this.then(
    Modifier.semantics { contentDescription = desc })

/** 1.46 the start screen's actions (新規作成 / 3D 印刷 / モニター), all the same size and look. */
@Composable
private fun androidx.compose.foundation.layout.RowScope.HomeTile(glyph: String, label: String, sub: String, desc: String, enabled: Boolean, onClick: () -> Unit) {
    val c = if (enabled) MaterialTheme.colorScheme.primary else Color.Gray
    androidx.compose.material3.Surface(
        onClick = onClick, enabled = enabled,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = androidx.compose.foundation.BorderStroke(1.dp, c.copy(alpha = 0.5f)),
        modifier = Modifier.weight(1f).height(84.dp).semantics { contentDescription = desc },
    ) {
        Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(glyph, fontSize = 20.sp, color = c)
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = if (enabled) MaterialTheme.colorScheme.onSurface else Color.Gray, maxLines = 1)
            Text(sub, fontSize = 11.sp, color = Color.Gray, maxLines = 1)
        }
    }
}

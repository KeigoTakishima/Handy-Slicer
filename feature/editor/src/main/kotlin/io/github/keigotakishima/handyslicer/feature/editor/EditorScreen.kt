package io.github.keigotakishima.handyslicer.feature.editor

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.keigotakishima.handyslicer.core.model.PrinterProfile
import io.github.keigotakishima.handyslicer.core.model.Scene
import io.github.keigotakishima.handyslicer.core.ui.Glyph
import io.github.keigotakishima.handyslicer.core.ui.HintChip
import io.github.keigotakishima.handyslicer.core.ui.ModeStrip
import io.github.keigotakishima.handyslicer.core.ui.ValuePill
import io.github.keigotakishima.handyslicer.core.ui.SmallButton
import io.github.keigotakishima.handyslicer.core.ui.Tool
import io.github.keigotakishima.handyslicer.core.ui.ToolBar
import io.github.keigotakishima.handyslicer.core.ui.TopBar
import io.github.keigotakishima.handyslicer.core.ui.TopIconButton
import io.github.keigotakishima.handyslicer.core.ui.TopPill
import io.github.keigotakishima.handyslicer.core.ui.TopTitle
import io.github.keigotakishima.handyslicer.render.OrbitCamera
import io.github.keigotakishima.handyslicer.render.PlateView
import io.github.keigotakishima.handyslicer.render.ViewPreset

/**
 * プレート編集画面（PocketCAD と同じ並び: 上に丸ボタンとピル、下にツールのタイル、ツール中は ✕ / モード ▾ / ✓）。
 * @param incoming 外部アプリから「開く / 共有」で渡されたファイル。読み込んだら [onIncomingConsumed] を呼ぶ。
 * @param onSlice 「スライス」で呼ばれる。null ならボタンを出さない（スライス機能は app が別モジュールからつなぐ）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    incoming: List<Uri> = emptyList(),
    onIncomingConsumed: () -> Unit = {},
    onSlice: ((Scene) -> Unit)? = null,
    onMonitor: (() -> Unit)? = null,
    onPrinters: (() -> Unit)? = null,
    /** Opens the CAD part; null in the slicer-only app (no button). */
    onCad: (() -> Unit)? = null,
    /** A printer model ([PrinterProfile.id]) to switch to (the printer registered); [onPrinterRequestDone] when done. */
    printerRequest: String? = null,
    onPrinterRequestDone: () -> Unit = {},
    viewModel: EditorViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(printerRequest) {
        val id = printerRequest ?: return@LaunchedEffect
        PrinterProfile.ALL.firstOrNull { it.id == id }?.let(viewModel::selectPrinter)
        onPrinterRequestDone()
    }
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var plateView by remember { mutableStateOf<PlateView?>(null) }
    var showList by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.import(uris.map { it.toImportSource(context) })
    }

    LaunchedEffect(incoming) {
        if (incoming.isNotEmpty()) {
            viewModel.import(incoming.map { it.toImportSource(context) })
            onIncomingConsumed()
        }
    }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }
    val tool = state.activeTool
    BackHandler(enabled = tool != null) { viewModel.cancelTool() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(Modifier.fillMaxSize()) {
                if (tool == null) {
                    MainTopBar(state, viewModel, onSlice, onMonitor, onPrinters, onCad)
                } else {
                    TopBar {
                        Glyph(TOOL_ICONS.getValue(tool), 24.dp)
                        TopTitle(tool.label, state.selected?.name)
                        TopIconButton("↶", "元に戻す", viewModel::undo, enabled = state.canUndo)
                        TopIconButton("↷", "やり直す", viewModel::redo, enabled = state.canRedo)
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    PlateViewHost(state = state, viewModel = viewModel, onViewCreated = { plateView = it })
                    ViewMenu(Modifier.align(Alignment.TopEnd).padding(8.dp)) { plateView?.showPreset(it) }
                    state.selected?.takeIf { tool == null }?.let { sel ->
                        val b = sel.worldBounds.size
                        HintChip("${sel.name}  ${format(b.x)} × ${format(b.y)} × ${format(b.z)} mm", Modifier.align(Alignment.TopStart))
                    }
                    if (state.scene.objects.isEmpty() && !state.busy) {
                        HintChip("「追加」から STL / 3MF を読み込みます", Modifier.align(Alignment.Center))
                    }
                    if (state.busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
                    val outside = state.outsideIds.size
                    if (outside > 0 && tool == null) {
                        HintChip("造形範囲の外に $outside 個の部品があります", Modifier.align(Alignment.TopCenter).padding(top = 40.dp), warning = true)
                    }
                    if (tool != null && tool != EditTool.LAY_ON_FACE && state.selected != null) {
                        val p = state.param
                        ValuePill(p.label, format(viewModel.valueOf(p)) + " " + p.unit, Modifier.align(Alignment.TopCenter))
                        ModeStrip(
                            ToolParam.of(tool).map { it.name to it.label },
                            p.name,
                            { viewModel.setParam(ToolParam.valueOf(it)) },
                            Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
                        )
                    }
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
                }
                if (tool != null) {
                    ToolPanel(state, viewModel, tool)
                } else {
                    val hasSel = state.selected != null || state.scene.objects.size == 1
                    val hasAny = state.scene.objects.isNotEmpty()
                    ToolBar(
                        listOf(
                            Tool("add", "追加") { picker.launch(arrayOf("*/*")) },
                            Tool("move", "移動", enabled = hasAny) { viewModel.startTool(EditTool.MOVE) },
                            Tool("rotate", "回転", enabled = hasAny) { viewModel.startTool(EditTool.ROTATE) },
                            Tool("scale", "拡大縮小", enabled = hasAny) { viewModel.startTool(EditTool.SCALE) },
                            Tool("layface", "面で置く", enabled = hasAny) { viewModel.startTool(EditTool.LAY_ON_FACE) },
                            Tool("arrange", "整列", enabled = hasAny, onClick = viewModel::arrangeAll),
                            Tool("duplicate", "複製", enabled = hasSel) { selectOnly(viewModel, state); viewModel.duplicateSelected() },
                            Tool("center", "中央へ", enabled = hasSel) { selectOnly(viewModel, state); viewModel.centerSelected() },
                            Tool("delete", "削除", enabled = hasSel) { selectOnly(viewModel, state); viewModel.deleteSelected() },
                            Tool("list", "一覧", enabled = hasAny) { showList = true },
                        ),
                    )
                }
            }
        }
    }

    if (showList) {
        ModalBottomSheet(onDismissRequest = { showList = false }) {
            ObjectList(state, onSelect = { viewModel.select(it); showList = false })
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.End) {
                SmallButton("すべて削除", { showList = false; confirmClear = true }, danger = true)
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("すべての部品を削除しますか？") },
            text = { Text("「元に戻す」で取り消せます。") },
            confirmButton = { TextButton(onClick = { viewModel.deleteAll(); confirmClear = false }) { Text("削除") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("キャンセル") } },
        )
    }
}

private val TOOL_ICONS = mapOf(
    EditTool.MOVE to "move", EditTool.ROTATE to "rotate", EditTool.SCALE to "scale", EditTool.LAY_ON_FACE to "layface",
)

/** With one part on the plate, the part tools work on it without tapping it first. */
private fun selectOnly(vm: EditorViewModel, state: EditorUiState) {
    if (state.selected == null) state.scene.objects.singleOrNull()?.let { vm.select(it.id) }
}

@Composable
private fun MainTopBar(state: EditorUiState, vm: EditorViewModel, onSlice: ((Scene) -> Unit)?, onMonitor: (() -> Unit)?, onPrinters: (() -> Unit)?, onCad: (() -> Unit)?) {
    var printerMenu by remember { mutableStateOf(false) }
    TopBar {
        TopTitle("Handy Slicer", if (state.scene.objects.isEmpty()) null else "部品 ${state.scene.objects.size} 個")
        TopIconButton("↶", "元に戻す", vm::undo, enabled = state.canUndo)
        TopIconButton("↷", "やり直す", vm::redo, enabled = state.canRedo)
        // the CAD edition: back to the app's top (the CAD part's start screen)
        if (onCad != null) TopIconButton("⌂", "トップに戻る", onCad)
        if (onMonitor != null) TopIconButton("◉", "プリンターのモニター", onMonitor)
        Box {
            TopPill(state.scene.printer.displayName + " ▾", { printerMenu = true })
            DropdownMenu(expanded = printerMenu, onDismissRequest = { printerMenu = false }) {
                if (onPrinters != null) {
                    DropdownMenuItem(text = { Text("プリンターを登録・選ぶ…") }, onClick = { printerMenu = false; onPrinters() })
                    HorizontalDivider()
                }
                for (p in PrinterProfile.ALL) {
                    DropdownMenuItem(
                        text = { Text("${p.displayName}  (${p.bedX.toInt()}×${p.bedY.toInt()}×${p.maxZ.toInt()})") },
                        onClick = { vm.selectPrinter(p); printerMenu = false },
                    )
                }
            }
        }
        if (onSlice != null) {
            TopPill(
                "スライス",
                { onSlice(state.scene) },
                enabled = state.scene.objects.isNotEmpty() && state.outsideIds.isEmpty(),
                primary = true,
            )
        }
    }
}

/** One round button over the view; the view directions in its menu. */
@Composable
private fun ViewMenu(modifier: Modifier, onPreset: (ViewPreset) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        TopIconButton("⌖", "視点", { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((p, label) in listOf(ViewPreset.ISO to "斜め", ViewPreset.TOP to "上", ViewPreset.FRONT to "前", ViewPreset.LEFT to "左", ViewPreset.RIGHT to "右")) {
                DropdownMenuItem(text = { Text(label) }, onClick = { onPreset(p); open = false })
            }
        }
    }
}

@Composable
private fun PlateViewHost(state: EditorUiState, viewModel: EditorViewModel, onViewCreated: (PlateView) -> Unit) {
    val listener = remember(viewModel) {
        object : PlateView.Listener {
            override fun onTap(objectId: Long?, triangle: Int) = viewModel.onTap(objectId, triangle)
            override fun onDragStart(objectId: Long) = viewModel.onDragStart(objectId)
            override fun onDrag(objectId: Long, dx: Float, dy: Float) = viewModel.onDrag(objectId, dx, dy)
            override fun onDragEnd(objectId: Long) = viewModel.onDragEnd(objectId)
            override fun onCameraChanged(camera: OrbitCamera) {
                viewModel.savedCamera = camera
            }
        }
    }
    var view by remember { mutableStateOf<PlateView?>(null) }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            PlateView(ctx).also { v ->
                v.listener = listener
                v.setContent(state.scene, state.selectedId, state.outsideIds)
                viewModel.savedCamera?.let(v::setCamera)
                view = v
                onViewCreated(v)
            }
        },
        update = { v ->
            v.objectDragEnabled = !state.layOnFaceMode
            v.setContent(state.scene, state.selectedId, state.outsideIds)
        },
    )
    // GLSurfaceView には画面の一時停止・再開を伝える必要がある
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, view) {
        val v = view
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> v?.onResume()
                Lifecycle.Event.ON_PAUSE -> v?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

@Composable
private fun ObjectList(state: EditorUiState, onSelect: (Long) -> Unit) {
    LazyColumn(Modifier.padding(bottom = 24.dp)) {
        items(state.scene.objects, key = { it.id }) { o ->
            val b = o.worldBounds.size
            val outside = o.id in state.outsideIds
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(o.id) }
                    .background(if (o.id == state.selectedId) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(o.name, fontWeight = FontWeight.Medium)
                    Text(
                        "%.1f × %.1f × %.1f mm ・ %,d 面".format(b.x, b.y, b.z, o.mesh.triangleCount),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (outside) Text("範囲外", color = Color(0xFFFFB74D), fontSize = 12.sp)
            }
        }
    }
}

private fun Uri.toImportSource(context: Context): ImportSource {
    val name = context.contentResolver.query(this, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: lastPathSegment?.substringAfterLast('/') ?: "model.stl"
    return ImportSource(name) {
        context.contentResolver.openInputStream(this) ?: throw IllegalStateException("ファイルを開けません")
    }
}

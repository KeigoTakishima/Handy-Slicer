package io.github.keigotakishima.handyslicer.feature.slice

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.keigotakishima.handyslicer.core.model.Scene
import io.github.keigotakishima.handyslicer.core.ui.ActionPill
import io.github.keigotakishima.handyslicer.core.ui.NumberDialog
import io.github.keigotakishima.handyslicer.core.ui.RepeatButton
import io.github.keigotakishima.handyslicer.core.ui.SmallButton
import io.github.keigotakishima.handyslicer.core.ui.TopBar
import io.github.keigotakishima.handyslicer.core.ui.TopIconButton
import io.github.keigotakishima.handyslicer.core.ui.TopPill
import io.github.keigotakishima.handyslicer.core.ui.TopTitle
import io.github.keigotakishima.handyslicer.core.ui.ValueBox
import io.github.keigotakishima.handyslicer.render.PlateView
import io.github.keigotakishima.handyslicer.render.PreviewFrame
import io.github.keigotakishima.handyslicer.render.ToolpathFeature
import io.github.keigotakishima.handyslicer.render.ViewPreset
import java.util.Locale

/**
 * Sliced result: toolpaths by layer, colored by feature (retractions as small markers).
 * @param onPrint opens the "send to printer" flow (null: no print button).
 */
@Composable
fun SlicePreviewScreen(preview: PreviewUi, onClose: () -> Unit, onPrint: (() -> Unit)?) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val toolpaths = preview.toolpaths
    var layer by remember(toolpaths) { mutableFloatStateOf(((toolpaths?.layerCount ?: 1) - 1).toFloat()) }
    var hidden by remember { mutableStateOf(setOf(ToolpathFeature.TRAVEL)) }
    var view by remember { mutableStateOf<PlateView?>(null) }
    var legend by remember { mutableStateOf(false) }
    val angles = remember { CamAngles() }
    var typing by remember { mutableStateOf(false) }
    var single by remember { mutableStateOf(false) }
    // the move within the layer (index among its moves); -1: the whole layer
    var step by remember(toolpaths, layer.toInt()) { mutableFloatStateOf(-1f) }
    var gcodeLine by remember { mutableStateOf<String?>(null) }
    val moves = toolpaths?.takeIf { it.layerMoveEnds.isNotEmpty() }
        ?.let { it.movesOf(layer.toInt().coerceIn(0, it.layerCount - 1)) }
    val move = if (moves == null || moves.isEmpty() || step < 0f) -1 else moves.first + step.toInt().coerceIn(0, moves.count() - 1)

    LaunchedEffect(view, toolpaths, layer, hidden, single, move) {
        val v = view ?: return@LaunchedEffect
        v.setPreview(toolpaths?.let { PreviewFrame(it, layer.toInt(), hidden, single, move) })
    }
    LaunchedEffect(toolpaths, move) {
        gcodeLine = if (toolpaths == null || move < 0) null
        else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { toolpaths.lineOf(move) }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TopBar {
                TopIconButton("‹", "編集に戻る", onClose)
                TopTitle(
                    "プレビュー",
                    "${preview.printer.displayName} ・ ${preview.result.estimatedTime} ・ " +
                        String.format(Locale.US, "%.1f g", preview.result.filamentG),
                )
                TopPill("共有", { share(context, listOf(preview.result.gcode), "G-code を共有") })
                if (onPrint != null) TopPill("印刷", onPrint, primary = true)
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        PlateView(ctx).also {
                            it.objectDragEnabled = false
                            it.onAngles = { y, p -> angles.yaw = y; angles.pitch = p }
                            it.setContent(Scene(printer = preview.printer), null, emptySet())
                            view = it
                        }
                    },
                )
                // the view cube (as in the CAD part): tap a face to look from there; ⌂ home view, 全体 frames the print
                Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                    LiveViewCube(angles,
                        onView = { y, p -> view?.animateTo(y, p) },
                        onStep = { view?.stepView(it) },
                        onTurn = { view?.turnView(it) })
                    CubeButton("⌂", "ホームビュー", Modifier.align(Alignment.BottomStart).padding(1.dp)) { view?.showPreset(ViewPreset.ISO) }
                    CubeButton("全体", "全体表示", Modifier.align(Alignment.BottomEnd).padding(1.dp)) { view?.fitView(toolpaths?.bounds) }
                }
                when {
                    preview.error != null -> Text(
                        "G-code を読み込めませんでした: ${preview.error}",
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    )
                    toolpaths == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                }
                gcodeLine?.let {
                    Text(
                        it,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        fontSize = 12.sp,
                        maxLines = 2,
                        color = Color.White,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp)
                            .clip(RoundedCornerShape(8.dp)).background(Color(0xCC000000)).padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            if (toolpaths != null && toolpaths.layerCount > 0) {
                val last = toolpaths.layerCount - 1
                val top = layer.toInt().coerceIn(0, last)
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(top = 4.dp)) {
                    // − [layer] + and the slider
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        RepeatButton("−", "1 層下へ", { layer = (layer.toInt() - 1).coerceAtLeast(0).toFloat() }, Modifier.size(44.dp))
                        ValueBox("${top + 1} / ${last + 1}", "表示するレイヤー", Modifier.width(96.dp)) { typing = true }
                        RepeatButton("+", "1 層上へ", { layer = (layer.toInt() + 1).coerceAtMost(last).toFloat() }, Modifier.size(44.dp))
                        Slider(
                            value = layer,
                            onValueChange = { layer = it },
                            valueRange = 0f..last.coerceAtLeast(1).toFloat(),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    // the same within the layer: one G-code move at a time
                    if (moves != null && moves.count() > 0) {
                        val n = moves.count()
                        val at = if (move < 0) n - 1 else move - moves.first
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            RepeatButton("−", "1 コード戻る", { step = (at - 1).coerceAtLeast(0).toFloat() }, Modifier.size(44.dp))
                            ValueBox(if (move < 0) "全 $n" else "${at + 1} / $n", "層の中の動作（タップで全体）", Modifier.width(96.dp)) { step = -1f }
                            RepeatButton("+", "1 コード進む", {
                                step = if (move < 0) 0f else (at + 1).coerceAtMost(n - 1).toFloat()
                            }, Modifier.size(44.dp))
                            Slider(
                                value = at.toFloat(),
                                onValueChange = { step = it },
                                valueRange = 0f..(n - 1).coerceAtLeast(1).toFloat(),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(String.format(Locale.US, "%.2f mm", toolpaths.layerZ[top]), fontSize = 13.sp)
                        Spacer(Modifier.weight(1f))
                        SmallButton("1層だけ", { single = !single }, selected = single)
                        val retract = ToolpathFeature.RETRACTION
                        if (retract in toolpaths.features) {
                            SmallButton("リトラクト", { hidden = if (retract in hidden) hidden - retract else hidden + retract }, selected = retract !in hidden)
                        }
                        // the nozzle's moves without extruding: the seam tuck (into the part) and the other travels
                        val tuck = ToolpathFeature.SEAM_TUCK
                        if (tuck in toolpaths.features) {
                            SmallButton("タック", { hidden = if (tuck in hidden) hidden - tuck else hidden + tuck }, selected = tuck !in hidden)
                        }
                        val travel = ToolpathFeature.TRAVEL
                        if (travel in toolpaths.features) {
                            SmallButton("移動", { hidden = if (travel in hidden) hidden - travel else hidden + travel }, selected = travel !in hidden)
                        }
                        Box {
                            val shown = toolpaths.features.count { it !in hidden }
                            ActionPill("表示", "$shown / ${toolpaths.features.size}") { legend = true }
                            DropdownMenu(expanded = legend, onDismissRequest = { legend = false }) {
                                ToolpathFeature.entries.filter { it in toolpaths.features }.forEach { f ->
                                    val on = f !in hidden
                                    DropdownMenuItem(
                                        leadingIcon = {
                                            Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xFF000000 or f.rgb.toLong())))
                                        },
                                        text = { Text(f.label) },
                                        trailingIcon = { Checkbox(checked = on, onCheckedChange = null) },
                                        onClick = { hidden = if (on) hidden + f else hidden - f },
                                    )
                                }
                            }
                        }
                    }
                }
                if (typing) {
                    NumberDialog("表示するレイヤー（1〜${last + 1}）", "${top + 1}", onDismiss = { typing = false }) {
                        layer = (it.toInt() - 1).coerceIn(0, last).toFloat(); typing = false
                    }
                }
            }
        }
    }
}

/** ⌂ / 全体 on the view cube's corners. */
@Composable
internal fun CubeButton(label: String, desc: String, modifier: Modifier, onClick: () -> Unit) {
    Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary,
        modifier = modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick)
            .semantics { contentDescription = desc }
            .padding(horizontal = 5.dp, vertical = 4.dp))
}

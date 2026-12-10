package io.github.keigotakishima.handyslicer.feature.slice

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.keigotakishima.handyslicer.core.model.Scene
import io.github.keigotakishima.handyslicer.core.ui.TopBar
import io.github.keigotakishima.handyslicer.core.ui.TopIconButton
import io.github.keigotakishima.handyslicer.core.ui.TopPill
import io.github.keigotakishima.handyslicer.printer.BambuPrinter
import io.github.keigotakishima.handyslicer.render.PlateView
import io.github.keigotakishima.handyslicer.render.PreviewFrame
import io.github.keigotakishima.handyslicer.render.ToolpathFeature
import io.github.keigotakishima.handyslicer.render.ViewPreset
import java.util.Calendar
import java.util.Locale

private val MHINT = Color(0xFF9AA6BF)
private val GOOD = Color(0xFF7BE0A0)

/**
 * プリンターのモニター: what the printer reports (state, progress, layer, time left, temperatures), and the
 * print in 3D: the whole part see-through, the layers printed so far solid (the one printing now brighter),
 * turned and zoomed freely with the fingers. Pause / resume / stop.
 * The same as PocketCAD's monitor.
 */
@Composable
fun MonitorScreen(vm: PrintViewModel, onBack: () -> Unit) {
    val st by vm.monitor.collectAsStateWithLifecycle()
    val printers by vm.printers.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)
    LaunchedEffect(Unit) { vm.openMonitor() }
    val s = st.status
    val tp = st.toolpaths
    val shown = st.shownLayer()
    var view by remember { mutableStateOf<PlateView?>(null) }
    var choosing by remember { mutableStateOf(false) }
    // the clock, for the time left while it calibrates
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { kotlinx.coroutines.delay(15_000); now = System.currentTimeMillis() }
    }

    LaunchedEffect(view, tp, shown, st.profile) {
        val v = view ?: return@LaunchedEffect
        v.setContent(Scene(printer = st.profile), null, emptySet())
        // another print, or none yet: the whole part see-through
        v.setPreview(tp?.let { PreviewFrame(it, shown ?: -1, hidden = setOf(ToolpathFeature.TRAVEL, ToolpathFeature.SEAM_TUCK, ToolpathFeature.RETRACTION), ghostAbove = true) })
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TopBar {
                TopIconButton("‹", "戻る", onBack)
                val p = st.printer
                val conn = when {
                    p == null -> "プリンター未設定"
                    st.connected -> "${p.name} ・ 接続中"
                    st.connecting -> "${p.name} ・ 接続しています…"
                    else -> "${p.name} ・ 未接続"
                }
                Box(Modifier.weight(1f).clickable(enabled = printers.size > 1) { choosing = true }) {
                    Column {
                        Text("プリンターのモニター", fontSize = 17.sp, fontWeight = FontWeight.Medium)
                        Text(conn + if (printers.size > 1) " ▾" else "", fontSize = 11.sp,
                            color = if (st.connected) GOOD else MHINT, maxLines = 1)
                    }
                    DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                        for (pr in printers) DropdownMenuItem(
                            text = { Text("${pr.name}  (${BambuPrinter.modelName(pr.model)})") },
                            onClick = { choosing = false; vm.reconnect(pr) },
                        )
                    }
                }
                if (p != null && !st.connected && !st.connecting) TopPill("再接続", { vm.reconnect() })
            }
            // the 3D progress
            Box(Modifier.fillMaxWidth().weight(1f).background(Color(0xFF0A0F1A))) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        PlateView(ctx).also {
                            it.objectDragEnabled = false
                            it.setContent(Scene(printer = st.profile), null, emptySet())
                            view = it
                        }
                    },
                )
                if (tp != null) {
                    Column(Modifier.align(Alignment.TopEnd).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MonitorButton("全体") { view?.showPreset(ViewPreset.ISO) }
                        MonitorButton("上") { view?.showPreset(ViewPreset.TOP) }
                    }
                    val n = tp.layerCount
                    val label = when {
                        shown == null && st.loading -> st.note.ifEmpty { "印刷中のファイルを探しています…" }
                        shown == null -> "「${st.job}」を表示中（印刷中のものと違います）" + if (st.note.isNotEmpty()) "\n${st.note}" else ""
                        shown < 0 -> "まだ造形されていません（全 $n 層）"
                        else -> "層 ${shown + 1} / $n まで造形 ・ Z ${String.format(Locale.US, "%.2f", tp.layerZ[shown])} mm"
                    }
                    Text(label, fontSize = 12.sp, color = Color.White, modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                        .background(Color(0x991B2333), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
                    Text("1 本指で回転・2 本指で拡大と移動", fontSize = 10.sp, color = MHINT,
                        modifier = Modifier.align(Alignment.BottomStart).padding(8.dp))
                } else {
                    Text(
                        when {
                            st.loading -> st.note.ifEmpty { "読み込み中…" }
                            st.note.isNotEmpty() -> st.note + "\n（下の状態は表示しています）"
                            else -> "印刷が始まると、その印刷の進み具合をここに 3D で表示します。\n（このアプリ以外から送った印刷も、プリンターからファイルを取得して表示します）"
                        },
                        fontSize = 13.sp, color = MHINT,
                        modifier = Modifier.align(Alignment.Center).padding(24.dp)
                            .background(Color(0xCC0A0F1A), RoundedCornerShape(8.dp)).padding(12.dp),
                    )
                }
            }
            // what the printer says
            Column(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                st.connectionError?.let { Text(it, fontSize = 12.sp, color = Color(0xFFFF8A80)) }
                // homing: only when connected and not printing
                var homing by remember { mutableStateOf(false) }
                if (st.connected && s != null && s.state.isNotEmpty() && !s.busy) {
                    OutlinedButton(onClick = { homing = true }) { Text("ホーミング") }
                }
                if (homing) AlertDialog(
                    onDismissRequest = { homing = false },
                    title = { Text("ホーミングしますか？") },
                    text = { Text("ヘッドとベッドが原点に移動します。プレートの上に何も残っていないこと、手を近づけていないことを確かめてください。") },
                    confirmButton = { TextButton(onClick = { homing = false; vm.home() }) { Text("ホーミングする") } },
                    dismissButton = { TextButton(onClick = { homing = false }) { Text("やめる") } },
                )
                if (s == null || s.state.isEmpty()) {
                    Text(
                        if (st.printer != null) "プリンターの状態を待っています…"
                        else "プリンターが登録されていません。最初の画面の機種名（▾）→「プリンターを登録・選ぶ」で登録してください",
                        fontSize = 13.sp, color = MHINT,
                    )
                } else {
                    val finished = s.state.equals("FINISH", true)
                    val line = s.stateLabel + (if (s.busy) " ${s.percent}%" else "")
                    Text(line, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    if (s.busy || finished) LinearProgressIndicator(
                        progress = { (if (finished) 100 else s.percent) / 100f }, modifier = Modifier.fillMaxWidth(),
                    )
                    if (s.fileName.isNotEmpty()) Text(s.fileName, fontSize = 12.sp, color = MHINT, maxLines = 1)
                    val left = st.remainingSeconds(now)
                    Text("層 ${s.layer} / ${s.totalLayers} ・ 残り ${PrintEstimate.text(left)}", fontSize = 13.sp)
                    if (st.preparing) Text(
                        "加熱・キャリブレーション中（残り時間はキャリブレーション込み・" +
                            (if (st.extraMeasured) "このプリンターの実測から）" else "目安。1 回印刷すると実測に合わせます）"),
                        fontSize = 11.sp, color = MHINT,
                    )
                    // when it ends (the clock: the remaining time counts from now)
                    if (s.busy) finishTime((left + 59) / 60)?.let { end ->
                        val t = "終了予定 $end ごろ" + if (s.state.equals("PAUSE", true)) "（一時停止中は延びます）" else ""
                        Text(t, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = GOOD)
                    }
                    Text(
                        String.format(Locale.US, "ノズル %.0f / %.0f ℃ ・ ベッド %.0f / %.0f ℃", s.nozzleTemp, s.nozzleTarget, s.bedTemp, s.bedTarget),
                        fontSize = 12.sp,
                    )
                    if (s.printError != 0) Text(
                        "⚠ プリンターのエラー ${String.format(Locale.US, "%08X", s.printError)}（プリンターの画面で確かめてください）",
                        fontSize = 12.sp, color = Color(0xFFFF8A80),
                    )
                    var stopping by remember { mutableStateOf(false) }
                    val state = s.state.uppercase()
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state == "RUNNING" || state == "PREPARE") OutlinedButton(onClick = { vm.pause() }) { Text("一時停止") }
                        if (state == "PAUSE") OutlinedButton(onClick = { vm.resume() }) { Text("再開") }
                        if (s.busy) OutlinedButton(onClick = { stopping = true }) { Text("中止") }
                    }
                    if (stopping) AlertDialog(
                        onDismissRequest = { stopping = false },
                        title = { Text("印刷を中止しますか？") },
                        text = { Text("途中の部品は使えなくなります。") },
                        confirmButton = { TextButton(onClick = { stopping = false; vm.stop() }) { Text("中止する") } },
                        dismissButton = { TextButton(onClick = { stopping = false }) { Text("続ける") } },
                    )
                }
            }
        }
    }
}

/** The monitor opened by itself (from the main screen): disconnected when closed. */
@Composable
fun PrinterMonitorScreen(onClose: () -> Unit, vm: PrintViewModel = androidx.lifecycle.viewmodel.compose.viewModel()) {
    MonitorScreen(vm, onBack = { vm.reset(); onClose() })
}

/** "14:32", "明日 1:05" or "12/4 9:00": [remainingMin] minutes after [now] (null when nothing is left). */
internal fun finishTime(remainingMin: Int, now: Calendar = Calendar.getInstance()): String? {
    if (remainingMin <= 0) return null
    val end = (now.clone() as Calendar).apply { add(Calendar.MINUTE, remainingMin) }
    val hm = String.format(Locale.US, "%d:%02d", end.get(Calendar.HOUR_OF_DAY), end.get(Calendar.MINUTE))
    fun day(c: Calendar) = (c.timeInMillis + c.get(Calendar.ZONE_OFFSET) + c.get(Calendar.DST_OFFSET)) / 86_400_000L
    return when (day(end) - day(now)) {
        0L -> hm
        1L -> "明日 $hm"
        2L -> "明後日 $hm"
        else -> "${end.get(Calendar.MONTH) + 1}/${end.get(Calendar.DAY_OF_MONTH)} $hm"
    }
}

@Composable
private fun MonitorButton(text: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xCC1B2333)).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(text, fontSize = 13.sp, color = Color(0xFF8CC4FF))
    }
}

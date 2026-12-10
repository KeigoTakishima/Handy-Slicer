package io.github.keigotakishima.handyslicer.feature.slice

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import io.github.keigotakishima.handyslicer.core.ui.SmallButton
import io.github.keigotakishima.handyslicer.core.ui.TopBar
import io.github.keigotakishima.handyslicer.core.ui.TopIconButton
import io.github.keigotakishima.handyslicer.core.ui.TopPill
import io.github.keigotakishima.handyslicer.core.ui.TopTitle
import io.github.keigotakishima.handyslicer.printer.BambuPrinter

/** Sends the sliced G-code of [preview] to a printer on the LAN and shows the print's progress. */
@Composable
fun PrintScreen(preview: PreviewUi, onClose: () -> Unit, vm: PrintViewModel = viewModel()) {
    val step by vm.step.collectAsStateWithLifecycle()
    val close = { vm.reset(); onClose() }
    if (step is PrintStep.Monitoring) {
        MonitorScreen(vm, onBack = close)
        return
    }
    BackHandler(onBack = close)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        TopBar {
            TopIconButton("‹", "プレビューに戻る", close)
            TopTitle("印刷", "${preview.printer.displayName} ・ ${preview.result.estimatedTime}")
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (val s = step) {
                PrintStep.Choose -> ChoosePrinter(vm, preview)
                is PrintStep.Uploading -> Progress("プリンターへ送信中 ${s.percent}%", s.percent / 100f)
                PrintStep.Starting -> Progress("印刷開始の指示を送っています…", null)
                is PrintStep.Busy -> Progress(s.text, null)
                PrintStep.Monitoring -> Unit
                is PrintStep.Failed -> {
                    Text("送信できませんでした", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                    Text(s.message)
                    TopPill("やり直す", vm::reset, primary = true)
                }
            }
        }
        }
    }
}

@Composable
private fun ChoosePrinter(vm: PrintViewModel, preview: PreviewUi) {
    val printers by vm.printers.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf(vm.lastSerial?.takeIf { s -> printers.any { it.serial == s } } ?: printers.firstOrNull()?.serial) }

    PrinterRegistry(vm, selected, onSelect = { selected = it }) {
        val target = printers.firstOrNull { it.serial == selected }
        if (target != null) {
            val mismatch = target.appPrinterId != null && target.appPrinterId != preview.printer.id
            if (mismatch) {
                Text(
                    "注意: この G-code は ${preview.printer.displayName} 用です。${BambuPrinter.modelName(target.model)} では印刷しないでください。",
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 13.sp,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TopPill("送信して印刷", { vm.print(target, preview.result, preview.printer.id, preview.toolpaths) }, enabled = !mismatch, primary = true)
                SmallButton("モニター", { vm.monitor(target) })
            }
        }
    }
}

/**
 * The printers registered (one chosen), finding printers on the network and adding one by hand.
 * [middle] goes between the registered printers and the search.
 */
@Composable
internal fun PrinterRegistry(
    vm: PrintViewModel,
    selected: String?,
    onSelect: (String) -> Unit,
    middle: @Composable () -> Unit = {},
) {
    val printers by vm.printers.collectAsStateWithLifecycle()
    val discovered by vm.discovered.collectAsStateWithLifecycle()
    val scanning by vm.scanning.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<BambuPrinter?>(null) }

    Text(
        "プリンターを「LAN モード」にし、「開発者モード」を有効にしてください。スマホとプリンターは同じネットワークにつないでください。",
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Text("登録済みのプリンター", style = MaterialTheme.typography.titleMedium)
    if (printers.isEmpty()) Text("まだありません。下の「探す」か「手動で追加」から登録してください。", fontSize = 13.sp)
    printers.forEach { p ->
        Row(Modifier.fillMaxWidth().clickable { onSelect(p.serial) }, verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected == p.serial, onClick = { onSelect(p.serial) })
            Column(Modifier.weight(1f)) {
                Text(p.name)
                Text("${BambuPrinter.modelName(p.model)}　${p.ip}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { editing = p }) { Text("編集") }
        }
    }

    middle()

    HorizontalDivider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("ネットワーク上のプリンター", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (scanning) CircularProgressIndicator(Modifier.size(20.dp)) else SmallButton("探す", vm::scan)
    }
    discovered.forEach { d ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(d.name)
                Text("${BambuPrinter.modelName(d.model)}　${d.ip}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = {
                editing = printers.firstOrNull { it.serial == d.serial }?.copy(ip = d.ip)
                    ?: BambuPrinter(d.name, d.ip, d.serial, "", d.model)
            }) { Text("登録") }
        }
    }
    if (!scanning && discovered.isEmpty()) {
        Text("見つからない場合は手動で追加してください（IP アドレスとシリアル番号はプリンターの設定画面にあります）。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SmallButton("手動で追加", { editing = BambuPrinter("", "", "", "", "") })

    editing?.let { p ->
        PrinterForm(
            initial = p,
            onDismiss = { editing = null },
            onSave = { vm.save(it); onSelect(it.serial); editing = null },
            onDelete = if (printers.any { it.serial == p.serial }) {
                { vm.remove(p.serial); editing = null }
            } else null,
        )
    }
}

@Composable
private fun PrinterForm(initial: BambuPrinter, onDismiss: () -> Unit, onSave: (BambuPrinter) -> Unit, onDelete: (() -> Unit)?) {
    var name by remember { mutableStateOf(initial.name) }
    var ip by remember { mutableStateOf(initial.ip) }
    var serial by remember { mutableStateOf(initial.serial) }
    var code by remember { mutableStateOf(initial.accessCode) }
    var model by remember { mutableStateOf(initial.model) }
    val valid = ip.isNotBlank() && serial.isNotBlank() && code.length >= 8
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.serial.isEmpty()) "プリンターを追加" else "プリンターの設定") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("名前") }, singleLine = true)
                OutlinedTextField(ip, { ip = it.trim() }, label = { Text("IP アドレス") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(serial, { serial = it.trim() }, label = { Text("シリアル番号") }, singleLine = true)
                OutlinedTextField(code, { code = it.trim() }, label = { Text("アクセスコード（8 文字）") }, singleLine = true)
                Text("機種", fontSize = 12.sp)
                // 2 × 2 so the names never get squeezed
                val models = listOf("N1" to "A1 mini", "N2S" to "A1", "C12" to "P1S", "BL-P001" to "X1C")
                for (pair in models.chunked(2)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((m, label) in pair) {
                            val on = BambuPrinter.appPrinterIdFor(model) == BambuPrinter.appPrinterIdFor(m)
                            Box(Modifier.weight(1f)) {
                                SmallButton(label, { model = m }, selected = on, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
                Text("アクセスコードはプリンターの画面（設定 → ネットワーク / WLAN）に表示されます。", fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { onSave(BambuPrinter(name.ifBlank { serial }, ip, serial, code, model)) }) { Text("保存") }
        },
        dismissButton = {
            Row {
                if (onDelete != null) TextButton(onClick = onDelete) { Text("削除", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text("キャンセル") }
            }
        },
    )
}

@Composable
private fun Progress(text: String, fraction: Float?) {
    Text(text)
    if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
}

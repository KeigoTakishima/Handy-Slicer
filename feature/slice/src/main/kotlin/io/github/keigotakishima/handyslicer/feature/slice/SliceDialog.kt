package io.github.keigotakishima.handyslicer.feature.slice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.Alignment
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.keigotakishima.handyslicer.engine.SlicerProfiles
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.keigotakishima.handyslicer.core.model.Scene
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.Locale

/** Starts slices; the progress / result dialog is drawn by [rememberSliceController]. */
class SliceController internal constructor(private val vm: SliceViewModel, private val start: (Scene) -> Unit) {
    fun slice(scene: Scene) = start(scene)

    /** The open preview of the last slice, or null. */
    val preview: StateFlow<PreviewUi?> get() = vm.preview

    fun closePreview() = vm.closePreview()
}

@Composable
fun rememberSliceController(vm: SliceViewModel = viewModel()): SliceController {
    val context = LocalContext.current
    val state by vm.state.collectAsStateWithLifecycle()
    // Scene waiting in the setup dialog, and the choice made there (waiting for the permission answer).
    val setup = remember { mutableStateOf<Scene?>(null) }
    val pending = remember { mutableStateOf<PendingSlice?>(null) }
    // The progress notification needs this permission on Android 13+; slicing runs either way.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        pending.value?.let { vm.slice(it.scene, it.process, it.filament, it.overrides) }
        pending.value = null
    }
    setup.value?.let { scene ->
        LaunchedEffect(Unit) { vm.loadSchema() }
        val schema by vm.schema.collectAsStateWithLifecycle()
        SliceSettingsScreen(
            printerId = scene.printer.id,
            printerName = scene.printer.displayName,
            profiles = vm.profiles(scene.printer.id),
            schema = schema,
            schemaError = vm.schemaError,
            initial = vm.lastSelection(scene.printer.id),
            initialOverrides = vm.presets.lastOverrides(scene.printer.id),
            presets = vm.presets,
            onDismiss = { setup.value = null },
            onStart = { process, filament, overrides ->
                setup.value = null
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    pending.value = PendingSlice(scene, process, filament, overrides)
                    askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    vm.slice(scene, process, filament, overrides)
                }
            },
        )
    }
    SliceDialog(state, onDismiss = vm::dismiss, onCancel = vm::cancel, onPreview = vm::openPreview)
    return remember(vm) {
        SliceController(vm) { scene ->
            if (vm.state.value is SliceUiState.Running) {
                vm.slice(scene, "", "") // a slice is already running: just shows its progress again
            } else {
                setup.value = scene
            }
        }
    }
}

@Composable
private fun SliceDialog(state: SliceUiState, onDismiss: () -> Unit, onCancel: () -> Unit, onPreview: () -> Unit) {
    val context = LocalContext.current
    when (state) {
        SliceUiState.Idle -> Unit
        is SliceUiState.Running -> if (state.visible) AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("スライス中 ${state.percent}%") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    Text(state.step.ifBlank { "処理中" }, fontSize = 13.sp)
                    Text(
                        "アプリを閉じたり画面をロックしたりしても続行します。進行状況は通知に表示されます。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("バックグラウンドで続ける") } },
            dismissButton = { TextButton(onClick = onCancel) { Text("中止") } },
        )
        is SliceUiState.Done -> {
            val r = state.result
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("スライス完了") },
                text = {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Line("予想印刷時間", r.estimatedTime.ifBlank { "-" })
                        state.estimate?.let { e ->
                            Line("　うち準備・キャリブレーション", "約 " + PrintEstimate.text(e.prepare))
                            Line("　造形", PrintEstimate.text(e.total - e.prepare))
                        }
                        Line("レイヤー数", "${r.layers}")
                        Line("フィラメント", String.format(Locale.US, "%.2f m / %.1f g", r.filamentMm / 1000, r.filamentG))
                        Line("G-code", "${r.gcode.name}（${r.gcode.length() / 1024} KB）")
                        state.seconds?.let { Line("処理時間", String.format(Locale.US, "%.1f 秒", it)) }
                    }
                },
                confirmButton = { TextButton(onClick = onPreview) { Text("プレビュー") } },
                dismissButton = { TextButton(onClick = onDismiss) { Text("閉じる") } },
            )
        }
        is SliceUiState.Error -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("スライスできませんでした") },
            text = { Text(state.message) },
            confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } },
            dismissButton = if (state.report.isNotEmpty()) {
                { TextButton(onClick = { share(context, state.report, "ログを共有") }) { Text("ログを共有") } }
            } else null,
        )
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label)
        Text(value)
    }
}

internal fun share(context: Context, files: List<File>, title: String) {
    val uris = ArrayList<Uri>(files.map { FileProvider.getUriForFile(context, "${context.packageName}.gcode", it) })
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uris[0])
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    }
    context.startActivity(Intent.createChooser(send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), title))
}

private data class PendingSlice(val scene: Scene, val process: String, val filament: String, val overrides: Map<String, String>)

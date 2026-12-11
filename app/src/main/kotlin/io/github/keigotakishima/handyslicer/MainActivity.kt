package io.github.keigotakishima.handyslicer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import io.github.keigotakishima.handyslicer.feature.editor.EditorScreen
import io.github.keigotakishima.handyslicer.feature.slice.PrinterMonitorScreen
import io.github.keigotakishima.handyslicer.feature.slice.PrintScreen
import io.github.keigotakishima.handyslicer.feature.slice.PrinterSetupScreen
import io.github.keigotakishima.handyslicer.feature.slice.defaultPrinterModel
import io.github.keigotakishima.handyslicer.feature.slice.defaultPrinterName
import io.github.keigotakishima.handyslicer.feature.slice.SlicePreviewScreen
import io.github.keigotakishima.handyslicer.feature.slice.rememberSliceController

class MainActivity : ComponentActivity() {

    /** 外部アプリから渡されたファイル（未処理分）。 */
    private val incoming = mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        val crash = if (savedInstanceState == null) CrashLog.take(this) else null
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            HandySlicerTheme {
                var crashReport by remember { mutableStateOf(crash) }
                crashReport?.let { report ->
                    AlertDialog(
                        onDismissRequest = { crashReport = null },
                        title = { Text("前回アプリが異常終了しました") },
                        text = { Text("原因の調査のため、クラッシュ情報を共有していただけると助かります。\n\n" + report.lines().take(12).joinToString("\n")) },
                        confirmButton = { TextButton(onClick = { CrashLog.share(this@MainActivity, report); crashReport = null }) { Text("共有") } },
                        dismissButton = { TextButton(onClick = { crashReport = null }) { Text("閉じる") } },
                    )
                    // nothing else until it is closed, in case the screens themselves crash
                    return@HandySlicerTheme
                }
                val slicer = rememberSliceController()
                val preview by slicer.preview.collectAsState()
                val shown = preview
                var printing by remember { mutableStateOf(false) }
                var monitoring by remember { mutableStateOf(false) }
                var settingUp by remember { mutableStateOf(false) }
                // the CAD edition starts at the CAD part (files handed in from other apps go to the plate)
                var cad by rememberSaveable { mutableStateOf(CadEntry.available && incoming.value.isEmpty()) }
                // the monitor or the printer setup opened from the CAD part: closing it goes back there
                var backToCad by rememberSaveable { mutableStateOf(false) }
                val files = incoming.value
                LaunchedEffect(files) { if (files.isNotEmpty()) cad = false }
                fun closeToCad() { if (backToCad) { backToCad = false; cad = true } }
                // the slicer's printer model follows the printer registered (at start, and when one is chosen)
                var printerRequest by remember { mutableStateOf(if (savedInstanceState == null) defaultPrinterModel(this@MainActivity) else null) }
                if (cad && CadEntry.available) {
                    CadEntry.Screen(
                        onSendToSlicer = { files -> incoming.value = incoming.value + files.map { Uri.fromFile(it) }; cad = false },
                        // no printer yet: register one first
                        onMonitor = {
                            if (defaultPrinterName(this@MainActivity) != null) monitoring = true else settingUp = true
                            backToCad = true; cad = false
                        },
                    )
                } else if (monitoring) {
                    PrinterMonitorScreen(onClose = { monitoring = false; closeToCad() })
                } else if (settingUp) {
                    PrinterSetupScreen(
                        onClose = { settingUp = false; closeToCad() },
                        onUse = { printerRequest = it },
                        onMonitor = { settingUp = false; monitoring = true },
                    )
                } else if (shown != null && printing) {
                    PrintScreen(shown, onClose = { printing = false })
                } else if (shown != null) {
                    SlicePreviewScreen(shown, onClose = slicer::closePreview, onPrint = { printing = true })
                } else {
                    // the CAD edition: back from the plate goes to the CAD part (its start screen)
                    BackHandler(enabled = CadEntry.available) { cad = true }
                    EditorScreen(
                        incoming = incoming.value,
                        onIncomingConsumed = { incoming.value = emptyList() },
                        onSlice = slicer::slice,
                        onMonitor = { monitoring = true },
                        onPrinters = { settingUp = true },
                        onCad = if (CadEntry.available) ({ cad = true }) else null,
                        printerRequest = printerRequest,
                        onPrinterRequestDone = { printerRequest = null },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val uris = when (intent?.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) incoming.value = incoming.value + uris
    }
}

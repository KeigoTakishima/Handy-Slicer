package io.github.keigotakishima.handyslicer.feature.slice

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.keigotakishima.handyslicer.core.model.PrinterProfile
import io.github.keigotakishima.handyslicer.core.ui.TopBar
import io.github.keigotakishima.handyslicer.core.ui.TopIconButton
import io.github.keigotakishima.handyslicer.core.ui.TopPill
import io.github.keigotakishima.handyslicer.core.ui.TopTitle
import io.github.keigotakishima.handyslicer.printer.PrinterStore

/**
 * The printers, from the main screen: register the one in use once, and it is the one printed to and
 * monitored (and the slicer's printer model follows it).
 * @param onUse the printer model ([PrinterProfile.id]) of the printer chosen, when known
 */
@Composable
fun PrinterSetupScreen(onClose: () -> Unit, onUse: (String) -> Unit, onMonitor: () -> Unit, vm: PrintViewModel = viewModel()) {
    BackHandler(onBack = onClose)
    val printers by vm.printers.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf(vm.lastSerial) }
    val chosen = printers.firstOrNull { it.serial == selected } ?: printers.firstOrNull()
    val choose = { serial: String ->
        selected = serial
        vm.select(serial)
        vm.printers.value.firstOrNull { it.serial == serial }?.appPrinterId?.let(onUse)
        Unit
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TopBar {
                TopIconButton("‹", "戻る", onClose)
                TopTitle("プリンター", chosen?.let { "いつも使う: ${it.name}" } ?: "未登録")
                if (chosen != null) TopPill("モニター", onMonitor)
            }
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PrinterRegistry(vm, chosen?.serial, onSelect = choose) {
                    if (chosen != null) {
                        val model = PrinterProfile.ALL.firstOrNull { it.id == chosen.appPrinterId }
                        Text(
                            "選んだプリンターに印刷し、モニターもこのプリンターを表示します。" +
                                (model?.let { "\nスライスの機種も ${it.displayName} に合わせます。" } ?: ""),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** The printer model ([PrinterProfile.id]) of the printer used by default, if one is registered and its model known. */
fun defaultPrinterModel(context: Context): String? = PrinterStore(context).default()?.appPrinterId

/** The name of the printer used by default, if any. */
fun defaultPrinterName(context: Context): String? = PrinterStore(context).default()?.name

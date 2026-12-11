package io.github.keigotakishima.handyslicer

import androidx.compose.runtime.Composable
import java.io.File

/** The CAD part, in the "cad" edition. */
object CadEntry {
    const val available = true

    @Composable
    fun Screen(onSendToSlicer: (List<File>) -> Unit, onMonitor: () -> Unit) {
        dev.pocketcad.ui.CadApp(onSendToSlicer = onSendToSlicer, onMonitor = onMonitor)
    }
}

package io.github.keigotakishima.handyslicer

import androidx.compose.runtime.Composable
import java.io.File

/** The slicer-only edition has no CAD part: no button, nothing to show. */
object CadEntry {
    const val available = false

    @Suppress("UNUSED_PARAMETER")
    @Composable
    fun Screen(onSendToSlicer: (List<File>) -> Unit, onMonitor: () -> Unit) = Unit
}

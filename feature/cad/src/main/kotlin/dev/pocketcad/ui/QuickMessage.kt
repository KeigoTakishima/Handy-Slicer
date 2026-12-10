package dev.pocketcad.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay

/** 1.45: how long a message stays at the bottom of the screen. */
const val QUICK_MESSAGE_MS = 500L

/**
 * 1.45: the message at the bottom of every screen (in place of the snackbar / toast, which stayed for seconds
 * over the controls): shown for [QUICK_MESSAGE_MS], gone at once with a swipe down (or a tap). It floats above
 * the screen without taking touches from the rest of it. [onShown] is called as soon as it is taken
 * (the view model's message is cleared then).
 */
@Composable
fun QuickMessage(message: String?, onShown: () -> Unit) {
    var shown by remember { mutableStateOf<String?>(null) }
    var seq by remember { mutableIntStateOf(0) }
    LaunchedEffect(message) {
        if (message != null) { shown = message; seq++; onShown() }
    }
    val t = shown ?: return
    LaunchedEffect(seq) { delay(QUICK_MESSAGE_MS); shown = null }
    val lift = with(LocalDensity.current) { 96.dp.roundToPx() }
    Popup(alignment = Alignment.BottomCenter, offset = IntOffset(0, -lift), properties = PopupProperties(focusable = false)) {
        Box(
            Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.95f))
                .pointerInput(seq) { detectVerticalDragGestures { ch, d -> if (d > 0) { ch.consume(); shown = null } } }
                .clickable { shown = null }
                .semantics { contentDescription = "メッセージ $t" }
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) { Text(t, fontSize = 14.sp, color = MaterialTheme.colorScheme.inverseOnSurface) }
    }
}

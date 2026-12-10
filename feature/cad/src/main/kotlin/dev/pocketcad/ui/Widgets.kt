package dev.pocketcad.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pocketcad.model.ParamKind
import dev.pocketcad.model.fmt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A button that fires once on press and keeps repeating while held
 * (after 400 ms, getting faster), so values can be swept quickly.
 */
@Composable
fun RepeatButton(text: String, description: String, onStep: () -> Unit, modifier: Modifier = Modifier) {
    val action by rememberUpdatedState(onStep)
    var pressed by remember { mutableStateOf(false) }
    val bg = if (pressed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer
    val fg = if (pressed) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimaryContainer
    Box(
        modifier
            .size(52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .semantics {
                contentDescription = description
                role = Role.Button
                onClick { action(); true }
            }
            .pointerInput(Unit) {
                coroutineScope {
                    awaitEachGesture {
                        // A tap fires on release; holding (400 ms) starts repeating. A finger that
                        // moves first is a scroll of the panel, so it changes nothing.
                        val down = awaitFirstDown()
                        pressed = true
                        var repeating = false
                        val job = launch {
                            delay(400)
                            repeating = true
                            var interval = 110L
                            var n = 0
                            while (true) {
                                action()
                                n++
                                if (n % 8 == 0 && interval > 35) interval -= 20
                                delay(interval)
                            }
                        }
                        while (true) {
                            val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) {
                                if (!repeating) action()
                                break
                            }
                            val moved = (ch.position - down.position).getDistance() > viewConfiguration.touchSlop
                            if (ch.isConsumed || (!repeating && moved)) break
                        }
                        job.cancel()
                        pressed = false
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = fg, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun ParamRow(
    label: String,
    value: Double,
    kind: ParamKind,
    stepText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onSet: (Double) -> Unit,
    highlight: Boolean = false,
    active: Boolean = false,
    onActivate: () -> Unit = {},
) {
    var editing by remember { mutableStateOf(false) }
    val unit = when (kind) { ParamKind.LENGTH -> " mm"; ParamKind.ANGLE -> "°"; ParamKind.COUNT -> "" }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .padding(vertical = 1.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // tapping the name makes this the value adjusted in the 3D view
        Text(
            (if (active) "● " else "") + label,
            Modifier.weight(1f).clickable(onClick = onActivate).padding(vertical = 14.dp), fontSize = 15.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
            color = if (highlight) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        RepeatButton("−", "$label を $stepText 減らす", onMinus)
        Box(
            Modifier
                .width(104.dp)
                .height(52.dp)
                .clip(RoundedCornerShape(10.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
                .clickable { onActivate(); editing = true }
                .semantics { contentDescription = "$label の値 ${fmt(value, 3)}" },
            contentAlignment = Alignment.Center,
        ) {
            Text(fmt(value, if (kind == ParamKind.COUNT) 0 else 2) + unit, fontSize = 17.sp,
                fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        }
        RepeatButton("+", "$label を $stepText 増やす", onPlus)
    }
    if (editing) {
        NumberDialog(label, value, onDismiss = { editing = false }, onOk = { onSet(it); editing = false })
    }
}

@Composable
fun NumberDialog(label: String, value: Double, onDismiss: () -> Unit, onOk: (Double) -> Unit) {
    val init = fmt(value, 3)
    // whole value selected and focused on open, so typing replaces it
    var field by remember { mutableStateOf(TextFieldValue(init, TextRange(0, init.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val parsed = field.text.replace(',', '.').replace('−', '-').trim().toDoubleOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        text = {
            OutlinedTextField(
                value = field, onValueChange = { field = it }, singleLine = true,
                isError = parsed == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { parsed?.let(onOk) }),
                // a minus sign, also on keyboards without one
                trailingIcon = {
                    androidx.compose.material3.TextButton(onClick = {
                        val t = field.text.trim()
                        val nt = if (t.startsWith("-") || t.startsWith("−")) t.drop(1) else "-$t"
                        field = field.copy(text = nt, selection = androidx.compose.ui.text.TextRange(nt.length))
                    }, modifier = Modifier.semantics { contentDescription = "符号を反転" }) { Text("±") }
                },
                modifier = Modifier.focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = { parsed?.let(onOk) }, enabled = parsed != null) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}

@Composable
fun TextInputDialog(title: String, initial: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var field by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = field, onValueChange = { field = it }, singleLine = true,
                modifier = Modifier.focusRequester(focus))
        },
        confirmButton = { TextButton(onClick = { onOk(field.text) }, enabled = field.text.isNotBlank()) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}

package io.github.keigotakishima.handyslicer.core.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Shared controls, laid out like PocketCAD (photo-editor style): a top bar of round buttons and pills,
// a bottom bar of tool tiles as the entry to every function, and ✕ / mode ▾ / ✓ while a tool is open.
// Colors stay Handy Slicer's: neutral tiles with the green accent.

private val TileTop = Color(0xFF383B41)
private val TileBottom = Color(0xFF26282D)
private val Ink = Color(0xFFE4E7EC)
private val Accent = Color(0xFF3FD873)
val Hint = Color(0xFF9AA0A8)

/** Top bar row: 60 dp, round buttons and pills. */
@Composable
fun TopBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth().height(60.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

/** Title (and an optional second line) taking the free space of a [TopBar]. */
@Composable
fun RowScope.TopTitle(title: String, subtitle: String? = null, onClick: (() -> Unit)? = null) {
    Column(
        Modifier.weight(1f)
            .then(if (onClick != null) Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 4.dp),
    ) {
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrEmpty()) Text(subtitle, fontSize = 11.sp, color = Hint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun TopIconButton(text: String, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    Box(
        Modifier.size(40.dp).alpha(if (enabled) 1f else 0.35f).clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = description; role = Role.Button },
        contentAlignment = Alignment.Center,
    ) { Text(text, color = MaterialTheme.colorScheme.onSurface, fontSize = with(LocalDensity.current) { 19.dp.toSp() }) }
}

/** Pill button: grey, green when [primary], outlined when [selected]. */
@Composable
fun TopPill(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    primary: Boolean = false,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val sc = MaterialTheme.colorScheme
    Box(
        modifier.height(40.dp).alpha(if (enabled) 1f else 0.35f).clip(RoundedCornerShape(20.dp))
            .background(if (primary) sc.primary else if (selected) sc.primaryContainer else sc.surfaceVariant)
            .then(if (selected) Modifier.border(1.5.dp, sc.primary, RoundedCornerShape(20.dp)) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { role = Role.Button }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (primary) sc.onPrimary else sc.onSurface, maxLines = 1)
    }
}

/** One function of a [ToolBar]: an icon tile with its name underneath. */
class Tool(
    val id: String,
    val label: String,
    val enabled: Boolean = true,
    val selected: Boolean = false,
    /** Glyph name; the id by default. */
    val icon: String = id,
    val onClick: () -> Unit,
)

/** Bottom bar of tool tiles, seven across the screen (the others are scrolled to). */
@Composable
fun ToolBar(tools: List<Tool>, modifier: Modifier = Modifier, perScreen: Int = 7) {
    BoxWithConstraints(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        val tileW = (maxWidth - 4.dp) / perScreen
        LazyRow(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp)) {
            items(tools, key = { it.id }) { t ->
                ToolTile(t.label, t.icon, t.onClick, enabled = t.enabled, selected = t.selected, width = tileW)
            }
        }
    }
}

@Composable
fun ToolTile(label: String, icon: String, onClick: () -> Unit, enabled: Boolean = true, selected: Boolean = false, width: Dp = 64.dp) {
    val a = if (enabled) 1f else 0.4f
    val side = (width - 10.dp).coerceIn(30.dp, 48.dp)
    val sc = MaterialTheme.colorScheme
    Column(
        Modifier.width(width).clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = label; role = Role.Button }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(side).alpha(a).clip(RoundedCornerShape(side * 0.31f))
                .background(if (selected) Brush.linearGradient(listOf(Color(0xFF1F6B3D), Color(0xFF124226))) else Brush.linearGradient(listOf(TileTop, TileBottom)))
                .border(if (selected) 2.dp else 1.dp, sc.primary.copy(alpha = if (selected) 1f else 0.28f), RoundedCornerShape(side * 0.31f)),
            contentAlignment = Alignment.Center,
        ) { Glyph(icon, side * 28f / 48f) }
        Text(
            label,
            color = (if (selected) sc.primary else sc.onSurface).copy(alpha = 0.9f * a),
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
            fontSize = with(LocalDensity.current) { ((width - 4.dp) / 4.4f).coerceIn(7.dp, 10.dp).toSp() },
            modifier = Modifier.padding(top = 5.dp),
        )
    }
}

/** Round ✕ (cancel) / ✓ (apply) of a tool screen. */
@Composable
fun RoundAction(check: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    val sc = MaterialTheme.colorScheme
    Box(
        Modifier.size(48.dp).alpha(if (enabled) 1f else 0.35f).clip(CircleShape).background(if (check) sc.primary else sc.surfaceVariant)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = if (check) "適用" else "キャンセル"; role = Role.Button },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(22.dp)) {
            val u = size.minDimension / 24f
            val p = Path()
            if (check) { p.moveTo(5f * u, 12.5f * u); p.lineTo(10f * u, 17.5f * u); p.lineTo(19.5f * u, 6.5f * u) }
            else { p.moveTo(6f * u, 6f * u); p.lineTo(18f * u, 18f * u); p.moveTo(18f * u, 6f * u); p.lineTo(6f * u, 18f * u) }
            drawPath(p, if (check) sc.onPrimary else sc.onSurfaceVariant, style = Stroke(2.4f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** "X 位置  120.0 mm ▾": what is being changed; opens the list of modes. */
@Composable
fun ActionPill(label: String, value: String, onClick: () -> Unit) {
    val sc = MaterialTheme.colorScheme
    Row(
        Modifier.clip(RoundedCornerShape(23.dp)).background(sc.surfaceVariant).clickable(onClick = onClick)
            .semantics { contentDescription = "モードを選ぶ ($label)"; role = Role.Button }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(14.dp)) {
            val u = size.minDimension / 14f
            for (i in 0..2) {
                val y = (3f + i * 4f) * u
                drawLine(sc.onSurfaceVariant, Offset(1f * u, y), Offset(13f * u, y), 1.6f * u, StrokeCap.Round)
            }
        }
        Text(label, style = MaterialTheme.typography.labelLarge, color = sc.onSurface, maxLines = 1, modifier = Modifier.padding(start = 10.dp))
        if (value.isNotEmpty()) {
            Text(value, style = MaterialTheme.typography.labelLarge, color = sc.primary, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
        }
    }
}

/** Small grey pill for secondary actions inside a panel. */
@Composable
fun SmallButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    danger: Boolean = false,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val sc = MaterialTheme.colorScheme
    Box(
        modifier.height(36.dp).alpha(if (enabled) 1f else 0.35f).clip(RoundedCornerShape(18.dp))
            .background(if (selected) sc.primaryContainer else sc.surfaceVariant)
            .then(if (selected) Modifier.border(1.dp, sc.primary, RoundedCornerShape(18.dp)) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { role = Role.Button }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 13.sp, color = if (danger) sc.error else sc.onSurface, maxLines = 1)
    }
}

/** A button that repeats while held. */
@Composable
fun RepeatButton(text: String, description: String, onStep: () -> Unit, modifier: Modifier = Modifier) {
    val step by rememberUpdatedState(onStep)
    val scope = rememberCoroutineScope()
    Box(
        modifier.clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics { contentDescription = description; role = Role.Button }
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    step()
                    val job = scope.launch {
                        delay(400)
                        while (true) { step(); delay(70) }
                    }
                    tryAwaitRelease()
                    job.cancel()
                })
            },
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 22.sp, color = MaterialTheme.colorScheme.onSurface) }
}

/** The value of a tool, tap to type it. */
@Composable
fun ValueBox(text: String, description: String, modifier: Modifier, height: Dp = 44.dp, onClick: () -> Unit) {
    Box(
        modifier.height(height).clip(RoundedCornerShape(10.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
}

/**
 * A ruler dragged sideways: every [stepDp] of finger travel is one step.
 * [onSteps] gets the steps since the drag started; [onStart] / [onEnd] bracket one drag (one undo step).
 */
@Composable
fun Dial(
    description: String,
    onStart: () -> Unit,
    onSteps: (Int) -> Unit,
    onEnd: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 48.dp,
    stepDp: Dp = 9.dp,
) {
    val start by rememberUpdatedState(onStart)
    val steps by rememberUpdatedState(onSteps)
    val end by rememberUpdatedState(onEnd)
    var offset by remember { mutableFloatStateOf(0f) }
    val stepPx = with(LocalDensity.current) { stepDp.toPx() }
    val sc = MaterialTheme.colorScheme
    Canvas(
        modifier.height(height).clip(RoundedCornerShape(10.dp)).background(sc.surfaceVariant)
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                var total = 0f
                var last = 0
                detectHorizontalDragGestures(
                    onDragStart = { total = 0f; last = 0; start() },
                    onDragEnd = { end() },
                    onDragCancel = { end() },
                    onHorizontalDrag = { ch, d ->
                        ch.consume()
                        total += d
                        offset += d
                        val n = (total / stepPx).toInt()
                        if (n != last) { last = n; steps(n) }
                    },
                )
            },
    ) {
        val mid = size.width / 2
        val shift = offset % (stepPx * 5)
        var x = mid + shift - stepPx * 5 * 40
        var k = 0
        while (x < size.width + stepPx) {
            if (x > -stepPx) {
                val big = k % 5 == 0
                val h = if (big) size.height * 0.5f else size.height * 0.28f
                drawLine(Ink.copy(alpha = if (big) 0.55f else 0.3f), Offset(x, (size.height - h) / 2), Offset(x, (size.height + h) / 2), 1.5f)
            }
            x += stepPx
            k++
        }
        drawLine(Accent, Offset(mid, 4f), Offset(mid, size.height - 4f), 4f, StrokeCap.Round)
    }
}

/**
 * − [value] + and the dial in one row, for one value of a tool.
 * [onStep] changes the value by n steps (+/− buttons and the dial).
 */
@Composable
fun ValueRow(
    label: String,
    valueText: String,
    onStep: (Int) -> Unit,
    onType: () -> Unit,
    onDialStart: () -> Unit = {},
    onDialSteps: (Int) -> Unit,
    onDialEnd: () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        RepeatButton("−", "$label を減らす", { onStep(-1) }, Modifier.size(44.dp))
        ValueBox(valueText, "$label の値", Modifier.width(96.dp), onClick = onType)
        RepeatButton("+", "$label を増やす", { onStep(1) }, Modifier.size(44.dp))
        Dial("$label の目盛り", onDialStart, onDialSteps, onDialEnd, Modifier.weight(1f))
    }
}

/** ✕   [mode ▾]   ✓ at the bottom of a tool screen. */
@Composable
fun ToolActions(onCancel: () -> Unit, onApply: () -> Unit, applyEnabled: Boolean = true, middle: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundAction(check = false, onClick = onCancel)
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { middle() }
        RoundAction(check = true, onClick = onApply, enabled = applyEnabled)
    }
}

/** Dialog to type a number. */
@Composable
fun NumberDialog(title: String, initial: String, onDismiss: () -> Unit, onOk: (Double) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val v = text.replace(',', '.').toDoubleOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                text, { text = it }, singleLine = true, isError = v == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        },
        confirmButton = { TextButton(enabled = v != null, onClick = { v?.let(onOk) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}

/** Short message chip shown over the view. */
@Composable
fun HintChip(text: String, modifier: Modifier = Modifier, warning: Boolean = false) {
    Text(
        text,
        modifier.padding(10.dp)
            .background(if (warning) Color(0xCC8A5A00) else MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 7.dp),
        fontSize = 13.sp,
        color = if (warning) Color.White else MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
fun Glyph(id: String, size: Dp = 28.dp) {
    Canvas(Modifier.size(size)) { drawGlyph(id, Ink, Accent) }
}

/** "X 位置  120.5 mm" at the top of the view while a tool is open: the value being changed, large. */
@Composable
fun ValuePill(label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        modifier.padding(8.dp).clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f))
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 13.sp, color = Hint)
        Text(value, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 10.dp))
    }
}

/**
 * The values of a tool along the right edge of the view: tap a name, or swipe up/down on the strip,
 * to pick which value the dial changes.
 */
@Composable
fun ModeStrip(modes: List<Pair<String, String>>, active: String, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val pick by rememberUpdatedState(onPick)
    val current by rememberUpdatedState(active)
    val list by rememberUpdatedState(modes)
    val stepPx = with(LocalDensity.current) { 28.dp.toPx() }
    val sc = MaterialTheme.colorScheme
    Column(
        modifier.width(84.dp).clip(RoundedCornerShape(12.dp)).background(sc.surface.copy(alpha = 0.85f))
            .semantics { contentDescription = "モード切替 (上下にスワイプ)" }
            .pointerInput(Unit) {
                var dy = 0f
                var startIndex = 0
                detectVerticalDragGestures(
                    onDragStart = { dy = 0f; startIndex = list.indexOfFirst { it.first == current }.coerceAtLeast(0) },
                    onVerticalDrag = { ch, d ->
                        ch.consume()
                        dy += d
                        val i = (startIndex + (dy / stepPx).toInt()).coerceIn(0, list.size - 1)
                        if (list[i].first != current) pick(list[i].first)
                    },
                )
            }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("▲", fontSize = 10.sp, color = Hint)
        for ((key, label) in modes) {
            val on = key == active
            Text(
                label, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                color = if (on) sc.onPrimary else sc.onSurface.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 1.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (on) sc.primary else Color.Transparent)
                    .clickable { pick(key) }
                    .padding(horizontal = 4.dp, vertical = 5.dp),
            )
        }
        Text("▼", fontSize = 10.sp, color = Hint)
    }
}

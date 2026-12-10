package dev.pocketcad.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.pocketcad.model.ParamKind
import dev.pocketcad.model.fmt
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 1.41: the resolutions of a dial, coarse first; a swipe up goes to the next finer one, down to the coarser.
 * The coarsest goes on whole steps (5.55 → 6, 7 … or 5, 4 …); the finer ones go from where the value is
 * (5.55 → 5.65, 5.75 … in 0.1 mm, 5.56, 5.57 … in 0.01 mm).
 */
object DialMath {
    fun steps(kind: ParamKind): List<Double> = when (kind) {
        ParamKind.LENGTH -> listOf(1.0, 0.1, 0.01)
        ParamKind.ANGLE -> listOf(5.0, 1.0, 0.1)
        ParamKind.COUNT -> listOf(1.0)
    }

    /** Colour of each resolution (coarse → fine): blue, green, orange. */
    val colors = listOf(Color(0xFF64B5F6), Color(0xFF81C784), Color(0xFFFFB74D))

    /** The value [n] whole steps of resolution [level] from [v0] (n > 0: up, n < 0: down). */
    fun target(v0: Double, kind: ParamKind, level: Int, n: Int): Double {
        val st = steps(kind)
        val c = st[level.coerceIn(0, st.lastIndex)]
        if (n == 0) return v0
        if (level > 0) return v0 + n * c
        // coarse: on whole steps
        val q = v0 / c
        val base = if (n > 0) floor(q + 1e-9) else ceil(q - 1e-9)
        return (base + n) * c
    }
}

/**
 * A scale scrubbed sideways like the playback position of a video. A swipe up or down changes its resolution
 * (1 mm / 0.1 mm / 0.01 mm, each in its own colour, see [DialMath]); the value always goes on from what it
 * shows and stops where the finger lifts. One sideways swipe is one undo step, and the part is rebuilt while
 * it moves.
 *
 * [onSteps] gets how far (mm, ° or count) the value is from where the swipe started.
 */
@Composable
fun Dial(
    key: String, value: Double, kind: ParamKind, description: String,
    onStart: (String) -> Boolean, onSteps: (Double) -> Unit, onEnd: () -> Unit,
    modifier: Modifier = Modifier, height: androidx.compose.ui.unit.Dp = 58.dp,
) {
    val density = LocalDensity.current
    val steps = DialMath.steps(kind)
    // finger travel of one step: whole steps a little wider than the fine ones
    val tickPxs = steps.indices.map { i -> with(density) { (if (kind == ParamKind.COUNT) 26.dp else if (i == 0) 22.dp else 14.dp).toPx() } }
    val levelPx = with(density) { 26.dp.toPx() }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current

    // the resolution stays as it was set (also for the next value)
    var level by remember(kind) { mutableIntStateOf(0) }
    var active by remember(key) { mutableStateOf(false) }
    var v0 by remember(key) { mutableDoubleStateOf(value) }
    // finger travel (px) this swipe, and the steps sent
    var travel by remember(key) { mutableFloatStateOf(0f) }
    var sent by remember(key) { mutableIntStateOf(0) }
    val latestKey by rememberUpdatedState(key)
    val latestSteps by rememberUpdatedState(onSteps)
    val latestStart by rememberUpdatedState(onStart)
    val latestEnd by rememberUpdatedState(onEnd)
    val latestValue by rememberUpdatedState(value)

    fun startH() {
        travel = 0f; sent = 0
        v0 = latestValue
        active = latestStart(latestKey)
    }
    fun moveH(dx: Float) {
        if (!active) return
        travel += dx
        val s = -travel / tickPxs[level]
        val n = if (level == 0) (if (s >= 0) floor(s) else ceil(s)).toInt() else s.roundToInt()
        if (n != sent) {
            sent = n
            latestSteps(DialMath.target(v0, kind, level, n) - v0)
        }
    }
    fun endH() {
        if (active) { active = false; latestEnd() }
        travel = 0f; sent = 0
    }

    val sc = MaterialTheme.colorScheme
    val tickColor = sc.onSurfaceVariant
    val accent = DialMath.colors[level.coerceIn(0, DialMath.colors.lastIndex)]
    val labelPaint = remember {
        android.graphics.Paint().apply { isAntiAlias = true; textAlign = android.graphics.Paint.Align.CENTER }
    }
    labelPaint.textSize = with(density) { 11.dp.toPx() }
    labelPaint.color = tickColor.toArgb()
    val modePaint = remember { android.graphics.Paint().apply { isAntiAlias = true; isFakeBoldText = true } }
    modePaint.textSize = with(density) { 11.dp.toPx() }
    val unitText = when (kind) { ParamKind.LENGTH -> " mm"; ParamKind.ANGLE -> "°"; ParamKind.COUNT -> "" }
    val stepName = fmt(steps[level], 2) + unitText
    Canvas(
        modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(12.dp))
            .background(sc.surfaceVariant).background(accent.copy(alpha = 0.10f))
            .semantics { contentDescription = description; stateDescription = "$stepName 単位" }
            .pointerInput(kind, key) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val slop = viewConfiguration.touchSlop
                    // 0: not decided yet, 1: sideways (the value), 2: up / down (the resolution)
                    var axis = 0
                    var tot = Offset.Zero
                    var vAcc = 0f
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        val d = ch.positionChange()
                        when (axis) {
                            0 -> {
                                tot += d
                                if (tot.getDistance() > slop) {
                                    axis = if (abs(tot.x) >= abs(tot.y)) 1 else 2
                                    if (axis == 1) startH()
                                }
                            }
                            1 -> moveH(d.x)
                            else -> {
                                vAcc += d.y
                                // up: finer, down: coarser; one step per bit of travel
                                while (abs(vAcc) >= levelPx) {
                                    val nl = (level + if (vAcc < 0) 1 else -1).coerceIn(0, steps.lastIndex)
                                    vAcc -= if (vAcc < 0) -levelPx else levelPx
                                    if (nl != level) {
                                        level = nl
                                        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                    }
                                }
                            }
                        }
                        if (axis != 0) ch.consume()
                    }
                    if (axis == 1) endH()
                }
            },
    ) {
        val cx = size.width / 2
        val tUnit = steps[level]
        val tPx = tickPxs[level]
        // the scale shows the value plus the part of a step the finger has moved beyond it
        val extra = if (active) (-travel / tPx - sent).toDouble().let { if (level == 0) 0.0 else it } else 0.0
        val r = ((value / tUnit) + extra).toFloat() * tPx
        val major = if (kind == ParamKind.COUNT) 5 else 10
        val k0 = floor((r - cx) / tPx).toInt() - 1
        val k1 = ceil((r + cx) / tPx).toInt() + 1
        for (k in k0..k1) {
            val x = cx + k * tPx - r
            val big = Math.floorMod(k, major) == 0
            val half = !big && kind != ParamKind.COUNT && Math.floorMod(k, 5) == 0
            val h = (when { big -> 22.dp.toPx(); half -> 14.dp.toPx(); else -> 9.dp.toPx() }) * (height.value / 58f).coerceAtMost(1f)
            drawLine(tickColor.copy(alpha = if (big) 0.95f else 0.55f), Offset(x, 6.dp.toPx()), Offset(x, 6.dp.toPx() + h),
                if (big) 2.dp.toPx() else 1.dp.toPx())
            if (big) drawContext.canvas.nativeCanvas.drawText(fmt(k * tUnit, 2), x, size.height - 8.dp.toPx(), labelPaint)
        }
        // centre line = the value, in the colour of the resolution
        drawLine(accent, Offset(cx, 2.dp.toPx()), Offset(cx, size.height - 22.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
        // fade at both ends
        val w = 40.dp.toPx()
        for (i in 0 until 8) {
            val c = sc.surfaceVariant.copy(alpha = 0.9f * (8 - i) / 8f)
            drawRect(c, Offset(i * w / 8, 0f), androidx.compose.ui.geometry.Size(w / 8 + 1f, size.height))
            drawRect(c, Offset(size.width - (i + 1) * w / 8, 0f), androidx.compose.ui.geometry.Size(w / 8 + 1f, size.height))
        }
        // the resolution, top left in its colour, and how many there are (● ○ ○), top right
        modePaint.color = accent.toArgb()
        modePaint.textAlign = android.graphics.Paint.Align.LEFT
        drawContext.canvas.nativeCanvas.drawText(stepName, 8.dp.toPx(), 14.dp.toPx(), modePaint)
        if (steps.size > 1) {
            for (i in steps.indices) {
                val c = DialMath.colors[i]
                val px = size.width - 10.dp.toPx() - (steps.lastIndex - i) * 10.dp.toPx()
                if (i == level) drawCircle(c, 3.5.dp.toPx(), Offset(px, 10.dp.toPx()))
                else drawCircle(c.copy(alpha = 0.6f), 3.dp.toPx(), Offset(px, 10.dp.toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            }
        }
    }
}

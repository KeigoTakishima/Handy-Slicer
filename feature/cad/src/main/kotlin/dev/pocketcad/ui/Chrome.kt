package dev.pocketcad.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Photo-editor style controls (after PicForger): icon tiles in a bottom bar, round ✕ / ✓, pill buttons.
val TileTop = Color(0xFF383B41)
val TileBottom = Color(0xFF26282D)
val TileEdge = Color(0xFF3FD873)
private val Ink = Color(0xFFE4E7EC)
private val Accent = Color(0xFF3FD873)

/** A tool as an icon tile (navy like the app icon) with its name underneath. */
@Composable
fun ToolTile(label: String, icon: String, onClick: () -> Unit, enabled: Boolean = true, selected: Boolean = false,
             width: androidx.compose.ui.unit.Dp = 64.dp) {
    val a = if (enabled) 1f else 0.4f
    // the icon follows the tile's width, so a narrow screen keeps a gap between the tiles
    val side = (width - 10.dp).coerceIn(30.dp, 48.dp)
    Column(
        Modifier.width(width).clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = label; role = Role.Button }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(side).alpha(a).clip(RoundedCornerShape(side * 0.31f))
                .background(Brush.linearGradient(listOf(TileTop, TileBottom)))
                .border(if (selected) 2.dp else 1.dp, TileEdge.copy(alpha = if (selected) 1f else 0.35f), RoundedCornerShape(side * 0.31f)),
            contentAlignment = Alignment.Center,
        ) { ToolGlyph(icon, side * 28f / 48f) }
        Text(
            label, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f * a),
            textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
            // in dp so six characters always fit on one line, whatever the system font size
            // and narrower on a narrow tile, so four characters keep a gap to the next label
            fontSize = with(LocalDensity.current) { ((width - 4.dp) / 4.4f).coerceIn(7.dp, 10.dp).toSp() },
            modifier = Modifier.padding(top = 5.dp),
        )
    }
}

/**
 * A sketch tool as a small icon tile (the same navy tile as [ToolTile], smaller so all the tools fit in one row)
 * with its short name underneath.
 */
@Composable
fun SketchTile(label: String, icon: String, description: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val sc = MaterialTheme.colorScheme
    Column(
        modifier.clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .semantics { contentDescription = description; role = Role.Button; this.selected = selected }
            .padding(vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // as wide as its share of the row (the row is filled), a little apart from the next
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 1.5.dp).height(38.dp).clip(RoundedCornerShape(10.dp))
                .background(if (selected) Brush.linearGradient(listOf(Color(0xFF2E9E58), Color(0xFF1D6B3B)))
                    else Brush.linearGradient(listOf(TileTop, TileBottom)))
                .border(if (selected) 2.dp else 1.dp, TileEdge.copy(alpha = if (selected) 1f else 0.35f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) { ToolGlyph(icon, 24.dp) }
        Text(
            label, color = if (selected) sc.primary else sc.onSurface.copy(alpha = 0.85f),
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
            fontSize = with(LocalDensity.current) { 9.5.dp.toSp() },
            modifier = Modifier.padding(top = 3.dp),
        )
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

/** Pill button of the top bar: grey, blue when [primary], outlined when [selected]. */
@Composable
fun TopPill(text: String, onClick: () -> Unit, enabled: Boolean = true, primary: Boolean = false, selected: Boolean = false,
            description: String? = null) {
    val sc = MaterialTheme.colorScheme
    Box(
        Modifier.height(40.dp).then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier).alpha(if (enabled) 1f else 0.35f).clip(RoundedCornerShape(20.dp))
            .background(if (primary) sc.primary else if (selected) sc.primaryContainer else sc.surfaceVariant)
            .then(if (selected) Modifier.border(1.5.dp, sc.primary, RoundedCornerShape(20.dp)) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (primary) sc.onPrimary else sc.onSurface)
    }
}

/** Round ✕ (cancel) / ✓ (apply) of the tool screen. */
@Composable
fun RoundAction(check: Boolean, onClick: () -> Unit) {
    val sc = MaterialTheme.colorScheme
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(if (check) sc.primary else sc.surfaceVariant)
            .clickable(onClick = onClick)
            .semantics { contentDescription = if (check) "適用" else "キャンセル"; role = Role.Button },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(22.dp)) {
            val u = size.minDimension / 24f
            val p = Path()
            if (check) { p.moveTo(5f * u, 12.5f * u); p.lineTo(10f * u, 17.5f * u); p.lineTo(19.5f * u, 6.5f * u) }
            else { p.moveTo(6f * u, 6f * u); p.lineTo(18f * u, 18f * u); p.moveTo(18f * u, 6f * u); p.lineTo(6f * u, 18f * u) }
            drawPath(p, if (check) sc.onPrimary else sc.onSurfaceVariant,
                style = Stroke(2.4f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** "幅 40 mm ▾": what is being changed; opens the list of modes. */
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
        Text(label, style = MaterialTheme.typography.labelLarge, color = sc.onSurface, maxLines = 1,
            modifier = Modifier.padding(start = 10.dp))
        if (value.isNotEmpty()) {
            Text(value, style = MaterialTheme.typography.labelLarge, color = sc.primary, maxLines = 1,
                modifier = Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
fun ToolGlyph(id: String, size: Dp = 28.dp) {
    Canvas(Modifier.size(size)) { drawGlyph(id) }
}

private fun DrawScope.drawGlyph(id: String) {
    val u = size.minDimension / 24f
    fun o(x: Float, y: Float) = Offset(x * u, y * u)
    val line = Stroke(1.7f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun path(block: Path.() -> Unit) = Path().apply(block)
    fun Path.m(x: Float, y: Float) = moveTo(x * u, y * u)
    fun Path.l(x: Float, y: Float) = lineTo(x * u, y * u)
    fun oval(x0: Float, y0: Float, x1: Float, y1: Float, c: Color = Ink) =
        drawOval(c, o(x0, y0), Size((x1 - x0) * u, (y1 - y0) * u), style = line)
    fun rect(x0: Float, y0: Float, x1: Float, y1: Float, c: Color = Ink, r: Float = 1.5f) =
        drawRoundRect(c, o(x0, y0), Size((x1 - x0) * u, (y1 - y0) * u), CornerRadius(r * u), style = line)
    when (id) {
        "sketch" -> {
            rect(3f, 9f, 16f, 20f)
            drawPath(path { m(10f, 15f); l(19f, 4f); l(21.5f, 6.5f); l(12.5f, 17.5f); l(9.5f, 18f); close() }, Accent, style = line)
        }
        "revolve" -> {
            drawPath(path { m(12f, 2f); l(12f, 22f) }, Ink, style = line)
            drawArc(Accent, 200f, 280f, false, o(4f, 8f), Size(16f * u, 8f * u), style = line)
            drawPath(path { m(17.5f, 7.2f); l(20.5f, 8.6f); l(18f, 11f) }, Accent, style = line)
        }
        "sweep" -> {
            // a round section following a bent path
            drawPath(path { m(3f, 20f); l(10f, 20f); quadraticTo(17f * u, 20f * u, 17f * u, 13f * u); l(17f, 5f) }, Accent, style = line)
            oval(1f, 17f, 5f, 23f)
            oval(14f, 3f, 20f, 7f)
        }
        "extrude" -> {
            drawPath(path { m(4f, 17f); l(9f, 14f); l(20f, 14f); l(15f, 17f); close(); m(4f, 17f); l(4f, 20f); l(15f, 20f); l(20f, 17f); l(20f, 14f); m(15f, 17f); l(15f, 20f) }, Ink, style = line)
            drawPath(path { m(12f, 11f); l(12f, 3f); m(9f, 6f); l(12f, 3f); l(15f, 6f) }, Accent, style = line)
        }
        "hole" -> {
            drawPath(path { m(3f, 9f); l(9f, 4f); l(21f, 4f); l(15f, 9f); close(); m(3f, 9f); l(3f, 20f); l(15f, 20f); l(15f, 9f); m(15f, 20f); l(21f, 15f); l(21f, 4f) }, Ink, style = line)
            oval(8f, 5.2f, 15f, 7.8f, Accent)
        }
        "box" -> drawPath(path { m(3f, 9f); l(9f, 4f); l(21f, 4f); l(15f, 9f); close(); m(3f, 9f); l(3f, 20f); l(15f, 20f); l(15f, 9f); m(15f, 20f); l(21f, 15f); l(21f, 4f) }, Ink, style = line)
        "cut", "cut_circle" -> { rect(3f, 3f, 21f, 21f); drawCircle(Accent, 4.5f * u, o(12f, 12f), style = line) }
        "cut_rect" -> { rect(3f, 3f, 21f, 21f); rect(8f, 8f, 16f, 16f, Accent, 0.5f) }
        "cylinder" -> {
            oval(5f, 3f, 19f, 8f)
            drawPath(path { m(5f, 5.5f); l(5f, 18.5f); m(19f, 5.5f); l(19f, 18.5f) }, Ink, style = line)
            drawArc(Ink, 0f, 180f, false, o(5f, 16f), Size(14f * u, 5f * u), style = line)
        }
        "tube" -> {
            oval(4f, 3f, 20f, 8.5f); oval(8.5f, 4.4f, 15.5f, 7.1f, Accent)
            drawPath(path { m(4f, 5.75f); l(4f, 18.25f); m(20f, 5.75f); l(20f, 18.25f) }, Ink, style = line)
            drawArc(Ink, 0f, 180f, false, o(4f, 15.5f), Size(16f * u, 5.5f * u), style = line)
        }
        "cone" -> {
            drawPath(path { m(5f, 18f); l(12f, 3f); l(19f, 18f) }, Ink, style = line)
            oval(5f, 15.5f, 19f, 20.5f, Accent)
        }
        "polygon" -> drawPath(path {
            for (k in 0..5) {
                val a = Math.toRadians(60.0 * k).toFloat()
                val x = 12f + 9f * kotlin.math.cos(a); val y = 12f + 9f * kotlin.math.sin(a)
                if (k == 0) m(x, y) else l(x, y)
            }
            close()
        }, Ink, style = line)
        "slot" -> { rect(3f, 7.5f, 21f, 16.5f, Ink, 4.5f); drawCircle(Accent, 1.2f * u, o(7.5f, 12f)); drawCircle(Accent, 1.2f * u, o(16.5f, 12f)) }
        "sphere" -> { drawCircle(Ink, 8.5f * u, o(12f, 12f), style = line); oval(3.5f, 9.5f, 20.5f, 14.5f, Accent) }
        "torus" -> { oval(2.5f, 6.5f, 21.5f, 17.5f); oval(8.5f, 10.3f, 15.5f, 13.7f, Accent) }
        "fillet" -> {
            drawPath(path { m(5f, 20f); l(5f, 13f) }, Ink, style = line)
            drawPath(path { m(5f, 13f); quadraticTo(5f * u, 5f * u, 13f * u, 5f * u) }, Accent, style = line)
            drawPath(path { m(13f, 5f); l(20f, 5f) }, Ink, style = line)
        }
        "chamfer" -> {
            drawPath(path { m(5f, 20f); l(5f, 12f); m(12f, 5f); l(20f, 5f) }, Ink, style = line)
            drawPath(path { m(5f, 12f); l(12f, 5f) }, Accent, style = line)
        }
        "pattern" -> {
            rect(3f, 3f, 10f, 10f)
            rect(14f, 3f, 21f, 10f, Accent); rect(3f, 14f, 10f, 21f, Accent); rect(14f, 14f, 21f, 21f, Accent)
        }
        "measure" -> {
            // a ruler with its ticks
            drawPath(path { m(3f, 15f); l(15f, 3f); l(21f, 9f); l(9f, 21f); close() }, Ink, style = line)
            drawPath(path { m(6.5f, 11.5f); l(8.5f, 13.5f); m(9.5f, 8.5f); l(12.5f, 11.5f); m(12.5f, 5.5f); l(14.5f, 7.5f) }, Accent, style = line)
        }
        "import" -> {
            drawPath(path { m(5f, 3f); l(14f, 3f); l(19f, 8f); l(19f, 21f); l(5f, 21f); close(); m(14f, 3f); l(14f, 8f); l(19f, 8f) }, Ink, style = line)
            drawPath(path { m(12f, 10f); l(12f, 18f); m(8.5f, 14.5f); l(12f, 18f); l(15.5f, 14.5f) }, Accent, style = line)
        }
        "shell" -> {
            drawPath(path { m(3f, 6f); l(3f, 20f); l(21f, 20f); l(21f, 6f) }, Ink, style = line)
            drawPath(path { m(7f, 6f); l(7f, 16f); l(17f, 16f); l(17f, 6f) }, Accent, style = line)
        }
        // ---- sketch tools
        "sk_line" -> {
            drawLine(Ink, o(5f, 19f), o(19f, 5f), 1.7f * u, StrokeCap.Round)
            drawCircle(Accent, 2f * u, o(5f, 19f)); drawCircle(Accent, 2f * u, o(19f, 5f))
        }
        "sk_rect" -> {
            rect(4f, 6f, 20f, 18f, Ink, 0.3f)
            drawCircle(Accent, 2f * u, o(4f, 6f)); drawCircle(Accent, 2f * u, o(20f, 18f))
        }
        "sk_text" -> {
            // a letter A with its bar
            drawPath(path { m(5f, 20f); l(12f, 4f); l(19f, 20f) }, Ink, style = line)
            drawLine(Accent, o(8.2f, 14f), o(15.8f, 14f), 1.7f * u, StrokeCap.Round)
        }
        "sk_circle" -> {
            drawCircle(Ink, 8f * u, o(12f, 12f), style = line)
            drawLine(Accent, o(12f, 12f), o(17.7f, 6.3f), 1.4f * u, StrokeCap.Round)
            drawCircle(Accent, 1.9f * u, o(12f, 12f))
        }
        "sk_arc" -> {
            // through (4, 17), (12, 7), (20, 17)
            drawArc(Ink, 167.3f, 205.4f, false, o(3.8f, 7f), Size(16.4f * u, 16.4f * u), style = line)
            for (p in listOf(o(4f, 17f), o(12f, 7f), o(20f, 17f))) drawCircle(Accent, 1.9f * u, p)
        }
        "sk_select" -> drawPath(path { m(7f, 3f); l(7f, 19f); l(10.8f, 15.4f); l(13.6f, 21f); l(16f, 19.8f); l(13.2f, 14.3f); l(18.5f, 14.3f); close() }, Ink, style = line)
        "sk_trim" -> {
            drawPath(path { m(3f, 12f); l(8f, 12f); m(16f, 12f); l(21f, 12f); m(8f, 5f); l(8f, 19f); m(16f, 5f); l(16f, 19f) }, Ink, style = line)
            drawPath(path { m(10f, 9.5f); l(14f, 14.5f); m(14f, 9.5f); l(10f, 14.5f) }, Accent, style = line)
        }
        "sk_dim" -> {
            drawPath(path { m(4f, 6f); l(4f, 18f); m(20f, 6f); l(20f, 18f) }, Ink, style = line)
            drawPath(path { m(4.5f, 12f); l(19.5f, 12f); m(7.5f, 9.5f); l(4.5f, 12f); l(7.5f, 14.5f); m(16.5f, 9.5f); l(19.5f, 12f); l(16.5f, 14.5f) }, Accent, style = line)
        }
        "sk_constrain" -> {
            rect(5f, 11f, 19f, 21f, Ink, 2f)
            drawPath(path { m(8f, 11f); l(8f, 8f); cubicTo(8f * u, 2.5f * u, 16f * u, 2.5f * u, 16f * u, 8f * u); l(16f, 11f) }, Accent, style = line)
            drawCircle(Accent, 1.6f * u, o(12f, 16f))
        }
        "sk_profile" -> {
            val p = path { m(4f, 18f); l(4f, 8f); l(11f, 4f); l(20f, 8f); l(20f, 18f); close() }
            drawPath(p, Accent.copy(alpha = 0.45f))
            drawPath(p, Ink, style = line)
        }
        // ---- constraints
        "con_coincident" -> {
            drawPath(path { m(3f, 19f); l(12f, 12f); l(21f, 17f) }, Ink, style = line)
            drawCircle(Accent, 2.8f * u, o(12f, 12f))
        }
        "con_horiz" -> {
            drawLine(Accent, o(4f, 12f), o(20f, 12f), 2f * u, StrokeCap.Round)
            drawCircle(Ink, 1.8f * u, o(4f, 12f)); drawCircle(Ink, 1.8f * u, o(20f, 12f))
        }
        "con_vert" -> {
            drawLine(Accent, o(12f, 4f), o(12f, 20f), 2f * u, StrokeCap.Round)
            drawCircle(Ink, 1.8f * u, o(12f, 4f)); drawCircle(Ink, 1.8f * u, o(12f, 20f))
        }
        "con_parallel" -> drawPath(path { m(4f, 17f); l(12f, 4f); m(12f, 20f); l(20f, 7f) }, Accent, style = Stroke(2f * u, cap = StrokeCap.Round))
        "con_perp" -> {
            drawPath(path { m(4f, 19f); l(20f, 19f); m(12f, 19f); l(12f, 4f) }, Ink, style = line)
            drawPath(path { m(12f, 15f); l(16f, 15f); l(16f, 19f) }, Accent, style = line)
        }
        "con_tangent" -> {
            drawCircle(Ink, 6.5f * u, o(12f, 14f), style = line)
            drawLine(Accent, o(3f, 7.5f), o(21f, 7.5f), 2f * u, StrokeCap.Round)
        }
        "con_concentric" -> {
            drawCircle(Ink, 8.5f * u, o(12f, 12f), style = line)
            drawCircle(Accent, 4.5f * u, o(12f, 12f), style = line)
            drawCircle(Accent, 1.3f * u, o(12f, 12f))
        }
        "con_equal" -> {
            drawPath(path { m(4f, 8f); l(20f, 8f); m(4f, 16f); l(20f, 16f) }, Ink, style = line)
            drawPath(path { m(11f, 5.5f); l(11f, 10.5f); m(13f, 5.5f); l(13f, 10.5f); m(11f, 13.5f); l(11f, 18.5f); m(13f, 13.5f); l(13f, 18.5f) }, Accent, style = Stroke(1.4f * u, cap = StrokeCap.Round))
        }
        "tree" -> for (k in 0..2) {
            val y = 6f + 6f * k
            drawCircle(Accent, 1.4f * u, o(5f, y))
            drawLine(Ink, o(9f, y), o(20f, y), 1.7f * u, StrokeCap.Round)
        }
    }
}

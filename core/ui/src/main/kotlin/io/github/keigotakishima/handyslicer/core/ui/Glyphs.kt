package io.github.keigotakishima.handyslicer.core.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.cos
import kotlin.math.sin

/** Line icons on a 24-unit grid: [ink] for the shape, [accent] for what the tool does to it. */
internal fun DrawScope.drawGlyph(id: String, ink: Color, accent: Color) {
    val u = size.minDimension / 24f
    fun o(x: Float, y: Float) = Offset(x * u, y * u)
    val line = Stroke(1.7f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun path(block: Path.() -> Unit) = Path().apply(block)
    fun Path.m(x: Float, y: Float) = moveTo(x * u, y * u)
    fun Path.l(x: Float, y: Float) = lineTo(x * u, y * u)
    fun rect(x0: Float, y0: Float, x1: Float, y1: Float, c: Color = ink, r: Float = 1.5f) =
        drawRoundRect(c, o(x0, y0), Size((x1 - x0) * u, (y1 - y0) * u), CornerRadius(r * u), style = line)
    fun ln(x0: Float, y0: Float, x1: Float, y1: Float, c: Color = ink) = drawLine(c, o(x0, y0), o(x1, y1), 1.7f * u, StrokeCap.Round)
    fun cube(c: Color = ink) = drawPath(path {
        m(4f, 9f); l(9f, 5f); l(20f, 5f); l(15f, 9f); close()
        m(4f, 9f); l(4f, 20f); l(15f, 20f); l(15f, 9f); m(15f, 20f); l(20f, 16f); l(20f, 5f)
    }, c, style = line)
    when (id) {
        // ---- plate editor
        "add" -> {
            drawPath(path { m(5f, 3f); l(14f, 3f); l(19f, 8f); l(19f, 21f); l(5f, 21f); close(); m(14f, 3f); l(14f, 8f); l(19f, 8f) }, ink, style = line)
            ln(12f, 11f, 12f, 18f, accent); ln(8.5f, 14.5f, 15.5f, 14.5f, accent)
        }
        "move" -> {
            ln(12f, 3f, 12f, 21f); ln(3f, 12f, 21f, 12f)
            drawPath(path {
                m(9f, 6f); l(12f, 3f); l(15f, 6f); m(9f, 18f); l(12f, 21f); l(15f, 18f)
                m(6f, 9f); l(3f, 12f); l(6f, 15f); m(18f, 9f); l(21f, 12f); l(18f, 15f)
            }, accent, style = line)
        }
        "rotate" -> {
            drawArc(ink, 40f, 290f, false, o(4f, 4f), Size(16f * u, 16f * u), style = line)
            drawPath(path { m(20f, 4.5f); l(18.6f, 9.3f); l(14f, 7.8f) }, accent, style = line)
        }
        "scale" -> {
            rect(3f, 11f, 13f, 21f)
            rect(3f, 3f, 21f, 21f, ink.copy(alpha = 0.45f))
            drawPath(path { m(11f, 13f); l(19f, 5f); m(14f, 5f); l(19f, 5f); l(19f, 10f) }, accent, style = line)
        }
        "layface" -> {
            drawPath(path { m(6f, 15f); l(12f, 5f); l(18f, 15f); close() }, ink, style = line)
            ln(3f, 19.5f, 21f, 19.5f, accent)
            drawPath(path { m(12f, 15.5f); l(12f, 18f) }, accent, style = line)
        }
        "arrange" -> {
            rect(3f, 3f, 10.5f, 10.5f); rect(13.5f, 3f, 21f, 10.5f)
            rect(3f, 13.5f, 10.5f, 21f); rect(13.5f, 13.5f, 21f, 21f, accent)
        }
        "duplicate" -> { rect(3f, 8f, 15f, 20f); rect(9f, 3f, 21f, 15f, accent) }
        "center" -> {
            rect(3f, 3f, 21f, 21f, ink.copy(alpha = 0.6f))
            drawCircle(accent, 4f * u, o(12f, 12f), style = line)
            ln(12f, 5f, 12f, 8f, accent); ln(12f, 16f, 12f, 19f, accent); ln(5f, 12f, 8f, 12f, accent); ln(16f, 12f, 19f, 12f, accent)
        }
        "delete" -> {
            drawPath(path { m(4f, 6.5f); l(20f, 6.5f); m(9.5f, 6.5f); l(10f, 3.5f); l(14f, 3.5f); l(14.5f, 6.5f) }, ink, style = line)
            drawPath(path { m(6f, 6.5f); l(7.2f, 20.5f); l(16.8f, 20.5f); l(18f, 6.5f) }, ink, style = line)
            ln(10f, 10f, 10f, 17f, accent); ln(14f, 10f, 14f, 17f, accent)
        }
        "list" -> for (k in 0..2) {
            val y = 6f + 6f * k
            drawCircle(accent, 1.4f * u, o(5f, y))
            ln(9f, y, 20f, y)
        }
        // ---- slice settings pages
        "quality" -> {
            for (k in 0..4) ln(4f, 5f + 3.5f * k, 20f, 5f + 3.5f * k, if (k == 4) accent else ink)
        }
        "strength" -> {
            rect(3f, 3f, 21f, 21f)
            drawPath(path { m(3f, 9f); l(21f, 9f); m(3f, 15f); l(21f, 15f); m(9f, 3f); l(9f, 21f); m(15f, 3f); l(15f, 21f) }, accent, style = line)
        }
        "speed" -> {
            drawArc(ink, 160f, 220f, false, o(3f, 5f), Size(18f * u, 18f * u), style = line)
            ln(12f, 14f, 17.5f, 8.5f, accent)
            drawCircle(accent, 1.6f * u, o(12f, 14f))
        }
        "support" -> {
            drawPath(path { m(3f, 5f); l(21f, 5f); l(21f, 9f); l(10f, 9f) }, ink, style = line)
            ln(13f, 9f, 13f, 21f, accent); ln(17f, 9f, 17f, 21f, accent); ln(3f, 21f, 21f, 21f, ink.copy(alpha = 0.6f))
        }
        "others" -> {
            drawCircle(ink, 2f * u, o(5f, 12f)); drawCircle(accent, 2f * u, o(12f, 12f)); drawCircle(ink, 2f * u, o(19f, 12f))
        }
        "filament" -> {
            drawCircle(ink, 8.5f * u, o(12f, 12f), style = line)
            drawCircle(accent, 3f * u, o(12f, 12f), style = line)
            drawPath(path { m(20.5f, 12f); l(22f, 19f) }, accent, style = line)
        }
        "cooling" -> {
            drawCircle(ink, 1.8f * u, o(12f, 12f))
            for (k in 0..2) {
                val a = Math.toRadians(120.0 * k - 90).toFloat()
                val b = Math.toRadians(120.0 * k - 30).toFloat()
                drawPath(path {
                    m(12f + 3f * cos(a), 12f + 3f * sin(a))
                    l(12f + 9f * cos(a), 12f + 9f * sin(a))
                    l(12f + 8f * cos(b), 12f + 8f * sin(b))
                    close()
                }, accent, style = line)
            }
        }
        "override" -> {
            drawPath(path { m(4f, 8f); l(14f, 8f); m(10f, 4f); l(14f, 8f); l(10f, 12f) }, ink, style = line)
            drawPath(path { m(20f, 16f); l(10f, 16f); m(14f, 12f); l(10f, 16f); l(14f, 20f) }, accent, style = line)
        }
        "gcode" -> {
            drawPath(path { m(8f, 6f); l(3f, 12f); l(8f, 18f); m(16f, 6f); l(21f, 12f); l(16f, 18f) }, ink, style = line)
            ln(13.5f, 5f, 10.5f, 19f, accent)
        }
        "notes" -> {
            rect(5f, 3f, 19f, 21f)
            ln(8f, 8f, 16f, 8f, accent); ln(8f, 12f, 16f, 12f, accent); ln(8f, 16f, 13f, 16f, accent)
        }
        "multi" -> {
            drawCircle(ink, 5f * u, o(8f, 12f), style = line)
            drawCircle(accent, 5f * u, o(16f, 12f), style = line)
        }
        "printer" -> {
            rect(3f, 3f, 21f, 21f)
            ln(3f, 8f, 21f, 8f); ln(12f, 8f, 12f, 12f, accent)
            drawPath(path { m(10f, 12f); l(14f, 12f); l(12f, 14.5f); close() }, accent, style = line)
            ln(7f, 18f, 17f, 18f, accent)
        }
        "plate" -> {
            drawPath(path { m(2f, 15f); l(7f, 8f); l(22f, 8f); l(17f, 15f); close() }, ink, style = line)
            ln(2f, 18f, 17f, 18f, accent)
        }
        "preset" -> {
            drawPath(path { m(6f, 3f); l(18f, 3f); l(18f, 21f); l(12f, 16.5f); l(6f, 21f); close() }, ink, style = line)
            drawCircle(accent, 1.8f * u, o(12f, 9f))
        }
        else -> cube()
    }
}

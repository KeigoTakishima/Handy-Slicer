package dev.pocketcad.ui

import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.hypot

/** 1.45 文字: the 書体 (fonts of the phone) a text can be written in: name, typeface. */
val TEXT_FONTS: List<Pair<String, () -> Typeface>> = listOf(
    "ゴシック" to { Typeface.SANS_SERIF },
    "ゴシック太字" to { Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) },
    "明朝" to { Typeface.SERIF },
    "等幅" to { Typeface.MONOSPACE },
)

/**
 * 1.45 文字 (as the text of a Fusion sketch): the outlines of [text] in font [font], as closed polygons (mm, sketch
 * X/Y with Y up), centred on (0, 0). [height] is the height of a capital letter (H). Curves become short lines
 * (within about 0.02 mm), so the letters extrude and cut like any sketch; Japanese uses the phone's own fonts.
 */
object TextOutline {
    fun loops(text: String, font: Int, height: Double): List<List<DoubleArray>> {
        val paint = Paint().apply {
            isAntiAlias = true
            typeface = TEXT_FONTS.getOrNull(font)?.second?.invoke() ?: Typeface.SANS_SERIF
            textSize = 200f
        }
        // scale: the height of "H" becomes [height] mm
        val hb = android.graphics.Rect()
        paint.getTextBounds("H", 0, 1, hb)
        val k = height / hb.height().coerceAtLeast(1)
        val raw = Path()
        paint.getTextPath(text, 0, text.length, 0f, 0f, raw)
        // the phone's (variable) fonts draw letters of overlapping strokes, filled by winding: merged here into
        // outlines that do not overlap (a hole = a loop inside), as a sketch counts them
        raw.fillType = Path.FillType.WINDING
        val path = Path()
        if (!path.op(raw, Path(), Path.Op.UNION)) path.set(raw)
        val bounds = android.graphics.RectF()
        @Suppress("DEPRECATION") path.computeBounds(bounds, true)
        val cx = bounds.centerX().toDouble(); val cy = bounds.centerY().toDouble()
        val err = (0.02 / k).toFloat().coerceIn(0.05f, 2f)
        val out = ArrayList<List<DoubleArray>>()
        val pm = PathMeasure(path, false)
        do {
            val len = pm.length
            if (len <= 0f) continue
            val seg = Path()
            pm.getSegment(0f, len, seg, true)
            val a = seg.approximate(err)
            val pts = ArrayList<DoubleArray>()
            var i = 0
            while (i + 2 < a.size) {
                val q = doubleArrayOf((a[i + 1] - cx) * k, -(a[i + 2] - cy) * k)
                if (pts.isEmpty() || hypot(q[0] - pts.last()[0], q[1] - pts.last()[1]) > 2e-3) pts += q
                i += 3
            }
            if (pts.size > 1 && hypot(pts[0][0] - pts.last()[0], pts[0][1] - pts.last()[1]) < 2e-3) pts.removeAt(pts.lastIndex)
            val clean = dropStraight(pts)
            if (clean.size >= 3 && abs(area(clean)) > 1e-4) out += clean
        } while (pm.nextContour())
        return out
    }

    /** Points of a closed loop that lie on the straight line of their neighbours are left out. */
    private fun dropStraight(p: List<DoubleArray>): List<DoubleArray> {
        if (p.size < 4) return p
        val out = ArrayList<DoubleArray>()
        for (i in p.indices) {
            val a = p[(i - 1 + p.size) % p.size]; val b = p[i]; val c = p[(i + 1) % p.size]
            val cross = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])
            val l = hypot(c[0] - a[0], c[1] - a[1])
            if (l < 1e-9 || abs(cross) / l > 1e-4) out += b
        }
        return out
    }

    private fun area(p: List<DoubleArray>): Double {
        var s = 0.0
        for (i in p.indices) { val a = p[i]; val b = p[(i + 1) % p.size]; s += a[0] * b[1] - b[0] * a[1] }
        return s / 2
    }
}

package dev.pocketcad.gl

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.FrameLayout

/** The 3D view with the overlay that writes the dimension values, the reference and face names on it. */
@SuppressLint("ViewConstructor")
class CadStage(context: Context) : FrameLayout(context) {
    val cad = CadView(context)
    private val labels = LabelOverlay(context, cad)

    init {
        addView(cad, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(labels, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        cad.overlay = labels
        cad.onFrame = { labels.postInvalidate() }
        cad.labelAt = labels::tagAt
    }
}

/** Draws [CadView.labels] at their projected positions; touches go through to the 3D view. */
@SuppressLint("ViewConstructor")
class LabelOverlay(context: Context, private val cad: CadView) : View(context) {
    private val dp = resources.displayMetrics.density
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12.5f * dp }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD9101626.toInt() }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * dp }
    private val box = RectF()
    /** Where the tappable labels were drawn last, with their tags. */
    @Volatile private var hits: List<Triple<RectF, String, String>> = emptyList()
    /** Tags of [hits] that are not drawn (the thing itself is tapped on screen). */
    @Volatile private var hiddenTags: Set<String> = emptySet()

    /** Tag of the label drawn at (x, y), a little generous for fingers. */
    fun tagAt(x: Float, y: Float): String? {
        val pad = 8 * dp
        val hid = hiddenTags
        return hits.firstOrNull { (r, t, _) -> t !in hid && x >= r.left - pad && x <= r.right + pad && y >= r.top - pad && y <= r.bottom + pad }?.second
    }

    /** The tappable dimensions as accessibility nodes ("寸法 幅 40"), so screen readers can open them too. */
    private val nodes = object : android.view.accessibility.AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(id: Int): android.view.accessibility.AccessibilityNodeInfo? {
            val host = this@LabelOverlay
            if (id == HOST_VIEW_ID) {
                val info = android.view.accessibility.AccessibilityNodeInfo(host)
                host.onInitializeAccessibilityNodeInfo(info)
                for (i in hits.indices) info.addChild(host, i)
                return info
            }
            val h = hits.getOrNull(id) ?: return null
            val info = android.view.accessibility.AccessibilityNodeInfo(host, id)
            info.setParent(host)
            info.packageName = context.packageName
            info.className = "android.widget.Button"
            info.contentDescription = "寸法 ${h.third}"
            val r = android.graphics.Rect(); h.first.round(r)
            info.setBoundsInParent(r)
            val loc = IntArray(2); host.getLocationOnScreen(loc)
            info.setBoundsInScreen(android.graphics.Rect(r.left + loc[0], r.top + loc[1], r.right + loc[0], r.bottom + loc[1]))
            info.isVisibleToUser = true
            info.isEnabled = true
            info.isClickable = true
            info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            return info
        }

        override fun performAction(id: Int, action: Int, arguments: android.os.Bundle?): Boolean {
            if (id == HOST_VIEW_ID) return host().performAccessibilityAction(action, arguments)
            val h = hits.getOrNull(id) ?: return false
            if (action != android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) return false
            cad.toolListener?.onTapLabel(h.second)
            return true
        }

        private fun host(): View = this@LabelOverlay
    }

    override fun getAccessibilityNodeProvider(): android.view.accessibility.AccessibilityNodeProvider = nodes

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        setWillNotDraw(false)
    }

    override fun onDraw(canvas: Canvas) {
        val placed = ArrayList<RectF>()
        val tagged = ArrayList<Triple<RectF, String, String>>()
        val hid = HashSet<String>()
        val eye = cad.eyeDir()
        for (l in cad.labels) {
            l.normal?.let { n -> if (n[0] * eye[0] + n[1] * eye[1] + n[2] * eye[2] < 0.05) continue }
            val s = cad.project(l.pos) ?: continue
            if (s[0] < -50 || s[1] < -50 || s[0] > width + 50 || s[1] > height + 50) continue
            if (l.hidden) {
                // only a node for screen readers, centred on the point (a tap there hits the edge / face itself)
                val tag = l.tag ?: continue
                tagged += Triple(RectF(s[0] - 10 * dp, s[1] - 10 * dp, s[0] + 10 * dp, s[1] + 10 * dp), tag, l.full ?: l.text)
                hid += tag
                continue
            }
            val span = l.span
            if (span != null) {
                val pa = cad.project(span.first); val pb = cad.project(span.second)
                if (pa != null && pb != null && Math.hypot((pa[0] - pb[0]).toDouble(), (pa[1] - pb[1]).toDouble()) < 10 * dp) continue
            }
            text.isFakeBoldText = l.strong
            text.color = l.color
            val w = text.measureText(l.text)
            val padX = 6 * dp; val padY = 3 * dp
            val h = text.textSize
            val top = if (l.below) s[1] + 14 * dp else s[1] - h - padY * 2 - 4 * dp
            box.set(s[0] - w / 2 - padX, top, s[0] + w / 2 + padX, top + h + padY * 2)
            // a label that would cover one already drawn moves up (down if it hangs below its point)
            var tries = 0
            while (tries++ < 6 && placed.any { RectF.intersects(it, box) }) {
                box.offset(0f, (if (l.below) 1 else -1) * (box.height() + 2 * dp))
            }
            placed += RectF(box)
            l.tag?.let { tagged += Triple(RectF(box), it, if (it.startsWith("pf:") || it.startsWith("ax:") || it.startsWith("eg:") || it.startsWith("sf:") || it.startsWith("mv:")) l.full ?: l.text else l.text) }
            canvas.drawRoundRect(box, 6 * dp, 6 * dp, bg)
            if (l.strong) { border.color = l.color; canvas.drawRoundRect(box, 6 * dp, 6 * dp, border) }
            canvas.drawText(l.text, s[0] - w / 2, box.bottom - padY - text.descent(), text)
        }
        hits = tagged
        hiddenTags = hid
    }
}

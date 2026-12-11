package dev.pocketcad.gl

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ViewConfiguration
import dev.pocketcad.model.Plane
import dev.pocketcad.ui.MeshPayload
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

enum class ViewPreset { ISO, TOP, FRONT, RIGHT, FIT }

/** A face offered for putting a new shape on: outlines in the X/Y of [plane] (even-odd), picked by a tap. */
class FaceShape(val parts: List<List<DoubleArray>>, val plane: Plane, val label: String, val centre: DoubleArray,
                /** Picked only where no other face is (the YZ / ZX planes). */
                val weak: Boolean = false)

/** A dimension line [a]-[b] with extension lines [ext] (pairs) and its text; [active] = the value being changed. */
class DimShape(val a: DoubleArray, val b: DoubleArray, val ext: List<DoubleArray>, val text: String, val active: Boolean,
               /** Value the dimension shows; a tap on its text opens it ("" = none). */
               val key: String = "")

/**
 * A sketch on [plane] (everything in its X/Y): curves ([lines], [picked] highlighted), points, the points of the
 * curve being drawn ([pending]), chosen profiles filled ([fills]: each a list of loops, holes left out),
 * point-to-point dimensions ([dimLines]) and the values written by them ([labels]).
 */
class SketchShape(
    val plane: Plane,
    val lines: List<List<DoubleArray>>,
    val picked: List<List<DoubleArray>>,
    val points: List<DoubleArray>,
    val pending: List<DoubleArray>,
    val fills: List<List<List<DoubleArray>>>,
    val dimLines: List<Pair<DoubleArray, DoubleArray>>,
    val labels: List<ViewLabel>,
    val desc: String,
    /** Middles of the lines that can be picked (small diamonds). */
    val mids: List<DoubleArray> = emptyList(),
    /** Edges of the part projected onto the sketch (references for dimensions and constraints), drawn violet. */
    val refLines: List<List<DoubleArray>> = emptyList(),
    /** Fixed reference points: the part's corners and centres (and points kept at the origin). */
    val refPoints: List<DoubleArray> = emptyList(),
    /** 1.55 curves and points held where they are by the dimensions and constraints (white; [lines] / [points] are not: yellow) */
    val heldLines: List<List<DoubleArray>> = emptyList(),
    val heldPoints: List<DoubleArray> = emptyList(),
    /** 1.55 what the constraint tree points at (curves, and points as two equal ends): cyan */
    val lit: List<List<DoubleArray>> = emptyList(),
)

/** A closed profile of a sketch on [plane] that 押し出し can use ([loops]: outer first, then holes). */
class ProfileShape(val plane: Plane, val loops: List<List<DoubleArray>>, val selected: Boolean,
                   /** A point inside it, where its ✓ / ＋ mark is drawn (tapping the mark picks it too). */
                   val at: DoubleArray)

/** Curves of a finished sketch on [plane], drawn thin while it is not being edited. */
class SketchCurves(val plane: Plane, val lines: List<List<DoubleArray>>)

/** Text drawn over the 3D view at a world point. */
class ViewLabel(
    val pos: DoubleArray, val text: String, val color: Int, val strong: Boolean,
    /** Ends of the dimension it names: not drawn when they nearly meet on screen (seen end-on). */
    val span: Pair<DoubleArray, DoubleArray>? = null,
    /** Drawn below the point instead of above it. */
    val below: Boolean = false,
    /** What the label stands for (content description); [text] if null. */
    val full: String? = null,
    /** Tapping the label sends this to [CadView.ToolListener.onTapLabel] (null = not tappable). */
    val tag: String? = null,
    /** Outward normal of the face it names: not drawn while that face is turned away from the eye. */
    val normal: DoubleArray? = null,
    /**
     * Not drawn and not tapped on screen (the edge or face itself is tapped there); only an accessibility node
     * at the point, so screen readers can still choose it.
     */
    val hidden: Boolean = false,
)

@SuppressLint("ViewConstructor")
class CadView(context: Context) : GLSurfaceView(context) {
    private val renderer = CadRenderer()
    private var lastX = 0f
    private var lastY = 0f
    private var lastSpan = 0f
    private var lastCx = 0f
    private var lastCy = 0f
    private var pointers = 0

    /**
     * Tool screen: the view turns with one finger as usual (values are changed with the dial below the
     * view); a tap near a centre ring picks it as the position reference.
     */
    @Volatile var toolMode = false
    var toolListener: ToolListener? = null

    /** 1.54 main screen: a tap on the part tells which feature made the face there ([ToolListener.onTapPart]). */
    @Volatile var partTaps = false

    /** 1.54 the faces feature [index] made, shown orange (-1: none). */
    fun setPartHighlight(index: Int) {
        if (renderer.hlFeature == index) return
        renderer.hlFeature = index
        requestRender()
    }

    /** Move mode (toggle in the tool screen): one finger moves the feature on its plane instead of turning the view. */
    var moveMode: Boolean
        get() = renderer.moveMode
        set(v) { renderer.moveMode = v; requestRender() }
    private var moving = false
    private var movePlane = intArrayOf(0, 1)
    private var moveStartHit: DoubleArray? = null

    /** Labels over the view (dimensions, the reference, faces), drawn by the overlay after each frame. */
    @Volatile var labels: List<ViewLabel> = emptyList()
        private set
    /** View drawing [labels] on top; its content description lists them. */
    var overlay: android.view.View? = null
    /** Called on the GL thread after each frame. */
    var onFrame: (() -> Unit)? = null

    private var downX = 0f
    private var downY = 0f
    private var tapPossible = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    interface ToolListener {
        /** A tap on (near) centre ring [index] of [setRefPoints]. */
        fun onTapPoint(index: Int) {}
        /** A tap while faces are offered: face [index] of [setFaces] hit at [hit] (x, y, z), or -1 / null. */
        fun onTapFace(index: Int, hit: DoubleArray?) {}
        /** A one-finger drag starts in move mode; false = nothing to move. */
        fun onMoveStart(): Boolean = false
        /** The finger is [mmA] along world axis [axA] and [mmB] along [axB] from where it went down, on the plane. */
        fun onMove(axA: Int, mmA: Double, axB: Int, mmB: Double) {}
        fun onMoveEnd() {}
        /** A tap while sketching: the point (x, y, z) on the face's plane under the finger; [tol] = finger reach in mm. */
        fun onTapSketch(hit: DoubleArray, tol: Double, label: String?) {}
        /** A tap on a label that has a tag (a dimension). */
        fun onTapLabel(tag: String) {}
        /** A finger goes down on the sketch at [hit]: true if it grabbed something to drag. */
        /** [label]: the value under the finger (1.59 a dimension is moved by dragging it) */
        fun onSketchDragStart(hit: DoubleArray, tol: Double, label: String?): Boolean = false
        fun onSketchDrag(hit: DoubleArray) {}
        fun onSketchDragEnd() {}
        /** An edge offered by [setEdges] was tapped. */
        fun onTapEdge(index: Int) {}
        /** A face offered by [setShellFaces] was tapped. */
        fun onTapShellFace(index: Int) {}
        /** 計測: a vertex (0), edge (1) or face (2) of the part was tapped at [p]. */
        fun onMeasurePick(type: Int, p: DoubleArray) {}
        /** A profile offered by [setProfiles] was tapped. */
        fun onTapProfile(index: Int) {}
        /** 1.54 main screen: the part was tapped on a face feature [index] made (-1: beside the part or not known). */
        fun onTapPart(index: Int) {}
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            setView(ViewPreset.FIT); return true
        }
    })

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 16, 4)
        preserveEGLContextOnPause = true
        renderer.onFrame = {
            onFrame?.invoke()
            // the view cube turns with the view
            val y = renderer.camera.yaw; val p = renderer.camera.pitch; val rl = renderer.camera.roll
            if ((y != shownYaw || p != shownPitch || rl != shownRoll) && !anglesPosted) {
                anglesPosted = true
                post {
                    anglesPosted = false
                    shownYaw = renderer.camera.yaw; shownPitch = renderer.camera.pitch; shownRoll = renderer.camera.roll
                    onAngles?.invoke(shownYaw, shownPitch, shownRoll)
                }
            }
        }
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        contentDescription = "3D ビュー"
    }

    private var shownVersion = -1

    fun setMeshIfNew(m: MeshPayload?) {
        if (m == null || m.version == shownVersion) return
        shownVersion = m.version
        renderer.setMesh(m)
        requestRender()
    }

    /** Marker at the selected feature's reference point, with the axis the adjusted value runs along. */
    fun setMarker(pos: DoubleArray?, axis: Int?, plane: IntArray? = null) {
        renderer.setMarker(pos, axis, plane)
        requestRender()
    }

    /**
     * The face the selected shape is dragged on by its handle (✥ at its position, any mode), or null: a finger
     * going down near the handle moves the shape on [pl] instead of turning the view.
     */
    fun setMoveFrame(pl: Plane?) {
        renderer.moveFrame = pl
        handleLabels = if (pl != null) renderer.markerPoint()?.let {
            listOf(ViewLabel(it, "✥", 0xFFFFB74D.toInt(), true, below = true, full = "移動ハンドル", tag = "mv:"))
        }.orEmpty() else emptyList()
        updateLabels()
        requestRender()
    }
    private var handleLabels: List<ViewLabel> = emptyList()

    /** True if the screen point is on the handle of [setMoveFrame] (the marker or the ✥ below it). */
    private fun onHandle(x: Float, y: Float): Boolean {
        if (renderer.moveFrame == null) return false
        val m = renderer.markerPoint() ?: return false
        val s = renderer.toScreen(m) ?: return false
        val dp = resources.displayMetrics.density
        // the ✥ is drawn just below the point
        return hypot(s[0] - x, s[1] - y) < 34f * dp || hypot(s[0] - x, s[1] + 26f * dp - y) < 26f * dp
    }

    /** Centres the position can be measured from: drawn as rings (circle axis given), picked by a tap. */
    fun setRefPoints(points: List<Pair<DoubleArray, Int>>) {
        renderer.refPoints = points
        requestRender()
    }

    /** 計測 on / off: [edges] of the part to snap to, [picks] marked 1 and 2. */
    fun setMeasure(on: Boolean, edges: List<List<DoubleArray>>, picks: List<DoubleArray>) {
        measureOn = on
        renderer.measureEdges = if (on) edges else emptyList()
        measureLabels = if (on) picks.mapIndexed { i, p -> ViewLabel(p, "${i + 1}", 0xFFFFD54F.toInt(), true, full = "計測 ${i + 1}") } else emptyList()
        updateLabels()
        requestRender()
    }
    @Volatile private var measureOn = false
    private var measureLabels: List<ViewLabel> = emptyList()

    /** 中空化: the flat faces of the part, tapped to leave them open ([chosen] drawn orange). */
    fun setShellFaces(faces: List<FaceShape>, chosen: Set<Int>) {
        renderer.shellFaces = faces
        renderer.shellChosen = chosen
        requestRender()
    }

    /** Faces to choose from (highlighted, with their names), or empty. A tap then picks one. */
    fun setFaces(faces: List<FaceShape>) {
        renderer.faces = faces
        updateLabels()
        requestRender()
    }

    /**
     * Outline being sketched on the plane at height [z] (null = not sketching): [outline] drawn yellow (closed
     * when [closed]), the corners of a free one marked. A tap on the plane then goes to [ToolListener.onTapSketch].
     */
    /** Parallel projection on / off (sketching). */
    fun setOrtho(on: Boolean) {
        if (renderer.camera.ortho != on) { renderer.camera.ortho = on; requestRender() }
    }

    fun setSketch(shape: SketchShape?) {
        renderer.sketch = shape
        sketchDesc = shape?.desc ?: ""
        sketchLabels = shape?.labels.orEmpty()
        updateLabels()
        requestRender()
    }
    private var sketchDesc = ""
    private var sketchLabels: List<ViewLabel> = emptyList()

    /** Profiles 押し出し can use (chosen ones orange, the others blue); a tap on one goes to [ToolListener.onTapProfile]. */
    fun setProfiles(p: List<ProfileShape>) {
        renderer.profiles = p
        profileLabels = p.mapIndexed { i, s ->
            ViewLabel(s.plane.toWorld(s.at[0], s.at[1]), if (s.selected) "✓" else "＋",
                if (s.selected) 0xFFFFB74D.toInt() else 0xFF9DF5B4.toInt(), s.selected,
                full = "断面 ${i + 1}" + if (s.selected) " 選択中" else "", tag = "pf:$i")
        }
        updateLabels()
        requestRender()
    }
    private var profileLabels: List<ViewLabel> = emptyList()

    /** Axis of a 回転 (drawn long) and the marks of the lines that can be it, or null / empty. */
    fun setAxis(axis: Pair<DoubleArray, DoubleArray>?, marks: List<ViewLabel>) {
        renderer.axis = axis
        axisLabels = marks
        updateLabels()
        requestRender()
    }
    private var axisLabels: List<ViewLabel> = emptyList()

    /** Edges of the part a 丸め / 面取り can use (polylines), the chosen ones drawn orange; a tap picks one. */
    fun setEdges(lines: List<List<DoubleArray>>, mids: List<DoubleArray>, chosen: Set<Int>) {
        renderer.edgeLines = lines
        renderer.edgeChosen = chosen
        // no rings: the edge itself is tapped (the labels only stay for screen readers)
        edgeLabels = mids.mapIndexed { i, m ->
            val on = i in chosen
            ViewLabel(m, if (on) "●" else "○", if (on) 0xFFFFB74D.toInt() else 0xFF9DF5B4.toInt(), on,
                full = "辺 ${i + 1}" + if (on) " 選択中" else "", tag = "eg:$i", hidden = true)
        }
        updateLabels()
        requestRender()
    }
    private var edgeLabels: List<ViewLabel> = emptyList()

    /** Sketching: the view stays looking straight at the sketch plane; one finger moves the view instead of turning it. */
    @Volatile var planeLock = false

    /** Finished sketches drawn as thin curves. */
    fun setSketchCurves(c: List<SketchCurves>) {
        renderer.curves = c
        requestRender()
    }

    /** Tag of the label at a screen point (set by the overlay that draws them). */
    var labelAt: ((Float, Float) -> String?)? = null
    /** Taps on dimension labels open them (off while drawing a sketch, so a tap always places the point). */
    @Volatile var labelTaps = true

    /** Dimensions of the feature being changed, and the point its position is measured from ([refText] names it). */
    fun setDims(dims: List<DimShape>, ref: DoubleArray?, refAxis: Int = 2, refText: String = "") {
        renderer.dims = dims
        renderer.refHighlight = ref?.let { it to refAxis }
        dimLabels = dims.filter { it.text.isNotEmpty() }.map { d ->
            ViewLabel(DoubleArray(3) { (d.a[it] + d.b[it]) / 2 }, d.text,
                if (d.active) 0xFFFFD54F.toInt() else 0xFFDCE3F0.toInt(), d.active, d.a to d.b,
                tag = d.key.takeIf { it.isNotEmpty() && !it.startsWith("@") })
        } + listOfNotNull(ref?.let { ViewLabel(it, "基準", 0xFFFFD54F.toInt(), true, below = true, full = "基準: $refText") })
        updateLabels()
        requestRender()
    }

    private var dimLabels: List<ViewLabel> = emptyList()
    private var pendingDesc = ""
    private val describe = Runnable { overlay?.let { if (it.contentDescription != pendingDesc) it.contentDescription = pendingDesc } }

    private fun updateLabels() {
        val faceLabels = renderer.faces.map { ViewLabel(it.centre, it.label, 0xFF7CE0A0.toInt(), true, normal = it.plane.n) }
        labels = if (sketchDesc.isNotEmpty()) sketchLabels else if (faceLabels.isNotEmpty()) faceLabels else dimLabels + profileLabels + axisLabels + edgeLabels + handleLabels + measureLabels
        val desc = if (sketchDesc.isNotEmpty()) sketchDesc
        else if (faceLabels.isNotEmpty()) "面 " + faceLabels.joinToString(" / ") { it.text }
        else if (dimLabels.isNotEmpty()) "寸法 " + dimLabels.joinToString(" / ") { it.full ?: it.text } else ""
        // told to accessibility once the values settle, not on every step of a dial swipe
        overlay?.let { o ->
            o.removeCallbacks(describe)
            pendingDesc = desc
            o.postDelayed(describe, 250)
            o.postInvalidate()
        }
    }

    /** Direction from the target to the eye. */
    fun eyeDir(): FloatArray = renderer.camera.eyeDir()

    /** Screen position of a world point as last drawn. */
    fun project(p: DoubleArray): FloatArray? = renderer.toScreen(p)

    fun setView(p: ViewPreset) {
        renderer.camera.preset(p)
        requestRender()
    }

    /** Frames the whole part, keeping the direction. */
    fun fitView() {
        renderer.camera.fit()
        requestRender()
    }

    /** Camera angles (yaw, pitch, roll) whenever they change, on the main thread. */
    var onAngles: ((Float, Float, Float) -> Unit)? = null
    @Volatile private var shownRoll = Float.NaN
    @Volatile private var shownYaw = Float.NaN
    @Volatile private var shownPitch = Float.NaN
    @Volatile private var anglesPosted = false
    private var turning: android.animation.ValueAnimator? = null

    /** Turns the view smoothly to [yaw], [pitch] (the shorter way round), keeping the zoom. */
    fun animateTo(yaw: Float, pitch: Float) {
        val (e, u) = Camera.frameOf(yaw, pitch, 0f)
        animateTo(e, u)
    }

    /**
     * 1.35: turns the view smoothly to look along [e] (eye direction) with [u] up on screen, by the one shortest turn
     * (before, yaw and pitch went separately: from straight above the view spun about the line of sight on the way).
     */
    fun animateTo(e: FloatArray, u: FloatArray) {
        val cam = renderer.camera
        turning?.cancel()
        val e0 = cam.eyeDir(); val u0 = cam.upDir()
        turning = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 300
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                val (et, ut) = Camera.slerpFrame(e0, u0, e, u, t)
                cam.setFrom(et, ut)
                requestRender()
            }
            start()
        }
    }

    /** ▲ ▼ ◀ ▶ of the view cube (0..3): from the nearest face view, 90° about the screen's axis towards that side. */
    fun stepView(dir: Int) { val (e, u) = renderer.camera.stepFrame(dir); animateTo(e, u) }

    /**
     * Looks straight at sketch plane [pl] from the view as it is now: from the side of the plane the eye is on, with
     * the plane axis (±X / ±Y) nearest the screen's present up as up, so the turn is the smallest one.
     */
    fun lookAtSketch(pl: dev.pocketcad.model.Plane) {
        val cam = renderer.camera
        val (e, u) = Camera.sketchFrame(cam.eyeDir(), cam.upDir(), pl.n, pl.u, pl.v)
        animateTo(e, u)
    }

    /** Looks straight at a plane facing [n] (screen up = the plane's Y, see [Plane.facing]). */
    fun lookAlong(n: DoubleArray) {
        val (y, p) = Camera.anglesFacing(n)
        animateTo(y, p)
    }

    /**
     * ↺ ↻ of the view cube: looking straight at a face, 90° about the line of sight (the face stays, turned on the
     * screen); otherwise 90° about the vertical axis, keeping the tilt.
     */
    fun turnView(sign: Int) {
        val c = renderer.camera
        val (es, us) = c.snapped()
        val e = c.eyeDir()
        if (es[0] * e[0] + es[1] * e[1] + es[2] * e[2] > 0.9995f) {
            // clockwise (sign 1) on screen: up turns towards the right
            val r = Camera.norm(Camera.cross(floatArrayOf(-es[0], -es[1], -es[2]), us))
            val u2 = if (sign > 0) r else floatArrayOf(-r[0], -r[1], -r[2])
            animateTo(es, u2)
        } else animateTo(c.yaw - 90f * sign, c.pitch)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        gestures.onTouchEvent(e)
        val cam = renderer.camera
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointers = 1; lastX = e.x; lastY = e.y; downX = e.x; downY = e.y
                tapPossible = toolMode || partTaps
                if (toolMode && (moveMode || onHandle(e.x, e.y)) && toolListener?.onMoveStart() == true) startMove(e.x, e.y)
                sketchDragging = toolMode && sketchHit(e.x, e.y)?.let { (h, tol) -> toolListener?.onSketchDragStart(h, tol, if (labelTaps) labelAt?.invoke(e.x, e.y) else null) } == true
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                tapPossible = false
                endMove() // two fingers: pan / zoom
                if (sketchDragging) { sketchDragging = false; toolListener?.onSketchDragEnd() }
                pointers = if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) e.pointerCount
                else e.pointerCount - 1
                if (e.pointerCount >= 2) {
                    lastSpan = span(e); lastCx = cx(e); lastCy = cy(e)
                }
                // avoid a jump when going back to one finger
                val idx = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP && e.actionIndex == 0) 1 else 0
                lastX = e.getX(idx); lastY = e.getY(idx)
            }
            MotionEvent.ACTION_MOVE -> {
                if (pointers >= 2 && e.pointerCount >= 2) {
                    val s = span(e)
                    if (lastSpan > 10f && s > 10f) cam.zoom(lastSpan / s)
                    cam.pan(cx(e) - lastCx, cy(e) - lastCy, height.toFloat())
                    lastSpan = s; lastCx = cx(e); lastCy = cy(e)
                } else if (pointers == 1) {
                    if (hypot(e.x - downX, e.y - downY) > slop) tapPossible = false
                    if (moving) { tapPossible = false; moveTo(e.x, e.y) }
                    else if (sketchDragging) { if (!tapPossible) sketchHit(e.x, e.y)?.let { toolListener?.onSketchDrag(it.first) } }
                    else if (planeLock) cam.pan(e.x - lastX, e.y - lastY, height.toFloat())
                    else if (!(toolMode && moveMode)) cam.orbit(e.x - lastX, e.y - lastY)
                    lastX = e.x; lastY = e.y
                }
                requestRender()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                endMove()
                if (sketchDragging) { sketchDragging = false; toolListener?.onSketchDragEnd() }
                if (e.actionMasked == MotionEvent.ACTION_UP && tapPossible && pointers == 1) { if (toolMode) tap(e.x, e.y) else toolListener?.onTapPart(renderer.featureAt(e.x, e.y)) }
                pointers = 0
                tapPossible = false
            }
        }
        parent?.requestDisallowInterceptTouchEvent(true)
        return true
    }

    private var sketchDragging = false

    /** Point on the sketch's plane under the screen point (in its X/Y), and how far 24 dp reaches there (mm). */
    private fun sketchHit(x: Float, y: Float): Pair<DoubleArray, Double>? {
        val sk = renderer.sketch ?: return null
        val hit = renderer.hitOn(x, y, sk.plane) ?: return null
        val near = renderer.hitOn(x + 24f * resources.displayMetrics.density, y, sk.plane)
        return hit to (near?.let { Math.hypot(it[0] - hit[0], it[1] - hit[1]) } ?: 2.0)
    }

    private fun startMove(x: Float, y: Float) {
        renderer.moveFrame?.let { pl ->
            // on the shape's face: x / y along its axes
            movePlane = intArrayOf(0, 1)
            renderer.lockedPlane = movePlane
            moveStartHit = renderer.hitOn(x, y, pl)
            moving = true
            return
        }
        val plane = renderer.fixedPlane ?: renderer.camera.autoPlane()
        movePlane = plane
        renderer.lockedPlane = plane
        val anchor = renderer.markerPoint()
        val n = 3 - plane[0] - plane[1]
        moveStartHit = anchor?.let { renderer.hitPlane(x, y, n, it[n]) }
        moving = true
    }

    /** Where the finger is on the plane, relative to where it went down: the point under it follows it. */
    private fun moveTo(x: Float, y: Float) {
        renderer.moveFrame?.let { pl ->
            val start = moveStartHit ?: renderer.hitOn(x, y, pl)?.also { moveStartHit = it } ?: return
            val hit = renderer.hitOn(x, y, pl) ?: return // seen edge-on
            toolListener?.onMove(0, hit[0] - start[0], 1, hit[1] - start[1])
            return
        }
        val (a, b) = movePlane[0] to movePlane[1]
        val n = 3 - a - b
        val start = moveStartHit
        val hit = start?.let { renderer.hitPlane(x, y, n, it[n]) }
        if (start != null && hit != null) {
            toolListener?.onMove(a, hit[a] - start[a], b, hit[b] - start[b])
        } else {
            // plane seen edge-on: each axis takes its share of the finger's travel on screen
            val (da, db) = renderer.camera.dragOnPlane(x - downX, y - downY, a, b, height.toFloat())
            toolListener?.onMove(a, da, b, db)
        }
    }

    private fun endMove() {
        if (!moving) return
        moving = false
        renderer.lockedPlane = null
        toolListener?.onMoveEnd()
        requestRender()
    }

    /** 計測: a vertex near the finger, else an edge, else the face under it (all in sight). */
    private fun measureTap(x: Float, y: Float) {
        val dens = resources.displayMetrics.density
        val edges = renderer.measureEdges
        var bestV: DoubleArray? = null; var bestVD = 18f * dens
        for (l in edges) for (p in listOf(l.first(), l.last())) {
            val s = renderer.toScreen(p) ?: continue
            val d = hypot(s[0] - x, s[1] - y)
            if (d < bestVD && renderer.inSight(p)) { bestVD = d; bestV = p }
        }
        if (bestV != null) { toolListener?.onMeasurePick(0, bestV); return }
        var bestE: DoubleArray? = null; var bestED = 14f * dens
        for (l in edges) for (k in 0 until l.size - 1) {
            val a = renderer.toScreen(l[k]) ?: continue
            val b = renderer.toScreen(l[k + 1]) ?: continue
            val dx = b[0] - a[0]; val dy = b[1] - a[1]
            val l2 = dx * dx + dy * dy
            val t = if (l2 < 1e-6f) 0f else (((x - a[0]) * dx + (y - a[1]) * dy) / l2).coerceIn(0f, 1f)
            val d = hypot(a[0] + dx * t - x, a[1] + dy * t - y)
            if (d >= bestED) continue
            val p = DoubleArray(3) { l[k][it] + (l[k + 1][it] - l[k][it]) * t }
            if (renderer.inSight(p)) { bestED = d; bestE = p }
        }
        if (bestE != null) { toolListener?.onMeasurePick(1, bestE); return }
        renderer.surfacePoint(x, y)?.let { toolListener?.onMeasurePick(2, it) }
    }

    /** A tap in the tool screen: picks a face when faces are offered, otherwise the nearest centre ring. */
    private fun tap(x: Float, y: Float) {
        val label = if (labelTaps) labelAt?.invoke(x, y) else null
        if (label != null && renderer.sketch == null) { toolListener?.onTapLabel(label); return }
        if (renderer.sketch != null) {
            val (hit, tol) = sketchHit(x, y) ?: return
            toolListener?.onTapSketch(hit, tol, label)
            return
        }
        if (measureOn) { measureTap(x, y); return }
        if (renderer.edgeLines.isNotEmpty()) {
            // the edge nearest to the finger on screen
            val reach = 22f * resources.displayMetrics.density
            // edges in sight first (one behind the part only when none in sight is near)
            var best = -1; var bestD = reach
            var hidden = -1; var hiddenD = reach
            renderer.edgeLines.forEachIndexed { i, l ->
                for (k in 0 until l.size - 1) {
                    val a = renderer.toScreen(l[k]) ?: continue
                    val b = renderer.toScreen(l[k + 1]) ?: continue
                    val dx = b[0] - a[0]; val dy = b[1] - a[1]
                    val l2 = dx * dx + dy * dy
                    val t = if (l2 < 1e-6f) 0f else (((x - a[0]) * dx + (y - a[1]) * dy) / l2).coerceIn(0f, 1f)
                    val d = hypot(a[0] + dx * t - x, a[1] + dy * t - y)
                    if (d >= bestD && d >= hiddenD) continue
                    val p = DoubleArray(3) { l[k][it] + (l[k + 1][it] - l[k][it]) * t }
                    if (renderer.inSight(p)) { if (d < bestD) { bestD = d; best = i } }
                    else if (d < hiddenD) { hiddenD = d; hidden = i }
                }
            }
            val pick = if (best >= 0) best else hidden
            if (pick >= 0) { toolListener?.onTapEdge(pick); return }
        }
        if (renderer.shellFaces.isNotEmpty()) {
            val (i, _) = renderer.pickFaceIn(renderer.shellFaces, x, y)
            if (i >= 0) toolListener?.onTapShellFace(i)
            return
        }
        if (renderer.profiles.isNotEmpty()) {
            val i = renderer.pickProfile(x, y)
            if (i >= 0) { toolListener?.onTapProfile(i); return }
        }
        if (renderer.faces.isNotEmpty()) {
            val (i, hit) = renderer.pickFace(x, y)
            toolListener?.onTapFace(i, hit)
            return
        }
        val pts = renderer.refPoints
        if (pts.isEmpty()) return
        val reach = 36f * resources.displayMetrics.density
        var best = -1
        var bestD = reach
        pts.forEachIndexed { i, (p, _) ->
            val s = renderer.toScreen(p) ?: return@forEachIndexed
            val d = hypot(s[0] - x, s[1] - y)
            if (d < bestD) { bestD = d; best = i }
        }
        if (best >= 0) toolListener?.onTapPoint(best)
    }

    private fun span(e: MotionEvent) = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
    private fun cx(e: MotionEvent) = (e.getX(0) + e.getX(1)) / 2
    private fun cy(e: MotionEvent) = (e.getY(0) + e.getY(1)) / 2
}

class Camera {
    @Volatile var yaw = -55f
    @Volatile var pitch = 28f
    /** 1.34: the view's twist about the line of sight (degrees), from turning it about the screen's axes */
    @Volatile var roll = 0f
    @Volatile var dist = 120f
    val target = floatArrayOf(0f, 0f, 0f)
    var radius = 30f
    val fov = 35f
    /** Parallel projection (as through a telecentric lens), used while sketching: equal circles overlap exactly. */
    @Volatile var ortho = false
    private var bbox = doubleArrayOf(-10.0, -10.0, 0.0, 10.0, 10.0, 10.0)
    private var hasModel = false

    @Synchronized fun onModel(b: DoubleArray) {
        val first = !hasModel
        bbox = b
        hasModel = true
        if (first) preset(ViewPreset.ISO)
    }

    @Synchronized fun preset(p: ViewPreset) {
        if (p != ViewPreset.FIT) roll = 0f
        when (p) {
            ViewPreset.ISO -> { yaw = -55f; pitch = 28f }
            ViewPreset.TOP -> { yaw = -90f; pitch = 90f }
            ViewPreset.FRONT -> { yaw = -90f; pitch = 0f }
            ViewPreset.RIGHT -> { yaw = 0f; pitch = 0f }
            ViewPreset.FIT -> {}
        }
        fit()
    }

    @Synchronized fun fit() {
        target[0] = ((bbox[0] + bbox[3]) / 2).toFloat()
        target[1] = ((bbox[1] + bbox[4]) / 2).toFloat()
        target[2] = ((bbox[2] + bbox[5]) / 2).toFloat()
        val dx = bbox[3] - bbox[0]; val dy = bbox[4] - bbox[1]; val dz = bbox[5] - bbox[2]
        radius = max(1.0, sqrt(dx * dx + dy * dy + dz * dz) / 2).toFloat()
        dist = (radius / sin(Math.toRadians(fov / 2.0)).toFloat()) * 1.3f
    }

    /**
     * The view an arrow of the view cube goes to (yaw, pitch): from the nearest face view, the face beyond the
     * edge on that side of the screen (0 ▲, 1 ▼, 2 ◀, 3 ▶). Looking down or up the screen's up is +Y.
     */
    fun stepTarget(dir: Int): Pair<Float, Float> {
        val (yaw, pitch) = upright()
        val side = Math.round(yaw / 90f) * 90f
        return when {
            // looking down: the screen's up is away from the eye's side
            pitch > 45f -> when (dir) { 0 -> side + 180f to 0f; 1 -> side to 0f; 2 -> side - 90f to 0f; else -> side + 90f to 0f }
            pitch < -45f -> when (dir) { 0 -> side to 0f; 1 -> side + 180f to 0f; 2 -> side - 90f to 0f; else -> side + 90f to 0f }
            else -> when (dir) { 0 -> side to 90f; 1 -> side to -90f; 2 -> side - 90f to 0f; else -> side + 90f to 0f }
        }
    }

    /**
     * Turns the view with a drag. It goes on over the top and under the bottom (the view is then upside down),
     * so a drag up or down always turns it, also when looking straight at the top or bottom face.
     */
    fun orbit(dx: Float, dy: Float) {
        // 1.34: about the screen's axes (as Creo): sideways about the screen's up / down axis, up / down about its
        // left / right axis, whatever the view (before, sideways turned about the model's Z, which looking straight
        // down or up is the line of sight: the part spun in place)
        var e = eyeDir(); var u = upDir()
        val r = norm(cross(floatArrayOf(-e[0], -e[1], -e[2]), u))
        val a = Math.toRadians((-dx * 0.4f).toDouble()).toFloat()
        e = rotate(e, u, a)
        val b = Math.toRadians((-dy * 0.4f).toDouble()).toFloat()
        e = rotate(e, r, b); u = rotate(u, r, b)
        setFrom(norm(e), norm(u))
    }

    /** The nearest face view: the eye direction and screen up each along a model axis. */
    fun snapped(): Pair<FloatArray, FloatArray> {
        fun axis(v: FloatArray, not: FloatArray?): FloatArray {
            var best = 0; var bv = -2f
            for (i in 0 until 3) {
                if (not != null && abs(not[i]) > 0.5f) continue
                if (abs(v[i]) > bv) { bv = abs(v[i]); best = i }
            }
            return FloatArray(3) { if (it == best) (if (v[best] >= 0) 1f else -1f) else 0f }
        }
        val e = axis(eyeDir(), null)
        return e to axis(upDir(), e)
    }

    /**
     * Where ▲ ▼ ◀ ▶ (0..3) go: from the nearest face view, 90° about the screen's axis, the face beyond that edge of
     * the screen coming to the front (screen up kept for ◀ ▶, as the view cube turns).
     */
    fun stepFrame(dir: Int): Pair<FloatArray, FloatArray> {
        val (e, u) = snapped()
        val r = cross(floatArrayOf(-e[0], -e[1], -e[2]), u)
        fun neg(a: FloatArray) = floatArrayOf(-a[0], -a[1], -a[2])
        return when (dir) {
            0 -> u to neg(e)
            1 -> neg(u) to e
            2 -> neg(r) to u
            else -> r to u
        }
    }

    /** (yaw, pitch, roll) from the eye direction [e] and screen up [u] (both unit, at right angles). */
    fun setFrom(e: FloatArray, u: FloatArray) {
        val ez = e[2].coerceIn(-1f, 1f)
        pitch = Math.toDegrees(kotlin.math.asin(ez.toDouble())).toFloat()
        if (abs(ez) > 0.99999f) {
            // straight down / up: the yaw is the one whose up is [u] (no twist)
            yaw = Math.toDegrees(if (ez > 0) kotlin.math.atan2(-u[1].toDouble(), -u[0].toDouble()) else kotlin.math.atan2(u[1].toDouble(), u[0].toDouble())).toFloat()
            roll = 0f
            return
        }
        yaw = Math.toDegrees(kotlin.math.atan2(e[1].toDouble(), e[0].toDouble())).toFloat()
        val u0 = upNoRoll()
        val c = cross(u0, u)
        roll = Math.toDegrees(kotlin.math.atan2((c[0] * e[0] + c[1] * e[1] + c[2] * e[2]).toDouble(),
            (u0[0] * u[0] + u0[1] * u[1] + u0[2] * u[2]).toDouble())).toFloat()
    }

    /** [v] turned by [a] radians about unit [k]. */
    private fun rotate(v: FloatArray, k: FloatArray, a: Float): FloatArray {
        val c = cos(a); val s = sin(a)
        val kv = cross(k, v)
        val d = k[0] * v[0] + k[1] * v[1] + k[2] * v[2]
        return FloatArray(3) { v[it] * c + kv[it] * s + k[it] * d * (1 - c) }
    }

    /** Height of the eye above the target's level, as an angle (-90..90), also upside down. */
    fun elevation(): Float = Math.toDegrees(kotlin.math.asin(sin(Math.toRadians(pitch.toDouble())))).toFloat()

    /** The same view the right way up (yaw, pitch within -90..90). */
    fun upright(): Pair<Float, Float> =
        if (abs(pitch) <= 90f) yaw to pitch else (yaw + 180f) to (if (pitch > 0) 180f - pitch else -180f - pitch)

    fun zoom(f: Float) {
        dist = (dist * f).coerceIn(radius * 0.05f, radius * 40f)
    }

    fun worldPerPx(viewH: Float): Float = 2f * dist * tan(Math.toRadians(fov / 2.0)).toFloat() / max(1f, viewH)

    @Synchronized fun pan(dx: Float, dy: Float, viewH: Float) {
        val worldPerPx = 2f * dist * tan(Math.toRadians(fov / 2.0)).toFloat() / max(1f, viewH)
        val (right, up) = basis()
        for (i in 0..2) target[i] += (-dx * right[i] + dy * up[i]) * worldPerPx
    }

    /**
     * Converts a screen drag (dx right, dy down, in px) into model millimetres along world [axis]
     * (0..2): the drag is projected onto that axis as drawn on screen, so the value follows the finger.
     * Without an axis (diameters, radii, ...) right/up increases. Returns (mm, px).
     */
    @Synchronized fun dragAlong(dx: Float, dy: Float, axis: Int?, viewW: Float, viewH: Float): Pair<Double, Double> {
        val worldPerPx = 2f * dist * tan(Math.toRadians(fov / 2.0)).toFloat() / max(1f, viewH)
        val generic = (dx - dy).toDouble()
        if (axis == null) return Pair(generic * worldPerPx, generic)
        val (right, up) = basis()
        val sx = right[axis]; val sy = -up[axis] // screen direction of the axis (y down)
        val len2 = sx * sx + sy * sy
        if (len2 < 0.04f) return Pair(-dy.toDouble() * worldPerPx, generic) // axis points at the camera
        val along = (dx * sx + dy * sy) / len2
        return Pair((along * worldPerPx).toDouble(), generic)
    }

    /**
     * Plane a feature is moved on for the current view: the ground (XY) when looking from above or below,
     * otherwise the upright plane that faces the camera (XZ from the front, YZ from the side).
     */
    fun autoPlane(): IntArray = when {
        abs(elevation()) >= 20f -> intArrayOf(0, 1)
        abs(cos(Math.toRadians(yaw.toDouble()))) > abs(sin(Math.toRadians(yaw.toDouble()))) -> intArrayOf(1, 2)
        else -> intArrayOf(0, 2)
    }

    /**
     * Converts a screen drag (px, y down) into model mm along world axes [a] and [b], so the point under the
     * finger follows it on that plane. When the plane is seen edge-on, each axis takes its own share.
     */
    @Synchronized fun dragOnPlane(dx: Float, dy: Float, a: Int, b: Int, viewH: Float): Pair<Double, Double> {
        val worldPerPx = 2f * dist * tan(Math.toRadians(fov / 2.0)).toFloat() / max(1f, viewH)
        val (right, up) = basis()
        val ax = right[a]; val ay = -up[a]; val bx = right[b]; val by = -up[b]
        val det = ax * by - bx * ay
        val wx = dx * worldPerPx; val wy = dy * worldPerPx
        if (abs(det) > 0.15f) {
            return Pair(((wx * by - bx * wy) / det).toDouble(), ((ax * wy - wx * ay) / det).toDouble())
        }
        fun along(sx: Float, sy: Float): Double {
            val l2 = sx * sx + sy * sy
            return if (l2 < 0.04f) 0.0 else ((wx * sx + wy * sy) / l2).toDouble()
        }
        return Pair(along(ax, ay), along(bx, by))
    }

    fun eyeDir(): FloatArray {
        val y = Math.toRadians(yaw.toDouble()); val p = Math.toRadians(pitch.toDouble())
        return floatArrayOf((cos(p) * cos(y)).toFloat(), (cos(p) * sin(y)).toFloat(), sin(p).toFloat())
    }

    /** Screen up without twist: turns with the yaw (also looking straight down or up), never along the view. */
    private fun upNoRoll(): FloatArray {
        val y = Math.toRadians(yaw.toDouble()); val p = Math.toRadians(pitch.toDouble())
        return floatArrayOf((-sin(p) * cos(y)).toFloat(), (-sin(p) * sin(y)).toFloat(), cos(p).toFloat())
    }

    /** Screen up: [upNoRoll] twisted by [roll] about the line of sight. */
    fun upDir(): FloatArray {
        val u0 = upNoRoll()
        if (roll == 0f) return u0
        val e = eyeDir()
        val a = Math.toRadians(roll.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        val eu = cross(e, u0)
        return FloatArray(3) { u0[it] * c + eu[it] * s }
    }

    private fun basis(): Pair<FloatArray, FloatArray> {
        val f = eyeDir().map { -it }.toFloatArray()
        val up = upDir()
        val right = norm(cross(f, up))
        return Pair(right, up)
    }

    companion object {
        /** Eye direction and screen up of (yaw, pitch, roll). */
        fun frameOf(yaw: Float, pitch: Float, roll: Float): Pair<FloatArray, FloatArray> {
            val c = Camera().also { it.yaw = yaw; it.pitch = pitch; it.roll = roll }
            return c.eyeDir() to c.upDir()
        }

        /** The frame (eye [e0], up [u0]) turned the part [t] (0..1) of the one shortest turn to (e1, u1). */
        fun slerpFrame(e0: FloatArray, u0: FloatArray, e1: FloatArray, u1: FloatArray, t: Float): Pair<FloatArray, FloatArray> {
            // R = B1 · B0ᵀ with B = (right | up | eye) as columns
            val r0 = norm(cross(floatArrayOf(-e0[0], -e0[1], -e0[2]), u0)); val r1 = norm(cross(floatArrayOf(-e1[0], -e1[1], -e1[2]), u1))
            val m = Array(3) { i -> DoubleArray(3) { j -> (r1[i] * r0[j] + u1[i] * u0[j] + e1[i] * e0[j]).toDouble() } }
            // as a quaternion (w, x, y, z)
            val tr = m[0][0] + m[1][1] + m[2][2]
            var w: Double; var x: Double; var y: Double; var z: Double
            if (tr > 0) {
                val s = sqrt(tr + 1.0) * 2; w = 0.25 * s; x = (m[2][1] - m[1][2]) / s; y = (m[0][2] - m[2][0]) / s; z = (m[1][0] - m[0][1]) / s
            } else if (m[0][0] > m[1][1] && m[0][0] > m[2][2]) {
                val s = sqrt(1.0 + m[0][0] - m[1][1] - m[2][2]) * 2; w = (m[2][1] - m[1][2]) / s; x = 0.25 * s; y = (m[0][1] + m[1][0]) / s; z = (m[0][2] + m[2][0]) / s
            } else if (m[1][1] > m[2][2]) {
                val s = sqrt(1.0 + m[1][1] - m[0][0] - m[2][2]) * 2; w = (m[0][2] - m[2][0]) / s; x = (m[0][1] + m[1][0]) / s; y = 0.25 * s; z = (m[1][2] + m[2][1]) / s
            } else {
                val s = sqrt(1.0 + m[2][2] - m[0][0] - m[1][1]) * 2; w = (m[1][0] - m[0][1]) / s; x = (m[0][2] + m[2][0]) / s; y = (m[1][2] + m[2][1]) / s; z = 0.25 * s
            }
            if (w < 0) { w = -w; x = -x; y = -y; z = -z }
            val half = kotlin.math.acos(w.coerceIn(-1.0, 1.0))
            val sh = sin(half)
            if (sh < 1e-9) return e1.copyOf() to u1.copyOf()
            val ax = doubleArrayOf(x / sh, y / sh, z / sh)
            val a = 2 * half * t
            fun turn(v: FloatArray): FloatArray {
                val c = cos(a); val s = sin(a)
                val kv = doubleArrayOf(ax[1] * v[2] - ax[2] * v[1], ax[2] * v[0] - ax[0] * v[2], ax[0] * v[1] - ax[1] * v[0])
                val d = ax[0] * v[0] + ax[1] * v[1] + ax[2] * v[2]
                return FloatArray(3) { (v[it] * c + kv[it] * s + ax[it] * d * (1 - c)).toFloat() }
            }
            return norm(turn(e0)) to norm(turn(u0))
        }

        /**
         * The view straight at a plane (normal [n], axes [pu], [pv]) nearest the view (eye [e0], up [u0]): the eye on
         * the side of the plane it is on now, up the plane axis (±pu / ±pv) nearest [u0] (or, when the screen's up
         * is square to the plane, nearest the direction away from the eye).
         */
        fun sketchFrame(e0: FloatArray, u0: FloatArray, n: DoubleArray, pu: DoubleArray, pv: DoubleArray): Pair<FloatArray, FloatArray> {
            fun f(a: DoubleArray) = norm(floatArrayOf(a[0].toFloat(), a[1].toFloat(), a[2].toFloat()))
            fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
            val nn = f(n)
            val e = if (dot(nn, e0) >= 0f) nn else floatArrayOf(-nn[0], -nn[1], -nn[2])
            val axes = listOf(f(pu), f(pv)).flatMap { listOf(it, floatArrayOf(-it[0], -it[1], -it[2])) }
            // the screen's up, or (seen edge-on) the far side, flattened onto the plane
            val ref = if (abs(dot(u0, nn)) < 0.999f) u0 else floatArrayOf(-e0[0], -e0[1], -e0[2])
            val up = axes.maxBy { dot(it, ref) }
            return e to up
        }

        /** (yaw, pitch) looking straight at a plane facing [n], its Y up on screen. */
        fun anglesFacing(n: DoubleArray): Pair<Float, Float> {
            val l = sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]).coerceAtLeast(1e-12)
            val nz = (n[2] / l).coerceIn(-1.0, 1.0)
            val pitch = Math.toDegrees(kotlin.math.asin(nz)).toFloat()
            val yaw = if (abs(nz) > 0.9999) -90f else Math.toDegrees(kotlin.math.atan2(n[1], n[0])).toFloat()
            return yaw to pitch
        }

        fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(
            a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
        fun norm(a: FloatArray): FloatArray {
            val l = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]).coerceAtLeast(1e-9f)
            return floatArrayOf(a[0] / l, a[1] / l, a[2] / l)
        }
    }
}

class CadRenderer : GLSurfaceView.Renderer {
    val camera = Camera()
    private var pending: MeshPayload? = null
    private var triBuf = 0
    private var edgeBuf = 0
    private var gridBuf = 0
    private var markerBuf = 0
    private var triCount = 0
    private var edgeCount = 0
    private var gridCount = 0
    private var axisStart = 0
    private var meshProg = 0
    private var lineProg = 0
    private var width = 1
    private var height = 1
    private var bbox = doubleArrayOf(-10.0, -10.0, 0.0, 10.0, 10.0, 10.0)

    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val mvp = FloatArray(16)

    @Volatile private var markerPos: FloatArray? = null
    @Volatile var markerAxis: Int? = null
        private set

    @Volatile var moveMode = false
    @Volatile var refPoints: List<Pair<DoubleArray, Int>> = emptyList()
    @Volatile var faces: List<FaceShape> = emptyList()
    @Volatile var shellFaces: List<FaceShape> = emptyList()
    @Volatile var measureEdges: List<List<DoubleArray>> = emptyList()
    @Volatile var shellChosen: Set<Int> = emptySet()
    @Volatile var dims: List<DimShape> = emptyList()
    @Volatile var sketch: SketchShape? = null
    @Volatile var profiles: List<ProfileShape> = emptyList()
    @Volatile var curves: List<SketchCurves> = emptyList()
    @Volatile var axis: Pair<DoubleArray, DoubleArray>? = null
    @Volatile var edgeLines: List<List<DoubleArray>> = emptyList()
    @Volatile var edgeChosen: Set<Int> = emptySet()
    /** Face the selected shape is dragged on (see [CadView.setMoveFrame]). */
    @Volatile var moveFrame: Plane? = null

    /** The profile under a screen point, nearest to the eye (-1 = none). */
    fun pickProfile(sx: Float, sy: Float): Int {
        val (o, d) = ray(sx, sy) ?: return -1
        var best = -1
        var bestT = Double.MAX_VALUE
        profiles.forEachIndexed { i, p ->
            val (t, q) = onPlane(o, d, p.plane, 0.05) ?: return@forEachIndexed
            if (t >= bestT) return@forEachIndexed
            // inside the outer loop and in none of the holes
            if (p.loops.count { inside(it, q[0], q[1]) } % 2 == 1) { best = i; bestT = t }
        }
        return best
    }

    /** Where ray ([o], [d]) meets [pl]: distance along the ray and the point in the plane's X/Y; null if (nearly) along it or behind. */
    private fun onPlane(o: DoubleArray, d: DoubleArray, pl: Plane, minCos: Double): Pair<Double, DoubleArray>? {
        val lo = pl.toLocal(o); val ld = pl.dirToLocal(d)
        if (abs(ld[2]) < minCos) return null
        val t = -lo[2] / ld[2]
        if (t <= 0) return null
        return t to doubleArrayOf(lo[0] + ld[0] * t, lo[1] + ld[1] * t, 0.0)
    }

    /** Point (x, y, 0) in the X/Y of [pl] under the screen point; null if the plane is seen edge-on. */
    fun hitOn(sx: Float, sy: Float, pl: Plane): DoubleArray? {
        val (o, d) = ray(sx, sy) ?: return null
        return onPlane(o, d, pl, 0.08)?.second
    }
    /** Point the position is measured from, and the axis of its ring. */
    @Volatile var refHighlight: Pair<DoubleArray, Int>? = null
    var onFrame: (() -> Unit)? = null
    @Volatile private var meshTris: FloatArray? = null
    @Volatile private var meshOwners: FloatArray? = null
    /** 1.54 the feature whose faces are shown orange (-1: none) */
    @Volatile var hlFeature = -1
    private var hlBuf = 0
    private var hlCount = 0
    private var hlBuilt: Pair<MeshPayload?, Int>? = null

    fun markerPoint(): DoubleArray? = markerPos?.let { doubleArrayOf(it[0].toDouble(), it[1].toDouble(), it[2].toDouble()) }

    /** Ray (origin, unit direction) through screen point (px) as last drawn. */
    fun ray(sx: Float, sy: Float): Pair<DoubleArray, DoubleArray>? {
        val inv = FloatArray(16)
        synchronized(shownMvp) { if (!Matrix.invertM(inv, 0, shownMvp, 0)) return null }
        val nx = 2f * sx / shownW - 1f
        val ny = 1f - 2f * sy / shownH
        fun un(z: Float): DoubleArray {
            val o = FloatArray(4)
            Matrix.multiplyMV(o, 0, inv, 0, floatArrayOf(nx, ny, z, 1f), 0)
            return doubleArrayOf(o[0].toDouble() / o[3], o[1].toDouble() / o[3], o[2].toDouble() / o[3])
        }
        val a = un(-1f); val b = un(1f)
        val d = DoubleArray(3) { b[it] - a[it] }
        val l = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
        if (l < 1e-12) return null
        return a to DoubleArray(3) { d[it] / l }
    }

    /** Point under the screen point on the plane where world axis [axis] = [value]; null if seen edge-on. */
    fun hitPlane(sx: Float, sy: Float, axis: Int, value: Double): DoubleArray? {
        val (o, d) = ray(sx, sy) ?: return null
        if (abs(d[axis]) < 0.08) return null
        val t = (value - o[axis]) / d[axis]
        if (t < 0) return null
        return DoubleArray(3) { o[it] + d[it] * t }
    }

    /** 1.54 the feature that made the face under the screen point (-1 if none or not known). */
    fun featureAt(sx: Float, sy: Float): Int {
        val (o, d) = ray(sx, sy) ?: return -1
        val tri = meshPick(o, d)?.second ?: return -1
        return meshOwners?.getOrNull(tri)?.toInt() ?: -1
    }

    /** Distance along the ray to the nearest triangle of the model, or null if it misses. */
    private fun meshHit(o: DoubleArray, d: DoubleArray): Double? = meshPick(o, d)?.first

    /** The nearest triangle of the model on the ray: its distance and index. */
    private fun meshPick(o: DoubleArray, d: DoubleArray): Pair<Double, Int>? {
        val t = meshTris ?: return null
        var best = Double.MAX_VALUE
        var bestTri = -1
        var k = 0
        while (k + 17 < t.size) {
            val ax = t[k].toDouble(); val ay = t[k + 1].toDouble(); val az = t[k + 2].toDouble()
            val e1x = t[k + 6] - ax; val e1y = t[k + 7] - ay; val e1z = t[k + 8] - az
            val e2x = t[k + 12] - ax; val e2y = t[k + 13] - ay; val e2z = t[k + 14] - az
            k += 18
            val px = d[1] * e2z - d[2] * e2y; val py = d[2] * e2x - d[0] * e2z; val pz = d[0] * e2y - d[1] * e2x
            val det = e1x * px + e1y * py + e1z * pz
            if (abs(det) < 1e-12) continue
            val inv = 1.0 / det
            val sx = o[0] - ax; val sy = o[1] - ay; val sz = o[2] - az
            val u = (sx * px + sy * py + sz * pz) * inv
            if (u < 0 || u > 1) continue
            val qx = sy * e1z - sz * e1y; val qy = sz * e1x - sx * e1z; val qz = sx * e1y - sy * e1x
            val v = (d[0] * qx + d[1] * qy + d[2] * qz) * inv
            if (v < 0 || u + v > 1) continue
            val dist = (e2x * qx + e2y * qy + e2z * qz) * inv
            if (dist > 1e-9 && dist < best) { best = dist; bestTri = k / 18 - 1 }
        }
        return if (best == Double.MAX_VALUE) null else best to bestTri
    }

    /**
     * The face under a tap: the nearest offered face whose outline contains the point where the ray meets
     * its plane, unless the model is in front of it (a side of the part was tapped). (-1, null) if none.
     */
    fun pickFace(sx: Float, sy: Float): Pair<Int, DoubleArray?> = pickFaceIn(faces, sx, sy)

    /** The point of the part under the screen point, or null. */
    fun surfacePoint(sx: Float, sy: Float): DoubleArray? {
        val (o, d) = ray(sx, sy) ?: return null
        val t = meshHit(o, d) ?: return null
        return DoubleArray(3) { o[it] + d[it] * t }
    }

    /** True when [p] is not behind the part (seen from the eye). */
    fun inSight(p: DoubleArray): Boolean {
        val s = toScreen(p) ?: return false
        val (o, d) = ray(s[0], s[1]) ?: return true
        val t = (p[0] - o[0]) * d[0] + (p[1] - o[1]) * d[1] + (p[2] - o[2]) * d[2]
        val wall = meshHit(o, d) ?: return true
        return wall > t - max(0.05, abs(t) * 0.003)
    }

    /** The face of [faces] under the screen point (in sight), and where it is hit; -1 if none. */
    fun pickFaceIn(faces: List<FaceShape>, sx: Float, sy: Float): Pair<Int, DoubleArray?> {
        val (o, d) = ray(sx, sy) ?: return -1 to null
        val wall = meshHit(o, d)
        var best = -1
        var bestT = Double.MAX_VALUE
        var bestHit: DoubleArray? = null
        // the planes of the origin only where no other face is hit
        for (weak in listOf(false, true)) {
        if (best >= 0) break
        faces.forEachIndexed { i, f ->
            if (f.weak != weak) return@forEachIndexed
            val (t, q) = onPlane(o, d, f.plane, 1e-6) ?: return@forEachIndexed
            if (t >= bestT) return@forEachIndexed
            val hit = DoubleArray(3) { o[it] + d[it] * t }
            if (f.parts.count { inside(it, q[0], q[1]) } % 2 == 0) return@forEachIndexed
            if (wall != null && t > wall + max(0.05, t * 0.002)) return@forEachIndexed
            best = i; bestT = t; bestHit = hit
        }
        }
        return best to bestHit
    }

    private fun inside(poly: List<DoubleArray>, x: Double, y: Double): Boolean {
        var c = false
        var j = poly.lastIndex
        for (i in poly.indices) {
            val a = poly[i]; val b = poly[j]
            if ((a[1] > y) != (b[1] > y) && x < (b[0] - a[0]) * (y - a[1]) / (b[1] - a[1]) + a[0]) c = !c
            j = i
        }
        return c
    }
    private val shownMvp = FloatArray(16)

    @Volatile private var shownW = 1
    @Volatile private var shownH = 1

    /** Screen position (px) of a world point as last drawn, or null if it is behind the camera. */
    fun toScreen(p: DoubleArray): FloatArray? {
        val v = floatArrayOf(p[0].toFloat(), p[1].toFloat(), p[2].toFloat(), 1f)
        val c = FloatArray(4)
        synchronized(shownMvp) { Matrix.multiplyMV(c, 0, shownMvp, 0, v, 0) }
        if (c[3] <= 1e-6f) return null
        return floatArrayOf((c[0] / c[3] + 1f) / 2f * shownW, (1f - c[1] / c[3]) / 2f * shownH)
    }
    /** Plane fixed by the feature (a hole moves on its face), or null to follow the view. */
    @Volatile var fixedPlane: IntArray? = null
        private set
    /** Plane in use while a move drag is under way. */
    @Volatile var lockedPlane: IntArray? = null

    fun setMarker(pos: DoubleArray?, axis: Int?, plane: IntArray? = null) {
        markerPos = pos?.let { floatArrayOf(it[0].toFloat(), it[1].toFloat(), it[2].toFloat()) }
        markerAxis = axis
        fixedPlane = plane
    }

    @Synchronized fun setMesh(m: MeshPayload) {
        pending = m
        meshTris = m.tris
        meshOwners = m.owners
        camera.onModel(m.bbox)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.165f, 0.173f, 0.188f, 1f) // Handy Slicer background
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        meshProg = program(MESH_VS, MESH_FS)
        lineProg = program(LINE_VS, LINE_FS)
        val ids = IntArray(4)
        GLES20.glGenBuffers(4, ids, 0)
        triBuf = ids[0]; edgeBuf = ids[1]; gridBuf = ids[2]; markerBuf = ids[3]
        val hb = IntArray(1)
        GLES20.glGenBuffers(1, hb, 0)
        hlBuf = hb[0]; hlBuilt = null
        // re-upload after context loss
        synchronized(this) { if (pending == null) lastMesh?.let { pending = it } }
        rebuildGrid()
    }

    private var lastMesh: MeshPayload? = null

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = max(1, w); height = max(1, h)
        GLES20.glViewport(0, 0, width, height)
    }

    private fun upload(buf: Int, data: FloatArray) {
        val fb = ByteBuffer.allocateDirect(max(4, data.size * 4)).order(ByteOrder.nativeOrder()).asFloatBuffer()
        fb.put(data).position(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buf)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.size * 4, fb, GLES20.GL_STATIC_DRAW)
    }

    private fun rebuildGrid() {
        val dx = bbox[3] - bbox[0]; val dy = bbox[4] - bbox[1]
        val size = max(20.0, max(dx, dy) * 1.6)
        val raw = size / 10
        val spacing = 10.0.pow(floor(log10(raw))).let { b -> listOf(1.0, 2.0, 5.0, 10.0).map { it * b }.first { it >= raw * 0.99 } }
        val half = (size / 2 / spacing).toInt() + 1
        val cx = floor(((bbox[0] + bbox[3]) / 2) / spacing) * spacing
        val cy = floor(((bbox[1] + bbox[4]) / 2) / spacing) * spacing
        val pts = ArrayList<Float>()
        for (i in -half..half) {
            val x = (cx + i * spacing).toFloat(); val y = (cy + i * spacing).toFloat()
            pts += listOf(x, (cy - half * spacing).toFloat(), 0f, x, (cy + half * spacing).toFloat(), 0f)
            pts += listOf((cx - half * spacing).toFloat(), y, 0f, (cx + half * spacing).toFloat(), y, 0f)
        }
        axisStart = pts.size / 3
        val a = (spacing * 2).toFloat()
        pts += listOf(0f, 0f, 0f, a, 0f, 0f, 0f, 0f, 0f, 0f, a, 0f, 0f, 0f, 0f, 0f, 0f, a)
        gridCount = pts.size / 3
        upload(gridBuf, pts.toFloatArray())
    }

    override fun onDrawFrame(gl: GL10?) {
        synchronized(this) {
            pending?.let { m ->
                upload(triBuf, m.tris); triCount = m.tris.size / 6
                upload(edgeBuf, m.edges); edgeCount = m.edges.size / 3
                bbox = m.bbox
                lastMesh = m
                pending = null
                rebuildGrid()
            }
        }
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        val aspect = width.toFloat() / height
        val r = camera.radius
        if (camera.ortho) {
            // the same scale at the target as the perspective view, so switching does not jump
            val h = camera.dist * tan(Math.toRadians(camera.fov / 2.0)).toFloat()
            Matrix.orthoM(proj, 0, -h * aspect, h * aspect, -h, h, camera.dist - r * 8 - 100f, camera.dist + r * 8 + 100f)
        } else {
            Matrix.perspectiveM(proj, 0, camera.fov, aspect, max(0.05f, camera.dist - r * 8), camera.dist + r * 8 + 100f)
        }
        val d = camera.eyeDir()
        val t = camera.target
        val ex = t[0] + d[0] * camera.dist; val ey = t[1] + d[1] * camera.dist; val ez = t[2] + d[2] * camera.dist
        val upZ = camera.upDir()
        Matrix.setLookAtM(view, 0, ex, ey, ez, t[0], t[1], t[2], upZ[0], upZ[1], upZ[2])
        Matrix.multiplyMM(mvp, 0, proj, 0, view, 0)
        synchronized(shownMvp) { System.arraycopy(mvp, 0, shownMvp, 0, 16) }
        shownW = width; shownH = height

        // grid + axes
        GLES20.glUseProgram(lineProg)
        val lp = GLES20.glGetAttribLocation(lineProg, "aPos")
        val lm = GLES20.glGetUniformLocation(lineProg, "uMVP")
        val lc = GLES20.glGetUniformLocation(lineProg, "uColor")
        GLES20.glUniformMatrix4fv(lm, 1, false, mvp, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, gridBuf)
        GLES20.glEnableVertexAttribArray(lp)
        GLES20.glVertexAttribPointer(lp, 3, GLES20.GL_FLOAT, false, 12, 0)
        GLES20.glUniform4f(lc, 0.34f, 0.36f, 0.40f, 1f)
        GLES20.glLineWidth(1f)
        GLES20.glDrawArrays(GLES20.GL_LINES, 0, axisStart)
        GLES20.glLineWidth(3f)
        GLES20.glUniform4f(lc, 0.85f, 0.2f, 0.2f, 1f)
        GLES20.glDrawArrays(GLES20.GL_LINES, axisStart, 2)
        GLES20.glUniform4f(lc, 0.2f, 0.65f, 0.25f, 1f)
        GLES20.glDrawArrays(GLES20.GL_LINES, axisStart + 2, 2)
        GLES20.glUniform4f(lc, 0.36f, 0.61f, 0.92f, 1f)
        GLES20.glDrawArrays(GLES20.GL_LINES, axisStart + 4, 2)

        // shaded model
        if (triCount > 0) {
            GLES20.glUseProgram(meshProg)
            val mp = GLES20.glGetAttribLocation(meshProg, "aPos")
            val mn = GLES20.glGetAttribLocation(meshProg, "aNor")
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(meshProg, "uMVP"), 1, false, mvp, 0)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(meshProg, "uView"), 1, false, view, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, triBuf)
            GLES20.glEnableVertexAttribArray(mp)
            GLES20.glEnableVertexAttribArray(mn)
            GLES20.glVertexAttribPointer(mp, 3, GLES20.GL_FLOAT, false, 24, 0)
            GLES20.glVertexAttribPointer(mn, 3, GLES20.GL_FLOAT, false, 24, 12)
            GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glPolygonOffset(1f, 1f)
            val ub = GLES20.glGetUniformLocation(meshProg, "uBase")
            GLES20.glUniform3f(ub, 0.72f, 0.74f, 0.77f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, triCount)
            // 1.54 the faces of the feature tapped (or picked in the tree): orange, drawn again over them
            val hf = hlFeature
            val shown = lastMesh
            if (hlBuilt != (shown to hf)) {
                hlBuilt = shown to hf
                val own = shown?.owners
                val tris = shown?.tris
                hlCount = 0
                if (hf >= 0 && own != null && tris != null && own.size * 18 == tris.size) {
                    val n = own.count { it.toInt() == hf }
                    val out = FloatArray(n * 18)
                    var o = 0
                    for (i in own.indices) if (own[i].toInt() == hf) { System.arraycopy(tris, i * 18, out, o, 18); o += 18 }
                    upload(hlBuf, out); hlCount = n * 3
                }
            }
            if (hlCount > 0) {
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, hlBuf)
                GLES20.glVertexAttribPointer(mp, 3, GLES20.GL_FLOAT, false, 24, 0)
                GLES20.glVertexAttribPointer(mn, 3, GLES20.GL_FLOAT, false, 24, 12)
                GLES20.glDepthFunc(GLES20.GL_LEQUAL)
                GLES20.glUniform3f(ub, 0.25f, 0.85f, 0.45f)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, hlCount)
                GLES20.glDepthFunc(GLES20.GL_LESS)
            }
            GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glDisableVertexAttribArray(mn)
        }
        // edges
        if (edgeCount > 0) {
            GLES20.glUseProgram(lineProg)
            GLES20.glUniformMatrix4fv(lm, 1, false, mvp, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, edgeBuf)
            GLES20.glEnableVertexAttribArray(lp)
            GLES20.glVertexAttribPointer(lp, 3, GLES20.GL_FLOAT, false, 12, 0)
            GLES20.glUniform4f(lc, 0.12f, 0.13f, 0.14f, 1f) // white edges
            GLES20.glLineWidth(2f)
            GLES20.glDrawArrays(GLES20.GL_LINES, 0, edgeCount)
        }
        fun lines(pts: List<Float>, mode: Int, width: Float, r: Float, g: Float, b: Float, a: Float, depth: Boolean) {
            if (pts.isEmpty()) return
            upload(markerBuf, pts.toFloatArray())
            if (depth) GLES20.glEnable(GLES20.GL_DEPTH_TEST) else GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glUseProgram(lineProg)
            GLES20.glUniformMatrix4fv(lm, 1, false, mvp, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, markerBuf)
            GLES20.glEnableVertexAttribArray(lp)
            GLES20.glVertexAttribPointer(lp, 3, GLES20.GL_FLOAT, false, 12, 0)
            GLES20.glLineWidth(width)
            GLES20.glUniform4f(lc, r, g, b, a)
            GLES20.glDrawArrays(mode, 0, pts.size / 3)
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        }
        fun p3(l: ArrayList<Float>, v: DoubleArray) { l += v[0].toFloat(); l += v[1].toFloat(); l += v[2].toFloat() }
        /** Point (x, y) of plane [pl], [lift] off it towards the eye's side. */
        fun pl3(l: ArrayList<Float>, pl: Plane, x: Double, y: Double, lift: Double) { p3(l, pl.toWorld(x, y, lift)) }
        // faces offered for a new shape: green, filled (even-odd, so holes stay open)
        val fs = faces
        if (fs.isNotEmpty()) {
            GLES20.glDepthFunc(GLES20.GL_LEQUAL)
            val lift = camera.radius * 0.002
            val edge = ArrayList<Float>()
            for (f in fs) {
                val fill = ArrayList<Float>()
                for (poly in f.parts) {
                    if (poly.size < 3) continue
                    val o = poly[0]
                    for (k in 1 until poly.size - 1) {
                        pl3(fill, f.plane, o[0], o[1], lift); pl3(fill, f.plane, poly[k][0], poly[k][1], lift)
                        pl3(fill, f.plane, poly[k + 1][0], poly[k + 1][1], lift)
                    }
                    for (k in poly.indices) {
                        val a = poly[k]; val b = poly[(k + 1) % poly.size]
                        pl3(edge, f.plane, a[0], a[1], lift); pl3(edge, f.plane, b[0], b[1], lift)
                    }
                }
                if (fill.isEmpty()) continue
                GLES20.glEnable(GLES20.GL_STENCIL_TEST)
                GLES20.glClear(GLES20.GL_STENCIL_BUFFER_BIT)
                GLES20.glColorMask(false, false, false, false)
                GLES20.glDepthMask(false)
                GLES20.glStencilFunc(GLES20.GL_ALWAYS, 0, 0xff)
                GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_INVERT)
                lines(fill, GLES20.GL_TRIANGLES, 1f, 0f, 0f, 0f, 1f, true)
                GLES20.glColorMask(true, true, true, true)
                GLES20.glStencilFunc(GLES20.GL_NOTEQUAL, 0, 0xff)
                GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_ZERO)
                lines(fill, GLES20.GL_TRIANGLES, 1f, 0.45f, 0.90f, 0.60f, 0.10f, true)
                GLES20.glDepthMask(true)
                GLES20.glDisable(GLES20.GL_STENCIL_TEST)
            }
            lines(edge, GLES20.GL_LINES, 2f, 0.49f, 0.88f, 0.63f, 0.45f, true)
            GLES20.glDepthFunc(GLES20.GL_LESS)
        }
        // 中空化: the faces left open filled orange, the others outlined light blue (tap a face to change it)
        val sfs = shellFaces
        if (sfs.isNotEmpty()) {
            GLES20.glDepthFunc(GLES20.GL_LEQUAL)
            val lift = camera.radius * 0.002
            val chosenEdge = ArrayList<Float>(); val otherEdge = ArrayList<Float>()
            val chosenSet = shellChosen
            sfs.forEachIndexed { i, f ->
                val on = i in chosenSet
                val fill = ArrayList<Float>()
                val edge = if (on) chosenEdge else otherEdge
                for (poly in f.parts) {
                    if (poly.size < 3) continue
                    val o = poly[0]
                    for (k in 1 until poly.size - 1) {
                        pl3(fill, f.plane, o[0], o[1], lift); pl3(fill, f.plane, poly[k][0], poly[k][1], lift)
                        pl3(fill, f.plane, poly[k + 1][0], poly[k + 1][1], lift)
                    }
                    for (k in poly.indices) {
                        val pa = poly[k]; val pb = poly[(k + 1) % poly.size]
                        pl3(edge, f.plane, pa[0], pa[1], lift); pl3(edge, f.plane, pb[0], pb[1], lift)
                    }
                }
                if (!on || fill.isEmpty()) return@forEachIndexed
                GLES20.glEnable(GLES20.GL_STENCIL_TEST)
                GLES20.glClear(GLES20.GL_STENCIL_BUFFER_BIT)
                GLES20.glColorMask(false, false, false, false)
                GLES20.glDepthMask(false)
                GLES20.glStencilFunc(GLES20.GL_ALWAYS, 0, 0xff)
                GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_INVERT)
                lines(fill, GLES20.GL_TRIANGLES, 1f, 0f, 0f, 0f, 1f, true)
                GLES20.glColorMask(true, true, true, true)
                GLES20.glStencilFunc(GLES20.GL_NOTEQUAL, 0, 0xff)
                GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_ZERO)
                lines(fill, GLES20.GL_TRIANGLES, 1f, 1f, 0.6f, 0.15f, 0.45f, true)
                GLES20.glDepthMask(true)
                GLES20.glDisable(GLES20.GL_STENCIL_TEST)
            }
            lines(otherEdge, GLES20.GL_LINES, 2f, 0.55f, 0.77f, 1f, 0.7f, true)
            lines(chosenEdge, GLES20.GL_LINES, 3.5f, 1f, 0.6f, 0.15f, 1f, true)
            GLES20.glDepthFunc(GLES20.GL_LESS)
        }
        // finished sketches: thin blue curves
        val cs = curves
        if (cs.isNotEmpty() && sketch == null) {
            val out = ArrayList<Float>()
            for (c in cs) {
                val lift = camera.radius * 0.002
                for (l in c.lines) for (k in 0 until l.size - 1) {
                    pl3(out, c.plane, l[k][0], l[k][1], lift); pl3(out, c.plane, l[k + 1][0], l[k + 1][1], lift)
                }
            }
            lines(out, GLES20.GL_LINES, 2.5f, 0.45f, 0.75f, 1f, 0.95f, false)
        }
        // profiles 押し出し can use: the chosen ones orange, the others light blue; holes left out (stencil)
        val ps = profiles
        if (ps.isNotEmpty()) {
            for (selected in listOf(false, true)) {
                val tris = ArrayList<Float>(); val edge = ArrayList<Float>()
                for (p in ps.filter { it.selected == selected }) {
                    val z = camera.radius * 0.003
                    val pl = p.plane
                    for (loop in p.loops) {
                        if (loop.size < 3) continue
                        val o = loop[0]
                        for (k in 1 until loop.size - 1) {
                            pl3(tris, pl, o[0], o[1], z); pl3(tris, pl, loop[k][0], loop[k][1], z)
                            pl3(tris, pl, loop[k + 1][0], loop[k + 1][1], z)
                        }
                        for (k in loop.indices) {
                            val a = loop[k]; val b = loop[(k + 1) % loop.size]
                            pl3(edge, pl, a[0], a[1], z); pl3(edge, pl, b[0], b[1], z)
                        }
                    }
                }
                if (tris.isEmpty()) continue
                GLES20.glEnable(GLES20.GL_STENCIL_TEST)
                GLES20.glClear(GLES20.GL_STENCIL_BUFFER_BIT)
                GLES20.glColorMask(false, false, false, false)
                GLES20.glStencilFunc(GLES20.GL_ALWAYS, 0, 0xff)
                GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_INVERT)
                lines(tris, GLES20.GL_TRIANGLES, 1f, 0f, 0f, 0f, 1f, false)
                GLES20.glColorMask(true, true, true, true)
                GLES20.glStencilFunc(GLES20.GL_NOTEQUAL, 0, 0xff)
                GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_ZERO)
                if (selected) lines(tris, GLES20.GL_TRIANGLES, 1f, 1f, 0.6f, 0.15f, 0.5f, false)
                else lines(tris, GLES20.GL_TRIANGLES, 1f, 0.35f, 0.7f, 1f, 0.22f, false)
                GLES20.glDisable(GLES20.GL_STENCIL_TEST)
                if (selected) lines(edge, GLES20.GL_LINES, 4f, 1f, 0.6f, 0.15f, 1f, false)
                else lines(edge, GLES20.GL_LINES, 2.5f, 0.45f, 0.75f, 1f, 0.95f, false)
            }
        }
        // edges a 丸め / 面取り can use: light blue, the chosen ones thick orange on top
        val el = edgeLines
        if (el.isNotEmpty()) {
            val ch = edgeChosen
            val thin = ArrayList<Float>(); val thick = ArrayList<Float>()
            el.forEachIndexed { i, l ->
                val out = if (i in ch) thick else thin
                for (k in 0 until l.size - 1) { p3(out, l[k]); p3(out, l[k + 1]) }
            }
            GLES20.glDepthFunc(GLES20.GL_LEQUAL)
            lines(thin, GLES20.GL_LINES, 3f, 0.45f, 0.75f, 1f, 0.9f, true)
            GLES20.glDepthFunc(GLES20.GL_LESS)
            lines(thick, GLES20.GL_LINES, 6f, 1f, 0.6f, 0.15f, 1f, false)
        }
        // axis of a 回転: a long orange dash-dot line
        axis?.let { (a, b) ->
            val d = DoubleArray(3) { b[it] - a[it] }
            val l = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]).coerceAtLeast(1e-9)
            val u = DoubleArray(3) { d[it] / l }
            val c = DoubleArray(3) { (a[it] + b[it]) / 2 }
            val half = camera.radius * 1.6
            val seg = camera.radius * 0.08
            val out = ArrayList<Float>()
            var t = -half
            while (t < half) {
                p3(out, DoubleArray(3) { c[it] + u[it] * t }); p3(out, DoubleArray(3) { c[it] + u[it] * minOf(half, t + seg) })
                t += seg * 1.6
            }
            lines(out, GLES20.GL_LINES, 3f, 1f, 0.6f, 0.15f, 1f, false)
        }
        // the sketch: chosen profiles filled (holes left out), curves yellow, points white, on top
        sketch?.let { sk ->
            val z = camera.radius * 0.003
            val pl = sk.plane
            if (sk.fills.isNotEmpty()) {
                // even-odd fill with the stencil: fans of every loop flip the stencil, then colour where it is set
                val tris = ArrayList<Float>()
                for (region in sk.fills) for (loop in region) {
                    if (loop.size < 3) continue
                    val o = loop[0]
                    for (k in 1 until loop.size - 1) {
                        pl3(tris, pl, o[0], o[1], z); pl3(tris, pl, loop[k][0], loop[k][1], z)
                        pl3(tris, pl, loop[k + 1][0], loop[k + 1][1], z)
                    }
                }
                if (tris.isNotEmpty()) {
                    GLES20.glEnable(GLES20.GL_STENCIL_TEST)
                    GLES20.glClear(GLES20.GL_STENCIL_BUFFER_BIT)
                    GLES20.glColorMask(false, false, false, false)
                    GLES20.glStencilFunc(GLES20.GL_ALWAYS, 0, 0xff)
                    GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_INVERT)
                    lines(tris, GLES20.GL_TRIANGLES, 1f, 0f, 0f, 0f, 1f, false)
                    GLES20.glColorMask(true, true, true, true)
                    GLES20.glStencilFunc(GLES20.GL_NOTEQUAL, 0, 0xff)
                    GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_ZERO)
                    lines(tris, GLES20.GL_TRIANGLES, 1f, 1f, 0.72f, 0.2f, 0.33f, false)
                    GLES20.glDisable(GLES20.GL_STENCIL_TEST)
                }
            }
            fun polylines(ls: List<List<DoubleArray>>): ArrayList<Float> {
                val out = ArrayList<Float>()
                for (l in ls) for (k in 0 until l.size - 1) {
                    pl3(out, pl, l[k][0], l[k][1], z); pl3(out, pl, l[k + 1][0], l[k + 1][1], z)
                }
                return out
            }
            lines(polylines(sk.dimLines.map { listOf(it.first, it.second) }), GLES20.GL_LINES, 2f, 0.86f, 0.89f, 0.94f, 0.7f, false)
            lines(polylines(sk.refLines), GLES20.GL_LINES, 2.5f, 0.78f, 0.55f, 1f, 0.85f, false)
            lines(polylines(sk.lines), GLES20.GL_LINES, 4f, 1f, 0.84f, 0.31f, 1f, false)
            lines(polylines(sk.heldLines), GLES20.GL_LINES, 4f, 0.93f, 0.95f, 1f, 1f, false)
            // what the constraint tree points at: a cyan band over the curves (wide lines are not drawn by every GPU)
            val band = ArrayList<Float>()
            val bw = camera.radius * 0.008
            for (l in sk.lit.filter { it.size > 2 || it[0] !== it[1] }) for (k in 0 until l.size - 1) {
                val p = l[k]; val q = l[k + 1]
                val dx = q[0] - p[0]; val dy = q[1] - p[1]
                val len = Math.hypot(dx, dy).takeIf { it > 1e-12 } ?: continue
                val nx = -dy / len * bw; val ny = dx / len * bw
                pl3(band, pl, p[0] + nx, p[1] + ny, z); pl3(band, pl, p[0] - nx, p[1] - ny, z); pl3(band, pl, q[0] + nx, q[1] + ny, z)
                pl3(band, pl, q[0] + nx, q[1] + ny, z); pl3(band, pl, p[0] - nx, p[1] - ny, z); pl3(band, pl, q[0] - nx, q[1] - ny, z)
            }
            lines(band, GLES20.GL_TRIANGLES, 1f, 0.3f, 0.85f, 1f, 0.9f, false)
            lines(polylines(sk.picked), GLES20.GL_LINES, 6f, 0.95f, 0.45f, 0.05f, 1f, false)
            val r = camera.radius * 0.02
            // reference points: small violet squares
            val sq = ArrayList<Float>()
            for (q in sk.refPoints) {
                val k = r * 0.7
                val c4 = listOf(doubleArrayOf(q[0] - k, q[1] - k), doubleArrayOf(q[0] + k, q[1] - k), doubleArrayOf(q[0] + k, q[1] + k), doubleArrayOf(q[0] - k, q[1] + k))
                for (i in 0 until 4) { pl3(sq, pl, c4[i][0], c4[i][1], z); pl3(sq, pl, c4[(i + 1) % 4][0], c4[(i + 1) % 4][1], z) }
            }
            lines(sq, GLES20.GL_LINES, 2.5f, 0.78f, 0.55f, 1f, 1f, false)
            fun crosses(ps: List<DoubleArray>, k: Double): ArrayList<Float> {
                val c = ArrayList<Float>()
                for (q in ps) {
                    pl3(c, pl, q[0] - r * k, q[1], z); pl3(c, pl, q[0] + r * k, q[1], z)
                    pl3(c, pl, q[0], q[1] - r * k, z); pl3(c, pl, q[0], q[1] + r * k, z)
                }
                return c
            }
            lines(crosses(sk.points, 1.0), GLES20.GL_LINES, 2.5f, 1f, 0.84f, 0.31f, 1f, false)
            lines(crosses(sk.heldPoints, 1.0), GLES20.GL_LINES, 2f, 0.93f, 0.95f, 1f, 0.95f, false)
            for (pk in sk.lit.filter { it.size == 2 && it[0] === it[1] }) {
                val c = pk[0]
                // a cyan disc (wide lines are not drawn by every GPU)
                val disc = ArrayList<Float>()
                for (k in 0 until 20) {
                    val t0 = 2 * Math.PI * k / 20; val t1 = 2 * Math.PI * (k + 1) / 20
                    pl3(disc, pl, c[0], c[1], z)
                    pl3(disc, pl, c[0] + r * 1.1 * cos(t0), c[1] + r * 1.1 * sin(t0), z)
                    pl3(disc, pl, c[0] + r * 1.1 * cos(t1), c[1] + r * 1.1 * sin(t1), z)
                }
                lines(disc, GLES20.GL_TRIANGLES, 1f, 0.3f, 0.85f, 1f, 0.85f, false)
            }
            lines(crosses(sk.pending, 1.8), GLES20.GL_LINES, 4f, 0.3f, 0.9f, 1f, 1f, false)
            // middles of the lines: small green diamonds
            val dm = ArrayList<Float>()
            for (q in sk.mids) {
                val k = r * 0.9
                val pts4 = listOf(doubleArrayOf(q[0] + k, q[1]), doubleArrayOf(q[0], q[1] + k), doubleArrayOf(q[0] - k, q[1]), doubleArrayOf(q[0], q[1] - k))
                for (i in 0 until 4) { pl3(dm, pl, pts4[i][0], pts4[i][1], z); pl3(dm, pl, pts4[(i + 1) % 4][0], pts4[(i + 1) % 4][1], z) }
            }
            lines(dm, GLES20.GL_LINES, 2.5f, 0.49f, 0.88f, 0.63f, 1f, false)
            // a picked point: an orange ring
            for (pk in sk.picked.filter { it.size == 2 && it[0] === it[1] }) {
                val c = pk[0]
                val ring = (0..24).map { val t = 2 * Math.PI * it / 24; doubleArrayOf(c[0] + r * 1.6 * cos(t), c[1] + r * 1.6 * sin(t)) }
                lines(polylines(listOf(ring)), GLES20.GL_LINES, 4f, 0.95f, 0.45f, 0.05f, 1f, false)
            }
        }
        // dimensions: the value being changed in yellow, the others light
        val ds = dims
        if (ds.isNotEmpty()) {
            val tick = camera.radius * 0.02
            for (active in listOf(false, true)) {
                val main = ArrayList<Float>(); val ext = ArrayList<Float>()
                for (d in ds.filter { it.active == active }) {
                    p3(main, d.a); p3(main, d.b)
                    for (end in listOf(d.a, d.b)) for (ax in 0..2) {
                        val q1 = end.copyOf(); val q2 = end.copyOf(); q1[ax] -= tick; q2[ax] += tick
                        p3(main, q1); p3(main, q2)
                    }
                    d.ext.forEach { p3(ext, it) }
                }
                if (active) {
                    lines(ext, GLES20.GL_LINES, 2f, 1f, 0.84f, 0.31f, 0.8f, false)
                    lines(main, GLES20.GL_LINES, 4f, 1f, 0.84f, 0.31f, 1f, false)
                } else {
                    lines(ext, GLES20.GL_LINES, 1f, 0.86f, 0.89f, 0.94f, 0.45f, false)
                    lines(main, GLES20.GL_LINES, 2f, 0.86f, 0.89f, 0.94f, 0.75f, false)
                }
            }
        }
        // the point the position is measured from: a yellow ring with a cross
        refHighlight?.let { (c, axis) ->
            val pts = ArrayList<Float>()
            val rr = camera.radius * 0.11f
            val u = (axis + 1) % 3; val v = (axis + 2) % 3
            for (k in 0 until 32) for (t in listOf(k, k + 1)) {
                val a = 2.0 * Math.PI * t / 32
                val q = c.copyOf(); q[u] += rr * cos(a); q[v] += rr * sin(a); p3(pts, q)
            }
            for (ax in 0..2) {
                val q1 = c.copyOf(); val q2 = c.copyOf(); q1[ax] -= rr * 0.6; q2[ax] += rr * 0.6; p3(pts, q1); p3(pts, q2)
            }
            lines(pts, GLES20.GL_LINES, 4f, 1f, 0.84f, 0.31f, 1f, false)
        }
        // marker: reference point of the selected feature, and the axis of the adjusted value (on top)
        markerPos?.let { p ->
            val s = camera.radius * 0.08f
            val pts = ArrayList<Float>()
            for (a in 0..2) {
                val q1 = p.copyOf(); val q2 = p.copyOf(); q1[a] -= s; q2[a] += s
                pts += listOf(q1[0], q1[1], q1[2], q2[0], q2[1], q2[2])
            }
            // adjusting: the axis of the value; moving: both axes of the plane
            val axes = if (moveMode) (lockedPlane ?: fixedPlane ?: camera.autoPlane()).toList()
            else listOfNotNull(markerAxis)
            for (ax in axes) {
                val l = camera.radius * 1.2f
                val q1 = p.copyOf(); val q2 = p.copyOf(); q1[ax] -= l; q2[ax] += l
                pts += listOf(q1[0], q1[1], q1[2], q2[0], q2[1], q2[2])
            }
            upload(markerBuf, pts.toFloatArray())
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glUseProgram(lineProg)
            GLES20.glUniformMatrix4fv(lm, 1, false, mvp, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, markerBuf)
            GLES20.glEnableVertexAttribArray(lp)
            GLES20.glVertexAttribPointer(lp, 3, GLES20.GL_FLOAT, false, 12, 0)
            GLES20.glLineWidth(4f)
            GLES20.glUniform4f(lc, 0.95f, 0.45f, 0.05f, 1f)
            GLES20.glDrawArrays(GLES20.GL_LINES, 0, 6)
            if (axes.isNotEmpty()) {
                GLES20.glLineWidth(3f)
                GLES20.glUniform4f(lc, 0.95f, 0.45f, 0.05f, 0.9f)
                GLES20.glDrawArrays(GLES20.GL_LINES, 6, 2 * axes.size)
            }
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        }
        // centres the position can be measured from: cyan rings, tap to pick
        val rp = refPoints
        if (rp.isNotEmpty()) {
            val pts = ArrayList<Float>()
            val r = camera.radius * 0.07f
            val n = 24
            for ((c, axis) in rp) {
                val u = (axis + 1) % 3; val v = (axis + 2) % 3
                for (k in 0 until n) {
                    for (t in listOf(k, k + 1)) {
                        val a = 2.0 * Math.PI * t / n
                        val q = floatArrayOf(c[0].toFloat(), c[1].toFloat(), c[2].toFloat())
                        q[u] += (r * cos(a)).toFloat(); q[v] += (r * sin(a)).toFloat()
                        pts += listOf(q[0], q[1], q[2])
                    }
                }
                // dot in the middle
                for (ax in 0..2) {
                    val q1 = floatArrayOf(c[0].toFloat(), c[1].toFloat(), c[2].toFloat()); val q2 = q1.copyOf()
                    q1[ax] -= r * 0.25f; q2[ax] += r * 0.25f
                    pts += listOf(q1[0], q1[1], q1[2], q2[0], q2[1], q2[2])
                }
            }
            upload(markerBuf, pts.toFloatArray())
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glUseProgram(lineProg)
            GLES20.glUniformMatrix4fv(lm, 1, false, mvp, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, markerBuf)
            GLES20.glEnableVertexAttribArray(lp)
            GLES20.glVertexAttribPointer(lp, 3, GLES20.GL_FLOAT, false, 12, 0)
            GLES20.glLineWidth(3f)
            GLES20.glUniform4f(lc, 0.31f, 0.76f, 0.97f, 1f)
            GLES20.glDrawArrays(GLES20.GL_LINES, 0, pts.size / 3)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        }
        onFrame?.invoke()
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        return s
    }

    private fun program(vs: String, fs: String): Int {
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        return p
    }

    companion object {
        const val MESH_VS = """
            uniform mat4 uMVP; uniform mat4 uView;
            attribute vec3 aPos; attribute vec3 aNor;
            varying vec3 vN;
            void main() { vN = mat3(uView) * aNor; gl_Position = uMVP * vec4(aPos, 1.0); }
        """
        const val MESH_FS = """
            precision mediump float;
            varying vec3 vN;
            uniform vec3 uBase;
            void main() {
              vec3 n = normalize(vN);
              if (!gl_FrontFacing) n = -n;
              // view-space lights: a headlight slightly above-left of the camera + a soft fill
              vec3 l1 = normalize(vec3(-0.25, 0.35, 1.0));
              vec3 l2 = normalize(vec3(0.7, -0.3, 0.5));
              float d = 0.28 + 0.62 * max(dot(n, l1), 0.0) + 0.18 * max(dot(n, l2), 0.0);
              float spec = pow(max(dot(reflect(-l1, n), vec3(0.0, 0.0, 1.0)), 0.0), 24.0) * 0.25;
              vec3 base = uBase;
              gl_FragColor = vec4(base * d + vec3(spec), 1.0);
            }
        """
        const val LINE_VS = """
            uniform mat4 uMVP; attribute vec3 aPos;
            void main() { gl_Position = uMVP * vec4(aPos, 1.0); }
        """
        const val LINE_FS = """
            precision mediump float; uniform vec4 uColor;
            void main() { gl_FragColor = uColor; }
        """
    }
}

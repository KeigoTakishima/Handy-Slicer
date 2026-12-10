package dev.pocketcad.gl

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import dev.pocketcad.data.PartMesh
import dev.pocketcad.data.Placed
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.IdentityHashMap
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** 1.32: a face or edge picked for a constraint, drawn over part [drawn] (its own frame) in [colour]. */
class AsmHl(val drawn: Int, val tris: FloatArray, val segs: FloatArray, val colour: Int)

/**
 * Parts placed together (an assembly, or one part as a preview), each in its colour; the chosen one brighter.
 * One finger turns the view, two fingers zoom and move it, a double tap shows everything, a tap picks a part.
 */
@SuppressLint("ViewConstructor")
class AsmView(context: Context) : GLSurfaceView(context) {
    private val r = AsmRenderer()

    /** A part was tapped (its index), or the empty space (-1). */
    var onPick: ((Int) -> Unit)? = null

    /** A part was tapped (index, the point hit in the part's own frame, about 10 dp there in mm), or the empty space (-1, null, 0). */
    var onPickAt: ((Int, DoubleArray?, Double) -> Unit)? = null

    /** 1.32: the part (drawn index) a finger may drag, or -1 (the finger turns the view). */
    var dragPart = -1

    /** The part being dragged: phase 0 start, 1 moved by (dx, dy, dz) mm in all since the start, 2 end. */
    var onPartDrag: ((Int, DoubleArray) -> Unit)? = null

    /** Faces / edges picked for a constraint, drawn over the parts. */
    fun setHighlights(h: List<AsmHl>) { r.highlights = h; requestRender() }

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 16, 4)
        preserveEGLContextOnPause = true
        setRenderer(r)
        renderMode = RENDERMODE_WHEN_DIRTY
        contentDescription = "3D ビュー"
    }

    private var shown: List<Placed>? = null

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw == 0 && w > 0) post { fit() }
    }

    /** The parts to draw ([selected]: index, or -1); the view fits them the first time. */
    fun setParts(parts: List<Placed>, selected: Int) {
        if (parts !== shown) {
            // fitted again when parts come or go (not when one is moved)
            val refit = (shown?.size ?: 0) != parts.size
            shown = parts
            r.parts = parts
            r.ground = parts.minOfOrNull { p -> worldBounds(p)[2] } ?: 0.0
            if (refit && parts.isNotEmpty()) fit()
        }
        r.selected = selected
        requestRender()
    }

    private fun worldBounds(p: Placed): DoubleArray {
        val b = p.mesh.bbox
        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var z0 = Double.MAX_VALUE
        var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE; var z1 = -Double.MAX_VALUE
        for (i in 0 until 8) {
            val x = if (i and 1 == 0) b[0] else b[3]; val y = if (i and 2 == 0) b[1] else b[4]; val z = if (i and 4 == 0) b[2] else b[5]
            val m = p.mat
            val wx = m[0] * x + m[1] * y + m[2] * z + m[3]; val wy = m[4] * x + m[5] * y + m[6] * z + m[7]; val wz = m[8] * x + m[9] * y + m[10] * z + m[11]
            x0 = min(x0, wx); y0 = min(y0, wy); z0 = min(z0, wz); x1 = max(x1, wx); y1 = max(y1, wy); z1 = max(z1, wz)
        }
        return doubleArrayOf(x0, y0, z0, x1, y1, z1)
    }

    /** Everything in sight, from the front right, a little above. */
    fun fit() {
        val ps = shown ?: return
        if (ps.isEmpty()) return
        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var z0 = Double.MAX_VALUE
        var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE; var z1 = -Double.MAX_VALUE
        for (p in ps) {
            val b = worldBounds(p)
            x0 = min(x0, b[0]); y0 = min(y0, b[1]); z0 = min(z0, b[2]); x1 = max(x1, b[3]); y1 = max(y1, b[4]); z1 = max(z1, b[5])
        }
        r.target = floatArrayOf(((x0 + x1) / 2).toFloat(), ((y0 + y1) / 2).toFloat(), ((z0 + z1) / 2).toFloat())
        val rad = max(1.0, 0.5 * sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0)))
        // the narrower of the two view angles (a tall screen is narrower across)
        val aspect = if (width > 0 && height > 0) width.toDouble() / height else 1.0
        val half = kotlin.math.atan(kotlin.math.tan(Math.toRadians(AsmRenderer.FOV / 2.0)) * min(1.0, aspect))
        r.dist = (rad / sin(half) * 1.05).toFloat()
        r.yaw = -35f
        r.pitch = 30f
        r.roll = 0f
        r.gridFor(x0, y0, x1, y1)
        requestRender()
    }

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            r.dist = (r.dist / d.scaleFactor).coerceIn(1f, 5000f)
            requestRender()
            return true
        }
    })
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean { fit(); return true }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val (k, p) = pickAt(e.x, e.y)
            onPick?.invoke(k)
            onPickAt?.invoke(k, p, lastTol)
            return true
        }
    })
    private var lastX = 0f
    private var lastY = 0f
    private var lastN = 0

    // dragging a part: the plane it moves in (a point, its normal) and where the finger first hit it
    private var dragging = false
    private var dragMoved = false
    private var dragO = DoubleArray(3)
    private var dragN = DoubleArray(3)
    private var dragFrom = DoubleArray(3)
    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f

    private fun onPlane(sx: Float, sy: Float): DoubleArray? {
        val (o, d) = r.ray(sx, sy, width, height) ?: return null
        val den = d[0] * dragN[0] + d[1] * dragN[1] + d[2] * dragN[2]
        if (abs(den) < 1e-6) return null
        val t = ((dragO[0] - o[0]) * dragN[0] + (dragO[1] - o[1]) * dragN[1] + (dragO[2] - o[2]) * dragN[2]) / den
        return doubleArrayOf(o[0] + d[0] * t, o[1] + d[1] * t, o[2] + d[2] * t)
    }

    /** A finger down on the part that may be dragged: it moves in the ground's plane (seen from above) or upright. */
    private fun startDrag(sx: Float, sy: Float): Boolean {
        if (dragPart < 0) return false
        val ps = shown ?: return false
        val (k, local) = pickAt(sx, sy)
        if (k != dragPart || local == null) return false
        val m = ps[k].mat
        dragO = doubleArrayOf(m[0] * local[0] + m[1] * local[1] + m[2] * local[2] + m[3],
            m[4] * local[0] + m[5] * local[1] + m[6] * local[2] + m[7], m[8] * local[0] + m[9] * local[1] + m[10] * local[2] + m[11])
        val (_, d) = r.ray(sx, sy, width, height) ?: return false
        dragN = if (abs(d[2]) > 0.3) doubleArrayOf(0.0, 0.0, 1.0) else {
            // seen from the side: upright, facing the eye (the finger moves it across and up / down)
            val l = sqrt(d[0] * d[0] + d[1] * d[1]); doubleArrayOf(d[0] / l, d[1] / l, 0.0)
        }
        dragFrom = onPlane(sx, sy) ?: return false
        dragging = true; dragMoved = false
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
            downX = e.x; downY = e.y
            startDrag(e.x, e.y)
        }
        // a second finger: zoom / move the view instead
        if (dragging && e.pointerCount > 1) {
            if (dragMoved) onPartDrag?.invoke(2, DoubleArray(3))
            dragging = false
        }
        if (dragging) {
            taps.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (!dragMoved && kotlin.math.hypot(e.x - downX, e.y - downY) < slop) return true
                    if (!dragMoved) { dragMoved = true; onPartDrag?.invoke(0, DoubleArray(3)) }
                    onPlane(e.x, e.y)?.let { p -> onPartDrag?.invoke(1, doubleArrayOf(p[0] - dragFrom[0], p[1] - dragFrom[1], p[2] - dragFrom[2])) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragMoved) onPartDrag?.invoke(2, DoubleArray(3))
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            return true
        }
        scaler.onTouchEvent(e)
        taps.onTouchEvent(e)
        val n = e.pointerCount
        var cx = 0f; var cy = 0f
        for (i in 0 until n) { cx += e.getX(i); cy += e.getY(i) }
        cx /= n; cy /= n
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> { lastX = cx; lastY = cy; lastN = n }
            MotionEvent.ACTION_MOVE -> {
                if (n != lastN) { lastX = cx; lastY = cy; lastN = n }
                val dx = cx - lastX; val dy = cy - lastY
                lastX = cx; lastY = cy
                if (n == 1) {
                    // 1.34: about the screen's axes (as the part's view)
                    r.orbit(dx * 0.35f, dy * 0.35f)
                } else {
                    val k = 2f * r.dist * tan(Math.toRadians(AsmRenderer.FOV / 2.0).toFloat()) / max(1, height)
                    val (rv, uv) = r.basis()
                    val t = r.target
                    r.target = floatArrayOf(t[0] + (-rv[0] * dx + uv[0] * dy) * k, t[1] + (-rv[1] * dx + uv[1] * dy) * k, t[2] + (-rv[2] * dx + uv[2] * dy) * k)
                }
                requestRender()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    /** The part under the screen point (nearest), or -1. */
    fun pick(sx: Float, sy: Float): Int = pickAt(sx, sy).first

    /** The part under the screen point (nearest) and the point hit on it in the part's own frame, or (-1, null). */
    fun pickAt(sx: Float, sy: Float): Pair<Int, DoubleArray?> {
        val ps = shown ?: return -1 to null
        val (o, d) = r.ray(sx, sy, width, height) ?: return -1 to null
        var best = -1; var bt = Double.MAX_VALUE; var bp: DoubleArray? = null
        for ((k, p) in ps.withIndex()) {
            val m = p.mat
            // the ray in the part's own frame (rigid placement: inverse = transposed rotation)
            val px = o[0] - m[3]; val py = o[1] - m[7]; val pz = o[2] - m[11]
            val lo = doubleArrayOf(m[0] * px + m[4] * py + m[8] * pz, m[1] * px + m[5] * py + m[9] * pz, m[2] * px + m[6] * py + m[10] * pz)
            val ld = doubleArrayOf(m[0] * d[0] + m[4] * d[1] + m[8] * d[2], m[1] * d[0] + m[5] * d[1] + m[9] * d[2], m[2] * d[0] + m[6] * d[1] + m[10] * d[2])
            val t = hit(p.mesh, lo, ld) ?: continue
            if (t < bt) { bt = t; best = k; bp = doubleArrayOf(lo[0] + ld[0] * t, lo[1] + ld[1] * t, lo[2] + ld[2] * t) }
        }
        // about 10 dp at the point hit, in mm (how near an edge a tap picks the edge)
        if (best >= 0) lastTol = 2 * bt * tan(Math.toRadians(AsmRenderer.FOV / 2.0)) / max(1, height) * 10 * resources.displayMetrics.density
        return best to bp
    }

    private var lastTol = 1.0

    private fun hit(m: PartMesh, o: DoubleArray, d: DoubleArray): Double? {
        val t = m.tris
        var best: Double? = null
        var i = 0
        while (i + 17 < t.size) {
            val ax = t[i].toDouble(); val ay = t[i + 1].toDouble(); val az = t[i + 2].toDouble()
            val e1x = t[i + 6] - ax; val e1y = t[i + 7] - ay; val e1z = t[i + 8] - az
            val e2x = t[i + 12] - ax; val e2y = t[i + 13] - ay; val e2z = t[i + 14] - az
            val px = d[1] * e2z - d[2] * e2y; val py = d[2] * e2x - d[0] * e2z; val pz = d[0] * e2y - d[1] * e2x
            val det = e1x * px + e1y * py + e1z * pz
            if (abs(det) > 1e-12) {
                val inv = 1 / det
                val sx = o[0] - ax; val sy = o[1] - ay; val sz = o[2] - az
                val u = (sx * px + sy * py + sz * pz) * inv
                if (u in 0.0..1.0) {
                    val qx = sy * e1z - sz * e1y; val qy = sz * e1x - sx * e1z; val qz = sx * e1y - sy * e1x
                    val v = (d[0] * qx + d[1] * qy + d[2] * qz) * inv
                    if (v >= 0 && u + v <= 1) {
                        val tt = (e2x * qx + e2y * qy + e2z * qz) * inv
                        if (tt > 0 && (best == null || tt < best)) best = tt
                    }
                }
            }
            i += 18
        }
        return best
    }
}

class AsmRenderer : GLSurfaceView.Renderer {
    companion object { const val FOV = 30.0 }

    @Volatile var parts: List<Placed> = emptyList()
    @Volatile var highlights: List<AsmHl> = emptyList()
    @Volatile var selected = -1
    @Volatile var ground = 0.0
    @Volatile var target = floatArrayOf(0f, 0f, 0f)
    @Volatile var dist = 100f
    @Volatile var yaw = -35f
    @Volatile var pitch = 30f
    /** the view's twist about the line of sight (degrees), from turning it about the screen's axes */
    @Volatile var roll = 0f

    private fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    private fun unit(a: FloatArray): FloatArray { val l = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]).coerceAtLeast(1e-9f); return floatArrayOf(a[0] / l, a[1] / l, a[2] / l) }
    private fun rot(v: FloatArray, k: FloatArray, deg: Float): FloatArray {
        val a = Math.toRadians(deg.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        val kv = cross(k, v); val d = k[0] * v[0] + k[1] * v[1] + k[2] * v[2]
        return FloatArray(3) { v[it] * c + kv[it] * s + k[it] * d * (1 - c) }
    }
    private fun upNoRoll(): FloatArray {
        val y = Math.toRadians(yaw.toDouble()); val p = Math.toRadians(pitch.toDouble())
        return floatArrayOf((-sin(p) * sin(y)).toFloat(), (sin(p) * cos(y)).toFloat(), cos(p).toFloat())
    }

    /** Screen up (with the twist). */
    fun up(): FloatArray = if (roll == 0f) upNoRoll() else rot(upNoRoll(), eye(), roll)

    /** Screen right and up. */
    fun basis(): Pair<FloatArray, FloatArray> {
        val e = eye(); val u = up()
        return unit(cross(floatArrayOf(-e[0], -e[1], -e[2]), u)) to u
    }

    /** Turns the view by [dx] degrees about the screen's up axis and [dy] about its right axis. */
    fun orbit(dx: Float, dy: Float) {
        var e = eye(); var u = up()
        val rr = unit(cross(floatArrayOf(-e[0], -e[1], -e[2]), u))
        e = rot(e, u, -dx)
        e = rot(e, rr, -dy); u = rot(u, rr, -dy)
        e = unit(e); u = unit(u)
        val ez = e[2].coerceIn(-1f, 1f)
        pitch = Math.toDegrees(kotlin.math.asin(ez.toDouble())).toFloat()
        if (abs(ez) > 0.99999f) {
            // straight down / up: the yaw whose up is u
            yaw = Math.toDegrees(if (ez > 0) kotlin.math.atan2(-u[0].toDouble(), u[1].toDouble()) else kotlin.math.atan2(u[0].toDouble(), -u[1].toDouble())).toFloat()
            roll = 0f
            return
        }
        // eye = (sin y cos p, -cos y cos p, sin p)
        yaw = Math.toDegrees(kotlin.math.atan2(e[0].toDouble(), -e[1].toDouble())).toFloat()
        val u0 = upNoRoll()
        val c = cross(u0, u)
        roll = Math.toDegrees(kotlin.math.atan2((c[0] * e[0] + c[1] * e[1] + c[2] * e[2]).toDouble(),
            (u0[0] * u[0] + u0[1] * u[1] + u0[2] * u[2]).toDouble())).toFloat()
    }

    private class Bufs(val tri: Int, val triCount: Int, val edge: Int, val edgeCount: Int)
    private val bufs = IdentityHashMap<PartMesh, Bufs>()
    private var prog = 0
    private var lineProg = 0
    private var w = 1
    private var h = 1
    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val vp = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    @Volatile private var grid = FloatArray(0)

    private val vs = """
        uniform mat4 uMvp; uniform mat4 uModel; uniform vec3 uColor; uniform vec3 uLight;
        attribute vec3 aPos; attribute vec3 aNrm;
        varying vec3 vCol;
        void main() {
            vec3 n = normalize((uModel * vec4(aNrm, 0.0)).xyz);
            float d = abs(dot(n, uLight));
            vCol = uColor * (0.38 + 0.62 * d);
            gl_Position = uMvp * vec4(aPos, 1.0);
        }
    """.trimIndent()
    private val fs = "precision mediump float; varying vec3 vCol; void main() { gl_FragColor = vec4(vCol, 1.0); }"
    private val lvs = "uniform mat4 uMvp; attribute vec3 aPos; void main() { gl_Position = uMvp * vec4(aPos, 1.0); }"
    private val lfs = "precision mediump float; uniform vec4 uColor; void main() { gl_FragColor = uColor; }"

    private fun program(v: String, f: String): Int {
        fun sh(t: Int, s: String) = GLES20.glCreateShader(t).also { GLES20.glShaderSource(it, s); GLES20.glCompileShader(it) }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, sh(GLES20.GL_VERTEX_SHADER, v))
        GLES20.glAttachShader(p, sh(GLES20.GL_FRAGMENT_SHADER, f))
        GLES20.glLinkProgram(p)
        return p
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.165f, 0.173f, 0.188f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        prog = program(vs, fs)
        lineProg = program(lvs, lfs)
        bufs.clear()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        w = max(1, width); h = max(1, height)
        GLES20.glViewport(0, 0, w, h)
    }

    /** Lines of the ground under the parts (every 1, 2, 5, 10 ... mm, about 10 across). */
    fun gridFor(x0: Double, y0: Double, x1: Double, y1: Double) {
        val size = max(20.0, max(x1 - x0, y1 - y0) * 1.6)
        val raw = size / 10
        val sp = 10.0.pow(floor(log10(raw))).let { b -> listOf(1.0, 2.0, 5.0, 10.0).map { it * b }.first { it >= raw * 0.99 } }
        val half = (size / 2 / sp).toInt() + 1
        val cx = floor((x0 + x1) / 2 / sp) * sp; val cy = floor((y0 + y1) / 2 / sp) * sp
        val z = ground.toFloat()
        val l = ArrayList<Float>()
        for (i in -half..half) {
            val a = (cx + i * sp).toFloat(); val b = (cy + i * sp).toFloat()
            l += listOf(a, (cy - half * sp).toFloat(), z, a, (cy + half * sp).toFloat(), z)
            l += listOf((cx - half * sp).toFloat(), b, z, (cx + half * sp).toFloat(), b, z)
        }
        grid = l.toFloatArray()
    }

    private fun buf(data: FloatArray): Int {
        val ids = IntArray(1)
        GLES20.glGenBuffers(1, ids, 0)
        val fb = ByteBuffer.allocateDirect(max(4, data.size * 4)).order(ByteOrder.nativeOrder()).asFloatBuffer()
        fb.put(data).position(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, ids[0])
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.size * 4, fb, GLES20.GL_STATIC_DRAW)
        return ids[0]
    }

    private fun bufsOf(m: PartMesh): Bufs = bufs.getOrPut(m) { Bufs(buf(m.tris), m.tris.size / 6, buf(m.edges), m.edges.size / 3) }

    private fun eye(): FloatArray {
        val yr = Math.toRadians(yaw.toDouble()); val pr = Math.toRadians(pitch.toDouble())
        return floatArrayOf((sin(yr) * cos(pr)).toFloat(), (-cos(yr) * cos(pr)).toFloat(), sin(pr).toFloat())
    }

    private fun matrices(view: FloatArray, proj: FloatArray, vp: FloatArray, aspect: Float) {
        val e = eye()
        val t = target
        val d = dist
        val u = up()
        Matrix.setLookAtM(view, 0, t[0] + e[0] * d, t[1] + e[1] * d, t[2] + e[2] * d, t[0], t[1], t[2], u[0], u[1], u[2])
        Matrix.perspectiveM(proj, 0, FOV.toFloat(), aspect, max(0.1f, d * 0.01f), d * 20f)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
    }

    /** The ray (origin, direction) through a screen point. */
    fun ray(sx: Float, sy: Float, vw: Int, vh: Int): Pair<DoubleArray, DoubleArray>? {
        val vp = FloatArray(16)
        matrices(FloatArray(16), FloatArray(16), vp, max(1, vw).toFloat() / max(1, vh))
        val inv = FloatArray(16)
        if (!Matrix.invertM(inv, 0, vp, 0)) return null
        val nx = 2f * sx / max(1, vw) - 1f; val ny = 1f - 2f * sy / max(1, vh)
        val a = FloatArray(4); val b = FloatArray(4)
        Matrix.multiplyMV(a, 0, inv, 0, floatArrayOf(nx, ny, -1f, 1f), 0)
        Matrix.multiplyMV(b, 0, inv, 0, floatArrayOf(nx, ny, 1f, 1f), 0)
        val o = doubleArrayOf((a[0] / a[3]).toDouble(), (a[1] / a[3]).toDouble(), (a[2] / a[3]).toDouble())
        val f = doubleArrayOf((b[0] / b[3]).toDouble(), (b[1] / b[3]).toDouble(), (b[2] / b[3]).toDouble())
        val d = doubleArrayOf(f[0] - o[0], f[1] - o[1], f[2] - o[2])
        val l = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
        return o to doubleArrayOf(d[0] / l, d[1] / l, d[2] / l)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        matrices(view, proj, vp, w.toFloat() / h)
        // buffers of parts no longer shown
        val live = IdentityHashMap<PartMesh, Boolean>().apply { parts.forEach { put(it.mesh, true) } }
        val gone = bufs.keys.filter { !live.containsKey(it) }
        for (m in gone) bufs.remove(m)?.let { GLES20.glDeleteBuffers(2, intArrayOf(it.tri, it.edge), 0) }
        val ps = parts
        val sel = selected
        // the ground
        val g = grid
        if (g.isNotEmpty()) {
            GLES20.glUseProgram(lineProg)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(lineProg, "uMvp"), 1, false, vp, 0)
            GLES20.glUniform4f(GLES20.glGetUniformLocation(lineProg, "uColor"), 0.34f, 0.36f, 0.40f, 1f)
            val a = GLES20.glGetAttribLocation(lineProg, "aPos")
            val fb = ByteBuffer.allocateDirect(g.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(g); position(0) }
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            GLES20.glEnableVertexAttribArray(a)
            GLES20.glVertexAttribPointer(a, 3, GLES20.GL_FLOAT, false, 12, fb)
            GLES20.glDrawArrays(GLES20.GL_LINES, 0, g.size / 3)
            GLES20.glDisableVertexAttribArray(a)
        }
        val e = eye()
        val ll = sqrt(e[0] * e[0] + e[1] * e[1] + (e[2] + 0.6f) * (e[2] + 0.6f))
        for ((k, p) in ps.withIndex()) {
            val b = bufsOf(p.mesh)
            val m = p.mat
            Matrix.setIdentityM(model, 0)
            // column-major 4 × 4 from the 3 × 4 row-major placement
            model[0] = m[0].toFloat(); model[1] = m[4].toFloat(); model[2] = m[8].toFloat()
            model[4] = m[1].toFloat(); model[5] = m[5].toFloat(); model[6] = m[9].toFloat()
            model[8] = m[2].toFloat(); model[9] = m[6].toFloat(); model[10] = m[10].toFloat()
            model[12] = m[3].toFloat(); model[13] = m[7].toFloat(); model[14] = m[11].toFloat()
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            val c = p.colour
            val dim = sel >= 0 && k != sel
            val f = if (dim) 0.55f else if (k == sel) 1.15f else 1f
            GLES20.glUseProgram(prog)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMvp"), 1, false, mvp, 0)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uModel"), 1, false, model, 0)
            GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uColor"),
                min(1f, ((c shr 16) and 255) / 255f * f), min(1f, ((c shr 8) and 255) / 255f * f), min(1f, (c and 255) / 255f * f))
            GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uLight"), e[0] / ll, e[1] / ll, (e[2] + 0.6f) / ll)
            val aPos = GLES20.glGetAttribLocation(prog, "aPos")
            val aNrm = GLES20.glGetAttribLocation(prog, "aNrm")
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, b.tri)
            GLES20.glEnableVertexAttribArray(aPos); GLES20.glEnableVertexAttribArray(aNrm)
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 24, 0)
            GLES20.glVertexAttribPointer(aNrm, 3, GLES20.GL_FLOAT, false, 24, 12)
            GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glPolygonOffset(1f, 1f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, b.triCount)
            GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glDisableVertexAttribArray(aPos); GLES20.glDisableVertexAttribArray(aNrm)
            if (b.edgeCount > 0) {
                GLES20.glUseProgram(lineProg)
                GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(lineProg, "uMvp"), 1, false, mvp, 0)
                if (k == sel) GLES20.glUniform4f(GLES20.glGetUniformLocation(lineProg, "uColor"), 1f, 0.75f, 0.3f, 1f)
                else GLES20.glUniform4f(GLES20.glGetUniformLocation(lineProg, "uColor"), 0.12f, 0.13f, 0.14f, 1f)
                val a = GLES20.glGetAttribLocation(lineProg, "aPos")
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, b.edge)
                GLES20.glEnableVertexAttribArray(a)
                GLES20.glVertexAttribPointer(a, 3, GLES20.GL_FLOAT, false, 12, 0)
                GLES20.glLineWidth(if (k == sel) 3f else 1.5f)
                GLES20.glDrawArrays(GLES20.GL_LINES, 0, b.edgeCount)
                GLES20.glDisableVertexAttribArray(a)
            }
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        }
        // the faces / edges picked for a constraint: over the parts (faces see-through, edges always in sight)
        val hs = highlights
        if (hs.isNotEmpty()) {
            GLES20.glUseProgram(lineProg)
            val uM = GLES20.glGetUniformLocation(lineProg, "uMvp")
            val uC = GLES20.glGetUniformLocation(lineProg, "uColor")
            val a = GLES20.glGetAttribLocation(lineProg, "aPos")
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            GLES20.glEnableVertexAttribArray(a)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            for (hl in hs) {
                val p = ps.getOrNull(hl.drawn) ?: continue
                val m = p.mat
                Matrix.setIdentityM(model, 0)
                model[0] = m[0].toFloat(); model[1] = m[4].toFloat(); model[2] = m[8].toFloat()
                model[4] = m[1].toFloat(); model[5] = m[5].toFloat(); model[6] = m[9].toFloat()
                model[8] = m[2].toFloat(); model[9] = m[6].toFloat(); model[10] = m[10].toFloat()
                model[12] = m[3].toFloat(); model[13] = m[7].toFloat(); model[14] = m[11].toFloat()
                Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
                GLES20.glUniformMatrix4fv(uM, 1, false, mvp, 0)
                val cr = ((hl.colour shr 16) and 255) / 255f; val cg = ((hl.colour shr 8) and 255) / 255f; val cb = (hl.colour and 255) / 255f
                if (hl.tris.isNotEmpty()) {
                    val fb = ByteBuffer.allocateDirect(hl.tris.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(hl.tris); position(0) }
                    GLES20.glVertexAttribPointer(a, 3, GLES20.GL_FLOAT, false, 12, fb)
                    GLES20.glUniform4f(uC, cr, cg, cb, 0.55f)
                    GLES20.glDepthFunc(GLES20.GL_LEQUAL)
                    GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
                    GLES20.glPolygonOffset(-2f, -2f)
                    GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, hl.tris.size / 3)
                    GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
                    GLES20.glDepthFunc(GLES20.GL_LESS)
                }
                if (hl.segs.isNotEmpty()) {
                    val fb = ByteBuffer.allocateDirect(hl.segs.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(hl.segs); position(0) }
                    GLES20.glVertexAttribPointer(a, 3, GLES20.GL_FLOAT, false, 12, fb)
                    GLES20.glDisable(GLES20.GL_DEPTH_TEST)
                    GLES20.glUniform4f(uC, cr, cg, cb, 1f)
                    GLES20.glLineWidth(5f)
                    GLES20.glDrawArrays(GLES20.GL_LINES, 0, hl.segs.size / 3)
                    GLES20.glEnable(GLES20.GL_DEPTH_TEST)
                }
            }
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glDisableVertexAttribArray(a)
        }
    }
}

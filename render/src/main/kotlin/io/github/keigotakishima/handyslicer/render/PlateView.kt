package io.github.keigotakishima.handyslicer.render

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import android.view.ViewConfiguration
import io.github.keigotakishima.handyslicer.core.math.Vec3
import io.github.keigotakishima.handyslicer.core.model.Scene
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import kotlin.math.hypot

/**
 * プレートを表示し、タッチ操作を受け付けるビュー。
 * - 1 本指で部品をドラッグ: 部品を移動
 * - 1 本指で空き部分をドラッグ: 視点を回転
 * - 2 本指: ピンチで拡大縮小、平行移動で視点を移動
 * - タップ: 部品の選択（空き部分なら選択解除）
 * 編集のルールは持たず、何が起きたかを [Listener] に通知するだけ。
 */
@SuppressLint("ViewConstructor")
class PlateView(context: Context) : GLSurfaceView(context) {

    interface Listener {
        /** タップされた部品（なければ null）と三角形番号。 */
        fun onTap(objectId: Long?, triangle: Int)
        fun onDragStart(objectId: Long)
        fun onDrag(objectId: Long, dx: Float, dy: Float)
        fun onDragEnd(objectId: Long)
        fun onCameraChanged(camera: OrbitCamera) {}
    }

    var listener: Listener? = null

    /** false にすると部品のドラッグ移動を無効にする（「面で置く」モードなど）。 */
    var objectDragEnabled: Boolean = true

    private val renderer = PlateRenderer()
    private var scene = Scene()
    private var selectedId: Long? = null
    private var outsideIds: Set<Long> = emptySet()
    private var preview: PreviewFrame? = null
    var camera: OrbitCamera = OrbitCamera.forPrinter(scene.printer)
        private set

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(MultisampleConfigChooser())
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    /** ユーザーが視点を動かしたか（動かしていなければ画面サイズ変更時に自動で合わせ直す）。 */
    private var cameraTouched = false

    private val aspect: Float get() = if (width > 0 && height > 0) width.toFloat() / height else 1f

    fun setContent(scene: Scene, selectedId: Long?, outsideIds: Set<Long>) {
        val printerChanged = scene.printer != this.scene.printer
        this.scene = scene
        this.selectedId = selectedId
        this.outsideIds = outsideIds
        if (printerChanged) {
            camera = OrbitCamera.forPrinter(scene.printer, aspect = aspect)
            cameraTouched = false
        }
        pushFrame()
    }

    /** Shows sliced toolpaths instead of the objects (null: back to the objects). */
    fun setPreview(preview: PreviewFrame?) {
        this.preview = preview
        pushFrame()
    }

    fun setCamera(camera: OrbitCamera) {
        this.camera = camera
        cameraTouched = true
        pushFrame()
    }

    fun showPreset(preset: ViewPreset) {
        camera = OrbitCamera.forPrinter(scene.printer, preset, aspect)
        cameraTouched = false
        pushFrame()
        listener?.onCameraChanged(camera)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!cameraTouched) {
            camera = OrbitCamera.forPrinter(scene.printer, aspect = aspect)
            pushFrame()
        }
    }

    private fun pushFrame() {
        renderer.frame = RenderFrame(scene, selectedId, camera, outsideIds, preview)
        requestRender()
        onAngles?.invoke(camera.yawDegrees, camera.pitchDegrees)
    }

    // ---- the view cube's moves (as in the CAD part) ----

    /** The camera's (yaw, pitch) whenever it changes (on the main thread), for the view cube. */
    var onAngles: ((Float, Float) -> Unit)? = null
    private var anim: android.animation.ValueAnimator? = null

    /** Turns smoothly to look from (yaw, pitch), the shorter way round. */
    fun animateTo(yaw: Float, pitch: Float) {
        anim?.cancel()
        val y0 = camera.yawDegrees
        val p0 = camera.pitchDegrees
        var dy = (yaw - y0) % 360f
        if (dy > 180f) dy -= 360f
        if (dy < -180f) dy += 360f
        val p1 = pitch.coerceIn(-89f, 89.5f)
        cameraTouched = true
        anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                camera = camera.copy(yawDegrees = y0 + dy * t, pitchDegrees = p0 + (p1 - p0) * t)
                pushFrame()
            }
            start()
        }
    }

    private fun snappedYaw() = Math.round(camera.yawDegrees / 90f) * 90f
    private fun snappedPitch() = when { camera.pitchDegrees > 45f -> 90f; camera.pitchDegrees < -45f -> -90f; else -> 0f }

    /** ▲ ▼ ◀ ▶: 90° towards that side, from the nearest face view. */
    fun stepView(dir: Int) {
        val y = snappedYaw()
        val p = snappedPitch()
        when (dir) {
            0 -> if (p >= 90f) animateTo(y + 180f, 0f) else animateTo(y, p + 90f)
            1 -> if (p <= -90f) animateTo(y + 180f, 0f) else animateTo(y, p - 90f)
            2 -> animateTo(y - 90f, 0f)
            else -> animateTo(y + 90f, 0f)
        }
    }

    /** ↺ ↻: 90° about the vertical axis, keeping the tilt. */
    fun turnView(sign: Int) = animateTo(camera.yawDegrees - 90f * sign, camera.pitchDegrees)

    /** 全体表示: [b] framed, the direction kept (the plate when there is nothing). */
    fun fitView(b: io.github.keigotakishima.handyslicer.core.math.Aabb?) {
        anim?.cancel()
        val base = OrbitCamera.forPrinter(scene.printer, aspect = aspect)
        camera = if (b == null || b.isEmpty) camera.copy(target = base.target, distance = base.distance) else camera.fit(b, aspect)
        cameraTouched = true
        pushFrame()
    }

    // ---- タッチ処理 ----

    private enum class Mode { NONE, PENDING, DRAG_OBJECT, ORBIT, MULTI, IGNORE }

    private var mode = Mode.NONE
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var downHit: PickHit? = null
    private var grabZ = 0f
    private var lastPlanePoint: Vec3? = null
    private var lastSpan = 0f
    private var lastFocusX = 0f
    private var lastFocusY = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = Mode.PENDING
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                downHit = Picking.pick(scene, camera.ray(e.x, e.y, width, height))
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (mode == Mode.DRAG_OBJECT) downHit?.let { listener?.onDragEnd(it.objectId) }
                if (e.pointerCount == 2) {
                    mode = Mode.MULTI
                    lastSpan = span(e)
                    lastFocusX = (e.getX(0) + e.getX(1)) / 2f
                    lastFocusY = (e.getY(0) + e.getY(1)) / 2f
                }
            }

            MotionEvent.ACTION_MOVE -> when (mode) {
                Mode.PENDING -> {
                    if (hypot(e.x - downX, e.y - downY) > touchSlop) {
                        val hit = downHit
                        if (hit != null && objectDragEnabled) {
                            mode = Mode.DRAG_OBJECT
                            grabZ = hit.point.z
                            lastPlanePoint = Picking.intersectHorizontalPlane(camera.ray(downX, downY, width, height), grabZ)
                            listener?.onDragStart(hit.objectId)
                            dragTo(e.x, e.y)
                        } else {
                            mode = Mode.ORBIT
                            orbitTo(e.x, e.y)
                        }
                    }
                }
                Mode.DRAG_OBJECT -> dragTo(e.x, e.y)
                Mode.ORBIT -> orbitTo(e.x, e.y)
                Mode.MULTI -> if (e.pointerCount >= 2) {
                    val s = span(e)
                    val fx = (e.getX(0) + e.getX(1)) / 2f
                    val fy = (e.getY(0) + e.getY(1)) / 2f
                    var c = camera
                    if (lastSpan > 10f && s > 10f) c = c.zoom(lastSpan / s)
                    c = c.pan(fx - lastFocusX, fy - lastFocusY, height)
                    lastSpan = s; lastFocusX = fx; lastFocusY = fy
                    camera = c
                    cameraTouched = true
                    pushFrame()
                }
                else -> Unit
            }

            MotionEvent.ACTION_POINTER_UP -> {
                // 2 本指から 1 本指に戻ったら、指を離すまで何もしない（視点が跳ねるのを防ぐ）
                mode = Mode.IGNORE
                listener?.onCameraChanged(camera)
            }

            MotionEvent.ACTION_UP -> {
                when (mode) {
                    Mode.PENDING -> {
                        performClick()
                        listener?.onTap(downHit?.objectId, downHit?.triangle ?: -1)
                    }
                    Mode.DRAG_OBJECT -> downHit?.let { listener?.onDragEnd(it.objectId) }
                    Mode.ORBIT -> listener?.onCameraChanged(camera)
                    else -> Unit
                }
                mode = Mode.NONE
            }

            MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.DRAG_OBJECT) downHit?.let { listener?.onDragEnd(it.objectId) }
                mode = Mode.NONE
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun dragTo(x: Float, y: Float) {
        val hit = downHit ?: return
        val p = Picking.intersectHorizontalPlane(camera.ray(x, y, width, height), grabZ) ?: return
        val prev = lastPlanePoint
        lastPlanePoint = p
        if (prev != null) listener?.onDrag(hit.objectId, p.x - prev.x, p.y - prev.y)
    }

    private fun orbitTo(x: Float, y: Float) {
        camera = camera.orbit(-(x - lastX) * 0.35f, (y - lastY) * 0.35f)
        cameraTouched = true
        lastX = x; lastY = y
        pushFrame()
    }

    private fun span(e: MotionEvent) = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

    /** 4x MSAA を試し、無理なら通常の設定に戻す。 */
    private class MultisampleConfigChooser : EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            val egl3Bit = 0x40 // EGL_OPENGL_ES3_BIT_KHR
            val withMsaa = intArrayOf(
                EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_ALPHA_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, 24, EGL10.EGL_RENDERABLE_TYPE, egl3Bit,
                EGL10.EGL_SAMPLE_BUFFERS, 1, EGL10.EGL_SAMPLES, 4, EGL10.EGL_NONE,
            )
            val plain = intArrayOf(
                EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_ALPHA_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, 16, EGL10.EGL_RENDERABLE_TYPE, egl3Bit, EGL10.EGL_NONE,
            )
            for (attrs in listOf(withMsaa, plain)) {
                val configs = arrayOfNulls<EGLConfig>(1)
                val num = IntArray(1)
                if (egl.eglChooseConfig(display, attrs, configs, 1, num) && num[0] > 0 && configs[0] != null) {
                    return configs[0]!!
                }
            }
            throw IllegalStateException("OpenGL ES 3.0 の表示設定が見つかりません")
        }
    }
}

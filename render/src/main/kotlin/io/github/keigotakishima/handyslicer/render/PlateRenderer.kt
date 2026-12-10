package io.github.keigotakishima.handyslicer.render

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import io.github.keigotakishima.handyslicer.core.math.Aabb
import io.github.keigotakishima.handyslicer.core.math.Mat4
import io.github.keigotakishima.handyslicer.core.model.Mesh
import io.github.keigotakishima.handyslicer.core.model.PrinterProfile
import io.github.keigotakishima.handyslicer.core.model.Scene
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** 描画に必要な状態のスナップショット（UI スレッドで作り、GL スレッドで読む）。 */
data class RenderFrame(
    val scene: Scene,
    val selectedId: Long?,
    val camera: OrbitCamera,
    /** 造形範囲からはみ出している部品の ID。 */
    val outsideIds: Set<Long> = emptySet(),
    /** When set, the sliced toolpaths are drawn instead of the objects. */
    val preview: PreviewFrame? = null,
)

/** What to show of a sliced plate: layers 0..[topLayer], without [hidden] features. */
data class PreviewFrame(
    val toolpaths: Toolpaths,
    val topLayer: Int,
    val hidden: Set<ToolpathFeature> = emptySet(),
    /** Only [topLayer], without the layers below it. */
    val singleLayer: Boolean = false,
    /** Within [topLayer]: drawn up to this move (index into [Toolpaths.moveEnds]), with the nozzle there; -1: all. */
    val move: Int = -1,
    /** Monitor: the layers above [topLayer] see-through (topLayer -1: all of them, nothing printed yet). */
    val ghostAbove: Boolean = false,
)

/** OpenGL ES 3.0 でプレートと部品を描く。 */
internal class PlateRenderer : GLSurfaceView.Renderer {

    @Volatile
    var frame: RenderFrame? = null

    private var width = 1
    private var height = 1

    private var meshProgram = 0
    private var lineProgram = 0
    private val gpuMeshes = HashMap<Long, GpuBuffer>()
    private var plate: PlateGeometry? = null
    private var selectionBox = 0
    private var toolpathProgram = 0
    private var gpuToolpaths: Pair<Toolpaths, Int>? = null
    private var nozzleBuffer: GpuBuffer? = null

    private class GpuBuffer(val vbo: Int, val vertexCount: Int)
    private class PlateGeometry(
        val printer: PrinterProfile,
        val fill: GpuBuffer,
        val grid: GpuBuffer,
        val gridMajor: GpuBuffer,
        val border: GpuBuffer,
        val volume: GpuBuffer,
        /** Axes, their letters and "FRONT", each with its color. */
        val marks: List<Pair<GpuBuffer, FloatArray>>,
    )

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // コンテキストが作り直された場合、古い GPU 資源は無効になっている
        gpuMeshes.clear()
        plate = null
        gpuToolpaths = null
        nozzleBuffer = null
        toolpathProgram = Shaders.link(Shaders.TOOLPATH_VS, Shaders.MESH_FS_VARYING_COLOR)
        meshProgram = Shaders.link(Shaders.MESH_VS, Shaders.MESH_FS)
        lineProgram = Shaders.link(Shaders.LINE_VS, Shaders.LINE_FS)
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        selectionBox = ids[0]
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE) // STL の面の向きが揃っていないことがあるため両面描画
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w.coerceAtLeast(1)
        height = h.coerceAtLeast(1)
        GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClearColor(0.165f, 0.173f, 0.188f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val f = frame ?: return
        val viewProj = f.camera.projection(width.toFloat() / height) * f.camera.view()

        drawPlate(f.scene.printer, viewProj)

        if (f.preview != null) {
            drawToolpaths(f.preview, viewProj)
            return
        }

        val used = HashSet<Long>()
        GLES30.glUseProgram(meshProgram)
        for (o in f.scene.objects) {
            val buf = gpuMeshes.getOrPut(o.mesh.id) { upload(o.mesh) }
            used.add(o.mesh.id)
            val model = o.transform.matrix()
            val color = when {
                o.id == f.selectedId -> Palette.SELECTED
                o.id in f.outsideIds -> Palette.OUTSIDE
                else -> Palette.objectColor(o.colorIndex)
            }
            drawMesh(buf, model, viewProj, color)
        }
        // 使われなくなったメッシュを解放
        val stale = gpuMeshes.keys.filter { it !in used }
        for (id in stale) {
            GLES30.glDeleteBuffers(1, intArrayOf(gpuMeshes.remove(id)!!.vbo), 0)
        }

        f.selectedId?.let { id -> f.scene.find(id)?.let { drawBox(it.worldBounds, viewProj, Palette.SELECTION_BOX) } }
    }

    private fun drawToolpaths(p: PreviewFrame, viewProj: Mat4) {
        val tp = p.toolpaths
        val vbo = gpuToolpaths?.takeIf { it.first === tp }?.second ?: run {
            gpuToolpaths?.let { GLES30.glDeleteBuffers(1, intArrayOf(it.second), 0) }
            val ids = IntArray(1)
            GLES30.glGenBuffers(1, ids, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
            tp.vertices.position(0)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, tp.vertices.limit(), tp.vertices, GLES30.GL_STATIC_DRAW)
            gpuToolpaths = tp to ids[0]
            ids[0]
        }
        if (tp.layerCount == 0) return
        if (p.ghostAbove) { drawMonitor(p, tp, vbo, viewProj); return }
        val top = p.topLayer.coerceIn(0, tp.layerCount - 1)
        val moveShown = p.move.takeIf { it >= 0 && it < tp.moveEnds.size && it in tp.movesOf(top) }
        val count = if (moveShown != null) tp.moveEnds[moveShown] else tp.layerEnds[top]
        val topStart = if (top == 0) 0 else tp.layerEnds[top - 1]
        var mask = 0
        for (h in p.hidden) mask = mask or (1 shl h.ordinal)
        val colors = FloatArray(ToolpathFeature.entries.size * 3)
        for (ft in ToolpathFeature.entries) {
            colors[ft.ordinal * 3] = ((ft.rgb shr 16) and 0xFF) / 255f
            colors[ft.ordinal * 3 + 1] = ((ft.rgb shr 8) and 0xFF) / 255f
            colors[ft.ordinal * 3 + 2] = (ft.rgb and 0xFF) / 255f
        }
        GLES30.glUseProgram(toolpathProgram)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(toolpathProgram, "uMvp"), 1, false, viewProj.m, 0)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(toolpathProgram, "uColors"), ToolpathFeature.entries.size, colors, 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(toolpathProgram, "uHidden"), mask)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, Toolpaths.BYTES_PER_VERTEX, 0)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_BYTE, true, Toolpaths.BYTES_PER_VERTEX, 12)
        GLES30.glVertexAttribPointer(2, 1, GLES30.GL_UNSIGNED_BYTE, false, Toolpaths.BYTES_PER_VERTEX, 15)
        // Lower layers in their own colors (a little darker), the current (top) layer brightened toward white so it stands out.
        val shade = GLES30.glGetUniformLocation(toolpathProgram, "uShade")
        val lift = GLES30.glGetUniformLocation(toolpathProgram, "uLift")
        val desat = GLES30.glGetUniformLocation(toolpathProgram, "uDesat")
        GLES30.glUniform1f(GLES30.glGetUniformLocation(toolpathProgram, "uAlpha"), 1f)
        if (topStart > 0 && !p.singleLayer) {
            GLES30.glUniform1f(shade, 0.86f)
            GLES30.glUniform1f(lift, 0f)
            GLES30.glUniform1f(desat, 0f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, topStart)
        }
        GLES30.glUniform1f(shade, 1.12f)
        GLES30.glUniform1f(lift, 0.18f)
        GLES30.glUniform1f(desat, 0f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, topStart, count - topStart)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        // the nozzle at the end of the move shown
        if (moveShown != null) {
            val nozzle = nozzleBuffer ?: makeBuffer(NozzleMark.triangles(), 6).also { nozzleBuffer = it }
            val px = tp.movePositions[moveShown * 3]; val py = tp.movePositions[moveShown * 3 + 1]; val pz = tp.movePositions[moveShown * 3 + 2]
            GLES30.glUseProgram(meshProgram)
            drawMesh(nozzle, Mat4.translation(io.github.keigotakishima.handyslicer.core.math.Vec3(px, py, pz)), viewProj, Palette.NOZZLE)
        }
    }

    /** Monitor: layers printed solid (the one printing brighter), the rest of the part see-through. */
    private fun drawMonitor(p: PreviewFrame, tp: Toolpaths, vbo: Int, viewProj: Mat4) {
        val top = p.topLayer.coerceIn(-1, tp.layerCount - 1)
        val printedEnd = if (top < 0) 0 else tp.layerEnds[top]
        val topStart = if (top <= 0) 0 else tp.layerEnds[top - 1]
        val total = tp.layerEnds[tp.layerCount - 1]
        bindToolpaths(p, vbo, viewProj)
        val shade = GLES30.glGetUniformLocation(toolpathProgram, "uShade")
        val lift = GLES30.glGetUniformLocation(toolpathProgram, "uLift")
        val desat = GLES30.glGetUniformLocation(toolpathProgram, "uDesat")
        val alpha = GLES30.glGetUniformLocation(toolpathProgram, "uAlpha")
        GLES30.glUniform1f(alpha, 1f)
        if (topStart > 0) {
            GLES30.glUniform1f(shade, 0.86f); GLES30.glUniform1f(lift, 0f); GLES30.glUniform1f(desat, 0f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, topStart)
        }
        if (printedEnd > topStart) {
            GLES30.glUniform1f(shade, 1.12f); GLES30.glUniform1f(lift, 0.18f); GLES30.glUniform1f(desat, 0f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, topStart, printedEnd - topStart)
        }
        if (total > printedEnd) {
            // see-through: no depth writes, so the printed part shows through it
            GLES30.glDepthMask(false)
            GLES30.glUniform1f(shade, 0.9f); GLES30.glUniform1f(lift, 0.35f); GLES30.glUniform1f(desat, 0.85f)
            GLES30.glUniform1f(alpha, 0.10f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, printedEnd, total - printedEnd)
            GLES30.glDepthMask(true)
            GLES30.glUniform1f(alpha, 1f)
        }
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun bindToolpaths(p: PreviewFrame, vbo: Int, viewProj: Mat4) {
        var mask = 0
        for (h in p.hidden) mask = mask or (1 shl h.ordinal)
        val colors = FloatArray(ToolpathFeature.entries.size * 3)
        for (ft in ToolpathFeature.entries) {
            colors[ft.ordinal * 3] = ((ft.rgb shr 16) and 0xFF) / 255f
            colors[ft.ordinal * 3 + 1] = ((ft.rgb shr 8) and 0xFF) / 255f
            colors[ft.ordinal * 3 + 2] = (ft.rgb and 0xFF) / 255f
        }
        GLES30.glUseProgram(toolpathProgram)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(toolpathProgram, "uMvp"), 1, false, viewProj.m, 0)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(toolpathProgram, "uColors"), ToolpathFeature.entries.size, colors, 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(toolpathProgram, "uHidden"), mask)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, Toolpaths.BYTES_PER_VERTEX, 0)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_BYTE, true, Toolpaths.BYTES_PER_VERTEX, 12)
        GLES30.glVertexAttribPointer(2, 1, GLES30.GL_UNSIGNED_BYTE, false, Toolpaths.BYTES_PER_VERTEX, 15)
    }

    private fun drawMesh(buf: GpuBuffer, model: Mat4, viewProj: Mat4, color: FloatArray) {
        val mvp = viewProj * model
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(meshProgram, "uMvp"), 1, false, mvp.m, 0)
        GLES30.glUniformMatrix3fv(GLES30.glGetUniformLocation(meshProgram, "uNormalMat"), 1, false, model.normalMatrix(), 0)
        GLES30.glUniform4fv(GLES30.glGetUniformLocation(meshProgram, "uColor"), 1, color, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buf.vbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 24, 0)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 24, 12)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, buf.vertexCount)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun drawLines(buf: GpuBuffer, viewProj: Mat4, color: FloatArray, width: Float = 1f) {
        GLES30.glUseProgram(lineProgram)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(lineProgram, "uMvp"), 1, false, viewProj.m, 0)
        GLES30.glUniform4fv(GLES30.glGetUniformLocation(lineProgram, "uColor"), 1, color, 0)
        GLES30.glLineWidth(width)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buf.vbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
        GLES30.glDrawArrays(GLES30.GL_LINES, 0, buf.vertexCount)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun drawPlate(printer: PrinterProfile, viewProj: Mat4) {
        val p = plate?.takeIf { it.printer == printer } ?: buildPlate(printer).also { old ->
            plate?.let { prev ->
                GLES30.glDeleteBuffers(5, intArrayOf(prev.fill.vbo, prev.grid.vbo, prev.gridMajor.vbo, prev.border.vbo, prev.volume.vbo), 0)
                for ((b, _) in prev.marks) GLES30.glDeleteBuffers(1, intArrayOf(b.vbo), 0)
            }
            plate = old
        }
        GLES30.glUseProgram(meshProgram)
        // プレート面は少しだけ下げて、部品の底面とちらつかないようにする
        drawMesh(p.fill, Mat4.IDENTITY, viewProj, Palette.PLATE)
        for ((b, color) in p.marks) drawMesh(b, Mat4.IDENTITY, viewProj, color)
        GLES30.glDepthMask(false)
        drawLines(p.grid, viewProj, Palette.GRID)
        drawLines(p.gridMajor, viewProj, Palette.GRID_MAJOR)
        drawLines(p.border, viewProj, Palette.BORDER, 2f)
        drawLines(p.volume, viewProj, Palette.VOLUME)
        GLES30.glDepthMask(true)
    }

    private fun drawBox(b: Aabb, viewProj: Mat4, color: FloatArray) {
        val v = boxLines(b)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, selectionBox)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, v.size * 4, floatBuffer(v), GLES30.GL_DYNAMIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glDepthFunc(GLES30.GL_ALWAYS)
        drawLines(GpuBuffer(selectionBox, v.size / 3), viewProj, color, 2f)
        GLES30.glDepthFunc(GLES30.GL_LESS)
    }

    private fun buildPlate(printer: PrinterProfile): PlateGeometry {
        val x = printer.bedX; val y = printer.bedY; val z = -0.05f
        val fill = floatArrayOf(
            0f, 0f, z, 0f, 0f, 1f, x, 0f, z, 0f, 0f, 1f, x, y, z, 0f, 0f, 1f,
            0f, 0f, z, 0f, 0f, 1f, x, y, z, 0f, 0f, 1f, 0f, y, z, 0f, 0f, 1f,
        )
        val grid = ArrayList<Float>()
        val major = ArrayList<Float>()
        val gz = 0.02f
        var gx = 10f
        while (gx < x - 0.01f) {
            (if (gx.toInt() % 50 == 0) major else grid).addAll(listOf(gx, 0f, gz, gx, y, gz)); gx += 10f
        }
        var gy = 10f
        while (gy < y - 0.01f) {
            (if (gy.toInt() % 50 == 0) major else grid).addAll(listOf(0f, gy, gz, x, gy, gz)); gy += 10f
        }
        val border = floatArrayOf(0f, 0f, gz, x, 0f, gz, x, 0f, gz, x, y, gz, x, y, gz, 0f, y, gz, 0f, y, gz, 0f, 0f, gz)
        val volume = boxLines(Aabb(io.github.keigotakishima.handyslicer.core.math.Vec3(0f, 0f, 0f), io.github.keigotakishima.handyslicer.core.math.Vec3(x, y, printer.maxZ)))
        return PlateGeometry(
            printer,
            makeBuffer(fill, 6),
            makeBuffer(grid.toFloatArray(), 3),
            makeBuffer(major.toFloatArray(), 3),
            makeBuffer(border, 3),
            makeBuffer(volume, 3),
            PlateMarks.build(x, y).map { (data, color) -> makeBuffer(data, 6) to color },
        )
    }

    private fun boxLines(b: Aabb): FloatArray {
        val (x0, y0, z0) = b.min
        val (x1, y1, z1) = b.max
        return floatArrayOf(
            x0, y0, z0, x1, y0, z0, x1, y0, z0, x1, y1, z0, x1, y1, z0, x0, y1, z0, x0, y1, z0, x0, y0, z0,
            x0, y0, z1, x1, y0, z1, x1, y0, z1, x1, y1, z1, x1, y1, z1, x0, y1, z1, x0, y1, z1, x0, y0, z1,
            x0, y0, z0, x0, y0, z1, x1, y0, z0, x1, y0, z1, x1, y1, z0, x1, y1, z1, x0, y1, z0, x0, y1, z1,
        )
    }

    private fun makeBuffer(data: FloatArray, floatsPerVertex: Int): GpuBuffer {
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, floatBuffer(data), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        return GpuBuffer(ids[0], data.size / floatsPerVertex)
    }

    /** メッシュを「位置 + 面法線」の頂点列にして GPU に送る。 */
    private fun upload(mesh: Mesh): GpuBuffer {
        val p = mesh.positions
        val n = mesh.faceNormals
        val bb = ByteBuffer.allocateDirect(mesh.triangleCount * 3 * 6 * 4).order(ByteOrder.nativeOrder())
        val fb = bb.asFloatBuffer()
        for (t in 0 until mesh.triangleCount) {
            val nx = n[t * 3]; val ny = n[t * 3 + 1]; val nz = n[t * 3 + 2]
            for (v in 0 until 3) {
                val i = t * 9 + v * 3
                fb.put(p[i]).put(p[i + 1]).put(p[i + 2]).put(nx).put(ny).put(nz)
            }
        }
        fb.position(0)
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, bb.capacity(), fb, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        return GpuBuffer(ids[0], mesh.triangleCount * 3)
    }

    private fun floatBuffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(data); position(0) }
}

internal object Palette {
    val PLATE = floatArrayOf(0.24f, 0.25f, 0.28f, 1f)
    val GRID = floatArrayOf(0.34f, 0.36f, 0.40f, 1f)
    val GRID_MAJOR = floatArrayOf(0.45f, 0.48f, 0.53f, 1f)
    val BORDER = floatArrayOf(0.62f, 0.66f, 0.72f, 1f)
    val VOLUME = floatArrayOf(0.40f, 0.43f, 0.48f, 0.5f)
    val SELECTED = floatArrayOf(0.25f, 0.85f, 0.45f, 1f)
    val SELECTION_BOX = floatArrayOf(0.35f, 1f, 0.55f, 1f)
    val OUTSIDE = floatArrayOf(0.45f, 0.50f, 0.62f, 1f)
    val NOZZLE = floatArrayOf(1f, 1f, 1f, 1f)
    private val objects = arrayOf(
        floatArrayOf(0.96f, 0.64f, 0.22f, 1f),
        floatArrayOf(0.38f, 0.66f, 0.96f, 1f),
        floatArrayOf(0.86f, 0.86f, 0.86f, 1f),
        floatArrayOf(0.95f, 0.42f, 0.48f, 1f),
        floatArrayOf(0.70f, 0.56f, 0.96f, 1f),
        floatArrayOf(0.98f, 0.86f, 0.34f, 1f),
    )

    fun objectColor(index: Int): FloatArray = objects[((index % objects.size) + objects.size) % objects.size]
}

internal object Shaders {
    const val MESH_VS = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
uniform mat4 uMvp;
uniform mat3 uNormalMat;
out vec3 vNormal;
void main() {
    vNormal = uNormalMat * aNormal;
    gl_Position = uMvp * vec4(aPos, 1.0);
}
"""

    const val MESH_FS = """#version 300 es
precision mediump float;
in vec3 vNormal;
uniform vec4 uColor;
out vec4 fragColor;
void main() {
    vec3 n = normalize(vNormal);
    if (!gl_FrontFacing) n = -n;
    vec3 l1 = normalize(vec3(-0.45, -0.65, 0.85));
    vec3 l2 = normalize(vec3(0.6, 0.45, 0.35));
    float d = max(dot(n, l1), 0.0) * 0.62 + max(dot(n, l2), 0.0) * 0.22 + 0.30;
    fragColor = vec4(uColor.rgb * d, uColor.a);
}
"""

    const val TOOLPATH_VS = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in float aFeature;
uniform mat4 uMvp;
uniform vec3 uColors[32];
uniform int uHidden;
uniform float uShade;
uniform float uLift;
uniform float uDesat;
uniform float uAlpha;
out vec3 vNormal;
out vec4 vColor;
void main() {
    int f = int(aFeature + 0.5);
    vNormal = aNormal;
    vec3 c = uColors[f];
    c = mix(c, vec3(dot(c, vec3(0.299, 0.587, 0.114))), uDesat);
    vColor = vec4(mix(c * uShade, vec3(1.0), uLift), uAlpha);
    if (((uHidden >> f) & 1) != 0) {
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0); // outside the clip volume: not drawn
    } else {
        gl_Position = uMvp * vec4(aPos, 1.0);
    }
}
"""

    const val MESH_FS_VARYING_COLOR = """#version 300 es
precision mediump float;
in vec3 vNormal;
in vec4 vColor;
out vec4 fragColor;
void main() {
    vec3 n = normalize(vNormal);
    if (!gl_FrontFacing) n = -n;
    vec3 l1 = normalize(vec3(-0.45, -0.65, 0.85));
    vec3 l2 = normalize(vec3(0.6, 0.45, 0.35));
    // Bright, flat-ish lighting: toolpath colors should read as in Bambu Studio.
    float d = max(dot(n, l1), 0.0) * 0.32 + max(dot(n, l2), 0.0) * 0.14 + 0.74;
    fragColor = vec4(min(vColor.rgb * d, vec3(1.0)), vColor.a);
}
"""

    const val LINE_VS = """#version 300 es
layout(location = 0) in vec3 aPos;
uniform mat4 uMvp;
void main() {
    gl_Position = uMvp * vec4(aPos, 1.0);
}
"""

    const val LINE_FS = """#version 300 es
precision mediump float;
uniform vec4 uColor;
out vec4 fragColor;
void main() {
    fragColor = uColor;
}
"""

    fun link(vs: String, fs: String): Int {
        val v = compile(GLES30.GL_VERTEX_SHADER, vs)
        val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, v)
        GLES30.glAttachShader(p, f)
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) Log.e("HandySlicer", "link: " + GLES30.glGetProgramInfoLog(p))
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) Log.e("HandySlicer", "compile: " + GLES30.glGetShaderInfoLog(s))
        return s
    }
}

/** A small nozzle: an upside-down cone (tip at the origin), 1.2 mm across, 2.5 mm tall. */
internal object NozzleMark {
    fun triangles(): FloatArray {
        val out = ArrayList<Float>()
        val n = 16; val r = 0.6f; val h = 2.5f
        for (i in 0 until n) {
            val a0 = 2 * Math.PI * i / n; val a1 = 2 * Math.PI * (i + 1) / n
            val x0 = (r * kotlin.math.cos(a0)).toFloat(); val y0 = (r * kotlin.math.sin(a0)).toFloat()
            val x1 = (r * kotlin.math.cos(a1)).toFloat(); val y1 = (r * kotlin.math.sin(a1)).toFloat()
            val am = (a0 + a1) / 2
            val nx = kotlin.math.cos(am).toFloat() * 0.97f; val ny = kotlin.math.sin(am).toFloat() * 0.97f; val nz = -0.24f
            out.addAll(listOf(0f, 0f, 0f, nx, ny, nz, x0, y0, h, nx, ny, nz, x1, y1, h, nx, ny, nz))
            out.addAll(listOf(0f, 0f, h, 0f, 0f, 1f, x1, y1, h, 0f, 0f, 1f, x0, y0, h, 0f, 0f, 1f))
        }
        return out.toFloatArray()
    }
}

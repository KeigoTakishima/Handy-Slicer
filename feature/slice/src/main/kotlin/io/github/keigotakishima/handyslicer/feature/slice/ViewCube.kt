package io.github.keigotakishima.handyslicer.feature.slice

// The view cube of the CAD part (dev.pocketcad.ui.ViewCube), for the slicer's 3D views.

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** The camera angles the view cube shows, updated as the 3D view turns. */
internal class CamAngles {
    var yaw by androidx.compose.runtime.mutableFloatStateOf(-55f)
    var pitch by androidx.compose.runtime.mutableFloatStateOf(28f)
    var roll by androidx.compose.runtime.mutableFloatStateOf(0f)
}

/** [ViewCube] reading [angles] itself, so only the cube is redrawn while the view turns. */
@Composable
internal fun LiveViewCube(
    angles: CamAngles,
    onView: (Float, Float) -> Unit, onStep: (Int) -> Unit, onTurn: (Int) -> Unit,
    modifier: Modifier = Modifier,
) = ViewCube(angles.yaw, angles.pitch, onView, onStep, onTurn, modifier, angles.roll)

/** A face of the view cube: its name, outward normal and the camera angles (yaw, pitch) that look at it. */
internal class CubeFace(val name: String, val n: DoubleArray, val yaw: Float, val pitch: Float)

internal val CUBE_FACES = listOf(
    CubeFace("上", doubleArrayOf(0.0, 0.0, 1.0), -90f, 90f),
    CubeFace("下", doubleArrayOf(0.0, 0.0, -1.0), -90f, -90f),
    CubeFace("前", doubleArrayOf(0.0, -1.0, 0.0), -90f, 0f),
    CubeFace("後", doubleArrayOf(0.0, 1.0, 0.0), 90f, 0f),
    CubeFace("右", doubleArrayOf(1.0, 0.0, 0.0), 0f, 0f),
    CubeFace("左", doubleArrayOf(-1.0, 0.0, 0.0), 180f, 0f),
)

/** A face as seen now: corners on screen (relative to the cube centre, y down), how much it faces the eye. */
private class SeenFace(val face: CubeFace, val pts: List<Offset>, val centre: Offset, val facing: Double)

/** Same view basis as the 3D view's camera: right and up for (yaw, pitch). */
private fun basis(yaw: Float, pitch: Float, roll: Float = 0f): Triple<DoubleArray, DoubleArray, DoubleArray> {
    val y = Math.toRadians(yaw.toDouble()); val p = Math.toRadians(pitch.toDouble())
    val e = doubleArrayOf(cos(p) * cos(y), cos(p) * sin(y), sin(p))
    val f = doubleArrayOf(-e[0], -e[1], -e[2])
    // screen up turns with the yaw, also looking straight down (as the camera's)
    val upRef = doubleArrayOf(-sin(p) * cos(y), -sin(p) * sin(y), cos(p))
    fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    val r0 = cross(f, upRef)
    val l = sqrt(r0[0] * r0[0] + r0[1] * r0[1] + r0[2] * r0[2]).coerceAtLeast(1e-9)
    val right0 = doubleArrayOf(r0[0] / l, r0[1] / l, r0[2] / l)
    val up0 = cross(right0, f)
    if (roll == 0f) return Triple(right0, up0, e)
    // twisted about the line of sight (as the camera's roll)
    val a = Math.toRadians(roll.toDouble())
    val eu = cross(e, up0)
    val up = DoubleArray(3) { up0[it] * cos(a) + eu[it] * sin(a) }
    return Triple(cross(f, up), up, e)
}

private fun seenFaces(yaw: Float, pitch: Float, s: Float, roll: Float = 0f): List<SeenFace> {
    val (right, up, eye) = basis(yaw, pitch, roll)
    fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    fun scr(v: DoubleArray) = Offset((dot(v, right) * s).toFloat(), (-dot(v, up) * s).toFloat())
    return CUBE_FACES.mapNotNull { f ->
        val facing = dot(f.n, eye)
        if (facing < 0.03) return@mapNotNull null
        // two axes along the face
        val a = if (kotlin.math.abs(f.n[2]) > 0.5) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, 0.0, 1.0)
        val b = doubleArrayOf(f.n[1] * a[2] - f.n[2] * a[1], f.n[2] * a[0] - f.n[0] * a[2], f.n[0] * a[1] - f.n[1] * a[0])
        val corners = listOf(1.0 to 1.0, -1.0 to 1.0, -1.0 to -1.0, 1.0 to -1.0).map { (u, v) ->
            scr(DoubleArray(3) { f.n[it] + a[it] * u + b[it] * v })
        }
        SeenFace(f, corners, scr(f.n), facing)
    }.sortedBy { it.facing }
}

private fun inside(pts: List<Offset>, p: Offset): Boolean {
    var c = false
    var j = pts.lastIndex
    for (i in pts.indices) {
        val a = pts[i]; val b = pts[j]
        if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) c = !c
        j = i
    }
    return c
}

/**
 * The view cube (as in Fusion and Bambu Studio), turned with the 3D view: tap a face to look at it from there.
 * ▲ ▼ ◀ ▶ turn the view 90° towards that side (from the nearest face view), ↺ ↻ turn it 90° about the
 * vertical axis keeping its tilt.
 */
@Composable
internal fun ViewCube(
    yaw: Float, pitch: Float,
    onView: (Float, Float) -> Unit, onStep: (Int) -> Unit, onTurn: (Int) -> Unit,
    modifier: Modifier = Modifier, roll: Float = 0f,
) {
    val density = LocalDensity.current
    val half = with(density) { 16.dp.toPx() }  // 1.44: about 3/4 of the size it was
    val latestView by rememberUpdatedState(onView)
    val latestYaw by rememberUpdatedState(yaw)
    val latestPitch by rememberUpdatedState(pitch)
    val latestRoll by rememberUpdatedState(roll)
    val faces = seenFaces(yaw, pitch, half, roll)
    val sc = MaterialTheme.colorScheme
    val label = android.graphics.Paint().apply {
        isAntiAlias = true; textAlign = android.graphics.Paint.Align.CENTER; isFakeBoldText = true
        textSize = with(density) { 10.5.sp.toPx() }; color = Color.White.toArgb()
    }
    Box(modifier.size(96.dp).background(Color(0xB01F2023), RoundedCornerShape(14.dp))) {
        Canvas(
            Modifier.fillMaxSize().semantics { contentDescription = "ビューキューブ" }.pointerInput(Unit) {
                detectTapGestures { p ->
                    val c = Offset(size.width / 2f, size.height / 2f)
                    val hit = seenFaces(latestYaw, latestPitch, half, latestRoll).lastOrNull { inside(it.pts, p - c) }
                    if (hit != null) latestView(hit.face.yaw, hit.face.pitch)
                }
            },
        ) {
            val c = Offset(size.width / 2, size.height / 2)
            for (f in faces) {
                val path = Path().apply {
                    moveTo(c.x + f.pts[0].x, c.y + f.pts[0].y)
                    for (q in f.pts.drop(1)) lineTo(c.x + q.x, c.y + q.y)
                    close()
                }
                // the face looked at straight on is highlighted
                val straight = f.facing > 0.97
                drawPath(path, if (straight) sc.primary.copy(alpha = 0.85f) else Color(0xFF3A3D44).copy(alpha = 0.55f + 0.4f * f.facing.toFloat()))
                drawPath(path, Color(0xFFC4C8CF), style = Stroke(1.5.dp.toPx()))
                if (f.facing > 0.3) {
                    drawContext.canvas.nativeCanvas.drawText(f.face.name, c.x + f.centre.x, c.y + f.centre.y + label.textSize * 0.36f, label)
                }
            }
        }
        // the faces as buttons too (for screen readers), on the middle of each face that can be seen well
        for (f in faces.filter { it.facing > 0.3 }) {
            Box(
                Modifier.align(Alignment.Center)
                    .offset { IntOffset(f.centre.x.roundToInt(), f.centre.y.roundToInt()) }
                    .size(13.dp).clip(CircleShape)
                    .clickable { onView(f.face.yaw, f.face.pitch) }
                    .semantics { contentDescription = "ビュー ${f.face.name}" },
            )
        }
        Arrow("▲", "上へ 90° 回転", Alignment.TopCenter) { onStep(0) }
        Arrow("▼", "下へ 90° 回転", Alignment.BottomCenter) { onStep(1) }
        Arrow("◀", "左へ 90° 回転", Alignment.CenterStart) { onStep(2) }
        Arrow("▶", "右へ 90° 回転", Alignment.CenterEnd) { onStep(3) }
        Arrow("↺", "水平に左へ 90° 回転", Alignment.TopStart) { onTurn(-1) }
        Arrow("↻", "水平に右へ 90° 回転", Alignment.TopEnd) { onTurn(1) }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.Arrow(text: String, description: String, where: Alignment, onClick: () -> Unit) {
    Box(
        Modifier.align(where).size(24.dp).clip(CircleShape).clickable(onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary) }
}

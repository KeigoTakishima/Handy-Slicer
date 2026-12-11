package io.github.keigotakishima.handyslicer.render

import io.github.keigotakishima.handyslicer.core.math.Mat4
import io.github.keigotakishima.handyslicer.core.math.Ray
import io.github.keigotakishima.handyslicer.core.math.Vec3
import io.github.keigotakishima.handyslicer.core.model.PrinterProfile
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** 視点のプリセット（Bambu Studio の表示切り替えに相当）。 */
enum class ViewPreset { ISO, TOP, FRONT, LEFT, RIGHT }

/** 注視点のまわりを回るカメラ（不変）。Z が上。 */
data class OrbitCamera(
    val target: Vec3,
    val yawDegrees: Float,
    val pitchDegrees: Float,
    val distance: Float,
    val fovDegrees: Float = 35f,
) {
    val eye: Vec3
        get() {
            val yaw = Math.toRadians(yawDegrees.toDouble()).toFloat()
            val pitch = Math.toRadians(pitchDegrees.toDouble()).toFloat()
            return target + Vec3(cos(pitch) * cos(yaw), cos(pitch) * sin(yaw), sin(pitch)) * distance
        }

    fun view(): Mat4 = Mat4.lookAt(eye, target, Vec3.UNIT_Z)

    /** Looking (nearly) straight down: drawn without perspective, so the plate and the layers read as a plan. */
    val orthographic: Boolean get() = pitchDegrees >= 84f

    fun projection(aspect: Float): Mat4 {
        val near = max(0.5f, distance * 0.01f)
        val far = distance * 20f + 2000f
        if (orthographic) {
            // the same size as the perspective view at the target's distance
            val hh = distance * kotlin.math.tan(Math.toRadians(fovDegrees / 2.0).toFloat())
            val hw = hh * aspect
            return Mat4.orthographic(-hw, hw, -hh, hh, near, far)
        }
        return Mat4.perspective(Math.toRadians(fovDegrees.toDouble()).toFloat(), aspect, near, far)
    }

    fun orbit(dYaw: Float, dPitch: Float) =
        copy(yawDegrees = yawDegrees + dYaw, pitchDegrees = (pitchDegrees + dPitch).coerceIn(-89f, 89.5f))

    /** The same direction, framing [b] (its bounding sphere) in a view of [aspect] (width / height). */
    fun fit(b: io.github.keigotakishima.handyslicer.core.math.Aabb, aspect: Float): OrbitCamera {
        val fovY = Math.toRadians(fovDegrees.toDouble())
        val fovX = 2.0 * kotlin.math.atan(kotlin.math.tan(fovY / 2.0) * aspect.coerceIn(0.2f, 5f))
        val r = (b.size.length() / 2f).coerceAtLeast(5f)
        val d = (r * 1.12 / kotlin.math.sin(kotlin.math.min(fovX, fovY) / 2.0)).toFloat()
        return copy(target = b.center, distance = d.coerceIn(20f, 5000f))
    }

    fun zoom(factor: Float) = copy(distance = (distance * factor).coerceIn(20f, 5000f))

    /** 画面上で (dxPx, dyPx) ずらした分だけ注視点を動かす。 */
    fun pan(dxPx: Float, dyPx: Float, viewportHeightPx: Int): OrbitCamera {
        val f = (target - eye).normalized()
        val right = f.cross(Vec3.UNIT_Z).let { if (it.length() < 1e-6f) Vec3.UNIT_X else it.normalized() }
        val up = right.cross(f).normalized()
        val worldPerPx = 2f * distance * kotlin.math.tan(Math.toRadians(fovDegrees / 2.0).toFloat()) / viewportHeightPx.coerceAtLeast(1)
        return copy(target = target - right * (dxPx * worldPerPx) + up * (dyPx * worldPerPx))
    }

    /** 画面座標 (x, y) から光線を作る。 */
    fun ray(x: Float, y: Float, width: Int, height: Int): Ray {
        val ndcX = 2f * x / width - 1f
        val ndcY = 1f - 2f * y / height
        val inv = (projection(width.toFloat() / height.coerceAtLeast(1)) * view()).inverse()
        val near = inv.transformPoint(Vec3(ndcX, ndcY, -1f))
        val far = inv.transformPoint(Vec3(ndcX, ndcY, 1f))
        return Ray(near, (far - near).normalized())
    }

    companion object {
        /** [aspect] は画面の幅 / 高さ。縦長の画面でもプレート全体が収まる距離にする。 */
        fun forPrinter(printer: PrinterProfile, preset: ViewPreset = ViewPreset.ISO, aspect: Float = 1f): OrbitCamera {
            val target = Vec3(printer.bedX / 2f, printer.bedY / 2f, printer.maxZ * 0.12f)
            val fovY = Math.toRadians(35.0)
            val fovX = 2.0 * kotlin.math.atan(kotlin.math.tan(fovY / 2.0) * aspect.coerceIn(0.2f, 5f))
            val radius = 0.5 * kotlin.math.sqrt((printer.bedX * printer.bedX + printer.bedY * printer.bedY).toDouble())
            val d = (radius * 1.08 / kotlin.math.sin(kotlin.math.min(fovX, fovY) / 2.0)).toFloat()
            return when (preset) {
                ViewPreset.ISO -> OrbitCamera(target, -115f, 38f, d)
                ViewPreset.TOP -> OrbitCamera(target.copy(z = 0f), -90f, 89.5f, d)
                ViewPreset.FRONT -> OrbitCamera(target, -90f, 8f, d)
                ViewPreset.LEFT -> OrbitCamera(target, 180f, 8f, d)
                ViewPreset.RIGHT -> OrbitCamera(target, 0f, 8f, d)
            }
        }
    }
}

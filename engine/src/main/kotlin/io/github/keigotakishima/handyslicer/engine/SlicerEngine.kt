package io.github.keigotakishima.handyslicer.engine

import org.json.JSONObject
import java.io.File

/** Result of one slicing run. */
sealed interface SliceResult {
    data class Success(
        val gcode: File,
        val layers: Int,
        val estimatedTime: String,
        val filamentMm: Double,
        val filamentG: Double,
    ) : SliceResult

    data class Failure(val message: String, val canceled: Boolean = false) : SliceResult
}

/**
 * Kotlin entry point to the libslic3r slicer. One slice at a time per process.
 */
class SlicerEngine(private val workDir: File) {

    init {
        workDir.mkdirs()
        NativeEngine.init(workDir.absolutePath, "")
    }

    val version: String get() = NativeEngine.version()

    /**
     * Slices [job] into [output]. Blocks the calling thread; [onProgress] is called on it
     * about four times a second with the percentage and the current step.
     */
    fun slice(job: SliceJob, output: File, onProgress: (percent: Int, step: String) -> Unit = { _, _ -> }): SliceResult {
        if (job.objects.isEmpty()) return SliceResult.Failure("No objects on the plate")
        val config = linkedMapOf<String, String>()
        if (job.profiles.isEmpty()) {
            // No machine profile: at least describe the build volume.
            config["printable_area"] = "0x0,${job.bedX.fmt()}x0,${job.bedX.fmt()}x${job.bedY.fmt()},0x${job.bedY.fmt()}"
            config["printable_height"] = job.maxZ.fmt()
        }
        config.putAll(job.settings)
        val profileFiles = job.profiles.mapIndexed { i, text ->
            File(workDir, "profile_$i.json").apply { writeText(text) }
        }

        var raw: ByteArray? = null
        var thrown: Throwable? = null
        // libslic3r expects desktop-sized stacks; Android threads get about 1 MB by default.
        val worker = Thread(null, {
            try {
                raw = NativeEngine.slice(
                    job.objects.map { it.name }.toTypedArray(),
                    job.objects.map { it.triangles }.toTypedArray(),
                    profileFiles.map { it.absolutePath }.toTypedArray(),
                    config.keys.toTypedArray(),
                    config.values.toTypedArray(),
                    output.absolutePath,
                )
            } catch (t: Throwable) {
                thrown = t
            }
        }, "libslic3r", SLICER_STACK_BYTES)
        worker.start()
        while (worker.isAlive) {
            onProgress(NativeEngine.progress(), NativeEngine.statusText().decodeToString())
            worker.join(250)
        }
        thrown?.let { return SliceResult.Failure(it.message ?: it.toString()) }

        val json = JSONObject(raw!!.decodeToString())
        return if (json.optBoolean("ok")) {
            onProgress(100, "")
            SliceResult.Success(
                gcode = output,
                layers = json.optInt("layers"),
                estimatedTime = json.optString("time"),
                filamentMm = json.optDouble("filament_mm"),
                filamentG = json.optDouble("filament_g"),
            )
        } else {
            SliceResult.Failure(json.optString("error", "unknown error"), json.optBoolean("canceled"))
        }
    }

    /** Stops a slice that [slice] is running on another thread. */
    fun cancel() = NativeEngine.cancel()

    private fun Float.fmt(): String = if (this == toInt().toFloat()) toInt().toString() else toString()

    private companion object {
        const val SLICER_STACK_BYTES = 64L shl 20
    }
}

package io.github.keigotakishima.handyslicer.feature.slice

import android.content.Context
import java.io.File

/**
 * Print time including the calibration before the print.
 *
 * Bambu Studio (and this app's engine, which is its libslic3r) writes "; model printing time: …; total estimated
 * time: …" at the top of the G-code. The total simulates the start G-code's moves and waits and adds a fixed
 * 260 s for bed levelling (machine_prepare_compensation_time), but not what the printer does on its own:
 * heating up, the vibration (M970) and flow (M983) calibrations, nozzle cleaning take longer than that. Bambu
 * Studio's monitor shows the printer's own remaining time, which leaves them out too.
 *
 * So the time shown here is Studio's total plus [CalibrationTimes.extraSeconds]: the part of the preparation
 * Studio does not count, measured on this printer model's real prints (a starting guess until then).
 */
data class PrintEstimate(
    /** Bambu Studio's total (s). */
    val studioTotal: Int,
    /** Bambu Studio's preparation part of it (before the first layer, s). */
    val studioPrepare: Int,
    /** Preparation time Studio does not count (s). */
    val extra: Int,
) {
    val total: Int get() = studioTotal + extra
    /** The whole preparation (heating, calibration, start G-code) before the first layer (s). */
    val prepare: Int get() = studioPrepare + extra

    companion object {
        /** Reads Bambu Studio's times from the header of [gcode]; null if it has none. */
        fun studioTimes(gcode: File): Pair<Int, Int>? = runCatching {
            gcode.bufferedReader().useLines { lines ->
                for (line in lines.take(400)) {
                    if (!line.startsWith("; model printing time:")) continue
                    val model = seconds(line.substringAfter("model printing time:").substringBefore(';'))
                    val total = seconds(line.substringAfter("total estimated time:"))
                    if (model != null && total != null) return@useLines total to (total - model).coerceAtLeast(0)
                }
                null
            }
        }.getOrNull()

        fun of(context: Context, gcode: File, printerId: String): PrintEstimate? {
            val (total, prepare) = studioTimes(gcode) ?: return null
            return PrintEstimate(total, prepare, CalibrationTimes(context).extraSeconds(printerId))
        }

        /** "1d 2h 3m 4s" (Bambu's get_time_dhms) → seconds. */
        fun seconds(s: String): Int? {
            var sum = 0
            var any = false
            for (m in Regex("(\\d+)\\s*([dhms])").findAll(s)) {
                val n = m.groupValues[1].toInt()
                sum += n * when (m.groupValues[2]) { "d" -> 86400; "h" -> 3600; "m" -> 60; else -> 1 }
                any = true
            }
            return if (any) sum else null
        }

        /** "1 時間 5 分" / "12 分" (rounded up to the minute). */
        fun text(seconds: Int): String {
            val min = (seconds.coerceAtLeast(0) + 59) / 60
            return if (min >= 60) "${min / 60} 時間 ${min % 60} 分" else "$min 分"
        }
    }
}

/**
 * The preparation time Bambu Studio does not count, per printer model: learned from the prints the monitor saw
 * (from the start of the print to its first layer, less Studio's preparation time), a guess until then.
 */
class CalibrationTimes(context: Context) {
    private val prefs = context.getSharedPreferences("calibration_times", Context.MODE_PRIVATE)

    fun extraSeconds(printerId: String): Int = prefs.getInt(printerId, -1).takeIf { it >= 0 } ?: guess(printerId)

    /** Whether [extraSeconds] was measured on a real print (rather than the guess). */
    fun measured(printerId: String): Boolean = prefs.getInt(printerId, -1) >= 0

    /** One print measured: [extra] seconds more than Studio's preparation time. */
    fun record(printerId: String, extra: Int) {
        if (extra !in 0..3600) return
        val old = prefs.getInt(printerId, -1)
        // the latest counts most, the earlier ones smooth it
        val v = if (old < 0) extra else (old + extra * 2) / 3
        prefs.edit().putInt(printerId, v).apply()
    }

    /**
     * Before any print was measured: heating the bed and nozzle and the calibrations the app asks for
     * (bed levelling, vibration, flow) take about this much longer than Studio counts.
     */
    private fun guess(printerId: String): Int = when (printerId) {
        "a1mini", "a1" -> 300
        else -> 240
    }
}

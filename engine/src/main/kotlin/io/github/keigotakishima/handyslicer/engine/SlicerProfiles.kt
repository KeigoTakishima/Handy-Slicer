package io.github.keigotakishima.handyslicer.engine

import android.content.Context
import org.json.JSONObject

/**
 * Bambu Studio system profiles for one printer, flattened at build time by
 * tools/profiles/flatten_profiles.py into assets/profiles/<printer id>.json.
 */
class SlicerProfiles private constructor(private val root: JSONObject) {

    /** Process (quality) profile names, e.g. "0.20mm Standard @BBL A1". */
    val processes: List<String> = root.getJSONObject("processes").keys().asSequence().toList()

    /** Filament profile names, e.g. "Bambu PLA Basic @BBL A1". */
    val filaments: List<String> = root.getJSONObject("filaments").keys().asSequence().toList()

    val defaultProcess: String = root.optString("default_process").ifEmpty { processes.firstOrNull().orEmpty() }
    val defaultFilament: String = root.optString("default_filament").ifEmpty { filaments.firstOrNull().orEmpty() }
    val machineName: String = root.optString("name")

    /**
     * The three profiles as JSON texts in the order the slicer applies them (machine, process,
     * filament), and the settings that name them in the G-code header.
     */
    fun select(process: String, filament: String): Pair<List<String>, Map<String, String>> {
        val p = process.takeIf { it in processes } ?: defaultProcess
        val f = filament.takeIf { it in filaments } ?: defaultFilament
        val jsons = listOf(
            root.getJSONObject("machine").toString(),
            root.getJSONObject("processes").getJSONObject(p).toString(),
            root.getJSONObject("filaments").getJSONObject(f).toString(),
        )
        val names = mapOf(
            "printer_settings_id" to machineName,
            "print_settings_id" to p,
            "filament_settings_id" to "\"$f\"",
        )
        return jsons to names
    }

    /**
     * The value [key] has with these profiles (filament over process over machine), as text;
     * for per-extruder lists, the first entry. Null if no profile sets it.
     */
    fun valueOf(process: String, filament: String, key: String): String? {
        val v = raw(process, filament, key) ?: return null
        return if (v is org.json.JSONArray) (if (v.length() > 0) v.get(0).toString() else "") else v.toString()
    }

    /** Number of entries of the per-extruder list [key] in these profiles, or null if it is not a list. */
    fun listSize(process: String, filament: String, key: String): Int? =
        (raw(process, filament, key) as? org.json.JSONArray)?.length()

    private fun raw(process: String, filament: String, key: String): Any? {
        val sources = listOf(
            root.getJSONObject("filaments").optJSONObject(filament),
            root.getJSONObject("processes").optJSONObject(process),
            root.getJSONObject("machine"),
        )
        for (o in sources) {
            if (o != null && o.has(key)) return o.get(key)
        }
        return null
    }

    companion object {
        private val cache = HashMap<String, SlicerProfiles?>()

        /** Profiles for the app's printer [printerId], or null if there are none (e.g. H2D for now). */
        fun load(context: Context, printerId: String): SlicerProfiles? = synchronized(cache) {
            cache.getOrPut(printerId) {
                runCatching {
                    context.assets.open("profiles/$printerId.json").use {
                        SlicerProfiles(JSONObject(it.readBytes().decodeToString()))
                    }
                }.getOrNull()
            }
        }

        /** Shorter label for menus: drops the " @BBL A1" suffix. */
        fun shortName(name: String): String = name.substringBefore(" @")
    }
}

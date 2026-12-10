package io.github.keigotakishima.handyslicer.feature.slice

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One setting the user can change before slicing (a libslic3r config key). */
data class SettingDef(
    val key: String,
    val label: String,
    val group: String,
    /** Choices (value to label); null = free text / number. */
    val choices: List<Pair<String, String>>? = null,
    val unit: String = "",
)

/** The build plate: a project setting (not on a process/filament page), it decides the bed temperature. */
val PLATE_SETTING = SettingDef("curr_bed_type", "ビルドプレート", "プレート", listOf(
    "Textured PEI Plate" to "テクスチャ PEI", "Cool Plate" to "クールプレート", "Engineering Plate" to "エンジニアリング",
    "High Temp Plate" to "高温プレート", "Supertack Plate" to "Supertack",
))

/** Settings changes before any preset: the plate most Bambu printers ship with. */
val BASE_OVERRIDES = mapOf("curr_bed_type" to "Textured PEI Plate")

/** A saved set of choices: profiles plus changed settings. */
data class UserPreset(
    val name: String,
    val printerId: String,
    val process: String,
    val filament: String,
    val overrides: Map<String, String>,
) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("printer", printerId)
        .put("process", process).put("filament", filament).put("overrides", JSONObject(overrides))

    companion object {
        fun fromJson(o: JSONObject): UserPreset {
            val ov = o.optJSONObject("overrides") ?: JSONObject()
            return UserPreset(
                o.optString("name"), o.optString("printer"), o.optString("process"), o.optString("filament"),
                ov.keys().asSequence().associateWith { ov.getString(it) },
            )
        }
    }
}

/** User presets and the last-used settings, in SharedPreferences. */
class PresetStore(context: Context) {
    private val prefs = context.getSharedPreferences("slice_presets", Context.MODE_PRIVATE)

    fun all(printerId: String): List<UserPreset> = load().filter { it.printerId == printerId }

    /** Saves [preset], replacing one of the same name on the same printer. */
    fun save(preset: UserPreset) {
        val list = load().filterNot { it.printerId == preset.printerId && it.name == preset.name } + preset
        store(list)
    }

    fun delete(printerId: String, name: String) = store(load().filterNot { it.printerId == printerId && it.name == name })

    /** Settings changes used last time on [printerId]. */
    fun lastOverrides(printerId: String): Map<String, String> {
        val o = runCatching { JSONObject(prefs.getString("last.$printerId", "{}")!!) }.getOrElse { JSONObject() }
        return o.keys().asSequence().associateWith { o.getString(it) }
    }

    fun setLastOverrides(printerId: String, overrides: Map<String, String>) =
        prefs.edit().putString("last.$printerId", JSONObject(overrides).toString()).apply()

    private fun load(): List<UserPreset> {
        val arr = runCatching { JSONArray(prefs.getString("list", "[]")) }.getOrElse { JSONArray() }
        return List(arr.length()) { UserPreset.fromJson(arr.getJSONObject(it)) }
    }

    private fun store(list: List<UserPreset>) =
        prefs.edit().putString("list", JSONArray(list.map { it.toJson() }).toString()).apply()
}

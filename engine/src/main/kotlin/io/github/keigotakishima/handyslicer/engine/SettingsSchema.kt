package io.github.keigotakishima.handyslicer.engine

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Kind of value a setting holds, as libslic3r defines it. */
enum class OptionType { FLOAT, INT, STRING, PERCENT, FLOAT_OR_PERCENT, BOOL, ENUM }

/** One editable slicer setting: libslic3r's definition with Japanese labels from Bambu Studio. */
class OptionDef(
    val key: String,
    val type: OptionType,
    /** Per-extruder list in the config; the editor shows and sets every entry at once. */
    val vector: Boolean,
    val nullable: Boolean,
    val label: String,
    val tooltip: String,
    val unit: String,
    val min: Double?,
    val max: Double?,
    /** 0 simple, 1 advanced (Bambu Studio's "expert" view). */
    val mode: Int,
    val multiline: Boolean,
    /** Choices as (value, label); empty for free input. */
    val choices: List<Pair<String, String>>,
    /** Choices are suggestions, other values are allowed too. */
    val openChoices: Boolean,
    /** libslic3r's default, used when no profile sets the key (first entry for lists). */
    val default: String,
)

class SettingsGroup(val title: String, val options: List<OptionDef>)

/** [id] is Bambu Studio's (English) page name, [title] the translated one. */
class SettingsPage(val id: String, val title: String, val groups: List<SettingsGroup>)

/**
 * Every process and filament setting, laid out in Bambu Studio's pages and groups.
 *
 * The layout and translations are extracted from the Bambu Studio fork at build time
 * (tools/profiles/extract_settings_layout.py); types, ranges, choices and defaults come from
 * libslic3r itself so they always match the engine.
 */
class SettingsSchema private constructor(
    val processPages: List<SettingsPage>,
    val filamentPages: List<SettingsPage>,
) {
    val options: Map<String, OptionDef> =
        (processPages + filamentPages).flatMap { p -> p.groups.flatMap { it.options } }.associateBy { it.key }

    companion object {
        @Volatile private var cached: SettingsSchema? = null

        /**
         * Loads the schema; call off the main thread. The option definitions come from the native engine,
         * which runs only in the slicer process: if they are not cached yet, [request] asks that process to
         * write them ([writeCache]) and this waits for the file.
         */
        fun load(context: Context, request: () -> Unit): SettingsSchema = cached ?: synchronized(this) {
            cached ?: build(context, request).also { cached = it }
        }

        /** In the slicer process: writes the engine's option definitions for [load]. */
        fun writeCache(context: Context) {
            val cache = cacheFile(context)
            if (cache.exists()) return
            val text = NativeEngine.configSchema().decodeToString()
            JSONObject(text) // must be valid before anyone reads it
            val tmp = File(cache.path + ".tmp")
            tmp.writeText(text)
            context.filesDir.listFiles { f -> f.name.startsWith("config_schema_") && f != tmp }?.forEach { it.delete() }
            tmp.renameTo(cache)
        }

        private fun cacheFile(context: Context): File {
            val version = runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
            }.getOrDefault(0L)
            return File(context.filesDir, "config_schema_$version.json")
        }

        private fun build(context: Context, request: () -> Unit): SettingsSchema {
            val layout = context.assets.open("settings_layout.json").use { JSONObject(it.readBytes().decodeToString()) }
            val ja = layout.getJSONObject("ja")
            fun t(s: String): String = if (s.isEmpty()) s else ja.optString(s).ifEmpty { s }
            val defs = nativeDefs(context, request)

            fun option(key: String): OptionDef? {
                val d = defs.optJSONObject(key) ?: return null
                val type = when (d.getString("type")) {
                    "float" -> OptionType.FLOAT
                    "int" -> OptionType.INT
                    "string" -> OptionType.STRING
                    "percent" -> OptionType.PERCENT
                    "floatOrPercent" -> OptionType.FLOAT_OR_PERCENT
                    "bool" -> OptionType.BOOL
                    "enum" -> OptionType.ENUM
                    else -> return null
                }
                if (d.optInt("mode") >= 2 || d.optBoolean("readonly")) return null // developer-only / display-only
                val guiType = d.optInt("guiType")
                if (guiType == GUI_LEGEND || guiType == GUI_COLOR) return null
                val values = d.getJSONArray("enumValues").strings()
                val labels = d.getJSONArray("enumLabels").strings()
                val choices = values.mapIndexed { i, v -> v to t(labels.getOrElse(i) { v }) }
                val vector = d.optBoolean("vector")
                return OptionDef(
                    key = key,
                    type = type,
                    vector = vector,
                    nullable = d.optBoolean("nullable"),
                    label = t(d.optString("label").ifEmpty { d.optString("fullLabel") }).ifEmpty { key },
                    tooltip = t(d.optString("tooltip")),
                    unit = t(d.optString("sidetext")),
                    min = if (d.isNull("min")) null else d.getDouble("min"),
                    max = if (d.isNull("max")) null else d.getDouble("max"),
                    mode = d.optInt("mode"),
                    multiline = d.optBoolean("multiline"),
                    choices = choices,
                    openChoices = guiType == GUI_I_ENUM_OPEN || guiType == GUI_F_ENUM_OPEN || guiType == GUI_SELECT_OPEN,
                    default = firstEntry(d.optString("default"), vector, type),
                )
            }

            fun pages(arr: JSONArray): List<SettingsPage> = List(arr.length()) { i ->
                val p = arr.getJSONObject(i)
                val groups = p.getJSONArray("groups").let { g ->
                    List(g.length()) { j ->
                        val o = g.getJSONObject(j)
                        SettingsGroup(t(o.getString("name")), o.getJSONArray("keys").strings().mapNotNull(::option))
                    }
                }.filter { it.options.isNotEmpty() }
                SettingsPage(p.getString("page"), t(p.getString("page")), groups)
            }.filter { it.groups.isNotEmpty() }

            return SettingsSchema(pages(layout.getJSONArray("print")), pages(layout.getJSONArray("filament")))
        }

        /** The engine's option definitions, cached per app build. */
        private fun nativeDefs(context: Context, request: () -> Unit): JSONObject {
            val cache = cacheFile(context)
            if (!cache.exists()) {
                request()
                val until = System.currentTimeMillis() + 60_000
                while (!cache.exists() && System.currentTimeMillis() < until) Thread.sleep(200)
            }
            if (!cache.exists()) throw IllegalStateException("スライサーから設定一覧を取得できませんでした")
            return JSONObject(cache.readText())
        }

        /** First entry of a serialized list value ("0.4,0.4" → "0.4", "\"a\";\"b\"" → "a"). */
        fun firstEntry(serialized: String, vector: Boolean, type: OptionType): String {
            if (!vector) return serialized
            if (type == OptionType.STRING) {
                val s = serialized.trim()
                if (!s.startsWith("\"")) return s.substringBefore(';')
                val sb = StringBuilder()
                var i = 1
                while (i < s.length && s[i] != '"') {
                    if (s[i] == '\\' && i + 1 < s.length) {
                        i++
                        sb.append(if (s[i] == 'n') '\n' else s[i])
                    } else {
                        sb.append(s[i])
                    }
                    i++
                }
                return sb.toString()
            }
            return serialized.substringBefore(',')
        }

        /** [value] repeated [count] times in libslic3r's list syntax. */
        fun listValue(value: String, count: Int, type: OptionType): String {
            val n = count.coerceAtLeast(1)
            return if (type == OptionType.STRING) {
                val q = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
                List(n) { q }.joinToString(";")
            } else {
                List(n) { value }.joinToString(",")
            }
        }

        // ConfigOptionDef::GUIType
        private const val GUI_I_ENUM_OPEN = 1
        private const val GUI_F_ENUM_OPEN = 2
        private const val GUI_COLOR = 3
        private const val GUI_SELECT_OPEN = 4
        private const val GUI_LEGEND = 6

        private fun JSONArray.strings(): List<String> = List(length()) { getString(it) }
    }
}

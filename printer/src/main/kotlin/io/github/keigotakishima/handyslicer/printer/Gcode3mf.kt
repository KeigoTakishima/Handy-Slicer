package io.github.keigotakishima.handyslicer.printer

import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The .gcode.3mf Bambu printers print from (the "project_file" command): a 3MF package holding
 * Metadata/plate_1.gcode, its MD5 and the plate information, laid out as Bambu Studio writes it.
 * The A1 / A1 mini ignore a bare .gcode sent with "gcode_file"; this is what they start.
 */
object Gcode3mf {
    const val GCODE_ENTRY = "Metadata/plate_1.gcode"

    /** MD5 of [file], upper-case hex (as the printer checks it). */
    fun md5(file: File): String {
        val d = MessageDigest.getInstance("MD5")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                d.update(buf, 0, n)
            }
        }
        return d.digest().joinToString("") { String.format(Locale.US, "%02X", it) }
    }

    /** The settings Bambu Studio writes at the end of the G-code ("; key = value" between the CONFIG_BLOCK lines). */
    fun config(gcode: File): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        var inside = false
        gcode.bufferedReader().useLines { lines ->
            for (line in lines) {
                if (!inside) {
                    if (line.startsWith("; CONFIG_BLOCK_START")) inside = true
                    continue
                }
                if (line.startsWith("; CONFIG_BLOCK_END")) break
                if (!line.startsWith("; ")) continue
                val eq = line.indexOf(" = ")
                if (eq > 2) map[line.substring(2, eq).trim()] = line.substring(eq + 3)
            }
        }
        return map
    }

    /** SSDP model code ("N1", "N2S", ...) for the app's printer id. */
    fun modelCodeFor(appPrinterId: String?): String = when (appPrinterId) {
        "a1mini" -> "N1"
        "a1" -> "N2S"
        "p1s" -> "C12"
        "x1c" -> "BL-P001"
        "h2d" -> "O1D"
        else -> ""
    }

    /**
     * Writes [out]: [gcode] packaged for the printer.
     * @param modelCode the printer's model code (e.g. "N1"), empty if unknown
     * @return the MD5 of the G-code (sent with the print command)
     */
    fun write(gcode: File, out: File, name: String, modelCode: String, layers: Int, grams: Double, meters: Double): String {
        val md5 = md5(gcode)
        val cfg = runCatching { config(gcode) }.getOrDefault(emptyMap())
        fun first(key: String, def: String) = cfg[key]?.split(';', ',')?.firstOrNull()?.trim()?.ifEmpty { null } ?: def
        val filType = first("filament_type", "PLA")
        val filColour = first("filament_colour", "#FFFFFF")
        val nozzle = first("nozzle_diameter", "0.4")
        val usedG = String.format(Locale.US, "%.2f", grams)
        val usedM = String.format(Locale.US, "%.2f", meters)
        ZipOutputStream(out.outputStream().buffered()).use { zos ->
            fun put(path: String, text: String) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(text.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            put("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
 <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
 <Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/>
 <Default Extension="png" ContentType="image/png"/>
 <Default Extension="gcode" ContentType="text/x.gcode"/>
</Types>
""")
            put("_rels/.rels", """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
 <Relationship Target="/3D/3dmodel.model" Id="rel-1" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/>
</Relationships>
""")
            put("3D/3dmodel.model", """<?xml version="1.0" encoding="UTF-8"?>
<model unit="millimeter" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02" xmlns:BambuStudio="http://schemas.bambulab.com/package/2021">
 <metadata name="Application">HandySlicer</metadata>
 <metadata name="BambuStudio:3mfVersion">1</metadata>
 <metadata name="Title">${esc(name)}</metadata>
 <resources>
 </resources>
 <build/>
</model>
""")
            put("Metadata/project_settings.config",
                cfg.entries.joinToString(",\n", "{\n", "\n}\n") { (k, v) -> " \"${json(k)}\": \"${json(v)}\"" })
            put("$GCODE_ENTRY.md5", md5)
            zos.putNextEntry(ZipEntry(GCODE_ENTRY))
            gcode.inputStream().use { it.copyTo(zos, 1 shl 16) }
            zos.closeEntry()
            put("Metadata/_rels/model_settings.config.rels", """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
 <Relationship Target="/Metadata/plate_1.gcode" Id="rel-1" Type="http://schemas.bambulab.com/package/2021/gcode"/>
</Relationships>
""")
            put("Metadata/model_settings.config", """<?xml version="1.0" encoding="UTF-8"?>
<config>
  <plate>
    <metadata key="plater_id" value="1"/>
    <metadata key="plater_name" value=""/>
    <metadata key="locked" value="false"/>
    <metadata key="gcode_file" value="Metadata/plate_1.gcode"/>
    <metadata key="thumbnail_file" value=""/>
  </plate>
</config>
""")
            put("Metadata/slice_info.config", """<?xml version="1.0" encoding="UTF-8"?>
<config>
  <header>
    <header_item key="X-BBL-Client-Type" value="slicer"/>
    <header_item key="X-BBL-Client-Version" value="02.09.02.65"/>
  </header>
  <plate>
    <metadata key="index" value="1"/>
    <metadata key="extruder_type" value="0"/>
    <metadata key="nozzle_volume_type" value="0"/>
    <metadata key="printer_model_id" value="${esc(modelCode)}"/>
    <metadata key="nozzle_diameters" value="${esc(nozzle)}"/>
    <metadata key="timelapse_type" value="0"/>
    <metadata key="prediction" value="0"/>
    <metadata key="weight" value="$usedG"/>
    <metadata key="pause_count" value="0"/>
    <metadata key="outside" value="false"/>
    <metadata key="support_used" value="false"/>
    <metadata key="label_object_enabled" value="false"/>
    <object identify_id="1" name="${esc(name)}" skipped="false" />
    <filament id="1" tray_info_idx="" type="${esc(filType)}" color="${esc(filColour)}" used_m="$usedM" used_g="$usedG" group_id="0" nozzle_diameter="${esc(nozzle)}" volume_type="Standard" used_for_object="true" used_for_support="false"/>
    <nozzle id="0" extruder_id="1" nozzle_diameter="${esc(nozzle)}" volume_type="Standard"/>
    <layer_filament_lists>
      <layer_filament_list filament_list="0" layer_ranges="0 ${(layers - 1).coerceAtLeast(0)}" />
    </layer_filament_lists>
  </plate>
</config>
""")
            put("Metadata/filament_sequence.json", """{"plate_1":{"nozzle_sequence":[0],"optimal_assignment":[0],"sequence":[1]}}""")
        }
        return md5
    }

    private fun json(s: String) = buildString {
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append(String.format(Locale.US, "\\u%04x", c.code))
            else -> append(c)
        }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}

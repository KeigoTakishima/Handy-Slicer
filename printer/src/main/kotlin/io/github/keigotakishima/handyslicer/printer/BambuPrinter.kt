package io.github.keigotakishima.handyslicer.printer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * A Bambu Lab printer on the local network, in LAN Only mode with Developer Mode on.
 * @param serial printer serial number (the MQTT device id)
 * @param accessCode the 8-character LAN access code shown on the printer screen
 * @param model SSDP model code (e.g. "N2S" for A1), empty if unknown
 */
data class BambuPrinter(
    val name: String,
    val ip: String,
    val serial: String,
    val accessCode: String,
    val model: String = "",
) {
    /** The app's printer id (see PrinterProfile) for [model], or null if unknown. */
    val appPrinterId: String? get() = appPrinterIdFor(model)

    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("ip", ip).put("serial", serial).put("accessCode", accessCode).put("model", model)

    companion object {
        fun fromJson(o: JSONObject) = BambuPrinter(
            o.optString("name"), o.optString("ip"), o.optString("serial"), o.optString("accessCode"), o.optString("model"),
        )

        /** SSDP "DevModel.bambu.com" codes. */
        fun appPrinterIdFor(model: String): String? = when (model.uppercase()) {
            "N1" -> "a1mini"
            "N2S" -> "a1"
            "C11", "C12" -> "p1s"
            "BL-P001", "BL-P002", "C13", "3DPRINTER-X1-CARBON", "3DPRINTER-X1" -> "x1c"
            "O1D" -> "h2d"
            else -> null
        }

        fun modelName(model: String): String = when (model.uppercase()) {
            "N1" -> "A1 mini"
            "N2S" -> "A1"
            "C11" -> "P1P"
            "C12" -> "P1S"
            "BL-P001", "3DPRINTER-X1-CARBON" -> "X1 Carbon"
            "BL-P002", "3DPRINTER-X1" -> "X1"
            "C13" -> "X1E"
            "O1D" -> "H2D"
            "" -> "不明な機種"
            else -> model
        }
    }
}

/** Printers the user has added, kept in SharedPreferences. */
class PrinterStore(context: Context) {
    private val prefs = context.getSharedPreferences("printers", Context.MODE_PRIVATE)

    fun all(): List<BambuPrinter> {
        val arr = runCatching { JSONArray(prefs.getString("list", "[]")) }.getOrElse { JSONArray() }
        return List(arr.length()) { BambuPrinter.fromJson(arr.getJSONObject(it)) }
    }

    /** Adds [printer], replacing one with the same serial. */
    fun save(printer: BambuPrinter) {
        val list = all().filterNot { it.serial == printer.serial } + printer
        prefs.edit().putString("list", JSONArray(list.map { it.toJson() }).toString())
            .putString("last", printer.serial).apply()
    }

    fun remove(serial: String) {
        val list = all().filterNot { it.serial == serial }
        prefs.edit().putString("list", JSONArray(list.map { it.toJson() }).toString()).apply()
    }

    /** Makes [serial] the printer used by default. */
    fun select(serial: String) {
        prefs.edit().putString("last", serial).apply()
    }

    /** The printer used by default (chosen or used last), or the only one. */
    fun default(): BambuPrinter? = all().let { list -> list.firstOrNull { it.serial == lastSerial } ?: list.firstOrNull() }

    /** Serial of the printer used last. */
    val lastSerial: String? get() = prefs.getString("last", null)
}

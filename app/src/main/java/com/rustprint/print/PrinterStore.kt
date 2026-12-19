package com.rustprint.print

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class PrinterStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("rustprint_epson", Context.MODE_PRIVATE)

    fun saveSelectedPrinter(printer: DiscoveredPrinter?) {
        if (printer == null) {
            prefs.edit().remove(KEY_PRINTER).apply()
            return
        }
        val obj = JSONObject().apply {
            put("name", printer.name)
            put("host", printer.host)
            put("port", printer.port)
            put("ippPath", printer.ippPath)
            put("source", printer.source)
            printer.capabilities?.let { put("capabilities", capsToJson(it)) }
        }
        prefs.edit().putString(KEY_PRINTER, obj.toString()).apply()
    }

    fun loadSelectedPrinter(): DiscoveredPrinter? {
        val raw = prefs.getString(KEY_PRINTER, null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            val caps = obj.optJSONObject("capabilities")?.let { jsonToCaps(it) }
            DiscoveredPrinter(
                name = obj.optString("name", "Epson Printer"),
                host = obj.optString("host", ""),
                port = obj.optInt("port", 631),
                ippPath = obj.optString("ippPath", "/ipp/print"),
                source = obj.optString("source", "Сохранён"),
                capabilities = caps
            ).takeIf { it.host.isNotBlank() }
        }.getOrNull()
    }

    fun saveModelProfile(profile: SavedModelProfile) {
        val obj = JSONObject().apply {
            put("modelName", profile.modelName)
            put("downloadedAtMs", profile.downloadedAtMs)
            put("source", profile.source)
            put("ippHost", profile.ippHost ?: "")
            put("ippPort", profile.ippPort)
            put("ippPath", profile.ippPath)
            profile.capabilities?.let { put("capabilities", capsToJson(it)) }
        }
        prefs.edit().putString(KEY_PROFILE, obj.toString()).apply()
    }

    fun loadModelProfile(): SavedModelProfile? {
        val raw = prefs.getString(KEY_PROFILE, null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            SavedModelProfile(
                modelName = obj.optString("modelName", "EcoTank L3250"),
                downloadedAtMs = obj.optLong("downloadedAtMs", 0L),
                source = obj.optString("source", "Каталог Epson"),
                ippHost = obj.optString("ippHost", "").ifBlank { null },
                ippPort = obj.optInt("ippPort", 631),
                ippPath = obj.optString("ippPath", "/ipp/print"),
                capabilities = obj.optJSONObject("capabilities")?.let { jsonToCaps(it) }
            )
        }.getOrNull()
    }

    fun savePaperType(paper: EpsonPaperType) {
        prefs.edit().putString(KEY_PAPER, paper.name).apply()
    }

    fun loadPaperType(): EpsonPaperType {
        val raw = prefs.getString(KEY_PAPER, EpsonPaperType.PREMIUM_GLOSSY.name)
        return runCatching { EpsonPaperType.valueOf(raw ?: "") }.getOrDefault(EpsonPaperType.PREMIUM_GLOSSY)
    }

    fun saveQuality(quality: EpsonPrintQuality) {
        prefs.edit().putString(KEY_QUALITY, quality.name).apply()
    }

    fun loadQuality(): EpsonPrintQuality {
        val raw = prefs.getString(KEY_QUALITY, EpsonPrintQuality.HIGH.name)
        return runCatching { EpsonPrintQuality.valueOf(raw ?: "") }.getOrDefault(EpsonPrintQuality.HIGH)
    }

    fun saveColorMode(mode: EpsonColorMode) {
        prefs.edit().putString(KEY_COLOR, mode.name).apply()
    }

    fun loadColorMode(): EpsonColorMode {
        val raw = prefs.getString(KEY_COLOR, EpsonColorMode.COLOR.name)
        return runCatching { EpsonColorMode.valueOf(raw ?: "") }.getOrDefault(EpsonColorMode.COLOR)
    }

    private fun capsToJson(caps: IppCapabilities): JSONObject = JSONObject().apply {
        put("makeAndModel", caps.makeAndModel)
        put("printerName", caps.printerName)
        put("printerState", caps.printerState)
        put("documentFormats", JSONArray(caps.documentFormats))
        put("mediaTypes", JSONArray(caps.mediaTypes))
        put("mediaSizes", JSONArray(caps.mediaSizes))
        put("colorModes", JSONArray(caps.colorModes))
        put("resolutionsDpi", JSONArray(caps.resolutionsDpi))
    }

    private fun jsonToCaps(obj: JSONObject): IppCapabilities = IppCapabilities(
        makeAndModel = obj.optString("makeAndModel", ""),
        printerName = obj.optString("printerName", ""),
        printerState = obj.optInt("printerState", 0),
        documentFormats = obj.optJSONArray("documentFormats").toStringList(),
        mediaTypes = obj.optJSONArray("mediaTypes").toStringList(),
        mediaSizes = obj.optJSONArray("mediaSizes").toStringList(),
        colorModes = obj.optJSONArray("colorModes").toStringList(),
        resolutionsDpi = obj.optJSONArray("resolutionsDpi").toIntList()
    )

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotBlank() } }
    }

    private fun JSONArray?.toIntList(): List<Int> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optInt(it, -1).takeIf { v -> v > 0 } }
    }

    companion object {
        private const val KEY_PRINTER = "selected_printer"
        private const val KEY_PROFILE = "saved_model_profile"
        private const val KEY_PAPER = "selected_paper"
        private const val KEY_QUALITY = "selected_quality"
        private const val KEY_COLOR = "selected_color"
    }
}

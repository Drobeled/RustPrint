package com.rustprint.print

import android.net.Uri

enum class EpsonPaperType(
    val ippKeyword: String,
    val displayName: String,
    val shortName: String,
    val description: String
) {
    PLAIN(
        ippKeyword = "stationery",
        displayName = "Обычная бумага (Plain Paper)",
        shortName = "Обычная",
        description = "Стандартная офисная бумага 80 г/м²"
    ),
    PREMIUM_GLOSSY(
        ippKeyword = "photographic-glossy",
        displayName = "Epson Premium Glossy",
        shortName = "Premium Glossy",
        description = "Глянцевая фотобумага премиум-класса"
    ),
    ULTRA_GLOSSY(
        ippKeyword = "photographic-high-gloss",
        displayName = "Epson Ultra Glossy",
        shortName = "Ultra Glossy",
        description = "Ультраглянцевая фотобумага высокой плотности"
    ),
    PREMIUM_SEMIGLOSS(
        ippKeyword = "photographic-semi-gloss",
        displayName = "Epson Premium Semigloss",
        shortName = "Semigloss",
        description = "Полуглянцевая фотобумага (сатин)"
    ),
    PHOTO_GLOSSY(
        ippKeyword = "photographic",
        displayName = "Epson Photo Paper Glossy",
        shortName = "Photo Glossy",
        description = "Стандартная глянцевая фотобумага"
    ),
    MATTE(
        ippKeyword = "photographic-matte",
        displayName = "Epson Matte (Матовая)",
        shortName = "Matte",
        description = "Матовая фотобумага без бликов"
    ),
    COATED(
        ippKeyword = "stationery-coated",
        displayName = "Photo Quality Ink Jet",
        shortName = "Ink Jet Coated",
        description = "Плотная бумага с матовым покрытием"
    ),
    ENVELOPE(
        ippKeyword = "envelope",
        displayName = "Конверт (Envelope)",
        shortName = "Конверт",
        description = "Бумажные конверты"
    );

    companion object {
        fun fromIppKeyword(keyword: String?): EpsonPaperType? {
            if (keyword.isNullOrBlank()) return null
            val norm = keyword.trim().lowercase()
            return entries.firstOrNull { it.ippKeyword == norm }
        }
    }
}

enum class EpsonPrintQuality(val ippValue: Int, val label: String) {
    DRAFT(3, "Черновик"),
    NORMAL(4, "Стандарт"),
    HIGH(5, "Высокое (Фото)")
}

enum class EpsonColorMode(val ippKeyword: String, val label: String) {
    COLOR("color", "Цветная"),
    MONOCHROME("monochrome", "Ч/б")
}

data class IppCapabilities(
    val makeAndModel: String = "",
    val printerName: String = "",
    val printerState: Int = 0,
    val documentFormats: List<String> = emptyList(),
    val mediaTypes: List<String> = emptyList(),
    val mediaSizes: List<String> = emptyList(),
    val colorModes: List<String> = emptyList(),
    val resolutionsDpi: List<Int> = emptyList()
) {
    val supportsPdf: Boolean
        get() = documentFormats.any { it.equals("application/pdf", ignoreCase = true) }

    val supportsPwgRaster: Boolean
        get() = documentFormats.any { it.equals("image/pwg-raster", ignoreCase = true) }

    val supportsJpeg: Boolean
        get() = documentFormats.any { it.equals("image/jpeg", ignoreCase = true) }

    val maxResolutionDpi: Int
        get() = resolutionsDpi.maxOrNull()?.coerceIn(150, 600) ?: 300
}

data class DiscoveredPrinter(
    val name: String,
    val host: String,
    val port: Int = 631,
    val ippPath: String = "/ipp/print",
    val source: String = "mDNS",
    val capabilities: IppCapabilities? = null
) {
    val id: String get() = "$host:$port$ippPath"
    val endpointUrl: String get() = "http://$host:$port$ippPath"
}

data class EpsonModelPreset(
    val modelName: String,
    val series: String,
    val defaultIppPath: String = "/ipp/print",
    val supportsWifiDirect: Boolean = true,
    val recommendedDpi: Int = 300,
    val defaultPapers: List<EpsonPaperType> = listOf(
        EpsonPaperType.PLAIN,
        EpsonPaperType.PREMIUM_GLOSSY,
        EpsonPaperType.ULTRA_GLOSSY,
        EpsonPaperType.PREMIUM_SEMIGLOSS,
        EpsonPaperType.PHOTO_GLOSSY,
        EpsonPaperType.MATTE,
        EpsonPaperType.ENVELOPE
    )
)

object EpsonCatalog {
    const val EPSON_PRINT_ENABLER_PKG = "com.epson.mobilephone.android.epsonprintserviceplugin"
    const val EPSON_SMART_PANEL_PKG = "com.epson.smartpanel"
    const val EPSON_IPRINT_PKG = "epson.print"

    val models: List<EpsonModelPreset> = listOf(
        EpsonModelPreset("EcoTank L3250", "EcoTank L3xxx"),
        EpsonModelPreset("EcoTank L3251", "EcoTank L3xxx"),
        EpsonModelPreset("EcoTank L3256", "EcoTank L3xxx"),
        EpsonModelPreset("EcoTank L3260", "EcoTank L3xxx"),
        EpsonModelPreset("EcoTank L3150", "EcoTank L3xxx"),
        EpsonModelPreset("EcoTank L3156", "EcoTank L3xxx"),
        EpsonModelPreset("EcoTank L4150", "EcoTank L4xxx"),
        EpsonModelPreset("EcoTank L4260", "EcoTank L4xxx"),
        EpsonModelPreset("EcoTank L6170", "EcoTank L6xxx"),
        EpsonModelPreset("EcoTank L6270", "EcoTank L6xxx"),
        EpsonModelPreset("EcoTank L805", "Photo L8xx"),
        EpsonModelPreset("EcoTank L8050", "Photo L8xxx"),
        EpsonModelPreset("EcoTank L18050", "Photo L18xxx"),
        EpsonModelPreset("EcoTank ET-2810", "EcoTank ET-2xxx"),
        EpsonModelPreset("EcoTank ET-2850", "EcoTank ET-2xxx"),
        EpsonModelPreset("EcoTank ET-3850", "EcoTank ET-3xxx"),
        EpsonModelPreset("Expression XP-2100", "Expression Home"),
        EpsonModelPreset("Expression XP-3150", "Expression Home"),
        EpsonModelPreset("Expression XP-4100", "Expression Home")
    )

    val commonIppPaths = listOf("/ipp/print", "/ipp/printer", "/Epson_IPP_Printer", "/")

    fun playStoreUrl(packageName: String): String =
        "https://play.google.com/store/apps/details?id=$packageName"

    fun officialSupportSearchUrl(modelName: String): String {
        val clean = modelName.replace("EcoTank", "", ignoreCase = true)
            .replace("Expression", "", ignoreCase = true)
            .trim()
            .ifBlank { "L3250" }
        val query = Uri.encode(clean)
        return "https://www.epson.com/cgi-bin/Store/support/SupportIndex.jsp?BV_UseBVCookie=yes&searchText=$query"
    }

    fun findPreset(query: String): EpsonModelPreset? {
        val clean = query.trim().lowercase()
        if (clean.isEmpty()) return null
        return models.firstOrNull { it.modelName.lowercase() == clean }
            ?: models.firstOrNull { it.modelName.lowercase().contains(clean) }
    }
}

data class SavedModelProfile(
    val modelName: String,
    val downloadedAtMs: Long,
    val source: String,
    val ippHost: String? = null,
    val ippPort: Int = 631,
    val ippPath: String = "/ipp/print",
    val capabilities: IppCapabilities? = null
)

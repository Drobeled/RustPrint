package com.rustprint.ui

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rustprint.engine.FitMode
import com.rustprint.engine.ImageInfo
import com.rustprint.engine.LayoutInput
import com.rustprint.engine.LayoutResult
import com.rustprint.engine.MeasurementUnit
import com.rustprint.engine.PageMarginsMm
import com.rustprint.engine.PageOrientation
import com.rustprint.engine.PdfOptions
import com.rustprint.engine.calculateLayout
import com.rustprint.engine.convertUnit
import com.rustprint.engine.exportA4Pdf
import com.rustprint.engine.exportA4PwgRaster
import com.rustprint.engine.exportPrintableA4Pdf
import com.rustprint.engine.inspectImage
import com.rustprint.engine.parsePpdDriver
import com.rustprint.print.DiscoveredPrinter
import com.rustprint.print.EpsonCatalog
import com.rustprint.print.EpsonColorMode
import com.rustprint.print.EpsonDiscovery
import com.rustprint.print.EpsonIppClient
import com.rustprint.print.EpsonPaperType
import com.rustprint.print.EpsonPrintQuality
import com.rustprint.print.IppPrintResult
import com.rustprint.print.PpdStore
import com.rustprint.print.PrinterStore
import com.rustprint.print.SavedModelProfile
import com.rustprint.print.SavedPpdDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

data class CropWarning(
    val axisLabel: String,
    val percentCropped: Int
)

data class FitMismatchWarning(
    val targetW: Double,
    val targetH: Double,
    val actualW: Double,
    val actualH: Double
)

data class UiState(
    val imageBytes: ByteArray? = null,
    val previewBitmap: Bitmap? = null,
    val imageInfo: ImageInfo? = null,
    val widthText: String = "100.0",
    val heightText: String = "150.0",
    val unit: MeasurementUnit = MeasurementUnit.MILLIMETERS,
    val dpiText: String = "300",
    val lockAspectRatio: Boolean = true,
    val fitMode: FitMode = FitMode.FIT,
    val cropOffsetX: Float = 0f,
    val cropOffsetY: Float = 0f,
    val orientation: PageOrientation = PageOrientation.PORTRAIT,
    val nonPrintableMarginMm: Float = 4f,
    val positionXMm: Double? = null,
    val positionYMm: Double? = null,
    val posXText: String = "",
    val posYText: String = "",
    val allowBleedClip: Boolean = false,
    val drawCropMarks: Boolean = true,
    val drawCalibrationRuler: Boolean = true,
    val calibrationScale: Float = 1.0f,
    val measuredRulerText: String = "50.0",
    val layoutResult: LayoutResult? = null,
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    // Epson / Wi-Fi Direct state
    val discoveredPrinters: List<DiscoveredPrinter> = emptyList(),
    val selectedPrinter: DiscoveredPrinter? = null,
    val isScanningPrinters: Boolean = false,
    val printerStatusMessage: String? = null,
    val manualPrinterIp: String = "192.168.223.1",
    val selectedModelName: String = "EcoTank L3250",
    val savedModelProfile: SavedModelProfile? = null,
    val paperType: EpsonPaperType = EpsonPaperType.PREMIUM_GLOSSY,
    val selectedMediaDisplayName: String = EpsonPaperType.PREMIUM_GLOSSY.displayName,
    val selectedMediaIppKeyword: String = EpsonPaperType.PREMIUM_GLOSSY.ippKeyword,
    val printQuality: EpsonPrintQuality = EpsonPrintQuality.HIGH,
    val colorMode: EpsonColorMode = EpsonColorMode.COLOR,
    val isPrintingDirect: Boolean = false,
    val isFetchingProfile: Boolean = false,
    // Custom PPD Driver Library
    val ppdDrivers: List<SavedPpdDriver> = emptyList(),
    val activePpdDriverId: String? = null
) {
    val activePpdDriver: SavedPpdDriver?
        get() = ppdDrivers.firstOrNull { it.id == activePpdDriverId }
}

class MainViewModel : ViewModel() {

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var printerStore: PrinterStore? = null
    private var ppdStore: PpdStore? = null

    init {
        recalculate(syncPosText = true)
    }

    fun initStore(context: Context) {
        if (printerStore != null) return
        val store = PrinterStore(context)
        val pStore = PpdStore(context)
        printerStore = store
        ppdStore = pStore

        val savedPrinter = store.loadSelectedPrinter()
        val savedProfile = store.loadModelProfile()
        val savedPaper = store.loadPaperType()
        val loadedPpds = pStore.loadDrivers()
        val activePpdId = pStore.loadActiveDriverId()?.takeIf { id -> loadedPpds.any { it.id == id } }
        val activePpd = loadedPpds.firstOrNull { it.id == activePpdId }

        val initialMargin = if (activePpd?.info?.hasA4Margins == true) {
            maxOf(
                activePpd.info.a4MarginsMm.left,
                activePpd.info.a4MarginsMm.top,
                activePpd.info.a4MarginsMm.right,
                activePpd.info.a4MarginsMm.bottom
            ).toFloat().coerceIn(0f, 20f)
        } else 4f

        _state.update {
            it.copy(
                selectedPrinter = savedPrinter,
                discoveredPrinters = if (savedPrinter != null) listOf(savedPrinter) else emptyList(),
                savedModelProfile = savedProfile,
                selectedModelName = activePpd?.info?.modelName
                    ?: savedProfile?.modelName
                    ?: savedPrinter?.name
                    ?: "EcoTank L3250",
                manualPrinterIp = savedPrinter?.host ?: "192.168.223.1",
                paperType = savedPaper,
                selectedMediaDisplayName = savedPaper.displayName,
                selectedMediaIppKeyword = savedPaper.ippKeyword,
                printQuality = store.loadQuality(),
                colorMode = store.loadColorMode(),
                ppdDrivers = loadedPpds,
                activePpdDriverId = activePpdId,
                nonPrintableMarginMm = initialMargin
            )
        }
        recalculate(syncPosText = true)
    }

    fun loadImage(contentResolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            try {
                val result = withContext(Dispatchers.IO) {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Не удалось прочитать файл изображения")
                    val info = inspectImage(bytes)
                    val bitmap = decodePreviewBitmap(bytes, info.exifOrientation.toInt())
                    Triple(bytes, info, bitmap)
                }

                val (bytes, info, bitmap) = result
                val aspect = info.widthPx.toDouble() / info.heightPx.toDouble().coerceAtLeast(1.0)
                val defaultWidthMm: Double
                val defaultHeightMm: Double
                if (aspect >= 1.0) {
                    defaultWidthMm = 150.0
                    defaultHeightMm = 150.0 / aspect
                } else {
                    defaultHeightMm = 150.0
                    defaultWidthMm = 150.0 * aspect
                }

                val cur = _state.value
                val dpi = parsePositive(cur.dpiText, 300.0)
                val wInUnit = convertUnit(defaultWidthMm, MeasurementUnit.MILLIMETERS, cur.unit, dpi)
                val hInUnit = convertUnit(defaultHeightMm, MeasurementUnit.MILLIMETERS, cur.unit, dpi)

                _state.update {
                    it.copy(
                        imageBytes = bytes,
                        previewBitmap = bitmap,
                        imageInfo = info,
                        widthText = formatDim(wInUnit, cur.unit),
                        heightText = formatDim(hInUnit, cur.unit),
                        positionXMm = null,
                        positionYMm = null,
                        cropOffsetX = 0f,
                        cropOffsetY = 0f,
                        isBusy = false,
                        statusMessage = "Загружено: ${info.widthPx} × ${info.heightPx} px"
                    )
                }
                recalculate(syncPosText = true)
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Ошибка загрузки фото: ${e.localizedMessage ?: e.message}"
                    )
                }
            }
        }
    }

    fun onWidthChanged(newText: String) {
        val sanitized = sanitizeDecimalInput(newText)
        val cur = _state.value
        var updatedHeight = cur.heightText
        if (cur.lockAspectRatio) {
            val info = cur.imageInfo
            val wVal = sanitized.toDoubleOrNull()
            if (info != null && info.widthPx > 0u && info.heightPx > 0u && wVal != null && wVal > 0.0) {
                val aspect = info.widthPx.toDouble() / info.heightPx.toDouble()
                updatedHeight = formatDim(wVal / aspect, cur.unit)
            }
        }
        _state.update { it.copy(widthText = sanitized, heightText = updatedHeight, errorMessage = null) }
        recalculate(syncPosText = cur.positionXMm == null)
    }

    fun onHeightChanged(newText: String) {
        val sanitized = sanitizeDecimalInput(newText)
        val cur = _state.value
        var updatedWidth = cur.widthText
        if (cur.lockAspectRatio) {
            val info = cur.imageInfo
            val hVal = sanitized.toDoubleOrNull()
            if (info != null && info.widthPx > 0u && info.heightPx > 0u && hVal != null && hVal > 0.0) {
                val aspect = info.widthPx.toDouble() / info.heightPx.toDouble()
                updatedWidth = formatDim(hVal * aspect, cur.unit)
            }
        }
        _state.update { it.copy(widthText = updatedWidth, heightText = sanitized, errorMessage = null) }
        recalculate(syncPosText = cur.positionYMm == null)
    }

    fun onUnitChanged(newUnit: MeasurementUnit) {
        val cur = _state.value
        if (cur.unit == newUnit) return
        val dpi = parsePositive(cur.dpiText, 300.0)
        val curW = cur.widthText.toDoubleOrNull() ?: 0.0
        val curH = cur.heightText.toDoubleOrNull() ?: 0.0
        val newW = convertUnit(curW, cur.unit, newUnit, dpi)
        val newH = convertUnit(curH, cur.unit, newUnit, dpi)
        _state.update {
            it.copy(
                unit = newUnit,
                widthText = formatDim(newW, newUnit),
                heightText = formatDim(newH, newUnit)
            )
        }
        recalculate()
    }

    fun onDpiChanged(newText: String) {
        val sanitized = sanitizeDecimalInput(newText)
        _state.update { it.copy(dpiText = sanitized) }
        recalculate()
    }

    fun onToggleLockAspectRatio() {
        val cur = _state.value
        val nextLocked = !cur.lockAspectRatio
        var updatedHeight = cur.heightText
        var updatedFitMode = cur.fitMode
        var statusNote: String? = null
        if (nextLocked) {
            val info = cur.imageInfo
            val wVal = cur.widthText.toDoubleOrNull()
            if (info != null && info.widthPx > 0u && info.heightPx > 0u && wVal != null && wVal > 0.0) {
                val aspect = info.widthPx.toDouble() / info.heightPx.toDouble()
                updatedHeight = formatDim(wVal / aspect, cur.unit)
            }
        } else if (cur.fitMode == FitMode.FIT) {
            updatedFitMode = FitMode.STRETCH
            statusNote = "Пропорции разблокированы — включён Stretch (экспорт ровно в введённые Ш×В)"
        }
        _state.update {
            it.copy(
                lockAspectRatio = nextLocked,
                heightText = updatedHeight,
                fitMode = updatedFitMode,
                statusMessage = statusNote ?: it.statusMessage
            )
        }
        recalculate(syncPosText = cur.positionXMm == null)
    }

    fun onFitModeChanged(mode: FitMode) {
        _state.update { it.copy(fitMode = mode) }
        recalculate(syncPosText = _state.value.positionXMm == null)
    }

    fun onCropOffsetChanged(offsetX: Float, offsetY: Float) {
        _state.update {
            it.copy(
                cropOffsetX = offsetX.coerceIn(-1f, 1f),
                cropOffsetY = offsetY.coerceIn(-1f, 1f)
            )
        }
        recalculate()
    }

    fun onOrientationChanged(orientation: PageOrientation) {
        _state.update { it.copy(orientation = orientation, positionXMm = null, positionYMm = null) }
        recalculate(syncPosText = true)
    }

    fun onNonPrintableMarginChanged(marginMm: Float) {
        _state.update { it.copy(nonPrintableMarginMm = marginMm.coerceIn(0f, 20f)) }
        recalculate()
    }

    // ---- Extended Positioning & Bleed ----

    fun onAllowBleedClipChanged(enabled: Boolean) {
        _state.update { it.copy(allowBleedClip = enabled) }
        recalculate()
    }

    fun onPositionDragged(xMm: Double, yMm: Double) {
        val roundedX = (xMm * 10.0).roundToInt() / 10.0
        val roundedY = (yMm * 10.0).roundToInt() / 10.0
        _state.update {
            it.copy(
                positionXMm = roundedX,
                positionYMm = roundedY,
                posXText = String.format(Locale.US, "%.1f", roundedX),
                posYText = String.format(Locale.US, "%.1f", roundedY)
            )
        }
        recalculate(syncPosText = false)
    }

    fun onPositionXTextChanged(newText: String) {
        val sanitized = sanitizeSignedDecimalInput(newText)
        val parsed = sanitized.toDoubleOrNull()
        _state.update {
            it.copy(
                posXText = sanitized,
                positionXMm = parsed ?: it.positionXMm
            )
        }
        if (parsed != null) recalculate(syncPosText = false)
    }

    fun onPositionYTextChanged(newText: String) {
        val sanitized = sanitizeSignedDecimalInput(newText)
        val parsed = sanitized.toDoubleOrNull()
        _state.update {
            it.copy(
                posYText = sanitized,
                positionYMm = parsed ?: it.positionYMm
            )
        }
        if (parsed != null) recalculate(syncPosText = false)
    }

    /**
     * 9-point alignment helper:
     * horizontal: -1 (left safe margin), 0 (center), +1 (right safe margin)
     * vertical:   -1 (top safe margin),  0 (center), +1 (bottom safe margin)
     */
    fun alignPhoto(horizontal: Int, vertical: Int) {
        val cur = _state.value
        val layout = cur.layoutResult ?: return
        val margin = cur.nonPrintableMarginMm.toDouble()
        val pageW = layout.pageWidthMm
        val pageH = layout.pageHeightMm
        val imgW = layout.placedWidthMm
        val imgH = layout.placedHeightMm

        val newX: Double? = when {
            horizontal < 0 -> margin
            horizontal > 0 -> (pageW - margin - imgW)
            else -> null // exact horizontal center
        }
        val newY: Double? = when {
            vertical < 0 -> margin
            vertical > 0 -> (pageH - margin - imgH)
            else -> null // exact vertical center
        }
        _state.update { it.copy(positionXMm = newX, positionYMm = newY) }
        recalculate(syncPosText = true)
    }

    fun onDrawCropMarksChanged(enabled: Boolean) {
        _state.update { it.copy(drawCropMarks = enabled) }
    }

    fun onDrawCalibrationRulerChanged(enabled: Boolean) {
        _state.update { it.copy(drawCalibrationRuler = enabled) }
    }

    fun onCalibrationScaleChanged(scale: Float) {
        _state.update { it.copy(calibrationScale = scale.coerceIn(0.85f, 1.15f)) }
        recalculate()
    }

    fun onMeasuredRulerTextChanged(text: String) {
        _state.update { it.copy(measuredRulerText = sanitizeDecimalInput(text)) }
    }

    fun applyMeasuredRuler() {
        val measured = _state.value.measuredRulerText.toDoubleOrNull()
        if (measured == null || measured < 35.0 || measured > 65.0) {
            _state.update { it.copy(errorMessage = "Введите измеренную длину контрольной линейки (от 35 до 65 мм)") }
            return
        }
        val currentScale = _state.value.calibrationScale.toDouble()
        val newScale = (currentScale * (50.0 / measured)).toFloat().coerceIn(0.85f, 1.15f)
        _state.update {
            it.copy(
                calibrationScale = newScale,
                measuredRulerText = "50.0",
                errorMessage = null,
                statusMessage = String.format(Locale.US, "Калибровка обновлена: %.3f (по замеру %.1f мм вместо 50 мм)", newScale, measured)
            )
        }
        recalculate()
    }

    // ---- Custom PPD Driver Library ----

    fun importPpdFile(contentResolver: ContentResolver, uri: Uri, fileName: String) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, errorMessage = null, printerStatusMessage = "Разбор драйвера $fileName...") }
            try {
                val parsed = withContext(Dispatchers.IO) {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Не удалось прочитать файл PPD")
                    parsePpdDriver(bytes)
                }
                val newDriver = SavedPpdDriver(fileName = fileName, info = parsed)
                val updatedList = listOf(newDriver) + _state.value.ppdDrivers.filterNot {
                    it.info.modelName == parsed.modelName && it.fileName == fileName
                }
                ppdStore?.saveDrivers(updatedList)
                ppdStore?.saveActiveDriverId(newDriver.id)

                _state.update { it.copy(isBusy = false, ppdDrivers = updatedList) }
                applyActivePpd(newDriver)
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Ошибка разбора PPD: ${e.localizedMessage ?: e.message}",
                        printerStatusMessage = "Не удалось разобрать PPD: ${e.localizedMessage ?: e.message}"
                    )
                }
            }
        }
    }

    fun selectPpdDriver(driverId: String?) {
        val target = _state.value.ppdDrivers.firstOrNull { it.id == driverId }
        ppdStore?.saveActiveDriverId(target?.id)
        if (target != null) {
            applyActivePpd(target)
        } else {
            val fallbackPaper = _state.value.paperType
            _state.update {
                it.copy(
                    activePpdDriverId = null,
                    selectedMediaDisplayName = fallbackPaper.displayName,
                    selectedMediaIppKeyword = fallbackPaper.ippKeyword,
                    printerStatusMessage = "Активен стандартный профиль Epson (без PPD)"
                )
            }
        }
    }

    fun deletePpdDriver(driverId: String) {
        val updated = _state.value.ppdDrivers.filterNot { it.id == driverId }
        val newActiveId = if (_state.value.activePpdDriverId == driverId) null else _state.value.activePpdDriverId
        ppdStore?.saveDrivers(updated)
        ppdStore?.saveActiveDriverId(newActiveId)
        _state.update {
            it.copy(
                ppdDrivers = updated,
                activePpdDriverId = newActiveId,
                printerStatusMessage = "Драйвер PPD удалён из библиотеки"
            )
        }
    }

    private fun applyActivePpd(driver: SavedPpdDriver) {
        val info = driver.info
        val appliedMargin = if (info.hasA4Margins) {
            maxOf(info.a4MarginsMm.left, info.a4MarginsMm.top, info.a4MarginsMm.right, info.a4MarginsMm.bottom)
                .toFloat().coerceIn(0f, 20f)
        } else _state.value.nonPrintableMarginMm

        val defaultMedia = info.mediaTypes.firstOrNull { it.keyword == info.defaultMediaType }
            ?: info.mediaTypes.firstOrNull()

        val defaultDpi = info.defaultResolutionDpi?.toInt()
            ?: info.resolutions.firstOrNull { it.dpi in 300u..360u }?.dpi?.toInt()

        _state.update { cur ->
            cur.copy(
                activePpdDriverId = driver.id,
                selectedModelName = info.modelName,
                nonPrintableMarginMm = appliedMargin,
                dpiText = defaultDpi?.toString() ?: cur.dpiText,
                selectedMediaDisplayName = defaultMedia?.displayName ?: cur.selectedMediaDisplayName,
                selectedMediaIppKeyword = defaultMedia?.ippKeyword ?: cur.selectedMediaIppKeyword,
                printerStatusMessage = "Активирован PPD: ${info.modelName} • поля A4: ${String.format(Locale.US, "%.1f", appliedMargin)} мм • бумаг: ${info.mediaTypes.size} • DPI: ${info.resolutions.joinToString { it.dpi.toString() }.ifBlank { "—" }}"
            )
        }
        recalculate()
    }

    fun onCustomMediaSelected(displayName: String, ippKeyword: String) {
        _state.update {
            it.copy(
                selectedMediaDisplayName = displayName,
                selectedMediaIppKeyword = ippKeyword
            )
        }
    }

    fun onApplyPpdDpi(dpi: Int) {
        _state.update { it.copy(dpiText = dpi.toString()) }
        recalculate()
    }

    // ---- Epson / Wi-Fi Direct actions ----

    fun onManualPrinterIpChanged(ip: String) {
        _state.update { it.copy(manualPrinterIp = ip.trim()) }
    }

    fun onModelNameChanged(modelName: String) {
        _state.update { it.copy(selectedModelName = modelName) }
    }

    fun onPaperTypeChanged(paper: EpsonPaperType) {
        printerStore?.savePaperType(paper)
        _state.update {
            it.copy(
                paperType = paper,
                selectedMediaDisplayName = paper.displayName,
                selectedMediaIppKeyword = paper.ippKeyword
            )
        }
    }

    fun onPrintQualityChanged(quality: EpsonPrintQuality) {
        printerStore?.saveQuality(quality)
        _state.update { it.copy(printQuality = quality) }
    }

    fun onColorModeChanged(mode: EpsonColorMode) {
        printerStore?.saveColorMode(mode)
        _state.update { it.copy(colorMode = mode) }
    }

    fun selectPrinter(printer: DiscoveredPrinter) {
        printerStore?.saveSelectedPrinter(printer)
        val detectedModel = printer.capabilities?.makeAndModel?.takeIf { it.isNotBlank() }
        _state.update {
            it.copy(
                selectedPrinter = printer,
                manualPrinterIp = printer.host,
                selectedModelName = detectedModel ?: it.selectedModelName,
                printerStatusMessage = "Выбран: ${printer.name} (${printer.host})"
            )
        }
    }

    fun scanPrinters(context: Context) {
        if (_state.value.isScanningPrinters) return
        viewModelScope.launch {
            _state.update {
                it.copy(
                    isScanningPrinters = true,
                    printerStatusMessage = "Поиск принтеров по Wi-Fi Direct и mDNS...",
                    discoveredPrinters = emptyList()
                )
            }
            val found = EpsonDiscovery.discoverPrinters(
                context = context,
                onPrinterFound = { printer ->
                    _state.update { cur ->
                        val updatedList = (cur.discoveredPrinters.filterNot { it.id == printer.id } + printer)
                            .sortedByDescending { it.name.contains("epson", ignoreCase = true) }
                        cur.copy(discoveredPrinters = updatedList)
                    }
                }
            )
            if (found.isNotEmpty()) {
                val preferred = found.firstOrNull { it.name.contains("epson", ignoreCase = true) } ?: found.first()
                printerStore?.saveSelectedPrinter(preferred)
                val detectedModel = preferred.capabilities?.makeAndModel?.takeIf { it.isNotBlank() }
                val fmts = preferred.capabilities?.documentFormats?.joinToString().orEmpty()
                _state.update {
                    it.copy(
                        isScanningPrinters = false,
                        discoveredPrinters = found,
                        selectedPrinter = preferred,
                        manualPrinterIp = preferred.host,
                        selectedModelName = detectedModel ?: it.selectedModelName,
                        printerStatusMessage = "Найдено: ${found.size}. Выбран ${preferred.name} (${fmts.ifBlank { "IPP" }})"
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        isScanningPrinters = false,
                        printerStatusMessage = "Принтер не найден автоматически. Подключитесь к сети DIRECT-... принтера или введите IP (обычно 192.168.223.1)."
                    )
                }
            }
        }
    }

    fun connectManualIp(context: Context) {
        val ip = _state.value.manualPrinterIp.trim()
        if (ip.isEmpty()) {
            _state.update { it.copy(printerStatusMessage = "Введите IP-адрес принтера") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(isScanningPrinters = true, printerStatusMessage = "Подключение к $ip:631 по Wi-Fi...") }
            val probe = withContext(Dispatchers.IO) {
                EpsonIppClient.probeHostDetailed(context, ip, port = 631, sourceLabel = "Вручную ($ip)")
            }
            val printer = probe.printer
            if (printer != null) {
                printerStore?.saveSelectedPrinter(printer)
                val detectedModel = printer.capabilities?.makeAndModel?.takeIf { it.isNotBlank() }
                val fmts = printer.capabilities?.documentFormats?.joinToString().orEmpty()
                _state.update { cur ->
                    val updatedList = (cur.discoveredPrinters.filterNot { it.id == printer.id } + printer)
                    cur.copy(
                        isScanningPrinters = false,
                        discoveredPrinters = updatedList,
                        selectedPrinter = printer,
                        selectedModelName = detectedModel ?: cur.selectedModelName,
                        printerStatusMessage = "Подключено: ${printer.name} (${printer.ippPath}). Форматы: ${fmts.ifBlank { "—" }}"
                    )
                }
            } else {
                val fallback = DiscoveredPrinter(
                    name = _state.value.selectedModelName.ifBlank { "Epson ($ip)" },
                    host = ip,
                    port = 631,
                    ippPath = "/ipp/print",
                    source = "Вручную (без ответа IPP)"
                )
                printerStore?.saveSelectedPrinter(fallback)
                _state.update {
                    it.copy(
                        isScanningPrinters = false,
                        selectedPrinter = fallback,
                        printerStatusMessage = "IPP не ответил на $ip:631 (${probe.diagnostic})."
                    )
                }
            }
        }
    }

    fun queryPrinterProfile(context: Context) {
        val model = _state.value.selectedModelName.trim().ifBlank { "EcoTank L3250" }
        val targetHost = _state.value.selectedPrinter?.host
            ?: _state.value.manualPrinterIp.trim().ifBlank { "192.168.223.1" }

        viewModelScope.launch {
            _state.update {
                it.copy(
                    isFetchingProfile = true,
                    printerStatusMessage = "Опрос принтера $targetHost по Wi-Fi (IPP)..."
                )
            }
            val probe = withContext(Dispatchers.IO) {
                EpsonIppClient.probeHostDetailed(context, targetHost, port = 631, sourceLabel = "IPP профиль")
            }
            val livePrinter = probe.printer

            if (livePrinter?.capabilities != null) {
                val caps = livePrinter.capabilities
                val profile = SavedModelProfile(
                    modelName = caps.makeAndModel.ifBlank { model },
                    downloadedAtMs = System.currentTimeMillis(),
                    source = "Считано с принтера (${livePrinter.host})",
                    ippHost = livePrinter.host,
                    ippPort = livePrinter.port,
                    ippPath = livePrinter.ippPath,
                    capabilities = caps
                )
                printerStore?.saveModelProfile(profile)
                printerStore?.saveSelectedPrinter(livePrinter)
                _state.update {
                    it.copy(
                        isFetchingProfile = false,
                        savedModelProfile = profile,
                        selectedPrinter = livePrinter,
                        selectedModelName = profile.modelName,
                        printerStatusMessage = "Считано с ${profile.modelName}: форматы [${caps.documentFormats.joinToString()}], типов бумаги: ${caps.mediaTypes.size}."
                    )
                }
            } else {
                val preset = EpsonCatalog.findPreset(model)
                val profileName = preset?.modelName ?: model
                val profile = SavedModelProfile(
                    modelName = profileName,
                    downloadedAtMs = System.currentTimeMillis(),
                    source = if (preset != null) "Пресет ${preset.series}" else "Пользовательская модель",
                    ippHost = targetHost,
                    ippPort = 631,
                    ippPath = preset?.defaultIppPath ?: "/ipp/print",
                    capabilities = null
                )
                printerStore?.saveModelProfile(profile)
                _state.update {
                    it.copy(
                        isFetchingProfile = false,
                        savedModelProfile = profile,
                        selectedModelName = profileName,
                        printerStatusMessage = "Принтер $targetHost не ответил (${probe.diagnostic}). Сохранён пресет $profileName."
                    )
                }
            }
        }
    }

    fun printDirectToEpson(context: Context) {
        val cur = _state.value
        val printer = cur.selectedPrinter
        val rawBytes = cur.imageBytes
        if (printer == null) {
            _state.update { it.copy(printerStatusMessage = "Сначала найдите принтер или введите его IP (192.168.223.1).") }
            return
        }
        if (rawBytes == null) {
            _state.update { it.copy(errorMessage = "Сначала выберите фотографию") }
            return
        }

        val input = buildLayoutInput(cur)
        val options = PdfOptions(
            drawCropMarks = cur.drawCropMarks,
            drawCalibrationRuler = cur.drawCalibrationRuler,
            jpegQuality = 95u
        )

        generatePdf { pdfBytes ->
            viewModelScope.launch {
                _state.update {
                    it.copy(
                        isPrintingDirect = true,
                        errorMessage = null,
                        printerStatusMessage = "Отправка на ${printer.name} по Wi-Fi (${cur.selectedMediaDisplayName})..."
                    )
                }
                val result = withContext(Dispatchers.IO) {
                    EpsonIppClient.printA4Pdf(
                        context = context,
                        printer = printer,
                        pdfBytes = pdfBytes,
                        cacheDir = context.cacheDir,
                        jobName = "RustPrint_A4",
                        mediaTypeIppKeyword = cur.selectedMediaIppKeyword,
                        mediaTypeDisplayName = cur.selectedMediaDisplayName,
                        quality = cur.printQuality,
                        colorMode = cur.colorMode,
                        isLandscape = cur.orientation == PageOrientation.LANDSCAPE,
                        pwgRasterProvider = { dpi, mediaType ->
                            runCatching {
                                exportA4PwgRaster(rawBytes, input, options, dpi.toUInt(), mediaType)
                            }.getOrNull()
                        }
                    )
                }
                when (result) {
                    is IppPrintResult.Success -> _state.update {
                        it.copy(
                            isPrintingDirect = false,
                            statusMessage = result.message,
                            printerStatusMessage = result.message
                        )
                    }
                    is IppPrintResult.Failure -> _state.update {
                        it.copy(
                            isPrintingDirect = false,
                            errorMessage = result.reason,
                            printerStatusMessage = result.reason
                        )
                    }
                }
            }
        }
    }

    fun computeFitMismatchWarning(cur: UiState): FitMismatchWarning? {
        if (cur.fitMode != FitMode.FIT) return null
        val layout = cur.layoutResult ?: return null
        if (cur.imageInfo == null) return null
        val diffW = abs(layout.targetWidthMm - layout.placedWidthMm)
        val diffH = abs(layout.targetHeightMm - layout.placedHeightMm)
        if (diffW < 0.8 && diffH < 0.8) return null
        return FitMismatchWarning(
            targetW = layout.targetWidthMm,
            targetH = layout.targetHeightMm,
            actualW = layout.placedWidthMm,
            actualH = layout.placedHeightMm
        )
    }

    fun computeCropWarning(cur: UiState): CropWarning? {
        if (cur.fitMode != FitMode.CROP) return null
        val info = cur.imageInfo ?: return null
        val layout = cur.layoutResult ?: return null
        if (info.widthPx == 0u || info.heightPx == 0u) return null
        if (layout.targetWidthMm <= 0.0 || layout.targetHeightMm <= 0.0) return null

        val srcAspect = info.widthPx.toDouble() / info.heightPx.toDouble()
        val dstAspect = layout.targetWidthMm / layout.targetHeightMm
        if (abs(srcAspect - dstAspect) < 0.015) return null

        return if (srcAspect > dstAspect) {
            val pct = (((srcAspect - dstAspect) / srcAspect) * 100.0).toInt().coerceAtLeast(1)
            CropWarning("слева и справа", pct)
        } else {
            val pct = (((dstAspect - srcAspect) / dstAspect) * 100.0).toInt().coerceAtLeast(1)
            CropWarning("сверху и снизу", pct)
        }
    }

    fun buildPrintablePdfSync(leftMm: Double, topMm: Double, rightMm: Double, bottomMm: Double): ByteArray? {
        val cur = _state.value
        val bytes = cur.imageBytes ?: return null
        val input = buildLayoutInput(cur)
        val options = PdfOptions(
            drawCropMarks = cur.drawCropMarks,
            drawCalibrationRuler = cur.drawCalibrationRuler,
            jpegQuality = 95u
        )
        val margins = PageMarginsMm(
            left = leftMm,
            top = topMm,
            right = rightMm,
            bottom = bottomMm
        )
        return runCatching { exportPrintableA4Pdf(bytes, input, options, margins) }.getOrNull()
    }

    fun reportPrintMargins(leftMm: Double, topMm: Double, rightMm: Double, bottomMm: Double) {
        val msg = if (leftMm > 0.05 || topMm > 0.05 || rightMm > 0.05 || bottomMm > 0.05) {
            val isLandscape = _state.value.orientation == PageOrientation.LANDSCAPE
            val pw = (if (isLandscape) 297.0 else 210.0) - leftMm - rightMm
            val ph = (if (isLandscape) 210.0 else 297.0) - topMm - bottomMm
            String.format(
                Locale.US,
                "Печать 1:1: скомпенсированы поля %.1f/%.1f/%.1f/%.1f мм → MediaBox %.1f×%.1f мм",
                leftMm, topMm, rightMm, bottomMm, pw, ph
            )
        } else {
            "Печать 1:1: принтер передал нулевые поля (полный A4 210×297 мм)"
        }
        _state.update { it.copy(statusMessage = msg) }
    }

    fun generatePdf(onReady: (ByteArray) -> Unit) {
        val cur = _state.value
        val bytes = cur.imageBytes
        if (bytes == null) {
            _state.update { it.copy(errorMessage = "Сначала выберите фотографию") }
            return
        }
        val layout = cur.layoutResult
        if (layout == null || !layout.valid) {
            _state.update { it.copy(errorMessage = "Макет выходит за границы листа A4 (включите «Вынос за границы» или уменьшите размер)") }
            return
        }

        val input = buildLayoutInput(cur)
        val options = PdfOptions(
            drawCropMarks = cur.drawCropMarks,
            drawCalibrationRuler = cur.drawCalibrationRuler,
            jpegQuality = 95u
        )

        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, errorMessage = null, statusMessage = "Генерация PDF...") }
            try {
                val pdfBytes = withContext(Dispatchers.Default) {
                    exportA4Pdf(bytes, input, options)
                }
                _state.update { it.copy(isBusy = false, statusMessage = null) }
                onReady(pdfBytes)
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Ошибка генерации PDF: ${e.localizedMessage ?: e.message}"
                    )
                }
            }
        }
    }

    fun savePdfToUri(contentResolver: ContentResolver, uri: Uri, pdfBytes: ByteArray) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, errorMessage = null) }
            try {
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(pdfBytes)
                        out.flush()
                    } ?: throw IllegalStateException("Не удалось открыть файл для записи")
                }
                _state.update {
                    it.copy(
                        isBusy = false,
                        statusMessage = "PDF сохранён (${pdfBytes.size / 1024} КБ)"
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Ошибка сохранения PDF: ${e.localizedMessage ?: e.message}"
                    )
                }
            }
        }
    }

    private fun recalculate(syncPosText: Boolean = false) {
        val cur = _state.value
        val result = calculateLayout(buildLayoutInput(cur))
        _state.update {
            if (syncPosText) {
                it.copy(
                    layoutResult = result,
                    posXText = String.format(Locale.US, "%.1f", result.placedXMm),
                    posYText = String.format(Locale.US, "%.1f", result.placedYMm)
                )
            } else {
                it.copy(layoutResult = result)
            }
        }
    }

    private fun buildLayoutInput(cur: UiState): LayoutInput {
        val info = cur.imageInfo
        return LayoutInput(
            sourceWidthPx = info?.widthPx ?: 0u,
            sourceHeightPx = info?.heightPx ?: 0u,
            targetWidth = cur.widthText.toDoubleOrNull() ?: 0.0,
            targetHeight = cur.heightText.toDoubleOrNull() ?: 0.0,
            unit = cur.unit,
            dpi = parsePositive(cur.dpiText, 300.0),
            fitMode = cur.fitMode,
            cropOffsetX = cur.cropOffsetX.toDouble(),
            cropOffsetY = cur.cropOffsetY.toDouble(),
            orientation = cur.orientation,
            nonPrintableMarginMm = cur.nonPrintableMarginMm.toDouble(),
            positionXMm = cur.positionXMm,
            positionYMm = cur.positionYMm,
            calibrationScale = cur.calibrationScale.toDouble(),
            allowBleedClip = cur.allowBleedClip
        )
    }

    private fun decodePreviewBitmap(bytes: ByteArray, exifOrientation: Int): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        val maxSide = 1600
        var sampleSize = 1
        while (boundsOpts.outWidth / sampleSize > maxSide || boundsOpts.outHeight / sampleSize > maxSide) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
        val matrix = Matrix()
        when (exifOrientation) {
            2 -> matrix.postScale(-1f, 1f)
            3 -> matrix.postRotate(180f)
            4 -> matrix.postScale(1f, -1f)
            5 -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            6 -> matrix.postRotate(90f)
            7 -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            8 -> matrix.postRotate(270f)
            else -> return raw
        }
        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (rotated != raw) {
            raw.recycle()
        }
        return rotated
    }

    private fun sanitizeDecimalInput(input: String): String {
        val normalized = input.replace(',', '.')
        val sb = StringBuilder()
        var hasDot = false
        for (ch in normalized) {
            if (ch.isDigit()) {
                sb.append(ch)
            } else if (ch == '.' && !hasDot) {
                hasDot = true
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun sanitizeSignedDecimalInput(input: String): String {
        val normalized = input.replace(',', '.')
        val sb = StringBuilder()
        var hasDot = false
        for ((idx, ch) in normalized.withIndex()) {
            if (ch == '-' && idx == 0) {
                sb.append(ch)
            } else if (ch.isDigit()) {
                sb.append(ch)
            } else if (ch == '.' && !hasDot) {
                hasDot = true
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun parsePositive(text: String, fallback: Double): Double {
        val v = text.toDoubleOrNull()
        return if (v != null && v > 0.0) v else fallback
    }

    private fun formatDim(value: Double, unit: MeasurementUnit): String {
        return when (unit) {
            MeasurementUnit.PIXELS -> String.format(Locale.US, "%.0f", value)
            MeasurementUnit.INCHES -> String.format(Locale.US, "%.2f", value)
            MeasurementUnit.CENTIMETERS -> String.format(Locale.US, "%.2f", value)
            MeasurementUnit.MILLIMETERS -> String.format(Locale.US, "%.1f", value)
        }
    }
}

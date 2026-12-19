package com.rustprint.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.rustprint.engine.FitMode
import com.rustprint.engine.MeasurementUnit
import com.rustprint.engine.PageOrientation
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RustPrintApp(
    viewModel: MainViewModel,
    onPickPhoto: () -> Unit,
    onSavePdf: () -> Unit,
    onPrintPdf: () -> Unit,
    onScanPrinters: () -> Unit,
    onConnectManualIp: () -> Unit,
    onQueryPrinterProfile: () -> Unit,
    onImportPpdFile: () -> Unit,
    onPrintDirectEpson: () -> Unit,
    onShareToEpsonApp: () -> Unit,
    onOpenPackage: (String) -> Unit,
    onOpenSupportPage: (String) -> Unit
) {
    val state by viewModel.state.collectAsState()
    var showPrintHintDialog by remember { mutableStateOf(false) }

    val cropWarning = remember(
        state.fitMode,
        state.imageInfo,
        state.layoutResult?.targetWidthMm,
        state.layoutResult?.targetHeightMm
    ) { viewModel.computeCropWarning(state) }

    val fitMismatch = remember(
        state.fitMode,
        state.imageInfo,
        state.layoutResult
    ) { viewModel.computeFitMismatchWarning(state) }

    val canExport = state.imageBytes != null && state.layoutResult?.valid == true && !state.isBusy

    if (showPrintHintDialog) {
        AlertDialog(
            onDismissRequest = { showPrintHintDialog = false },
            icon = { Icon(Icons.Default.Print, contentDescription = null) },
            title = { Text("Точная печать без искажений") },
            text = {
                Text(
                    "В системном окне печати выберите:\n" +
                        "• Формат бумаги: A4\n" +
                        "• Масштаб: 100% / Фактический размер (без «По размеру страницы»)\n" +
                        "• Тип бумаги: ${state.selectedMediaDisplayName}\n\n" +
                        "Для печати без полей учитывайте, что драйвер слегка увеличивает картинку (~2–3%), поэтому для точных мм лучше выключить режим «Без полей»."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showPrintHintDialog = false
                        onPrintPdf()
                    }
                ) {
                    Text("Продолжить печать")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPrintHintDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("RustPrint A4") },
                actions = {
                    FilledTonalButton(
                        onClick = onPickPhoto,
                        modifier = Modifier.padding(end = 12.dp)
                    ) {
                        Icon(
                            Icons.Default.AddPhotoAlternate,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Фото")
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 4.dp,
                shadowElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onSavePdf,
                        enabled = canExport,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (state.isBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text("Сохранить PDF")
                    }

                    Button(
                        onClick = { showPrintHintDialog = true },
                        enabled = canExport,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Сист. печать")
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // A4 Preview Canvas
            A4PreviewCanvas(
                bitmap = state.previewBitmap,
                layout = state.layoutResult,
                fitMode = state.fitMode,
                cropOffsetX = state.cropOffsetX,
                cropOffsetY = state.cropOffsetY,
                nonPrintableMarginMm = state.nonPrintableMarginMm,
                drawCropMarks = state.drawCropMarks,
                drawCalibrationRuler = state.drawCalibrationRuler,
                calibrationScale = state.calibrationScale,
                allowBleedClip = state.allowBleedClip,
                onPositionDragged = viewModel::onPositionDragged
            )

            // Layout summary metrics bar
            state.layoutResult?.let { layout ->
                Text(
                    text = String.format(
                        Locale.US,
                        "Лист A4: %.0f×%.0f мм  •  Фото: %.1f×%.1f мм (%d×%d px)  •  Эфф. DPI: %.0f",
                        layout.pageWidthMm,
                        layout.pageHeightMm,
                        layout.placedWidthMm,
                        layout.placedHeightMm,
                        layout.placedWidthPx.toInt(),
                        layout.placedHeightPx.toInt(),
                        layout.effectiveDpi
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Fit size mismatch banner
                if (fitMismatch != null) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0)),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Default.WarningAmber,
                                    contentDescription = null,
                                    tint = Color(0xFFE65100),
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "Режим Fit уменьшил размер до %.1f×%.1f мм (вместо %.1f×%.1f мм).",
                                        fitMismatch.actualW,
                                        fitMismatch.actualH,
                                        fitMismatch.targetW,
                                        fitMismatch.targetH
                                    ),
                                    color = Color(0xFFE65100),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            FilledTonalButton(onClick = { viewModel.onFitModeChanged(FitMode.STRETCH) }) {
                                Text(
                                    String.format(Locale.US, "Stretch (ровно %.1f×%.1f мм)", fitMismatch.targetW, fitMismatch.targetH),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                }

                // Crop warning banner
                if (cropWarning != null) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFE3F2FD)),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Default.ContentCut,
                                    contentDescription = null,
                                    tint = Color(0xFF0D47A1),
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Режим Crop обрезает фото ${cropWarning.axisLabel} (~${cropWarning.percentCropped}%).",
                                    color = Color(0xFF0D47A1),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(onClick = { viewModel.onFitModeChanged(FitMode.FIT) }) {
                                    Text("Fit (целиком)", style = MaterialTheme.typography.labelMedium)
                                }
                                OutlinedButton(onClick = { viewModel.onFitModeChanged(FitMode.STRETCH) }) {
                                    Text("Stretch (точно в мм)", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }

                // Validation & Warning banners
                if (layout.exceedsPageBounds && !state.allowBleedClip) {
                    BannerCard(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        icon = Icons.Default.ErrorOutline,
                        text = "Фото выходит за пределы листа A4 (${layout.pageWidthMm.toInt()}×${layout.pageHeightMm.toInt()} мм). Уменьшите размер или включите «Обрезать по краю A4» в разделе Позиция."
                    )
                } else if (layout.exceedsPageBounds && state.allowBleedClip) {
                    BannerCard(
                        containerColor = Color(0xFFFFF3E0),
                        contentColor = Color(0xFFE65100),
                        icon = Icons.Default.WarningAmber,
                        text = "Вынос за границы A4 активен: часть за листом обрежется по краю A4."
                    )
                }
                if (layout.entersNonPrintableZone) {
                    BannerCard(
                        containerColor = Color(0xFFFFF3E0),
                        contentColor = Color(0xFFE65100),
                        icon = Icons.Default.WarningAmber,
                        text = "Фото попадает в непечатаемую зону (${String.format(Locale.US, "%.1f", state.nonPrintableMarginMm)} мм от края)."
                    )
                }
                if (layout.lowDpiWarning && state.imageInfo != null) {
                    BannerCard(
                        containerColor = Color(0xFFFFF8E1),
                        contentColor = Color(0xFFF57F17),
                        icon = Icons.Default.WarningAmber,
                        text = "Низкое качество печати: ${layout.effectiveDpi.toInt()} DPI (рекомендуется ≥ 180–300 DPI)."
                    )
                }
            }

            state.errorMessage?.let { err ->
                BannerCard(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    icon = Icons.Default.ErrorOutline,
                    text = err
                )
            }

            state.statusMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            // ---- Container 1: Dimensions, Units & Orientation ----
            val unitLabel = when (state.unit) {
                MeasurementUnit.MILLIMETERS -> "мм"
                MeasurementUnit.CENTIMETERS -> "см"
                MeasurementUnit.INCHES -> "дюйм."
                MeasurementUnit.PIXELS -> "px"
            }
            val orientLabel = if (state.orientation == PageOrientation.PORTRAIT) "Книжная" else "Альбомная"
            CollapsibleSection(
                title = "Размеры и единицы",
                summary = "${state.widthText} × ${state.heightText} $unitLabel • ${state.dpiText} DPI • $orientLabel",
                icon = Icons.Default.AspectRatio,
                initiallyExpanded = true
            ) {
                // Unit selector chips
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val units = listOf(
                        MeasurementUnit.MILLIMETERS to "мм",
                        MeasurementUnit.CENTIMETERS to "см",
                        MeasurementUnit.INCHES to "дюймы",
                        MeasurementUnit.PIXELS to "px"
                    )
                    units.forEach { (unit, label) ->
                        FilterChip(
                            selected = state.unit == unit,
                            onClick = { viewModel.onUnitChanged(unit) },
                            label = { Text(label) }
                        )
                    }
                }

                // Width + Lock Aspect Ratio + Height
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = state.widthText,
                        onValueChange = viewModel::onWidthChanged,
                        label = { Text("Ширина") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                    if (state.lockAspectRatio) {
                        FilledTonalIconButton(onClick = viewModel::onToggleLockAspectRatio) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = "Пропорции заблокированы",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    } else {
                        IconButton(onClick = viewModel::onToggleLockAspectRatio) {
                            Icon(
                                imageVector = Icons.Default.LockOpen,
                                contentDescription = "Пропорции разблокированы",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    OutlinedTextField(
                        value = state.heightText,
                        onValueChange = viewModel::onHeightChanged,
                        label = { Text("Высота") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                }

                // DPI field + Page Orientation
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = state.dpiText,
                        onValueChange = viewModel::onDpiChanged,
                        label = { Text("DPI") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(105.dp)
                    )
                    Spacer(Modifier.weight(1f))
                    FilterChip(
                        selected = state.orientation == PageOrientation.PORTRAIT,
                        onClick = { viewModel.onOrientationChanged(PageOrientation.PORTRAIT) },
                        label = { Text("Книжная") }
                    )
                    FilterChip(
                        selected = state.orientation == PageOrientation.LANDSCAPE,
                        onClick = { viewModel.onOrientationChanged(PageOrientation.LANDSCAPE) },
                        label = { Text("Альбомная") }
                    )
                }
            }

            // ---- Container 2: Fit Mode & Crop ----
            val fitSummary = when (state.fitMode) {
                FitMode.FIT -> "Fit (вписать целиком)"
                FitMode.STRETCH -> "Stretch (ровно в заданные Ш×В)"
                FitMode.CROP -> String.format(Locale.US, "Crop (X: %.2f, Y: %.2f)", state.cropOffsetX, state.cropOffsetY)
            }
            CollapsibleSection(
                title = "Подгонка и обрезка",
                summary = fitSummary,
                icon = Icons.Default.Crop,
                initiallyExpanded = false
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val modes = listOf(
                        FitMode.FIT to "Fit",
                        FitMode.STRETCH to "Stretch",
                        FitMode.CROP to "Crop"
                    )
                    modes.forEach { (mode, label) ->
                        FilterChip(
                            selected = state.fitMode == mode,
                            onClick = { viewModel.onFitModeChanged(mode) },
                            label = { Text(label) }
                        )
                    }
                }

                Text(
                    text = when (state.fitMode) {
                        FitMode.FIT -> "Fit: вписывает фото целиком без обрезки и без искажения пропорций."
                        FitMode.STRETCH -> "Stretch: растягивает фото ровно в заданные Ш×В без обрезки краёв."
                        FitMode.CROP -> "Crop: заполняет Ш×В с сохранением пропорций (лишние края обрезаются)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (state.fitMode == FitMode.CROP) {
                    Column {
                        Text(
                            text = String.format(Locale.US, "Смещение обрезки X: %.2f", state.cropOffsetX),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Slider(
                            value = state.cropOffsetX,
                            onValueChange = { viewModel.onCropOffsetChanged(it, state.cropOffsetY) },
                            valueRange = -1f..1f
                        )
                        Text(
                            text = String.format(Locale.US, "Смещение обрезки Y: %.2f", state.cropOffsetY),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Slider(
                            value = state.cropOffsetY,
                            onValueChange = { viewModel.onCropOffsetChanged(state.cropOffsetX, it) },
                            valueRange = -1f..1f
                        )
                    }
                }
            }

            // ---- Container 3: Position on A4 & Bleed ----
            val posSummary = buildString {
                val lx = state.layoutResult?.placedXMm ?: 0.0
                val ly = state.layoutResult?.placedYMm ?: 0.0
                append(String.format(Locale.US, "X: %.1f мм, Y: %.1f мм", lx, ly))
                if (state.allowBleedClip) append(" • Вынос за край")
            }
            CollapsibleSection(
                title = "Позиция на листе A4",
                summary = posSummary,
                icon = Icons.Default.OpenWith,
                initiallyExpanded = false
            ) {
                Text(
                    "Быстрое выравнивание (или удерживайте фото на превью для перетаскивания с магнитом):",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val rows = listOf(
                    listOf("↖ Верх-Л" to (-1 to -1), "↑ Верх" to (0 to -1), "↗ Верх-П" to (1 to -1)),
                    listOf("← Лево" to (-1 to 0), "⊙ Центр" to (0 to 0), "→ Право" to (1 to 0)),
                    listOf("↙ Низ-Л" to (-1 to 1), "↓ Низ" to (0 to 1), "↘ Низ-П" to (1 to 1))
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    rows.forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowItems.forEach { (label, pair) ->
                                val isCenterBtn = pair.first == 0 && pair.second == 0
                                if (isCenterBtn) {
                                    FilledTonalButton(
                                        onClick = { viewModel.alignPhoto(pair.first, pair.second) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(label, style = MaterialTheme.typography.labelSmall)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { viewModel.alignPhoto(pair.first, pair.second) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(label, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = state.posXText,
                        onValueChange = viewModel::onPositionXTextChanged,
                        label = { Text("X слева (мм)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = state.posYText,
                        onValueChange = viewModel::onPositionYTextChanged,
                        label = { Text("Y сверху (мм)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Обрезать по краю A4 (вынос за границы)", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Разрешает сдвигать фото за пределы листа и экспортировать видимую часть",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.allowBleedClip,
                        onCheckedChange = viewModel::onAllowBleedClipChanged
                    )
                }
            }

            // ---- Container 4: PDF, Margins & Calibration ----
            val calSummary = String.format(
                Locale.US,
                "Поля %.1f мм • Масштаб %.3f%s",
                state.nonPrintableMarginMm,
                state.calibrationScale,
                if (state.drawCropMarks) " • Метки" else ""
            )
            CollapsibleSection(
                title = "PDF, поля и калибровка",
                summary = calSummary,
                icon = Icons.Default.Tune,
                initiallyExpanded = false
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Метки реза (crop marks)", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = state.drawCropMarks,
                        onCheckedChange = viewModel::onDrawCropMarksChanged
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Контрольная линейка 50 мм", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = state.drawCalibrationRuler,
                        onCheckedChange = viewModel::onDrawCalibrationRulerChanged
                    )
                }

                Column {
                    Text(
                        text = String.format(Locale.US, "Непечатаемая зона: %.1f мм", state.nonPrintableMarginMm),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = state.nonPrintableMarginMm,
                        onValueChange = viewModel::onNonPrintableMarginChanged,
                        valueRange = 0f..15f
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = String.format(Locale.US, "Калибровка масштаба принтера: %.3f", state.calibrationScale),
                            style = MaterialTheme.typography.bodySmall
                        )
                        TextButton(onClick = { viewModel.onCalibrationScaleChanged(1.0f) }) {
                            Text("1.000")
                        }
                    }
                    Slider(
                        value = state.calibrationScale,
                        onValueChange = viewModel::onCalibrationScaleChanged,
                        valueRange = 0.85f..1.15f
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = state.measuredRulerText,
                            onValueChange = viewModel::onMeasuredRulerTextChanged,
                            label = { Text("Факт линейки 50 мм (мм)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalButton(onClick = viewModel::applyMeasuredRuler) {
                            Text("Откалибр.")
                        }
                    }
                }
            }

            // ---- Container 5: Epson Printer & Paper ----
            EpsonPrinterSection(
                state = state,
                canExport = canExport,
                onScanPrinters = onScanPrinters,
                onSelectPrinter = viewModel::selectPrinter,
                onManualIpChanged = viewModel::onManualPrinterIpChanged,
                onConnectManualIp = onConnectManualIp,
                onPaperTypeChanged = viewModel::onPaperTypeChanged,
                onCustomMediaSelected = viewModel::onCustomMediaSelected,
                onPrintQualityChanged = viewModel::onPrintQualityChanged,
                onColorModeChanged = viewModel::onColorModeChanged,
                onPrintDirectEpson = onPrintDirectEpson,
                onShareToEpsonApp = onShareToEpsonApp
            )

            // ---- Container 6: Custom Drivers (PPD) & Epson Apps ----
            PpdDriverSection(
                state = state,
                onModelNameChanged = viewModel::onModelNameChanged,
                onQueryPrinterProfile = onQueryPrinterProfile,
                onImportPpdFile = onImportPpdFile,
                onSelectPpdDriver = viewModel::selectPpdDriver,
                onDeletePpdDriver = viewModel::deletePpdDriver,
                onApplyPpdDpi = viewModel::onApplyPpdDpi,
                onOpenPackage = onOpenPackage,
                onOpenSupportPage = onOpenSupportPage
            )

            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun BannerCard(
    containerColor: Color,
    contentColor: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = containerColor),
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(20.dp))
            Text(text = text, color = contentColor, style = MaterialTheme.typography.bodySmall)
        }
    }
}

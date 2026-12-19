package com.rustprint.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rustprint.print.DiscoveredPrinter
import com.rustprint.print.EpsonCatalog
import com.rustprint.print.EpsonColorMode
import com.rustprint.print.EpsonPaperType
import com.rustprint.print.EpsonPrintQuality
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EpsonPrinterSection(
    state: UiState,
    canExport: Boolean,
    onScanPrinters: () -> Unit,
    onSelectPrinter: (DiscoveredPrinter) -> Unit,
    onManualIpChanged: (String) -> Unit,
    onConnectManualIp: () -> Unit,
    onPaperTypeChanged: (EpsonPaperType) -> Unit,
    onCustomMediaSelected: (displayName: String, ippKeyword: String) -> Unit,
    onPrintQualityChanged: (EpsonPrintQuality) -> Unit,
    onColorModeChanged: (EpsonColorMode) -> Unit,
    onPrintDirectEpson: () -> Unit,
    onShareToEpsonApp: () -> Unit
) {
    var paperMenuExpanded by remember { mutableStateOf(false) }
    val activePpd = state.activePpdDriver

    val supportedMediaKeywords = remember(state.selectedPrinter, state.savedModelProfile) {
        (state.selectedPrinter?.capabilities?.mediaTypes
            ?: state.savedModelProfile?.capabilities?.mediaTypes
            ?: emptyList())
            .map { it.lowercase() }
            .toSet()
    }

    val summary = buildString {
        append(state.selectedPrinter?.name ?: "Принтер не выбран")
        append(" • ")
        append(state.selectedMediaDisplayName)
    }

    CollapsibleSection(
        title = "Принтер Epson и бумага",
        summary = summary,
        icon = Icons.Default.Wifi,
        initiallyExpanded = false
    ) {
        Text(
            text = "Подключите телефон к Wi-Fi Direct принтера (DIRECT-XX-L3250) и нажмите «Найти». Поддерживается прямая печать IPP (PDF / PWG-Raster / JPEG).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Scan + Manual IP row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = state.manualPrinterIp,
                onValueChange = onManualIpChanged,
                label = { Text("IP принтера") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(
                onClick = onConnectManualIp,
                enabled = !state.isScanningPrinters
            ) {
                Text("IP")
            }
            Button(
                onClick = onScanPrinters,
                enabled = !state.isScanningPrinters
            ) {
                if (state.isScanningPrinters) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(4.dp))
                Text("Найти")
            }
        }

        // Discovered printers list
        if (state.discoveredPrinters.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                state.discoveredPrinters.forEach { printer ->
                    val isSelected = state.selectedPrinter?.id == printer.id
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectPrinter(printer) },
                        colors = CardDefaults.cardColors(
                            containerColor = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                            }
                        ),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = printer.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                )
                                Text(
                                    text = "${printer.host}:${printer.port} • ${printer.source}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = "Выбран",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        state.printerStatusMessage?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        HorizontalDivider()

        // Paper type selection
        val ppdMediaList = activePpd?.info?.mediaTypes.orEmpty()
        Text(
            text = if (ppdMediaList.isNotEmpty()) "Тип бумаги (из PPD-драйвера)" else "Тип бумаги (цветопрофиль)",
            style = MaterialTheme.typography.labelLarge
        )

        ExposedDropdownMenuBox(
            expanded = paperMenuExpanded,
            onExpandedChange = { paperMenuExpanded = !paperMenuExpanded },
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = state.selectedMediaDisplayName,
                onValueChange = {},
                readOnly = true,
                label = { Text("Бумага") },
                supportingText = {
                    val confirmed = supportedMediaKeywords.contains(state.selectedMediaIppKeyword.lowercase())
                    Text(
                        if (confirmed) "IPP: ${state.selectedMediaIppKeyword} • подтверждено принтером ✓"
                        else "IPP: ${state.selectedMediaIppKeyword}"
                    )
                },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = paperMenuExpanded) },
                modifier = Modifier
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                    .fillMaxWidth()
            )
            ExposedDropdownMenu(
                expanded = paperMenuExpanded,
                onDismissRequest = { paperMenuExpanded = false }
            ) {
                if (ppdMediaList.isNotEmpty()) {
                    ppdMediaList.forEach { m ->
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        text = m.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (m.displayName == state.selectedMediaDisplayName) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                    Text(
                                        text = "${m.keyword} → ${m.ippKeyword}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            },
                            onClick = {
                                onCustomMediaSelected(m.displayName, m.ippKeyword)
                                paperMenuExpanded = false
                            }
                        )
                    }
                } else {
                    EpsonPaperType.entries.forEach { paper ->
                        val confirmed = supportedMediaKeywords.contains(paper.ippKeyword)
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        text = if (confirmed) "${paper.displayName} ✓" else paper.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (paper == state.paperType) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                    Text(
                                        text = paper.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            },
                            onClick = {
                                onPaperTypeChanged(paper)
                                paperMenuExpanded = false
                            }
                        )
                    }
                }
            }
        }

        // Quality & Color chips
        Text("Качество печати", style = MaterialTheme.typography.labelLarge)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            EpsonPrintQuality.entries.forEach { q ->
                FilterChip(
                    selected = state.printQuality == q,
                    onClick = { onPrintQualityChanged(q) },
                    label = { Text(q.label) }
                )
            }
        }

        Text("Цвет", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EpsonColorMode.entries.forEach { mode ->
                FilterChip(
                    selected = state.colorMode == mode,
                    onClick = { onColorModeChanged(mode) },
                    label = { Text(mode.label) }
                )
            }
        }

        // Direct Epson print actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onPrintDirectEpson,
                enabled = canExport && state.selectedPrinter != null && !state.isPrintingDirect,
                modifier = Modifier.weight(1f)
            ) {
                if (state.isPrintingDirect) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text("Печать IPP")
            }

            FilledTonalButton(
                onClick = onShareToEpsonApp,
                enabled = canExport,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("В Epson App")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PpdDriverSection(
    state: UiState,
    onModelNameChanged: (String) -> Unit,
    onQueryPrinterProfile: () -> Unit,
    onImportPpdFile: () -> Unit,
    onSelectPpdDriver: (String?) -> Unit,
    onDeletePpdDriver: (String) -> Unit,
    onApplyPpdDpi: (Int) -> Unit,
    onOpenPackage: (String) -> Unit,
    onOpenSupportPage: (String) -> Unit
) {
    val context = LocalContext.current
    var modelMenuExpanded by remember { mutableStateOf(false) }
    var showPpdDetails by remember { mutableStateOf(true) }
    val activePpd = state.activePpdDriver

    val enablerInstalled = remember {
        runCatching { context.packageManager.getPackageInfo(EpsonCatalog.EPSON_PRINT_ENABLER_PKG, 0) != null }.getOrDefault(false)
    }
    val smartPanelInstalled = remember {
        runCatching { context.packageManager.getPackageInfo(EpsonCatalog.EPSON_SMART_PANEL_PKG, 0) != null }.getOrDefault(false)
    }
    val iPrintInstalled = remember {
        runCatching { context.packageManager.getPackageInfo(EpsonCatalog.EPSON_IPRINT_PKG, 0) != null }.getOrDefault(false)
    }

    val summary = if (activePpd != null) {
        "${activePpd.info.modelName} (бумаг: ${activePpd.info.mediaTypes.size})"
    } else {
        "Стандартный • ${state.selectedModelName.ifBlank { "EcoTank L3250" }}"
    }

    CollapsibleSection(
        title = "Драйверы и профили (PPD)",
        summary = summary,
        icon = Icons.Default.Description,
        initiallyExpanded = false
    ) {
        // Full-width button so it never squishes on narrow screens
        FilledTonalButton(
            onClick = onImportPpdFile,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Загрузить файл драйвера (.ppd / .ppd.gz)")
        }

        if (state.ppdDrivers.isEmpty()) {
            Text(
                text = "Загрузите официальный .ppd или .ppd.gz драйвер (например, из Linux-пакета Epson ESC/P-R) — приложение разберёт реальные поля A4, бумаги и DPI.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = state.activePpdDriverId == null,
                    onClick = { onSelectPpdDriver(null) },
                    label = { Text("Стандартный профиль Epson") }
                )
                state.ppdDrivers.forEach { driver ->
                    val isActive = driver.id == state.activePpdDriverId
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectPpdDriver(driver.id) },
                        colors = CardDefaults.cardColors(
                            containerColor = if (isActive) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                            }
                        ),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = driver.info.modelName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal
                                )
                                Text(
                                    text = "${driver.info.manufacturer} • ${driver.fileName} • бумаг: ${driver.info.mediaTypes.size}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isActive) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = "Активен",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(onClick = { onDeletePpdDriver(driver.id) }) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Удалить PPD",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (activePpd != null) {
                val info = activePpd.info
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Разобранные параметры PPD",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            TextButton(onClick = { showPpdDetails = !showPpdDetails }) {
                                Text(if (showPpdDetails) "Скрыть" else "Показать")
                            }
                        }
                        if (showPpdDetails) {
                            Text("Модель: ${info.nickName}", style = MaterialTheme.typography.bodySmall)
                            Text(
                                text = if (info.hasA4Margins) {
                                    String.format(
                                        Locale.US,
                                        "Поля A4 (*ImageableArea): Л=%.1f  В=%.1f  П=%.1f  Н=%.1f мм",
                                        info.a4MarginsMm.left,
                                        info.a4MarginsMm.top,
                                        info.a4MarginsMm.right,
                                        info.a4MarginsMm.bottom
                                    )
                                } else {
                                    "Поля A4: не указаны в PPD"
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (info.filters.isNotEmpty()) {
                                Text(
                                    text = "Фильтр: ${info.filters.first()}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (info.resolutions.isNotEmpty()) {
                                Text("Разрешения из PPD (нажми чтобы применить DPI):", style = MaterialTheme.typography.bodySmall)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    info.resolutions.forEach { res ->
                                        val dpiInt = res.dpi.toInt()
                                        FilterChip(
                                            selected = state.dpiText == dpiInt.toString(),
                                            onClick = { onApplyPpdDpi(dpiInt) },
                                            label = { Text("$dpiInt DPI") }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider()

        Text(
            text = "Модель и опрос по IPP",
            style = MaterialTheme.typography.labelLarge
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ExposedDropdownMenuBox(
                expanded = modelMenuExpanded,
                onExpandedChange = { modelMenuExpanded = !modelMenuExpanded },
                modifier = Modifier.weight(1f)
            ) {
                OutlinedTextField(
                    value = state.selectedModelName,
                    onValueChange = {
                        onModelNameChanged(it)
                        modelMenuExpanded = true
                    },
                    label = { Text("Модель Epson") },
                    singleLine = true,
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = modelMenuExpanded) },
                    modifier = Modifier
                        .menuAnchor(MenuAnchorType.PrimaryEditable, enabled = true)
                        .fillMaxWidth()
                )
                val filteredModels = remember(state.selectedModelName) {
                    val q = state.selectedModelName.trim().lowercase()
                    if (q.isEmpty()) EpsonCatalog.models
                    else EpsonCatalog.models.filter { it.modelName.lowercase().contains(q) }
                }
                if (filteredModels.isNotEmpty()) {
                    ExposedDropdownMenu(
                        expanded = modelMenuExpanded,
                        onDismissRequest = { modelMenuExpanded = false }
                    ) {
                        filteredModels.forEach { preset ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(preset.modelName, style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            preset.series,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                onClick = {
                                    onModelNameChanged(preset.modelName)
                                    modelMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            FilledTonalButton(
                onClick = onQueryPrinterProfile,
                enabled = !state.isFetchingProfile
            ) {
                if (state.isFetchingProfile) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(4.dp))
                Text("Опросить")
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            OutlinedButton(
                onClick = { onOpenPackage(EpsonCatalog.EPSON_PRINT_ENABLER_PKG) }
            ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    if (enablerInstalled) "Print Enabler ✓" else "Print Enabler",
                    style = MaterialTheme.typography.labelMedium
                )
            }
            OutlinedButton(
                onClick = { onOpenPackage(EpsonCatalog.EPSON_SMART_PANEL_PKG) }
            ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    if (smartPanelInstalled) "Smart Panel ✓" else "Smart Panel",
                    style = MaterialTheme.typography.labelMedium
                )
            }
            OutlinedButton(
                onClick = { onOpenPackage(EpsonCatalog.EPSON_IPRINT_PKG) }
            ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    if (iPrintInstalled) "iPrint ✓" else "iPrint",
                    style = MaterialTheme.typography.labelMedium
                )
            }
            TextButton(
                onClick = { onOpenSupportPage(state.selectedModelName.ifBlank { "EcoTank L3250" }) }
            ) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Сайт Epson", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

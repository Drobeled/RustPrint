package com.rustprint

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.FileProvider
import com.rustprint.engine.PageOrientation
import com.rustprint.print.EpsonCatalog
import com.rustprint.print.PdfPrintDocumentAdapter
import com.rustprint.ui.MainViewModel
import com.rustprint.ui.RustPrintApp
import com.rustprint.ui.theme.RustPrintTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private var pendingPdfToSave: ByteArray? = null

    private val photoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.loadImage(contentResolver, uri)
        }
    }

    private val savePdfLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        val pdfBytes = pendingPdfToSave
        pendingPdfToSave = null
        if (uri != null && pdfBytes != null) {
            viewModel.savePdfToUri(contentResolver, uri, pdfBytes)
        }
    }

    private val ppdPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val fileName = resolveDisplayName(uri) ?: "custom.ppd"
            viewModel.importPpdFile(contentResolver, uri, fileName)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        viewModel.initStore(this)

        setContent {
            RustPrintTheme {
                RustPrintApp(
                    viewModel = viewModel,
                    onPickPhoto = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onSavePdf = {
                        viewModel.generatePdf { pdfBytes ->
                            pendingPdfToSave = pdfBytes
                            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                            savePdfLauncher.launch("RustPrint_A4_$stamp.pdf")
                        }
                    },
                    onPrintPdf = {
                        viewModel.generatePdf { pdfBytes ->
                            launchSystemPrint(pdfBytes)
                        }
                    },
                    onScanPrinters = {
                        viewModel.scanPrinters(this)
                    },
                    onConnectManualIp = {
                        viewModel.connectManualIp(this)
                    },
                    onQueryPrinterProfile = {
                        viewModel.queryPrinterProfile(this)
                    },
                    onImportPpdFile = {
                        ppdPickerLauncher.launch(arrayOf("*/*"))
                    },
                    onPrintDirectEpson = {
                        viewModel.printDirectToEpson(this)
                    },
                    onShareToEpsonApp = {
                        viewModel.generatePdf { pdfBytes ->
                            sharePdfToEpsonApp(pdfBytes)
                        }
                    },
                    onOpenPackage = { pkg ->
                        openPackageOrPlayStore(pkg)
                    },
                    onOpenSupportPage = { modelName ->
                        openUrl(EpsonCatalog.officialSupportSearchUrl(modelName))
                    }
                )
            }
        }
    }

    private fun launchSystemPrint(pdfBytes: ByteArray) {
        val printManager = getSystemService(Context.PRINT_SERVICE) as PrintManager
        val orientation = viewModel.state.value.orientation
        val mediaSize = if (orientation == PageOrientation.LANDSCAPE) {
            PrintAttributes.MediaSize.ISO_A4.asLandscape()
        } else {
            PrintAttributes.MediaSize.ISO_A4.asPortrait()
        }
        val attributes = PrintAttributes.Builder()
            .setMediaSize(mediaSize)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()

        val jobName = "RustPrint_A4_Photo"
        val adapter = PdfPrintDocumentAdapter(
            documentName = jobName,
            fallbackPdfBytes = pdfBytes,
            pdfGenerator = { l, t, r, b ->
                viewModel.buildPrintablePdfSync(l, t, r, b) ?: pdfBytes
            },
            onMarginsApplied = { l, t, r, b ->
                runOnUiThread { viewModel.reportPrintMargins(l, t, r, b) }
            }
        )
        printManager.print(jobName, adapter, attributes)
    }

    private fun sharePdfToEpsonApp(pdfBytes: ByteArray) {
        val exportDir = File(cacheDir, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val pdfFile = File(exportDir, "RustPrint_A4_$stamp.pdf")
        pdfFile.writeBytes(pdfBytes)

        val uri = FileProvider.getUriForFile(
            this,
            "${applicationContext.packageName}.fileprovider",
            pdfFile
        )

        val baseIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, pdfFile.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        // Open chooser so user can pick Epson Smart Panel / Epson iPrint / any print app
        val chooser = Intent.createChooser(baseIntent, "Открыть PDF в Epson Smart Panel / iPrint")
        runCatching { startActivity(chooser) }
    }

    private fun openPackageOrPlayStore(packageName: String) {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent != null) {
            runCatching { startActivity(launchIntent) }
            return
        }
        val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName"))
        if (runCatching { startActivity(marketIntent) }.isFailure) {
            openUrl(EpsonCatalog.playStoreUrl(packageName))
        }
    }

    private fun openUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        runCatching { startActivity(intent) }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }
}

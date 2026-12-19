package com.rustprint.print

import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import java.io.FileOutputStream
import java.io.IOException

/**
 * Generates a vector PDF whose MediaBox matches the exact printable area reported by the
 * active Android print service (newAttributes.minMargins).
 *
 * When a print service (e.g., Epson / Default Print Service) shrinks a full 210x297 mm PDF
 * to fit inside its hardware margins (e.g., 204x291 mm = -2.86%), giving it a MediaBox of
 * 204x291 mm with content shifted by (-leftMargin, -bottomMargin) forces scale = 1.0000.
 */
class PdfPrintDocumentAdapter(
    private val documentName: String,
    private val fallbackPdfBytes: ByteArray,
    private val pdfGenerator: (leftMm: Double, topMm: Double, rightMm: Double, bottomMm: Double) -> ByteArray,
    private val onMarginsApplied: (leftMm: Double, topMm: Double, rightMm: Double, bottomMm: Double) -> Unit = { _, _, _, _ -> }
) : PrintDocumentAdapter() {

    private var activeMarginsMm = doubleArrayOf(0.0, 0.0, 0.0, 0.0)

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback,
        extras: Bundle?
    ) {
        if (cancellationSignal?.isCanceled == true) {
            callback.onLayoutCancelled()
            return
        }

        val margins = newAttributes.minMargins
        if (margins != null) {
            // PrintAttributes.Margins are in mils (1/1000 inch)
            val leftMm = (margins.leftMils * 0.0254).coerceIn(0.0, 20.0)
            val topMm = (margins.topMils * 0.0254).coerceIn(0.0, 20.0)
            val rightMm = (margins.rightMils * 0.0254).coerceIn(0.0, 20.0)
            val bottomMm = (margins.bottomMils * 0.0254).coerceIn(0.0, 20.0)
            activeMarginsMm = doubleArrayOf(leftMm, topMm, rightMm, bottomMm)
        } else {
            activeMarginsMm = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        }

        val info = PrintDocumentInfo.Builder(documentName)
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(1)
            .build()

        val changed = oldAttributes?.minMargins != newAttributes.minMargins ||
            oldAttributes?.mediaSize != newAttributes.mediaSize
        callback.onLayoutFinished(info, changed)
    }

    override fun onWrite(
        pages: Array<out PageRange>,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback
    ) {
        if (cancellationSignal?.isCanceled == true) {
            callback.onWriteCancelled()
            return
        }

        try {
            val l = activeMarginsMm[0]
            val t = activeMarginsMm[1]
            val r = activeMarginsMm[2]
            val b = activeMarginsMm[3]

            val bytesToWrite = if (l > 0.05 || t > 0.05 || r > 0.05 || b > 0.05) {
                runCatching { pdfGenerator(l, t, r, b) }.getOrDefault(fallbackPdfBytes)
            } else {
                fallbackPdfBytes
            }

            onMarginsApplied(l, t, r, b)

            FileOutputStream(destination.fileDescriptor).use { out ->
                out.write(bytesToWrite)
                out.flush()
            }
            callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
        } catch (e: IOException) {
            callback.onWriteFailed(e.localizedMessage ?: "Ошибка записи PDF для печати")
        }
    }
}

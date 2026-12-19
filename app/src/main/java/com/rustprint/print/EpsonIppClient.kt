package com.rustprint.print

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.math.roundToInt

sealed class IppPrintResult {
    data class Success(val message: String, val jobId: Int? = null, val formatUsed: String) : IppPrintResult()
    data class Failure(val reason: String, val suggestFallbackApp: Boolean = true) : IppPrintResult()
}

data class ProbeResult(
    val printer: DiscoveredPrinter? = null,
    val diagnostic: String = ""
)

object EpsonIppClient {
    private val requestIdGen = AtomicInteger(1)

    // IPP value tags (RFC 8010)
    private const val TAG_OPERATION_ATTRS = 0x01
    private const val TAG_JOB_ATTRS = 0x02
    private const val TAG_END_ATTRS = 0x03

    private const val TAG_INTEGER = 0x21
    private const val TAG_ENUM = 0x23
    private const val TAG_RESOLUTION = 0x32
    private const val TAG_TEXT_WITH_LANG = 0x35
    private const val TAG_NAME_WITH_LANG = 0x36
    private const val TAG_TEXT = 0x41
    private const val TAG_NAME = 0x42
    private const val TAG_KEYWORD = 0x44
    private const val TAG_URI = 0x45
    private const val TAG_CHARSET = 0x47
    private const val TAG_NATURAL_LANG = 0x48
    private const val TAG_MIME_MEDIA_TYPE = 0x49

    private const val OP_PRINT_JOB = 0x0002
    private const val OP_GET_PRINTER_ATTRS = 0x000B

    /**
     * Finds the active Wi-Fi Network explicitly.
     * Crucial for Wi-Fi Direct printers (no internet): Android keeps the default process network
     * on cellular data, so plain URL.openConnection() routes 192.168.223.1 to mobile data and fails.
     */
    fun findWifiNetwork(context: Context): Network? {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        @Suppress("DEPRECATION")
        val networks = cm.allNetworks
        return networks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net)
            caps != null &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        } ?: networks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net)
            caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }
    }

    fun probeHostDetailed(
        context: Context,
        host: String,
        port: Int = 631,
        sourceLabel: String = "Wi-Fi Direct"
    ): ProbeResult {
        val cleanHost = host.trim().removePrefix("http://").removePrefix("https://").substringBefore("/")
        if (cleanHost.isEmpty()) return ProbeResult(null, "Пустой IP-адрес")

        val wifiNet = findWifiNetwork(context)
        val errors = mutableListOf<String>()

        for (path in EpsonCatalog.commonIppPaths) {
            val res = try {
                getPrinterAttributesDetailed(wifiNet, cleanHost, port, path, timeoutMs = 2800)
            } catch (e: Exception) {
                errors.add("$path: ${e.javaClass.simpleName}: ${e.message}")
                null
            }
            if (res?.capabilities != null) {
                val caps = res.capabilities
                val displayName = when {
                    caps.makeAndModel.isNotBlank() -> caps.makeAndModel
                    caps.printerName.isNotBlank() -> caps.printerName
                    else -> "IPP Принтер ($cleanHost)"
                }
                return ProbeResult(
                    printer = DiscoveredPrinter(
                        name = displayName,
                        host = cleanHost,
                        port = port,
                        ippPath = path,
                        source = sourceLabel,
                        capabilities = caps
                    ),
                    diagnostic = "OK ($path, HTTP ${res.httpCode}, IPP 0x${res.ippStatus.toString(16)})"
                )
            } else if (res != null) {
                errors.add("$path: HTTP ${res.httpCode}, IPP 0x${res.ippStatus.toString(16)}, ${res.note}")
            }
        }

        val netHint = if (wifiNet == null) "Wi-Fi не активен. " else "Wi-Fi найден. "
        return ProbeResult(
            printer = null,
            diagnostic = netHint + errors.take(2).joinToString("; ")
        )
    }

    fun probeHost(
        context: Context,
        host: String,
        port: Int = 631,
        sourceLabel: String = "Wi-Fi Direct"
    ): DiscoveredPrinter? = probeHostDetailed(context, host, port, sourceLabel).printer

    private data class AttrsResult(
        val capabilities: IppCapabilities?,
        val httpCode: Int,
        val ippStatus: Int,
        val note: String = ""
    )

    fun getPrinterAttributes(
        context: Context,
        host: String,
        port: Int = 631,
        path: String = "/ipp/print",
        timeoutMs: Int = 4500
    ): IppCapabilities? =
        getPrinterAttributesDetailed(findWifiNetwork(context), host, port, path, timeoutMs).capabilities

    private fun getPrinterAttributesDetailed(
        wifiNet: Network?,
        host: String,
        port: Int,
        path: String,
        timeoutMs: Int
    ): AttrsResult {
        val normalizedPath = if (path.startsWith("/")) path else "/$path"
        val printerUri = "ipp://$host:$port$normalizedPath"
        val requestBytes = buildGetAttributesRequest(printerUri, versionMajor = 2, versionMinor = 0)

        var httpResp = postIppWithTlsFallback(wifiNet, host, port, normalizedPath, requestBytes, timeoutMs, timeoutMs)
        var parsed = parseIppResponse(httpResp.body)

        // Retry with IPP/1.1 if printer rejected IPP/2.0 version (0x0503) or empty response
        if (parsed == null || parsed.statusCode == 0x0503) {
            val fallbackReq = buildGetAttributesRequest(printerUri, versionMajor = 1, versionMinor = 1)
            httpResp = postIppWithTlsFallback(wifiNet, host, port, normalizedPath, fallbackReq, timeoutMs, timeoutMs)
            parsed = parseIppResponse(httpResp.body)
        }

        if (parsed == null) {
            return AttrsResult(null, httpResp.code, -1, "тело ${httpResp.body.size} байт")
        }
        if (parsed.statusCode !in 0x0000..0x00FF) {
            return AttrsResult(null, httpResp.code, parsed.statusCode, "отказ IPP")
        }
        return AttrsResult(mapToCapabilities(parsed), httpResp.code, parsed.statusCode)
    }

    fun printA4Pdf(
        context: Context,
        printer: DiscoveredPrinter,
        pdfBytes: ByteArray,
        cacheDir: File,
        jobName: String,
        mediaTypeIppKeyword: String,
        mediaTypeDisplayName: String,
        quality: EpsonPrintQuality,
        colorMode: EpsonColorMode,
        isLandscape: Boolean,
        pwgRasterProvider: ((dpi: Int, mediaType: String) -> ByteArray?)? = null
    ): IppPrintResult {
        val wifiNet = findWifiNetwork(context)
        val caps = printer.capabilities ?: try {
            getPrinterAttributesDetailed(wifiNet, printer.host, printer.port, printer.ippPath, 4500).capabilities
        } catch (_: Exception) {
            null
        }

        val normalizedPath = if (printer.ippPath.startsWith("/")) printer.ippPath else "/${printer.ippPath}"
        val printerUri = "ipp://${printer.host}:${printer.port}$normalizedPath"

        // Pick best supported document format: PDF -> PWG-Raster (exact native DPI) -> JPEG
        val selectedFormat = when {
            caps == null -> if (pwgRasterProvider != null) "image/pwg-raster" else "application/pdf"
            caps.supportsPdf -> "application/pdf"
            caps.supportsPwgRaster && pwgRasterProvider != null -> "image/pwg-raster"
            caps.supportsJpeg -> "image/jpeg"
            caps.documentFormats.isEmpty() -> if (pwgRasterProvider != null) "image/pwg-raster" else "application/pdf"
            else -> {
                return IppPrintResult.Failure(
                    reason = "Принтер (${printer.name}) поддерживает по IPP только: ${caps.documentFormats.joinToString()}. Нажмите «В Epson App» или «Сист. печать».",
                    suggestFallbackApp = true
                )
            }
        }

        val targetDpi = (caps?.maxResolutionDpi ?: 300).coerceIn(180, 360)
        val (payload, mimeType, formatLabel) = when (selectedFormat) {
            "application/pdf" -> Triple(pdfBytes, "application/pdf", "PDF (1:1)")
            "image/pwg-raster" -> {
                val rasBytes = pwgRasterProvider?.invoke(targetDpi, mediaTypeIppKeyword)
                    ?: return IppPrintResult.Failure("Не удалось сгенерировать PWG-Raster для принтера.")
                Triple(rasBytes, "image/pwg-raster", "PWG-Raster $targetDpi DPI (1:1)")
            }
            else -> {
                val jpegBytes = renderPdfToA4Jpeg(pdfBytes, cacheDir, targetDpi, isLandscape)
                    ?: return IppPrintResult.Failure("Не удалось отрендерить PDF в JPEG для отправки на принтер.")
                Triple(jpegBytes, "image/jpeg", "JPEG $targetDpi DPI (A4)")
            }
        }

        val requestBytes = buildPrintJobRequest(
            printerUri = printerUri,
            jobName = jobName,
            mimeType = mimeType,
            mediaTypeIppKeyword = mediaTypeIppKeyword,
            quality = quality,
            colorMode = colorMode,
            isLandscape = isLandscape,
            documentBytes = payload,
            versionMajor = 2,
            versionMinor = 0
        )

        return try {
            var httpResp = postIppWithTlsFallback(
                wifiNet = wifiNet,
                host = printer.host,
                port = printer.port,
                path = normalizedPath,
                body = requestBytes,
                connectTimeoutMs = 5000,
                readTimeoutMs = 45000
            )
            var parsed = parseIppResponse(httpResp.body)

            if (parsed == null || parsed.statusCode == 0x0503) {
                val v11Req = buildPrintJobRequest(
                    printerUri = printerUri,
                    jobName = jobName,
                    mimeType = mimeType,
                    mediaTypeIppKeyword = mediaTypeIppKeyword,
                    quality = quality,
                    colorMode = colorMode,
                    isLandscape = isLandscape,
                    documentBytes = payload,
                    versionMajor = 1,
                    versionMinor = 1
                )
                httpResp = postIppWithTlsFallback(
                    wifiNet = wifiNet,
                    host = printer.host,
                    port = printer.port,
                    path = normalizedPath,
                    body = v11Req,
                    connectTimeoutMs = 5000,
                    readTimeoutMs = 45000
                )
                parsed = parseIppResponse(httpResp.body)
            }

            if (parsed == null) {
                return IppPrintResult.Failure(
                    "Пустой ответ от ${printer.host}:${printer.port}$normalizedPath (HTTP ${httpResp.code}, ${httpResp.body.size} байт, формат=$mimeType, Wi-Fi=${wifiNet != null}). Попробуйте «В Epson App» или «Сист. печать»."
                )
            }

            if (parsed.statusCode in 0x0000..0x00FF) {
                val jobId = parsed.intAttributes["job-id"]?.firstOrNull()
                val jobText = if (jobId != null) " (задание #$jobId)" else ""
                IppPrintResult.Success(
                    message = "Отправлено на ${printer.name}$jobText • $formatLabel • бумага: $mediaTypeDisplayName",
                    jobId = jobId,
                    formatUsed = formatLabel
                )
            } else {
                val statusMsg = parsed.stringAttributes["status-message"]?.firstOrNull()
                val extra = if (!statusMsg.isNullOrBlank()) " ($statusMsg)" else ""
                IppPrintResult.Failure(
                    reason = "Принтер отклонил IPP-задание ($mimeType): 0x${parsed.statusCode.toString(16).uppercase()}$extra. Используйте «В Epson App» или «Сист. печать».",
                    suggestFallbackApp = true
                )
            }
        } catch (e: Exception) {
            IppPrintResult.Failure(
                reason = "Ошибка связи с ${printer.host} (Wi-Fi=${wifiNet != null}): ${e.javaClass.simpleName}: ${e.localizedMessage ?: e.message}",
                suggestFallbackApp = true
            )
        }
    }

    private data class HttpResp(val code: Int, val body: ByteArray)

    private fun postIppWithTlsFallback(
        wifiNet: Network?,
        host: String,
        port: Int,
        path: String,
        body: ByteArray,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): HttpResp {
        val httpUrl = "http://$host:$port$path"
        val resp = postIpp(wifiNet, httpUrl, body, connectTimeoutMs, readTimeoutMs, useTls = false)
        // HTTP 426 Upgrade Required -> retry over HTTPS/IPPS on the same local printer
        if (resp.code == 426) {
            val httpsUrl = "https://$host:$port$path"
            return postIpp(wifiNet, httpsUrl, body, connectTimeoutMs, readTimeoutMs, useTls = true)
        }
        return resp
    }

    private fun postIpp(
        wifiNet: Network?,
        urlStr: String,
        body: ByteArray,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        useTls: Boolean
    ): HttpResp {
        val url = URL(urlStr)
        val conn = (if (wifiNet != null) wifiNet.openConnection(url) else url.openConnection()) as HttpURLConnection
        if (useTls && conn is HttpsURLConnection) {
            applyLocalPrinterTls(conn)
        }
        conn.apply {
            requestMethod = "POST"
            doOutput = true
            doInput = true
            useCaches = false
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Content-Type", "application/ipp")
            setRequestProperty("Connection", "close")
            setFixedLengthStreamingMode(body.size)
        }
        return try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            HttpResp(code, bytes)
        } finally {
            conn.disconnect()
        }
    }

    private fun applyLocalPrinterTls(conn: HttpsURLConnection) {
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, trustAll, SecureRandom())
        conn.sslSocketFactory = ctx.socketFactory
        conn.setHostnameVerifier { _, _ -> true }
    }

    private fun renderPdfToA4Jpeg(
        pdfBytes: ByteArray,
        cacheDir: File,
        dpi: Int,
        isLandscape: Boolean
    ): ByteArray? {
        val tempFile = File.createTempFile("rustprint_ipp_", ".pdf", cacheDir)
        return try {
            tempFile.writeBytes(pdfBytes)
            val pfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd.use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    if (renderer.pageCount == 0) return null
                    renderer.openPage(0).use { page ->
                        val widthMm = if (isLandscape) 297.0 else 210.0
                        val heightMm = if (isLandscape) 210.0 else 297.0
                        val widthPx = ((widthMm / 25.4) * dpi).roundToInt().coerceAtLeast(100)
                        val heightPx = ((heightMm / 25.4) * dpi).roundToInt().coerceAtLeast(100)

                        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
                        try {
                            val canvas = Canvas(bitmap)
                            canvas.drawColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                            val out = ByteArrayOutputStream()
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                            out.toByteArray()
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }
        } catch (_: Exception) {
            null
        } finally {
            tempFile.delete()
        }
    }

    private fun buildGetAttributesRequest(
        printerUri: String,
        versionMajor: Int,
        versionMinor: Int
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)

        dos.writeByte(versionMajor)
        dos.writeByte(versionMinor)
        dos.writeShort(OP_GET_PRINTER_ATTRS)
        dos.writeInt(requestIdGen.getAndIncrement())

        dos.writeByte(TAG_OPERATION_ATTRS)
        writeAttr(dos, TAG_CHARSET, "attributes-charset", "utf-8")
        writeAttr(dos, TAG_NATURAL_LANG, "attributes-natural-language", "en")
        writeAttr(dos, TAG_URI, "printer-uri", printerUri)

        val requested = listOf(
            "printer-make-and-model",
            "printer-name",
            "printer-state",
            "document-format-supported",
            "media-type-supported",
            "media-supported",
            "print-color-mode-supported",
            "printer-resolution-supported"
        )
        requested.forEachIndexed { idx, attrName ->
            val name = if (idx == 0) "requested-attributes" else ""
            writeAttr(dos, TAG_KEYWORD, name, attrName)
        }

        dos.writeByte(TAG_END_ATTRS)
        dos.flush()
        return baos.toByteArray()
    }

    private fun buildPrintJobRequest(
        printerUri: String,
        jobName: String,
        mimeType: String,
        mediaTypeIppKeyword: String,
        quality: EpsonPrintQuality,
        colorMode: EpsonColorMode,
        isLandscape: Boolean,
        documentBytes: ByteArray,
        versionMajor: Int,
        versionMinor: Int
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)

        dos.writeByte(versionMajor)
        dos.writeByte(versionMinor)
        dos.writeShort(OP_PRINT_JOB)
        dos.writeInt(requestIdGen.getAndIncrement())

        dos.writeByte(TAG_OPERATION_ATTRS)
        writeAttr(dos, TAG_CHARSET, "attributes-charset", "utf-8")
        writeAttr(dos, TAG_NATURAL_LANG, "attributes-natural-language", "en")
        writeAttr(dos, TAG_URI, "printer-uri", printerUri)
        writeAttr(dos, TAG_NAME, "requesting-user-name", "RustPrint")
        writeAttr(dos, TAG_NAME, "job-name", jobName.take(64))
        writeAttr(dos, TAG_MIME_MEDIA_TYPE, "document-format", mimeType)

        dos.writeByte(TAG_JOB_ATTRS)
        writeAttr(dos, TAG_KEYWORD, "media", "iso_a4_210x297mm")
        writeAttr(dos, TAG_KEYWORD, "media-type", mediaTypeIppKeyword.ifBlank { "stationery" })
        writeIntAttr(dos, TAG_ENUM, "print-quality", quality.ippValue)
        writeAttr(dos, TAG_KEYWORD, "print-color-mode", colorMode.ippKeyword)
        writeAttr(dos, TAG_KEYWORD, "print-scaling", "none")
        writeIntAttr(dos, TAG_ENUM, "orientation-requested", if (isLandscape) 4 else 3)
        writeIntAttr(dos, TAG_INTEGER, "copies", 1)

        dos.writeByte(TAG_END_ATTRS)
        dos.write(documentBytes)
        dos.flush()
        return baos.toByteArray()
    }

    private fun writeAttr(dos: DataOutputStream, tag: Int, name: String, value: String) {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val valBytes = value.toByteArray(Charsets.UTF_8)
        dos.writeByte(tag)
        dos.writeShort(nameBytes.size)
        if (nameBytes.isNotEmpty()) dos.write(nameBytes)
        dos.writeShort(valBytes.size)
        if (valBytes.isNotEmpty()) dos.write(valBytes)
    }

    private fun writeIntAttr(dos: DataOutputStream, tag: Int, name: String, value: Int) {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        dos.writeByte(tag)
        dos.writeShort(nameBytes.size)
        if (nameBytes.isNotEmpty()) dos.write(nameBytes)
        dos.writeShort(4)
        dos.writeInt(value)
    }

    private class ParsedIppResponse(
        val statusCode: Int,
        val stringAttributes: Map<String, List<String>>,
        val intAttributes: Map<String, List<Int>>,
        val resolutionsDpi: List<Int>
    )

    private fun parseIppResponse(bytes: ByteArray): ParsedIppResponse? {
        if (bytes.size < 8) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        buf.get()
        buf.get()
        val statusCode = buf.short.toInt() and 0xFFFF
        buf.int

        val strAttrs = mutableMapOf<String, MutableList<String>>()
        val intAttrs = mutableMapOf<String, MutableList<Int>>()
        val resolutions = mutableListOf<Int>()
        var lastAttrName = ""

        while (buf.hasRemaining()) {
            val tag = buf.get().toInt() and 0xFF
            if (tag == TAG_END_ATTRS) break
            if (tag <= 0x0F) continue

            if (buf.remaining() < 2) break
            val nameLen = buf.short.toInt() and 0xFFFF
            if (buf.remaining() < nameLen) break
            val name = if (nameLen > 0) {
                val nb = ByteArray(nameLen)
                buf.get(nb)
                String(nb, Charsets.UTF_8).also { lastAttrName = it }
            } else {
                lastAttrName
            }

            if (buf.remaining() < 2) break
            val valLen = buf.short.toInt() and 0xFFFF
            if (buf.remaining() < valLen) break
            val vb = ByteArray(valLen)
            if (valLen > 0) buf.get(vb)

            when (tag) {
                TAG_TEXT, TAG_NAME, TAG_KEYWORD, TAG_URI, TAG_CHARSET, TAG_NATURAL_LANG, TAG_MIME_MEDIA_TYPE -> {
                    strAttrs.getOrPut(name) { mutableListOf() }.add(String(vb, Charsets.UTF_8))
                }
                TAG_TEXT_WITH_LANG, TAG_NAME_WITH_LANG -> {
                    if (vb.size >= 4) {
                        val b = ByteBuffer.wrap(vb).order(ByteOrder.BIG_ENDIAN)
                        val langLen = b.short.toInt() and 0xFFFF
                        if (b.remaining() >= langLen + 2) {
                            b.position(b.position() + langLen)
                            val textLen = b.short.toInt() and 0xFFFF
                            if (b.remaining() >= textLen) {
                                val tb = ByteArray(textLen)
                                b.get(tb)
                                strAttrs.getOrPut(name) { mutableListOf() }.add(String(tb, Charsets.UTF_8))
                            }
                        }
                    }
                }
                TAG_INTEGER, TAG_ENUM -> {
                    if (vb.size == 4) {
                        val v = ByteBuffer.wrap(vb).order(ByteOrder.BIG_ENDIAN).int
                        intAttrs.getOrPut(name) { mutableListOf() }.add(v)
                    }
                }
                TAG_RESOLUTION -> {
                    if (vb.size == 9) {
                        val b = ByteBuffer.wrap(vb).order(ByteOrder.BIG_ENDIAN)
                        val crossDpi = b.int
                        b.int
                        val units = b.get().toInt() and 0xFF
                        val dpiVal = when (units) {
                            3 -> crossDpi
                            4 -> (crossDpi * 2.54).roundToInt()
                            else -> crossDpi
                        }
                        if (dpiVal > 0 && name == "printer-resolution-supported") {
                            resolutions.add(dpiVal)
                        }
                    }
                }
            }
        }

        return ParsedIppResponse(
            statusCode = statusCode,
            stringAttributes = strAttrs,
            intAttributes = intAttrs,
            resolutionsDpi = resolutions.distinct().sorted()
        )
    }

    private fun mapToCapabilities(parsed: ParsedIppResponse): IppCapabilities {
        return IppCapabilities(
            makeAndModel = parsed.stringAttributes["printer-make-and-model"]?.firstOrNull().orEmpty(),
            printerName = parsed.stringAttributes["printer-name"]?.firstOrNull().orEmpty(),
            printerState = parsed.intAttributes["printer-state"]?.firstOrNull() ?: 0,
            documentFormats = parsed.stringAttributes["document-format-supported"].orEmpty().distinct(),
            mediaTypes = parsed.stringAttributes["media-type-supported"].orEmpty().distinct(),
            mediaSizes = parsed.stringAttributes["media-supported"].orEmpty().distinct(),
            colorModes = parsed.stringAttributes["print-color-mode-supported"].orEmpty().distinct(),
            resolutionsDpi = parsed.resolutionsDpi
        )
    }
}

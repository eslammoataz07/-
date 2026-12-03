package com.example.util.invoice

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.widget.Toast
import com.example.data.model.StoreSettingsEntity
import com.example.util.ShareHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException

enum class PrintRoute {
    DIRECT_THERMAL,
    SYSTEM_PRINT,
    EXTERNAL_APP,
    NONE
}

interface PrintableDocument {
    val jobName: String
    fun renderPdf(context: Context, paper: PaperSpec): File?
    fun renderBitmap(context: Context, paper: PaperSpec, customDotsWidth: Int = 0): Bitmap
}

data class PrintJobResult(
    val success: Boolean,
    val message: String,
    val error: Throwable? = null,
    val retryAction: (suspend () -> PrintJobResult)? = null
)

data class FailedPrintState(
    val message: String,
    val document: InvoiceDocument,
    val settings: StoreSettingsEntity,
    val retry: () -> Unit
)

class PrintCoordinator(
    private val context: Context,
    private val transportFactory: ((PrinterPreferencesData) -> PrinterTransport)? = null
) {

    companion object {
        val printMutex = Mutex()
        private val coordinatorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        private val _failedPrintState = MutableStateFlow<FailedPrintState?>(null)
        val failedPrintState: StateFlow<FailedPrintState?> = _failedPrintState.asStateFlow()

        private val _isPrinting = MutableStateFlow(false)
        val isPrinting: StateFlow<Boolean> = _isPrinting.asStateFlow()

        @Volatile
        var lastAppliedDrainDelayMs: Long = 0L

        fun dismissFailedPrintState() {
            _failedPrintState.value = null
        }

        /**
         * Pure routing function determining how a print request should be handled:
         * - Thermal paper (`THERMAL_80` / `THERMAL_58`) + configured direct printer (`BLUETOOTH` / `BLE` / `WIFI` / `USB`) -> `DIRECT_THERMAL`
         * - Document paper (`A4` / `A5` / `A6`) -> `SYSTEM_PRINT` or `EXTERNAL_APP` according to setting
         * - Thermal paper without a configured direct printer -> `SYSTEM_PRINT` or `EXTERNAL_APP` according to setting
         * - When [forAutoPrint] is true: returns `DIRECT_THERMAL` ONLY when `autoPrintAfterSale` is enabled
         *   and the route is `DIRECT_THERMAL`; otherwise returns `NONE`. Never substitutes `THERMAL_80` for A-series.
         */
        @JvmOverloads
        fun resolvePrintRoute(
            spec: PaperSpec,
            prefs: PrinterPreferencesData,
            forAutoPrint: Boolean = false
        ): PrintRoute {
            if (forAutoPrint) {
                if (!prefs.autoPrintAfterSale) return PrintRoute.NONE
                return if (spec.isThermal && prefs.hasConfiguredDirectThermalPrinter()) {
                    PrintRoute.DIRECT_THERMAL
                } else {
                    PrintRoute.NONE
                }
            }

            return if (spec.isThermal) {
                when {
                    prefs.hasConfiguredDirectThermalPrinter() -> PrintRoute.DIRECT_THERMAL
                    prefs.connectionType == PrinterConnectionType.EXTERNAL_APP ||
                        prefs.documentConnectionType == PrinterConnectionType.EXTERNAL_APP -> PrintRoute.EXTERNAL_APP
                    else -> PrintRoute.SYSTEM_PRINT
                }
            } else {
                // Document paper sizes (A4 / A5 / A6): never substitute THERMAL_80
                if (prefs.documentConnectionType == PrinterConnectionType.EXTERNAL_APP ||
                    prefs.connectionType == PrinterConnectionType.EXTERNAL_APP
                ) {
                    PrintRoute.EXTERNAL_APP
                } else {
                    PrintRoute.SYSTEM_PRINT
                }
            }
        }

        fun mapExceptionToArabicMessage(error: Throwable): String {
            return when (error) {
                is NoPrinterSelectedException ->
                    error.message?.takeIf { it.isNotBlank() }
                        ?: "لا توجد طابعة مختارة. يرجى اختيار الطابعة من إعدادات الطباعة."
                is BluetoothDisabledException ->
                    error.message?.takeIf { it.isNotBlank() }
                        ?: "البلوتوث مغلق. يرجى تشغيل البلوتوث والمحاولة مرة أخرى."
                is PrinterPermissionDeniedException, is SecurityException ->
                    error.message?.takeIf { it.isNotBlank() && it.contains("صلاحية") }
                        ?: "تم رفض صلاحية الاتصال بالطابعة. يرجى منح الصلاحية المطلوبة."
                is PrinterConnectionTimeoutException, is SocketTimeoutException, is ConnectException ->
                    error.message?.takeIf { it.isNotBlank() && (it.contains("مهلة") || it.contains("رفض") || it.contains("الاتصال")) }
                        ?: "تعذر الاتصال بالطابعة أو انتهاء مهلة الاتصال أو رفض الاتصال. تأكد من تشغيل الطابعة وعنوانها."
                is PrinterDisconnectedException ->
                    error.message?.takeIf { it.isNotBlank() && it.contains("غير متصلة") }
                        ?: "الطابعة غير متصلة أو غير موجودة. تحقق من توصيل الطابعة وتشغيلها."
                is PrinterWriteException ->
                    error.message?.takeIf { it.isNotBlank() }
                        ?: "خطأ إرسال إلى الطابعة أو نفاد الورق. تحقق من وجود الورق وإغلاق غطاء الطابعة."
                is IOException ->
                    "خطأ إرسال إلى الطابعة أو نفاد الورق: ${error.message ?: "تحقق من اتصال الطابعة والورق"}"
                else ->
                    "تعذر إتمام الطباعة: ${error.message ?: "خطأ غير متوقع"}"
            }
        }
    }

    fun createTransport(prefs: PrinterPreferencesData): PrinterTransport {
        transportFactory?.let { return it(prefs) }
        return when (prefs.connectionType) {
            PrinterConnectionType.BLUETOOTH -> {
                if (prefs.bluetoothAddress.isBlank()) {
                    throw NoPrinterSelectedException("لا توجد طابعة مختارة عبر البلوتوث. يرجى اختيار طابعة مقترنة من إعدادات الطباعة.")
                }
                BluetoothTransport(context, prefs.bluetoothAddress)
            }
            PrinterConnectionType.BLE -> {
                if (prefs.bleAddress.isBlank()) {
                    throw NoPrinterSelectedException("لا توجد طابعة مختارة عبر BLE. يرجى البحث عن طابعة BLE واختيارها من إعدادات الطباعة.")
                }
                BleTransport(context, prefs.bleAddress)
            }
            PrinterConnectionType.WIFI -> {
                if (prefs.wifiHost.isBlank()) {
                    throw NoPrinterSelectedException("لا توجد طابعة مختارة عبر الشبكة. يرجى إدخال عنوان IP للطابعة.")
                }
                NetworkTransport(prefs.wifiHost, prefs.wifiPort)
            }
            PrinterConnectionType.USB -> {
                if (prefs.usbVendorId <= 0 && prefs.usbProductId <= 0 && prefs.usbDeviceName.isBlank()) {
                    throw NoPrinterSelectedException("لا توجد طابعة مختارة عبر USB. يرجى اختيار طابعة USB من إعدادات الطباعة.")
                }
                UsbTransport(context, prefs.usbVendorId, prefs.usbProductId, prefs.usbDeviceName)
            }
            PrinterConnectionType.SYSTEM, PrinterConnectionType.EXTERNAL_APP -> {
                throw NoPrinterSelectedException("لا توجد طابعة حرارية مباشرة مختارة. اختر بلوتوث أو BLE أو Wi-Fi أو USB من إعدادات الطابعة.")
            }
        }
    }

    /**
     * Suspending direct thermal print execution serialized by a single Mutex.
     * Connects, writes 1..copies sequentially (with slice delay), waits `closeDrainDelayMs`
     * after the final write, and then closes the transport.
     */
    suspend fun executeThermalPrint(
        document: InvoiceDocument,
        settings: StoreSettingsEntity,
        prefs: PrinterPreferencesData = PrinterPrefs.load(context),
        overrideTransport: PrinterTransport? = null
    ): PrintJobResult {
        return printMutex.withLock {
            _isPrinting.value = true
            val startTime = System.currentTimeMillis()
            var totalBytesSent = 0
            var transport: PrinterTransport? = null
            try {
                transport = overrideTransport ?: createTransport(prefs)
                val spec = PaperSpec.fromCode(settings.invoicePaperSize)

                val job = withContext(Dispatchers.Default) {
                    val bitmap = InvoiceRenderer.renderThermalBitmap(
                        context = context,
                        document = document,
                        settings = settings,
                        spec = spec,
                        customDotsWidth = prefs.customDotsWidth
                    )
                    InvoiceRenderer.encodeBitmapToEscPosJob(
                        bitmap = bitmap,
                        maxSliceRows = prefs.sliceHeight,
                        feedLines = EscPosEncoder.DEFAULT_FEED_LINES,
                        cutPaper = prefs.cutPaper,
                        openCashDrawer = prefs.openCashDrawer,
                        rasterMode = prefs.rasterCommandMode
                    )
                }

                val totalCopies = prefs.copies.coerceIn(1, 5)
                val sliceDelay = prefs.sliceDelayMs.coerceIn(0L, 200L)
                val drainDelay = prefs.closeDrainDelayMs.coerceIn(0L, 5000L)

                withContext(Dispatchers.IO) {
                    transport.connect()
                    for (copyIndex in 1..totalCopies) {
                        if (job.headerBytes.isNotEmpty()) {
                            transport.write(job.headerBytes)
                            totalBytesSent += job.headerBytes.size
                        }
                        for ((sliceIdx, sliceBytes) in job.rasterSlices.withIndex()) {
                            transport.write(sliceBytes)
                            totalBytesSent += sliceBytes.size
                            if (sliceDelay > 0L && sliceIdx < job.rasterSlices.lastIndex) {
                                delay(sliceDelay)
                            }
                        }
                        if (job.footerBytes.isNotEmpty()) {
                            transport.write(job.footerBytes)
                            totalBytesSent += job.footerBytes.size
                        }
                        if (copyIndex < totalCopies && sliceDelay > 0L) {
                            delay(sliceDelay * 2)
                        }
                    }
                    // Wait closeDrainDelayMs after the last write and BEFORE close()
                    // so the final lines and cut command are not truncated.
                    lastAppliedDrainDelayMs = drainDelay
                    if (drainDelay > 0L) {
                        delay(drainDelay)
                    }
                }

                val duration = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                PrintDiagnosticLogger.record(
                    context = context,
                    route = PrintRoute.DIRECT_THERMAL,
                    connectionType = prefs.connectionType,
                    bytesSent = totalBytesSent,
                    durationMs = duration,
                    error = null
                )

                _failedPrintState.value = null
                val msg = if (totalCopies > 1) {
                    "تمت طباعة الفاتورة بنجاح ($totalCopies نسخ)"
                } else {
                    "تمت طباعة الفاتورة بنجاح"
                }
                PrintJobResult(success = true, message = msg)
            } catch (t: Throwable) {
                val duration = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                PrintDiagnosticLogger.record(
                    context = context,
                    route = PrintRoute.DIRECT_THERMAL,
                    connectionType = prefs.connectionType,
                    bytesSent = totalBytesSent,
                    durationMs = duration,
                    error = t
                )
                val arabicError = mapExceptionToArabicMessage(t)
                val retryLambda: suspend () -> PrintJobResult = {
                    executeThermalPrint(document, settings, prefs, overrideTransport)
                }
                _failedPrintState.value = FailedPrintState(
                    message = arabicError,
                    document = document,
                    settings = settings,
                    retry = {
                        coordinatorScope.launch {
                            executeThermalPrint(document, settings, prefs, overrideTransport)
                        }
                    }
                )
                PrintJobResult(
                    success = false,
                    message = arabicError,
                    error = t,
                    retryAction = retryLambda
                )
            } finally {
                try {
                    transport?.close()
                } catch (_: Throwable) {
                }
                _isPrinting.value = false
            }
        }
    }

    /**
     * Prints a calibration frame at the active dot width with ruler numbers on the edges.
     */
    suspend fun printCalibrationPage(
        settings: StoreSettingsEntity,
        prefs: PrinterPreferencesData = PrinterPrefs.load(context),
        overrideTransport: PrinterTransport? = null
    ): PrintJobResult {
        val activeDots = prefs.resolvedDotsWidth(settings.invoicePaperSize)
        val calBitmap = withContext(Dispatchers.Default) {
            InvoiceRenderer.renderCalibrationBitmap(context, activeDots)
        }

        if (overrideTransport == null && !prefs.hasConfiguredDirectThermalPrinter()) {
            // If external app is selected, send the calibration PNG to the external print app
            if (prefs.connectionType == PrinterConnectionType.EXTERNAL_APP ||
                prefs.documentConnectionType == PrinterConnectionType.EXTERNAL_APP
            ) {
                val outDir = File(context.cacheDir, "invoices").apply { mkdirs() }
                val calFile = File(outDir, "Calibration_${activeDots}dots.png")
                FileOutputStream(calFile).use { fos ->
                    calBitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
                val ok = ShareHelper.sendToPrintApp(context, calFile, "image/png", null)
                val msg = if (ok) {
                    "تم إرسال صفحة المعايرة ($activeDots نقطة) إلى تطبيق الطباعة الخارجي"
                } else {
                    "تعذر فتح تطبيق الطباعة الخارجي"
                }
                return PrintJobResult(success = ok, message = msg)
            }
        }

        return printMutex.withLock {
            _isPrinting.value = true
            val startTime = System.currentTimeMillis()
            var totalBytesSent = 0
            var transport: PrinterTransport? = null
            try {
                transport = overrideTransport ?: createTransport(prefs)
                val job = withContext(Dispatchers.Default) {
                    InvoiceRenderer.encodeBitmapToEscPosJob(
                        bitmap = calBitmap,
                        maxSliceRows = prefs.sliceHeight,
                        feedLines = EscPosEncoder.DEFAULT_FEED_LINES,
                        cutPaper = prefs.cutPaper,
                        openCashDrawer = false,
                        rasterMode = prefs.rasterCommandMode
                    )
                }
                val sliceDelay = prefs.sliceDelayMs.coerceIn(0L, 200L)
                val drainDelay = prefs.closeDrainDelayMs.coerceIn(0L, 5000L)

                withContext(Dispatchers.IO) {
                    transport.connect()
                    if (job.headerBytes.isNotEmpty()) {
                        transport.write(job.headerBytes)
                        totalBytesSent += job.headerBytes.size
                    }
                    for ((sliceIdx, sliceBytes) in job.rasterSlices.withIndex()) {
                        transport.write(sliceBytes)
                        totalBytesSent += sliceBytes.size
                        if (sliceDelay > 0L && sliceIdx < job.rasterSlices.lastIndex) {
                            delay(sliceDelay)
                        }
                    }
                    if (job.footerBytes.isNotEmpty()) {
                        transport.write(job.footerBytes)
                        totalBytesSent += job.footerBytes.size
                    }
                    lastAppliedDrainDelayMs = drainDelay
                    if (drainDelay > 0L) {
                        delay(drainDelay)
                    }
                }

                val duration = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                PrintDiagnosticLogger.record(
                    context = context,
                    route = PrintRoute.DIRECT_THERMAL,
                    connectionType = prefs.connectionType,
                    bytesSent = totalBytesSent,
                    durationMs = duration,
                    error = null
                )
                PrintJobResult(
                    success = true,
                    message = "تمت طباعة صفحة المعايرة ($activeDots نقطة) بنجاح"
                )
            } catch (t: Throwable) {
                val duration = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                PrintDiagnosticLogger.record(
                    context = context,
                    route = PrintRoute.DIRECT_THERMAL,
                    connectionType = prefs.connectionType,
                    bytesSent = totalBytesSent,
                    durationMs = duration,
                    error = t
                )
                val arabicError = mapExceptionToArabicMessage(t)
                PrintJobResult(success = false, message = arabicError, error = t)
            } finally {
                try {
                    transport?.close()
                } catch (_: Throwable) {
                }
                _isPrinting.value = false
            }
        }
    }

    /**
     * Prints a sample test receipt directly to the configured thermal printer.
     */
    suspend fun printTestPage(
        settings: StoreSettingsEntity,
        prefs: PrinterPreferencesData = PrinterPrefs.load(context),
        overrideTransport: PrinterTransport? = null
    ): PrintJobResult {
        val sampleDoc = InvoiceDocument.sampleForPreview(settings).copy(
            notes = "صفحة اختبار اتصال الطابعة (${prefs.connectionType.arabicLabel})",
            isReprint = false
        )
        return executeThermalPrint(
            document = sampleDoc,
            settings = settings,
            prefs = prefs,
            overrideTransport = overrideTransport
        )
    }

    /**
     * Main entry point used across screens (POS, Purchases, Reports).
     * Uses resolvePrintRoute(spec, prefs) to route to DIRECT_THERMAL, EXTERNAL_APP, or SYSTEM_PRINT.
     */
    fun print(
        document: InvoiceDocument,
        settings: StoreSettingsEntity,
        onMessage: ((String) -> Unit)? = null
    ) {
        val spec = PaperSpec.fromCode(settings.invoicePaperSize)
        val prefs = PrinterPrefs.load(context)
        val route = resolvePrintRoute(spec, prefs, forAutoPrint = false)

        when (route) {
            PrintRoute.DIRECT_THERMAL -> {
                coordinatorScope.launch {
                    val result = executeThermalPrint(document, settings, prefs)
                    onMessage?.invoke(result.message)
                    showToastSafe(result.message)
                }
            }
            PrintRoute.EXTERNAL_APP -> {
                printViaExternalApp(document, settings, spec, packageName = null, onMessage = onMessage)
            }
            PrintRoute.SYSTEM_PRINT -> {
                printViaSystemPrintManager(document, settings, spec, onMessage)
            }
            PrintRoute.NONE -> {}
        }
    }

    /**
     * Sends the invoice (PDF for A4/A5/A6, PNG for thermal) to an external print app (or NokoPrint specifically).
     */
    fun printViaExternalApp(
        document: InvoiceDocument,
        settings: StoreSettingsEntity,
        spec: PaperSpec = PaperSpec.fromCode(settings.invoicePaperSize),
        packageName: String? = null,
        onMessage: ((String) -> Unit)? = null
    ): Boolean {
        val startTime = System.currentTimeMillis()
        val (file, mime) = if (spec.isThermal) {
            InvoiceRenderer.renderToPngFile(context, document, settings) to "image/png"
        } else {
            InvoiceRenderer.renderToPdfFile(context, document, settings) to "application/pdf"
        }

        if (file == null) {
            val err = "حدث خطأ أثناء تجهيز الفاتورة للطباعة الخارجية"
            PrintDiagnosticLogger.record(
                context = context,
                route = PrintRoute.EXTERNAL_APP,
                connectionType = PrinterConnectionType.EXTERNAL_APP,
                bytesSent = 0,
                durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L),
                errorCodeOrMessage = "RENDER_FAILED"
            )
            onMessage?.invoke(err)
            showToastSafe(err)
            return false
        }

        val sent = ShareHelper.sendToPrintApp(context, file, mime, packageName)
        val duration = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
        PrintDiagnosticLogger.record(
            context = context,
            route = PrintRoute.EXTERNAL_APP,
            connectionType = PrinterConnectionType.EXTERNAL_APP,
            bytesSent = file.length().toInt(),
            durationMs = duration,
            errorCodeOrMessage = if (sent) null else "EXTERNAL_APP_NOT_FOUND"
        )
        if (sent) {
            val msg = if (packageName == ShareHelper.NOKOPRINT_PACKAGE) {
                "تم إرسال الفاتورة إلى NokoPrint"
            } else {
                "تم فتح تطبيق الطباعة الخارجي"
            }
            onMessage?.invoke(msg)
        }
        return sent
    }

    /**
     * Triggers auto-print after a sale completes in POS ONLY when resolvePrintRoute resolves to DIRECT_THERMAL.
     * In all other cases (SYSTEM_PRINT, EXTERNAL_APP, NONE, or A4/A5/A6 paper), does nothing and shows no error.
     */
    suspend fun autoPrintAfterSaleIfEnabled(
        document: InvoiceDocument,
        settings: StoreSettingsEntity,
        prefs: PrinterPreferencesData = PrinterPrefs.load(context),
        overrideTransport: PrinterTransport? = null,
        onMessage: ((String) -> Unit)? = null
    ): PrintJobResult? {
        val spec = PaperSpec.fromCode(settings.invoicePaperSize)
        val route = resolvePrintRoute(spec, prefs, forAutoPrint = true)
        if (route != PrintRoute.DIRECT_THERMAL) {
            return null
        }
        return try {
            val res = executeThermalPrint(
                document = document.copy(isReprint = false),
                settings = settings,
                prefs = prefs,
                overrideTransport = overrideTransport
            )
            onMessage?.invoke(res.message)
            res
        } catch (t: Throwable) {
            val err = mapExceptionToArabicMessage(t)
            onMessage?.invoke(err)
            PrintJobResult(success = false, message = err, error = t)
        }
    }

    private fun printViaSystemPrintManager(
        document: InvoiceDocument,
        settings: StoreSettingsEntity,
        spec: PaperSpec,
        onMessage: ((String) -> Unit)?
    ) {
        val startTime = System.currentTimeMillis()
        val pdfFile = InvoiceRenderer.renderToPdfFile(context, document, settings)
        if (pdfFile == null) {
            val err = "حدث خطأ أثناء تجهيز الفاتورة للطباعة"
            PrintDiagnosticLogger.record(
                context = context,
                route = PrintRoute.SYSTEM_PRINT,
                connectionType = PrinterConnectionType.SYSTEM,
                bytesSent = 0,
                durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L),
                errorCodeOrMessage = "PDF_RENDER_FAILED"
            )
            onMessage?.invoke(err)
            showToastSafe(err)
            return
        }

        val mediaSize = when (spec) {
            PaperSpec.A4 -> PrintAttributes.MediaSize.ISO_A4
            PaperSpec.A5 -> PrintAttributes.MediaSize.ISO_A5
            PaperSpec.A6 -> PrintAttributes.MediaSize.ISO_A6
            PaperSpec.LABEL_100x150 -> PrintAttributes.MediaSize("LABEL_100x150", "100x150mm", 3937, 5906)
            else -> PrintAttributes.MediaSize.ISO_A4
        }

        try {
            val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager
            if (printManager != null) {
                val jobName = "Invoice_${document.formattedNumber}"
                val attributes = PrintAttributes.Builder()
                    .setMediaSize(mediaSize)
                    .setColorMode(PrintAttributes.COLOR_MODE_MONOCHROME)
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                    .build()

                val adapter = object : PrintDocumentAdapter() {
                    override fun onLayout(
                        oldAttributes: PrintAttributes?,
                        newAttributes: PrintAttributes?,
                        cancellationSignal: CancellationSignal?,
                        callback: LayoutResultCallback?,
                        extras: Bundle?
                    ) {
                        if (cancellationSignal?.isCanceled == true) {
                            callback?.onLayoutCancelled()
                            return
                        }
                        val info = PrintDocumentInfo.Builder("${jobName}.pdf")
                            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                            .setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
                            .build()
                        callback?.onLayoutFinished(info, true)
                    }

                    override fun onWrite(
                        pages: Array<out PageRange>?,
                        destination: ParcelFileDescriptor?,
                        cancellationSignal: CancellationSignal?,
                        callback: WriteResultCallback?
                    ) {
                        if (destination == null) {
                            callback?.onWriteFailed("ملف الوجهة غير صالح")
                            return
                        }
                        try {
                            FileInputStream(pdfFile).use { input ->
                                FileOutputStream(destination.fileDescriptor).use { output ->
                                    input.copyTo(output)
                                }
                            }
                            callback?.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                        } catch (e: Exception) {
                            callback?.onWriteFailed(e.message)
                        }
                    }
                }

                printManager.print(jobName, adapter, attributes)
                PrintDiagnosticLogger.record(
                    context = context,
                    route = PrintRoute.SYSTEM_PRINT,
                    connectionType = PrinterConnectionType.SYSTEM,
                    bytesSent = pdfFile.length().toInt(),
                    durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L),
                    error = null
                )
            } else {
                ShareHelper.sharePdfFile(context, pdfFile, "فاتورة #${com.example.util.InvoiceNumbering.format(document.invoiceNumber)}")
            }
        } catch (e: Exception) {
            PrintDiagnosticLogger.record(
                context = context,
                route = PrintRoute.SYSTEM_PRINT,
                connectionType = PrinterConnectionType.SYSTEM,
                bytesSent = pdfFile.length().toInt(),
                durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L),
                error = e
            )
            ShareHelper.sharePdfFile(context, pdfFile, "فاتورة #${com.example.util.InvoiceNumbering.format(document.invoiceNumber)}")
        }
    }

    /**
     * Generic entry point for any [PrintableDocument] (e.g. [WaybillPrintableDocument]).
     * Routes using [resolvePrintRoute] and invokes [onPrinted] when the print job is handed off or completed.
     */
    fun printDocument(
        doc: PrintableDocument,
        paper: PaperSpec,
        prefs: PrinterPreferencesData = PrinterPrefs.load(context),
        onPrinted: (() -> Unit)? = null,
        onMessage: ((String) -> Unit)? = null
    ) {
        val route = resolvePrintRoute(paper, prefs, forAutoPrint = false)
        when (route) {
            PrintRoute.DIRECT_THERMAL -> {
                coordinatorScope.launch {
                    val result = executeThermalPrintDocument(doc, paper, prefs)
                    if (result.success) {
                        onPrinted?.invoke()
                    }
                    onMessage?.invoke(result.message)
                    showToastSafe(result.message)
                }
            }
            PrintRoute.EXTERNAL_APP -> {
                val sent = printDocumentViaExternalApp(doc, paper, packageName = null, onMessage = onMessage)
                if (sent) {
                    onPrinted?.invoke()
                }
            }
            PrintRoute.SYSTEM_PRINT -> {
                val handedOff = printDocumentViaSystemPrintManager(doc, paper, onMessage)
                if (handedOff) {
                    onPrinted?.invoke()
                }
            }
            PrintRoute.NONE -> {}
        }
    }

    suspend fun executeThermalPrintDocument(
        doc: PrintableDocument,
        paper: PaperSpec,
        prefs: PrinterPreferencesData = PrinterPrefs.load(context),
        overrideTransport: PrinterTransport? = null
    ): PrintJobResult {
        return printMutex.withLock {
            _isPrinting.value = true
            val startTime = System.currentTimeMillis()
            var totalBytesSent = 0
            var transport: PrinterTransport? = null
            try {
                transport = overrideTransport ?: createTransport(prefs)
                val job = withContext(Dispatchers.Default) {
                    val bitmap = doc.renderBitmap(context, paper, prefs.customDotsWidth)
                    InvoiceRenderer.encodeBitmapToEscPosJob(
                        bitmap = bitmap,
                        maxSliceRows = prefs.sliceHeight,
                        feedLines = EscPosEncoder.DEFAULT_FEED_LINES,
                        cutPaper = prefs.cutPaper,
                        openCashDrawer = false,
                        rasterMode = prefs.rasterCommandMode
                    )
                }

                val totalCopies = prefs.copies.coerceIn(1, 5)
                val sliceDelay = prefs.sliceDelayMs.coerceIn(0L, 200L)
                val drainDelay = prefs.closeDrainDelayMs.coerceIn(0L, 5000L)

                withContext(Dispatchers.IO) {
                    transport.connect()
                    for (copyIndex in 1..totalCopies) {
                        if (job.headerBytes.isNotEmpty()) {
                            transport.write(job.headerBytes)
                            totalBytesSent += job.headerBytes.size
                        }
                        for ((sliceIdx, sliceBytes) in job.rasterSlices.withIndex()) {
                            transport.write(sliceBytes)
                            totalBytesSent += sliceBytes.size
                            if (sliceDelay > 0L && sliceIdx < job.rasterSlices.lastIndex) {
                                delay(sliceDelay)
                            }
                        }
                        if (job.footerBytes.isNotEmpty()) {
                            transport.write(job.footerBytes)
                            totalBytesSent += job.footerBytes.size
                        }
                        if (copyIndex < totalCopies && sliceDelay > 0L) {
                            delay(sliceDelay * 2)
                        }
                    }
                    lastAppliedDrainDelayMs = drainDelay
                    if (drainDelay > 0L) {
                        delay(drainDelay)
                    }
                }

                val duration = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                PrintDiagnosticLogger.record(
                    context = context,
                    route = PrintRoute.DIRECT_THERMAL,
                    connectionType = prefs.connectionType,
                    bytesSent = totalBytesSent,
                    durationMs = duration,
                    error = null
                )
                val msg = if (totalCopies > 1) {
                    "تمت الطباعة بنجاح ($totalCopies نسخ)"
                } else {
                    "تمت الطباعة بنجاح"
                }
                PrintJobResult(success = true, message = msg)
            } catch (t: Throwable) {
                val duration = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                PrintDiagnosticLogger.record(
                    context = context,
                    route = PrintRoute.DIRECT_THERMAL,
                    connectionType = prefs.connectionType,
                    bytesSent = totalBytesSent,
                    durationMs = duration,
                    error = t
                )
                val arabicError = mapExceptionToArabicMessage(t)
                PrintJobResult(
                    success = false,
                    message = arabicError,
                    error = t,
                    retryAction = { executeThermalPrintDocument(doc, paper, prefs, overrideTransport) }
                )
            } finally {
                try {
                    transport?.close()
                } catch (_: Throwable) {
                }
                _isPrinting.value = false
            }
        }
    }

    fun printDocumentViaExternalApp(
        doc: PrintableDocument,
        paper: PaperSpec,
        packageName: String? = null,
        onMessage: ((String) -> Unit)? = null
    ): Boolean {
        val startTime = System.currentTimeMillis()
        val (file, mime) = if (paper.isThermal) {
            val bmp = doc.renderBitmap(context, paper)
            val outDir = File(context.cacheDir, "invoices").apply { mkdirs() }
            val pngFile = File(outDir, "${doc.jobName.lowercase()}.png")
            val ok = try {
                FileOutputStream(pngFile).use { fos ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
                true
            } catch (_: Exception) {
                false
            }
            (if (ok) pngFile else null) to "image/png"
        } else {
            doc.renderPdf(context, paper) to "application/pdf"
        }

        if (file == null) {
            val err = "حدث خطأ أثناء تجهيز المستند للطباعة الخارجية"
            PrintDiagnosticLogger.record(
                context = context,
                route = PrintRoute.EXTERNAL_APP,
                connectionType = PrinterConnectionType.EXTERNAL_APP,
                bytesSent = 0,
                durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L),
                errorCodeOrMessage = "RENDER_FAILED"
            )
            onMessage?.invoke(err)
            showToastSafe(err)
            return false
        }

        val sent = ShareHelper.sendToPrintApp(context, file, mime, packageName)
        val duration = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
        PrintDiagnosticLogger.record(
            context = context,
            route = PrintRoute.EXTERNAL_APP,
            connectionType = PrinterConnectionType.EXTERNAL_APP,
            bytesSent = file.length().toInt(),
            durationMs = duration,
            errorCodeOrMessage = if (sent) null else "EXTERNAL_APP_NOT_FOUND"
        )
        if (sent) {
            val msg = if (packageName == ShareHelper.NOKOPRINT_PACKAGE) {
                "تم إرسال المستند إلى NokoPrint"
            } else {
                "تم فتح تطبيق الطباعة الخارجي"
            }
            onMessage?.invoke(msg)
        }
        return sent
    }

    private fun printDocumentViaSystemPrintManager(
        doc: PrintableDocument,
        paper: PaperSpec,
        onMessage: ((String) -> Unit)?
    ): Boolean {
        val startTime = System.currentTimeMillis()
        val pdfFile = doc.renderPdf(context, paper)
        if (pdfFile == null) {
            val err = "حدث خطأ أثناء تجهيز المستند للطباعة"
            PrintDiagnosticLogger.record(
                context = context,
                route = PrintRoute.SYSTEM_PRINT,
                connectionType = PrinterConnectionType.SYSTEM,
                bytesSent = 0,
                durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L),
                errorCodeOrMessage = "PDF_RENDER_FAILED"
            )
            onMessage?.invoke(err)
            showToastSafe(err)
            return false
        }

        val mediaSize = when (paper) {
            PaperSpec.A4 -> PrintAttributes.MediaSize.ISO_A4
            PaperSpec.A5 -> PrintAttributes.MediaSize.ISO_A5
            PaperSpec.A6 -> PrintAttributes.MediaSize.ISO_A6
            PaperSpec.LABEL_100x150 -> PrintAttributes.MediaSize("LABEL_100x150", "100x150mm", 3937, 5906)
            else -> PrintAttributes.MediaSize.ISO_A6
        }

        return try {
            val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager
            if (printManager != null) {
                val jobName = doc.jobName
                val attributes = PrintAttributes.Builder()
                    .setMediaSize(mediaSize)
                    .setColorMode(PrintAttributes.COLOR_MODE_MONOCHROME)
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                    .build()

                val adapter = object : PrintDocumentAdapter() {
                    override fun onLayout(
                        oldAttributes: PrintAttributes?,
                        newAttributes: PrintAttributes?,
                        cancellationSignal: CancellationSignal?,
                        callback: LayoutResultCallback?,
                        extras: Bundle?
                    ) {
                        if (cancellationSignal?.isCanceled == true) {
                            callback?.onLayoutCancelled()
                            return
                        }
                        val info = PrintDocumentInfo.Builder("${jobName}.pdf")
                            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                            .setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
                            .build()
                        callback?.onLayoutFinished(info, true)
                    }

                    override fun onWrite(
                        pages: Array<out PageRange>?,
                        destination: ParcelFileDescriptor?,
                        cancellationSignal: CancellationSignal?,
                        callback: WriteResultCallback?
                    ) {
                        if (destination == null) {
                            callback?.onWriteFailed("ملف الوجهة غير صالح")
                            return
                        }
                        try {
                            FileInputStream(pdfFile).use { input ->
                                FileOutputStream(destination.fileDescriptor).use { output ->
                                    input.copyTo(output)
                                }
                            }
                            callback?.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                        } catch (e: Exception) {
                            callback?.onWriteFailed(e.message)
                        }
                    }
                }

                printManager.print(jobName, adapter, attributes)
                PrintDiagnosticLogger.record(
                    context = context,
                    route = PrintRoute.SYSTEM_PRINT,
                    connectionType = PrinterConnectionType.SYSTEM,
                    bytesSent = pdfFile.length().toInt(),
                    durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L),
                    error = null
                )
                true
            } else {
                ShareHelper.sharePdfFile(context, pdfFile, doc.jobName)
                true
            }
        } catch (e: Exception) {
            PrintDiagnosticLogger.record(
                context = context,
                route = PrintRoute.SYSTEM_PRINT,
                connectionType = PrinterConnectionType.SYSTEM,
                bytesSent = pdfFile.length().toInt(),
                durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L),
                error = e
            )
            ShareHelper.sharePdfFile(context, pdfFile, doc.jobName)
            true
        }
    }

    private fun showToastSafe(message: String) {
        try {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
        }
    }
}

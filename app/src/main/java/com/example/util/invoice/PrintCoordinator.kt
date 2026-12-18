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
import com.example.data.local.AppDatabase
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.repository.StoreRepository
import com.example.util.ShareHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
    val retryAction: (suspend () -> PrintJobResult)? = null,
    val partialBytesSent: Int = 0,
    val mayDuplicateOnRetry: Boolean = false
)

data class FailedPrintState(
    val message: String,
    val document: InvoiceDocument,
    val settings: StoreSettingsEntity,
    val retry: () -> Unit,
    val mayDuplicateOnRetry: Boolean = false,
    val partialBytesSent: Int = 0
)

class PrintCoordinator(
    private val context: Context,
    private val transportFactory: ((PrinterPreferencesData) -> PrinterTransport)? = null
) {

    companion object {
        val printMutex = Mutex()
        private val coordinatorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        private data class ActivePrintHandle(
            val ioJob: Job?,
            val cancelledFlag: AtomicBoolean,
            val transport: PrinterTransport? = null
        )

        private val cancelLock = Any()

        @Volatile
        private var activeHandle: ActivePrintHandle? = null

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
         * Cancels the active direct thermal print job (if any) and closes its transport
         * immediately so any blocking socket connect/write unblocks cleanly.
         */
        fun cancelCurrentPrint(): Boolean {
            val handle = synchronized(cancelLock) { activeHandle } ?: return false
            handle.cancelledFlag.set(true)
            handle.transport?.let { t ->
                coordinatorScope.launch(Dispatchers.IO) {
                    runCatching { t.close() }
                }
            }
            handle.ioJob?.cancel(CancellationException("تم إلغاء الطباعة."))
            return true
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
                is PrinterCancelledException ->
                    error.message?.takeIf { it.isNotBlank() }
                        ?: "تم إلغاء الطباعة."
                is ThermalInvoiceTooLongException ->
                    error.message?.takeIf { it.isNotBlank() }
                        ?: "الفاتورة طويلة جداً للطباعة الحرارية المباشرة. يُرجى طباعتها بصيغة PDF أو تقسيمها."
                is PrinterConnectionTimeoutException, is SocketTimeoutException ->
                    error.message?.takeIf {
                        it.isNotBlank() && (
                            it.contains("لا تستجيب") ||
                                it.contains("مهلة")
                            )
                    } ?: "الطابعة لا تستجيب، تأكد من التشغيل والورق. تعذر الاتصال بالطابعة أو انتهت مهلة الاتصال."
                is ConnectException ->
                    error.message?.takeIf {
                        it.isNotBlank() && (
                            it.contains("رفض") ||
                                it.contains("لا تستجيب") ||
                                it.contains("الاتصال")
                            )
                    } ?: "تم رفض الاتصال بالطابعة. تأكد من تشغيل الطابعة وصحة العنوان والمنفذ."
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
                BluetoothTransport(
                    context = context,
                    macAddress = prefs.bluetoothAddress,
                    connectTimeoutMs = prefs.connectTimeoutMs,
                    writeTimeoutMs = prefs.sliceWriteTimeoutMs
                )
            }
            PrinterConnectionType.BLE -> {
                if (prefs.bleAddress.isBlank()) {
                    throw NoPrinterSelectedException("لا توجد طابعة مختارة عبر BLE. يرجى البحث عن طابعة BLE واختيارها من إعدادات الطباعة.")
                }
                BleTransport(
                    context = context,
                    macAddress = prefs.bleAddress,
                    connectTimeoutMs = prefs.connectTimeoutMs,
                    writeTimeoutMs = prefs.sliceWriteTimeoutMs
                )
            }
            PrinterConnectionType.WIFI -> {
                if (prefs.wifiHost.isBlank()) {
                    throw NoPrinterSelectedException("لا توجد طابعة مختارة عبر الشبكة. يرجى إدخال عنوان IP للطابعة.")
                }
                NetworkTransport(
                    host = prefs.wifiHost,
                    port = prefs.wifiPort,
                    connectTimeoutMs = prefs.connectTimeoutMs.toInt(),
                    writeTimeoutMs = prefs.sliceWriteTimeoutMs.toInt()
                )
            }
            PrinterConnectionType.USB -> {
                if (prefs.usbVendorId <= 0 && prefs.usbProductId <= 0 && prefs.usbDeviceName.isBlank()) {
                    throw NoPrinterSelectedException("لا توجد طابعة مختارة عبر USB. يرجى اختيار طابعة USB من إعدادات الطباعة.")
                }
                UsbTransport(
                    context = context,
                    vendorId = prefs.usbVendorId,
                    productId = prefs.usbProductId,
                    deviceName = prefs.usbDeviceName,
                    transferTimeoutMs = prefs.sliceWriteTimeoutMs.toInt()
                )
            }
            PrinterConnectionType.SYSTEM, PrinterConnectionType.EXTERNAL_APP -> {
                throw NoPrinterSelectedException("لا توجد طابعة حرارية مباشرة مختارة. اختر بلوتوث أو BLE أو Wi-Fi أو USB من إعدادات الطابعة.")
            }
        }
    }

    private suspend fun <T> runBlockingIoWithTimeout(
        timeoutMs: Long,
        transport: PrinterTransport,
        cancelledFlag: AtomicBoolean,
        stepTimedOutFlag: AtomicBoolean,
        overallTimedOutFlag: AtomicBoolean,
        onTimeoutException: () -> Throwable,
        block: suspend () -> T
    ): T {
        if (cancelledFlag.get()) throw PrinterCancelledException()
        if (overallTimedOutFlag.get() || stepTimedOutFlag.get()) throw onTimeoutException()

        return coroutineScope {
            val worker = async(Dispatchers.IO) {
                runCatching { block() }
            }
            val watchdog = launch(Dispatchers.Default) {
                delay(timeoutMs.coerceAtLeast(1L))
                if (worker.isActive) {
                    stepTimedOutFlag.set(true)
                    runCatching {
                        withContext(NonCancellable + Dispatchers.IO) {
                            transport.close()
                        }
                    }
                    worker.cancel(CancellationException("PRINT_STEP_TIMEOUT"))
                }
            }
            try {
                val res = worker.await()
                if (cancelledFlag.get()) throw PrinterCancelledException()
                if (overallTimedOutFlag.get() || stepTimedOutFlag.get()) {
                    val underlying = res.exceptionOrNull()
                    if (underlying is PrinterWriteException && underlying.partialBytesSent > 0) {
                        val baseTimeout = onTimeoutException()
                        throw PrinterWriteException(
                            message = baseTimeout.message ?: "الطابعة لا تستجيب، تأكد من التشغيل والورق.",
                            cause = underlying,
                            partialBytesSent = underlying.partialBytesSent
                        )
                    }
                    throw onTimeoutException()
                }
                res.getOrThrow()
            } catch (ce: CancellationException) {
                when {
                    cancelledFlag.get() -> throw PrinterCancelledException()
                    overallTimedOutFlag.get() || stepTimedOutFlag.get() -> throw onTimeoutException()
                    else -> throw ce
                }
            } catch (t: Throwable) {
                if (cancelledFlag.get()) throw PrinterCancelledException()
                if (overallTimedOutFlag.get() || stepTimedOutFlag.get()) {
                    if (t is PrinterWriteException && t.partialBytesSent > 0) {
                        val baseTimeout = onTimeoutException()
                        throw PrinterWriteException(
                            message = baseTimeout.message ?: "الطابعة لا تستجيب، تأكد من التشغيل والورق.",
                            cause = t,
                            partialBytesSent = t.partialBytesSent
                        )
                    }
                    throw onTimeoutException()
                }
                throw t
            } finally {
                watchdog.cancel()
                if (worker.isActive) {
                    worker.cancel()
                }
            }
        }
    }

    private suspend fun runThermalSession(
        prefs: PrinterPreferencesData,
        overrideTransport: PrinterTransport?,
        prepareBeforeConnect: suspend () -> Unit = {},
        streamAndWrite: suspend (copies: Int, sliceDelay: Long, writeChunk: suspend (ByteArray) -> Unit) -> Unit,
        successMessage: (copies: Int) -> String,
        failedStateFactory: ((arabicError: String, mayDuplicate: Boolean, partialBytes: Int) -> FailedPrintState?)? = null,
        retryActionFactory: () -> (suspend () -> PrintJobResult)
    ): PrintJobResult {
        val connectTimeoutMs = prefs.connectTimeoutMs.coerceIn(
            PrinterPrefs.MIN_CONNECT_TIMEOUT_MS,
            PrinterPrefs.MAX_CONNECT_TIMEOUT_MS
        )
        val sliceWriteTimeoutMs = prefs.sliceWriteTimeoutMs.coerceIn(
            PrinterPrefs.MIN_SLICE_WRITE_TIMEOUT_MS,
            PrinterPrefs.MAX_SLICE_WRITE_TIMEOUT_MS
        )
        val jobTimeoutMs = prefs.jobTimeoutMs.coerceIn(
            PrinterPrefs.MIN_JOB_TIMEOUT_MS,
            PrinterPrefs.MAX_JOB_TIMEOUT_MS
        )
        val totalCopies = prefs.copies.coerceIn(1, 5)
        val sliceDelay = prefs.sliceDelayMs.coerceIn(0L, 200L)
        val drainDelay = prefs.closeDrainDelayMs.coerceIn(0L, 5000L)

        return printMutex.withLock {
            _isPrinting.value = true
            val startTime = System.currentTimeMillis()
            val bytesSentCounter = AtomicInteger(0)
            val connectStarted = AtomicBoolean(false)
            val writeStarted = AtomicBoolean(false)
            val cancelledFlag = AtomicBoolean(false)
            val stepTimedOutFlag = AtomicBoolean(false)
            val overallTimedOutFlag = AtomicBoolean(false)
            var transport: PrinterTransport? = null

            synchronized(cancelLock) {
                activeHandle = ActivePrintHandle(
                    ioJob = null,
                    cancelledFlag = cancelledFlag,
                    transport = null
                )
            }

            try {
                prepareBeforeConnect()
                if (cancelledFlag.get()) throw PrinterCancelledException()

                val createdTransport = overrideTransport ?: createTransport(prefs)
                transport = createdTransport
                synchronized(cancelLock) {
                    activeHandle = ActivePrintHandle(null, cancelledFlag, createdTransport)
                }
                if (cancelledFlag.get()) throw PrinterCancelledException()

                coroutineScope {
                    val ioJob = launch(Dispatchers.IO) {
                        try {
                            connectStarted.set(true)
                            runBlockingIoWithTimeout(
                                timeoutMs = connectTimeoutMs,
                                transport = createdTransport,
                                cancelledFlag = cancelledFlag,
                                stepTimedOutFlag = stepTimedOutFlag,
                                overallTimedOutFlag = overallTimedOutFlag,
                                onTimeoutException = {
                                    PrinterConnectionTimeoutException(
                                        "الطابعة لا تستجيب، تأكد من التشغيل والورق (انتهت مهلة الاتصال)."
                                    )
                                }
                            ) {
                                createdTransport.connect()
                            }

                            if (cancelledFlag.get()) throw PrinterCancelledException()
                            if (overallTimedOutFlag.get()) {
                                throw PrinterConnectionTimeoutException(
                                    "الطابعة لا تستجيب، تأكد من التشغيل والورق (انتهت مهلة مهمة الطباعة)."
                                )
                            }

                            writeStarted.set(true)
                            val sendChunk: suspend (ByteArray) -> Unit = { chunk ->
                                if (chunk.isNotEmpty()) {
                                    if (cancelledFlag.get()) throw PrinterCancelledException()
                                    if (overallTimedOutFlag.get()) {
                                        throw PrinterWriteException(
                                            "الطابعة لا تستجيب، تأكد من التشغيل والورق (انتهت مهلة مهمة الطباعة)."
                                        )
                                    }
                                    try {
                                        runBlockingIoWithTimeout(
                                            timeoutMs = sliceWriteTimeoutMs,
                                            transport = createdTransport,
                                            cancelledFlag = cancelledFlag,
                                            stepTimedOutFlag = stepTimedOutFlag,
                                            overallTimedOutFlag = overallTimedOutFlag,
                                            onTimeoutException = {
                                                PrinterWriteException(
                                                    "الطابعة لا تستجيب، تأكد من التشغيل والورق (انتهت مهلة الإرسال)."
                                                )
                                            }
                                        ) {
                                            createdTransport.write(chunk)
                                        }
                                        bytesSentCounter.addAndGet(chunk.size)
                                    } catch (pwe: PrinterWriteException) {
                                        if (pwe.partialBytesSent > 0) {
                                            bytesSentCounter.addAndGet(pwe.partialBytesSent)
                                        }
                                        throw pwe
                                    }
                                }
                            }

                            streamAndWrite(totalCopies, sliceDelay, sendChunk)

                            if (cancelledFlag.get()) throw PrinterCancelledException()
                            lastAppliedDrainDelayMs = drainDelay
                            if (drainDelay > 0L) {
                                delay(drainDelay)
                            }
                        } catch (ce: CancellationException) {
                            when {
                                cancelledFlag.get() -> throw PrinterCancelledException()
                                overallTimedOutFlag.get() -> {
                                    if (writeStarted.get()) {
                                        throw PrinterWriteException("الطابعة لا تستجيب، تأكد من التشغيل والورق (انتهت مهلة مهمة الطباعة).")
                                    } else {
                                        throw PrinterConnectionTimeoutException("الطابعة لا تستجيب، تأكد من التشغيل والورق (انتهت مهلة مهمة الطباعة).")
                                    }
                                }
                                stepTimedOutFlag.get() -> {
                                    if (writeStarted.get()) {
                                        throw PrinterWriteException("الطابعة لا تستجيب، تأكد من التشغيل والورق (انتهت مهلة الإرسال).")
                                    } else {
                                        throw PrinterConnectionTimeoutException("الطابعة لا تستجيب، تأكد من التشغيل والورق (انتهت مهلة الاتصال).")
                                    }
                                }
                                else -> throw ce
                            }
                        }
                    }

                    synchronized(cancelLock) {
                        activeHandle = ActivePrintHandle(
                            ioJob = ioJob,
                            cancelledFlag = cancelledFlag,
                            transport = createdTransport
                        )
                    }
                    if (cancelledFlag.get()) {
                        runCatching {
                            withContext(NonCancellable + Dispatchers.IO) {
                                createdTransport.close()
                            }
                        }
                        ioJob.cancel(CancellationException("تم إلغاء الطباعة."))
                    }

                    val jobWatchdog = launch(Dispatchers.Default) {
                        delay(jobTimeoutMs)
                        if (ioJob.isActive) {
                            overallTimedOutFlag.set(true)
                            runCatching {
                                withContext(NonCancellable + Dispatchers.IO) {
                                    createdTransport.close()
                                }
                            }
                            ioJob.cancel(CancellationException("PRINT_JOB_TIMEOUT"))
                        }
                    }

                    try {
                        ioJob.join()
                    } finally {
                        jobWatchdog.cancel()
                    }
                }

                val duration = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                val totalSent = bytesSentCounter.get()
                PrintDiagnosticLogger.record(
                    context = context,
                    route = PrintRoute.DIRECT_THERMAL,
                    connectionType = prefs.connectionType,
                    bytesSent = totalSent,
                    durationMs = duration,
                    error = null,
                    phase = "COMPLETED"
                )
                if (failedStateFactory != null) {
                    _failedPrintState.value = null
                }
                PrintJobResult(
                    success = true,
                    message = successMessage(totalCopies),
                    partialBytesSent = totalSent,
                    mayDuplicateOnRetry = false
                )
            } catch (t: Throwable) {
                val duration = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                val totalSent = bytesSentCounter.get()
                val isCancelled = cancelledFlag.get() || t is PrinterCancelledException
                if (!isCancelled && t is CancellationException) {
                    // External cancellation of the caller coroutine itself: ensure clean diagnostic and rethrow
                    PrintDiagnosticLogger.record(
                        context = context,
                        route = PrintRoute.DIRECT_THERMAL,
                        connectionType = prefs.connectionType,
                        bytesSent = totalSent,
                        durationMs = duration,
                        error = PrinterCancelledException(),
                        phase = "CANCELLED"
                    )
                    throw t
                }

                val mappedError = when {
                    isCancelled -> PrinterCancelledException()
                    overallTimedOutFlag.get() || stepTimedOutFlag.get() -> {
                        if (writeStarted.get()) {
                            if (t is PrinterWriteException && t.message?.contains("لا تستجيب") == true) {
                                t
                            } else {
                                PrinterWriteException(
                                    message = "الطابعة لا تستجيب، تأكد من التشغيل والورق (انتهت مهلة الإرسال).",
                                    cause = t
                                )
                            }
                        } else {
                            if (t is PrinterConnectionTimeoutException && t.message?.contains("لا تستجيب") == true) {
                                t
                            } else {
                                PrinterConnectionTimeoutException(
                                    message = "الطابعة لا تستجيب، تأكد من التشغيل والورق (انتهت مهلة الاتصال).",
                                    cause = t
                                )
                            }
                        }
                    }
                    else -> t
                }
                val phase = when {
                    isCancelled -> "CANCELLED"
                    writeStarted.get() && totalSent > 0 -> "WRITE_PARTIAL"
                    writeStarted.get() -> "WRITE"
                    connectStarted.get() -> "CONNECT"
                    else -> "PREPARE"
                }

                PrintDiagnosticLogger.record(
                    context = context,
                    route = PrintRoute.DIRECT_THERMAL,
                    connectionType = prefs.connectionType,
                    bytesSent = totalSent,
                    durationMs = duration,
                    error = mappedError,
                    phase = phase
                )

                val baseArabicError = mapExceptionToArabicMessage(mappedError)
                val mayDuplicate = !isCancelled && writeStarted.get() && totalSent > 0
                val finalArabicError = if (mayDuplicate && !baseArabicError.contains("قد تُطبع نسخة مكررة عند الإعادة")) {
                    "$baseArabicError — تنبيه: قد تُطبع نسخة مكررة عند الإعادة"
                } else {
                    baseArabicError
                }

                if (failedStateFactory != null) {
                    _failedPrintState.value = if (isCancelled) {
                        null
                    } else {
                        failedStateFactory(finalArabicError, mayDuplicate, totalSent)
                    }
                }

                PrintJobResult(
                    success = false,
                    message = finalArabicError,
                    error = mappedError,
                    retryAction = if (isCancelled) null else retryActionFactory(),
                    partialBytesSent = totalSent,
                    mayDuplicateOnRetry = mayDuplicate
                )
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    try {
                        transport?.close()
                    } catch (_: Throwable) {
                    }
                }
                synchronized(cancelLock) {
                    activeHandle = null
                }
                _isPrinting.value = false
            }
        }
    }

    /**
     * Suspending direct thermal print execution serialized by a single Mutex.
     * Validates height, connects with timeout, streams vertical strips slice-by-slice in
     * constant O(1) memory, waits `closeDrainDelayMs` after final write, and closes cleanly.
     */
    suspend fun executeThermalPrint(
        document: InvoiceDocument,
        settings: StoreSettingsEntity,
        prefs: PrinterPreferencesData = PrinterPrefs.load(context),
        overrideTransport: PrinterTransport? = null
    ): PrintJobResult {
        val spec = PaperSpec.fromCode(settings.invoicePaperSize)
        return runThermalSession(
            prefs = prefs,
            overrideTransport = overrideTransport,
            prepareBeforeConnect = {
                withContext(Dispatchers.Default) {
                    val measured = InvoiceRenderer.measureThermalHeight(
                        context = context,
                        document = document,
                        settings = settings,
                        spec = spec,
                        customDotsWidth = prefs.customDotsWidth
                    )
                    if (measured > InvoiceRenderer.MAX_THERMAL_STREAM_HEIGHT_PX) {
                        throw ThermalInvoiceTooLongException(
                            "الفاتورة طويلة جداً للطباعة الحرارية المباشرة (الارتفاع $measured نقطة يتجاوز الحد الأقصى ${InvoiceRenderer.MAX_THERMAL_STREAM_HEIGHT_PX}). يُرجى طباعتها بصيغة PDF أو تقسيمها."
                        )
                    }
                }
            },
            streamAndWrite = { totalCopies, sliceDelay, writeChunk ->
                for (copyIndex in 1..totalCopies) {
                    var sentAnySliceInCopy = false
                    InvoiceRenderer.streamThermalEscPosJob(
                        context = context,
                        document = document,
                        settings = settings,
                        spec = spec,
                        customDotsWidth = prefs.customDotsWidth,
                        maxStripHeightPx = InvoiceRenderer.DEFAULT_THERMAL_STRIP_HEIGHT_PX,
                        maxSliceRows = prefs.sliceHeight,
                        feedLines = EscPosEncoder.DEFAULT_FEED_LINES,
                        cutPaper = prefs.cutPaper,
                        openCashDrawer = prefs.openCashDrawer,
                        rasterMode = prefs.rasterCommandMode,
                        onHeaderBytes = { headerBytes ->
                            writeChunk(headerBytes)
                        },
                        onSliceBytes = { sliceBytes ->
                            if (sentAnySliceInCopy && sliceDelay > 0L) {
                                delay(sliceDelay)
                            }
                            writeChunk(sliceBytes)
                            sentAnySliceInCopy = true
                        },
                        onFooterBytes = { footerBytes ->
                            writeChunk(footerBytes)
                        }
                    )
                    if (copyIndex < totalCopies && sliceDelay > 0L) {
                        delay(sliceDelay * 2)
                    }
                }
            },
            successMessage = { totalCopies ->
                if (totalCopies > 1) {
                    "تمت طباعة الفاتورة بنجاح ($totalCopies نسخ)"
                } else {
                    "تمت طباعة الفاتورة بنجاح"
                }
            },
            failedStateFactory = { arabicError, mayDuplicate, partialBytes ->
                FailedPrintState(
                    message = arabicError,
                    document = document,
                    settings = settings,
                    mayDuplicateOnRetry = mayDuplicate,
                    partialBytesSent = partialBytes,
                    retry = {
                        coordinatorScope.launch {
                            executeThermalPrint(document, settings, prefs, overrideTransport)
                        }
                    }
                )
            },
            retryActionFactory = {
                { executeThermalPrint(document, settings, prefs, overrideTransport) }
            }
        )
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

        return runThermalSession(
            prefs = prefs,
            overrideTransport = overrideTransport,
            streamAndWrite = { _, sliceDelay, writeChunk ->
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
                writeChunk(job.headerBytes)
                for ((sliceIdx, sliceBytes) in job.rasterSlices.withIndex()) {
                    writeChunk(sliceBytes)
                    if (sliceDelay > 0L && sliceIdx < job.rasterSlices.lastIndex) {
                        delay(sliceDelay)
                    }
                }
                writeChunk(job.footerBytes)
            },
            successMessage = { "تمت طباعة صفحة المعايرة ($activeDots نقطة) بنجاح" },
            failedStateFactory = null,
            retryActionFactory = {
                { printCalibrationPage(settings, prefs, overrideTransport) }
            }
        )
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

    /**
     * Runs post-sale automatic thermal printing in [coordinatorScope] (independent of caller
     * ViewModel lifecycle), so leaving POS or clearing the ViewModel never aborts an active print.
     * Never throws or fails the sale.
     */
    fun launchAutoPrintAfterSale(
        database: AppDatabase,
        repository: StoreRepository,
        sale: SaleEntity,
        saleItems: List<SaleItemEntity>,
        settings: StoreSettingsEntity,
        customerPhone: String,
        prefs: PrinterPreferencesData = PrinterPrefs.load(context),
        onMessage: ((String) -> Unit)? = null
    ): Job {
        return coordinatorScope.launch(Dispatchers.IO) {
            try {
                val itemProductIds = saleItems.map { it.productId }.filter { it.isNotBlank() }.distinct()
                val productsById = if (itemProductIds.isEmpty()) {
                    emptyMap()
                } else {
                    database.productDao().getProductsByIds(itemProductIds).associateBy { it.id }
                }
                val savedBreakdown = repository.getSalePaymentBreakdown(sale.id).map {
                    InvoicePaymentLine(
                        method = it.method,
                        accountName = it.accountName,
                        amount = it.amount
                    )
                }
                val doc = InvoiceDocument.fromSale(
                    sale = sale,
                    items = saleItems,
                    settings = settings,
                    customerPhone = customerPhone,
                    productsById = productsById,
                    isReprint = false,
                    paymentLines = savedBreakdown
                )
                val printRes = autoPrintAfterSaleIfEnabled(
                    document = doc,
                    settings = settings,
                    prefs = prefs
                )
                if (printRes != null && !printRes.success) {
                    onMessage?.invoke(printRes.message)
                }
            } catch (printErr: Throwable) {
                if (printErr !is CancellationException) {
                    onMessage?.invoke(mapExceptionToArabicMessage(printErr))
                }
            }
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
        var encodedJob: EscPosEncoder.EncodedEscPosJob? = null
        return runThermalSession(
            prefs = prefs,
            overrideTransport = overrideTransport,
            prepareBeforeConnect = {
                encodedJob = withContext(Dispatchers.Default) {
                    val bitmap = doc.renderBitmap(context, paper, prefs.customDotsWidth)
                    try {
                        InvoiceRenderer.encodeBitmapToEscPosJob(
                            bitmap = bitmap,
                            maxSliceRows = prefs.sliceHeight,
                            feedLines = EscPosEncoder.DEFAULT_FEED_LINES,
                            cutPaper = prefs.cutPaper,
                            openCashDrawer = false,
                            rasterMode = prefs.rasterCommandMode
                        )
                    } finally {
                        if (!bitmap.isRecycled) {
                            runCatching { bitmap.recycle() }
                        }
                    }
                }
            },
            streamAndWrite = { totalCopies, sliceDelay, writeChunk ->
                val job = checkNotNull(encodedJob)
                for (copyIndex in 1..totalCopies) {
                    writeChunk(job.headerBytes)
                    for ((sliceIdx, sliceBytes) in job.rasterSlices.withIndex()) {
                        writeChunk(sliceBytes)
                        if (sliceDelay > 0L && sliceIdx < job.rasterSlices.lastIndex) {
                            delay(sliceDelay)
                        }
                    }
                    writeChunk(job.footerBytes)
                    if (copyIndex < totalCopies && sliceDelay > 0L) {
                        delay(sliceDelay * 2)
                    }
                }
            },

            successMessage = { totalCopies ->
                if (totalCopies > 1) {
                    "تمت طباعة المستند بنجاح ($totalCopies نسخ)"
                } else {
                    "تمت طباعة المستند بنجاح"
                }
            },
            failedStateFactory = null,
            retryActionFactory = {
                { executeThermalPrintDocument(doc, paper, prefs, overrideTransport) }
            }
        )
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

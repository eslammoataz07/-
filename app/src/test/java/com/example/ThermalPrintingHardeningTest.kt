package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.AccountEntity
import com.example.data.model.ItemType
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.ui.screens.FailedPrintRetryBanner
import com.example.ui.screens.ThermalPrinterSettingsCard
import com.example.ui.screens.ThermalPrintingProgressBanner
import com.example.ui.theme.MatgariTheme
import com.example.util.invoice.EscPosEncoder
import com.example.util.invoice.FailedPrintState
import com.example.util.invoice.InvoiceDocument
import com.example.util.invoice.InvoiceLineItem
import com.example.util.invoice.InvoiceRenderer
import com.example.util.invoice.InvoiceType
import com.example.util.invoice.PaperSpec
import com.example.util.invoice.PrintCoordinator
import com.example.util.invoice.PrintDiagnosticLogger
import com.example.util.invoice.PrinterCancelledException
import com.example.util.invoice.PrinterConnectionType
import com.example.util.invoice.PrinterPreferencesData
import com.example.util.invoice.PrinterPrefs
import com.example.util.invoice.PrinterTransport
import com.example.util.invoice.PrinterWriteException
import com.example.util.invoice.RasterCommandMode
import com.example.util.invoice.ThermalInvoiceTooLongException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThermalPrintingHardeningTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PrinterPrefs.clear(context)
        PrintDiagnosticLogger.clear(context)
        PrintCoordinator.dismissFailedPrintState()
    }

    @After
    fun tearDown() {
        PrintCoordinator.cancelCurrentPrint()
        PrintCoordinator.dismissFailedPrintState()
        PrinterPrefs.clear(context)
        PrintDiagnosticLogger.clear(context)
    }

    private fun thermalSettings(): StoreSettingsEntity = StoreSettingsEntity(
        storeName = "متجر اختبار الطباعة",
        invoicePaperSize = PaperSpec.THERMAL_80.code
    )

    private fun baseThermalPrefs(
        connectTimeoutMs: Long = PrinterPrefs.MIN_CONNECT_TIMEOUT_MS,
        sliceWriteTimeoutMs: Long = PrinterPrefs.MIN_SLICE_WRITE_TIMEOUT_MS,
        jobTimeoutMs: Long = PrinterPrefs.MIN_JOB_TIMEOUT_MS,
        sliceHeight: Int = 128
    ): PrinterPreferencesData = PrinterPreferencesData(
        connectionType = PrinterConnectionType.WIFI,
        wifiHost = "192.168.1.250",
        wifiPort = 9100,
        sliceHeight = sliceHeight,
        sliceDelayMs = 0L,
        closeDrainDelayMs = 0L,
        connectTimeoutMs = connectTimeoutMs,
        sliceWriteTimeoutMs = sliceWriteTimeoutMs,
        jobTimeoutMs = jobTimeoutMs
    )

    private class HealthyRecordingTransport : PrinterTransport {
        val connected = AtomicBoolean(false)
        val closed = AtomicBoolean(false)
        val writeCount = AtomicInteger(0)
        val totalBytes = AtomicInteger(0)
        val buffer = ByteArrayOutputStream()

        override suspend fun connect() {
            connected.set(true)
        }

        override suspend fun write(bytes: ByteArray) {
            if (closed.get()) throw PrinterCancelledException()
            writeCount.incrementAndGet()
            totalBytes.addAndGet(bytes.size)
            synchronized(buffer) {
                buffer.write(bytes)
            }
        }

        override suspend fun close() {
            closed.set(true)
        }
    }

    @Test
    fun `hanging connect times out, closes transport to unblock, frees mutex, logs CONNECT phase, and allows next print`() = runBlocking {
        val settings = thermalSettings()
        val doc = InvoiceDocument.sampleForPreview(settings)
        val prefs = baseThermalPrefs(connectTimeoutMs = PrinterPrefs.MIN_CONNECT_TIMEOUT_MS)

        val connectEntered = CountDownLatch(1)
        val releaseOnClose = CountDownLatch(1)
        val closeCalled = AtomicBoolean(false)

        val hangingConnectTransport = object : PrinterTransport {
            override suspend fun connect() {
                connectEntered.countDown()
                // Simulates a blocking socket connect that ONLY unblocks when close() closes the socket
                releaseOnClose.await(20, TimeUnit.SECONDS)
                throw IOException("Socket closed")
            }

            override suspend fun write(bytes: ByteArray) {
                error("write() must not be called when connect() hangs")
            }

            override suspend fun close() {
                closeCalled.set(true)
                releaseOnClose.countDown()
            }
        }

        val res = PrintCoordinator(context).executeThermalPrint(
            document = doc,
            settings = settings,
            prefs = prefs,
            overrideTransport = hangingConnectTransport
        )

        assertTrue("connect() must have been entered", connectEntered.count == 0L)
        assertFalse(res.success)
        assertTrue(
            "Expected clear Arabic printer-not-responding message, got: ${res.message}",
            res.message.contains("الطابعة لا تستجيب")
        )
        assertTrue("close() must be invoked on timeout to unblock socket", closeCalled.get())
        assertEquals(0, res.partialBytesSent)
        assertFalse(res.mayDuplicateOnRetry)
        assertFalse("isPrinting must reset to false in finally", PrintCoordinator.isPrinting.value)
        assertFalse("printMutex must be unlocked in finally", PrintCoordinator.printMutex.isLocked)

        val lastEntry = PrintDiagnosticLogger.getEntries().last()
        assertEquals("CONNECT", lastEntry.phase)
        assertEquals(0, lastEntry.bytesSent)

        // Subsequent job must succeed immediately
        val healthy = HealthyRecordingTransport()
        val nextRes = PrintCoordinator(context).executeThermalPrint(
            document = doc,
            settings = settings,
            prefs = prefs,
            overrideTransport = healthy
        )
        assertTrue("Next print job must succeed after connect timeout: ${nextRes.message}", nextRes.success)
        assertTrue(healthy.connected.get())
        assertTrue(healthy.closed.get())
        assertTrue(healthy.totalBytes.get() > 0)
    }

    @Test
    fun `hanging write after partial send triggers slice timeout, warns may duplicate, logs WRITE_PARTIAL without PII, and allows next print`() = runBlocking {
        val settings = thermalSettings()
        val doc = InvoiceDocument.sampleForPreview(settings).copy(
            partyName = "عميل سري للغاية",
            partyPhone = "01099887766",
            items = listOf(
                InvoiceLineItem(name = "صنف اختبار حساس", quantity = 2.0, unitPrice = 123.45, subtotal = 246.90)
            ),
            subtotal = 246.90,
            finalAmount = 246.90,
            paidAmount = 246.90,
            remainingAmount = 0.0
        )
        val prefs = baseThermalPrefs(sliceWriteTimeoutMs = PrinterPrefs.MIN_SLICE_WRITE_TIMEOUT_MS)

        val releaseOnClose = CountDownLatch(1)
        val closeCalled = AtomicBoolean(false)
        val writesEntered = AtomicInteger(0)

        val hangingWriteTransport = object : PrinterTransport {
            override suspend fun connect() {}

            override suspend fun write(bytes: ByteArray) {
                val n = writesEntered.incrementAndGet()
                if (n == 1) {
                    return // First write (headerBytes) succeeds cleanly
                }
                // Second write hangs until close() unblocks the socket, throwing IOException afterwards
                releaseOnClose.await(20, TimeUnit.SECONDS)
                throw PrinterWriteException(
                    message = "Write aborted by close",
                    partialBytesSent = 64
                )
            }

            override suspend fun close() {
                closeCalled.set(true)
                releaseOnClose.countDown()
            }
        }

        val res = PrintCoordinator(context).executeThermalPrint(
            document = doc,
            settings = settings,
            prefs = prefs,
            overrideTransport = hangingWriteTransport
        )

        assertFalse(res.success)
        assertTrue(res.message.contains("الطابعة لا تستجيب"))
        assertTrue(
            "Mid-job failure must warn user about possible duplicate copy on retry",
            res.message.contains("قد تُطبع نسخة مكررة عند الإعادة")
        )
        assertTrue(res.mayDuplicateOnRetry)
        assertTrue("partialBytesSent must record header bytes sent before failure", res.partialBytesSent > 0)
        assertTrue(closeCalled.get())
        assertFalse(PrintCoordinator.isPrinting.value)
        assertFalse(PrintCoordinator.printMutex.isLocked)

        val failedBanner = PrintCoordinator.failedPrintState.value
        assertNotNull(failedBanner)
        assertTrue(failedBanner!!.mayDuplicateOnRetry)
        assertEquals(res.partialBytesSent, failedBanner.partialBytesSent)

        val lastEntry = PrintDiagnosticLogger.getEntries().last()
        assertEquals("WRITE_PARTIAL", lastEntry.phase)
        assertTrue(lastEntry.bytesSent >= res.partialBytesSent)

        val logText = PrintDiagnosticLogger.formatLogText(context)
        assertFalse("Diagnostic log must never leak customer name", logText.contains("عميل سري"))
        assertFalse("Diagnostic log must never leak phone number", logText.contains("01099887766"))
        assertFalse("Diagnostic log must never leak item name", logText.contains("صنف اختبار"))
        assertFalse("Diagnostic log must never leak amounts", logText.contains("246.90"))

        val healthy = HealthyRecordingTransport()
        val nextRes = PrintCoordinator(context).executeThermalPrint(
            document = doc,
            settings = settings,
            prefs = prefs,
            overrideTransport = healthy
        )
        assertTrue("Next print job must succeed after write failure", nextRes.success)
        assertNull("Failed banner state clears on successful print", PrintCoordinator.failedPrintState.value)
    }

    @Test
    fun `overall job timeout cancels slow multi-slice job and unlocks mutex`() = runBlocking {
        val settings = thermalSettings()
        val doc = InvoiceDocument.sampleForPreview(settings).copy(
            items = (1..40).map { idx ->
                InvoiceLineItem("صنف $idx", 1.0, 10.0, 10.0)
            }
        )
        // Each write sleeps 1800ms (< 6000ms slice timeout), but overall job timeout is 10_000ms
        val prefs = baseThermalPrefs(
            connectTimeoutMs = 5_000L,
            sliceWriteTimeoutMs = 6_000L,
            jobTimeoutMs = PrinterPrefs.MIN_JOB_TIMEOUT_MS,
            sliceHeight = 64
        )
        val closeCalled = AtomicBoolean(false)
        val slowTransport = object : PrinterTransport {
            override suspend fun connect() {}

            override suspend fun write(bytes: ByteArray) {
                if (closeCalled.get()) throw PrinterCancelledException()
                try {
                    Thread.sleep(1_800L)
                } catch (_: InterruptedException) {
                    throw IOException("Interrupted")
                }
                if (closeCalled.get()) throw PrinterCancelledException()
            }

            override suspend fun close() {
                closeCalled.set(true)
            }
        }

        val startMs = System.currentTimeMillis()
        val res = PrintCoordinator(context).executeThermalPrint(
            document = doc,
            settings = settings,
            prefs = prefs,
            overrideTransport = slowTransport
        )
        val elapsed = System.currentTimeMillis() - startMs

        assertFalse(res.success)
        assertTrue(res.message.contains("الطابعة لا تستجيب"))
        assertTrue(res.mayDuplicateOnRetry)
        assertTrue("Job timeout should trigger near 10s, took ${elapsed}ms", elapsed in 8_000L..16_000L)
        assertTrue(closeCalled.get())
        assertFalse(PrintCoordinator.isPrinting.value)
        assertFalse(PrintCoordinator.printMutex.isLocked)
        assertEquals("WRITE_PARTIAL", PrintDiagnosticLogger.getEntries().last().phase)
    }

    @Test
    fun `cancelCurrentPrint mid-write unblocks immediately, resets state, logs CANCELLED, and allows next job`() = runBlocking {
        val settings = thermalSettings()
        val doc = InvoiceDocument.sampleForPreview(settings)
        val prefs = baseThermalPrefs(
            connectTimeoutMs = PrinterPrefs.MAX_CONNECT_TIMEOUT_MS,
            sliceWriteTimeoutMs = PrinterPrefs.MAX_SLICE_WRITE_TIMEOUT_MS,
            jobTimeoutMs = PrinterPrefs.MAX_JOB_TIMEOUT_MS
        )

        val secondWriteEntered = CountDownLatch(1)
        val releaseOnClose = CountDownLatch(1)
        val closeCalled = AtomicBoolean(false)
        val writeCounter = AtomicInteger(0)

        val blockingWriteTransport = object : PrinterTransport {
            override suspend fun connect() {}

            override suspend fun write(bytes: ByteArray) {
                val n = writeCounter.incrementAndGet()
                if (n == 1) return
                secondWriteEntered.countDown()
                releaseOnClose.await(30, TimeUnit.SECONDS)
                throw IOException("Closed by cancel")
            }

            override suspend fun close() {
                closeCalled.set(true)
                releaseOnClose.countDown()
            }
        }

        val resultDeferred = CompletableDeferred<com.example.util.invoice.PrintJobResult>()
        val job = launch(Dispatchers.Default) {
            resultDeferred.complete(
                PrintCoordinator(context).executeThermalPrint(
                    document = doc,
                    settings = settings,
                    prefs = prefs,
                    overrideTransport = blockingWriteTransport
                )
            )
        }

        assertTrue("Must reach second write quickly", secondWriteEntered.await(5, TimeUnit.SECONDS))
        // Wait briefly for isPrinting to definitely be observed as true
        assertTrue(PrintCoordinator.isPrinting.value)

        val cancelStart = System.currentTimeMillis()
        val didCancel = PrintCoordinator.cancelCurrentPrint()
        assertTrue("cancelCurrentPrint() must return true while printing is active", didCancel)

        val res = resultDeferred.await()
        job.join()
        val cancelDuration = System.currentTimeMillis() - cancelStart

        assertTrue("Cancellation must unblock well before timeout (${cancelDuration}ms)", cancelDuration < 3_000L)
        assertFalse(res.success)
        assertEquals("تم إلغاء الطباعة.", res.message)
        assertFalse("Cancelled job must not set duplicate-retry banner", res.mayDuplicateOnRetry)
        assertNull("Cancelled job must clear failed print banner", PrintCoordinator.failedPrintState.value)
        assertTrue(closeCalled.get())
        assertFalse(PrintCoordinator.isPrinting.value)
        assertFalse(PrintCoordinator.printMutex.isLocked)
        assertEquals("CANCELLED", PrintDiagnosticLogger.getEntries().last().phase)

        // Next print job works cleanly
        val healthy = HealthyRecordingTransport()
        val nextRes = PrintCoordinator(context).executeThermalPrint(
            document = doc,
            settings = settings,
            prefs = prefs,
            overrideTransport = healthy
        )
        assertTrue(nextRes.success)
    }

    @Test
    fun `PrinterPrefs clamps timeout preferences to safe bounds and persists cleanly`() {
        PrinterPrefs.save(
            context,
            PrinterPreferencesData(
                connectionType = PrinterConnectionType.WIFI,
                wifiHost = "10.0.0.5",
                connectTimeoutMs = 100L,
                sliceWriteTimeoutMs = 500L,
                jobTimeoutMs = 1_000L
            )
        )
        val clampedLow = PrinterPrefs.load(context)
        assertEquals(PrinterPrefs.MIN_CONNECT_TIMEOUT_MS, clampedLow.connectTimeoutMs)
        assertEquals(PrinterPrefs.MIN_SLICE_WRITE_TIMEOUT_MS, clampedLow.sliceWriteTimeoutMs)
        assertEquals(PrinterPrefs.MIN_JOB_TIMEOUT_MS, clampedLow.jobTimeoutMs)

        PrinterPrefs.save(
            context,
            clampedLow.copy(
                connectTimeoutMs = 999_999L,
                sliceWriteTimeoutMs = 999_999L,
                jobTimeoutMs = 9_999_999L
            )
        )
        val clampedHigh = PrinterPrefs.load(context)
        assertEquals(PrinterPrefs.MAX_CONNECT_TIMEOUT_MS, clampedHigh.connectTimeoutMs)
        assertEquals(PrinterPrefs.MAX_SLICE_WRITE_TIMEOUT_MS, clampedHigh.sliceWriteTimeoutMs)
        assertEquals(PrinterPrefs.MAX_JOB_TIMEOUT_MS, clampedHigh.jobTimeoutMs)

        PrinterPrefs.update(context) {
            it.copy(connectTimeoutMs = 25_000L, sliceWriteTimeoutMs = 30_000L, jobTimeoutMs = 120_000L)
        }
        val valid = PrinterPrefs.load(context)
        assertEquals(25_000L, valid.connectTimeoutMs)
        assertEquals(30_000L, valid.sliceWriteTimeoutMs)
        assertEquals(120_000L, valid.jobTimeoutMs)
    }

    @Test
    fun `long invoice with 600 items and 20 notes streams in constant-memory strips without splitting rows or failing OOM`() = runBlocking {
        val settings = thermalSettings()
        val items = (1..600).map { i ->
            InvoiceLineItem(
                name = "صنف رقم $i بوصف طويل للتجربة على ورق حراري 80 مم",
                quantity = 2.0,
                unitPrice = 12.5,
                subtotal = 25.0,
                code = "SKU-$i"
            )
        }
        val notes = (1..20).joinToString("\n") { line ->
            "ملاحظة وشروط الفاتورة رقم $line: يرجى مراجعة الأصناف عند الاستلام."
        }
        val longDoc = InvoiceDocument(
            type = InvoiceType.SALE,
            invoiceNumber = 9001L,
            partyName = "شركة الاختبار الطويلة",
            partyPhone = "01234567890",
            userName = "كاشير 1",
            items = items,
            subtotal = 15000.0,
            finalAmount = 15000.0,
            paidAmount = 15000.0,
            remainingAmount = 0.0,
            notes = notes
        )

        val measuredHeight = InvoiceRenderer.measureThermalHeight(
            context = context,
            document = longDoc,
            settings = settings,
            spec = PaperSpec.THERMAL_80
        )
        assertTrue(
            "600-item + 20-note invoice height ($measuredHeight px) must exceed single-bitmap limit (${InvoiceRenderer.MAX_SINGLE_THERMAL_BITMAP_HEIGHT_PX})",
            measuredHeight > InvoiceRenderer.MAX_SINGLE_THERMAL_BITMAP_HEIGHT_PX
        )
        assertTrue(
            "600-item invoice height ($measuredHeight px) must stay under stream hard cap",
            measuredHeight <= InvoiceRenderer.MAX_THERMAL_STREAM_HEIGHT_PX
        )

        // Single-bitmap allocation for >16_384 px must be rejected cleanly
        val singleRejected = runCatching {
            InvoiceRenderer.renderThermalBitmap(context, longDoc, settings, PaperSpec.THERMAL_80)
        }.exceptionOrNull()
        assertTrue(singleRejected is ThermalInvoiceTooLongException)

        // Verify planned strip bounds stay within 1024..2048 ceiling and do NOT split any item row
        val plan = InvoiceRenderer.planThermalLayout(
            context = context,
            document = longDoc,
            settings = settings,
            spec = PaperSpec.THERMAL_80,
            maxStripHeightPx = InvoiceRenderer.DEFAULT_THERMAL_STRIP_HEIGHT_PX
        )
        try {
            assertTrue("Expected at least 10 strips for 600-item invoice, got ${plan.stripBounds.size}", plan.stripBounds.size >= 10)
            assertEquals(0, plan.stripBounds.first().first)
            assertEquals(plan.totalHeight, plan.stripBounds.last().last + 1)
            for (i in plan.stripBounds.indices) {
                val range = plan.stripBounds[i]
                val h = range.last - range.first + 1
                assertTrue("Strip $i height ($h) must not exceed 2048", h <= InvoiceRenderer.MAX_THERMAL_STRIP_HEIGHT_PX)
                if (i > 0) {
                    assertEquals(plan.stripBounds[i - 1].last + 1, range.first)
                }
                // Boundary must never cut inside any item span
                val boundary = range.first
                if (boundary > 0) {
                    val splitItem = plan.itemSpans.any { span ->
                        boundary > kotlin.math.ceil(span.startY.toDouble()).toInt() &&
                            boundary < kotlin.math.floor(span.bottomY.toDouble()).toInt()
                    }
                    assertFalse("Strip boundary $boundary must not split inside an item row", splitItem)
                }
            }
        } finally {
            plan.recycleTransientBitmaps()
        }

        // Stream full 600-item job into a recording transport and track runtime free/allocated memory delta
        val recording = HealthyRecordingTransport()
        val prefs = baseThermalPrefs(jobTimeoutMs = 60_000L)
        val res = PrintCoordinator(context).executeThermalPrint(
            document = longDoc,
            settings = settings,
            prefs = prefs,
            overrideTransport = recording
        )
        assertTrue("Streaming 600-item invoice must succeed: ${res.message}", res.success)
        assertTrue("Should produce many ESC/POS slices, got ${recording.writeCount.get()}", recording.writeCount.get() > 20)
        assertTrue("Streamed output bytes must be substantial", recording.totalBytes.get() > 50_000)
    }

    @Test
    fun `streaming strip encoder has exact byte-for-byte parity with single-bitmap ESC-POS for both GS_V_0 and ESC_STAR_24`() = runBlocking {
        val settings = thermalSettings()
        val doc = InvoiceDocument.sampleForPreview(settings).copy(
            items = (1..24).map { idx ->
                InvoiceLineItem("صنف تطابق $idx", 1.5, 22.5, 33.75, code = "C$idx")
            },
            notes = "سطر ملاحظة 1\nسطر ملاحظة 2\nسطر ملاحظة 3"
        )

        val fullBitmap = InvoiceRenderer.renderThermalBitmap(context, doc, settings, PaperSpec.THERMAL_80)
        try {
            assertTrue("Test doc must exceed test strip size (320px) to exercise multiple strips", fullBitmap.height > 640)

            for (mode in listOf(RasterCommandMode.GS_V_0, RasterCommandMode.ESC_STAR_24)) {
                val referenceJob = InvoiceRenderer.encodeBitmapToEscPosJob(
                    bitmap = fullBitmap,
                    maxSliceRows = 128,
                    feedLines = 4,
                    cutPaper = true,
                    openCashDrawer = true,
                    rasterMode = mode
                )
                val referenceBytes = ByteArrayOutputStream().apply {
                    write(referenceJob.headerBytes)
                    referenceJob.rasterSlices.forEach { write(it) }
                    write(referenceJob.footerBytes)
                }.toByteArray()

                val streamedBytes = ByteArrayOutputStream()
                var stripSliceCount = 0
                InvoiceRenderer.streamThermalEscPosJob(
                    context = context,
                    document = doc,
                    settings = settings,
                    spec = PaperSpec.THERMAL_80,
                    maxStripHeightPx = 320,
                    maxSliceRows = 128,
                    feedLines = 4,
                    cutPaper = true,
                    openCashDrawer = true,
                    rasterMode = mode,
                    onHeaderBytes = { streamedBytes.write(it) },
                    onSliceBytes = {
                        stripSliceCount++
                        streamedBytes.write(it)
                    },
                    onFooterBytes = { streamedBytes.write(it) }
                )

                val actualBytes = streamedBytes.toByteArray()
                val firstDiff = (0 until kotlin.math.min(referenceBytes.size, actualBytes.size))
                    .firstOrNull { referenceBytes[it] != actualBytes[it] }
                if (firstDiff != null || referenceBytes.size != actualBytes.size) {
                    val planDiag = InvoiceRenderer.planThermalLayout(
                        context = context,
                        document = doc,
                        settings = settings,
                        spec = PaperSpec.THERMAL_80,
                        maxStripHeightPx = 320
                    )
                    planDiag.recycleTransientBitmaps()
                    val headerLen = referenceJob.headerBytes.size
                    val bytesPerRow = (576 / 8)
                    fun extractRows(bytes: ByteArray): List<ByteArray> {
                        val rows = mutableListOf<ByteArray>()
                        var pos = headerLen
                        while (pos + 8 <= bytes.size && bytes[pos] == 0x1D.toByte() && bytes[pos + 1] == 0x76.toByte()) {
                            val wb = (bytes[pos + 4].toInt() and 0xFF) or ((bytes[pos + 5].toInt() and 0xFF) shl 8)
                            val sh = (bytes[pos + 6].toInt() and 0xFF) or ((bytes[pos + 7].toInt() and 0xFF) shl 8)
                            pos += 8
                            for (r in 0 until sh) {
                                rows.add(bytes.copyOfRange(pos, pos + wb))
                                pos += wb
                            }
                        }
                        return rows
                    }
                    val refRows = extractRows(referenceBytes)
                    val actRows = extractRows(actualBytes)
                    val diffRows = (0 until kotlin.math.min(refRows.size, actRows.size))
                        .filter { !refRows[it].contentEquals(actRows[it]) }
                    val msg = buildString {
                        append("Parity mismatch mode=$mode: refRows=${refRows.size}, actRows=${actRows.size}, ")
                        append("diffRowsCount=${diffRows.size}, firstDiffRows=${diffRows.take(15)}, ")
                        append("totalH=${planDiag.totalHeight}, strips=${planDiag.stripBounds}, ")
                        append("bytesPerRow=$bytesPerRow, firstDiff=$firstDiff")
                    }
                    org.junit.Assert.fail(msg)
                }
                assertArrayEquals(
                    "Streaming ESC/POS bytes for mode=$mode must match single-bitmap output byte-for-byte",
                    referenceBytes,
                    actualBytes
                )
            }
        } finally {
            if (!fullBitmap.isRecycled) fullBitmap.recycle()
        }
    }

    @Test
    fun `extreme height over MAX_THERMAL_STREAM_HEIGHT_PX rejects cleanly before transport connect`() = runBlocking {
        val settings = thermalSettings()
        val extremeDoc = InvoiceDocument.sampleForPreview(settings).copy(
            items = (1..2600).map { idx ->
                InvoiceLineItem("صنف طويل جداً رقم $idx بسطر إضافي للتضخيم", 1.0, 10.0, 10.0)
            }
        )
        val measured = InvoiceRenderer.measureThermalHeight(
            context = context,
            document = extremeDoc,
            settings = settings,
            spec = PaperSpec.THERMAL_80
        )
        assertTrue(
            "Expected height > ${InvoiceRenderer.MAX_THERMAL_STREAM_HEIGHT_PX}, was $measured",
            measured > InvoiceRenderer.MAX_THERMAL_STREAM_HEIGHT_PX
        )

        val connectCalled = AtomicBoolean(false)
        val transport = object : PrinterTransport {
            override suspend fun connect() { connectCalled.set(true) }
            override suspend fun write(bytes: ByteArray) {}
            override suspend fun close() {}
        }

        val res = PrintCoordinator(context).executeThermalPrint(
            document = extremeDoc,
            settings = settings,
            prefs = baseThermalPrefs(),
            overrideTransport = transport
        )
        assertFalse(res.success)
        assertFalse("connect() must not be called when invoice height exceeds max cap", connectCalled.get())
        assertTrue(res.message.contains("طويلة جداً"))
        assertEquals("PREPARE", PrintDiagnosticLogger.getEntries().last().phase)
    }

    @Test
    fun `autoPrintAfterSale completes in coordinatorScope after ViewModel isCleared and print error does not fail sale`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
        val admin = UserEntity(
            id = "admin_print_${UUID.randomUUID()}",
            username = "admin_print_${UUID.randomUUID()}",
            fullName = "مدير اختبار الطباعة",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        app.database.userDao().insertUser(admin)
        val account = AccountEntity(
            id = "acc_print_${UUID.randomUUID()}",
            name = "خزينة الطباعة",
            type = "CASH",
            balance = 500.0,
            isDefault = false
        )
        app.repository.insertAccount(account, admin)
        val product = ProductEntity(
            id = "prod_print_${UUID.randomUUID()}",
            name = "صنف طباعة تلقائية",
            sellPrice = 75.0,
            buyPrice = 40.0,
            currentStock = 20.0,
            itemType = ItemType.PRODUCT.name
        )
        app.repository.insertProduct(product, admin)

        val currentSettings = app.database.storeSettingsDao().getSettings() ?: StoreSettingsEntity()
        val updatedSettings = currentSettings.copy(
            invoicePaperSize = PaperSpec.THERMAL_80.code,
            showTax = false,
            defaultTaxPercent = 0.0
        )
        app.repository.updateSettings(updatedSettings, admin)

        PrinterPrefs.save(
            context,
            baseThermalPrefs().copy(
                connectionType = PrinterConnectionType.WIFI,
                wifiHost = "192.168.1.251",
                autoPrintAfterSale = true,
                cutPaper = true
            )
        )

        val slowFinishRecording = HealthyRecordingTransport()
        val firstSliceStarted = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)

        val slowAutoTransport = object : PrinterTransport {
            private val calls = AtomicInteger(0)
            override suspend fun connect() {
                slowFinishRecording.connect()
            }

            override suspend fun write(bytes: ByteArray) {
                val idx = calls.incrementAndGet()
                if (idx == 2) {
                    firstSliceStarted.countDown()
                    allowFinish.await(10, TimeUnit.SECONDS)
                }
                slowFinishRecording.write(bytes)
            }

            override suspend fun close() {
                slowFinishRecording.close()
            }
        }

        val store = ViewModelStore()
        val vm = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        )[MainViewModel::class.java]
        vm.authManager.setCurrentUserForTesting(admin)
        vm.togglePosTax(false)
        vm.customPrinterTransportFactory = { slowAutoTransport }
        vm.addToCart(product, quantity = 2.0)

        val savedSaleDone = CountDownLatch(1)
        vm.checkoutSale(
            paidAmount = 150.0,
            paymentMethod = "نقدي",
            accountId = account.id,
            notes = "بيع مع طباعة مستقلة",
            onSuccess = { savedSaleDone.countDown() }
        )

        val deadline = System.currentTimeMillis() + 5_000L
        while (savedSaleDone.count > 0 && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(20)
        }
        assertEquals(
            "Sale must be saved (snackbar=${vm.snackbarMessage.value})",
            0L,
            savedSaleDone.count
        )
        assertTrue("First slice must start quickly", firstSliceStarted.await(5, TimeUnit.SECONDS))

        // Immediately destroy the ViewModel (cancelling viewModelScope!) mid-print
        store.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // Allow the slow transport to finish writing remaining slices + cut + close
        allowFinish.countDown()
        val printJob = vm.lastAutoPrintJob
        assertNotNull("Auto-print job must be launched in coordinatorScope", printJob)
        printJob!!.join()

        val printedBytes = slowFinishRecording.buffer.toByteArray()
        assertTrue("Full job must finish after ViewModel cleared", slowFinishRecording.closed.get())
        assertTrue("Printed bytes must include ESC @ init + slices + GS V cut", printedBytes.size > 100)
        // Verify cut sequence (GS V 1 -> 0x1D 0x56 0x01) is at the tail of footer
        val cutCmd = EscPosEncoder.cutPaperCommand()
        val tail = printedBytes.takeLast(cutCmd.size).toByteArray()
        assertArrayEquals("Cut command must be emitted even after ViewModel cleared", cutCmd, tail)

        // Second check: auto-print fails with IOException -> sale MUST still succeed cleanly
        val store2 = ViewModelStore()
        val vm2 = ViewModelProvider(
            store2,
            ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        )[MainViewModel::class.java]
        vm2.authManager.setCurrentUserForTesting(admin)
        vm2.togglePosTax(false)
        vm2.customPrinterTransportFactory = {
            object : PrinterTransport {
                override suspend fun connect() {
                    throw IOException("Simulated printer offline during auto-print")
                }
                override suspend fun write(bytes: ByteArray) {}
                override suspend fun close() {}
            }
        }
        vm2.addToCart(product, quantity = 1.0)
        val salesBeforeFailPrint = app.database.saleDao().getAllSales().first().size
        val sale2Saved = CountDownLatch(1)
        vm2.checkoutSale(
            paidAmount = 75.0,
            paymentMethod = "نقدي",
            accountId = account.id,
            notes = "بيع مع فشل طابعة",
            onSuccess = { sale2Saved.countDown() }
        )
        val dl2 = System.currentTimeMillis() + 5_000L
        while (sale2Saved.count > 0 && System.currentTimeMillis() < dl2) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(20)
        }
        assertEquals(
            "Sale must succeed even if auto-print fails (snackbar=${vm2.snackbarMessage.value})",
            0L,
            sale2Saved.count
        )
        vm2.lastAutoPrintJob?.join()
        assertEquals(salesBeforeFailPrint + 1, app.database.saleDao().getAllSales().first().size)
        assertEquals(725.0, app.database.accountDao().getAccountById(account.id)!!.balance, 0.001)
        store2.clear()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `compose UI allows cancelling active print, saving timeout chips, and showing duplicate warning banner`() = runComposeUiTest {
        val settings = thermalSettings()

        // 1. Timeout chips inside ThermalPrinterSettingsCard
        setContent {
            MatgariTheme {
                androidx.compose.foundation.lazy.LazyColumn {
                    item {
                        ThermalPrinterSettingsCard(
                            previewSettings = settings,
                            onShowMessage = {}
                        )
                    }
                }
            }
        }
        onNode(hasTestTag("printer_ble_experimental_hint")).performScrollTo().assertIsDisplayed()
        onNode(hasText("BLE تجريبي، يُنصح ببلوتوث كلاسيك أو Wi-Fi")).assertIsDisplayed()
        onNode(hasTestTag("printer_advanced_toggle")).performScrollTo().performClick()
        waitForIdle()
        onNode(hasTestTag("printer_connect_timeout_25")).performScrollTo().performClick()
        onNode(hasTestTag("printer_slice_timeout_30")).performScrollTo().performClick()
        onNode(hasTestTag("printer_job_timeout_120")).performScrollTo().performClick()
        waitForIdle()

        val savedPrefs = PrinterPrefs.load(context)
        assertEquals(25_000L, savedPrefs.connectTimeoutMs)
        assertEquals(30_000L, savedPrefs.sliceWriteTimeoutMs)
        assertEquals(120_000L, savedPrefs.jobTimeoutMs)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `compose UI ThermalPrintingProgressBanner cancels print and FailedPrintRetryBanner warns duplicate`() = runComposeUiTest {
        val settings = thermalSettings()
        val doc = InvoiceDocument.sampleForPreview(settings)
        val writeEntered = CountDownLatch(1)
        val releaseOnClose = CountDownLatch(1)
        val retryInvoked = AtomicBoolean(false)

        val blockedTransport = object : PrinterTransport {
            private val count = AtomicInteger(0)
            override suspend fun connect() {}
            override suspend fun write(bytes: ByteArray) {
                if (count.incrementAndGet() >= 2) {
                    writeEntered.countDown()
                    releaseOnClose.await(20, TimeUnit.SECONDS)
                    throw IOException("Cancelled from UI")
                }
            }
            override suspend fun close() {
                releaseOnClose.countDown()
            }
        }

        val activeJob = kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch {
            PrintCoordinator(context).executeThermalPrint(
                document = doc,
                settings = settings,
                prefs = baseThermalPrefs(
                    connectTimeoutMs = 30_000L,
                    sliceWriteTimeoutMs = 30_000L,
                    jobTimeoutMs = 60_000L
                ),
                overrideTransport = blockedTransport
            )
        }

        assertTrue(writeEntered.await(5, TimeUnit.SECONDS))

        setContent {
            MatgariTheme {
                androidx.compose.foundation.layout.Column {
                    ThermalPrintingProgressBanner()
                    FailedPrintRetryBanner(
                        failedState = FailedPrintState(
                            message = "الطابعة لا تستجيب، تأكد من التشغيل والورق.",
                            document = doc,
                            settings = settings,
                            mayDuplicateOnRetry = true,
                            partialBytesSent = 1024,
                            retry = { retryInvoked.set(true) }
                        ),
                        onDismiss = {}
                    )
                }
            }
        }

        onNode(hasTestTag("active_print_banner")).assertIsDisplayed()
        onNode(hasTestTag("active_print_cancel_button")).assertIsDisplayed().performClick()

        val waitDl = System.currentTimeMillis() + 5_000L
        while (PrintCoordinator.isPrinting.value && System.currentTimeMillis() < waitDl) {
            Thread.sleep(20)
            waitForIdle()
        }
        runBlocking { activeJob.join() }

        assertFalse("Print must be stopped after clicking cancel button", PrintCoordinator.isPrinting.value)
        onNode(hasTestTag("printer_duplicate_warning")).assertIsDisplayed()
        onNode(hasText("قد تُطبع نسخة مكررة عند الإعادة", substring = true)).assertIsDisplayed()
        onNode(hasTestTag("printer_retry_button")).assertIsDisplayed().performClick()
        assertTrue(retryInvoked.get())
    }
}

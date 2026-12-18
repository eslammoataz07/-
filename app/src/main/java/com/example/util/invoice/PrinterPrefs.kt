package com.example.util.invoice

import android.content.Context
import android.content.SharedPreferences
import java.lang.ref.WeakReference

enum class PrinterConnectionType(
    val code: String,
    val arabicLabel: String
) {
    SYSTEM("SYSTEM", "طابعة النظام"),
    BLUETOOTH("BLUETOOTH", "بلوتوث"),
    BLE("BLE", "بلوتوث BLE (تجريبي)"),
    WIFI("WIFI", "شبكة Wi-Fi"),
    USB("USB", "كابل USB OTG"),
    EXTERNAL_APP("EXTERNAL_APP", "تطبيق طباعة خارجي");

    val isDirectThermal: Boolean
        get() = this == BLUETOOTH || this == BLE || this == WIFI || this == USB

    companion object {
        fun fromCode(code: String?): PrinterConnectionType {
            if (code.isNullOrBlank()) return SYSTEM
            return entries.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) } ?: SYSTEM
        }
    }
}

data class PrinterPreferencesData(
    val connectionType: PrinterConnectionType = PrinterConnectionType.SYSTEM,
    val documentConnectionType: PrinterConnectionType = PrinterConnectionType.SYSTEM,
    val bluetoothAddress: String = "",
    val bluetoothName: String = "",
    val bleAddress: String = "",
    val bleName: String = "",
    val wifiHost: String = "",
    val wifiPort: Int = PrinterPrefs.DEFAULT_WIFI_PORT,
    val usbVendorId: Int = 0,
    val usbProductId: Int = 0,
    val usbDeviceName: String = "",
    val customDotsWidth: Int = 0, // 0 = auto (384 for 58mm, 576 for 80mm); otherwise 320..832
    val cutPaper: Boolean = true,
    val openCashDrawer: Boolean = false,
    val copies: Int = 1,
    val autoPrintAfterSale: Boolean = false,
    val sliceHeight: Int = EscPosEncoder.DEFAULT_SLICE_ROWS,
    val sliceDelayMs: Long = PrinterPrefs.DEFAULT_SLICE_DELAY_MS,
    val closeDrainDelayMs: Long = PrinterPrefs.defaultCloseDrainDelayMsFor(connectionType),
    val rasterCommandMode: RasterCommandMode = RasterCommandMode.GS_V_0,
    val connectTimeoutMs: Long = PrinterPrefs.DEFAULT_CONNECT_TIMEOUT_MS,
    val sliceWriteTimeoutMs: Long = PrinterPrefs.DEFAULT_SLICE_WRITE_TIMEOUT_MS,
    val jobTimeoutMs: Long = PrinterPrefs.DEFAULT_JOB_TIMEOUT_MS
) {
    /**
     * Returns true ONLY when the receipt printer slot is set to a direct thermal connection
     * (BLUETOOTH, BLE, WIFI, or USB) AND its required device/address parameters are present.
     */
    fun hasConfiguredDirectThermalPrinter(): Boolean {
        return when (connectionType) {
            PrinterConnectionType.BLUETOOTH -> bluetoothAddress.isNotBlank()
            PrinterConnectionType.BLE -> bleAddress.isNotBlank()
            PrinterConnectionType.WIFI -> wifiHost.isNotBlank() && wifiPort in 1..65535
            PrinterConnectionType.USB -> usbVendorId > 0 || usbProductId > 0 || usbDeviceName.isNotBlank()
            PrinterConnectionType.SYSTEM, PrinterConnectionType.EXTERNAL_APP -> false
        }
    }

    fun hasConfiguredDirectPrinter(): Boolean = hasConfiguredDirectThermalPrinter()

    fun resolvedDotsWidth(paperSizeCode: String?): Int {
        return EscPosEncoder.padWidthToMultipleOf8(
            EscPosEncoder.resolveDotsWidth(paperSizeCode, customDotsWidth)
        )
    }
}

object PrinterPrefs {
    const val PREFS_NAME = "matgari_printer_prefs"
    const val DEFAULT_WIFI_PORT = 9100
    const val DEFAULT_SLICE_DELAY_MS = 10L
    const val DEFAULT_BT_DRAIN_DELAY_MS = 600L
    const val DEFAULT_BLE_DRAIN_DELAY_MS = 600L
    const val DEFAULT_USB_DRAIN_DELAY_MS = 150L
    const val DEFAULT_WIFI_DRAIN_DELAY_MS = 0L

    const val DEFAULT_CONNECT_TIMEOUT_MS = 12_000L
    const val MIN_CONNECT_TIMEOUT_MS = 3_000L
    const val MAX_CONNECT_TIMEOUT_MS = 60_000L

    const val DEFAULT_SLICE_WRITE_TIMEOUT_MS = 15_000L
    const val MIN_SLICE_WRITE_TIMEOUT_MS = 3_000L
    const val MAX_SLICE_WRITE_TIMEOUT_MS = 60_000L

    const val DEFAULT_JOB_TIMEOUT_MS = 60_000L
    const val MIN_JOB_TIMEOUT_MS = 10_000L
    const val MAX_JOB_TIMEOUT_MS = 300_000L

    // Legacy key (kept synchronized with receipt printer slot)
    const val KEY_CONNECTION_TYPE = "connection_type"
    // Separate slots for Receipt Printer (Thermal) and Document Printer (A4/A5/A6)
    const val KEY_RECEIPT_CONNECTION_TYPE = "receipt_connection_type"
    const val KEY_DOCUMENT_CONNECTION_TYPE = "document_connection_type"
    const val KEY_MIGRATED_TO_SLOTS = "migrated_to_dual_printer_slots"

    private const val KEY_BT_ADDRESS = "bluetooth_address"
    private const val KEY_BT_NAME = "bluetooth_name"
    private const val KEY_BLE_ADDRESS = "ble_address"
    private const val KEY_BLE_NAME = "ble_name"
    private const val KEY_WIFI_HOST = "wifi_host"
    private const val KEY_WIFI_PORT = "wifi_port"
    private const val KEY_USB_VENDOR_ID = "usb_vendor_id"
    private const val KEY_USB_PRODUCT_ID = "usb_product_id"
    private const val KEY_USB_DEVICE_NAME = "usb_device_name"
    private const val KEY_CUSTOM_DOTS_WIDTH = "custom_dots_width"
    private const val KEY_CUT_PAPER = "cut_paper"
    private const val KEY_OPEN_CASH_DRAWER = "open_cash_drawer"
    private const val KEY_COPIES = "copies"
    private const val KEY_AUTO_PRINT_AFTER_SALE = "auto_print_after_sale"
    private const val KEY_SLICE_HEIGHT = "slice_height"
    private const val KEY_SLICE_DELAY_MS = "slice_delay_ms"
    private const val KEY_CLOSE_DRAIN_DELAY_MS = "close_drain_delay_ms"
    private const val KEY_RASTER_COMMAND_MODE = "raster_command_mode"
    private const val KEY_CONNECT_TIMEOUT_MS = "connect_timeout_ms"
    private const val KEY_SLICE_WRITE_TIMEOUT_MS = "slice_write_timeout_ms"
    private const val KEY_JOB_TIMEOUT_MS = "job_timeout_ms"

    fun defaultCloseDrainDelayMsFor(type: PrinterConnectionType): Long {
        return when (type) {
            PrinterConnectionType.BLUETOOTH -> DEFAULT_BT_DRAIN_DELAY_MS
            PrinterConnectionType.BLE -> DEFAULT_BLE_DRAIN_DELAY_MS
            PrinterConnectionType.USB -> DEFAULT_USB_DRAIN_DELAY_MS
            PrinterConnectionType.WIFI,
            PrinterConnectionType.SYSTEM,
            PrinterConnectionType.EXTERNAL_APP -> DEFAULT_WIFI_DRAIN_DELAY_MS
        }
    }

    @Volatile
    private var cachedAppContextRef: WeakReference<Context>? = null

    @Volatile
    private var cachedSp: SharedPreferences? = null

    private fun prefs(context: Context): SharedPreferences {
        val appCtx = context.applicationContext ?: context
        val existingSp = cachedSp
        if (existingSp != null && cachedAppContextRef?.get() === appCtx) return existingSp
        return appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also {
            cachedAppContextRef = WeakReference(appCtx)
            cachedSp = it
        }
    }

    fun init(context: Context) {
        prefs(context)
    }

    /**
     * Automatically migrates legacy single-printer settings (`connection_type`) into the
     * receipt printer slot (`receipt_connection_type`) and initializes `document_connection_type`
     * to `SYSTEM` if not yet present.
     */
    private fun migrateLegacyIfNeeded(sp: SharedPreferences) {
        val hasReceiptSlot = sp.contains(KEY_RECEIPT_CONNECTION_TYPE)
        val hasLegacy = sp.contains(KEY_CONNECTION_TYPE)
        if (!hasReceiptSlot && hasLegacy) {
            val legacyConn = sp.getString(KEY_CONNECTION_TYPE, PrinterConnectionType.SYSTEM.code)
                ?: PrinterConnectionType.SYSTEM.code
            val editor = sp.edit()
                .putString(KEY_RECEIPT_CONNECTION_TYPE, legacyConn)
                .putBoolean(KEY_MIGRATED_TO_SLOTS, true)
            if (!sp.contains(KEY_DOCUMENT_CONNECTION_TYPE)) {
                editor.putString(KEY_DOCUMENT_CONNECTION_TYPE, PrinterConnectionType.SYSTEM.code)
            }
            editor.apply()
        }
    }

    fun load(context: Context): PrinterPreferencesData {
        val sp = prefs(context)
        migrateLegacyIfNeeded(sp)

        val rawCustomWidth = sp.getInt(KEY_CUSTOM_DOTS_WIDTH, 0)
        val normalizedCustomWidth = if (rawCustomWidth <= 0) {
            0
        } else {
            rawCustomWidth.coerceIn(EscPosEncoder.MIN_DOTS_WIDTH, EscPosEncoder.MAX_DOTS_WIDTH)
        }

        val receiptConnCode = sp.getString(KEY_RECEIPT_CONNECTION_TYPE, null)
            ?: sp.getString(KEY_CONNECTION_TYPE, PrinterConnectionType.SYSTEM.code)
        val receiptConnType = PrinterConnectionType.fromCode(receiptConnCode)

        val docConnRaw = PrinterConnectionType.fromCode(
            sp.getString(KEY_DOCUMENT_CONNECTION_TYPE, PrinterConnectionType.SYSTEM.code)
        )
        val docConnType = if (docConnRaw == PrinterConnectionType.EXTERNAL_APP) {
            PrinterConnectionType.EXTERNAL_APP
        } else {
            PrinterConnectionType.SYSTEM
        }

        val defaultDrain = defaultCloseDrainDelayMsFor(receiptConnType)
        val drainDelay = if (sp.contains(KEY_CLOSE_DRAIN_DELAY_MS)) {
            sp.getLong(KEY_CLOSE_DRAIN_DELAY_MS, defaultDrain).coerceIn(0L, 5000L)
        } else {
            defaultDrain
        }

        val rasterModeCode = sp.getString(KEY_RASTER_COMMAND_MODE, RasterCommandMode.GS_V_0.name)
        val rasterMode = try {
            if (rasterModeCode != null) RasterCommandMode.valueOf(rasterModeCode) else RasterCommandMode.GS_V_0
        } catch (_: Exception) {
            RasterCommandMode.GS_V_0
        }

        val connectTimeout = sp.getLong(KEY_CONNECT_TIMEOUT_MS, DEFAULT_CONNECT_TIMEOUT_MS)
            .coerceIn(MIN_CONNECT_TIMEOUT_MS, MAX_CONNECT_TIMEOUT_MS)
        val sliceWriteTimeout = sp.getLong(KEY_SLICE_WRITE_TIMEOUT_MS, DEFAULT_SLICE_WRITE_TIMEOUT_MS)
            .coerceIn(MIN_SLICE_WRITE_TIMEOUT_MS, MAX_SLICE_WRITE_TIMEOUT_MS)
        val jobTimeout = sp.getLong(KEY_JOB_TIMEOUT_MS, DEFAULT_JOB_TIMEOUT_MS)
            .coerceIn(MIN_JOB_TIMEOUT_MS, MAX_JOB_TIMEOUT_MS)

        return PrinterPreferencesData(
            connectionType = receiptConnType,
            documentConnectionType = docConnType,
            bluetoothAddress = sp.getString(KEY_BT_ADDRESS, "").orEmpty().trim(),
            bluetoothName = sp.getString(KEY_BT_NAME, "").orEmpty().trim(),
            bleAddress = sp.getString(KEY_BLE_ADDRESS, "").orEmpty().trim(),
            bleName = sp.getString(KEY_BLE_NAME, "").orEmpty().trim(),
            wifiHost = sp.getString(KEY_WIFI_HOST, "").orEmpty().trim(),
            wifiPort = sp.getInt(KEY_WIFI_PORT, DEFAULT_WIFI_PORT).coerceIn(1, 65535),
            usbVendorId = sp.getInt(KEY_USB_VENDOR_ID, 0),
            usbProductId = sp.getInt(KEY_USB_PRODUCT_ID, 0),
            usbDeviceName = sp.getString(KEY_USB_DEVICE_NAME, "").orEmpty().trim(),
            customDotsWidth = normalizedCustomWidth,
            cutPaper = sp.getBoolean(KEY_CUT_PAPER, true),
            openCashDrawer = sp.getBoolean(KEY_OPEN_CASH_DRAWER, false),
            copies = sp.getInt(KEY_COPIES, 1).coerceIn(1, 5),
            autoPrintAfterSale = sp.getBoolean(KEY_AUTO_PRINT_AFTER_SALE, false),
            sliceHeight = sp.getInt(KEY_SLICE_HEIGHT, EscPosEncoder.DEFAULT_SLICE_ROWS).coerceIn(32, 512),
            sliceDelayMs = sp.getLong(KEY_SLICE_DELAY_MS, DEFAULT_SLICE_DELAY_MS).coerceIn(0L, 200L),
            closeDrainDelayMs = drainDelay,
            rasterCommandMode = rasterMode,
            connectTimeoutMs = connectTimeout,
            sliceWriteTimeoutMs = sliceWriteTimeout,
            jobTimeoutMs = jobTimeout
        )
    }

    fun save(context: Context, data: PrinterPreferencesData) {
        val normalizedCustomWidth = if (data.customDotsWidth <= 0) {
            0
        } else {
            data.customDotsWidth.coerceIn(EscPosEncoder.MIN_DOTS_WIDTH, EscPosEncoder.MAX_DOTS_WIDTH)
        }
        val normalizedDocConn = if (data.documentConnectionType == PrinterConnectionType.EXTERNAL_APP) {
            PrinterConnectionType.EXTERNAL_APP
        } else {
            PrinterConnectionType.SYSTEM
        }
        prefs(context).edit()
            .putString(KEY_CONNECTION_TYPE, data.connectionType.code)
            .putString(KEY_RECEIPT_CONNECTION_TYPE, data.connectionType.code)
            .putString(KEY_DOCUMENT_CONNECTION_TYPE, normalizedDocConn.code)
            .putBoolean(KEY_MIGRATED_TO_SLOTS, true)
            .putString(KEY_BT_ADDRESS, data.bluetoothAddress.trim())
            .putString(KEY_BT_NAME, data.bluetoothName.trim())
            .putString(KEY_BLE_ADDRESS, data.bleAddress.trim())
            .putString(KEY_BLE_NAME, data.bleName.trim())
            .putString(KEY_WIFI_HOST, data.wifiHost.trim())
            .putInt(KEY_WIFI_PORT, data.wifiPort.coerceIn(1, 65535))
            .putInt(KEY_USB_VENDOR_ID, data.usbVendorId)
            .putInt(KEY_USB_PRODUCT_ID, data.usbProductId)
            .putString(KEY_USB_DEVICE_NAME, data.usbDeviceName.trim())
            .putInt(KEY_CUSTOM_DOTS_WIDTH, normalizedCustomWidth)
            .putBoolean(KEY_CUT_PAPER, data.cutPaper)
            .putBoolean(KEY_OPEN_CASH_DRAWER, data.openCashDrawer)
            .putInt(KEY_COPIES, data.copies.coerceIn(1, 5))
            .putBoolean(KEY_AUTO_PRINT_AFTER_SALE, data.autoPrintAfterSale)
            .putInt(KEY_SLICE_HEIGHT, data.sliceHeight.coerceIn(32, 512))
            .putLong(KEY_SLICE_DELAY_MS, data.sliceDelayMs.coerceIn(0L, 200L))
            .putLong(KEY_CLOSE_DRAIN_DELAY_MS, data.closeDrainDelayMs.coerceIn(0L, 5000L))
            .putString(KEY_RASTER_COMMAND_MODE, data.rasterCommandMode.name)
            .putLong(
                KEY_CONNECT_TIMEOUT_MS,
                data.connectTimeoutMs.coerceIn(MIN_CONNECT_TIMEOUT_MS, MAX_CONNECT_TIMEOUT_MS)
            )
            .putLong(
                KEY_SLICE_WRITE_TIMEOUT_MS,
                data.sliceWriteTimeoutMs.coerceIn(MIN_SLICE_WRITE_TIMEOUT_MS, MAX_SLICE_WRITE_TIMEOUT_MS)
            )
            .putLong(
                KEY_JOB_TIMEOUT_MS,
                data.jobTimeoutMs.coerceIn(MIN_JOB_TIMEOUT_MS, MAX_JOB_TIMEOUT_MS)
            )
            .apply()
    }

    fun update(
        context: Context,
        transform: (PrinterPreferencesData) -> PrinterPreferencesData
    ): PrinterPreferencesData {
        val before = load(context)
        val transformed = transform(before)
        // If connectionType changed and closeDrainDelayMs wasn't explicitly changed from before's default,
        // update closeDrainDelayMs to the new connectionType's default.
        val updated = if (transformed.connectionType != before.connectionType &&
            transformed.closeDrainDelayMs == before.closeDrainDelayMs &&
            before.closeDrainDelayMs == defaultCloseDrainDelayMsFor(before.connectionType)
        ) {
            transformed.copy(closeDrainDelayMs = defaultCloseDrainDelayMsFor(transformed.connectionType))
        } else {
            transformed
        }
        save(context, updated)
        return load(context)
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }

    fun clearIfInitialized() {
        cachedSp?.edit()?.clear()?.apply()
    }
}

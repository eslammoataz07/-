package com.example.util.invoice

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.OutputStream
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

interface PrinterTransport {
    suspend fun connect()
    suspend fun write(bytes: ByteArray)
    suspend fun close()
}

sealed class PrinterTransportException(
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

class NoPrinterSelectedException(
    message: String = "لا توجد طابعة مختارة. يرجى اختيار الطابعة من إعدادات الطباعة."
) : PrinterTransportException(message)

class BluetoothDisabledException(
    message: String = "البلوتوث مغلق. يرجى تشغيل البلوتوث والمحاولة مرة أخرى."
) : PrinterTransportException(message)

class PrinterPermissionDeniedException(
    message: String = "تم رفض صلاحية الاتصال بالطابعة. يرجى منح الصلاحية المطلوبة."
) : PrinterTransportException(message)

class PrinterConnectionTimeoutException(
    message: String = "تعذر الاتصال بالطابعة أو انتهت المهلة. تأكد من تشغيل الطابعة وعنوانها.",
    cause: Throwable? = null
) : PrinterTransportException(message, cause)

class PrinterDisconnectedException(
    message: String = "الطابعة غير متصلة أو غير موجودة. تحقق من تشغيل الطابعة وتوصيلها.",
    cause: Throwable? = null
) : PrinterTransportException(message, cause)

class PrinterWriteException(
    message: String = "خطأ أثناء الإرسال إلى الطابعة. تحقق من وجود الورق وإغلاق غطاء الطابعة.",
    cause: Throwable? = null,
    val partialBytesSent: Int = 0
) : PrinterTransportException(message, cause)

class PrinterCancelledException(
    message: String = "تم إلغاء الطباعة."
) : PrinterTransportException(message)

class ThermalInvoiceTooLongException(
    message: String = "الفاتورة طويلة جداً للطباعة الحرارية المباشرة. يُرجى طباعتها بصيغة PDF أو تقسيمها."
) : PrinterTransportException(message)

data class PairedBluetoothPrinterInfo(
    val name: String,
    val address: String
)

data class BlePrinterDeviceInfo(
    val name: String,
    val address: String,
    val rssi: Int = 0
)

data class DiscoveredNsdPrinter(
    val name: String,
    val host: String,
    val port: Int,
    val serviceType: String
)

data class UsbPrinterDeviceInfo(
    val deviceName: String,
    val label: String,
    val vendorId: Int,
    val productId: Int,
    val isPrinterClass: Boolean,
    val hasPermission: Boolean
)

/**
 * Classic Bluetooth SPP transport (UUID 00001101-0000-1000-8000-00805F9B34FB).
 * Uses bondedDevices only (no discovery/scanning and no location permissions).
 */
class BluetoothTransport(
    private val context: Context,
    private val macAddress: String,
    private val connectTimeoutMs: Long = PrinterPrefs.DEFAULT_CONNECT_TIMEOUT_MS,
    private val writeTimeoutMs: Long = PrinterPrefs.DEFAULT_SLICE_WRITE_TIMEOUT_MS
) : PrinterTransport {

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val WRITE_CHUNK_BYTES = 4096

        fun hasBluetoothConnectPermission(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_CONNECT
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }

        internal fun getAdapter(context: Context): BluetoothAdapter? {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            return manager?.adapter ?: @Suppress("DEPRECATION") BluetoothAdapter.getDefaultAdapter()
        }

        fun isBluetoothSupported(context: Context): Boolean = getAdapter(context) != null

        fun isBluetoothEnabled(context: Context): Boolean {
            return try {
                getAdapter(context)?.isEnabled == true
            } catch (_: SecurityException) {
                false
            }
        }

        @SuppressLint("MissingPermission")
        fun getPairedDevices(context: Context): Result<List<PairedBluetoothPrinterInfo>> {
            if (!hasBluetoothConnectPermission(context)) {
                return Result.failure(PrinterPermissionDeniedException("يرجى منح صلاحية البلوتوث لعرض الطابعات المقترنة."))
            }
            val adapter = getAdapter(context)
                ?: return Result.failure(PrinterDisconnectedException("هذا الجهاز لا يدعم البلوتوث."))
            if (!adapter.isEnabled) {
                return Result.failure(BluetoothDisabledException())
            }
            return try {
                val bonded: Set<BluetoothDevice> = adapter.bondedDevices ?: emptySet()
                val list = bonded.map { dev ->
                    PairedBluetoothPrinterInfo(
                        name = dev.name?.takeIf { it.isNotBlank() } ?: "طابعة بلوتوث (${dev.address})",
                        address = dev.address
                    )
                }.sortedBy { it.name }
                Result.success(list)
            } catch (se: SecurityException) {
                Result.failure(PrinterPermissionDeniedException("تم رفض صلاحية البلوتوث: ${se.message}"))
            } catch (e: Exception) {
                Result.failure(PrinterDisconnectedException("تعذر قراءة أجهزة البلوتوث المقترنة."))
            }
        }
    }

    @Volatile
    private var closed = false

    @Volatile
    private var pendingSocket: BluetoothSocket? = null

    @Volatile
    private var socket: BluetoothSocket? = null

    @Volatile
    private var outputStream: OutputStream? = null

    @SuppressLint("MissingPermission")
    override suspend fun connect() = withContext(Dispatchers.IO) {
        if (closed) throw PrinterCancelledException()
        val cleanAddress = macAddress.trim()
        if (cleanAddress.isBlank()) {
            throw NoPrinterSelectedException("لم يتم اختيار طابعة بلوتوث. يرجى اختيار طابعة مقترنة.")
        }
        if (!hasBluetoothConnectPermission(context)) {
            throw PrinterPermissionDeniedException("تم رفض صلاحية الاتصال عبر البلوتوث (BLUETOOTH_CONNECT).")
        }
        val adapter = getAdapter(context)
            ?: throw PrinterDisconnectedException("البلوتوث غير مدعوم على هذا الجهاز.")
        if (!adapter.isEnabled) {
            throw BluetoothDisabledException()
        }

        val targetDevice = try {
            adapter.bondedDevices?.firstOrNull { it.address.equals(cleanAddress, ignoreCase = true) }
                ?: adapter.getRemoteDevice(cleanAddress)
        } catch (se: SecurityException) {
            throw PrinterPermissionDeniedException("تم رفض صلاحية الوصول لأجهزة البلوتوث.")
        } catch (iae: IllegalArgumentException) {
            throw NoPrinterSelectedException("عنوان طابعة البلوتوث غير صالح ($cleanAddress).")
        } ?: throw PrinterDisconnectedException("طابعة البلوتوث المختارة غير مقترنة بالجهاز.")

        try {
            adapter.cancelDiscovery()
        } catch (_: Throwable) {
        }

        var connectedSocket: BluetoothSocket? = null
        var primarySocket: BluetoothSocket? = null
        try {
            if (closed) throw PrinterCancelledException()
            primarySocket = targetDevice.createRfcommSocketToServiceRecord(SPP_UUID)
            pendingSocket = primarySocket
            primarySocket.connect()
            connectedSocket = primarySocket
        } catch (primaryErr: Exception) {
            try {
                primarySocket?.close()
            } catch (_: Throwable) {
            }
            if (closed) {
                throw PrinterCancelledException()
            }
            try {
                // Reflection fallback createRfcommSocket(1) for thermal printers with non-standard SDP tables
                val fallbackMethod = targetDevice.javaClass.getMethod(
                    "createRfcommSocket",
                    Int::class.javaPrimitiveType
                )
                val fallbackSocket = fallbackMethod.invoke(targetDevice, 1) as BluetoothSocket
                pendingSocket = fallbackSocket
                try {
                    if (closed) throw PrinterCancelledException()
                    fallbackSocket.connect()
                    connectedSocket = fallbackSocket
                } catch (fallbackErr: Exception) {
                    try {
                        fallbackSocket.close()
                    } catch (_: Throwable) {
                    }
                    if (closed) throw PrinterCancelledException()
                    throw PrinterConnectionTimeoutException(
                        "تعذر الاتصال بطابعة البلوتوث. تأكد من تشغيل الطابعة وأنها في وضع SPP وليست BLE فقط.",
                        fallbackErr
                    )
                }
            } catch (e: PrinterTransportException) {
                throw e
            } catch (e: SecurityException) {
                throw PrinterPermissionDeniedException("تم رفض صلاحية الاتصال بطابعة البلوتوث.")
            } catch (e: Exception) {
                if (closed) throw PrinterCancelledException()
                throw PrinterConnectionTimeoutException(
                    "تعذر الاتصال بطابعة البلوتوث. تأكد من تشغيل الطابعة وقربها من الجهاز.",
                    primaryErr
                )
            }
        } finally {
            pendingSocket = null
        }

        if (closed) {
            try {
                connectedSocket?.close()
            } catch (_: Throwable) {
            }
            throw PrinterCancelledException()
        }

        socket = connectedSocket
        outputStream = try {
            connectedSocket?.outputStream
        } catch (e: IOException) {
            close()
            throw PrinterDisconnectedException("تعذر فتح قناة الإرسال لطابعة البلوتوث.", e)
        }
    }

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        if (closed) throw PrinterWriteException("تم إلغاء أو إغلاق اتصال طابعة البلوتوث.", partialBytesSent = 0)
        val out = outputStream ?: throw PrinterDisconnectedException("طابعة البلوتوث غير متصلة.")
        var offset = 0
        try {
            while (offset < bytes.size) {
                if (closed) {
                    throw PrinterWriteException(
                        "انقطع الاتصال بطابعة البلوتوث أثناء الطباعة أو تم الإلغاء.",
                        partialBytesSent = offset
                    )
                }
                val len = min(WRITE_CHUNK_BYTES, bytes.size - offset)
                out.write(bytes, offset, len)
                offset += len
            }
            out.flush()
        } catch (e: PrinterTransportException) {
            throw e
        } catch (e: IOException) {
            throw PrinterWriteException(
                "انقطع الاتصال بطابعة البلوتوث أثناء الطباعة أو نفد الورق.",
                cause = e,
                partialBytesSent = offset
            )
        }
    }

    override suspend fun close() = withContext(Dispatchers.IO) {
        closed = true
        try {
            pendingSocket?.close()
        } catch (_: Throwable) {
        }
        try {
            outputStream?.flush()
        } catch (_: Throwable) {
        }
        try {
            outputStream?.close()
        } catch (_: Throwable) {
        }
        try {
            socket?.close()
        } catch (_: Throwable) {
        }
        pendingSocket = null
        outputStream = null
        socket = null
    }
}

/**
 * Experimental BLE (Bluetooth Low Energy) GATT transport for thermal printers.
 * - Scans for 8s via BluetoothLeScanner
 * - Requests MTU 247 (fallback 23), splits payload into (MTU - 3) chunks
 * - Selects preferred thermal printer writable characteristic UUIDs or first writable characteristic
 * - Sends chunks sequentially awaiting onCharacteristicWrite (or 15ms delay for WRITE_NO_RESPONSE)
 */
class BleTransport(
    private val context: Context,
    private val macAddress: String,
    private val connectTimeoutMs: Long = PrinterPrefs.DEFAULT_CONNECT_TIMEOUT_MS,
    private val writeTimeoutMs: Long = PrinterPrefs.DEFAULT_SLICE_WRITE_TIMEOUT_MS
) : PrinterTransport {

    companion object {
        const val DEFAULT_SCAN_DURATION_MS = 8000L
        const val REQUESTED_MTU = 247
        const val FALLBACK_MTU = 23
        const val WRITE_NO_RESPONSE_DELAY_MS = 15L
        private const val CONNECT_TIMEOUT_MS = 10000L
        private const val WRITE_ACK_TIMEOUT_MS = 5000L

        val PREFERRED_CHARACTERISTIC_UUIDS: List<UUID> = listOf(
            UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("49535343-8841-43f4-a8d4-ecbe34729bb3"),
            UUID.fromString("00002af1-0000-1000-8000-00805f9b34fb")
        )

        fun requiredPermissions(): Array<String> {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                arrayOf(
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT
                )
            } else {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }

        fun hasBlePermissions(context: Context): Boolean {
            return requiredPermissions().all { perm ->
                ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
            }
        }

        /**
         * Pure helper for selecting the best writable characteristic UUID from a list of (UUID, properties) pairs.
         */
        fun selectPreferredWritableUuid(candidates: List<Pair<UUID, Int>>): UUID? {
            val writableMask = BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
            val writableCandidates = candidates.filter { (_, props) -> (props and writableMask) != 0 }
            if (writableCandidates.isEmpty()) return null

            for (preferred in PREFERRED_CHARACTERISTIC_UUIDS) {
                val match = writableCandidates.firstOrNull { (uuid, _) -> uuid == preferred }
                if (match != null) return match.first
            }
            return writableCandidates.first().first
        }

        @SuppressLint("MissingPermission")
        suspend fun scanBleDevices(
            context: Context,
            durationMs: Long = DEFAULT_SCAN_DURATION_MS
        ): Result<List<BlePrinterDeviceInfo>> = withContext(Dispatchers.IO) {
            if (!hasBlePermissions(context)) {
                return@withContext Result.failure(
                    PrinterPermissionDeniedException("يرجى منح صلاحية فحص البلوتوث منخفض الطاقة (BLE).")
                )
            }
            val adapter = BluetoothTransport.getAdapter(context)
                ?: return@withContext Result.failure(
                    PrinterDisconnectedException("هذا الجهاز لا يدعم البلوتوث.")
                )
            if (!adapter.isEnabled) {
                return@withContext Result.failure(BluetoothDisabledException())
            }
            val scanner = try {
                adapter.bluetoothLeScanner
            } catch (se: SecurityException) {
                return@withContext Result.failure(PrinterPermissionDeniedException("تم رفض صلاحية فحص BLE."))
            } ?: return@withContext Result.failure(
                PrinterDisconnectedException("ماسح BLE غير متاح على هذا الجهاز.")
            )

            val discovered = ConcurrentHashMap<String, BlePrinterDeviceInfo>()
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult?) {
                    val dev = result?.device ?: return
                    val addr = dev.address ?: return
                    val name = try {
                        dev.name?.takeIf { it.isNotBlank() }
                            ?: result.scanRecord?.deviceName?.takeIf { it.isNotBlank() }
                            ?: "جهاز BLE ($addr)"
                    } catch (_: SecurityException) {
                        "جهاز BLE ($addr)"
                    }
                    discovered[addr] = BlePrinterDeviceInfo(
                        name = name,
                        address = addr,
                        rssi = result.rssi
                    )
                }

                override fun onBatchScanResults(results: MutableList<ScanResult>?) {
                    results?.forEach { onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, it) }
                }
            }

            try {
                val settings = ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build()
                scanner.startScan(null, settings, callback)
                delay(durationMs.coerceIn(500L, 15000L))
            } catch (se: SecurityException) {
                return@withContext Result.failure(PrinterPermissionDeniedException("تم رفض صلاحية فحص BLE."))
            } catch (e: Exception) {
                return@withContext Result.failure(PrinterDisconnectedException("تعذر بدء فحص أجهزة BLE: ${e.message}"))
            } finally {
                try {
                    scanner.stopScan(callback)
                } catch (_: Throwable) {
                }
            }

            Result.success(discovered.values.sortedBy { it.name })
        }
    }

    @Volatile
    private var closed = false

    private var gatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var negotiatedMtu: Int = FALLBACK_MTU

    @Volatile
    private var connectDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var servicesDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var mtuDeferred: CompletableDeferred<Int>? = null

    @Volatile
    private var writeAckDeferred: CompletableDeferred<Int>? = null

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connectDeferred?.complete(true)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connectDeferred?.complete(false)
                servicesDeferred?.complete(false)
                writeAckDeferred?.completeExceptionally(
                    PrinterDisconnectedException("انقطع اتصال BLE بالطابعة.")
                )
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            servicesDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && mtu >= FALLBACK_MTU) {
                mtuDeferred?.complete(mtu)
            } else {
                mtuDeferred?.complete(FALLBACK_MTU)
            }
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            writeAckDeferred?.complete(status)
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun connect() = withContext(Dispatchers.IO) {
        if (closed) throw PrinterCancelledException()
        val cleanAddress = macAddress.trim()
        if (cleanAddress.isBlank()) {
            throw NoPrinterSelectedException("لم يتم اختيار طابعة BLE. يرجى البحث عن طابعة BLE واختيارها.")
        }
        if (!BluetoothTransport.hasBluetoothConnectPermission(context)) {
            throw PrinterPermissionDeniedException("تم رفض صلاحية الاتصال عبر البلوتوث (BLUETOOTH_CONNECT).")
        }
        val adapter = BluetoothTransport.getAdapter(context)
            ?: throw PrinterDisconnectedException("البلوتوث غير مدعوم على هذا الجهاز.")
        if (!adapter.isEnabled) {
            throw BluetoothDisabledException()
        }

        val device = try {
            adapter.getRemoteDevice(cleanAddress)
        } catch (e: IllegalArgumentException) {
            throw NoPrinterSelectedException("عنوان طابعة BLE غير صالح ($cleanAddress).")
        }

        val connDef = CompletableDeferred<Boolean>()
        val srvDef = CompletableDeferred<Boolean>()
        val mtuDef = CompletableDeferred<Int>()
        connectDeferred = connDef
        servicesDeferred = srvDef
        mtuDeferred = mtuDef

        val bluetoothGatt = try {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (se: SecurityException) {
            throw PrinterPermissionDeniedException("تم رفض صلاحية الاتصال بطابعة BLE.")
        } ?: throw PrinterDisconnectedException("تعذر فتح اتصال GATT مع طابعة BLE.")

        gatt = bluetoothGatt

        val effConnectTimeout = connectTimeoutMs.coerceIn(1000L, 60_000L)
        val connected = withTimeoutOrNull(effConnectTimeout) { connDef.await() } ?: false
        if (closed) {
            close()
            throw PrinterCancelledException()
        }
        if (!connected) {
            close()
            throw PrinterConnectionTimeoutException("انتهت مهلة الاتصال بطابعة BLE ($cleanAddress). الطابعة لا تستجيب، تأكد من التشغيل.")
        }

        // Request MTU 247 (fallback 23)
        negotiatedMtu = try {
            if (bluetoothGatt.requestMtu(REQUESTED_MTU)) {
                (withTimeoutOrNull(2500L) { mtuDef.await() } ?: FALLBACK_MTU).coerceAtLeast(FALLBACK_MTU)
            } else {
                FALLBACK_MTU
            }
        } catch (_: Throwable) {
            FALLBACK_MTU
        }

        val discovered = try {
            if (bluetoothGatt.discoverServices()) {
                withTimeoutOrNull(effConnectTimeout) { srvDef.await() } ?: false
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }

        if (closed) {
            close()
            throw PrinterCancelledException()
        }
        if (!discovered) {
            close()
            throw PrinterDisconnectedException("تعذر اكتشاف خدمات GATT في طابعة BLE.")
        }

        val allCharacteristics = bluetoothGatt.services.orEmpty().flatMap { service ->
            service.characteristics.orEmpty()
        }
        val pairs = allCharacteristics.map { it.uuid to it.properties }
        val chosenUuid = selectPreferredWritableUuid(pairs)
            ?: run {
                close()
                throw PrinterDisconnectedException("لا توجد خاصية كتابة (WRITE) مدعومة في طابعة BLE.")
            }

        writeCharacteristic = allCharacteristics.firstOrNull {
            it.uuid == chosenUuid &&
                ((it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0)
        } ?: run {
            close()
            throw PrinterDisconnectedException("تعذر تهيئة قناة الكتابة لطابعة BLE.")
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        if (closed) throw PrinterWriteException("تم إلغاء أو إغلاق اتصال BLE.", partialBytesSent = 0)
        val activeGatt = gatt ?: throw PrinterDisconnectedException("طابعة BLE غير متصلة.")
        val characteristic = writeCharacteristic ?: throw PrinterDisconnectedException("قناة كتابة BLE غير مهيأة.")

        val props = characteristic.properties
        val supportsWriteWithResponse = (props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
        val useWriteNoResponse = !supportsWriteWithResponse &&
            ((props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0)
        val effWriteAckTimeout = writeTimeoutMs.coerceIn(1000L, 60_000L)

        val packets = EscPosEncoder.splitBlePackets(bytes, negotiatedMtu)
        var sentInCall = 0
        for (packet in packets) {
            if (closed) {
                throw PrinterWriteException("انقطع اتصال BLE أو تم الإلغاء.", partialBytesSent = sentInCall)
            }
            val ackDef = CompletableDeferred<Int>()
            writeAckDeferred = ackDef

            val started = try {
                characteristic.writeType = if (useWriteNoResponse) {
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                } else {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                }
                @Suppress("DEPRECATION")
                characteristic.value = packet
                @Suppress("DEPRECATION")
                activeGatt.writeCharacteristic(characteristic)
            } catch (se: SecurityException) {
                throw PrinterPermissionDeniedException("تم رفض صلاحية الإرسال عبر BLE.")
            } catch (t: Throwable) {
                throw PrinterWriteException("تعذر إرسال حزمة البيانات عبر BLE.", cause = t, partialBytesSent = sentInCall)
            }

            if (!started) {
                throw PrinterWriteException(
                    "رفضت طابعة BLE استقبال البيانات. تحقق من قرب الطابعة والورق.",
                    partialBytesSent = sentInCall
                )
            }

            if (useWriteNoResponse) {
                delay(WRITE_NO_RESPONSE_DELAY_MS)
                sentInCall += packet.size
            } else {
                val status = try {
                    withTimeoutOrNull(effWriteAckTimeout) { ackDef.await() }
                } catch (t: Throwable) {
                    throw PrinterWriteException(
                        "انقطع اتصال BLE أثناء انتظار تأكيد الطباعة.",
                        cause = t,
                        partialBytesSent = sentInCall
                    )
                }
                if (status == null) {
                    throw PrinterWriteException(
                        "انتهت مهلة تأكيد الكتابة من طابعة BLE. الطابعة لا تستجيب، تأكد من التشغيل والورق.",
                        partialBytesSent = sentInCall
                    )
                }
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    throw PrinterWriteException(
                        "فشلت كتابة حزمة BLE (رمز الحالة: $status).",
                        partialBytesSent = sentInCall
                    )
                }
                sentInCall += packet.size
            }
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun close() = withContext(Dispatchers.IO) {
        closed = true
        connectDeferred?.complete(false)
        servicesDeferred?.complete(false)
        mtuDeferred?.complete(FALLBACK_MTU)
        writeAckDeferred?.completeExceptionally(PrinterCancelledException())
        try {
            gatt?.disconnect()
        } catch (_: Throwable) {
        }
        try {
            gatt?.close()
        } catch (_: Throwable) {
        }
        writeCharacteristic = null
        gatt = null
    }
}

/**
 * Raw TCP Socket transport over Wi-Fi / LAN (default port 9100).
 */
class NetworkTransport(
    private val host: String,
    private val port: Int = PrinterPrefs.DEFAULT_WIFI_PORT,
    private val connectTimeoutMs: Int = PrinterPrefs.DEFAULT_CONNECT_TIMEOUT_MS.toInt(),
    private val writeTimeoutMs: Int = PrinterPrefs.DEFAULT_SLICE_WRITE_TIMEOUT_MS.toInt()
) : PrinterTransport {

    @Volatile
    private var closed = false

    @Volatile
    private var pendingSocket: Socket? = null

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var outputStream: OutputStream? = null

    override suspend fun connect() = withContext(Dispatchers.IO) {
        if (closed) throw PrinterCancelledException()
        val cleanHost = host.trim()
        if (cleanHost.isBlank()) {
            throw NoPrinterSelectedException("يرجى إدخال عنوان IP لطابعة الشبكة (Wi-Fi).")
        }
        if (port !in 1..65535) {
            throw NoPrinterSelectedException("رقم منفذ الشبكة غير صالح ($port).")
        }

        val s = Socket()
        pendingSocket = s
        try {
            val safeConnectMs = connectTimeoutMs.coerceIn(1000, 60_000)
            val safeWriteMs = writeTimeoutMs.coerceIn(1000, 120_000)
            s.soTimeout = safeWriteMs
            s.connect(InetSocketAddress(cleanHost, port), safeConnectMs)
            if (closed) {
                try {
                    s.close()
                } catch (_: Throwable) {
                }
                throw PrinterCancelledException()
            }
            socket = s
            outputStream = s.getOutputStream()
        } catch (e: PrinterTransportException) {
            close()
            throw e
        } catch (e: SocketTimeoutException) {
            close()
            throw PrinterConnectionTimeoutException(
                "انتهت مهلة الاتصال بطابعة الشبكة ($cleanHost:$port). الطابعة لا تستجيب، تأكد من التشغيل والورق واتصال Wi-Fi.",
                e
            )
        } catch (e: ConnectException) {
            close()
            throw PrinterConnectionTimeoutException(
                "تم رفض الاتصال بطابعة الشبكة ($cleanHost:$port). تحقق من عنوان IP والمنفذ.",
                e
            )
        } catch (e: IOException) {
            close()
            if (closed) throw PrinterCancelledException()
            throw PrinterConnectionTimeoutException(
                "تعذر الوصول إلى طابعة الشبكة ($cleanHost:$port). تحقق من اتصال Wi-Fi.",
                e
            )
        } finally {
            pendingSocket = null
        }
    }

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        if (closed) throw PrinterWriteException("تم إلغاء أو إغلاق اتصال الشبكة.", partialBytesSent = 0)
        val out = outputStream ?: throw PrinterDisconnectedException("طابعة الشبكة غير متصلة.")
        var offset = 0
        try {
            val chunkBytes = 4096
            while (offset < bytes.size) {
                if (closed) {
                    throw PrinterWriteException(
                        "انقطع الاتصال بطابعة الشبكة أو تم الإلغاء.",
                        partialBytesSent = offset
                    )
                }
                val len = min(chunkBytes, bytes.size - offset)
                out.write(bytes, offset, len)
                offset += len
            }
            out.flush()
        } catch (e: PrinterTransportException) {
            throw e
        } catch (e: IOException) {
            throw PrinterWriteException(
                "حدث خطأ أثناء إرسال الفاتورة لطابعة الشبكة. تحقق من الورق والاتصال.",
                cause = e,
                partialBytesSent = offset
            )
        }
    }

    override suspend fun close() = withContext(Dispatchers.IO) {
        closed = true
        try {
            pendingSocket?.close()
        } catch (_: Throwable) {
        }
        try {
            outputStream?.flush()
        } catch (_: Throwable) {
        }
        try {
            outputStream?.close()
        } catch (_: Throwable) {
        }
        try {
            socket?.close()
        } catch (_: Throwable) {
        }
        pendingSocket = null
        outputStream = null
        socket = null
    }

    companion object {
        const val NSD_TYPE_PDL_DATASTREAM = "_pdl-datastream._tcp"
        const val NSD_TYPE_PRINTER = "_printer._tcp"
        const val NSD_TYPE_IPP = "_ipp._tcp"
        const val DEFAULT_NSD_SCAN_DURATION_MS = 6000L

        val NSD_PRINTER_SERVICE_TYPES: List<String> = listOf(
            NSD_TYPE_PDL_DATASTREAM,
            NSD_TYPE_PRINTER,
            NSD_TYPE_IPP
        )

        /**
         * Pure function converting an NSD service type to its standard printer port:
         * - `_pdl-datastream._tcp` -> 9100 (Raw JetDirect / ESC/POS)
         * - `_printer._tcp` -> 515 (LPD)
         * - `_ipp._tcp` -> 631 (IPP)
         */
        fun defaultPortForNsdServiceType(serviceType: String?): Int {
            val normalized = serviceType
                ?.trim()
                ?.trimEnd('.')
                ?.lowercase(Locale.US)
                .orEmpty()
            return when {
                normalized.contains("_pdl-datastream._tcp") -> 9100
                normalized.contains("_printer._tcp") -> 515
                normalized.contains("_ipp._tcp") -> 631
                else -> PrinterPrefs.DEFAULT_WIFI_PORT
            }
        }

        fun resolvePortForNsdServiceType(serviceType: String?, resolvedPort: Int = 0): Int {
            if (resolvedPort in 1..65535) return resolvedPort
            return defaultPortForNsdServiceType(serviceType)
        }

        fun detectLocalIpv4SubnetPrefix(hintHost: String = ""): String? {
            val trimmedHint = hintHost.trim()
            val parts = trimmedHint.split('.')
            if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
                return "${parts[0]}.${parts[1]}.${parts[2]}."
            }
            return try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
                for (nif in interfaces) {
                    if (!nif.isUp || nif.isLoopback) continue
                    for (addr in nif.inetAddresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            val ip = addr.hostAddress ?: continue
                            val octets = ip.split('.')
                            if (octets.size == 4) {
                                return "${octets[0]}.${octets[1]}.${octets[2]}."
                            }
                        }
                    }
                }
                null
            } catch (_: Exception) {
                null
            }
        }

        /**
         * Scans a /24 subnet for open TCP port (default 9100) in parallel with 300ms timeout.
         */
        suspend fun scanSubnetForPrinters(
            subnetPrefix: String,
            port: Int = PrinterPrefs.DEFAULT_WIFI_PORT,
            timeoutMs: Int = 300
        ): List<String> = withContext(Dispatchers.IO) {
            val normalizedPrefix = subnetPrefix.trim().let {
                if (it.endsWith(".")) it else "$it."
            }
            val semaphore = Semaphore(48)
            coroutineScope {
                (1..254).map { hostNum ->
                    async {
                        semaphore.withPermit {
                            val candidateIp = "$normalizedPrefix$hostNum"
                            val reachable = try {
                                Socket().use { sock ->
                                    sock.connect(InetSocketAddress(candidateIp, port), timeoutMs)
                                    true
                                }
                            } catch (_: Throwable) {
                                false
                            }
                            if (reachable) candidateIp else null
                        }
                    }
                }.awaitAll().filterNotNull()
            }
        }

        /**
         * Discovers network printers via Android NsdManager (mDNS/Bonjour) for 6 seconds across
         * `_pdl-datastream._tcp` (9100), `_printer._tcp`, and `_ipp._tcp`.
         */
        suspend fun discoverNsdPrinters(
            context: Context,
            durationMs: Long = DEFAULT_NSD_SCAN_DURATION_MS
        ): List<DiscoveredNsdPrinter> = withContext(Dispatchers.IO) {
            val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
                ?: return@withContext emptyList()

            val results = ConcurrentHashMap<String, DiscoveredNsdPrinter>()
            val activeListeners = mutableListOf<NsdManager.DiscoveryListener>()

            for (serviceType in NSD_PRINTER_SERVICE_TYPES) {
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
                    override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
                    override fun onDiscoveryStarted(serviceType: String?) {}
                    override fun onDiscoveryStopped(serviceType: String?) {}
                    override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}

                    override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                        if (serviceInfo == null) return
                        try {
                            @Suppress("DEPRECATION")
                            nsdManager.resolveService(
                                serviceInfo,
                                object : NsdManager.ResolveListener {
                                    override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {}
                                    override fun onServiceResolved(resolvedInfo: NsdServiceInfo?) {
                                        val info = resolvedInfo ?: return
                                        @Suppress("DEPRECATION")
                                        val hostAddr = info.host?.hostAddress?.takeIf { it.isNotBlank() } ?: return
                                        val resolvedType = info.serviceType ?: serviceType
                                        val port = resolvePortForNsdServiceType(resolvedType, info.port)
                                        val name = info.serviceName?.takeIf { it.isNotBlank() }
                                            ?: "طابعة شبكة ($hostAddr)"
                                        val key = "$hostAddr:$port"
                                        results[key] = DiscoveredNsdPrinter(
                                            name = name,
                                            host = hostAddr,
                                            port = port,
                                            serviceType = resolvedType.trim().trimEnd('.')
                                        )
                                    }
                                }
                            )
                        } catch (_: Exception) {
                        }
                    }
                }

                try {
                    nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
                    activeListeners.add(listener)
                } catch (_: Exception) {
                }
            }

            try {
                delay(durationMs.coerceIn(500L, 15000L))
            } finally {
                for (listener in activeListeners) {
                    try {
                        nsdManager.stopServiceDiscovery(listener)
                    } catch (_: Exception) {
                    }
                }
            }

            results.values.sortedWith(compareBy({ it.port != 9100 }, { it.name }))
        }
    }
}

/**
 * USB OTG Host transport using Android UsbManager and bulk OUT endpoint transfers.
 */
class UsbTransport(
    private val context: Context,
    private val vendorId: Int,
    private val productId: Int,
    private val deviceName: String = "",
    private val transferTimeoutMs: Int = PrinterPrefs.DEFAULT_SLICE_WRITE_TIMEOUT_MS.toInt()
) : PrinterTransport {

    companion object {
        const val ACTION_USB_PERMISSION = "com.example.matgari.USB_PERMISSION"
        private const val TRANSFER_TIMEOUT_MS = 5000
        private const val MAX_BULK_CHUNK_SIZE = 16384

        fun isPrinterDevice(device: UsbDevice): Boolean {
            if (device.deviceClass == UsbConstants.USB_CLASS_PRINTER) return true
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.interfaceClass == UsbConstants.USB_CLASS_PRINTER) return true
            }
            return false
        }

        fun listDevices(context: Context, showAllDevices: Boolean = false): List<UsbPrinterDeviceInfo> {
            val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
                ?: return emptyList()
            val devices = try {
                usbManager.deviceList?.values?.toList().orEmpty()
            } catch (_: Exception) {
                emptyList()
            }
            return devices
                .filter { showAllDevices || isPrinterDevice(it) }
                .map { dev ->
                    val prodName = try {
                        dev.productName?.takeIf { it.isNotBlank() }
                    } catch (_: Exception) {
                        null
                    }
                    val mfgName = try {
                        dev.manufacturerName?.takeIf { it.isNotBlank() }
                    } catch (_: Exception) {
                        null
                    }
                    val vidPid = String.format("%04X:%04X", dev.vendorId, dev.productId)
                    val friendly = listOfNotNull(mfgName, prodName).joinToString(" ").ifBlank {
                        "جهاز USB ($vidPid)"
                    }
                    UsbPrinterDeviceInfo(
                        deviceName = dev.deviceName,
                        label = "$friendly [$vidPid]",
                        vendorId = dev.vendorId,
                        productId = dev.productId,
                        isPrinterClass = isPrinterDevice(dev),
                        hasPermission = try {
                            usbManager.hasPermission(dev)
                        } catch (_: Exception) {
                            false
                        }
                    )
                }
        }

        fun findDevice(
            usbManager: UsbManager,
            vendorId: Int,
            productId: Int,
            deviceName: String
        ): UsbDevice? {
            val all = usbManager.deviceList?.values ?: return null
            if (vendorId > 0 || productId > 0) {
                val byVidPid = all.firstOrNull { it.vendorId == vendorId && it.productId == productId }
                if (byVidPid != null) return byVidPid
            }
            if (deviceName.isNotBlank()) {
                return all.firstOrNull { it.deviceName == deviceName }
            }
            return null
        }

        fun requestUsbPermission(
            context: Context,
            device: UsbDevice,
            onResult: (Boolean) -> Unit
        ) {
            val appContext = context.applicationContext
            val usbManager = appContext.getSystemService(Context.USB_SERVICE) as? UsbManager
            if (usbManager == null) {
                onResult(false)
                return
            }
            if (usbManager.hasPermission(device)) {
                onResult(true)
                return
            }

            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action == ACTION_USB_PERMISSION) {
                        try {
                            appContext.unregisterReceiver(this)
                        } catch (_: Exception) {
                        }
                        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) ||
                            usbManager.hasPermission(device)
                        onResult(granted)
                    }
                }
            }

            val filter = IntentFilter(ACTION_USB_PERMISSION)
            androidx.core.content.ContextCompat.registerReceiver(
                appContext,
                receiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )

            // Explicit Intent targeting our own package with FLAG_MUTABLE on Android 12+
            val explicitIntent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pendingIntent = PendingIntent.getBroadcast(appContext, 0, explicitIntent, flags)
            usbManager.requestPermission(device, pendingIntent)
        }
    }

    @Volatile
    private var closed = false

    @Volatile
    private var connection: UsbDeviceConnection? = null

    @Volatile
    private var claimedInterface: UsbInterface? = null

    @Volatile
    private var bulkOutEndpoint: UsbEndpoint? = null

    override suspend fun connect() = withContext(Dispatchers.IO) {
        if (closed) throw PrinterCancelledException()
        if (vendorId <= 0 && productId <= 0 && deviceName.isBlank()) {
            throw NoPrinterSelectedException("لم يتم اختيار طابعة USB. يرجى اختيار الطابعة من القائمة.")
        }
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
            ?: throw PrinterDisconnectedException("خدمة USB غير متاحة على هذا الجهاز.")

        val device = findDevice(usbManager, vendorId, productId, deviceName)
            ?: throw PrinterDisconnectedException("طابعة الـ USB غير متصلة. تحقق من توصيل كابل OTG وتشغيل الطابعة.")

        if (!usbManager.hasPermission(device)) {
            throw PrinterPermissionDeniedException("لم يتم منح صلاحية الوصول لطابعة الـ USB. اضغط على «طلب صلاحية USB» في إعدادات الطابعة.")
        }

        var selectedInterface: UsbInterface? = null
        var selectedEndpoint: UsbEndpoint? = null

        // Prefer USB_CLASS_PRINTER interface first, then any interface with a Bulk OUT endpoint
        val interfaces = (0 until device.interfaceCount).map { device.getInterface(it) }
            .sortedByDescending { it.interfaceClass == UsbConstants.USB_CLASS_PRINTER }

        for (intf in interfaces) {
            for (epIdx in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(epIdx)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                    ep.direction == UsbConstants.USB_DIR_OUT
                ) {
                    selectedInterface = intf
                    selectedEndpoint = ep
                    break
                }
            }
            if (selectedEndpoint != null) break
        }

        if (selectedInterface == null || selectedEndpoint == null) {
            throw PrinterDisconnectedException("الجهاز المتصل عبر USB لا يحتوي على منفذ طباعة (Bulk OUT).")
        }

        val conn = usbManager.openDevice(device)
            ?: throw PrinterDisconnectedException("تعذر فتح الاتصال بطابعة الـ USB.")

        if (!conn.claimInterface(selectedInterface, true)) {
            conn.close()
            throw PrinterDisconnectedException("تعذر حجز واجهة طابعة الـ USB (Interface Claim Failed).")
        }

        if (closed) {
            try {
                conn.releaseInterface(selectedInterface)
            } catch (_: Throwable) {
            }
            try {
                conn.close()
            } catch (_: Throwable) {
            }
            throw PrinterCancelledException()
        }

        connection = conn
        claimedInterface = selectedInterface
        bulkOutEndpoint = selectedEndpoint
    }

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        if (closed) throw PrinterWriteException("تم إلغاء أو إغلاق اتصال USB.", partialBytesSent = 0)
        val conn = connection ?: throw PrinterDisconnectedException("طابعة الـ USB غير متصلة.")
        val endpoint = bulkOutEndpoint ?: throw PrinterDisconnectedException("منفذ إرسال الـ USB غير مهيأ.")

        val chunkSize = MAX_BULK_CHUNK_SIZE.coerceAtLeast(endpoint.maxPacketSize.coerceAtLeast(64))
        val effectiveTimeoutMs = transferTimeoutMs.coerceIn(1000, 60_000)
        var offset = 0
        while (offset < bytes.size) {
            if (closed) {
                throw PrinterWriteException(
                    "انقطع اتصال USB أو تم الإلغاء.",
                    partialBytesSent = offset
                )
            }
            val len = min(chunkSize, bytes.size - offset)
            val chunk = if (offset == 0 && len == bytes.size) {
                bytes
            } else {
                bytes.copyOfRange(offset, offset + len)
            }
            val transferred = conn.bulkTransfer(endpoint, chunk, chunk.size, effectiveTimeoutMs)
            if (transferred < 0) {
                throw PrinterWriteException(
                    "فشل إرسال البيانات عبر USB إلى الطابعة. تحقق من الكابل والورق.",
                    partialBytesSent = offset
                )
            }
            offset += len
        }
    }

    override suspend fun close() = withContext(Dispatchers.IO) {
        closed = true
        val conn = connection
        val intf = claimedInterface
        if (conn != null && intf != null) {
            try {
                conn.releaseInterface(intf)
            } catch (_: Throwable) {
            }
        }
        try {
            conn?.close()
        } catch (_: Throwable) {
        }
        bulkOutEndpoint = null
        claimedInterface = null
        connection = null
    }
}

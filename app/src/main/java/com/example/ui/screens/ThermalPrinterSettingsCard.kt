package com.example.ui.screens

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.StoreSettingsEntity
import com.example.util.ShareHelper
import com.example.util.invoice.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ThermalPrinterSettingsCard(
    previewSettings: StoreSettingsEntity,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var printerPrefs by remember { mutableStateOf(PrinterPrefs.load(context)) }
    val isPrinting by PrintCoordinator.isPrinting.collectAsStateWithLifecycle()
    val failedPrintState by PrintCoordinator.failedPrintState.collectAsStateWithLifecycle()
    var statusText by remember { mutableStateOf<String?>(null) }
    var showAdvanced by remember { mutableStateOf(printerPrefs.customDotsWidth > 0) }
    var showNokoPrintNotInstalledDialog by remember { mutableStateOf(false) }

    // Classic Bluetooth state
    var btHasPermission by remember {
        mutableStateOf(BluetoothTransport.hasBluetoothConnectPermission(context))
    }
    var btEnabled by remember {
        mutableStateOf(BluetoothTransport.isBluetoothEnabled(context))
    }
    var pairedDevices by remember {
        mutableStateOf<List<PairedBluetoothPrinterInfo>>(emptyList())
    }
    var btStatusMessage by remember { mutableStateOf<String?>(null) }

    fun refreshBluetoothDevices() {
        btHasPermission = BluetoothTransport.hasBluetoothConnectPermission(context)
        btEnabled = BluetoothTransport.isBluetoothEnabled(context)
        if (!btHasPermission) {
            pairedDevices = emptyList()
            btStatusMessage = "يرجى منح صلاحية البلوتوث لعرض الطابعات المقترنة."
            return
        }
        if (!btEnabled) {
            pairedDevices = emptyList()
            btStatusMessage = "البلوتوث مغلق حالياً."
            return
        }
        BluetoothTransport.getPairedDevices(context)
            .onSuccess { list ->
                pairedDevices = list
                btStatusMessage = if (list.isEmpty()) {
                    "لا توجد أجهزة بلوتوث مقترنة. افتح إعدادات البلوتوث للإقران أولاً."
                } else null
            }
            .onFailure { err ->
                pairedDevices = emptyList()
                btStatusMessage = err.message
            }
    }

    val btPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        btHasPermission = granted
        if (granted) {
            refreshBluetoothDevices()
        } else {
            btStatusMessage = "تم رفض صلاحية الاتصال عبر البلوتوث."
            onShowMessage("تم رفض صلاحية البلوتوث")
        }
    }

    val enableBtLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        refreshBluetoothDevices()
    }

    // BLE state (Experimental)
    var bleHasPermissions by remember {
        mutableStateOf(BleTransport.hasBlePermissions(context))
    }
    var isScanningBle by remember { mutableStateOf(false) }
    var bleDevices by remember { mutableStateOf<List<BlePrinterDeviceInfo>>(emptyList()) }
    var bleStatusMessage by remember { mutableStateOf<String?>(null) }

    fun triggerBleScan() {
        bleHasPermissions = BleTransport.hasBlePermissions(context)
        if (!bleHasPermissions) {
            bleStatusMessage = "يرجى منح صلاحيات فحص BLE للمتابعة."
            return
        }
        isScanningBle = true
        bleStatusMessage = "جاري فحص طابعات BLE لمدة 8 ثوانٍ..."
        scope.launch {
            val result = BleTransport.scanBleDevices(context, BleTransport.DEFAULT_SCAN_DURATION_MS)
            isScanningBle = false
            result.onSuccess { list ->
                bleDevices = list
                bleStatusMessage = if (list.isEmpty()) {
                    "لم يتم العثور على طابعات BLE قريبة. تأكد من تشغيل الطابعة."
                } else {
                    "تم العثور على ${list.size} جهاز BLE:"
                }
            }.onFailure { err ->
                bleDevices = emptyList()
                bleStatusMessage = err.message
            }
        }
    }

    val blePermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val allGranted = grants.values.all { it } || BleTransport.hasBlePermissions(context)
        bleHasPermissions = allGranted
        if (allGranted) {
            triggerBleScan()
        } else {
            bleStatusMessage = "تم رفض صلاحية فحص طابعات BLE."
            onShowMessage("تم رفض صلاحية فحص BLE")
        }
    }

    // Wi-Fi + NSD state
    var wifiHostInput by remember(printerPrefs.wifiHost) { mutableStateOf(printerPrefs.wifiHost) }
    var wifiPortInput by remember(printerPrefs.wifiPort) { mutableStateOf(printerPrefs.wifiPort.toString()) }
    var isScanningNetwork by remember { mutableStateOf(false) }
    var isDiscoveringNsd by remember { mutableStateOf(false) }
    var discoveredHosts by remember { mutableStateOf<List<String>>(emptyList()) }
    var discoveredNsdPrinters by remember { mutableStateOf<List<DiscoveredNsdPrinter>>(emptyList()) }
    var scanStatusMessage by remember { mutableStateOf<String?>(null) }

    // USB state
    var showAllUsbDevices by remember { mutableStateOf(false) }
    var usbDevices by remember { mutableStateOf<List<UsbPrinterDeviceInfo>>(emptyList()) }

    fun refreshUsbDevices() {
        usbDevices = UsbTransport.listDevices(context, showAllUsbDevices)
    }

    // Custom dots input
    var customDotsText by remember(printerPrefs.customDotsWidth) {
        mutableStateOf(if (printerPrefs.customDotsWidth > 0) printerPrefs.customDotsWidth.toString() else "")
    }

    LaunchedEffect(printerPrefs.connectionType, showAllUsbDevices) {
        when (printerPrefs.connectionType) {
            PrinterConnectionType.BLUETOOTH -> refreshBluetoothDevices()
            PrinterConnectionType.BLE -> {
                bleHasPermissions = BleTransport.hasBlePermissions(context)
            }
            PrinterConnectionType.USB -> refreshUsbDevices()
            else -> {}
        }
    }

    fun updatePrefsImmediately(
        showSavedNotice: Boolean = true,
        transform: (PrinterPreferencesData) -> PrinterPreferencesData
    ) {
        printerPrefs = PrinterPrefs.update(context, transform)
        if (showSavedNotice) {
            statusText = "تم الحفظ"
            onShowMessage("تم الحفظ")
        }
    }

    val spec = PaperSpec.fromCode(previewSettings.invoicePaperSize)
    val connectionSummary = remember(printerPrefs, spec, isPrinting) {
        if (isPrinting) {
            "جاري إرسال الفاتورة إلى الطابعة..."
        } else {
            val receiptSummary = when (printerPrefs.connectionType) {
                PrinterConnectionType.SYSTEM -> "طابعة النظام (Android Print)"
                PrinterConnectionType.EXTERNAL_APP -> "تطبيق طباعة خارجي (NokoPrint / غيره)"
                PrinterConnectionType.BLUETOOTH -> {
                    if (printerPrefs.bluetoothAddress.isNotBlank()) {
                        "بلوتوث: ${printerPrefs.bluetoothName.ifBlank { printerPrefs.bluetoothAddress }} (${printerPrefs.bluetoothAddress})"
                    } else {
                        "بلوتوث: لم يتم اختيار طابعة مقترنة"
                    }
                }
                PrinterConnectionType.BLE -> {
                    if (printerPrefs.bleAddress.isNotBlank()) {
                        "BLE (تجريبي): ${printerPrefs.bleName.ifBlank { printerPrefs.bleAddress }} (${printerPrefs.bleAddress})"
                    } else {
                        "BLE (تجريبي): لم يتم اختيار طابعة BLE"
                    }
                }
                PrinterConnectionType.WIFI -> {
                    if (printerPrefs.wifiHost.isNotBlank()) {
                        "شبكة Wi-Fi: ${printerPrefs.wifiHost}:${printerPrefs.wifiPort}"
                    } else {
                        "شبكة Wi-Fi: لم يتم تحديد عنوان IP"
                    }
                }
                PrinterConnectionType.USB -> {
                    if (printerPrefs.usbVendorId > 0 || printerPrefs.usbProductId > 0 || printerPrefs.usbDeviceName.isNotBlank()) {
                        val hex = String.format("%04X:%04X", printerPrefs.usbVendorId, printerPrefs.usbProductId)
                        "USB OTG: ${printerPrefs.usbDeviceName.ifBlank { hex }}"
                    } else {
                        "USB OTG: لم يتم اختيار جهاز USB"
                    }
                }
            }
            val docSummary = if (printerPrefs.documentConnectionType == PrinterConnectionType.EXTERNAL_APP) {
                "المستندات (A4/A5/A6): تطبيق طباعة خارجي"
            } else {
                "المستندات (A4/A5/A6): طباعة النظام"
            }
            "$receiptSummary\n$docSummary"
        }
    }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("printer_settings_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Print,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "الطابعة",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                }
                if (statusText != null) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = statusText!!,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                                .testTag("printer_saved_badge")
                        )
                    }
                }
            }

            // Info banner about thermal vs A-series paper sizes
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (spec.isThermal) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                } else {
                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (spec.isThermal) {
                            "المقاس الحالي (${spec.arabicLabel}) يستخدم إعدادات «طابعة الإيصالات (حراري)»."
                        } else {
                            "المقاس الحالي (${spec.arabicLabel}) يستخدم إعدادات «طابعة المستندات (A4/A5/A6)»."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            // Connection Status Display
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("printer_connection_status")
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "حالة الاتصال:",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = connectionSummary,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                    if (isPrinting) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            OutlinedButton(
                                onClick = {
                                    PrintCoordinator.cancelCurrentPrint()
                                    statusText = "جاري إلغاء الطباعة..."
                                },
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("cancel_print_button")
                            ) {
                                Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("إلغاء الطباعة", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // ══════════════════════════════════════════════════════════════════
            // SLOT 1: طابعة الإيصالات (حراري)
            // ══════════════════════════════════════════════════════════════════
            Text(
                text = "طابعة الإيصالات (حراري):",
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp
            )
            val receiptConnTypes = listOf(
                PrinterConnectionType.BLUETOOTH,
                PrinterConnectionType.BLE,
                PrinterConnectionType.WIFI,
                PrinterConnectionType.USB,
                PrinterConnectionType.EXTERNAL_APP,
                PrinterConnectionType.SYSTEM
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                receiptConnTypes.forEach { connType ->
                    FilterChip(
                        selected = printerPrefs.connectionType == connType,
                        onClick = {
                            updatePrefsImmediately {
                                it.copy(
                                    connectionType = connType,
                                    closeDrainDelayMs = PrinterPrefs.defaultCloseDrainDelayMsFor(connType)
                                )
                            }
                        },
                        label = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(connType.arabicLabel)
                                if (connType == PrinterConnectionType.BLE) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = MaterialTheme.colorScheme.tertiaryContainer
                                    ) {
                                        Text(
                                            text = "تجريبي",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                        },
                        modifier = Modifier.testTag("printer_conn_type_${connType.code}")
                    )
                }
            }
            Text(
                text = "BLE تجريبي، يُنصح ببلوتوث كلاسيك أو Wi-Fi",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("printer_ble_experimental_hint")
            )

            // Receipt Connection Type Specific Controls
            when (printerPrefs.connectionType) {
                PrinterConnectionType.SYSTEM -> {
                    Text(
                        text = "سيتم استخدام خدمة الطباعة المدمجة في أندرويد (PrintManager) لطباعة الفواتير أو حفظها كـ PDF.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                PrinterConnectionType.EXTERNAL_APP -> {
                    Text(
                        text = "سيتم إرسال الإيصال الحراري كصورة (PNG) أو المستند كـ (PDF) إلى تطبيق الطباعة الخارجي مثل NokoPrint.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                PrinterConnectionType.BLUETOOTH -> {
                    BluetoothPrinterConfigContent(
                        printerPrefs = printerPrefs,
                        btHasPermission = btHasPermission,
                        btEnabled = btEnabled,
                        pairedDevices = pairedDevices,
                        btStatusMessage = btStatusMessage,
                        onRequestPermission = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                            } else {
                                refreshBluetoothDevices()
                            }
                        },
                        onEnableBluetooth = {
                            try {
                                enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                            } catch (_: Exception) {
                                onShowMessage("يرجى تشغيل البلوتوث من إعدادات الجهاز")
                            }
                        },
                        onOpenBluetoothSettings = {
                            try {
                                val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            } catch (_: Exception) {
                                onShowMessage("تعذر فتح إعدادات البلوتوث")
                            }
                        },
                        onRefresh = { refreshBluetoothDevices() },
                        onSelectDevice = { dev ->
                            updatePrefsImmediately {
                                it.copy(
                                    bluetoothAddress = dev.address,
                                    bluetoothName = dev.name
                                )
                            }
                        }
                    )
                }

                PrinterConnectionType.BLE -> {
                    BlePrinterConfigContent(
                        printerPrefs = printerPrefs,
                        bleHasPermissions = bleHasPermissions,
                        isScanning = isScanningBle,
                        bleDevices = bleDevices,
                        bleStatusMessage = bleStatusMessage,
                        onRequestPermissionsAndScan = {
                            if (BleTransport.hasBlePermissions(context)) {
                                triggerBleScan()
                            } else {
                                blePermissionsLauncher.launch(BleTransport.requiredPermissions())
                            }
                        },
                        onSelectDevice = { dev ->
                            updatePrefsImmediately {
                                it.copy(
                                    bleAddress = dev.address,
                                    bleName = dev.name
                                )
                            }
                        }
                    )
                }

                PrinterConnectionType.WIFI -> {
                    WifiPrinterConfigContent(
                        wifiHostInput = wifiHostInput,
                        wifiPortInput = wifiPortInput,
                        isScanning = isScanningNetwork,
                        isDiscoveringNsd = isDiscoveringNsd,
                        discoveredHosts = discoveredHosts,
                        discoveredNsdPrinters = discoveredNsdPrinters,
                        scanStatusMessage = scanStatusMessage,
                        onHostChange = { newHost ->
                            wifiHostInput = newHost
                            updatePrefsImmediately { it.copy(wifiHost = newHost.trim()) }
                        },
                        onPortChange = { newPortStr ->
                            wifiPortInput = newPortStr
                            val parsedPort = newPortStr.toIntOrNull()
                            if (parsedPort != null && parsedPort in 1..65535) {
                                updatePrefsImmediately { it.copy(wifiPort = parsedPort) }
                            }
                        },
                        onScanNetwork = {
                            val prefix = NetworkTransport.detectLocalIpv4SubnetPrefix(wifiHostInput)
                            if (prefix == null) {
                                scanStatusMessage = "تعذر تحديد الشبكة المحلية (/24). أدخل أول 3 مقاطع من عنوان IP (مثل 192.168.1.100) ثم اضغط بحث."
                            } else {
                                isScanningNetwork = true
                                scanStatusMessage = "جاري فحص الشبكة ${prefix}1..254 على المنفذ ${printerPrefs.wifiPort}..."
                                scope.launch {
                                    val port = wifiPortInput.toIntOrNull()?.coerceIn(1, 65535) ?: PrinterPrefs.DEFAULT_WIFI_PORT
                                    val found = NetworkTransport.scanSubnetForPrinters(prefix, port, timeoutMs = 300)
                                    discoveredHosts = found
                                    isScanningNetwork = false
                                    scanStatusMessage = if (found.isEmpty()) {
                                        "لم يتم العثور على طابعات مفتوحة على المنفذ $port في الشبكة $prefix*"
                                    } else {
                                        "تم العثور على ${found.size} طابعة على الشبكة:"
                                    }
                                }
                            }
                        },
                        onDiscoverNsd = {
                            isDiscoveringNsd = true
                            scanStatusMessage = "جاري البحث التلقائي عبر NSD لمدة 6 ثوانٍ..."
                            scope.launch {
                                val found = NetworkTransport.discoverNsdPrinters(context, NetworkTransport.DEFAULT_NSD_SCAN_DURATION_MS)
                                discoveredNsdPrinters = found
                                isDiscoveringNsd = false
                                scanStatusMessage = if (found.isEmpty()) {
                                    "لم يتم العثور على طابعات معلنة عبر NSD في الشبكة المحلية."
                                } else {
                                    "تم اكتشاف ${found.size} طابعة عبر NSD:"
                                }
                            }
                        },
                        onSelectDiscoveredIp = { ip ->
                            wifiHostInput = ip
                            val port = wifiPortInput.toIntOrNull()?.coerceIn(1, 65535) ?: PrinterPrefs.DEFAULT_WIFI_PORT
                            updatePrefsImmediately {
                                it.copy(wifiHost = ip, wifiPort = port)
                            }
                        },
                        onSelectNsdPrinter = { nsd ->
                            wifiHostInput = nsd.host
                            wifiPortInput = nsd.port.toString()
                            updatePrefsImmediately {
                                it.copy(wifiHost = nsd.host, wifiPort = nsd.port)
                            }
                        }
                    )
                }

                PrinterConnectionType.USB -> {
                    UsbPrinterConfigContent(
                        printerPrefs = printerPrefs,
                        showAllDevices = showAllUsbDevices,
                        usbDevices = usbDevices,
                        onToggleShowAll = { showAll ->
                            showAllUsbDevices = showAll
                            refreshUsbDevices()
                        },
                        onRefresh = { refreshUsbDevices() },
                        onSelectDevice = { devInfo ->
                            updatePrefsImmediately {
                                it.copy(
                                    usbVendorId = devInfo.vendorId,
                                    usbProductId = devInfo.productId,
                                    usbDeviceName = devInfo.deviceName
                                )
                            }
                            val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
                            val rawDev = usbManager?.let {
                                UsbTransport.findDevice(it, devInfo.vendorId, devInfo.productId, devInfo.deviceName)
                            }
                            if (rawDev != null && usbManager != null && !usbManager.hasPermission(rawDev)) {
                                UsbTransport.requestUsbPermission(context, rawDev) { granted ->
                                    refreshUsbDevices()
                                    if (granted) {
                                        onShowMessage("تم منح صلاحية USB للطابعة")
                                    } else {
                                        onShowMessage("تم رفض صلاحية USB للطابعة")
                                    }
                                }
                            }
                        }
                    )
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            // ══════════════════════════════════════════════════════════════════
            // SLOT 2: طابعة المستندات (A4/A5/A6)
            // ══════════════════════════════════════════════════════════════════
            Text(
                text = "طابعة المستندات (A4/A5/A6):",
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = printerPrefs.documentConnectionType == PrinterConnectionType.SYSTEM,
                    onClick = {
                        updatePrefsImmediately { it.copy(documentConnectionType = PrinterConnectionType.SYSTEM) }
                    },
                    label = { Text("طباعة النظام") },
                    modifier = Modifier.testTag("doc_printer_conn_type_SYSTEM")
                )
                FilterChip(
                    selected = printerPrefs.documentConnectionType == PrinterConnectionType.EXTERNAL_APP,
                    onClick = {
                        updatePrefsImmediately { it.copy(documentConnectionType = PrinterConnectionType.EXTERNAL_APP) }
                    },
                    label = { Text("تطبيق طباعة خارجي") },
                    modifier = Modifier.testTag("doc_printer_conn_type_EXTERNAL_APP")
                )
            }
            Text(
                text = "ثبّت خدمة طباعة شركة الطابعة (HP / Epson / Canon / Brother) أو فعّل Mopria",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = {
                    try {
                        val intent = Intent(Settings.ACTION_PRINT_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    } catch (_: Exception) {
                        onShowMessage("تعذر فتح إعدادات خدمات الطباعة على هذا الجهاز")
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("open_print_services_settings_button")
            ) {
                Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("إعدادات خدمات الطباعة")
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            // Thermal Options: Cut Paper, Open Cash Drawer, Auto Print, Legacy Compatibility, Copies
            PrinterToggleRow(
                label = "قص الورق تلقائياً بعد الطباعة",
                checked = printerPrefs.cutPaper,
                testTag = "printer_cut_paper_switch",
                onCheckedChange = { enabled ->
                    updatePrefsImmediately { it.copy(cutPaper = enabled) }
                }
            )

            PrinterToggleRow(
                label = "فتح درج النقدية عند الطباعة",
                checked = printerPrefs.openCashDrawer,
                testTag = "printer_cash_drawer_switch",
                onCheckedChange = { enabled ->
                    updatePrefsImmediately { it.copy(openCashDrawer = enabled) }
                }
            )

            PrinterToggleRow(
                label = "الطباعة التلقائية بعد إتمام البيع في نقطة البيع",
                checked = printerPrefs.autoPrintAfterSale,
                testTag = "printer_auto_print_switch",
                onCheckedChange = { enabled ->
                    updatePrefsImmediately { it.copy(autoPrintAfterSale = enabled) }
                }
            )

            // Legacy compatibility mode (ESC * 33 24-dot double density)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "وضع التوافق للطابعات القديمة",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                    )
                    Text(
                        text = "فعّله لو الطباعة تظهر رموزاً غريبة",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = printerPrefs.rasterCommandMode == RasterCommandMode.ESC_STAR_24,
                    onCheckedChange = { enabled ->
                        val mode = if (enabled) RasterCommandMode.ESC_STAR_24 else RasterCommandMode.GS_V_0
                        updatePrefsImmediately { it.copy(rasterCommandMode = mode) }
                    },
                    modifier = Modifier.testTag("printer_legacy_compat_switch")
                )
            }

            // Number of copies (1..3)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("عدد النسخ عند الطباعة:", style = MaterialTheme.typography.bodyMedium)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    (1..3).forEach { count ->
                        FilterChip(
                            selected = printerPrefs.copies == count,
                            onClick = {
                                updatePrefsImmediately { it.copy(copies = count) }
                            },
                            label = { Text("$count") },
                            modifier = Modifier.testTag("printer_copies_chip_$count")
                        )
                    }
                }
            }

            // Advanced Settings: Custom Dots Width (320..832), Slice Height & Timeouts
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { showAdvanced = !showAdvanced }
                    .padding(vertical = 4.dp)
                    .testTag("printer_advanced_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "إعدادات متقدمة (عرض النقاط وحجم الشريحة والمهل)",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary
                )
                Icon(
                    imageVector = if (showAdvanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            if (showAdvanced) {
                val defaultDots = if (spec == PaperSpec.THERMAL_58) 384 else 576
                val activeDots = printerPrefs.resolvedDotsWidth(previewSettings.invoicePaperSize)
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "عرض النقاط الفعلي: $activeDots نقطة (الافتراضي: 58 مم = 384، 80 مم = 576، المخصص: 320 إلى 832)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = customDotsText,
                            onValueChange = { raw ->
                                customDotsText = raw.filter { it.isDigit() }
                                val num = customDotsText.toIntOrNull()
                                if (num == null || num == 0) {
                                    updatePrefsImmediately { it.copy(customDotsWidth = 0) }
                                } else if (num in EscPosEncoder.MIN_DOTS_WIDTH..EscPosEncoder.MAX_DOTS_WIDTH) {
                                    updatePrefsImmediately { it.copy(customDotsWidth = num) }
                                }
                            },
                            label = { Text("عرض النقاط المخصص (320 - 832)") },
                            placeholder = { Text("تلقائي ($defaultDots)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("printer_custom_dots_input")
                        )
                        OutlinedButton(
                            onClick = {
                                customDotsText = ""
                                updatePrefsImmediately { it.copy(customDotsWidth = 0) }
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("printer_dots_auto_button")
                        ) {
                            Text("تلقائي")
                        }
                    }

                    Text("حجم الشريحة (عدد الصفوف في كل دفعة GS v 0):", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(64, 128, 256).forEach { rows ->
                            FilterChip(
                                selected = printerPrefs.sliceHeight == rows,
                                onClick = {
                                    updatePrefsImmediately { it.copy(sliceHeight = rows) }
                                },
                                label = { Text("$rows صف") },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("printer_slice_height_$rows")
                            )
                        }
                    }

                    Text(
                        text = "مهلة الاتصال بالطابعة (الحد الآمن ${PrinterPrefs.MIN_CONNECT_TIMEOUT_MS / 1000} - ${PrinterPrefs.MAX_CONNECT_TIMEOUT_MS / 1000} ث):",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(6, 12, 25).forEach { sec ->
                            val targetMs = sec * 1000L
                            FilterChip(
                                selected = printerPrefs.connectTimeoutMs == targetMs,
                                onClick = {
                                    updatePrefsImmediately { it.copy(connectTimeoutMs = targetMs) }
                                },
                                label = { Text("$sec ث") },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("printer_connect_timeout_$sec")
                            )
                        }
                    }

                    Text(
                        text = "مهلة إرسال الشريحة الواحدة (${PrinterPrefs.MIN_SLICE_WRITE_TIMEOUT_MS / 1000} - ${PrinterPrefs.MAX_SLICE_WRITE_TIMEOUT_MS / 1000} ث):",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(8, 15, 30).forEach { sec ->
                            val targetMs = sec * 1000L
                            FilterChip(
                                selected = printerPrefs.sliceWriteTimeoutMs == targetMs,
                                onClick = {
                                    updatePrefsImmediately { it.copy(sliceWriteTimeoutMs = targetMs) }
                                },
                                label = { Text("$sec ث") },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("printer_slice_timeout_$sec")
                            )
                        }
                    }

                    Text(
                        text = "المهلة الكاملة لمهمة الطباعة (${PrinterPrefs.MIN_JOB_TIMEOUT_MS / 1000} - ${PrinterPrefs.MAX_JOB_TIMEOUT_MS / 1000} ث):",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(30, 60, 120).forEach { sec ->
                            val targetMs = sec * 1000L
                            FilterChip(
                                selected = printerPrefs.jobTimeoutMs == targetMs,
                                onClick = {
                                    updatePrefsImmediately { it.copy(jobTimeoutMs = targetMs) }
                                },
                                label = { Text("$sec ث") },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("printer_job_timeout_$sec")
                            )
                        }
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            // Primary Test Print + Calibration Page Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        val route = PrintCoordinator.resolvePrintRoute(spec, printerPrefs)
                        if (route == PrintRoute.DIRECT_THERMAL) {
                            scope.launch {
                                val res = PrintCoordinator(context).printTestPage(previewSettings, printerPrefs)
                                statusText = res.message
                                onShowMessage(res.message)
                            }
                        } else {
                            val sampleDoc = InvoiceDocument.sampleForPreview(previewSettings)
                            PrintCoordinator(context).print(sampleDoc, previewSettings) { msg ->
                                statusText = msg
                                onShowMessage(msg)
                            }
                        }
                    },
                    enabled = !isPrinting,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("print_test_page_button")
                ) {
                    Icon(Icons.Default.ReceiptLong, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("طباعة صفحة اختبار", fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val res = PrintCoordinator(context).printCalibrationPage(previewSettings, printerPrefs)
                            statusText = res.message
                            onShowMessage(res.message)
                        }
                    },
                    enabled = !isPrinting,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("print_calibration_page_button")
                ) {
                    Icon(Icons.Default.Straighten, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("طباعة صفحة معايرة")
                }
            }

            // Direct Print via NokoPrint Button
            OutlinedButton(
                onClick = {
                    val sampleDoc = InvoiceDocument.sampleForPreview(previewSettings)
                    if (ShareHelper.isPackageInstalled(context, ShareHelper.NOKOPRINT_PACKAGE)) {
                        PrintCoordinator(context).printViaExternalApp(
                            document = sampleDoc,
                            settings = previewSettings,
                            spec = spec,
                            packageName = ShareHelper.NOKOPRINT_PACKAGE
                        ) { msg ->
                            statusText = msg
                            onShowMessage(msg)
                        }
                    } else {
                        showNokoPrintNotInstalledDialog = true
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("print_via_nokoprint_button")
            ) {
                Icon(Icons.Default.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("طباعة عبر NokoPrint", fontWeight = FontWeight.SemiBold)
            }

            // Diagnostic Log Actions ("نسخ سجل الطباعة" and "مشاركة السجل")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        PrintDiagnosticLogger.copyToClipboard(context)
                        statusText = "تم نسخ سجل الطباعة"
                        onShowMessage("تم نسخ سجل الطباعة")
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("copy_print_log_button")
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("نسخ سجل الطباعة", fontSize = 12.sp)
                }

                OutlinedButton(
                    onClick = {
                        PrintDiagnosticLogger.shareLog(context)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("share_print_log_button")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("مشاركة السجل", fontSize = 12.sp)
                }
            }

            // Error + Retry Banner if any print failed
            if (failedPrintState != null) {
                FailedPrintRetryBanner(
                    failedState = failedPrintState!!,
                    onDismiss = { PrintCoordinator.dismissFailedPrintState() }
                )
            }
        }
    }

    if (showNokoPrintNotInstalledDialog) {
        AlertDialog(
            onDismissRequest = { showNokoPrintNotInstalledDialog = false },
            title = { Text("تطبيق NokoPrint غير مثبت") },
            text = {
                Text("تطبيق NokoPrint غير مثبت حالياً على الجهاز. يمكنك تثبيته من متجر Google Play للطباعة على أغلب طابعات البلوتوث والـ Wi-Fi والـ USB، أو اختيار تطبيق طباعة آخر مثبت لديك.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showNokoPrintNotInstalledDialog = false
                        ShareHelper.openNokoPrintInPlayStore(context)
                    },
                    modifier = Modifier.testTag("nokoprint_open_play_store_button")
                ) {
                    Text("فتح متجر Google Play")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        showNokoPrintNotInstalledDialog = false
                        val sampleDoc = InvoiceDocument.sampleForPreview(previewSettings)
                        PrintCoordinator(context).printViaExternalApp(
                            document = sampleDoc,
                            settings = previewSettings,
                            spec = spec,
                            packageName = null
                        ) { msg ->
                            statusText = msg
                            onShowMessage(msg)
                        }
                    },
                    modifier = Modifier.testTag("nokoprint_choose_other_app_button")
                ) {
                    Text("اختيار تطبيق آخر")
                }
            },
            modifier = Modifier.testTag("nokoprint_not_installed_dialog")
        )
    }
}

@Composable
private fun BluetoothPrinterConfigContent(
    printerPrefs: PrinterPreferencesData,
    btHasPermission: Boolean,
    btEnabled: Boolean,
    pairedDevices: List<PairedBluetoothPrinterInfo>,
    btStatusMessage: String?,
    onRequestPermission: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onRefresh: () -> Unit,
    onSelectDevice: (PairedBluetoothPrinterInfo) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "ملاحظة: يعتمد الاتصال على الأجهزة المقترنة ببروتوكول البلوتوث الكلاسيكي (SPP) بدون الحاجة لصلاحية الموقع. لطابعات BLE استخدم خيار «بلوتوث BLE (تجريبي)».",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!btHasPermission) {
                Button(
                    onClick = onRequestPermission,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("grant_bt_permission_button")
                ) {
                    Text("منح صلاحية البلوتوث")
                }
            } else if (!btEnabled) {
                Button(
                    onClick = onEnableBluetooth,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("enable_bluetooth_button")
                ) {
                    Text("تشغيل البلوتوث")
                }
            } else {
                OutlinedButton(
                    onClick = onRefresh,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("refresh_bt_devices_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("تحديث القائمة")
                }
            }

            OutlinedButton(
                onClick = onOpenBluetoothSettings,
                modifier = Modifier
                    .weight(1f)
                    .testTag("open_bluetooth_settings_button")
            ) {
                Icon(Icons.Default.SettingsBluetooth, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("فتح إعدادات البلوتوث")
            }
        }

        if (btStatusMessage != null) {
            Text(
                text = btStatusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        pairedDevices.forEach { dev ->
            val isSelected = printerPrefs.bluetoothAddress.equals(dev.address, ignoreCase = true)
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    width = if (isSelected) 1.5.dp else 1.dp,
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectDevice(dev) }
                    .testTag("bt_paired_device_${dev.address}")
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(dev.name, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text(dev.address, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (isSelected) {
                        Icon(Icons.Default.CheckCircle, contentDescription = "مختارة", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun BlePrinterConfigContent(
    printerPrefs: PrinterPreferencesData,
    bleHasPermissions: Boolean,
    isScanning: Boolean,
    bleDevices: List<BlePrinterDeviceInfo>,
    bleStatusMessage: String?,
    onRequestPermissionsAndScan: () -> Unit,
    onSelectDevice: (BlePrinterDeviceInfo) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Text(
                    text = "تجريبي",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Text(
                text = "يدعم الطابعات الحرارية التي تعمل عبر Bluetooth Low Energy (GATT).",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        OutlinedButton(
            onClick = onRequestPermissionsAndScan,
            enabled = !isScanning,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("scan_ble_printers_button")
        ) {
            if (isScanning) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Default.BluetoothSearching, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                when {
                    isScanning -> "جاري البحث عن طابعات BLE..."
                    !bleHasPermissions -> "منح الصلاحية والبحث عن طابعات BLE"
                    else -> "بحث عن طابعات BLE (8 ثوانٍ)"
                }
            )
        }

        if (bleStatusMessage != null) {
            Text(
                text = bleStatusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        bleDevices.forEach { dev ->
            val isSelected = printerPrefs.bleAddress.equals(dev.address, ignoreCase = true)
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    width = if (isSelected) 1.5.dp else 1.dp,
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectDevice(dev) }
                    .testTag("ble_device_${dev.address}")
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(dev.name, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text(dev.address, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (isSelected) {
                        Icon(Icons.Default.CheckCircle, contentDescription = "مختارة", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun WifiPrinterConfigContent(
    wifiHostInput: String,
    wifiPortInput: String,
    isScanning: Boolean,
    isDiscoveringNsd: Boolean,
    discoveredHosts: List<String>,
    discoveredNsdPrinters: List<DiscoveredNsdPrinter>,
    scanStatusMessage: String?,
    onHostChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onScanNetwork: () -> Unit,
    onDiscoverNsd: () -> Unit,
    onSelectDiscoveredIp: (String) -> Unit,
    onSelectNsdPrinter: (DiscoveredNsdPrinter) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = wifiHostInput,
                onValueChange = onHostChange,
                label = { Text("عنوان IP للطابعة") },
                placeholder = { Text("192.168.1.200") },
                singleLine = true,
                modifier = Modifier
                    .weight(0.68f)
                    .testTag("printer_wifi_host_input")
            )
            OutlinedTextField(
                value = wifiPortInput,
                onValueChange = onPortChange,
                label = { Text("المنفذ") },
                placeholder = { Text("9100") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier
                    .weight(0.32f)
                    .testTag("printer_wifi_port_input")
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onScanNetwork,
                enabled = !isScanning && !isDiscoveringNsd,
                modifier = Modifier
                    .weight(1f)
                    .testTag("scan_network_printers_button")
            ) {
                if (isScanning) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.WifiFind, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (isScanning) "جاري البحث..." else "بحث في الشبكة (منفذ 9100)", fontSize = 12.sp)
            }

            OutlinedButton(
                onClick = onDiscoverNsd,
                enabled = !isScanning && !isDiscoveringNsd,
                modifier = Modifier
                    .weight(1f)
                    .testTag("discover_nsd_printers_button")
            ) {
                if (isDiscoveringNsd) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (isDiscoveringNsd) "جاري الاكتشاف..." else "اكتشاف تلقائي (NSD)", fontSize = 12.sp)
            }
        }

        if (scanStatusMessage != null) {
            Text(
                text = scanStatusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        discoveredNsdPrinters.forEach { nsd ->
            val isSelected = wifiHostInput.trim() == nsd.host && wifiPortInput.trim() == nsd.port.toString()
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectNsdPrinter(nsd) }
                    .testTag("nsd_printer_${nsd.host}_${nsd.port}")
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(nsd.name, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text(
                            text = "${nsd.host}:${nsd.port} (${nsd.serviceType})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (isSelected) {
                        Icon(Icons.Default.CheckCircle, contentDescription = "مختارة", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }

        discoveredHosts.forEach { ip ->
            val isSelected = wifiHostInput.trim() == ip
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectDiscoveredIp(ip) }
                    .testTag("discovered_wifi_host_$ip")
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("طابعة شبكة: $ip:${wifiPortInput.ifBlank { "9100" }}", fontWeight = FontWeight.Medium)
                    if (isSelected) {
                        Icon(Icons.Default.CheckCircle, contentDescription = "مختارة", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun UsbPrinterConfigContent(
    printerPrefs: PrinterPreferencesData,
    showAllDevices: Boolean,
    usbDevices: List<UsbPrinterDeviceInfo>,
    onToggleShowAll: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onSelectDevice: (UsbPrinterDeviceInfo) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "إظهار كل أجهزة USB المتصلة (تجاوز فلتر فئة الطابعة 7)",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = showAllDevices,
                onCheckedChange = onToggleShowAll,
                modifier = Modifier.testTag("usb_show_all_devices_switch")
            )
        }

        OutlinedButton(
            onClick = onRefresh,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("refresh_usb_devices_button")
        ) {
            Icon(Icons.Default.Usb, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("تحديث أجهزة USB المتصلة")
        }

        if (usbDevices.isEmpty()) {
            Text(
                text = "لا توجد طابعات USB متصلة حالياً. وصّل الطابعة عبر كابل OTG ثم اضغط تحديث.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            usbDevices.forEach { dev ->
                val isSelected = (printerPrefs.usbVendorId == dev.vendorId && printerPrefs.usbProductId == dev.productId) ||
                    (printerPrefs.usbDeviceName.isNotBlank() && printerPrefs.usbDeviceName == dev.deviceName)
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectDevice(dev) }
                        .testTag("usb_device_${dev.vendorId}_${dev.productId}")
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(dev.label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text(
                                text = if (dev.hasPermission) "الصلاحية ممنوحة" else "اضغط للاختيار وطلب صلاحية USB",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (dev.hasPermission) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (isSelected) {
                            Icon(Icons.Default.CheckCircle, contentDescription = "مختارة", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PrinterToggleRow(
    label: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
fun ThermalPrintingProgressBanner(
    modifier: Modifier = Modifier
) {
    val isPrinting by PrintCoordinator.isPrinting.collectAsStateWithLifecycle()
    if (!isPrinting) return

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .testTag("active_print_banner")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "جاري الطباعة الحرارية المباشرة...",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            OutlinedButton(
                onClick = { PrintCoordinator.cancelCurrentPrint() },
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("active_print_cancel_button")
            ) {
                Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("إلغاء الطباعة", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun FailedPrintRetryBanner(
    failedState: FailedPrintState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
        modifier = modifier
            .fillMaxWidth()
            .testTag("printer_error_banner")
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        Icons.Default.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = failedState.message,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("printer_error_dismiss_button")
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "إغلاق",
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            if (failedState.mayDuplicateOnRetry) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("printer_duplicate_warning")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (failedState.partialBytesSent > 0) {
                                "قد تُطبع نسخة مكررة عند الإعادة (تم إرسال ${failedState.partialBytesSent} بايت قبل التوقف)."
                            } else {
                                "قد تُطبع نسخة مكررة عند الإعادة."
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Button(
                    onClick = { failedState.retry() },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("printer_retry_button")
                ) {
                    Icon(Icons.Default.Replay, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("إعادة المحاولة", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

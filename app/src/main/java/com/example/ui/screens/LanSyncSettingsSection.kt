package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.Intent
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.MatgariApp
import com.example.cloud.lan.DiscoveredLanHub
import com.example.cloud.lan.LanConnectionState
import com.example.cloud.lan.LanHubForegroundService
import com.example.cloud.lan.LanNsdHelper
import com.example.cloud.lan.LanPairingPayload
import com.example.cloud.lan.LanQrCodeHelper
import com.example.cloud.lan.LanTlsClient
import com.example.cloud.lan.LanTlsIdentity
import com.example.cloud.lan.LanTlsServer
import com.example.data.model.LanDeviceRole
import com.example.data.model.LanPeerEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.components.BarcodeScannerDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * قسم المزامنة المحلية عبر الواي فاي (بدون إنترنت) داخل صفحة إعدادات المزامنة.
 * يعمل بجانب Google Drive دون تعديل أو تعطيل مزامنة السحابة.
 */
@Composable
fun LanSyncSettingsSection(
    currentUser: UserEntity?,
    onRequestNotificationPermission: () -> Unit = {},
    onNavigateToPairedDevices: () -> Unit = {}
) {
    val context = LocalContext.current
    val app = context.applicationContext as? MatgariApp ?: return
    val scope = rememberCoroutineScope()

    val coordinator = remember(app) { app.lanSyncCoordinator }
    val prefs = remember(app) { app.lanSyncPrefs }
    val pairingManager = remember(app) { app.lanPairingManager }
    val hubState by LanHubForegroundService.state.collectAsStateWithLifecycle()
    val lanRuntimeStatus by remember(coordinator) { coordinator.runtimeStatus }
        .collectAsStateWithLifecycle()
    val peers by remember(coordinator) { coordinator.observePeers() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val unackedRejectedCount by remember(coordinator) { coordinator.observeUnacknowledgedRejectedCount() }
        .collectAsStateWithLifecycle(initialValue = 0)
    var isBatteryOptimizationIgnored by remember {
        mutableStateOf(LanHubForegroundService.isBatteryOptimizationIgnored(context))
    }
    var showBatteryOptDialog by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isBatteryOptimizationIgnored = LanHubForegroundService.isBatteryOptimizationIgnored(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val isAdmin = currentUser == null || currentUser.role == UserRole.ADMIN.name
    val isStrictAdmin = currentUser?.role == UserRole.ADMIN.name

    var hubToggleChecked by remember { mutableStateOf(prefs.hubModeEnabled || hubState.isRunning) }
    var isPairedToHub by remember { mutableStateOf(prefs.isPairedToHub) }
    var pairedHubName by remember { mutableStateOf(prefs.pairedHubName) }
    var pairedHubHost by remember { mutableStateOf(prefs.pairedHubHost) }
    var pairedHubPort by remember { mutableStateOf(prefs.pairedHubPort) }
    var pairedHubFp by remember { mutableStateOf(prefs.pairedHubFingerprint) }
    var statusMessageAr by remember { mutableStateOf(prefs.lastSyncStatusAr) }
    var errorMessageAr by remember { mutableStateOf(prefs.lastErrorAr) }
    var lastSyncAtMs by remember { mutableStateOf(prefs.lastSyncAtMs) }
    var pendingDriveRelayCount by remember { mutableStateOf(0) }
    var isBusy by remember { mutableStateOf(false) }

    var showQrDialog by remember { mutableStateOf(false) }
    var selectedPairingRole by remember { mutableStateOf(LanDeviceRole.CASHIER) }
    var activePairingPayload by remember { mutableStateOf<LanPairingPayload?>(null) }
    var showScannerDialog by remember { mutableStateOf(false) }
    var peerToRevoke by remember { mutableStateOf<LanPeerEntity?>(null) }
    var showUnpairConfirm by remember { mutableStateOf(false) }
    var discoveredHub by remember { mutableStateOf<DiscoveredLanHub?>(null) }
    var pendingSnapshotConfirmSummary by remember { mutableStateOf<com.example.cloud.StoreDataSummary?>(null) }
    var pendingSnapshotClient by remember { mutableStateOf<LanTlsClient?>(null) }

    LaunchedEffect(hubState.isRunning, peers) {
        hubToggleChecked = hubState.isRunning || prefs.hubModeEnabled
        pendingDriveRelayCount = coordinator.countPendingDriveRelay()
    }

    // Live NSD discovery when paired as a Peer device
    DisposableEffect(isPairedToHub, prefs.pairedHubId, hubState.isRunning) {
        val targetHubId = prefs.pairedHubId
        if (!isPairedToHub || hubState.isRunning || targetHubId.isNullOrBlank()) {
            discoveredHub = null
            onDispose { }
        } else {
            val nsd = LanNsdHelper(context)
            nsd.startDiscovery(
                targetHubDeviceId = targetHubId,
                onHubFound = { found ->
                    discoveredHub = found
                    prefs.pairedHubHost = found.host
                    prefs.pairedHubPort = found.port
                    pairedHubHost = found.host
                    pairedHubPort = found.port
                },
                onHubLost = { lostName ->
                    if (discoveredHub?.serviceName == lostName) {
                        discoveredHub = null
                    }
                }
            )
            onDispose {
                nsd.stopDiscovery()
            }
        }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        LanHubForegroundService.start(context)
    }

    val refreshPairingSession: (LanDeviceRole) -> Unit = { role ->
        selectedPairingRole = role
        val port = if (hubState.port > 0) hubState.port else prefs.hubPort
        val host = hubState.hostIp ?: LanTlsServer.findLocalLanIpv4() ?: "127.0.0.1"
        activePairingPayload = pairingManager.createSession(
            hubDeviceId = app.deviceIdentity.deviceId,
            hubDeviceName = app.deviceIdentity.deviceName,
            storeId = app.cloudSyncPrefs.linkedStoreId,
            host = host,
            port = port,
            certFingerprintSha256 = app.lanTlsIdentity.fingerprintSha256,
            targetDeviceRole = role
        )
    }

    val runPeerSyncNow: () -> Unit = {
        if (!isBusy) {
            isBusy = true
            errorMessageAr = null
            scope.launch {
                if (prefs.needsInitialSnapshot) {
                    errorMessageAr = "يلزم استكمال تنزيل نسخة المتجر الكاملة أولاً قبل المزامنة التزايدية."
                    isBusy = false
                    return@launch
                }
                val fresh = discoveredHub
                if (fresh != null) {
                    prefs.pairedHubHost = fresh.host
                    prefs.pairedHubPort = fresh.port
                }
                val res = app.lanPeerAutoSyncController.triggerSyncOnce(rediscoverOnFailure = true)
                if (res == null) {
                    errorMessageAr = "تعذّر العثور على عنوان الجهاز الرئيسي على الواي فاي."
                } else {
                    statusMessageAr = res.messageAr
                    errorMessageAr = if (res.ok) null else res.messageAr
                }
                lastSyncAtMs = prefs.lastSyncAtMs
                isBusy = false
            }
        }
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("lan_sync_section_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Wifi,
                    contentDescription = "المزامنة المحلية عبر الواي فاي",
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "المزامنة المحلية (واي فاي بدون إنترنت)",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "تبادل مشفّر وموثّق بين أجهزة المتجر على نفس الراوتر بجانب Google Drive.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (!errorMessageAr.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("lan_sync_error_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.WifiOff,
                            contentDescription = "تنبيه المزامنة المحلية",
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = errorMessageAr.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            } else if (!statusMessageAr.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = statusMessageAr.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            if (!hubState.errorAr.isNullOrBlank()) {
                Text(
                    text = hubState.errorAr.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            // Hub section (Admin only)
            if (isAdmin) {
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "تشغيل كجهاز رئيسي (Hub)",
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                        )
                        val hostLabel = hubState.hostIp ?: "جارٍ انتظار اتصال الواي فاي"
                        Text(
                            text = if (hubState.isRunning) {
                                "الخدمة نشطة ($hostLabel:${hubState.port})"
                            } else {
                                "الخدمة متوقفة — فعّلها ليتمكن الكاشير من الاتصال بهذا الجهاز"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (hubState.isRunning) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = hubState.isRunning,
                        onCheckedChange = { enable ->
                            hubToggleChecked = enable
                            if (enable) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.POST_NOTIFICATIONS
                                    ) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    onRequestNotificationPermission()
                                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    LanHubForegroundService.startSafe(context)
                                }
                                if (!LanHubForegroundService.isBatteryOptimizationIgnored(context)) {
                                    isBatteryOptimizationIgnored = false
                                    showBatteryOptDialog = true
                                }
                            } else {
                                pairingManager.clearSession()
                                LanHubForegroundService.stop(context)
                            }
                        },
                        modifier = Modifier.testTag("lan_hub_mode_switch")
                    )
                }

                if (hubState.isRunning) {
                    Button(
                        onClick = {
                            refreshPairingSession(selectedPairingRole)
                            showQrDialog = true
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("lan_show_qr_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.QrCode2,
                            contentDescription = "عرض رمز QR للربط"
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("عرض رمز QR لربط جهاز جديد")
                    }

                    if (!isBatteryOptimizationIgnored) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("lan_battery_opt_banner")
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.BatteryAlert,
                                        contentDescription = "تنبيه تحسين البطارية",
                                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "لضمان عدم توقف الخادم عند قفل الشاشة، استثنِ التطبيق من توفير البطارية.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer
                                    )
                                }
                                OutlinedButton(
                                    onClick = { showBatteryOptDialog = true },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("lan_battery_opt_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.BatterySaver,
                                        contentDescription = "إعداد استثناء البطارية"
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("استثناء من تحسين البطارية")
                                }
                            }
                        }
                    }

                    if (pendingDriveRelayCount > 0) {
                        Text(
                            text = "تغييرات محلية بانتظار الترحيل إلى Google Drive: $pendingDriveRelayCount",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }

                if (isStrictAdmin) {
                    OutlinedButton(
                        onClick = onNavigateToPairedDevices,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("lan_open_paired_devices_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Devices,
                            contentDescription = "الأجهزة المربوطة"
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("الأجهزة المربوطة (${peers.count { !it.revoked }})")
                        if (unackedRejectedCount > 0) {
                            Spacer(Modifier.width(8.dp))
                            Badge(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ) {
                                Text("$unackedRejectedCount")
                            }
                        }
                    }
                }

                if (peers.isNotEmpty()) {
                    Text(
                        text = "الأجهزة المربوطة (${peers.count { !it.revoked }})",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    for (peer in peers) {
                        LanPeerRow(
                            peer = peer,
                            onRevokeClick = { peerToRevoke = peer }
                        )
                    }
                }
            }

            // Peer section (connecting to a Hub)
            if (!hubState.isRunning) {
                HorizontalDivider()
                if (isPairedToHub) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (discoveredHub != null) Icons.Default.CheckCircle else Icons.Default.Schedule,
                                contentDescription = if (discoveredHub != null) "الجهاز الرئيسي متاح" else "بانتظار ظهور الرئيسي",
                                tint = if (discoveredHub != null) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "مربوط بـ: ${pairedHubName ?: "الجهاز الرئيسي"} (جهاز #${app.deviceIdentity.deviceIndex})",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                        }
                        val connState = lanRuntimeStatus.connectionState
                        val connLabel = when (connState) {
                            LanConnectionState.CONNECTED -> "متصل"
                            LanConnectionState.RETRYING -> {
                                val sec = (lanRuntimeStatus.nextRetryDelayMs / 1000L).coerceAtLeast(1L)
                                "بيعيد المحاولة (محاولة ${lanRuntimeStatus.retryAttempt} • بعد $sec ث)"
                            }
                            LanConnectionState.DISCONNECTED -> "غير متصل"
                        }
                        val connBg = when (connState) {
                            LanConnectionState.CONNECTED -> MaterialTheme.colorScheme.primaryContainer
                            LanConnectionState.RETRYING -> MaterialTheme.colorScheme.tertiaryContainer
                            LanConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.75f)
                        }
                        val connFg = when (connState) {
                            LanConnectionState.CONNECTED -> MaterialTheme.colorScheme.onPrimaryContainer
                            LanConnectionState.RETRYING -> MaterialTheme.colorScheme.onTertiaryContainer
                            LanConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.onErrorContainer
                        }
                        val connIcon = when (connState) {
                            LanConnectionState.CONNECTED -> Icons.Default.CheckCircle
                            LanConnectionState.RETRYING -> Icons.Default.Sync
                            LanConnectionState.DISCONNECTED -> Icons.Default.WifiOff
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = connBg,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("lan_peer_connection_status_card")
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = connIcon,
                                        contentDescription = connLabel,
                                        tint = connFg,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = connLabel,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = connFg
                                    )
                                }
                                val effectiveLastSync = maxOf(lastSyncAtMs, lanRuntimeStatus.lastSyncAtMs)
                                if (effectiveLastSync > 0L) {
                                    Text(
                                        text = "آخر نجاح: ${formatLanTimestamp(effectiveLastSync)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = connFg
                                    )
                                }
                                val failureReason = lanRuntimeStatus.lastFailureReasonAr
                                if (connState != LanConnectionState.CONNECTED && !failureReason.isNullOrBlank()) {
                                    Text(
                                        text = "السبب: $failureReason",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = connFg
                                    )
                                }
                            }
                        }

                        val endpointText = buildString {
                            append(discoveredHub?.host ?: pairedHubHost ?: "—")
                            append(":")
                            append(discoveredHub?.port ?: pairedHubPort)
                            if (!pairedHubFp.isNullOrBlank()) {
                                append(" • بصمة ")
                                append(LanTlsIdentity.formatFingerprintShort(pairedHubFp.orEmpty()))
                            }
                        }
                        Text(
                            text = endpointText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = runPeerSyncNow,
                                enabled = !isBusy,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("lan_sync_now_btn")
                            ) {
                                if (isBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(Icons.Default.Sync, contentDescription = "مزامنة محلية الآن")
                                }
                                Spacer(Modifier.width(6.dp))
                                Text("مزامنة الآن")
                            }
                            OutlinedButton(
                                onClick = { showUnpairConfirm = true },
                                enabled = !isBusy,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("lan_unpair_btn")
                            ) {
                                Text("فصل")
                            }
                        }
                    }
                } else {
                    OutlinedButton(
                        onClick = { showScannerDialog = true },
                        enabled = !isBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("lan_scan_qr_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.QrCodeScanner,
                            contentDescription = "مسح رمز QR للاتصال بجهاز رئيسي"
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("الاتصال بجهاز رئيسي (مسح QR)")
                    }
                }
            }
        }
    }

    if (showBatteryOptDialog) {
        AlertDialog(
            onDismissRequest = { showBatteryOptDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Default.BatterySaver,
                    contentDescription = "استثناء البطارية"
                )
            },
            title = { Text("استثناء من تحسين البطارية") },
            text = {
                Text(
                    "لتفادي انقطاع المزامنة المحلية عندما تُقفل شاشة الجهاز الرئيسي، " +
                        "يحتاج التطبيق إلى استثناء من تحسين البطارية (توفير الطاقة) " +
                        "حتى يظل خادم الواي فاي يعمل بثبات طوال اليوم."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showBatteryOptDialog = false
                        runCatching {
                            context.startActivity(LanHubForegroundService.createBatteryOptimizationIntent(context))
                        }.onFailure {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }
                        }
                    },
                    modifier = Modifier.testTag("lan_battery_opt_confirm_btn")
                ) {
                    Text("فتح الإعدادات")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showBatteryOptDialog = false },
                    modifier = Modifier.testTag("lan_battery_opt_dismiss_btn")
                ) {
                    Text("لاحقاً")
                }
            }
        )
    }

    if (showQrDialog && activePairingPayload != null) {
        LanPairingQrDialog(
            payload = activePairingPayload!!,
            selectedRole = selectedPairingRole,
            onRoleSelected = { newRole -> refreshPairingSession(newRole) },
            onRenew = { refreshPairingSession(selectedPairingRole) },
            onDismiss = {
                showQrDialog = false
            }
        )
    }

    if (showScannerDialog) {
        BarcodeScannerDialog(
            products = emptyList(),
            onBarcodeScanned = { raw ->
                showScannerDialog = false
                val parsed = LanPairingPayload.parseQrJson(raw)
                if (parsed == null) {
                    errorMessageAr = "رمز QR غير صالح للربط المحلي بتطبيق متجري."
                    return@BarcodeScannerDialog
                }
                isBusy = true
                errorMessageAr = null
                scope.launch {
                    val client = LanTlsClient(
                        host = parsed.host,
                        port = parsed.port,
                        pinnedFingerprintSha256 = parsed.certFingerprintSha256
                    )
                    val res = coordinator.pairWithHub(parsed, client)
                    isPairedToHub = prefs.isPairedToHub
                    pairedHubName = prefs.pairedHubName
                    pairedHubHost = prefs.pairedHubHost
                    pairedHubPort = prefs.pairedHubPort
                    pairedHubFp = prefs.pairedHubFingerprint
                    if (!res.ok) {
                        statusMessageAr = res.messageAr
                        errorMessageAr = res.messageAr
                        isBusy = false
                        return@launch
                    }
                    val snapRes = coordinator.pullAndApplyInitialSnapshot(
                        transport = client,
                        userConfirmedOverwrite = false
                    )
                    if (snapRes.needsConfirmation) {
                        pendingSnapshotConfirmSummary = snapRes.localSummary
                        pendingSnapshotClient = client
                        statusMessageAr = snapRes.messageAr
                        errorMessageAr = null
                        isBusy = false
                    } else if (snapRes.ok) {
                        app.ensureLanPeerAutoSyncHooksRegistered()
                        statusMessageAr = snapRes.messageAr
                        errorMessageAr = null
                        lastSyncAtMs = prefs.lastSyncAtMs
                        isBusy = false
                        runPeerSyncNow()
                    } else {
                        statusMessageAr = snapRes.messageAr
                        errorMessageAr = snapRes.messageAr
                        isBusy = false
                    }
                }
            },
            onDismiss = { showScannerDialog = false }
        )
    }

    val confirmSummary = pendingSnapshotConfirmSummary
    val confirmClient = pendingSnapshotClient
    if (confirmSummary != null && confirmClient != null) {
        AlertDialog(
            onDismissRequest = { /* يجب اختيار إما أخذ نسخة واستبدال أو إلغاء الربط */ },
            icon = {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = "بيانات محلية موجودة",
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("هذا الجهاز يحتوي على بيانات محلية") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "لم يتم مسح أي بيانات بعد. لإكمال الربط المحلي ونقل نسخة متسقة من بيانات الجهاز الرئيسي، سيتم أولاً أخذ نسخة احتياطية موثقة على هذا الجهاز قبل الاستبدال."
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "الأصناف: ${confirmSummary.productsCount} • العملاء: ${confirmSummary.customersCount}\nالمبيعات: ${confirmSummary.salesCount} • المشتريات: ${confirmSummary.purchasesCount}",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingSnapshotConfirmSummary = null
                        pendingSnapshotClient = null
                        isBusy = true
                        errorMessageAr = null
                        scope.launch {
                            val snapRes = coordinator.pullAndApplyInitialSnapshot(
                                transport = confirmClient,
                                userConfirmedOverwrite = true
                            )
                            statusMessageAr = snapRes.messageAr
                            errorMessageAr = if (snapRes.ok) null else snapRes.messageAr
                            lastSyncAtMs = prefs.lastSyncAtMs
                            isBusy = false
                            if (snapRes.ok) {
                                app.ensureLanPeerAutoSyncHooksRegistered()
                                runPeerSyncNow()
                            }
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("lan_snapshot_confirm_replace_btn")
                ) {
                    Text("أخذ نسخة احتياطية واستبدال")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingSnapshotConfirmSummary = null
                        pendingSnapshotClient = null
                        prefs.clearPairing()
                        coordinator.refreshRuntimeStatus()
                        isPairedToHub = false
                        pairedHubName = null
                        pairedHubHost = null
                        pairedHubFp = null
                        discoveredHub = null
                        statusMessageAr = "تم إلغاء الربط والاحتفاظ بالبيانات المحلية كما هي."
                        errorMessageAr = null
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("lan_snapshot_cancel_keep_btn")
                ) {
                    Text("إلغاء والاحتفاظ بالبيانات")
                }
            }
        )
    }

    val pendingRevoke = peerToRevoke
    if (pendingRevoke != null) {
        AlertDialog(
            onDismissRequest = { peerToRevoke = null },
            title = { Text("إلغاء ربط الجهاز") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("هل تريد إلغاء ربط «${pendingRevoke.deviceName}»؟ لن يتمكن من المزامنة المحلية بعد الآن إلا بإعادة مسح QR جديد.")
                    Text(
                        text = LAN_REVOKE_IMPACT_NOTE_AR,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            coordinator.revokePeer(pendingRevoke.deviceId)
                            peerToRevoke = null
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("lan_confirm_revoke_btn")
                ) {
                    Text("إلغاء الجهاز")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { peerToRevoke = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("تراجع")
                }
            }
        )
    }

    if (showUnpairConfirm) {
        AlertDialog(
            onDismissRequest = { showUnpairConfirm = false },
            title = { Text("فصل الجهاز عن الرئيسي") },
            text = { Text("لن تتم المزامنة المحلية حتى تعيد ربط هذا الجهاز برمز QR من الجهاز الرئيسي.") },
            confirmButton = {
                Button(
                    onClick = {
                        prefs.clearPairing()
                        coordinator.refreshRuntimeStatus()
                        isPairedToHub = false
                        pairedHubName = null
                        pairedHubHost = null
                        pairedHubFp = null
                        discoveredHub = null
                        statusMessageAr = "تم فصل الجهاز عن الرئيسي"
                        showUnpairConfirm = false
                    },
                    modifier = Modifier.testTag("lan_confirm_unpair_btn")
                ) {
                    Text("فصل")
                }
            },
            dismissButton = {
                TextButton(onClick = { showUnpairConfirm = false }) {
                    Text("إلغاء")
                }
            }
        )
    }
}

@Composable
private fun LanPeerRow(
    peer: LanPeerEntity,
    onRevokeClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("lan_peer_row_${peer.deviceIndex}")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (peer.revoked) Icons.Default.Block else Icons.Default.PhoneAndroid,
                contentDescription = if (peer.revoked) "جهاز ملغى" else "جهاز مربوط",
                tint = if (peer.revoked) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                }
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${peer.deviceName} (#${peer.deviceIndex})",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                )
                val roleLabel = LanDeviceRole.fromString(peer.deviceRole).labelAr
                val subtitle = if (peer.revoked) {
                    "ملغى — محظور من الاتصال • $roleLabel"
                } else if (peer.lastSeenAt > 0L) {
                    "$roleLabel • آخر اتصال: ${formatLanTimestamp(peer.lastSeenAt)}"
                } else {
                    "$roleLabel • بانتظار أول مزامنة"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!peer.revoked) {
                TextButton(
                    onClick = onRevokeClick,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("lan_revoke_peer_btn_${peer.deviceIndex}")
                ) {
                    Text("إلغاء")
                }
            }
        }
    }
}

@Composable
private fun LanPairingQrDialog(
    payload: LanPairingPayload,
    selectedRole: LanDeviceRole,
    onRoleSelected: (LanDeviceRole) -> Unit,
    onRenew: () -> Unit,
    onDismiss: () -> Unit
) {
    val qrBitmap = remember(payload.pairingToken, payload.expiresAtMs) {
        LanQrCodeHelper.generateQrBitmap(payload.toQrJson(), sizePx = 560)
    }
    var remainingSeconds by remember(payload.expiresAtMs) {
        mutableIntStateOf(((payload.expiresAtMs - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0))
    }

    LaunchedEffect(payload.expiresAtMs) {
        while (remainingSeconds > 0) {
            delay(1000L)
            remainingSeconds = ((payload.expiresAtMs - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .testTag("lan_pairing_qr_dialog"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "امسح الرمز من الجهاز الفرعي",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = "اختر نوع الجهاز — تُطبَّق صلاحيته على الرئيسي بالتقاطع مع المستخدم:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LanDeviceRole.entries.forEach { role ->
                        FilterChip(
                            selected = selectedRole == role,
                            onClick = { onRoleSelected(role) },
                            label = { Text(role.labelAr) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("lan_qr_role_${role.name.lowercase()}")
                        )
                    }
                }

                if (qrBitmap != null && remainingSeconds > 0) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "رمز QR للربط المحلي",
                        modifier = Modifier
                            .size(220.dp)
                            .testTag("lan_pairing_qr_image")
                    )
                } else {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.size(220.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "انتهت صلاحية الرمز\nاضغط تجديد",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }

                Text(
                    text = if (remainingSeconds > 0) {
                        "ينتهي خلال ${remainingSeconds} ثانية"
                    } else {
                        "انتهى الرمز المؤقت"
                    },
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = if (remainingSeconds > 15) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )

                Text(
                    text = "البصمة: ${LanTlsIdentity.formatFingerprintShort(payload.certFingerprintSha256)}\nالعنوان: ${payload.host}:${payload.port}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onRenew,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("lan_renew_qr_btn")
                    ) {
                        Text("تجديد الرمز")
                    }
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("lan_close_qr_btn")
                    ) {
                        Text("إغلاق")
                    }
                }
            }
        }
    }
}

private fun formatLanTimestamp(millis: Long): String {
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(millis))
}

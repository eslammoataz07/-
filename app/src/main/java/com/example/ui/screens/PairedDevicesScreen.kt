package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.MatgariApp
import com.example.cloud.SyncTableRegistry
import com.example.data.model.LanDeviceRole
import com.example.data.model.LanPeerEntity
import com.example.data.model.LanRejectedOperationEntity
import com.example.data.model.Permissions
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal const val LAN_REVOKE_IMPACT_NOTE_AR =
    "إلغاء الجهاز يوقف مفتاحه ويمنع أي اتصال محلي جديد فوراً، لكنه لا يمسح البيانات الموجودة على الجهاز ولا يوقف مزامنة Google Drive إذا كان مربوطاً بنفس الحساب."

/**
 * شاشة «الأجهزة المربوطة» على الجهاز الرئيسي — للمدير فقط.
 * تعرض الأجهزة الفرعية (الاسم، النوع: كاشير/مخزن/مدير، آخر اتصال) وسجل العمليات المرفوضة،
 * وتتيح تعديل صلاحية نوع الجهاز أو إلغاء مفتاحه فوراً.
 */
@Composable
fun PairedDevicesScreen(
    currentUser: UserEntity?,
    allUsers: List<UserEntity> = emptyList(),
    onBack: () -> Unit
) {
    val isAdmin = currentUser?.role == UserRole.ADMIN.name
    if (!isAdmin) {
        PairedDevicesAccessDenied(onBack = onBack)
        return
    }

    val context = LocalContext.current
    val app = context.applicationContext as? MatgariApp ?: return
    val coordinator = remember(app) { app.lanSyncCoordinator }
    val scope = rememberCoroutineScope()

    val peers by remember(coordinator) { coordinator.observePeers() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val rejectedOps by remember(coordinator) { coordinator.observeRejectedOperations(200) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val unackedCount by remember(coordinator) { coordinator.observeUnacknowledgedRejectedCount() }
        .collectAsStateWithLifecycle(initialValue = 0)

    val userNamesById = remember(allUsers) {
        allUsers.associate { it.id to it.fullName.ifBlank { it.username } }
    }

    var peerToRevoke by remember { mutableStateOf<LanPeerEntity?>(null) }
    var peerForRoleChange by remember { mutableStateOf<LanPeerEntity?>(null) }
    var showAcknowledgedRejected by remember { mutableStateOf(true) }
    var actionFeedbackAr by remember { mutableStateOf<String?>(null) }
    var actionFeedbackIsError by remember { mutableStateOf(false) }
    var busyRejectedId by remember { mutableStateOf<Long?>(null) }

    val visibleRejected = remember(rejectedOps, showAcknowledgedRejected) {
        if (showAcknowledgedRejected) rejectedOps else rejectedOps.filter { !it.acknowledged }
    }

    val activePeersCount = remember(peers) { peers.count { !it.revoked } }
    val revokedPeersCount = remember(peers) { peers.count { it.revoked } }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("paired_devices_screen")
    ) {
        item {
            SettingsBackRow(title = "الأجهزة المربوطة", onBack = onBack)
        }

        // Security & Revoke policy explanation banner
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("paired_devices_policy_banner")
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = "تطبيق الصلاحيات على الجهاز الرئيسي",
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "الصلاحية الفعلية = صلاحية الجهاز ∩ صلاحية المستخدم",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                    Text(
                        text = "يطبق الجهاز الرئيسي هذا الشرط عند استقبال كل عملية ولا يكتفي بالواجهة. أي عملية مرفوضة تُسجّل أدناه ولا تضيع في صمت.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        text = LAN_REVOKE_IMPACT_NOTE_AR,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.9f)
                    )
                }
            }
        }

        // Summary counters row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PairedSummaryChip(
                    label = "نشط",
                    value = "$activePeersCount",
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.weight(1f)
                )
                PairedSummaryChip(
                    label = "ملغى",
                    value = "$revokedPeersCount",
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                PairedSummaryChip(
                    label = "مرفوضة جديدة",
                    value = "$unackedCount",
                    containerColor = if (unackedCount > 0) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (unackedCount > 0) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("paired_devices_unacked_count")
                )
            }
        }

        // Paired devices header
        item {
            Text(
                text = "الأجهزة المسجّلة (${peers.size})",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
        }

        if (peers.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("paired_devices_empty_card")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Devices,
                            contentDescription = "لا توجد أجهزة مربوطة",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            text = "لا توجد أجهزة فرعية مربوطة بعد",
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                        )
                        Text(
                            text = "افتح قسم المزامنة المحلية لإنشاء رمز QR وربط جهاز كاشير أو مخزن أو مدير.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(peers, key = { it.deviceId }) { peer ->
                PairedDeviceDetailCard(
                    peer = peer,
                    onChangeRoleClick = { peerForRoleChange = peer },
                    onRevokeClick = { peerToRevoke = peer }
                )
            }
        }

        // Rejected operations section header
        item {
            HorizontalDivider(modifier = Modifier.padding(top = 6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "العمليات المرفوضة (${rejectedOps.size})",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    if (unackedCount > 0) {
                        Badge(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ) {
                            Text("$unackedCount")
                        }
                    }
                }
                if (unackedCount > 0) {
                    TextButton(
                        onClick = {
                            scope.launch { coordinator.acknowledgeAllRejectedOperations() }
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("paired_devices_ack_all_btn")
                    ) {
                        Text("تأكيد الكل")
                    }
                }
            }
        }

        if (!actionFeedbackAr.isNullOrBlank()) {
            item {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (actionFeedbackIsError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.primaryContainer
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rejected_op_feedback_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (actionFeedbackIsError) Icons.Default.ErrorOutline else Icons.Default.CheckCircleOutline,
                            contentDescription = "نتيجة الإجراء",
                            tint = if (actionFeedbackIsError) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            },
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = actionFeedbackAr.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (actionFeedbackIsError) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        if (rejectedOps.isNotEmpty()) {
            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = !showAcknowledgedRejected,
                        onClick = { showAcknowledgedRejected = false },
                        label = { Text("الجديدة فقط ($unackedCount)") },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("rejected_filter_unacked_chip")
                    )
                    FilterChip(
                        selected = showAcknowledgedRejected,
                        onClick = { showAcknowledgedRejected = true },
                        label = { Text("الكل (${rejectedOps.size})") },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("rejected_filter_all_chip")
                    )
                }
            }
        }

        if (visibleRejected.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rejected_operations_empty")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircleOutline,
                            contentDescription = "لا توجد عمليات مرفوضة",
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = if (rejectedOps.isEmpty()) {
                                "لا توجد عمليات مرفوضة مسجلة."
                            } else {
                                "تمت مراجعة جميع العمليات المرفوضة."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(visibleRejected, key = { it.id }) { op ->
                RejectedOperationCard(
                    op = op,
                    userDisplayName = op.userId?.let { userNamesById[it] ?: it } ?: "غير معروف",
                    isBusy = busyRejectedId == op.id,
                    onRetry = {
                        busyRejectedId = op.id
                        scope.launch {
                            val res = coordinator.retryRejectedOperation(op.id)
                            actionFeedbackAr = res.messageAr
                            actionFeedbackIsError = !res.ok
                            busyRejectedId = null
                        }
                    },
                    onAccept = {
                        val admin = currentUser ?: return@RejectedOperationCard
                        busyRejectedId = op.id
                        scope.launch {
                            val res = coordinator.acceptRejectedOperation(op.id, admin)
                            actionFeedbackAr = res.messageAr
                            actionFeedbackIsError = !res.ok
                            busyRejectedId = null
                        }
                    },
                    onAcknowledge = {
                        scope.launch { coordinator.acknowledgeRejectedOperation(op.id) }
                    }
                )
            }
        }
    }

    // Revoke confirmation dialog
    val pendingRevoke = peerToRevoke
    if (pendingRevoke != null) {
        AlertDialog(
            onDismissRequest = { peerToRevoke = null },
            icon = {
                Icon(
                    imageVector = Icons.Default.Block,
                    contentDescription = "إلغاء الجهاز",
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("إلغاء جهاز «${pendingRevoke.deviceName}»؟") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("سيتم إلغاء مفتاح هذا الجهاز فوراً ومنعه من أي اتصال أو مزامنة محلية جديدة.")
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = LAN_REVOKE_IMPACT_NOTE_AR,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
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
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("paired_devices_confirm_revoke_btn")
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

    // Role change dialog
    val roleTarget = peerForRoleChange
    if (roleTarget != null) {
        var selectedRole by remember(roleTarget.deviceId) {
            mutableStateOf(LanDeviceRole.fromString(roleTarget.deviceRole))
        }
        AlertDialog(
            onDismissRequest = { peerForRoleChange = null },
            title = { Text("تعديل نوع الجهاز «${roleTarget.deviceName}»") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "يسري التغيير فوراً على العملية التالية القادمة من الجهاز. تبقى الصلاحية الفعلية دائماً التقاطع مع صلاحية المستخدم.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LanDeviceRole.entries.forEach { role ->
                        val isSelected = selectedRole == role
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                }
                            ),
                            onClick = { selectedRole = role },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("paired_role_option_${role.name.lowercase()}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = null
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = role.labelAr,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Text(
                                        text = role.descriptionAr,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            coordinator.updatePeerRole(roleTarget.deviceId, selectedRole)
                            peerForRoleChange = null
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("paired_role_confirm_btn")
                ) {
                    Text("حفظ")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { peerForRoleChange = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("إلغاء")
                }
            }
        )
    }
}

@Composable
private fun PairedDevicesAccessDenied(onBack: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .testTag("paired_devices_access_denied"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Default.Lock,
            contentDescription = "ممنوع الوصول",
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(48.dp)
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "هذه الشاشة للمدير فقط",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "إدارة الأجهزة المربوطة ومراجعة العمليات المرفوضة متاحة لحساب المدير فقط.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onBack,
            modifier = Modifier.heightIn(min = 48.dp)
        ) {
            Text("رجوع")
        }
    }
}

@Composable
private fun PairedSummaryChip(
    label: String,
    value: String,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = contentColor
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor.copy(alpha = 0.85f)
            )
        }
    }
}

@Composable
private fun PairedDeviceDetailCard(
    peer: LanPeerEntity,
    onChangeRoleClick: () -> Unit,
    onRevokeClick: () -> Unit
) {
    val role = LanDeviceRole.fromString(peer.deviceRole)
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (peer.revoked) {
                MaterialTheme.colorScheme.surfaceContainerLow
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            }
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (peer.revoked) {
                MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("paired_device_card_${peer.deviceIndex}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = when {
                        peer.revoked -> Icons.Default.Block
                        role == LanDeviceRole.CASHIER -> Icons.Default.PointOfSale
                        role == LanDeviceRole.WAREHOUSE -> Icons.Default.Inventory2
                        else -> Icons.Default.AdminPanelSettings
                    },
                    contentDescription = role.labelAr,
                    tint = if (peer.revoked) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.size(28.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${peer.deviceName} (جهاز #${peer.deviceIndex})",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = when {
                            peer.revoked -> "الحالة: ملغى — محظور من الاتصال المحلي"
                            peer.lastSeenAt > 0L -> "آخر اتصال: ${formatPairedTimestamp(peer.lastSeenAt)}"
                            else -> "الحالة: مربوط — بانتظار أول اتصال"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (peer.revoked) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (peer.revoked) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.primaryContainer
                    }
                ) {
                    Text(
                        text = if (peer.revoked) "ملغى" else role.labelAr,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (peer.revoked) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = "نطاق الجهاز: ${role.descriptionAr}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!peer.revoked) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onChangeRoleClick,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("paired_device_role_btn_${peer.deviceIndex}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "تغيير نوع الجهاز",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("النوع: ${role.labelAr}")
                    }
                    Button(
                        onClick = onRevokeClick,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("paired_device_revoke_btn_${peer.deviceIndex}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Block,
                            contentDescription = "إلغاء الجهاز",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("إلغاء الجهاز")
                    }
                }
            }
        }
    }
}

@Composable
private fun RejectedOperationCard(
    op: LanRejectedOperationEntity,
    userDisplayName: String,
    isBusy: Boolean,
    onRetry: () -> Unit,
    onAccept: () -> Unit,
    onAcknowledge: () -> Unit
) {
    val roleLabel = LanDeviceRole.fromString(op.deviceRole).labelAr
    val permLabel = remember(op.requiredPermission) {
        if (op.requiredPermission == "ACTIVE_USER") "مستخدم نشط"
        else Permissions.getPermissionDescription(op.requiredPermission)
    }
    val tableLabel = remember(op.tableName) { tableNameArabicLabel(op.tableName) }
    val isAccepted = op.status == LanRejectedOperationEntity.STATUS_ACCEPTED
    val statusLabel = when (op.status) {
        LanRejectedOperationEntity.STATUS_ACCEPTED -> "تم القبول"
        LanRejectedOperationEntity.STATUS_RETRIED_FAILED -> "فشلت إعادة المحاولة"
        else -> "قيد المراجعة"
    }
    val canAct = !isAccepted && op.itemsJson.isNotBlank() && op.itemsJson != "[]"

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isAccepted) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
            } else if (op.acknowledged) {
                MaterialTheme.colorScheme.surfaceContainerLow
            } else {
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
            }
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (isAccepted) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            } else if (op.acknowledged) {
                MaterialTheme.colorScheme.outlineVariant
            } else {
                MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("rejected_op_card_${op.id}")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = when {
                            isAccepted -> Icons.Default.CheckCircle
                            op.acknowledged -> Icons.Default.Done
                            else -> Icons.Default.GppBad
                        },
                        contentDescription = statusLabel,
                        tint = when {
                            isAccepted -> MaterialTheme.colorScheme.primary
                            op.acknowledged -> MaterialTheme.colorScheme.onSurfaceVariant
                            else -> MaterialTheme.colorScheme.error
                        },
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "${op.deviceName} ($roleLabel)",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = when (op.status) {
                        LanRejectedOperationEntity.STATUS_ACCEPTED -> MaterialTheme.colorScheme.primaryContainer
                        LanRejectedOperationEntity.STATUS_RETRIED_FAILED -> MaterialTheme.colorScheme.errorContainer
                        else -> MaterialTheme.colorScheme.secondaryContainer
                    }
                ) {
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = when (op.status) {
                            LanRejectedOperationEntity.STATUS_ACCEPTED -> MaterialTheme.colorScheme.onPrimaryContainer
                            LanRejectedOperationEntity.STATUS_RETRIED_FAILED -> MaterialTheme.colorScheme.onErrorContainer
                            else -> MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }

            if (op.itemCount > 1) {
                Text(
                    text = "عملية كاملة (${op.itemCount} سجل)",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Text(
                text = op.reasonAr,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )

            Text(
                text = "الجدول: $tableLabel • المستخدم: $userDisplayName • الصلاحية: $permLabel • ${formatPairedTimestamp(op.createdAt)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (canAct || !op.acknowledged) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (canAct) {
                        OutlinedButton(
                            onClick = onRetry,
                            enabled = !isBusy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("rejected_op_retry_btn_${op.id}")
                        ) {
                            Text("إعادة المحاولة")
                        }
                        Button(
                            onClick = onAccept,
                            enabled = !isBusy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("rejected_op_accept_btn_${op.id}")
                        ) {
                            Text("قبول")
                        }
                    }
                    if (!op.acknowledged && !isAccepted) {
                        TextButton(
                            onClick = onAcknowledge,
                            enabled = !isBusy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("rejected_op_ack_btn_${op.id}")
                        ) {
                            Text("تمت المراجعة")
                        }
                    }
                }
            }
        }
    }
}

private fun tableNameArabicLabel(tableName: String): String = when (tableName) {
    SyncTableRegistry.TABLE_SALES,
    SyncTableRegistry.TABLE_SALE_ITEMS,
    SyncTableRegistry.TABLE_SALE_ITEM_MATERIALS -> "المبيعات"
    SyncTableRegistry.TABLE_RETURNS,
    SyncTableRegistry.TABLE_RETURN_ITEMS -> "المرتجعات"
    SyncTableRegistry.TABLE_ORDERS,
    SyncTableRegistry.TABLE_ORDER_ITEMS,
    SyncTableRegistry.TABLE_ORDER_ITEM_MATERIALS,
    SyncTableRegistry.TABLE_ORDER_SHIPMENTS -> "الطلبات"
    SyncTableRegistry.TABLE_PRODUCTS,
    SyncTableRegistry.TABLE_CATEGORIES,
    SyncTableRegistry.TABLE_SERVICE_RECIPE_ITEMS -> "الأصناف"
    SyncTableRegistry.TABLE_MEDIA_ASSETS -> "الوسائط والصور"
    SyncTableRegistry.TABLE_INVENTORY_COUNTS,
    SyncTableRegistry.TABLE_INVENTORY_COUNT_ITEMS -> "الجرد والمخزون"
    SyncTableRegistry.TABLE_DAMAGED_STOCK_ENTRIES -> "الهالك"
    SyncTableRegistry.TABLE_PURCHASES,
    SyncTableRegistry.TABLE_PURCHASE_ITEMS -> "المشتريات"
    SyncTableRegistry.TABLE_SUPPLIERS,
    SyncTableRegistry.TABLE_SUPPLIER_LEDGER -> "الموردين"
    SyncTableRegistry.TABLE_CUSTOMERS,
    SyncTableRegistry.TABLE_CUSTOMER_LEDGER -> "العملاء"
    SyncTableRegistry.TABLE_STOCK_MOVEMENTS -> "حركة المخزون"
    SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS -> "الحركات المالية"
    SyncTableRegistry.TABLE_EXPENSES -> "المصروفات"
    SyncTableRegistry.TABLE_INCOMES -> "الإيرادات"
    SyncTableRegistry.TABLE_ACCOUNTS -> "الخزائن والحسابات"
    SyncTableRegistry.TABLE_USERS -> "المستخدمين"
    SyncTableRegistry.TABLE_STORE_SETTINGS -> "إعدادات المتجر"
    SyncTableRegistry.TABLE_SYNC_EVENTS -> "حدث عملية"
    else -> tableName
}

private fun formatPairedTimestamp(millis: Long): String {
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(millis))
}

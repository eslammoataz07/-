package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.DamagedStockEntryEntity
import com.example.data.model.DamagedStockKind
import com.example.data.model.DamagedStockReason
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.repository.DamagedProductSummary
import com.example.ui.MainViewModel
import com.example.ui.components.RestoreDamagedDialog
import com.example.ui.components.WriteOffDamagedDialog
import com.example.util.UnitPolicy
import com.example.util.formatCurrencyAmount
import com.example.util.reports.ReportDataLoader
import com.example.util.round2

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DamagedStockScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val products by viewModel.products.collectAsStateWithLifecycle()
    val damagedBalances by viewModel.damagedBalancesMap.collectAsStateWithLifecycle()
    val allEntries by viewModel.allDamagedEntries.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()

    val currency = settings?.currencySymbol ?: "ج.م"
    val canAdjustStock = currentUser?.hasPermission(Permissions.INVENTORY_ADJUST) == true
    val canWriteOff = currentUser?.hasPermission(Permissions.INVENTORY_WRITE_OFF) == true
    val canViewCost = currentUser?.hasPermission(Permissions.PRODUCTS_VIEW_COST) == true
    val mediaEnabled = settings?.mediaEnabled == true

    val productsById = remember(products) { products.associateBy { it.id } }
    val openItems = remember(damagedBalances, productsById) {
        damagedBalances.values
            .filter { it.damagedQty > 0.0 }
            .sortedByDescending { it.valueAtCost }
    }
    val totalPendingQty = remember(openItems) { UnitPolicy.roundQty(openItems.sumOf { it.damagedQty }) }
    val totalPendingCost = remember(openItems) { round2(openItems.sumOf { it.valueAtCost }) }
    val totalWriteOffLoss = remember(allEntries) {
        round2(allEntries.filter { it.kind == DamagedStockKind.WRITE_OFF.name }.sumOf { it.quantity * it.unitCost })
    }

    var selectedTab by remember { mutableIntStateOf(0) }
    var restoringTarget by remember { mutableStateOf<Pair<ProductEntity?, DamagedProductSummary>?>(null) }
    var writingOffTarget by remember { mutableStateOf<Pair<ProductEntity?, DamagedProductSummary>?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("رصيد التالف والهالك", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("damaged_screen_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Summary banner
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("تالف قيد المعالجة", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                text = "${UnitPolicy.formatQty(totalPendingQty)} وحدة (${openItems.size} صنف)",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (canViewCost) {
                            Column(horizontalAlignment = Alignment.End) {
                                Text("بالتكلفة", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    text = "${formatCurrencyAmount(totalPendingCost)} $currency",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                    if (canViewCost && totalWriteOffLoss > 0.0) {
                        Text(
                            text = "إجمالي خسائر الهالك المسجلة: ${formatCurrencyAmount(totalWriteOffLoss)} $currency (بدون أثر نقدي)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = "ملاحظة: الجرد الفعلي يشمل المخزون القابل للبيع فقط؛ رصيد التالف منفصل هنا.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("الرصيد المفتوح (${openItems.size})") },
                    icon = { Icon(Icons.Default.BrokenImage, contentDescription = null) },
                    modifier = Modifier.testTag("damaged_tab_open")
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("السجل (${allEntries.size})") },
                    icon = { Icon(Icons.Default.History, contentDescription = null) },
                    modifier = Modifier.testTag("damaged_tab_history")
                )
            }

            if (selectedTab == 0) {
                if (openItems.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("لا توجد كميات في رصيد التالف حالياً", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize().testTag("damaged_open_list")
                    ) {
                        items(openItems, key = { it.productId }) { summary ->
                            val product = productsById[summary.productId]
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = product?.name ?: summary.productId,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "رصيد تالف: ${UnitPolicy.formatQty(summary.damagedQty)}" +
                                                    if (canViewCost) " • بالتكلفة: ${formatCurrencyAmount(summary.valueAtCost)} $currency" else "",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    if (canAdjustStock || canWriteOff) {
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                if (canAdjustStock) {
                                                    OutlinedButton(
                                                        onClick = { restoringTarget = product to summary },
                                                        modifier = Modifier.weight(1f).testTag("damaged_restore_btn_${summary.productId}")
                                                    ) {
                                                        Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                                                        Spacer(Modifier.width(4.dp))
                                                        Text("إعادة للمخزون", fontSize = 12.sp)
                                                    }
                                                }
                                                Button(
                                                    onClick = { writingOffTarget = product to summary },
                                                    enabled = canWriteOff,
                                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                                    modifier = Modifier.weight(1f).testTag("damaged_writeoff_btn_${summary.productId}")
                                                ) {
                                                    Icon(Icons.Default.DeleteForever, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text("إعدام", fontSize = 12.sp)
                                                }
                                            }
                                            if (!canWriteOff) {
                                                Text(
                                                    text = "إعدام التالف يتطلب صلاحية إعدام المخزون التالف",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.testTag("damaged_writeoff_hint_${summary.productId}")
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                if (allEntries.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("لا توجد حركات مسجلة في سجل التالف", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize().testTag("damaged_history_list")
                    ) {
                        items(allEntries, key = { it.id }) { entry ->
                            DamagedEntryRow(
                                entry = entry,
                                currency = currency,
                                canViewCost = canViewCost,
                                mediaEnabled = mediaEnabled,
                                canAdjustStock = canAdjustStock,
                                currentUser = currentUser,
                                mediaRepository = viewModel.mediaRepository,
                                mediaStorage = viewModel.mediaStorage,
                                onMessage = { viewModel.showMessage(it) }
                            )
                        }
                    }
                }
            }
        }
    }

    restoringTarget?.let { (product, summary) ->
        RestoreDamagedDialog(
            productName = product?.name ?: summary.productId,
            availableDamagedQty = summary.damagedQty,
            allowDecimalQty = product?.allowDecimalQty ?: true,
            onDismiss = { restoringTarget = null },
            onConfirm = { qty, notes ->
                viewModel.restoreDamagedStock(summary.productId, qty, notes) {
                    if (it) restoringTarget = null
                }
            }
        )
    }

    writingOffTarget?.let { (product, summary) ->
        WriteOffDamagedDialog(
            productName = product?.name ?: summary.productId,
            availableDamagedQty = summary.damagedQty,
            avgUnitCost = summary.avgUnitCost,
            currency = currency,
            canViewCost = canViewCost,
            allowDecimalQty = product?.allowDecimalQty ?: true,
            onDismiss = { writingOffTarget = null },
            onConfirm = { qty, reason, notes ->
                viewModel.writeOffDamagedStock(summary.productId, qty, reason, notes) {
                    if (it) writingOffTarget = null
                }
            }
        )
    }
}

@Composable
private fun DamagedEntryRow(
    entry: DamagedStockEntryEntity,
    currency: String,
    canViewCost: Boolean,
    mediaEnabled: Boolean = false,
    canAdjustStock: Boolean = false,
    currentUser: com.example.data.model.UserEntity? = null,
    mediaRepository: com.example.util.media.MediaRepository? = null,
    mediaStorage: com.example.util.media.MediaStorage? = null,
    onMessage: (String) -> Unit = {}
) {
    val kind = DamagedStockKind.fromString(entry.kind)
    val reason = DamagedStockReason.fromString(entry.reason)
    val badgeColor = when (kind) {
        DamagedStockKind.DAMAGE -> MaterialTheme.colorScheme.tertiary
        DamagedStockKind.RESTORE -> MaterialTheme.colorScheme.primary
        DamagedStockKind.WRITE_OFF -> MaterialTheme.colorScheme.error
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(entry.productName.ifBlank { entry.productId }, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text(
                        text = "${kind.labelAr} • ${reason.labelAr} • ${ReportDataLoader.formatCairoDateTime(entry.createdAt)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor
                    )
                    if (entry.notes.isNotBlank()) {
                        Text(entry.notes, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "${UnitPolicy.formatQty(entry.quantity)} وحدة",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    if (canViewCost) {
                        Text(
                            text = "${formatCurrencyAmount(round2(entry.quantity * entry.unitCost))} $currency",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (kind == DamagedStockKind.WRITE_OFF) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (mediaEnabled && canAdjustStock && mediaRepository != null && mediaStorage != null) {
                com.example.ui.components.DamagedEntryMediaSection(
                    damageEntryId = entry.id,
                    mediaEnabled = mediaEnabled,
                    canAdjustStock = canAdjustStock,
                    currentUser = currentUser,
                    mediaRepository = mediaRepository,
                    mediaStorage = mediaStorage,
                    onMessage = onMessage
                )
            }
        }
    }
}

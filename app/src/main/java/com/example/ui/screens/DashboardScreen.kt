package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.model.SaleEntity
import com.example.ui.MainViewModel
import com.example.ui.components.FabSafeAnimatedVisibility
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusBadge
import com.example.ui.components.WidthClass
import com.example.ui.components.dialogMaxWidth
import com.example.ui.components.fabSafeContentPadding
import com.example.ui.components.rememberFabVisibility
import com.example.ui.components.rememberWidthClass
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    viewModel: MainViewModel,
    onNavigateToPos: () -> Unit,
    onNavigateToProducts: () -> Unit,
    onNavigateToCustomers: () -> Unit,
    onNavigateToExpenses: () -> Unit,
    onNavigateToInventory: () -> Unit,
    onNavigateToOrders: () -> Unit,
    onNavigateToPurchases: () -> Unit,
    onNavigateToSuppliers: () -> Unit,
    onSelectSale: (SaleEntity) -> Unit,
    onNavigateToBackup: () -> Unit = {},
    onNavigateToCloudSync: () -> Unit = {},
    onNavigateToConflicts: () -> Unit = {}
) {
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val cloudSyncState by viewModel.cloudSyncManager.state.collectAsStateWithLifecycle()
    val autoBackupState by viewModel.autoBackupState.collectAsStateWithLifecycle()
    val syncStaleBackupWarningAr = viewModel.autoBackupManager.getSyncStaleBackupWarningText(
        isSyncActive = cloudSyncState.isLinkedActive,
        currentState = autoBackupState,
        dismissedAtMillis = cloudSyncState.staleBackupBannerDismissedAtMillis
    )
    val isAdminUser = currentUser?.role == com.example.data.model.UserRole.ADMIN.name
    val unresolvedConflictsFlow = remember(isAdminUser, viewModel.cloudSyncManager, viewModel.cloudSyncManager.syncEngine) {
        if (isAdminUser) {
            viewModel.cloudSyncManager.unresolvedConflictsFlow
        } else {
            kotlinx.coroutines.flow.flowOf(emptyList())
        }
    }
    val unresolvedConflicts by unresolvedConflictsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val negativeStockConflicts = remember(unresolvedConflicts) {
        unresolvedConflicts.filter { it.type == com.example.data.model.SyncConflictEntity.TYPE_NEGATIVE_STOCK }
    }
    val autoBackupDisabledWarningAr = if (isAdminUser) {
        viewModel.autoBackupManager.getAutoBackupDisabledWarningText(autoBackupState)
    } else {
        null
    }
    val canViewProfit = currentUser?.hasPermission(com.example.data.model.Permissions.REPORTS_PROFIT) == true
    val canPos = com.example.ui.navigation.AppScreen.canAccess(currentUser, com.example.ui.navigation.AppScreen.Pos)
    val canProducts = com.example.ui.navigation.AppScreen.canAccess(currentUser, com.example.ui.navigation.AppScreen.Products)
    val canCustomers = com.example.ui.navigation.AppScreen.canAccess(currentUser, com.example.ui.navigation.AppScreen.Customers)
    val canExpenses = com.example.ui.navigation.AppScreen.canAccess(currentUser, com.example.ui.navigation.AppScreen.ExpensesIncome)
    val canInventory = com.example.ui.navigation.AppScreen.canAccess(currentUser, com.example.ui.navigation.AppScreen.Inventory)
    val canOrders = com.example.ui.navigation.AppScreen.canAccess(currentUser, com.example.ui.navigation.AppScreen.Orders)

    val todayReport by viewModel.todayReport.collectAsStateWithLifecycle()
    val recentSales by viewModel.recentDashboardSales.collectAsStateWithLifecycle()

    val isTodayLoaded = todayReport != null
    val todaySales = todayReport?.netSales ?: 0.0
    val todaySalesCount = todayReport?.invoiceCount ?: 0
    val todayExpenses = todayReport?.expensesTotal ?: 0.0
    val approxProfit = todayReport?.netProfit ?: 0.0

    val lowStockProds by viewModel.lowStockProducts.collectAsStateWithLifecycle()
    val customersWithDebt by viewModel.customersWithDebt.collectAsStateWithLifecycle()
    val totalCustDebt by viewModel.totalCustomerDebt.collectAsStateWithLifecycle()
    val totalSuppDebt by viewModel.totalSupplierDebt.collectAsStateWithLifecycle()
    val pendingOrdersCount by viewModel.pendingOrdersCount.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val currency = settings?.currencySymbol ?: "ج.م"

    val todaySalesCountText = if (isTodayLoaded) "$todaySalesCount مبيعات" else "—"
    val todaySalesValueText = if (isTodayLoaded) String.format(Locale.US, "%.2f %s", todaySales, currency) else "—"
    val approxProfitValueText = if (!canViewProfit) "••••••" else if (isTodayLoaded) String.format(Locale.US, "%.2f %s", approxProfit, currency) else "—"
    val todayExpensesValueText = if (isTodayLoaded) String.format(Locale.US, "%.2f %s", todayExpenses, currency) else "—"
    val totalCustDebtValueText = if (isTodayLoaded) String.format(Locale.US, "%.2f %s", totalCustDebt ?: 0.0, currency) else "—"
    val totalSuppDebtValueText = if (isTodayLoaded) String.format(Locale.US, "%.2f %s", totalSuppDebt ?: 0.0, currency) else "—"

    var showQuickActionsSheet by remember { mutableStateOf(false) }

    val widthClass = rememberWidthClass()
    val isWide = widthClass != WidthClass.COMPACT
    val recentSalesPairs = remember(recentSales) { recentSales.chunked(2) }
    val listState = rememberLazyListState()
    val fabVisible = rememberFabVisibility(listState)

    Scaffold(
        floatingActionButton = {
            FabSafeAnimatedVisibility(visible = fabVisible) {
                FloatingActionButton(
                    onClick = { showQuickActionsSheet = true },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = CircleShape,
                    modifier = Modifier.size(56.dp).testTag("quick_actions_fab")
                ) {
                    Icon(Icons.Default.Add, contentDescription = "إجراءات سريعة", modifier = Modifier.size(28.dp))
                }
            }
        }
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("dashboard_screen"),
            contentPadding = fabSafeContentPadding(horizontal = 16.dp, top = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Store Title Banner with Gradient Hero Card
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color.Transparent,
                    shadowElevation = 4.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .background(
                                brush = androidx.compose.ui.graphics.Brush.linearGradient(
                                    listOf(Color(0xFF0F172A), Color(0xFF1E40AF))
                                )
                            )
                            .padding(18.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = Color.White.copy(alpha = 0.15f)
                                ) {
                                    Text(
                                        text = settings?.storeName?.ifBlank { "متجري" } ?: "متجري",
                                        color = Color(0xFF93C5FD),
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "مرحباً بك 👋",
                                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                                    color = Color.White
                                )
                                Text(
                                    text = "إدارة مبيعات ومخزون سلسة وسريعة",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.82f)
                                )
                            }

                            if (canPos) {
                                Button(
                                    onClick = onNavigateToPos,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color(0xFF16A34A),
                                        contentColor = Color.White
                                    ),
                                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 2.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                    modifier = Modifier.testTag("dashboard_pos_btn")
                                ) {
                                    Icon(Icons.Default.PointOfSale, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("بيع جديد (POS)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }

            if (cloudSyncState.isLinkedActive && (cloudSyncState.needsGoogleReauth || cloudSyncState.needsDriveAuthorization)) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.85f),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dashboard_reauth_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CloudOff,
                                contentDescription = "توقفت المزامنة السحابية",
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "توقفت مزامنة Google Drive مؤقتاً",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    text = cloudSyncState.lastAuthFailureReasonAr
                                        ?: "أعد ربط حساب جوجل لاستئناف المزامنة بين أجهزتك.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                                    maxLines = 2
                                )
                            }
                            FilledTonalButton(
                                onClick = onNavigateToCloudSync,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("dashboard_reauth_btn")
                            ) {
                                Text("إعادة الربط", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            if (isAdminUser && negativeStockConflicts.isNotEmpty()) {
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        ),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dashboard_negative_stock_alert_banner")
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.WarningAmber,
                                    contentDescription = "تنبيه مخزون سالب",
                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    text = "تنبيه للمدير: مخزون سالب بعد المزامنة (${negativeStockConflicts.size})",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            negativeStockConflicts.take(3).forEach { conflict ->
                                val productTitle = conflict.titleAr
                                    .removePrefix("مخزون سالب بعد دمج المزامنة:")
                                    .removePrefix("مخزون سالب بعد المزامنة:")
                                    .trim()
                                    .ifBlank { conflict.titleAr }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = productTitle,
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        if (conflict.detailsAr.isNotBlank()) {
                                            Text(
                                                text = conflict.detailsAr,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                            if (negativeStockConflicts.size > 3) {
                                Text(
                                    text = "وغيرها (${negativeStockConflicts.size - 3}) أصناف تحتاج مراجعة.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = onNavigateToConflicts,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error,
                                        contentColor = MaterialTheme.colorScheme.onError
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("dashboard_negative_stock_conflicts_btn")
                                ) {
                                    Text("عرض التعارضات", fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = onNavigateToInventory,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("dashboard_negative_stock_inventory_btn")
                                ) {
                                    Text("فتح المخزون", color = MaterialTheme.colorScheme.onErrorContainer)
                                }
                            }
                        }
                    }
                }
            }

            if (!autoBackupDisabledWarningAr.isNullOrBlank()) {
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = Color(0xFFFFF3E0)
                        ),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            Color(0xFFF57C00).copy(alpha = 0.45f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dashboard_auto_backup_disabled_banner")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = "النسخ الاحتياطي التلقائي متوقف",
                                tint = Color(0xFFE65100)
                            )
                            Text(
                                text = autoBackupDisabledWarningAr,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Color(0xFFBF360C),
                                modifier = Modifier.weight(1f)
                            )
                            FilledTonalButton(
                                onClick = onNavigateToBackup,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("dashboard_auto_backup_disabled_open_btn")
                            ) {
                                Text("تفعيل", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            if (!syncStaleBackupWarningAr.isNullOrBlank()) {
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.82f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dashboard_sync_stale_backup_banner")
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.WarningAmber,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    text = syncStaleBackupWarningAr,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = { viewModel.runAutoBackupNow() },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("dashboard_stale_backup_now_btn")
                                ) {
                                    Text("نسخة احتياطية الآن")
                                }
                                OutlinedButton(
                                    onClick = onNavigateToBackup,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("النسخ")
                                }
                                TextButton(
                                    onClick = { viewModel.cloudSyncManager.dismissStaleBackupBanner() },
                                    modifier = Modifier.testTag("dashboard_stale_backup_dismiss_btn")
                                ) {
                                    Text("إخفاء")
                                }
                            }
                        }
                    }
                }
            }

            val alertsPresent = (lowStockProds.isNotEmpty() && canInventory) ||
                    (customersWithDebt.isNotEmpty() && canCustomers) ||
                    ((pendingOrdersCount ?: 0) > 0 && canOrders)
            val hasQuickActions = canPos || canOrders || canProducts || canCustomers || canExpenses

            if (isWide) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        // Column 1: Today Summary Card
                        Card(
                            modifier = Modifier.weight(1.2f).testTag("today_summary_card"),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(Icons.Default.Today, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "ملخص حركة اليوم",
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer
                                    ) {
                                        Text(
                                            text = todaySalesCountText,
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(14.dp))

                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    MetricBox(
                                        title = "مبيعات اليوم",
                                        value = todaySalesValueText,
                                        color = Color(0xFF16A34A),
                                        icon = Icons.Default.Payments,
                                        modifier = Modifier.weight(1f)
                                    )
                                    MetricBox(
                                        title = "صافي ربح اليوم",
                                        value = approxProfitValueText,
                                        color = if (!canViewProfit) MaterialTheme.colorScheme.outline else if (approxProfit >= 0) Color(0xFF1E40AF) else Color(0xFFDC2626),
                                        icon = Icons.Default.TrendingUp,
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    MetricBox(
                                        title = "المصروفات",
                                        value = todayExpensesValueText,
                                        color = Color(0xFFDC2626),
                                        icon = Icons.Default.ReceiptLong,
                                        modifier = Modifier.weight(1f)
                                    )
                                    MetricBox(
                                        title = "المتبقي على العملاء",
                                        value = totalCustDebtValueText,
                                        color = Color(0xFFEA580C),
                                        icon = Icons.Default.People,
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = Color(0xFF6A1B9A).copy(alpha = 0.08f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "المستحق للموردين:",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = totalSuppDebtValueText,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFF6A1B9A)
                                        )
                                    }
                                }
                            }
                        }

                        // Column 2: Quick Actions & Alerts
                        if (hasQuickActions || alertsPresent) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (hasQuickActions) {
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(14.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Text("الوصول السريع:", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold))
                                            Spacer(modifier = Modifier.height(8.dp))
                                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                                                if (canPos) QuickActionMini(icon = Icons.Default.AddShoppingCart, label = "بيع", onClick = onNavigateToPos)
                                                if (canOrders) QuickActionMini(icon = Icons.Default.LocalShipping, label = "الطلبات", onClick = onNavigateToOrders)
                                                if (canProducts) QuickActionMini(icon = Icons.Default.AddBox, label = "منتج", onClick = onNavigateToProducts)
                                                if (canCustomers) QuickActionMini(icon = Icons.Default.PersonAdd, label = "عميل", onClick = onNavigateToCustomers)
                                                if (canExpenses) QuickActionMini(icon = Icons.Default.MoneyOff, label = "مصروف", onClick = onNavigateToExpenses)
                                            }
                                        }
                                    }
                                }
                                if (alertsPresent) {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (lowStockProds.isNotEmpty() && canInventory) {
                                            SimpleAlertChip(
                                                text = "🔴 ${lowStockProds.size} منتجات قاربت على النفاد من المخزن",
                                                onClick = onNavigateToInventory
                                            )
                                        }
                                        if (customersWithDebt.isNotEmpty() && canCustomers) {
                                            SimpleAlertChip(
                                                text = "🟠 ${customersWithDebt.size} عملاء لديهم مبالغ مستحقة",
                                                onClick = onNavigateToCustomers
                                            )
                                        }
                                        if ((pendingOrdersCount ?: 0) > 0 && canOrders) {
                                            SimpleAlertChip(
                                                text = "🚚 $pendingOrdersCount طلبات أونلاين جديدة / قيد التجهيز",
                                                onClick = onNavigateToOrders
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Compact Today Summary Card
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth().testTag("today_summary_card"),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(Icons.Default.Today, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "ملخص حركة اليوم",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Text(
                                        text = todaySalesCountText,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(14.dp))

                            // Row 1: مبيعات اليوم & صافي الربح التقريبي
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                MetricBox(
                                    title = "مبيعات اليوم",
                                    value = todaySalesValueText,
                                    color = Color(0xFF16A34A),
                                    icon = Icons.Default.Payments,
                                    modifier = Modifier.weight(1f)
                                )
                                MetricBox(
                                    title = "صافي ربح اليوم",
                                    value = approxProfitValueText,
                                    color = if (!canViewProfit) MaterialTheme.colorScheme.outline else if (approxProfit >= 0) Color(0xFF1E40AF) else Color(0xFFDC2626),
                                    icon = Icons.Default.TrendingUp,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // Row 2: المصروفات & المتبقي من العملاء
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                MetricBox(
                                    title = "المصروفات",
                                    value = todayExpensesValueText,
                                    color = Color(0xFFDC2626),
                                    icon = Icons.Default.ReceiptLong,
                                    modifier = Modifier.weight(1f)
                                )
                                MetricBox(
                                    title = "المتبقي على العملاء",
                                    value = totalCustDebtValueText,
                                    color = Color(0xFFEA580C),
                                    icon = Icons.Default.People,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // Row 3: المستحق للموردين
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFF6A1B9A).copy(alpha = 0.08f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "المستحق للموردين:",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = totalSuppDebtValueText,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF6A1B9A)
                                    )
                                }
                            }
                        }
                    }
                }

                // Simple Notification Alerts (Non-intrusive, clear)
                if (alertsPresent) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (lowStockProds.isNotEmpty() && canInventory) {
                                SimpleAlertChip(
                                    text = "🔴 ${lowStockProds.size} منتجات قاربت على النفاد من المخزن",
                                    onClick = onNavigateToInventory
                                )
                            }
                            if (customersWithDebt.isNotEmpty() && canCustomers) {
                                SimpleAlertChip(
                                    text = "🟠 ${customersWithDebt.size} عملاء لديهم مبالغ مستحقة",
                                    onClick = onNavigateToCustomers
                                )
                            }
                            if ((pendingOrdersCount ?: 0) > 0 && canOrders) {
                                SimpleAlertChip(
                                    text = "🚚 $pendingOrdersCount طلبات أونلاين جديدة / قيد التجهيز",
                                    onClick = onNavigateToOrders
                                )
                            }
                        }
                    }
                }

                // Quick Actions Bar
                if (hasQuickActions) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text("الوصول السريع:", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold))
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                                    if (canPos) QuickActionMini(icon = Icons.Default.AddShoppingCart, label = "بيع", onClick = onNavigateToPos)
                                    if (canOrders) QuickActionMini(icon = Icons.Default.LocalShipping, label = "الطلبات", onClick = onNavigateToOrders)
                                    if (canProducts) QuickActionMini(icon = Icons.Default.AddBox, label = "منتج", onClick = onNavigateToProducts)
                                    if (canCustomers) QuickActionMini(icon = Icons.Default.PersonAdd, label = "عميل", onClick = onNavigateToCustomers)
                                    if (canExpenses) QuickActionMini(icon = Icons.Default.MoneyOff, label = "مصروف", onClick = onNavigateToExpenses)
                                }
                            }
                        }
                    }
                }
            }

            // Recent Invoices
            if (canPos) {
                item {
                    SectionHeader(
                        title = "آخر المبيعات",
                        actionText = "عرض الفواتير",
                        onActionClick = onNavigateToPos
                    )
                }

                if (recentSales.isEmpty()) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Box(modifier = Modifier.padding(20.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Text("لا توجد مبيعات مسجلة حتى الآن", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                } else if (isWide) {
                    items(recentSalesPairs, key = { pair -> pair.joinToString("-") { it.id } }, contentType = { "sales_pair" }) { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            pair.forEach { sale ->
                                Box(modifier = Modifier.weight(1f)) {
                                    RecentSaleRowCompact(sale = sale, currency = currency, onClick = { onSelectSale(sale) })
                                }
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                } else {
                    items(recentSales, key = { it.id }, contentType = { "sale" }) { sale ->
                        RecentSaleRowCompact(sale = sale, currency = currency, onClick = { onSelectSale(sale) })
                    }
                }
            }
        }
    }

    // Quick Actions Sheet Dialog
    if (showQuickActionsSheet) {
        QuickActionsMenuDialog(
            currentUser = currentUser,
            onDismiss = { showQuickActionsSheet = false },
            onQuickSale = {
                showQuickActionsSheet = false
                onNavigateToPos()
            },
            onQuickOrder = {
                showQuickActionsSheet = false
                onNavigateToOrders()
            },
            onQuickProduct = {
                showQuickActionsSheet = false
                onNavigateToProducts()
            },
            onQuickCustomer = {
                showQuickActionsSheet = false
                onNavigateToCustomers()
            },
            onQuickSupplier = {
                showQuickActionsSheet = false
                onNavigateToSuppliers()
            },
            onQuickPurchase = {
                showQuickActionsSheet = false
                onNavigateToPurchases()
            },
            onQuickExpense = {
                showQuickActionsSheet = false
                onNavigateToExpenses()
            },
            onQuickIncome = {
                showQuickActionsSheet = false
                onNavigateToExpenses()
            }
        )
    }
}

@Composable
fun MetricBox(
    title: String,
    value: String,
    color: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = color.copy(alpha = 0.08f),
        border = androidx.compose.foundation.BorderStroke(1.dp, color.copy(alpha = 0.16f))
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Surface(
                    shape = CircleShape,
                    color = color.copy(alpha = 0.14f),
                    modifier = Modifier.size(24.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(value, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = color)
        }
    }
}

@Composable
fun SimpleAlertChip(
    text: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth().clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
            Icon(Icons.Default.ChevronLeft, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
fun QuickActionMini(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable { onClick() }.padding(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun RecentSaleRowCompact(
    sale: SaleEntity,
    currency: String,
    onClick: () -> Unit
) {
    val df = remember { SimpleDateFormat("hh:mm a - yyyy/MM/dd", Locale.getDefault()) }

    Card(
        modifier = Modifier.fillMaxWidth().clickable { onClick() },
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier.padding(12.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("فاتورة #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)} (${sale.customerName})", fontWeight = FontWeight.Bold)
                Text("${sale.paymentMethod} • ${df.format(Date(sale.createdAt))}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                text = String.format(Locale.US, "%.2f %s", sale.finalAmount, currency),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleMedium
            )
        }
    }
}

@Composable
fun QuickActionsMenuDialog(
    currentUser: com.example.data.model.UserEntity? = null,
    onDismiss: () -> Unit,
    onQuickSale: () -> Unit,
    onQuickOrder: () -> Unit,
    onQuickProduct: () -> Unit,
    onQuickCustomer: () -> Unit,
    onQuickSupplier: () -> Unit,
    onQuickPurchase: () -> Unit,
    onQuickExpense: () -> Unit,
    onQuickIncome: () -> Unit = onQuickExpense
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("إجراء سريع", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = null) }
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (currentUser == null || com.example.ui.navigation.AppScreen.canAccess(currentUser, com.example.ui.navigation.AppScreen.Pos)) {
                    QuickActionItem(icon = Icons.Default.AddShoppingCart, title = "➕ بيع جديد", subtitle = "إنشاء فاتورة كاش أو آجل", color = Color(0xFF2E7D32), onClick = onQuickSale)
                }
                if (currentUser == null || com.example.ui.navigation.AppScreen.canAccess(currentUser, com.example.ui.navigation.AppScreen.Orders)) {
                    QuickActionItem(icon = Icons.Default.LocalShipping, title = "➕ طلب أونلاين جديد", subtitle = "طلب من واتساب أو التواصل الاجتماعي", color = Color(0xFF0288D1), onClick = onQuickOrder)
                }
                if (currentUser == null || com.example.ui.navigation.AppScreen.canAccess(currentUser, com.example.ui.navigation.AppScreen.Products)) {
                    QuickActionItem(icon = Icons.Default.AddBox, title = "➕ منتج جديد", subtitle = "إضافة صنف جديد للمخزون", color = Color(0xFF1565C0), onClick = onQuickProduct)
                }
                if (currentUser == null || com.example.ui.navigation.AppScreen.canAccess(currentUser, com.example.ui.navigation.AppScreen.Customers)) {
                    QuickActionItem(icon = Icons.Default.PersonAdd, title = "➕ عميل جديد", subtitle = "تسجيل بيانات عميل جديد", color = Color(0xFF6A1B9A), onClick = onQuickCustomer)
                }
                if (currentUser == null || com.example.ui.navigation.AppScreen.canAccess(currentUser, com.example.ui.navigation.AppScreen.Purchases)) {
                    QuickActionItem(icon = Icons.Default.ShoppingBag, title = "➕ شراء جديد", subtitle = "فاتورة توريد وتزويد المخزن", color = Color(0xFF00897B), onClick = onQuickPurchase)
                }
                if (currentUser == null || com.example.ui.navigation.AppScreen.canAccess(currentUser, com.example.ui.navigation.AppScreen.Suppliers)) {
                    QuickActionItem(icon = Icons.Default.Business, title = "➕ مورد جديد", subtitle = "تسجيل بيانات مورد بضاعة", color = Color(0xFF455A64), onClick = onQuickSupplier)
                }
                if (currentUser == null || com.example.ui.navigation.AppScreen.canAccess(currentUser, com.example.ui.navigation.AppScreen.ExpensesIncome)) {
                    QuickActionItem(icon = Icons.Default.MoneyOff, title = "➕ تسجيل مصروف", subtitle = "إيجار، كهرباء، شحن، رواتب...", color = Color(0xFFD32F2F), onClick = onQuickExpense)
                    QuickActionItem(icon = Icons.Default.AttachMoney, title = "➕ تسجيل إيراد", subtitle = "إيرادات أخرى أو عمولات", color = Color(0xFF2E7D32), onClick = onQuickIncome)
                }
            }
        }
    }
}

@Composable
fun QuickActionItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    color: Color,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(36.dp).background(color.copy(alpha = 0.15f), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

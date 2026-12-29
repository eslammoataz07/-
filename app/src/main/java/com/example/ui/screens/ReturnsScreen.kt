package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AssignmentReturn
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.Permissions
import com.example.data.model.ReturnEntity
import com.example.data.model.ReturnType
import com.example.data.model.StoreSettingsEntity
import com.example.ui.MainViewModel
import com.example.ui.components.EmptyState
import com.example.ui.components.StatusBadge
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalCoroutinesApi::class)
@Composable
fun ReturnsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val effectiveSettings = settings ?: StoreSettingsEntity()
    val currency = effectiveSettings.currencySymbol.ifBlank { "ج.م" }
    val df = remember { SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()) }

    var search by remember { mutableStateOf("") }
    var debouncedSearch by remember { mutableStateOf("") }
    var typeFilter by remember { mutableStateOf("") } // "" = الكل, SALE_RETURN, PURCHASE_RETURN
    var limit by remember { mutableIntStateOf(200) }
    var viewingPurchaseReturn by remember { mutableStateOf<ReturnEntity?>(null) }

    val voidedPurchaseReturnIds by remember(viewModel) {
        viewModel.getVoidedPurchaseReturnIdsFlow()
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val voidedSet = remember(voidedPurchaseReturnIds) { voidedPurchaseReturnIds.toSet() }
    val canManagePurchases = currentUser?.hasPermission(Permissions.PURCHASES_MANAGE) == true

    LaunchedEffect(search) {
        val trimmed = search.trim()
        if (trimmed.isEmpty()) {
            debouncedSearch = ""
            limit = 200
        } else {
            kotlinx.coroutines.delay(250)
            debouncedSearch = trimmed
            limit = 200
        }
    }

    val queryState by rememberUpdatedState(Triple(debouncedSearch, limit, typeFilter))
    val returns by remember(viewModel) {
        snapshotFlow { queryState }
            .flatMapLatest { (q, lim, tf) -> viewModel.getReturnsHistoryPaged(q, lim, tf) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val countState by rememberUpdatedState(Pair(debouncedSearch, typeFilter))
    val matchingCount by remember(viewModel) {
        snapshotFlow { countState }
            .flatMapLatest { (q, tf) -> viewModel.getReturnsHistoryMatchingCount(q, tf) }
    }.collectAsStateWithLifecycle(initialValue = 0)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("سجل المرتجعات", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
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
                .padding(16.dp)
                .testTag("returns_screen")
        ) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("ابحث برقم المرتجع أو الفاتورة أو اسم الطرف...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("returns_search_input"),
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                FilterChip(
                    selected = typeFilter == "",
                    onClick = { typeFilter = ""; limit = 200 },
                    label = { Text("الكل") },
                    modifier = Modifier.testTag("returns_filter_all")
                )
                FilterChip(
                    selected = typeFilter == ReturnType.SALE_RETURN.name,
                    onClick = { typeFilter = ReturnType.SALE_RETURN.name; limit = 200 },
                    label = { Text("مبيعات") },
                    modifier = Modifier.testTag("returns_filter_sales")
                )
                FilterChip(
                    selected = typeFilter == ReturnType.PURCHASE_RETURN.name,
                    onClick = { typeFilter = ReturnType.PURCHASE_RETURN.name; limit = 200 },
                    label = { Text("مشتريات") },
                    modifier = Modifier.testTag("returns_filter_purchases")
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (returns.isEmpty()) {
                EmptyState(
                    icon = Icons.Default.AssignmentReturn,
                    title = "لا توجد عمليات إرجاع",
                    message = "عند إرجاع أصناف من فاتورة مبيعات أو مشتريات، ستُسجل هنا تلقائياً"
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(returns, key = { it.id }, contentType = { "return" }) { ret ->
                        val isPurchaseReturn = ret.type == ReturnType.PURCHASE_RETURN.name
                        val isVoided = isPurchaseReturn && ret.id in voidedSet
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .let { m ->
                                    if (isPurchaseReturn) m.clickable { viewingPurchaseReturn = ret } else m
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp).fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            "مرتجع #${com.example.util.InvoiceNumbering.format(ret.returnNumber)} (فاتورة #${com.example.util.InvoiceNumbering.format(ret.originalInvoiceNumber)})",
                                            fontWeight = FontWeight.Bold
                                        )
                                        StatusBadge(
                                            text = if (isPurchaseReturn) "مشتريات" else "مبيعات",
                                            color = if (isPurchaseReturn) Color(0xFF0277BD) else Color(0xFFE65100)
                                        )
                                        if (isVoided) {
                                            StatusBadge(text = "ملغي", color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                    Text("الطرف: ${ret.entityName}", style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        text = "السبب: ${ret.reason.trim().ifBlank { "غير محدد" }}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        color = if (isPurchaseReturn) Color(0xFF01579B) else Color(0xFFBF360C),
                                        modifier = Modifier.testTag("return_item_reason_${ret.id}")
                                    )
                                    Text("بواسطة: ${ret.userName} • ${df.format(Date(ret.createdAt))}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(
                                    text = String.format(Locale.US, "%.2f %s", ret.totalAmount, currency),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = if (isVoided) Color.Gray else if (isPurchaseReturn) Color(0xFF0277BD) else Color(0xFFE65100)
                                )
                            }
                        }
                    }
                    if (returns.size < matchingCount) {
                        item(key = "load_more_returns") {
                            OutlinedButton(
                                onClick = { limit += 200 },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp)
                                    .testTag("load_more_returns_button")
                            ) {
                                Text("عرض المزيد (${returns.size} من $matchingCount)")
                            }
                        }
                    }
                }
            }
        }
    }

    viewingPurchaseReturn?.let { ret ->
        PurchaseReturnReceiptDialog(
            returnEntity = ret,
            viewModel = viewModel,
            settings = effectiveSettings,
            isVoided = ret.id in voidedSet,
            canVoid = canManagePurchases,
            onDismiss = { viewingPurchaseReturn = null }
        )
    }
}

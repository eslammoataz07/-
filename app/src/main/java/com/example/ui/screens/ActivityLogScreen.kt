package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.FinancialTransactionEntity
import com.example.data.model.TransactionType
import com.example.ui.MainViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest

@OptIn(ExperimentalMaterial3Api::class, ExperimentalCoroutinesApi::class)
@Composable
fun ActivityLogScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val currency = settings?.currencySymbol ?: "ج.م"

    var selectedFilter by remember { mutableStateOf("ALL") }
    var searchQuery by remember { mutableStateOf("") }
    var debouncedSearch by remember { mutableStateOf("") }
    var limit by remember { mutableIntStateOf(200) }
    val listState = rememberLazyListState()

    LaunchedEffect(searchQuery) {
        val trimmed = searchQuery.trim()
        if (trimmed.isEmpty()) {
            debouncedSearch = ""
            limit = 200
        } else {
            kotlinx.coroutines.delay(250)
            debouncedSearch = trimmed
            limit = 200
        }
    }

    LaunchedEffect(debouncedSearch, selectedFilter) {
        listState.scrollToItem(0)
    }

    val filterOptions = listOf(
        "ALL" to "الكل",
        TransactionType.SALE_PAYMENT.name to "مبيعات (+)",
        TransactionType.EXPENSE.name to "مصروفات (-)",
        TransactionType.PERSONAL_WITHDRAWAL.name to "سحب شخصي (-)",
        TransactionType.PERSONAL_DEPOSIT.name to "إيداع شخصي (+)",
        TransactionType.CUSTOMER_PAYMENT.name to "تحصيل عميل (+)",
        TransactionType.SUPPLIER_PAYMENT.name to "دفع مورد (-)",
        TransactionType.SALE_RETURN_REFUND.name to "مرتجع (-)",
        TransactionType.PURCHASE_PAYMENT.name to "مشتريات (-)",
        TransactionType.INCOME.name to "إيرادات (+)"
    )

    val queryParamsState by rememberUpdatedState(Triple(selectedFilter, debouncedSearch, limit))
    val filteredList by remember(viewModel) {
        snapshotFlow { queryParamsState }
            .flatMapLatest { (typeFilter, q, lim) ->
                viewModel.getActivityTransactionsPaged(typeFilter, q, lim)
            }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val countParamsState by rememberUpdatedState(Pair(selectedFilter, debouncedSearch))
    val matchingCount by remember(viewModel) {
        snapshotFlow { countParamsState }
            .flatMapLatest { (typeFilter, q) ->
                viewModel.getActivityTransactionsMatchingCount(typeFilter, q)
            }
    }.collectAsStateWithLifecycle(initialValue = 0)

    // Totals for the currently filtered view
    val totalIn = remember(filteredList) {
        filteredList.filter { isMoneyIn(it.type) }.sumOf { it.amount }
    }
    val totalOut = remember(filteredList) {
        filteredList.filter { !isMoneyIn(it.type) }.sumOf { it.amount }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("سجل الحركات", fontWeight = FontWeight.Bold)
                        Text(
                            text = "العمليات المالية والتجارية بترتيب زمني",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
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
                .testTag("activity_log_screen")
        ) {
            // Quick Totals Card
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
            ) {
                Row(
                    modifier = Modifier
                        .padding(14.dp)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceAround,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("الداخل (+)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = String.format(Locale.US, "+%.2f %s", totalIn, currency),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color(0xFF2E7D32)
                        )
                    }
                    Box(modifier = Modifier.width(1.dp).height(30.dp).background(MaterialTheme.colorScheme.outlineVariant))
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("الخارج (-)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = String.format(Locale.US, "-%.2f %s", totalOut, currency),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color(0xFFC62828)
                        )
                    }
                    Box(modifier = Modifier.width(1.dp).height(30.dp).background(MaterialTheme.colorScheme.outlineVariant))
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("الصافي", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val net = totalIn - totalOut
                        Text(
                            text = String.format(Locale.US, "%.2f %s", net, currency),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (net >= 0) MaterialTheme.colorScheme.primary else Color(0xFFC62828)
                        )
                    }
                }
            }

            // Search Bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("بحث في البيان أو الملاحظات...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "مسح")
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .testTag("activity_log_search_input"),
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )

            // Filter Chips Row
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filterOptions, key = { it.first }) { (key, label) ->
                    FilterChip(
                        selected = selectedFilter == key,
                        onClick = {
                            selectedFilter = key
                            limit = 200
                        },
                        label = { Text(label, fontSize = 12.sp) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // Transaction List
            if (filteredList.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.History,
                            contentDescription = null,
                            modifier = Modifier.size(54.dp),
                            tint = MaterialTheme.colorScheme.outline
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "لا توجد حركات مسجلة",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                val dateFormat = remember { SimpleDateFormat("yyyy/MM/dd - hh:mm a", Locale.getDefault()) }

                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().testTag("activity_log_list"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredList, key = { it.id }, contentType = { "transaction" }) { tx ->
                        ActivityLogCard(tx = tx, currency = currency, dateFormat = dateFormat)
                    }
                    if (filteredList.size < matchingCount) {
                        item(key = "load_more_activity_log") {
                            OutlinedButton(
                                onClick = { limit += 200 },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp)
                                    .testTag("load_more_activity_log_button")
                            ) {
                                Text("عرض المزيد (${filteredList.size} من $matchingCount)")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActivityLogCard(
    tx: FinancialTransactionEntity,
    currency: String,
    dateFormat: SimpleDateFormat
) {
    val meta = getTransactionMeta(tx.type)
    val isIn = if (tx.type == TransactionType.ADJUSTMENT.name) tx.amount >= 0.0 else isMoneyIn(tx.type)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier
                .padding(12.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Icon
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .background(meta.color.copy(alpha = 0.12f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = meta.icon,
                    contentDescription = null,
                    tint = meta.color,
                    modifier = Modifier.size(22.dp)
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Description and Date
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = meta.title,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (tx.referenceNumber.isNotBlank()) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Text(
                                text = "#${tx.referenceNumber}",
                                fontSize = 10.sp,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (tx.notes.isNotBlank()) {
                    Text(
                        text = tx.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2
                    )
                }

                Text(
                    text = dateFormat.format(Date(tx.date)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            // Amount
            Text(
                text = String.format(Locale.US, "%s%.2f %s", if (isIn) "+" else "-", kotlin.math.abs(tx.amount), currency),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = if (isIn) Color(0xFF2E7D32) else Color(0xFFC62828)
            )
        }
    }
}

private data class TxMeta(
    val title: String,
    val icon: ImageVector,
    val color: Color
)

private fun getTransactionMeta(type: String): TxMeta = when (type) {
    TransactionType.SALE_PAYMENT.name -> TxMeta("بيع", Icons.Default.PointOfSale, Color(0xFF2E7D32))
    TransactionType.EXPENSE.name -> TxMeta("مصروف", Icons.Default.ReceiptLong, Color(0xFFC62828))
    TransactionType.PERSONAL_WITHDRAWAL.name -> TxMeta("سحب شخصي", Icons.Default.PersonRemove, Color(0xFFD84315))
    TransactionType.PERSONAL_DEPOSIT.name -> TxMeta("إيداع شخصي", Icons.Default.PersonAdd, Color(0xFF1565C0))
    TransactionType.CUSTOMER_PAYMENT.name -> TxMeta("تحصيل من عميل", Icons.Default.Payments, Color(0xFF2E7D32))
    TransactionType.SUPPLIER_PAYMENT.name -> TxMeta("دفع لمورد", Icons.Default.Payment, Color(0xFFAD1457))
    TransactionType.SALE_RETURN_REFUND.name -> TxMeta("مرتجع مبيعات", Icons.Default.AssignmentReturn, Color(0xFFE65100))
    TransactionType.PURCHASE_PAYMENT.name -> TxMeta("شراء بضاعة", Icons.Default.ShoppingBag, Color(0xFF00897B))
    TransactionType.PURCHASE_RETURN_COLLECT.name -> TxMeta("تحصيل مرتجع شراء", Icons.Default.AssignmentReturn, Color(0xFF2E7D32))
    TransactionType.CUSTOMER_CREDIT_PAYOUT.name -> TxMeta("صرف رصيد عميل", Icons.Default.MoneyOff, Color(0xFFC62828))
    TransactionType.TRANSFER_IN.name -> TxMeta("تحويل وارد", Icons.Default.SyncAlt, Color(0xFF1565C0))
    TransactionType.TRANSFER_OUT.name -> TxMeta("تحويل صادر", Icons.Default.SyncAlt, Color(0xFF546E7A))
    TransactionType.ADJUSTMENT.name -> TxMeta("تسوية / إلغاء", Icons.Default.Tune, Color(0xFF455A64))
    TransactionType.INCOME.name -> TxMeta("إيراد إضافي", Icons.Default.AttachMoney, Color(0xFF2E7D32))
    TransactionType.INITIAL_BALANCE.name -> TxMeta("رصيد بداية", Icons.Default.AccountBalance, Color(0xFF3949AB))
    else -> TxMeta("حركة مالية", Icons.Default.SyncAlt, Color(0xFF546E7A))
}

private fun isMoneyIn(type: String): Boolean = when (type) {
    TransactionType.SALE_PAYMENT.name,
    TransactionType.INCOME.name,
    TransactionType.CUSTOMER_PAYMENT.name,
    TransactionType.PERSONAL_DEPOSIT.name,
    TransactionType.INITIAL_BALANCE.name,
    TransactionType.PURCHASE_RETURN_COLLECT.name,
    TransactionType.TRANSFER_IN.name -> true
    else -> false
}

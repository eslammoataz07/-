package com.example.ui.screens

import androidx.activity.compose.BackHandler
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
import com.example.ui.MainViewModel
import com.example.ui.components.EmptyState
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
    val currency = settings?.currencySymbol ?: "ج.م"
    val df = remember { SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()) }

    var search by remember { mutableStateOf("") }
    var debouncedSearch by remember { mutableStateOf("") }
    var limit by remember { mutableIntStateOf(200) }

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

    val queryState by rememberUpdatedState(Pair(debouncedSearch, limit))
    val returns by remember(viewModel) {
        snapshotFlow { queryState }
            .flatMapLatest { (q, lim) -> viewModel.getReturnsHistoryPaged(q, lim) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val searchState by rememberUpdatedState(debouncedSearch)
    val matchingCount by remember(viewModel) {
        snapshotFlow { searchState }
            .flatMapLatest { q -> viewModel.getReturnsHistoryMatchingCount(q) }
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

            Spacer(modifier = Modifier.height(10.dp))

            if (returns.isEmpty()) {
                EmptyState(
                    icon = Icons.Default.AssignmentReturn,
                    title = "لا توجد عمليات إرجاع",
                    message = "عند إرجاع أصناف من فاتورة مبيعات، ستسجل هنا ويتم استرجاعها للمخزون ورد قيمتها تلقائياً"
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(returns, key = { it.id }, contentType = { "return" }) { ret ->
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp).fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text("مرتجع #${com.example.util.InvoiceNumbering.format(ret.returnNumber)} (فاتورة #${com.example.util.InvoiceNumbering.format(ret.originalInvoiceNumber)})", fontWeight = FontWeight.Bold)
                                    Text("الطرف: ${ret.entityName} • السبب: ${ret.reason}", style = MaterialTheme.typography.bodySmall)
                                    Text("بواسطة: ${ret.userName} • ${df.format(Date(ret.createdAt))}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(
                                    text = String.format(Locale.US, "%.2f %s", ret.totalAmount, currency),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = Color(0xFFE65100)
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
}

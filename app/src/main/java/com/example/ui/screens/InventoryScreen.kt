package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.ProductEntity
import com.example.data.model.StockMovementEntity
import com.example.data.model.StockMovementType
import com.example.ui.MainViewModel
import com.example.ui.components.BarcodeScannerDialog
import com.example.ui.components.EmptyState
import com.example.ui.components.StatusBadge
import com.example.ui.components.UnifiedQuantityStepper
import com.example.ui.components.dialogMaxWidth
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InventoryScreen(
    viewModel: MainViewModel,
    onBack: (() -> Unit)? = null
) {
    if (onBack != null) {
        BackHandler { onBack() }
    }

    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val canAdjustInventory = currentUser == null || currentUser?.hasPermission(com.example.data.model.Permissions.INVENTORY_ADJUST) == true
    val canViewCost = currentUser == null || currentUser?.hasPermission(com.example.data.model.Permissions.PRODUCTS_VIEW_COST) == true

    val products by viewModel.products.collectAsStateWithLifecycle()
    val lowStockProducts by viewModel.lowStockProducts.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val currency = settings?.currencySymbol ?: "ج.م"

    var selectedFilter by remember { mutableStateOf("ALL") } // ALL, AVAILABLE, LOW, OUT
    var selectedTypeFilter by remember { mutableStateOf("ALL") } // ALL, PRODUCT, MATERIAL
    var searchQuery by remember { mutableStateOf("") }
    var sortByQuantity by remember { mutableStateOf(false) }
    var selectedProductForHistory by remember { mutableStateOf<ProductEntity?>(null) }
    var productForAdjustment by remember { mutableStateOf<ProductEntity?>(null) }
    var showActualCountSheet by remember { mutableStateOf(false) }
    var showBarcodeScanner by remember { mutableStateOf(false) }

    val reservedStockMap by viewModel.reservedStockMap.collectAsStateWithLifecycle()

    // Physical inventory items (excludes services since services have no inventory)
    val inventoryItems = remember(products) {
        products.filter { it.itemType != com.example.data.model.ItemType.SERVICE.name }
    }

    val filteredProducts = remember(inventoryItems, reservedStockMap, selectedFilter, selectedTypeFilter, searchQuery, sortByQuantity) {
        var list = inventoryItems.filter { p ->
            val reserved = reservedStockMap[p.id] ?: 0.0
            val available = p.currentStock - reserved
            val matchType = when (selectedTypeFilter) {
                "PRODUCT" -> p.itemType == com.example.data.model.ItemType.PRODUCT.name
                "MATERIAL" -> p.itemType == com.example.data.model.ItemType.MATERIAL.name
                else -> true
            }
            val matchQuery = searchQuery.isBlank() ||
                    p.name.contains(searchQuery, ignoreCase = true) ||
                    p.sku.contains(searchQuery, ignoreCase = true)
            val matchStatus = when (selectedFilter) {
                "AVAILABLE" -> available > p.minStock
                "LOW" -> available > 0 && available <= p.minStock
                "OUT" -> available <= 0
                else -> true
            }
            matchType && matchQuery && matchStatus
        }
        if (sortByQuantity) {
            list = list.sortedBy { it.currentStock - (reservedStockMap[it.id] ?: 0.0) }
        } else {
            list = list.sortedBy { it.name }
        }
        list
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("المخزون وحركة الأصناف", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                        }
                    }
                },
                actions = {
                    if (canAdjustInventory) {
                        TextButton(onClick = { showActualCountSheet = true }) {
                            Icon(Icons.Default.FactCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("الجرد الفعلي", fontSize = 12.sp)
                        }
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
                .testTag("inventory_screen")
        ) {
            // Search, Barcode Scanner & Sort bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("بحث عن صنف بالاسم، الكود، الباركود...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    modifier = Modifier.weight(1f).testTag("inventory_search_input"),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true
                )
                Spacer(modifier = Modifier.width(6.dp))
                IconButton(
                    onClick = { showBarcodeScanner = true },
                    modifier = Modifier
                        .size(50.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp))
                        .testTag("inventory_barcode_scanner_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.QrCodeScanner,
                        contentDescription = "مسح باركود",
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                IconButton(
                    onClick = { sortByQuantity = !sortByQuantity },
                    modifier = Modifier
                        .size(50.dp)
                        .background(
                            if (sortByQuantity) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(12.dp)
                        )
                ) {
                    Icon(
                        imageVector = Icons.Default.Sort,
                        contentDescription = "ترتيب",
                        tint = if (sortByQuantity) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Type Filter Chips (الكل | منتجات | خامات)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                FilterChip(
                    selected = selectedTypeFilter == "ALL",
                    onClick = { selectedTypeFilter = "ALL" },
                    label = { Text("الكل (${inventoryItems.size})", fontWeight = FontWeight.Bold) }
                )
                FilterChip(
                    selected = selectedTypeFilter == "PRODUCT",
                    onClick = { selectedTypeFilter = "PRODUCT" },
                    label = { Text("📦 منتجات (${inventoryItems.count { it.itemType == com.example.data.model.ItemType.PRODUCT.name }})", fontWeight = FontWeight.Bold) }
                )
                FilterChip(
                    selected = selectedTypeFilter == "MATERIAL",
                    onClick = { selectedTypeFilter = "MATERIAL" },
                    label = { Text("🧱 خامات (${inventoryItems.count { it.itemType == com.example.data.model.ItemType.MATERIAL.name }})", fontWeight = FontWeight.Bold) }
                )
            }

            // Status Filter Chips (based on available = currentStock - reserved)
            val inStockCount = inventoryItems.count { (it.currentStock - (reservedStockMap[it.id] ?: 0.0)) > it.minStock }
            val lowStockCount = inventoryItems.count {
                val avail = it.currentStock - (reservedStockMap[it.id] ?: 0.0)
                avail > 0 && avail <= it.minStock
            }
            val outOfStockCount = inventoryItems.count { (it.currentStock - (reservedStockMap[it.id] ?: 0.0)) <= 0 }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(
                        selected = selectedFilter == "ALL",
                        onClick = { selectedFilter = "ALL" },
                        label = { Text("كافة الحالات") }
                    )
                }
                item {
                    FilterChip(
                        selected = selectedFilter == "AVAILABLE",
                        onClick = { selectedFilter = "AVAILABLE" },
                        label = { Text("🟢 متوفر ($inStockCount)") }
                    )
                }
                item {
                    FilterChip(
                        selected = selectedFilter == "LOW",
                        onClick = { selectedFilter = "LOW" },
                        label = { Text("🟠 منخفض ($lowStockCount)") }
                    )
                }
                item {
                    FilterChip(
                        selected = selectedFilter == "OUT",
                        onClick = { selectedFilter = "OUT" },
                        label = { Text("🔴 نفد ($outOfStockCount)") }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (filteredProducts.isEmpty()) {
                EmptyState(
                    icon = Icons.Default.Layers,
                    title = "لا توجد أصناف مطابقة بالمخزون",
                    message = "لم يتم العثور على أي منتج أو خامة تطابق هذا الفلتر"
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(filteredProducts, key = { it.id }, contentType = { "product" }) { product ->
                        val reserved = reservedStockMap[product.id] ?: 0.0
                        val available = product.currentStock - reserved
                        val isOut = available <= 0
                        val isLow = available <= product.minStock
                        val isMaterial = product.itemType == com.example.data.model.ItemType.MATERIAL.name

                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedProductForHistory = product }
                                .testTag("inventory_item_${product.id}")
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp).fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(product.name, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = if (isMaterial) Color(0xFFE65100).copy(alpha = 0.15f) else MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                        ) {
                                            Text(
                                                text = if (isMaterial) "خامة" else "منتج",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (isMaterial) Color(0xFFE65100) else MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = if (canViewCost) "الحد الأدنى: ${product.minStock} ${product.unit} • تكلفة الوحدة: ${product.buyPrice} $currency"
                                        else "الحد الأدنى: ${product.minStock} ${product.unit}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (reserved > 0.001) {
                                        Text(
                                            text = "الرصيد: ${product.currentStock} • محجوز: $reserved • متاح: $available ${product.unit}",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = Color(0xFFED6C02)
                                        )
                                    }
                                }

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    StatusBadge(
                                        text = when {
                                            reserved > 0.001 -> if (isOut) "🔴 متاح $available" else if (isLow) "🟠 متاح $available" else "🟢 متاح $available"
                                            isOut -> "🔴 نفد"
                                            isLow -> "🟠 ${product.currentStock} ${product.unit}"
                                            else -> "🟢 ${product.currentStock} ${product.unit}"
                                        },
                                        color = when {
                                            isOut -> Color.Red
                                            isLow -> Color(0xFFED6C02)
                                            else -> Color(0xFF2E7D32)
                                        }
                                    )
                                    if (canAdjustInventory) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        IconButton(
                                            onClick = { productForAdjustment = product },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Default.Tune, contentDescription = "تسوية", tint = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Product Movement History Dialog
    selectedProductForHistory?.let { product ->
        var movementsLimit by remember(product.id) { mutableIntStateOf(50) }
        val productMovementsFlow = remember(product.id, movementsLimit) {
            viewModel.getMovementsForProductPaged(product.id, movementsLimit)
        }
        val productMovementsCountFlow = remember(product.id) {
            viewModel.getMovementsCountForProduct(product.id)
        }
        val productMovements by productMovementsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
        val totalProductMovementsCount by productMovementsCountFlow.collectAsStateWithLifecycle(initialValue = 0)
        Dialog(onDismissRequest = { selectedProductForHistory = null }) {
            Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.75f)) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(product.name, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                        IconButton(onClick = { selectedProductForHistory = null }) { Icon(Icons.Default.Close, contentDescription = null) }
                    }
                    val histReserved = reservedStockMap[product.id] ?: 0.0
                    val histAvailable = product.currentStock - histReserved
                    Text(
                        text = if (histReserved > 0.001) {
                            "الرصيد الفعلي: ${product.currentStock} • المحجوز للأوردرات: $histReserved • المتاح: $histAvailable ${product.unit}"
                        } else {
                            "الرصيد الحالي: ${product.currentStock} ${product.unit}"
                        },
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    Text("سجل حركات المخزون لهذا المنتج ($totalProductMovementsCount):", style = MaterialTheme.typography.labelMedium)
                    Spacer(modifier = Modifier.height(6.dp))

                    if (productMovements.isEmpty()) {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text("لا توجد حركات مسجلة لهذا المنتج بعد", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        val df = SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault())
                        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(productMovements, key = { it.id }, contentType = { "stock_movement" }) { mov ->
                                val isPositive = mov.quantityChange > 0
                                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))) {
                                    Row(modifier = Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Column {
                                            Text(mov.notes.ifBlank { mov.type }, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                            Text(df.format(Date(mov.date)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Column(horizontalAlignment = Alignment.End) {
                                            Text(
                                                text = "${if (isPositive) "+" else ""}${mov.quantityChange}",
                                                fontWeight = FontWeight.Bold,
                                                color = if (isPositive) Color(0xFF2E7D32) else Color.Red
                                            )
                                            Text("الرصيد: ${mov.remainingStockAfter}", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                            if (totalProductMovementsCount > productMovements.size) {
                                item(key = "load_more_stock_movements") {
                                    OutlinedButton(
                                        onClick = { movementsLimit += 50 },
                                        modifier = Modifier.fillMaxWidth().testTag("load_more_stock_movements_button")
                                    ) {
                                        Text("عرض المزيد (${productMovements.size} / $totalProductMovementsCount)")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Stock Adjustment Dialog
    productForAdjustment?.let { prod ->
        StockAdjustmentDialog(
            product = prod,
            onDismiss = { productForAdjustment = null },
            onConfirm = { newStock: Double, reason: String ->
                val type = if (newStock >= prod.currentStock) StockMovementType.ADJUSTMENT_INCREASE else StockMovementType.ADJUSTMENT_DECREASE
                viewModel.adjustStock(prod.id, newStock, reason, type)
                productForAdjustment = null
            }
        )
    }

    // Actual Count Sheet Dialog
    if (showActualCountSheet) {
        Dialog(onDismissRequest = { showActualCountSheet = false }) {
            Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.9f)) {
                ActualStockCountSheet(
                    products = inventoryItems,
                    onApproveCount = { adjustments: List<Pair<ProductEntity, Double>> ->
                        val adjustmentsMap = adjustments.associate { it.first.id to it.second }
                        viewModel.approveInventoryCount(
                            adjustments = adjustmentsMap,
                            title = "اعتماد جرد المخزن الدوري"
                        ) {
                            showActualCountSheet = false
                        }
                    },
                    onDismiss = { showActualCountSheet = false }
                )
            }
        }
    }

    // Barcode Scanner Dialog for Inventory
    if (showBarcodeScanner) {
        BarcodeScannerDialog(
            products = products,
            onProductFound = { foundProduct ->
                searchQuery = foundProduct.barcode.ifBlank { foundProduct.sku.ifBlank { foundProduct.name } }
                viewModel.showMessage("✓ تم العثور على: ${foundProduct.name} (الرصيد: ${foundProduct.currentStock} ${foundProduct.unit})")
                showBarcodeScanner = false
            },
            onBarcodeScanned = { code ->
                searchQuery = code
                val match = products.find { it.barcode.equals(code, ignoreCase = true) || it.sku.equals(code, ignoreCase = true) }
                if (match != null) {
                    viewModel.showMessage("✓ تم العثور على: ${match.name}")
                } else {
                    viewModel.showMessage("لا يوجد صنف مسجل بهذا الباركود ($code)")
                }
                showBarcodeScanner = false
            },
            onDismiss = { showBarcodeScanner = false }
        )
    }
}

@Composable
fun ActualStockCountSheet(
    products: List<ProductEntity>,
    onApproveCount: (List<Pair<ProductEntity, Double>>) -> Unit,
    onDismiss: () -> Unit
) {
    val countsMap = remember {
        mutableStateMapOf<String, String>().apply {
            products.forEach { this[it.id] = it.currentStock.toString() }
        }
    }

    Column(modifier = Modifier.padding(16.dp).fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("الجرد الفعلي للمخزون", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Text("أدخل الكميات الفعلية الموجودة على الرف", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = null) }
        }

        Spacer(modifier = Modifier.height(10.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(products, key = { it.id }, contentType = { "inventory_product" }) { prod ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(prod.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                            Text("المسجل بالبرنامج: ${prod.currentStock} ${prod.unit}", style = MaterialTheme.typography.labelSmall)
                        }

                        val currentVal = countsMap[prod.id]?.toDoubleOrNull() ?: prod.currentStock
                        val allowDec = prod.unit in listOf("متر", "سم", "كجم", "جرام", "لتر", "مل", "رول")
                        UnifiedQuantityStepper(
                            quantity = currentVal,
                            onQuantityChange = { newQ ->
                                countsMap[prod.id] = if (allowDec) {
                                    String.format(Locale.US, "%.2f", newQ).trimEnd('0').trimEnd('.')
                                } else {
                                    newQ.toLong().toString()
                                }
                            },
                            unit = prod.unit,
                            title = "الجرد الفعلي: ${prod.name}",
                            allowDecimals = allowDec,
                            minQuantity = 0.0,
                            canDeleteWhenMin = false
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Button(
            onClick = {
                val adjustments = products.map { prod ->
                    val actual = countsMap[prod.id]?.toDoubleOrNull() ?: prod.currentStock
                    Pair(prod, actual)
                }
                onApproveCount(adjustments)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Check, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("اعتماد نتائج الجرد وتحديث المخزون")
        }
    }
}

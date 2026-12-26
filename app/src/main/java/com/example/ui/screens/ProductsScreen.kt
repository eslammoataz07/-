package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.model.CategoryEntity
import com.example.data.model.ItemType
import com.example.data.model.ProductEntity
import com.example.data.model.ServiceRecipeItemEntity
import com.example.data.model.StockMovementType
import com.example.ui.MainViewModel
import com.example.ui.components.BarcodeScannerDialog
import com.example.ui.components.EmptyState
import com.example.ui.components.FabSafeAnimatedVisibility
import com.example.ui.components.StatusBadge
import com.example.ui.components.UnifiedQuantityStepper
import com.example.ui.components.dialogMaxWidth
import com.example.ui.components.fabSafeBottomPadding
import com.example.ui.components.rememberFabVisibility
import kotlinx.coroutines.launch
import java.util.Locale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProductsScreen(
    viewModel: MainViewModel,
    onOpenBarcodePrinting: ((List<String>) -> Unit)? = null
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val canViewProducts = currentUser == null || currentUser?.hasPermission(com.example.data.model.Permissions.PRODUCTS_VIEW) == true
    val canEditProducts = currentUser == null || currentUser?.hasPermission(com.example.data.model.Permissions.PRODUCTS_EDIT) == true
    val canViewCost = currentUser == null || currentUser?.hasPermission(com.example.data.model.Permissions.PRODUCTS_VIEW_COST) == true
    val canAdjustInventory = currentUser == null || currentUser?.hasPermission(com.example.data.model.Permissions.INVENTORY_ADJUST) == true
    val canWriteOffStock = currentUser?.hasPermission(com.example.data.model.Permissions.INVENTORY_WRITE_OFF) == true

    val products by viewModel.products.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val cloudSyncState by viewModel.cloudSyncManager.state.collectAsStateWithLifecycle()
    val excelUiState by viewModel.productExcelState.collectAsStateWithLifecycle()
    val isProductSaving by viewModel.isProductSaving.collectAsStateWithLifecycle()
    val pendingProductIds = cloudSyncState.pendingRowIdsByTable[com.example.cloud.SyncTableRegistry.TABLE_PRODUCTS].orEmpty()
    val currency = settings?.currencySymbol ?: "ج.م"
    val mediaEnabled = settings?.mediaEnabled == true
    val showThumbsInLists by viewModel.showThumbsInLists.collectAsStateWithLifecycle()
    val productThumbMap by viewModel.productThumbMap.collectAsStateWithLifecycle()
    val damagedBalancesMap by viewModel.damagedBalancesMap.collectAsStateWithLifecycle()
    val damagedProductIds = remember(damagedBalancesMap) { damagedBalancesMap.keys }

    var selectedItemTypeTab by remember { mutableStateOf("ALL") } // ALL, PRODUCT, SERVICE, MATERIAL
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategoryId by remember { mutableStateOf<String?>(null) }
    var selectedStockStatus by remember { mutableStateOf("ALL") } // ALL, LOW, OUT
    var selectedActiveFilter by remember { mutableStateOf("ACTIVE") } // ACTIVE, ALL, INACTIVE
    var productToEdit by remember { mutableStateOf<ProductEntity?>(null) }
    var isNewProduct by remember { mutableStateOf(false) }
    var showProductDialog by remember { mutableStateOf(false) }
    var showCategoryDialog by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showExcelImportDialog by remember { mutableStateOf(false) }
    var showDuplicateBarcodesDialog by remember { mutableStateOf(false) }
    var isMultiSelectForBarcode by remember { mutableStateOf(false) }
    val selectedBarcodeProductIds = remember { mutableStateListOf<String>() }
    var productForStockAdjust by remember { mutableStateOf<ProductEntity?>(null) }

    val coroutineScope = rememberCoroutineScope()
    var productToDeleteSafely by remember { mutableStateOf<ProductEntity?>(null) }
    var productBlockedFromDelete by remember { mutableStateOf<ProductEntity?>(null) }
    var viewingProductDetails by remember { mutableStateOf<ProductEntity?>(null) }
    var showDamagedStockScreen by remember { mutableStateOf(false) }
    var productToMarkDamaged by remember { mutableStateOf<ProductEntity?>(null) }

    if (showDamagedStockScreen) {
        DamagedStockScreen(
            viewModel = viewModel,
            onBack = { showDamagedStockScreen = false }
        )
        return
    }

    val cachedFilteredProducts = remember {
        mutableStateOf(
            filterCatalogProducts(
                products = products,
                searchQuery = searchQuery,
                selectedCategoryId = selectedCategoryId,
                selectedStockStatus = selectedStockStatus,
                selectedActiveFilter = selectedActiveFilter,
                selectedItemTypeTab = selectedItemTypeTab,
                damagedProductIds = damagedProductIds
            )
        )
    }
    var hasLoadedInitialCatalog by remember { mutableStateOf(products.isNotEmpty()) }
    val filteredProducts by produceState(
        initialValue = cachedFilteredProducts.value,
        products, searchQuery, selectedCategoryId, selectedStockStatus, selectedActiveFilter, selectedItemTypeTab, damagedProductIds
    ) {
        if (hasLoadedInitialCatalog) {
            kotlinx.coroutines.delay(150)
        }
        val computed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            filterCatalogProducts(
                products = products,
                searchQuery = searchQuery,
                selectedCategoryId = selectedCategoryId,
                selectedStockStatus = selectedStockStatus,
                selectedActiveFilter = selectedActiveFilter,
                selectedItemTypeTab = selectedItemTypeTab,
                damagedProductIds = damagedProductIds
            )
        }
        if (products.isNotEmpty()) {
            hasLoadedInitialCatalog = true
        }
        cachedFilteredProducts.value = computed
        value = computed
    }

    val categoryNameById = remember(categories) {
        categories.associate { it.id to it.name }
    }
    val productCountByCategoryId = remember(products) {
        products.groupingBy { it.categoryId ?: "" }.eachCount()
    }

    val listState = rememberLazyListState()
    val fabVisible = rememberFabVisibility(listState)

    Scaffold(
        floatingActionButton = {
            if (canEditProducts) {
                FabSafeAnimatedVisibility(visible = fabVisible) {
                    FloatingActionButton(
                        onClick = {
                            val defaultType = when (selectedItemTypeTab) {
                                "SERVICE" -> ItemType.SERVICE.name
                                "MATERIAL" -> ItemType.MATERIAL.name
                                else -> ItemType.PRODUCT.name
                            }
                            coroutineScope.launch {
                                val nextSku = viewModel.generateUniqueSku()
                                productToEdit = ProductEntity(
                                    sku = nextSku,
                                    barcode = System.currentTimeMillis().toString().takeLast(10),
                                    itemType = defaultType,
                                    unit = if (defaultType == ItemType.MATERIAL.name) "ورقة" else "قطعة"
                                )
                                isNewProduct = true
                                showProductDialog = true
                            }
                        },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.testTag("add_product_fab")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "إضافة صنف")
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .testTag("products_screen")
        ) {
            // Search and Category Manage Button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("بحث في الأصناف (اسم، كود، باركود)...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "مسح")
                            }
                        }
                    },
                    modifier = Modifier.weight(1f).testTag("product_search_input"),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true
                )
                if (canEditProducts) {
                    Spacer(modifier = Modifier.width(8.dp))
                    IconButton(
                        onClick = { showCategoryDialog = true },
                        modifier = Modifier
                            .size(50.dp)
                            .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(12.dp))
                            .testTag("manage_categories_button")
                    ) {
                        Icon(Icons.Default.Category, contentDescription = "إدارة التصنيفات", tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                }
                if (canViewProducts) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Box {
                        IconButton(
                            onClick = { showOverflowMenu = true },
                            modifier = Modifier
                                .size(50.dp)
                                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
                                .testTag("products_more_menu_button")
                        ) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = "خيارات Excel والباركود",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false }
                        ) {
                            if (canEditProducts) {
                                DropdownMenuItem(
                                    text = { Text("استيراد من Excel / CSV") },
                                    leadingIcon = { Icon(Icons.Default.FileUpload, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        showExcelImportDialog = true
                                    },
                                    modifier = Modifier.testTag("products_menu_import_excel")
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("تنزيل نموذج Excel") },
                                leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    viewModel.generateAndShareProductExcelTemplate { file ->
                                        com.example.util.ShareHelper.shareXlsxFile(
                                            context,
                                            file,
                                            "نموذج استيراد المنتجات - متجري"
                                        )
                                    }
                                },
                                modifier = Modifier.testTag("products_menu_download_template")
                            )
                            DropdownMenuItem(
                                text = { Text("تصدير المنتجات (Excel)") },
                                leadingIcon = { Icon(Icons.Default.FileDownload, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    viewModel.exportProductsStreamingToExcel { res ->
                                        res.files.firstOrNull()?.let { f ->
                                            com.example.util.ShareHelper.shareXlsxFile(
                                                context,
                                                f,
                                                "تصدير منتجات متجري (${res.totalExported} منتج)"
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("products_menu_export_excel")
                            )
                            DropdownMenuItem(
                                text = { Text("فحص الباركودات المكررة") },
                                leadingIcon = { Icon(Icons.Default.QrCodeScanner, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    showDuplicateBarcodesDialog = true
                                },
                                modifier = Modifier.testTag("products_menu_duplicate_barcodes")
                            )
                            DropdownMenuItem(
                                text = { Text("رصيد التالف والهالك (${damagedProductIds.size})") },
                                leadingIcon = { Icon(Icons.Default.BrokenImage, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    showOverflowMenu = false
                                    showDamagedStockScreen = true
                                },
                                modifier = Modifier.testTag("products_menu_damaged_stock")
                            )
                            if (onOpenBarcodePrinting != null) {
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("طباعة الباركود وتوليده") },
                                    leadingIcon = { Icon(Icons.Default.Print, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenBarcodePrinting(emptyList())
                                    },
                                    modifier = Modifier.testTag("products_menu_barcode_print")
                                )
                                DropdownMenuItem(
                                    text = { Text(if (isMultiSelectForBarcode) "إنهاء تحديد الطباعة" else "تحديد منتجات لطباعة الباركود") },
                                    leadingIcon = { Icon(Icons.Default.CheckBox, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        isMultiSelectForBarcode = !isMultiSelectForBarcode
                                        if (!isMultiSelectForBarcode) {
                                            selectedBarcodeProductIds.clear()
                                        }
                                    },
                                    modifier = Modifier.testTag("products_menu_multiselect_barcode")
                                )
                            }
                        }
                    }
                }
            }

            // شريط تقدم خلفي غير معطّل أثناء تصدير/استيراد Excel
            if (excelUiState.isExporting || excelUiState.isImporting) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            val label = if (excelUiState.isExporting) {
                                "جاري تصدير Excel: ${excelUiState.exportProgressRows} / ${excelUiState.exportTotalRows}"
                            } else {
                                val p = excelUiState.importProgress
                                "جاري استيراد Excel: ${p?.processedRows ?: 0} صف (+${p?.addedCount ?: 0})"
                            }
                            Text(label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        }
                        TextButton(onClick = { viewModel.cancelActiveProductExcelOperation() }) {
                            Text("إلغاء", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            if (isMultiSelectForBarcode && onOpenBarcodePrinting != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth().testTag("products_multiselect_bar")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "تم تحديد ${selectedBarcodeProductIds.size}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            TextButton(
                                onClick = {
                                    val visibleIds = filteredProducts.map { it.id }
                                    if (visibleIds.all { it in selectedBarcodeProductIds }) {
                                        selectedBarcodeProductIds.removeAll(visibleIds.toSet())
                                    } else {
                                        visibleIds.forEach { id ->
                                            if (id !in selectedBarcodeProductIds) selectedBarcodeProductIds.add(id)
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("products_multiselect_toggle_all")
                            ) {
                                Text("الكل")
                            }
                            Button(
                                onClick = {
                                    val chosen = selectedBarcodeProductIds.toList()
                                    isMultiSelectForBarcode = false
                                    selectedBarcodeProductIds.clear()
                                    onOpenBarcodePrinting(chosen)
                                },
                                enabled = selectedBarcodeProductIds.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("products_multiselect_print_button")
                            ) {
                                Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("طباعة (${selectedBarcodeProductIds.size})")
                            }
                            IconButton(
                                onClick = {
                                    isMultiSelectForBarcode = false
                                    selectedBarcodeProductIds.clear()
                                },
                                modifier = Modifier.size(40.dp).testTag("products_multiselect_cancel")
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "إلغاء التحديد")
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 1. Item Types Tab Filter: الكل | منتجات | خدمات | خامات
            val countProducts = remember(products) { products.count { it.itemType == ItemType.PRODUCT.name } }
            val countServices = remember(products) { products.count { it.itemType == ItemType.SERVICE.name } }
            val countMaterials = remember(products) { products.count { it.itemType == ItemType.MATERIAL.name } }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilterChip(
                        selected = selectedItemTypeTab == "ALL",
                        onClick = { selectedItemTypeTab = "ALL" },
                        label = { Text("الكل (${products.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = selectedItemTypeTab == "PRODUCT",
                        onClick = { selectedItemTypeTab = "PRODUCT" },
                        label = { Text("📦 منتج ($countProducts)", fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                        modifier = Modifier.weight(1.1f)
                    )
                    FilterChip(
                        selected = selectedItemTypeTab == "SERVICE",
                        onClick = { selectedItemTypeTab = "SERVICE" },
                        label = { Text("🛠️ خدمة ($countServices)", fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                        modifier = Modifier.weight(1.1f)
                    )
                    FilterChip(
                        selected = selectedItemTypeTab == "MATERIAL",
                        onClick = { selectedItemTypeTab = "MATERIAL" },
                        label = { Text("🧱 خامة ($countMaterials)", fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                        modifier = Modifier.weight(1.1f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 2. Active / Stock / Category Filters Row
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                item {
                    FilterChip(
                        selected = selectedActiveFilter == "ACTIVE",
                        onClick = { selectedActiveFilter = if (selectedActiveFilter == "ACTIVE") "ALL" else "ACTIVE" },
                        label = { Text("نشط") }
                    )
                }
                item {
                    val lowCount = remember(products) { products.count { it.itemType != ItemType.SERVICE.name && it.currentStock > 0 && it.currentStock <= it.minStock } }
                    FilterChip(
                        selected = selectedStockStatus == "LOW",
                        onClick = { selectedStockStatus = if (selectedStockStatus == "LOW") "ALL" else "LOW" },
                        label = { Text("منخفض 🟠 ($lowCount)") }
                    )
                }
                item {
                    val outCount = remember(products) { products.count { it.itemType != ItemType.SERVICE.name && it.currentStock <= 0 } }
                    FilterChip(
                        selected = selectedStockStatus == "OUT",
                        onClick = { selectedStockStatus = if (selectedStockStatus == "OUT") "ALL" else "OUT" },
                        label = { Text("نفد 🔴 ($outCount)") }
                    )
                }
                item {
                    val damagedCount = remember(products, damagedProductIds) {
                        products.count { it.itemType != ItemType.SERVICE.name && it.id in damagedProductIds }
                    }
                    FilterChip(
                        selected = selectedStockStatus == "DAMAGED",
                        onClick = { selectedStockStatus = if (selectedStockStatus == "DAMAGED") "ALL" else "DAMAGED" },
                        label = { Text("تالف ($damagedCount)") },
                        modifier = Modifier.testTag("products_filter_damaged")
                    )
                }
                items(categories, key = { it.id }, contentType = { "category" }) { cat ->
                    val count = productCountByCategoryId[cat.id] ?: 0
                    FilterChip(
                        selected = selectedCategoryId == cat.id,
                        onClick = { selectedCategoryId = if (selectedCategoryId == cat.id) null else cat.id },
                        label = { Text("${cat.name} ($count)") }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Items List
            if (filteredProducts.isEmpty()) {
                EmptyState(
                    icon = when (selectedItemTypeTab) {
                        "SERVICE" -> Icons.Default.Build
                        "MATERIAL" -> Icons.Default.Layers
                        else -> Icons.Default.Inventory
                    },
                    title = "لا توجد أصناف مطابقة",
                    message = "أضف أصنافك (منتجات، خدمات، أو خامات) لتنظيم أعمالك ومبيعاتك ومخزونك بكل دقة",
                    actionText = if (canEditProducts) "إضافة صنف جديد" else null,
                    onActionClick = if (canEditProducts) {
                        {
                            val defaultType = when (selectedItemTypeTab) {
                                "SERVICE" -> ItemType.SERVICE.name
                                "MATERIAL" -> ItemType.MATERIAL.name
                                else -> ItemType.PRODUCT.name
                            }
                            coroutineScope.launch {
                                val nextSku = viewModel.generateUniqueSku()
                                productToEdit = ProductEntity(
                                    sku = nextSku,
                                    itemType = defaultType,
                                    unit = if (defaultType == ItemType.MATERIAL.name) "ورقة" else "قطعة"
                                )
                                isNewProduct = true
                                showProductDialog = true
                            }
                        }
                    } else null
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(bottom = fabSafeBottomPadding()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f).testTag("products_lazy_column")
                ) {
                    items(filteredProducts, key = { it.id }, contentType = { "product" }) { product ->
                        val categoryName = categoryNameById[product.categoryId] ?: "عام"
                        val isSelectedForPrint = product.id in selectedBarcodeProductIds
                        val toggleSelection = {
                            if (isSelectedForPrint) {
                                selectedBarcodeProductIds.remove(product.id)
                            } else {
                                selectedBarcodeProductIds.add(product.id)
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (isMultiSelectForBarcode) {
                                        Modifier.clickable { toggleSelection() }
                                    } else {
                                        Modifier
                                    }
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isMultiSelectForBarcode) {
                                Checkbox(
                                    checked = isSelectedForPrint,
                                    onCheckedChange = { toggleSelection() },
                                    modifier = Modifier.testTag("product_select_checkbox_${product.id}")
                                )
                            }
                            Box(modifier = Modifier.weight(1f)) {
                                ProductRowCard(
                                    product = product,
                                    categoryName = categoryName,
                                    currency = currency,
                                    canEditProducts = canEditProducts,
                                    canViewCost = canViewCost,
                                    canAdjustInventory = canAdjustInventory,
                                    isPendingSync = product.id in pendingProductIds,
                                    damagedQty = damagedBalancesMap[product.id]?.damagedQty ?: 0.0,
                                    thumbHash = if (mediaEnabled && showThumbsInLists) productThumbMap[product.id] else null,
                                    mediaStorage = if (mediaEnabled && showThumbsInLists) viewModel.mediaStorage else null,
                                    onEdit = {
                                        productToEdit = product
                                        isNewProduct = false
                                        showProductDialog = true
                                    },
                                    onViewDetails = { viewingProductDetails = product },
                                    onToggleActive = { viewModel.toggleProductActive(product) },
                                    onDelete = {
                                        coroutineScope.launch {
                                            val hasHistory = viewModel.productHasHistory(product.id)
                                            if (hasHistory) {
                                                productBlockedFromDelete = product
                                            } else {
                                                productToDeleteSafely = product
                                            }
                                        }
                                    },
                                    onAdjustStock = { productForStockAdjust = product },
                                    onMarkDamaged = { productToMarkDamaged = product }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Add / Edit Product/Service/Material Dialog
    if (showProductDialog && productToEdit != null) {
        ProductFormDialog(
            product = productToEdit!!,
            categories = categories,
            allProducts = products,
            isNew = isNewProduct,
            currency = currency,
            viewModel = viewModel,
            canAdjustInventory = canAdjustInventory,
            isSaving = isProductSaving,
            onDismiss = { showProductDialog = false },
            onSaveWithRecipe = { updatedProduct, recipeList ->
                viewModel.saveProductWithRecipe(
                    product = updatedProduct,
                    recipe = recipeList,
                    isNew = isNewProduct,
                    onSuccess = { showProductDialog = false }
                )
            },
            onSaveWithStockMeta = { updatedProduct, recipeList, expectedStock, stockEdited ->
                viewModel.saveProductWithRecipe(
                    product = updatedProduct,
                    recipe = recipeList,
                    isNew = isNewProduct,
                    onSuccess = { showProductDialog = false },
                    expectedCurrentStock = expectedStock,
                    stockEdited = stockEdited
                )
            }
        )
    }

    // Category Management Dialog
    if (showCategoryDialog) {
        CategoriesManagementDialog(
            categories = categories,
            onDismiss = { showCategoryDialog = false },
            onSaveCategory = { cat -> viewModel.saveCategory(cat) {} },
            onDeleteCategory = { cat -> viewModel.deleteCategory(cat) }
        )
    }

    // Excel Import Dialog
    if (showExcelImportDialog) {
        ProductExcelImportDialog(
            viewModel = viewModel,
            onDismiss = { showExcelImportDialog = false }
        )
    }

    // Duplicate Barcodes Inspector Dialog
    if (showDuplicateBarcodesDialog) {
        DuplicateBarcodesInspectorDialog(
            viewModel = viewModel,
            canEditProducts = canEditProducts,
            onDismiss = { showDuplicateBarcodesDialog = false }
        )
    }

    // Stock Adjustment Dialog (for Products and Materials)
    productForStockAdjust?.let { prod ->
        StockAdjustmentDialog(
            product = prod,
            onDismiss = { productForStockAdjust = null },
            onConfirm = { newStock: Double, reason: String ->
                val type = if (newStock >= prod.currentStock) StockMovementType.ADJUSTMENT_INCREASE else StockMovementType.ADJUSTMENT_DECREASE
                viewModel.adjustStock(prod.id, newStock, reason, type)
                productForStockAdjust = null
            }
        )
    }

    // Mark Damaged Dialog
    productToMarkDamaged?.let { prod ->
        com.example.ui.components.MarkDamagedDialog(
            product = prod,
            currency = currency,
            canViewCost = canViewCost,
            allowNegativeStock = settings?.allowNegativeStock == true,
            canWriteOff = canWriteOffStock,
            onDismiss = { productToMarkDamaged = null },
            onConfirm = { qty, reason, notes, writeOffNow ->
                viewModel.markStockDamaged(
                    productId = prod.id,
                    quantity = qty,
                    reason = reason,
                    notes = notes,
                    writeOffNow = writeOffNow
                ) { ok ->
                    if (ok) productToMarkDamaged = null
                }
            }
        )
    }

    // Safe Delete Dialog
    productToDeleteSafely?.let { prod ->
        val typeAr = ItemType.fromString(prod.itemType).getArabicName()
        AlertDialog(
            onDismissRequest = { productToDeleteSafely = null },
            icon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("تأكيد حذف $typeAr", fontWeight = FontWeight.Bold) },
            text = { Text("هل أنت متأكد من حذف \"${prod.name}\" نهائياً؟ هذا الصنف لم يدخل في أي عمليات مبيعات أو فواتير.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteProduct(prod)
                        productToDeleteSafely = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("حذف")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { productToDeleteSafely = null }) {
                    Text("إلغاء")
                }
            }
        )
    }

    // Blocked Delete Dialog
    productBlockedFromDelete?.let { prod ->
        val typeAr = ItemType.fromString(prod.itemType).getArabicName()
        AlertDialog(
            onDismissRequest = { productBlockedFromDelete = null },
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("لا يمكن حذف هذا $typeAr", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text("الصنف \"${prod.name}\" مرتبط بحركات سابقة (فواتير بيع أو شراء أو استهلاك أو جرد مخزني).\n\nلحماية دقة الحسابات، لا يمكن حذفه نهائياً.")
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("💡 يمكنك \"تعطيل $typeAr\" بدلاً من الحذف لمنعه من الظهور في نقطة البيع أو الشراء.", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.toggleProductActive(prod)
                        productBlockedFromDelete = null
                    }
                ) {
                    Text(if (prod.isActive) "تعطيل $typeAr الآن" else "إغلاق")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { productBlockedFromDelete = null }) {
                    Text("إلغاء")
                }
            }
        )
    }

    // View Details Dialog
    viewingProductDetails?.let { prod ->
        val categoryName = categories.find { it.id == prod.categoryId }?.name ?: "عام"
        ProductDetailsDialog(
            product = prod,
            categoryName = categoryName,
            currency = currency,
            viewModel = viewModel,
            canEditProducts = canEditProducts,
            canViewCost = canViewCost,
            onDismiss = { viewingProductDetails = null },
            onEdit = {
                productToEdit = prod
                isNewProduct = false
                viewingProductDetails = null
                showProductDialog = true
            },
            onToggleActive = {
                viewModel.toggleProductActive(prod)
                viewingProductDetails = null
            },
            onDelete = {
                viewingProductDetails = null
                coroutineScope.launch {
                    val hasHistory = viewModel.productHasHistory(prod.id)
                    if (hasHistory) {
                        productBlockedFromDelete = prod
                    } else {
                        productToDeleteSafely = prod
                    }
                }
            }
        )
    }
}

@Composable
fun ProductRowCard(
    product: ProductEntity,
    categoryName: String,
    currency: String,
    canEditProducts: Boolean = true,
    canViewCost: Boolean = true,
    canAdjustInventory: Boolean = true,
    isPendingSync: Boolean = false,
    damagedQty: Double = 0.0,
    thumbHash: String? = null,
    mediaStorage: com.example.util.media.MediaStorage? = null,
    onEdit: () -> Unit,
    onViewDetails: () -> Unit,
    onToggleActive: () -> Unit,
    onDelete: () -> Unit,
    onAdjustStock: () -> Unit,
    onMarkDamaged: () -> Unit = {}
) {
    val itemType = ItemType.fromString(product.itemType)

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth().testTag("product_card_${product.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Top Row: Icon, Name, Type Badge, Stock Badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .background(
                                when (itemType) {
                                    ItemType.SERVICE -> Color(0xFF673AB7).copy(alpha = 0.12f)
                                    ItemType.MATERIAL -> Color(0xFFE65100).copy(alpha = 0.12f)
                                    ItemType.PRODUCT, ItemType.CUSTOM_JOB -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                },
                                RoundedCornerShape(10.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (mediaStorage != null && !thumbHash.isNullOrBlank()) {
                            com.example.ui.components.MediaLocalThumbBox(
                                thumbHash = thumbHash,
                                storage = mediaStorage,
                                contentDescriptionText = product.name,
                                size = 44.dp,
                                cornerRadius = 10.dp
                            ) {
                                Icon(
                                    imageVector = when (itemType) {
                                        ItemType.SERVICE -> Icons.Default.Build
                                        ItemType.MATERIAL -> Icons.Default.Layers
                                        ItemType.PRODUCT, ItemType.CUSTOM_JOB -> Icons.Default.Inventory2
                                    },
                                    contentDescription = null,
                                    tint = when (itemType) {
                                        ItemType.SERVICE -> Color(0xFF673AB7)
                                        ItemType.MATERIAL -> Color(0xFFE65100)
                                        ItemType.PRODUCT, ItemType.CUSTOM_JOB -> MaterialTheme.colorScheme.primary
                                    }
                                )
                            }
                        } else {
                            Icon(
                                imageVector = when (itemType) {
                                    ItemType.SERVICE -> Icons.Default.Build
                                    ItemType.MATERIAL -> Icons.Default.Layers
                                    ItemType.PRODUCT, ItemType.CUSTOM_JOB -> Icons.Default.Inventory2
                                },
                                contentDescription = null,
                                tint = when (itemType) {
                                    ItemType.SERVICE -> Color(0xFF673AB7)
                                    ItemType.MATERIAL -> Color(0xFFE65100)
                                    ItemType.PRODUCT, ItemType.CUSTOM_JOB -> MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = product.name,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = if (product.isActive) MaterialTheme.colorScheme.onSurface else Color.Gray
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            // Type Badge
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = when (itemType) {
                                    ItemType.SERVICE -> Color(0xFF673AB7).copy(alpha = 0.15f)
                                    ItemType.MATERIAL -> Color(0xFFE65100).copy(alpha = 0.15f)
                                    ItemType.PRODUCT, ItemType.CUSTOM_JOB -> MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                }
                            ) {
                                Text(
                                    text = itemType.getArabicName(),
                                    color = when (itemType) {
                                        ItemType.SERVICE -> Color(0xFF673AB7)
                                        ItemType.MATERIAL -> Color(0xFFE65100)
                                        ItemType.PRODUCT, ItemType.CUSTOM_JOB -> MaterialTheme.colorScheme.primary
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                )
                            }
                            if (!product.isActive) {
                                Spacer(modifier = Modifier.width(6.dp))
                                StatusBadge(text = "معطل", color = Color.Gray)
                            }
                            if (isPendingSync) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Box(modifier = Modifier.testTag("pending_sync_badge_${product.id}")) {
                                    StatusBadge(text = "مزامنة معلّقة", color = Color(0xFFD97706))
                                }
                            }
                            if (damagedQty > 0.0) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Box(modifier = Modifier.testTag("damaged_badge_${product.id}")) {
                                    StatusBadge(
                                        text = "تالف ${com.example.util.UnitPolicy.formatQty(damagedQty)}",
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (product.sku.isNotBlank()) "كود: ${product.sku} • $categoryName" else categoryName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Stock status badge
                when (itemType) {
                    ItemType.SERVICE, ItemType.CUSTOM_JOB -> {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color(0xFF673AB7).copy(alpha = 0.1f)
                        ) {
                            Text(
                                text = if (itemType == ItemType.SERVICE) "🛠️ خدمة تنفيذ" else "🛠️ شغل مخصص",
                                color = Color(0xFF673AB7),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    ItemType.MATERIAL, ItemType.PRODUCT -> {
                        val isOut = product.currentStock <= 0
                        val isLow = product.currentStock <= product.minStock
                        StatusBadge(
                            text = if (isOut) "🔴 نفد" else if (isLow) "🟠 ${product.currentStock} ${product.unit}" else "🟢 ${product.currentStock} ${product.unit}",
                            color = when {
                                isOut -> Color.Red
                                isLow -> Color(0xFFED6C02)
                                else -> Color(0xFF2E7D32)
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(8.dp))

            // Pricing and Info details row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (itemType) {
                    ItemType.PRODUCT -> {
                        Column {
                            Text("سعر البيع", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                text = String.format(Locale.US, "%.2f %s", product.sellPrice, currency),
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (canViewCost) {
                            Column {
                                Text("سعر التكلفة", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    text = String.format(Locale.US, "%.2f %s", product.buyPrice, currency),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                            Column {
                                val margin = product.sellPrice - product.buyPrice
                                Text("هامش الربح", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    text = String.format(Locale.US, "%.2f %s", margin, currency),
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (margin > 0) Color(0xFF2E7D32) else Color.Red
                                )
                            }
                        }
                    }
                    ItemType.SERVICE -> {
                        Column {
                            Text("سعر البيع الافتراضي", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                text = String.format(Locale.US, "%.2f %s", product.sellPrice, currency),
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFF673AB7)
                            )
                        }
                        Column {
                            Text("مواد التنفيذ (Recipe)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                text = if (product.recipeNotes.isNotBlank()) "تستهلك خامات" else "بدون خامات ثابتة",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    ItemType.MATERIAL -> {
                        if (canViewCost) {
                            Column {
                                Text("تكلفة الشراء للوحدة", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    text = String.format(Locale.US, "%.2f %s / %s", product.buyPrice, currency, product.unit),
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                                    color = Color(0xFFE65100)
                                )
                            }
                        }
                        Column {
                            Text("رصيد المخزون", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                text = "${product.currentStock} ${product.unit}",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                        }
                    }
                    ItemType.CUSTOM_JOB -> {
                        Column {
                            Text("شغل مخصص", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                text = String.format(Locale.US, "%.2f %s", product.sellPrice, currency),
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                // Action buttons: Adjust Stock (if product or material), Edit, Overflow Menu
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (canAdjustInventory && itemType != ItemType.SERVICE && itemType != ItemType.CUSTOM_JOB) {
                        IconButton(onClick = onAdjustStock, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Tune, contentDescription = "تسوية المخزون", tint = MaterialTheme.colorScheme.secondary)
                        }
                    }
                    if (canEditProducts) {
                        IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Edit, contentDescription = "تعديل", tint = MaterialTheme.colorScheme.primary)
                        }
                    }

                    Box {
                        var menuExpanded by remember { mutableStateOf(false) }
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.size(36.dp).testTag("product_more_menu_${product.id}")
                        ) {
                            Icon(Icons.Default.MoreVert, contentDescription = "المزيد", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }

                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false }
                        ) {
                            if (canEditProducts) {
                                DropdownMenuItem(
                                    text = { Text("تعديل الصنف") },
                                    onClick = {
                                        menuExpanded = false
                                        onEdit()
                                    },
                                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("عرض التفاصيل") },
                                onClick = {
                                    menuExpanded = false
                                    onViewDetails()
                                },
                                leadingIcon = { Icon(Icons.Default.Info, contentDescription = null) }
                            )
                            if (canAdjustInventory && itemType != ItemType.SERVICE) {
                                DropdownMenuItem(
                                    text = { Text("تعديل المخزون") },
                                    onClick = {
                                        menuExpanded = false
                                        onAdjustStock()
                                    },
                                    leadingIcon = { Icon(Icons.Default.Tune, contentDescription = null) }
                                )
                                if (itemType != ItemType.CUSTOM_JOB) {
                                    DropdownMenuItem(
                                        text = { Text("تحويل لتالف", color = MaterialTheme.colorScheme.error) },
                                        onClick = {
                                            menuExpanded = false
                                            onMarkDamaged()
                                        },
                                        leadingIcon = { Icon(Icons.Default.BrokenImage, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                        modifier = Modifier.testTag("product_mark_damaged_${product.id}")
                                    )
                                }
                            }
                            if (canEditProducts) {
                                DropdownMenuItem(
                                    text = { Text(if (product.isActive) "تعطيل الصنف" else "إعادة تفعيل الصنف") },
                                    onClick = {
                                        menuExpanded = false
                                        onToggleActive()
                                    },
                                    leadingIcon = {
                                        Icon(
                                            if (product.isActive) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = null,
                                            tint = if (product.isActive) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary
                                        )
                                    }
                                )
                                Divider()
                                DropdownMenuItem(
                                    text = { Text("حذف الصنف", color = MaterialTheme.colorScheme.error) },
                                    onClick = {
                                        menuExpanded = false
                                        onDelete()
                                    },
                                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ProductDetailsDialog(
    product: ProductEntity,
    categoryName: String,
    currency: String,
    viewModel: MainViewModel,
    canEditProducts: Boolean = true,
    canViewCost: Boolean = true,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onToggleActive: () -> Unit,
    onDelete: () -> Unit
) {
    val itemType = ItemType.fromString(product.itemType)
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    var recipeItems by remember { mutableStateOf<List<ServiceRecipeItemEntity>>(emptyList()) }
    var showShareCardDialog by remember { mutableStateOf(false) }
    var showCatalogDialog by remember { mutableStateOf(false) }

    LaunchedEffect(product.id) {
        if (itemType == ItemType.SERVICE) {
            recipeItems = viewModel.getRecipeForServiceSync(product.id)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.85f)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(product.name, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                        Text(
                            text = "النوع: ${itemType.getArabicName()} • كود: ${product.sku.ifBlank { "—" }} • التصنيف: $categoryName",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Divider()
                Spacer(modifier = Modifier.height(10.dp))

                val detailSettings by viewModel.storeSettings.collectAsStateWithLifecycle()
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (detailSettings?.mediaEnabled == true) {
                        item {
                            com.example.ui.components.ProductImagesDetailsStrip(
                                productId = product.id,
                                productName = product.name,
                                mediaRepository = viewModel.mediaRepository
                            )
                        }
                    }
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                when (itemType) {
                                    ItemType.PRODUCT -> {
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("سعر البيع:")
                                            Text(String.format(Locale.US, "%.2f %s", product.sellPrice, currency), fontWeight = FontWeight.Bold)
                                        }
                                        if (canViewCost) {
                                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text("سعر التكلفة:")
                                                Text(String.format(Locale.US, "%.2f %s", product.buyPrice, currency))
                                            }
                                        }
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("الرصيد بالمخزن:")
                                            Text("${product.currentStock} ${product.unit}", fontWeight = FontWeight.Bold)
                                        }
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("حد أدنى المخزون:")
                                            Text("${product.minStock} ${product.unit}")
                                        }
                                        val detailsDamagedBalances by viewModel.damagedBalancesMap.collectAsStateWithLifecycle()
                                        val detailsDamagedQty = detailsDamagedBalances[product.id]?.damagedQty ?: 0.0
                                        if (detailsDamagedQty > 0.0) {
                                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text("رصيد التالف (منفصل):", color = MaterialTheme.colorScheme.error)
                                                Text("${com.example.util.UnitPolicy.formatQty(detailsDamagedQty)} ${product.unit}", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                    ItemType.SERVICE -> {
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("سعر البيع الافتراضي:")
                                            Text(String.format(Locale.US, "%.2f %s", product.sellPrice, currency), fontWeight = FontWeight.Bold)
                                        }
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("حالة المخزون:")
                                            Text("خدمة غير مرتبطة بمخزون مباشر", fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                    ItemType.MATERIAL -> {
                                        if (canViewCost) {
                                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text("تكلفة الشراء:")
                                                Text(String.format(Locale.US, "%.2f %s / %s", product.buyPrice, currency, product.unit), fontWeight = FontWeight.Bold)
                                            }
                                        }
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("الرصيد بالمخزن:")
                                            Text("${product.currentStock} ${product.unit}", fontWeight = FontWeight.Bold)
                                        }
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("حد أدنى المخزون:")
                                            Text("${product.minStock} ${product.unit}")
                                        }
                                    }
                                    ItemType.CUSTOM_JOB -> {
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("سعر البيع:")
                                            Text(String.format(Locale.US, "%.2f %s", product.sellPrice, currency), fontWeight = FontWeight.Bold)
                                        }
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("طبيعة البند:")
                                            Text("شغل مخصص حسب طلب العميل", fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("حالة الصنف:")
                                    Text(if (product.isActive) "🟢 نشط" else "🔴 معطل", fontWeight = FontWeight.Bold)
                                }
                                if (product.barcode.isNotBlank()) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("الباركود:")
                                        Text(product.barcode)
                                    }
                                }
                            }
                        }
                    }

                    // Recipe materials if Service
                    if (itemType == ItemType.SERVICE) {
                        item {
                            Text("مواد التنفيذ (الخامات المستهلكة للخدمة):", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                            if (recipeItems.isEmpty()) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                ) {
                                    Text("لا توجد مواد تنفيذ مضافة لهذه الخدمة (خدمة خالصة مثل التصميم).", modifier = Modifier.padding(10.dp), fontSize = 12.sp)
                                }
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    recipeItems.forEach { r ->
                                        Surface(
                                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f),
                                            shape = RoundedCornerShape(8.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(8.dp).fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Text("🧱 ${r.materialName}", fontWeight = FontWeight.SemiBold)
                                                Text("${r.quantityPerUnit} ${r.unit}", color = MaterialTheme.colorScheme.primary)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (product.description.isNotBlank()) {
                        item {
                            Text("الوصف والملاحظات:", style = MaterialTheme.typography.labelMedium)
                            Text(product.description, style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    // Danger Zone / إجراءات خطرة
                    if (canEditProducts) {
                        item {
                            Spacer(modifier = Modifier.height(12.dp))
                            Card(
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(
                                        text = "إجراءات التحكم والحذف",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.error
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))

                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = onToggleActive,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text(if (product.isActive) "تعطيل الصنف" else "تفعيل الصنف", fontSize = 12.sp)
                                        }

                                        Button(
                                            onClick = onDelete,
                                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("حذف الصنف", fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { showShareCardDialog = true },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("product_share_card_btn")
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("بطاقة منتج")
                    }
                    OutlinedButton(
                        onClick = { showCatalogDialog = true },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("product_share_catalog_btn")
                    ) {
                        Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("كتالوج PDF")
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("إغلاق")
                    }
                    if (canEditProducts) {
                        Button(onClick = onEdit, modifier = Modifier.weight(1.5f)) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("تعديل البيانات")
                        }
                    }
                }
            }
        }
    }

    if (showShareCardDialog) {
        com.example.ui.components.ShareProductCardDialog(
            product = product,
            viewModel = viewModel,
            currentUser = currentUser,
            onDismiss = { showShareCardDialog = false }
        )
    }

    if (showCatalogDialog) {
        com.example.ui.components.CatalogBuilderDialog(
            viewModel = viewModel,
            currentUser = currentUser,
            onDismiss = { showCatalogDialog = false }
        )
    }
}

@Composable
fun ProductFormDialog(
    product: ProductEntity,
    categories: List<CategoryEntity>,
    allProducts: List<ProductEntity>,
    isNew: Boolean,
    currency: String,
    viewModel: MainViewModel,
    canAdjustInventory: Boolean = true,
    isSaving: Boolean = false,
    onDismiss: () -> Unit,
    onSaveWithRecipe: (ProductEntity, List<ServiceRecipeItemEntity>) -> Unit,
    onSaveWithStockMeta: ((ProductEntity, List<ServiceRecipeItemEntity>, expectedStock: Double?, stockEdited: Boolean) -> Unit)? = null
) {
    var itemType by remember { mutableStateOf(product.itemType) }
    var name by remember { mutableStateOf(product.name) }
    var sku by remember { mutableStateOf(product.sku) }
    var barcode by remember { mutableStateOf(product.barcode) }
    var selectedCategoryId by remember { mutableStateOf(product.categoryId) }
    var buyPrice by remember { mutableStateOf(if (product.buyPrice > 0) product.buyPrice.toString() else "") }
    var sellPrice by remember { mutableStateOf(if (product.sellPrice > 0) product.sellPrice.toString() else "") }
    var wholesalePrice by remember { mutableStateOf(if (product.wholesalePrice > 0) product.wholesalePrice.toString() else "") }
    val initialStockSnapshot = remember(product.id) { com.example.util.UnitPolicy.roundQty(product.currentStock) }
    var stockTouched by remember(product.id) { mutableStateOf(false) }
    var currentStock by remember(product.id) {
        mutableStateOf(
            if (isNew && itemType != ItemType.SERVICE.name) {
                if (product.currentStock != 0.0) com.example.util.UnitPolicy.formatQty(product.currentStock) else ""
            } else {
                com.example.util.UnitPolicy.formatQty(product.currentStock)
            }
        )
    }
    var minStock by remember { mutableStateOf(com.example.util.UnitPolicy.formatQty(product.minStock)) }
    var unit by remember { mutableStateOf(product.unit.ifBlank { if (itemType == ItemType.MATERIAL.name) "ورقة" else "قطعة" }) }
    var allowDecimalQty by remember {
        mutableStateOf(
            when {
                itemType == ItemType.SERVICE.name -> false
                isNew -> com.example.util.UnitPolicy.allowsDecimal(unit)
                else -> product.allowDecimalQty
            }
        )
    }
    var allowDecimalManuallyToggled by remember { mutableStateOf(false) }
    var isCustomUnit by remember {
        mutableStateOf(unit.isNotBlank() && unit !in com.example.util.UnitPolicy.SUGGESTED_UNITS)
    }
    var customUnitText by remember { mutableStateOf(if (isCustomUnit) unit else "") }
    var description by remember { mutableStateOf(product.description) }
    var recipeNotes by remember { mutableStateOf(product.recipeNotes) }
    var showAdvancedOptions by remember { mutableStateOf(!isNew && (product.wholesalePrice > 0 || product.minStock != 5.0)) }

    // Service Recipe Management
    var recipeList by remember { mutableStateOf<List<ServiceRecipeItemEntity>>(emptyList()) }
    var showAddRecipeMaterialDialog by remember { mutableStateOf(false) }
    var showBarcodeScannerInForm by remember { mutableStateOf(false) }

    LaunchedEffect(product.id) {
        if (!isNew && product.itemType == ItemType.SERVICE.name) {
            recipeList = viewModel.getRecipeForServiceSync(product.id)
        }
    }

    val availableMaterials = remember(allProducts) {
        allProducts.filter { it.itemType == ItemType.MATERIAL.name && it.isActive }
    }

    // Suggested units for materials & products
    val suggestedUnits = com.example.util.UnitPolicy.SUGGESTED_UNITS + "أخرى"

    // Estimated recipe cost per unit
    val calculatedRecipeCost = remember(recipeList, allProducts) {
        recipeList.sumOf { r ->
            val mat = allProducts.find { it.id == r.materialId }
            val unitCost = mat?.buyPrice ?: 0.0
            r.quantityPerUnit * unitCost
        }
    }

    val parsedBuyPrice = if (itemType == ItemType.SERVICE.name) calculatedRecipeCost
        else com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(buyPrice)
    val parsedSellPrice = com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(sellPrice)
    val parsedWholesalePrice = com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(wholesalePrice)
    val buyPriceError = if (itemType != ItemType.SERVICE.name && buyPrice.isNotBlank() && parsedBuyPrice == null) {
        "صيغة سعر الشراء غير صالحة"
    } else null
    val sellPriceError = if (itemType != ItemType.MATERIAL.name && sellPrice.isNotBlank() && parsedSellPrice == null) {
        "صيغة سعر البيع غير صالحة"
    } else null
    val wholesalePriceError = if (itemType == ItemType.PRODUCT.name && wholesalePrice.isNotBlank() && parsedWholesalePrice == null) {
        "صيغة سعر الجملة غير صالحة"
    } else null

    val stockFieldEnabled = isNew || canAdjustInventory
    val parsedCurrentStock = when {
        itemType == ItemType.SERVICE.name -> 0.0
        !isNew && !stockTouched -> initialStockSnapshot
        else -> com.example.util.UnitPolicy.parseQtyOrNull(currentStock.ifBlank { "0" }, allowDecimals = allowDecimalQty)
    }
    val parsedMinStock = if (itemType == ItemType.SERVICE.name) 0.0
        else com.example.util.UnitPolicy.parseQtyOrNull(minStock.ifBlank { "5" }, allowDecimals = allowDecimalQty)
    val stockValidationError = if (itemType != ItemType.SERVICE.name && (isNew || stockTouched) && currentStock.isNotBlank() && parsedCurrentStock == null) {
        if (allowDecimalQty) "صيغة الكمية غير صالحة" else "الوحدة لا تقبل الكسور — فعّل الكسور أو أدخل رقماً صحيحاً"
    } else null
    val minStockValidationError = if (itemType != ItemType.SERVICE.name && minStock.isNotBlank() && parsedMinStock == null) {
        if (allowDecimalQty) "صيغة حد التنبيه غير صالحة" else "حد التنبيه يجب أن يكون رقماً صحيحاً ما لم تُفعّل الكسور"
    } else null

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.92f)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                // Header
                Text(
                    text = if (isNew) "إضافة صنف جديد" else "تعديل صنف: ${product.name}",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Item Type Selector (Only selectable when adding new, or visible as current)
                if (isNew) {
                    Text("نوع الصنف:", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold))
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = itemType == ItemType.PRODUCT.name,
                            onClick = {
                                itemType = ItemType.PRODUCT.name
                                if (unit == "ورقة") {
                                    unit = "قطعة"
                                    isCustomUnit = false
                                }
                                if (!allowDecimalManuallyToggled) {
                                    allowDecimalQty = com.example.util.UnitPolicy.allowsDecimal(unit)
                                }
                            },
                            label = { Text("📦 منتج", fontWeight = FontWeight.Bold) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = itemType == ItemType.SERVICE.name,
                            onClick = {
                                itemType = ItemType.SERVICE.name
                                currentStock = "0"
                                allowDecimalQty = false
                            },
                            label = { Text("🛠️ خدمة", fontWeight = FontWeight.Bold) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = itemType == ItemType.MATERIAL.name,
                            onClick = {
                                itemType = ItemType.MATERIAL.name
                                if (unit == "قطعة") {
                                    unit = "ورقة"
                                    isCustomUnit = false
                                }
                                if (!allowDecimalManuallyToggled) {
                                    allowDecimalQty = com.example.util.UnitPolicy.allowsDecimal(unit)
                                }
                            },
                            label = { Text("🧱 خامة", fontWeight = FontWeight.Bold) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "نوع الصنف: ${ItemType.fromString(itemType).getArabicName()}",
                            modifier = Modifier.padding(8.dp),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Common 1: Name
                    item {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            label = {
                                Text(
                                    when (itemType) {
                                        ItemType.SERVICE.name -> "اسم الخدمة (مثل: طباعة A4، تصميم، تغليف) *"
                                        ItemType.MATERIAL.name -> "اسم الخامة (مثل: ورق A4، حبر، استيكر، كرتون) *"
                                        else -> "اسم المنتج (مثل: مج، تيشيرت، إطار) *"
                                    }
                                )
                            },
                            modifier = Modifier.fillMaxWidth().testTag("product_name_input"),
                            singleLine = true
                        )
                    }

                    // Phase A: Product images editor (hidden when mediaEnabled == false)
                    item {
                        val formSettings by viewModel.storeSettings.collectAsStateWithLifecycle()
                        val formUser by viewModel.currentUser.collectAsStateWithLifecycle()
                        val canEditImages = formUser == null || formUser?.hasPermission(com.example.data.model.Permissions.PRODUCTS_EDIT) == true
                        if (formSettings?.mediaEnabled == true) {
                            com.example.ui.components.ProductImagesEditorSection(
                                productId = product.id,
                                mediaRepository = viewModel.mediaRepository,
                                currentUser = formUser,
                                canEditProducts = canEditImages
                            )
                        }
                    }

                    // ------------------ SERVICE SPECIFIC FIELDS ------------------
                    if (itemType == ItemType.SERVICE.name) {
                        item {
                            OutlinedTextField(
                                value = sellPrice,
                                onValueChange = { sellPrice = com.example.util.UnitPolicy.normalizeDecimalInput(it) },
                                label = { Text("سعر البيع الافتراضي للخدمة ($currency) *") },
                                isError = sellPriceError != null,
                                supportingText = sellPriceError?.let { err -> { Text(err) } },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.fillMaxWidth().testTag("product_sell_price_input"),
                                singleLine = true
                            )
                        }

                        // Recipe Materials Section (مواد التنفيذ)
                        item {
                            Card(
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text("مواد التنفيذ (Recipe)", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                                            Text("الخامات المستهلكة لكل وحدة خدمة (اختياري)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Button(
                                            onClick = { showAddRecipeMaterialDialog = true },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("إضافة خامة", fontSize = 11.sp)
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))

                                    if (recipeList.isEmpty()) {
                                        Text(
                                            text = "ℹ️ لا توجد مواد تنفيذ مضافة. يمكنك تركها فارغة إذا كانت الخدمة لا تستهلك خامات (مثل استشارة أو تصميم لوجو).",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    } else {
                                        recipeList.forEachIndexed { index, recipeItem ->
                                            val allowDecimals = allProducts.find { it.id == recipeItem.materialId }?.allowDecimalQty
                                                ?: com.example.util.UnitPolicy.allowsDecimal(recipeItem.unit)
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = MaterialTheme.colorScheme.surface,
                                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp).fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text("🧱 ${recipeItem.materialName}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                                        Text("الوحدة: ${recipeItem.unit}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                    }
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        UnifiedQuantityStepper(
                                                            quantity = recipeItem.quantityPerUnit,
                                                            onQuantityChange = { newQ ->
                                                                recipeList = recipeList.mapIndexed { i, item ->
                                                                    if (i == index) item.copy(quantityPerUnit = newQ) else item
                                                                }
                                                            },
                                                            unit = recipeItem.unit,
                                                            title = "كمية خامة: ${recipeItem.materialName}",
                                                            allowDecimals = allowDecimals,
                                                            minQuantity = if (allowDecimals) 0.001 else 1.0,
                                                            canDeleteWhenMin = true,
                                                            onDelete = {
                                                                recipeList = recipeList.filterIndexed { i, _ -> i != index }
                                                            }
                                                        )
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        IconButton(
                                                            onClick = {
                                                                recipeList = recipeList.filterIndexed { i, _ -> i != index }
                                                            },
                                                            modifier = Modifier.size(28.dp)
                                                        ) {
                                                            Icon(Icons.Default.Delete, contentDescription = "حذف", tint = Color.Red, modifier = Modifier.size(18.dp))
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(6.dp))
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("إجمالي تكلفة الخامات للوحدة:", style = MaterialTheme.typography.labelMedium)
                                            Text(String.format(Locale.US, "%.2f %s", calculatedRecipeCost, currency), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                        }
                                        val sPrice = parsedSellPrice ?: 0.0
                                        if (sPrice > 0) {
                                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text("الربح المقدر للوحدة:", style = MaterialTheme.typography.labelMedium)
                                                Text(String.format(Locale.US, "%.2f %s", sPrice - calculatedRecipeCost, currency), fontWeight = FontWeight.Bold, color = Color(0xFF2E7D32))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // ------------------ MATERIAL SPECIFIC FIELDS ------------------
                    if (itemType == ItemType.MATERIAL.name) {
                        item {
                            // Unit of measurement
                            Text("وحدة القياس للخامة:", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(suggestedUnits, key = { it }, contentType = { "unit" }) { u ->
                                    val selected = if (u == "أخرى") isCustomUnit else (!isCustomUnit && unit == u)
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            if (u == "أخرى") {
                                                isCustomUnit = true
                                                unit = customUnitText
                                                if (!allowDecimalManuallyToggled) {
                                                    allowDecimalQty = com.example.util.UnitPolicy.allowsDecimal(customUnitText)
                                                }
                                            } else {
                                                isCustomUnit = false
                                                unit = u
                                                if (!allowDecimalManuallyToggled) {
                                                    allowDecimalQty = com.example.util.UnitPolicy.allowsDecimal(u)
                                                }
                                            }
                                        },
                                        label = { Text(u) }
                                    )
                                }
                            }
                            if (isCustomUnit) {
                                OutlinedTextField(
                                    value = customUnitText,
                                    onValueChange = {
                                        customUnitText = it
                                        unit = it
                                        if (!allowDecimalManuallyToggled) {
                                            allowDecimalQty = com.example.util.UnitPolicy.allowsDecimal(it)
                                        }
                                    },
                                    label = { Text("اكتب وحدة القياس المخصصة") },
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                    singleLine = true
                                )
                            }
                        }

                        item {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = buyPrice,
                                    onValueChange = { buyPrice = com.example.util.UnitPolicy.normalizeDecimalInput(it) },
                                    label = { Text("تكلفة الوحدة ($currency) *") },
                                    isError = buyPriceError != null,
                                    supportingText = buyPriceError?.let { err -> { Text(err) } },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    modifier = Modifier.weight(1f).testTag("product_buy_price_input"),
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = currentStock,
                                    onValueChange = {
                                        if (stockFieldEnabled) {
                                            stockTouched = true
                                            currentStock = com.example.util.UnitPolicy.normalizeDecimalInput(it)
                                        }
                                    },
                                    enabled = stockFieldEnabled,
                                    label = { Text("الكمية المتوفرة بالمخزن *") },
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = if (allowDecimalQty) KeyboardType.Decimal else KeyboardType.Number
                                    ),
                                    isError = stockValidationError != null,
                                    supportingText = stockValidationError?.let { err -> { Text(err) } }
                                        ?: if (!stockFieldEnabled) ({ Text("يتطلب صلاحية تعديل المخزون") }) else null,
                                    modifier = Modifier.weight(1f).testTag("product_current_stock_input"),
                                    singleLine = true
                                )
                            }
                        }

                        item {
                            OutlinedTextField(
                                value = minStock,
                                onValueChange = { minStock = com.example.util.UnitPolicy.normalizeDecimalInput(it) },
                                label = { Text("حد التنبيه عند نقص المخزون ($unit)") },
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = if (allowDecimalQty) KeyboardType.Decimal else KeyboardType.Number
                                ),
                                isError = minStockValidationError != null,
                                supportingText = minStockValidationError?.let { err -> { Text(err) } },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                        }

                        item {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("السماح بالكميات العشرية (كسور)", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                                        Text("يُفعّل تلقائياً لوحدات الوزن والطول والحجم (مثل كجم، جم، لتر، متر)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Switch(
                                        checked = allowDecimalQty,
                                        onCheckedChange = {
                                            allowDecimalManuallyToggled = true
                                            allowDecimalQty = it
                                        },
                                        modifier = Modifier.testTag("product_allow_decimal_switch")
                                    )
                                }
                            }
                        }
                    }

                    // ------------------ PRODUCT SPECIFIC FIELDS ------------------
                    if (itemType == ItemType.PRODUCT.name) {
                        item {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = sellPrice,
                                    onValueChange = { sellPrice = com.example.util.UnitPolicy.normalizeDecimalInput(it) },
                                    label = { Text("سعر البيع ($currency) *") },
                                    isError = sellPriceError != null,
                                    supportingText = sellPriceError?.let { err -> { Text(err) } },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    modifier = Modifier.weight(1f).testTag("product_sell_price_input"),
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = buyPrice,
                                    onValueChange = { buyPrice = com.example.util.UnitPolicy.normalizeDecimalInput(it) },
                                    label = { Text("سعر الشراء / التكلفة") },
                                    isError = buyPriceError != null,
                                    supportingText = buyPriceError?.let { err -> { Text(err) } },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    modifier = Modifier.weight(1f).testTag("product_buy_price_input"),
                                    singleLine = true
                                )
                            }
                        }

                        item {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = currentStock,
                                    onValueChange = {
                                        if (stockFieldEnabled) {
                                            stockTouched = true
                                            currentStock = com.example.util.UnitPolicy.normalizeDecimalInput(it)
                                        }
                                    },
                                    enabled = stockFieldEnabled,
                                    label = { Text("الكمية بالمخزن *") },
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = if (allowDecimalQty) KeyboardType.Decimal else KeyboardType.Number
                                    ),
                                    isError = stockValidationError != null,
                                    supportingText = stockValidationError?.let { err -> { Text(err) } }
                                        ?: if (!stockFieldEnabled) ({ Text("يتطلب صلاحية تعديل المخزون") }) else null,
                                    modifier = Modifier.weight(1f).testTag("product_current_stock_input"),
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = barcode,
                                    onValueChange = { barcode = it },
                                    label = { Text("الباركود (اختياري)") },
                                    modifier = Modifier.weight(1.2f),
                                    trailingIcon = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(onClick = { showBarcodeScannerInForm = true }) {
                                                Icon(Icons.Default.QrCodeScanner, contentDescription = "مسح بالباركود", tint = MaterialTheme.colorScheme.primary)
                                            }
                                            IconButton(onClick = { barcode = System.currentTimeMillis().toString().takeLast(10) }) {
                                                Icon(Icons.Default.Autorenew, contentDescription = "توليد")
                                            }
                                        }
                                    },
                                    singleLine = true
                                )
                            }
                        }

                        item {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("السماح بالكميات العشرية (كسور)", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                                        Text("مثال: بيع بالوزن أو المتر أو الكسر العشري", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Switch(
                                        checked = allowDecimalQty,
                                        onCheckedChange = {
                                            allowDecimalManuallyToggled = true
                                            allowDecimalQty = it
                                        },
                                        modifier = Modifier.testTag("product_allow_decimal_switch")
                                    )
                                }
                            }
                        }
                    }

                    // Common 2: Category Chips
                    item {
                        Text("التصنيف (اختياري):", style = MaterialTheme.typography.labelMedium)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                            items(categories, key = { it.id }, contentType = { "category" }) { cat ->
                                FilterChip(
                                    selected = selectedCategoryId == cat.id,
                                    onClick = {
                                        selectedCategoryId = if (selectedCategoryId == cat.id) null else cat.id
                                    },
                                    label = { Text(cat.name) }
                                )
                            }
                        }
                    }

                    // Description and Notes
                    item {
                        OutlinedTextField(
                            value = description,
                            onValueChange = { description = it },
                            label = { Text("الوصف والملاحظات (اختياري)") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // Collapsible Advanced Options for Products
                    if (itemType == ItemType.PRODUCT.name) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.fillMaxWidth().clickable { showAdvancedOptions = !showAdvancedOptions }
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (showAdvancedOptions) "إخفاء الخيارات الإضافية ▲" else "خيارات إضافية (وحدة القياس، كود SKU، حد الطلب) ▼",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }

                        if (showAdvancedOptions) {
                            item {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = unit,
                                        onValueChange = {
                                            unit = it
                                            isCustomUnit = it.isNotBlank() && it !in com.example.util.UnitPolicy.SUGGESTED_UNITS
                                            if (isCustomUnit) customUnitText = it
                                            if (!allowDecimalManuallyToggled) {
                                                allowDecimalQty = com.example.util.UnitPolicy.allowsDecimal(it)
                                            }
                                        },
                                        label = { Text("الوحدة (قطعة، علبة، كجم...)") },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                    OutlinedTextField(
                                        value = wholesalePrice,
                                        onValueChange = { wholesalePrice = com.example.util.UnitPolicy.normalizeDecimalInput(it) },
                                        label = { Text("سعر الجملة") },
                                        isError = wholesalePriceError != null,
                                        supportingText = wholesalePriceError?.let { err -> { Text(err) } },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                }
                            }

                            item {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = sku,
                                        onValueChange = { sku = it },
                                        label = { Text("كود SKU") },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                    OutlinedTextField(
                                        value = minStock,
                                        onValueChange = { minStock = com.example.util.UnitPolicy.normalizeDecimalInput(it) },
                                        label = { Text("حد التنبيه عند النفاد") },
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = if (allowDecimalQty) KeyboardType.Decimal else KeyboardType.Number
                                        ),
                                        isError = minStockValidationError != null,
                                        supportingText = minStockValidationError?.let { err -> { Text(err) } },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("إلغاء")
                    }
                    Button(
                        onClick = {
                            if (isSaving || name.isBlank()) return@Button
                            if (stockValidationError != null || minStockValidationError != null || buyPriceError != null || sellPriceError != null || wholesalePriceError != null) return@Button
                            val costPrice = if (itemType == ItemType.SERVICE.name) calculatedRecipeCost else (parsedBuyPrice ?: 0.0)
                            val finalUnit = unit.trim().ifBlank { if (itemType == ItemType.MATERIAL.name) "ورقة" else "قطعة" }
                            val finalAllowDecimal = if (itemType == ItemType.SERVICE.name) false else allowDecimalQty
                            val updated = product.copy(
                                name = name.trim(),
                                sku = sku.trim().ifBlank { if (!isNew) product.sku else "" },
                                barcode = barcode.trim(),
                                categoryId = selectedCategoryId,
                                buyPrice = costPrice,
                                sellPrice = if (itemType == ItemType.MATERIAL.name) 0.0 else (parsedSellPrice ?: 0.0),
                                wholesalePrice = if (itemType == ItemType.PRODUCT.name) (parsedWholesalePrice ?: 0.0) else 0.0,
                                currentStock = if (itemType == ItemType.SERVICE.name) 0.0 else (parsedCurrentStock ?: initialStockSnapshot),
                                minStock = if (itemType == ItemType.SERVICE.name) 0.0 else (parsedMinStock ?: 5.0),
                                unit = finalUnit,
                                allowDecimalQty = finalAllowDecimal,
                                itemType = itemType,
                                description = description.trim(),
                                recipeNotes = if (itemType == ItemType.SERVICE.name && recipeList.isNotEmpty()) "${recipeList.size} خامات مستخدمة" else ""
                            )
                            val metaCallback = onSaveWithStockMeta
                            if (metaCallback != null) {
                                metaCallback(
                                    updated,
                                    recipeList,
                                    if (isNew) null else initialStockSnapshot,
                                    !isNew && stockTouched && itemType != ItemType.SERVICE.name
                                )
                            } else {
                                onSaveWithRecipe(updated, recipeList)
                            }
                        },
                        enabled = !isSaving && name.isNotBlank() && stockValidationError == null && minStockValidationError == null && buyPriceError == null && sellPriceError == null && wholesalePriceError == null,
                        modifier = Modifier.weight(2f).testTag("save_product_button")
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("جاري الحفظ...")
                        } else {
                            Text(if (isNew) "حفظ الصنف" else "تحديث الصنف")
                        }
                    }
                }
            }
        }
    }

    // Dialog to add a raw material to the Service Recipe
    if (showAddRecipeMaterialDialog) {
        AddRecipeMaterialDialog(
            materials = availableMaterials,
            onDismiss = { showAddRecipeMaterialDialog = false },
            onAdd = { chosenMaterial, qty ->
                recipeList = recipeList + ServiceRecipeItemEntity(
                    serviceId = product.id,
                    materialId = chosenMaterial.id,
                    materialName = chosenMaterial.name,
                    quantityPerUnit = qty,
                    unit = chosenMaterial.unit
                )
                showAddRecipeMaterialDialog = false
            }
        )
    }

    if (showBarcodeScannerInForm) {
        BarcodeScannerDialog(
            products = allProducts,
            onProductFound = { found ->
                barcode = found.barcode
                showBarcodeScannerInForm = false
            },
            onBarcodeScanned = { scanned ->
                barcode = scanned
                showBarcodeScannerInForm = false
            },
            onDismiss = { showBarcodeScannerInForm = false }
        )
    }
}

@Composable
fun AddRecipeMaterialDialog(
    materials: List<ProductEntity>,
    onDismiss: () -> Unit,
    onAdd: (ProductEntity, Double) -> Unit
) {
    var selectedMat by remember { mutableStateOf<ProductEntity?>(materials.firstOrNull()) }
    var qty by remember { mutableDoubleStateOf(1.0) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("إضافة خامة لمواد التنفيذ", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Spacer(modifier = Modifier.height(10.dp))

                if (materials.isEmpty()) {
                    Text("⚠️ لا توجد خامات مسجلة في المتجر حتى الآن. يمكنك إضافة خامات أولاً من تبويب \"خامات\".", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("إغلاق") }
                } else {
                    Text("اختر الخامة المستهلكة:", style = MaterialTheme.typography.labelMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    LazyColumn(modifier = Modifier.heightIn(max = 160.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(materials, key = { it.id }, contentType = { "material" }) { mat ->
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable { selectedMat = mat },
                                colors = CardDefaults.cardColors(
                                    containerColor = if (selectedMat?.id == mat.id) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(mat.name, fontWeight = FontWeight.Bold)
                                        Text("التكلفة: ${mat.buyPrice} / ${mat.unit}", fontSize = 11.sp)
                                    }
                                    Text("الرصيد: ${mat.currentStock} ${mat.unit}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    selectedMat?.let { mat ->
                        val allowDec = mat.allowDecimalQty
                        Text("الكمية المستهلكة لكل وحدة (${mat.unit}):", style = MaterialTheme.typography.labelMedium)
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            UnifiedQuantityStepper(
                                quantity = qty,
                                onQuantityChange = { qty = it },
                                unit = mat.unit,
                                title = "كمية خامة: ${mat.name}",
                                allowDecimals = allowDec,
                                minQuantity = if (allowDec) 0.001 else 1.0,
                                canDeleteWhenMin = false
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                        Button(
                            onClick = {
                                selectedMat?.let { onAdd(it, qty) }
                            },
                            enabled = selectedMat != null && qty > 0,
                            modifier = Modifier.weight(1.5f)
                        ) {
                            Text("إضافة للخطة")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CategoriesManagementDialog(
    categories: List<CategoryEntity>,
    onDismiss: () -> Unit,
    onSaveCategory: (CategoryEntity) -> Unit,
    onDeleteCategory: (CategoryEntity) -> Unit
) {
    var newCatName by remember { mutableStateOf("") }
    var newCatDesc by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.75f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("إدارة تصنيفات الأصناف", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = null) }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // New Category input
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newCatName,
                        onValueChange = { newCatName = it },
                        placeholder = { Text("اسم التصنيف الجديد...") },
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (newCatName.isNotBlank()) {
                                onSaveCategory(CategoryEntity(name = newCatName.trim(), description = newCatDesc.trim()))
                                newCatName = ""
                                newCatDesc = ""
                            }
                        },
                        enabled = newCatName.isNotBlank()
                    ) {
                        Text("إضافة")
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // List
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(categories, key = { it.id }, contentType = { "category" }) { cat ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(cat.name, fontWeight = FontWeight.SemiBold)
                                IconButton(onClick = { onDeleteCategory(cat) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "حذف", tint = Color.Red, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun StockAdjustmentDialog(
    product: ProductEntity,
    onDismiss: () -> Unit,
    onConfirm: (newStock: Double, reason: String) -> Unit
) {
    val allowDecimals = product.allowDecimalQty
    var currentAdjustedStock by remember { mutableDoubleStateOf(product.currentStock) }
    var reason by remember { mutableStateOf("جرد فعلي للمخزن") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("تسوية وتعديل مخزون: ${product.name}", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Spacer(modifier = Modifier.height(4.dp))
                Text("الكمية الحالية المسجلة بالنظام: ${com.example.util.UnitPolicy.formatQty(product.currentStock)} ${product.unit}", color = MaterialTheme.colorScheme.onSurfaceVariant)

                Spacer(modifier = Modifier.height(14.dp))
                Text("الكمية الفعلية الجديدة (${product.unit}):", style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    UnifiedQuantityStepper(
                        quantity = currentAdjustedStock,
                        onQuantityChange = { currentAdjustedStock = it },
                        unit = product.unit,
                        title = "الكمية الفعلية: ${product.name}",
                        allowDecimals = allowDecimals,
                        minQuantity = 0.0,
                        canDeleteWhenMin = false
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text("سبب التسوية (تالف، فائض، استهلاك، جرد...)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(16.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = {
                            onConfirm(currentAdjustedStock, reason)
                        },
                        modifier = Modifier.weight(1.5f).testTag("confirm_stock_adjustment")
                    ) {
                        Text("اعتماد التعديل")
                    }
                }
            }
        }
    }
}

fun filterCatalogProducts(
    products: List<ProductEntity>,
    searchQuery: String,
    selectedCategoryId: String?,
    selectedStockStatus: String,
    selectedActiveFilter: String,
    selectedItemTypeTab: String,
    damagedProductIds: Set<String> = emptySet()
): List<ProductEntity> {
    val hasQuery = searchQuery.isNotBlank()
    return products.filter { p ->
        val matchType = when (selectedItemTypeTab) {
            "PRODUCT" -> p.itemType == ItemType.PRODUCT.name
            "SERVICE" -> p.itemType == ItemType.SERVICE.name
            "MATERIAL" -> p.itemType == ItemType.MATERIAL.name
            else -> true
        }
        val matchCat = selectedCategoryId == null || p.categoryId == selectedCategoryId
        val matchStock = when (selectedStockStatus) {
            "LOW" -> p.itemType != ItemType.SERVICE.name && p.currentStock > 0 && p.currentStock <= p.minStock
            "OUT" -> p.itemType != ItemType.SERVICE.name && p.currentStock <= 0
            "DAMAGED" -> p.itemType != ItemType.SERVICE.name && p.id in damagedProductIds
            else -> true
        }
        val matchActive = when (selectedActiveFilter) {
            "ACTIVE" -> p.isActive
            "INACTIVE" -> !p.isActive
            else -> true
        }
        val matchQuery = !hasQuery ||
                p.name.contains(searchQuery, ignoreCase = true) ||
                p.sku.contains(searchQuery, ignoreCase = true) ||
                p.barcode.contains(searchQuery, ignoreCase = true)
        matchType && matchCat && matchStock && matchActive && matchQuery
    }
}


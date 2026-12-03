package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.foundation.focusable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.model.*
import com.example.ui.CartItem
import com.example.ui.HeldPriceChange
import com.example.ui.MainViewModel
import com.example.ui.ResumeMode
import com.example.ui.ResumeResult
import com.example.ui.components.BarcodeScannerDialog
import com.example.ui.components.EmptyState
import com.example.ui.components.QuantityInputDialog
import com.example.ui.components.StatusBadge
import com.example.ui.components.UnifiedQuantityStepper
import com.example.ui.components.WidthClass
import com.example.ui.components.dialogMaxWidth
import com.example.ui.components.rememberWidthClass
import com.example.util.DuplicateGuard
import com.example.util.PdfInvoiceGenerator
import com.example.util.ShareHelper
import com.example.util.invoice.InvoiceDocument
import com.example.util.invoice.PrintCoordinator
import com.example.util.pos.HeldSaleSummary
import com.example.util.scan.PosPrefs
import com.example.util.scan.ProductScanLookupResult
import com.example.util.scan.ScanBurstDetector
import com.example.util.scan.calculateChangeDue
import com.example.util.scan.cleanScannedCode
import com.example.util.scan.findProductByCode
import com.example.util.scan.rememberScanFeedback
import com.example.util.scan.resolveProductByCode
import com.example.util.scan.suggestCashAmounts
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PosScreen(
    viewModel: MainViewModel,
    initialSelectedSale: SaleEntity? = null,
    onClearSelectedSale: () -> Unit = {}
) {
    var selectedTab by remember { mutableIntStateOf(0) } // 0: POS, 1: History
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategoryId by remember { mutableStateOf<String?>(null) }
    var selectedTypeFilter by remember { mutableStateOf("ALL") } // ALL, PRODUCT, SERVICE
    var showCartDialog by remember { mutableStateOf(false) }
    var showCustomJobDialog by remember { mutableStateOf(false) }
    var viewingSale by remember { mutableStateOf<SaleEntity?>(initialSelectedSale) }
    var viewingSaleIsReprint by remember { mutableStateOf(true) }
    var lastCheckoutTenderedAmount by remember { mutableStateOf<Double?>(null) }
    var showBarcodeScanner by remember { mutableStateOf(false) }
    var productForDirectQty by remember { mutableStateOf<ProductEntity?>(null) }
    var showHeldSalesDialog by remember { mutableStateOf(false) }
    var pendingResumeHeldSaleId by remember { mutableStateOf<String?>(null) }
    var lastResumeSummary by remember { mutableStateOf<ResumeResult?>(null) }

    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scanFeedback = rememberScanFeedback()
    val scanBurstDetector = remember { ScanBurstDetector() }
    val rootFocusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    val posPrefs by PosPrefs.state.collectAsStateWithLifecycle()
    val cashierMode = posPrefs.cashierModeEnabled
    val dimens = PosDimens.forMode(cashierMode)

    LaunchedEffect(context) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            PosPrefs.load(context)
        }
        viewModel.refreshHeldSales()
    }

    LaunchedEffect(initialSelectedSale) {
        if (initialSelectedSale != null) {
            lastCheckoutTenderedAmount = null
            viewingSale = initialSelectedSale
            viewingSaleIsReprint = true
        }
    }

    val products by viewModel.products.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val cart by viewModel.cart.collectAsStateWithLifecycle()
    val totalSalesCount by viewModel.totalSalesCount.collectAsStateWithLifecycle()
    val customers by viewModel.customers.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val heldSales by viewModel.heldSales.collectAsStateWithLifecycle()
    val currency = settings?.currencySymbol ?: "ج.م"

    LaunchedEffect(customers) {
        viewModel.refreshHeldSales()
    }

    val isAnyDialogOpen = showCartDialog ||
        showCustomJobDialog ||
        viewingSale != null ||
        showBarcodeScanner ||
        productForDirectQty != null ||
        showHeldSalesDialog ||
        pendingResumeHeldSaleId != null ||
        lastResumeSummary != null

    LaunchedEffect(selectedTab, isAnyDialogOpen) {
        if (selectedTab == 0 && !isAnyDialogOpen) {
            try {
                rootFocusRequester.requestFocus()
            } catch (_: Throwable) {
            }
        }
    }

    fun handleResumeResult(res: ResumeResult) {
        showHeldSalesDialog = false
        pendingResumeHeldSaleId = null
        val hasWarnings = res.droppedItemNames.isNotEmpty() || res.priceChanges.isNotEmpty() || res.customerMissing
        if (hasWarnings) {
            lastResumeSummary = res
            val parts = mutableListOf<String>()
            if (res.droppedItemNames.isNotEmpty()) {
                parts.add("حُذفت أصناف غير متاحة: ${res.droppedItemNames.joinToString("، ")}")
            }
            if (res.priceChanges.isNotEmpty()) {
                parts.add("تغيرت أسعار ${res.priceChanges.size} أصناف (بقي السعر المعلّق)")
            }
            if (res.customerMissing) {
                parts.add("العميل لم يعد متاحاً")
            }
            viewModel.showMessage("تم الاسترجاع (${parts.joinToString(" • ")})")
        } else {
            viewModel.showMessage("تم استرجاع الفاتورة المعلّقة")
        }
    }

    fun handleScannedCode(rawCode: String) {
        if (isAnyDialogOpen || selectedTab != 0) return
        val cleanCode = cleanScannedCode(rawCode)
        if (cleanCode.isEmpty()) return

        when (val lookup = resolveProductByCode(products, cleanCode)) {
            is ProductScanLookupResult.Found -> {
                viewModel.addToCart(lookup.product)
                scanFeedback.onScanSuccess(haptic)
                viewModel.showMessage("تمت إضافة ${lookup.product.name}")
            }
            is ProductScanLookupResult.NotSellable -> {
                scanFeedback.onScanError(haptic)
                viewModel.showMessage("هذا الصنف خامة وغير قابل للبيع")
            }
            ProductScanLookupResult.NotFound -> {
                scanFeedback.onScanError(haptic)
                viewModel.showMessage("الباركود $cleanCode غير مسجل")
            }
        }
    }

    val rawMaterials = remember(products) {
        products.filter { it.itemType == ItemType.MATERIAL.name && it.isActive }
    }

    val cachedFilteredProducts = remember {
        mutableStateOf(
            filterPosProducts(
                products = products,
                searchQuery = searchQuery,
                selectedCategoryId = selectedCategoryId,
                selectedTypeFilter = selectedTypeFilter
            )
        )
    }
    var hasLoadedInitialPosProducts by remember { mutableStateOf(products.isNotEmpty()) }
    val filteredProducts by produceState(
        initialValue = cachedFilteredProducts.value,
        products, searchQuery, selectedCategoryId, selectedTypeFilter
    ) {
        if (hasLoadedInitialPosProducts) {
            kotlinx.coroutines.delay(150)
        }
        val computed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            filterPosProducts(
                products = products,
                searchQuery = searchQuery,
                selectedCategoryId = selectedCategoryId,
                selectedTypeFilter = selectedTypeFilter
            )
        }
        if (products.isNotEmpty()) {
            hasLoadedInitialPosProducts = true
        }
        cachedFilteredProducts.value = computed
        value = computed
    }

    val cartQtyByProductId = remember(cart) {
        cart.asSequence()
            .filter { it.itemType != "CUSTOM_JOB" }
            .associate { it.product.id to it.quantity }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .focusRequester(rootFocusRequester)
            .focusable()
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.type == KeyEventType.KeyDown &&
                    selectedTab == 0 &&
                    !isAnyDialogOpen &&
                    posPrefs.externalScannerEnabled
                ) {
                    val nowMs = System.currentTimeMillis()
                    if (keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter || keyEvent.key == Key.Tab) {
                        val detectedCode = scanBurstDetector.onTerminator(nowMs)
                        if (detectedCode != null) {
                            val cleanCode = cleanScannedCode(detectedCode)
                            if (searchQuery.isNotEmpty() &&
                                (searchQuery.trim().equals(cleanCode, ignoreCase = true) ||
                                    searchQuery.endsWith(cleanCode, ignoreCase = true))
                            ) {
                                searchQuery = searchQuery.dropLast(cleanCode.length).trim()
                            }
                            handleScannedCode(cleanCode)
                            return@onPreviewKeyEvent true
                        }
                    } else {
                        val codePoint = keyEvent.utf16CodePoint
                        if (codePoint >= 32) {
                            val ch = codePoint.toChar()
                            if (!ch.isISOControl()) {
                                scanBurstDetector.onChar(ch, nowMs)
                            }
                        }
                    }
                }
                false
            }
            .testTag("pos_screen")
    ) {
        // Tab Navigation
        TabRow(selectedTabIndex = selectedTab) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text("نقطة البيع (POS)") },
                icon = { Icon(Icons.Default.PointOfSale, contentDescription = null) }
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text("سجل الفواتير ($totalSalesCount)") },
                icon = { Icon(Icons.Default.Receipt, contentDescription = null) }
            )
        }

        val widthClass = rememberWidthClass()
        val isExpanded = widthClass == WidthClass.EXPANDED

        if (selectedTab == 0) {
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                // POS Grid View
                Column(
                    modifier = Modifier
                        .weight(if (isExpanded) 0.6f else 1f)
                        .fillMaxHeight()
                        .padding(12.dp)
                ) {
                    // Search, Barcode Scanner, and Held Sales Bar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier.weight(1f).testTag("pos_search_input"),
                            placeholder = { Text("ابحث بالاسم، الكود، الباركود...") },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(Icons.Default.Close, contentDescription = "مسح")
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        IconButton(
                            onClick = { showBarcodeScanner = true },
                            modifier = Modifier
                                .size(50.dp)
                                .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp))
                                .testTag("pos_barcode_scanner_button")
                        ) {
                            Icon(Icons.Default.QrCodeScanner, contentDescription = "مسح باركود", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = {
                                viewModel.refreshHeldSales()
                                showHeldSalesDialog = true
                            },
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            modifier = Modifier
                                .heightIn(min = 50.dp)
                                .testTag("held_sales_button")
                        ) {
                            Icon(Icons.Default.PauseCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "المعلّقة (${heldSales.size})",
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Item Type Filter and Custom Job Action Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = selectedTypeFilter == "ALL",
                                onClick = { selectedTypeFilter = "ALL" },
                                label = { Text("الكل") },
                                modifier = Modifier.heightIn(min = dimens.chipHeight)
                            )
                            FilterChip(
                                selected = selectedTypeFilter == "PRODUCT",
                                onClick = { selectedTypeFilter = "PRODUCT" },
                                label = { Text("📦 منتجات") },
                                modifier = Modifier.heightIn(min = dimens.chipHeight)
                            )
                            FilterChip(
                                selected = selectedTypeFilter == "SERVICE",
                                onClick = { selectedTypeFilter = "SERVICE" },
                                label = { Text("🛠️ خدمات") },
                                modifier = Modifier.heightIn(min = dimens.chipHeight)
                            )
                        }

                        // Prominent Button: Add Custom Job (شغل مخصص)
                        Button(
                            onClick = { showCustomJobDialog = true },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .heightIn(min = dimens.chipHeight)
                                .testTag("add_custom_job_button")
                        ) {
                            Icon(Icons.Default.PostAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("📝 شغل مخصص", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    // Categories Row
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(vertical = 2.dp)
                    ) {
                        item {
                            FilterChip(
                                selected = selectedCategoryId == null,
                                onClick = { selectedCategoryId = null },
                                label = { Text("كافة التصنيفات") },
                                modifier = Modifier.heightIn(min = dimens.chipHeight)
                            )
                        }
                        items(categories, key = { it.id }, contentType = { "category" }) { cat ->
                            FilterChip(
                                selected = selectedCategoryId == cat.id,
                                onClick = { selectedCategoryId = if (selectedCategoryId == cat.id) null else cat.id },
                                label = { Text(cat.name) },
                                modifier = Modifier.heightIn(min = dimens.chipHeight)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Products & Services Grid
                    if (filteredProducts.isEmpty()) {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            EmptyState(
                                icon = Icons.Default.Inventory2,
                                title = "لا توجد أصناف مطابقة",
                                message = "تأكد من كتابة الاسم بشكل صحيح أو أضف أصناف جديدة أو أضف شغلاً مخصصاً للعملية"
                            )
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = dimens.gridMinCellSize),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            items(filteredProducts, key = { it.id }, contentType = { "product" }) { product ->
                                val inCart = cartQtyByProductId[product.id] ?: 0.0
                                PosProductCard(
                                    product = product,
                                    currency = currency,
                                    inCartQuantity = inCart,
                                    dimens = dimens,
                                    cashierMode = cashierMode,
                                    onAddToCart = { viewModel.addToCart(product) },
                                    onEditQuantity = { productForDirectQty = product }
                                )
                            }
                        }
                    }

                    // Bottom Cart Summary Bar (Hidden in EXPANDED since PosCartPanel is permanently visible alongside)
                    if (!isExpanded) {
                        val cartTotal = remember(cart) { cart.sumOf { it.subtotal } }
                        val cartCount = remember(cart) { cart.sumOf { it.quantity } }
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.primary,
                            tonalElevation = 4.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .clickable { showCartDialog = true }
                                .testTag("open_cart_bar")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Badge(
                                        containerColor = MaterialTheme.colorScheme.onPrimary,
                                        contentColor = MaterialTheme.colorScheme.primary
                                    ) {
                                        Text(
                                            text = String.format(Locale.US, "%.0f", cartCount),
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 4.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(
                                        text = "سلة البيع (${cart.size} أصناف) — إتمام الفاتورة",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = String.format(Locale.US, "%.2f %s", cartTotal, currency),
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Icon(Icons.Default.ArrowBack, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary)
                                }
                            }
                        }
                    }
                }

                if (isExpanded) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 2.dp,
                        shadowElevation = 2.dp,
                        modifier = Modifier
                            .weight(0.4f)
                            .fillMaxHeight()
                            .padding(top = 12.dp, bottom = 12.dp, end = 12.dp)
                            .testTag("pos_cart_panel")
                    ) {
                        PosCartPanel(
                            viewModel = viewModel,
                            accounts = accounts,
                            customers = customers,
                            allMaterials = rawMaterials,
                            currency = currency,
                            showCloseButton = false,
                            onDismiss = {},
                            onTenderedRecorded = { tendered ->
                                if (viewingSale == null) {
                                    lastCheckoutTenderedAmount = tendered
                                }
                            },
                            onSuccess = { createdSale ->
                                viewingSaleIsReprint = false
                                viewingSale = createdSale
                            }
                        )
                    }
                }
            }
        } else {
            // Sales History View
            val effectiveSettings = settings ?: StoreSettingsEntity()
            val productsById = remember(products) { products.associateBy { it.id } }
            InvoicesHistoryView(
                viewModel = viewModel,
                currency = currency,
                onSelectSale = {
                    lastCheckoutTenderedAmount = null
                    viewingSaleIsReprint = true
                    viewingSale = it
                },
                onPrintSale = { saleToPrint ->
                    scope.launch {
                        val details = viewModel.getSaleDetails(saleToPrint.id)
                        val custPhone = customers.find { it.id == saleToPrint.customerId }?.phone.orEmpty()
                        val doc = InvoiceDocument.fromSale(
                            sale = saleToPrint,
                            items = details.second,
                            settings = effectiveSettings,
                            customerPhone = custPhone,
                            productsById = productsById,
                            isReprint = true
                        )
                        PrintCoordinator(context).print(doc, effectiveSettings) { msg ->
                            viewModel.showMessage(msg)
                        }
                    }
                }
            )
        }
    }

    // Held Sales Dialog (الفواتير المعلّقة)
    if (showHeldSalesDialog) {
        HeldSalesDialog(
            heldSales = heldSales,
            currency = currency,
            nowMs = viewModel.heldSalesClock(),
            onResume = { id ->
                if (cart.isNotEmpty()) {
                    pendingResumeHeldSaleId = id
                } else {
                    scope.launch {
                        val res = viewModel.resumeHeldSale(id, ResumeMode.REPLACE)
                        handleResumeResult(res)
                    }
                }
            },
            onDelete = { id ->
                viewModel.deleteHeldSale(id)
                viewModel.showMessage("تم حذف الفاتورة المعلّقة")
            },
            onDismiss = { showHeldSalesDialog = false }
        )
    }

    // 3-Option Confirmation Dialog when current cart is not empty during resume
    pendingResumeHeldSaleId?.let { targetId ->
        AlertDialog(
            onDismissRequest = { pendingResumeHeldSaleId = null },
            title = { Text("السلة الحالية غير فارغة", fontWeight = FontWeight.Bold) },
            text = {
                Text("يوجد أصناف حالياً في سلة البيع. كيف تريد استرجاع الفاتورة المعلّقة؟")
            },
            confirmButton = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = {
                            scope.launch {
                                val res = viewModel.resumeHeldSale(targetId, ResumeMode.HOLD_CURRENT_FIRST)
                                handleResumeResult(res)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("resume_hold_current_first_button")
                    ) {
                        Text("تعليق السلة الحالية أولاً")
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val res = viewModel.resumeHeldSale(targetId, ResumeMode.REPLACE)
                                handleResumeResult(res)
                            }
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("resume_replace_current_button")
                    ) {
                        Text("استبدالها")
                    }
                    TextButton(
                        onClick = { pendingResumeHeldSaleId = null },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("resume_cancel_button")
                    ) {
                        Text("إلغاء")
                    }
                }
            }
        )
    }

    // Resume Warnings Summary Dialog
    lastResumeSummary?.let { summary ->
        AlertDialog(
            onDismissRequest = { lastResumeSummary = null },
            title = { Text("ملخص استرجاع الفاتورة المعلّقة", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("تم استرجاع ${summary.restoredCount} أصناف إلى السلة.")
                    if (summary.droppedItemNames.isNotEmpty()) {
                        Text(
                            text = "أصناف تم استبعادها لأنها لم تعد متاحة للبيع:\n• ${summary.droppedItemNames.joinToString("\n• ")}",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (summary.priceChanges.isNotEmpty()) {
                        Text(
                            text = "تغييرات في الأسعار (تم الإبقاء على سعر وقت التعليق):\n" +
                                summary.priceChanges.joinToString("\n") { pc ->
                                    "• ${pc.productName}: السعر المعلّق ${String.format(Locale.US, "%.2f", pc.heldPrice)} ← السعر الحالي ${String.format(Locale.US, "%.2f", pc.currentPrice)} $currency"
                                },
                            color = Color(0xFFED6C02),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (summary.customerMissing) {
                        Text(
                            text = "⚠️ العميل المرتبط بالفاتورة لم يعد موجوداً أو غير نشط، تم تحويل الفاتورة لعميل نقدي.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { lastResumeSummary = null },
                    modifier = Modifier.testTag("dismiss_resume_summary_button")
                ) {
                    Text("حسناً")
                }
            }
        )
    }

    // Custom Job Dialog (شغل مخصص)
    if (showCustomJobDialog) {
        CustomJobDialog(
            materials = rawMaterials,
            currency = currency,
            onDismiss = { showCustomJobDialog = false },
            onAddJob = { title, desc, qty, unitPrice, mats, notes ->
                viewModel.addCustomJobToCart(title, desc, qty, unitPrice, mats, notes)
                showCustomJobDialog = false
                viewModel.showMessage("تمت إضافة الشغل المخصص: $title")
            }
        )
    }

    // Unified Quick Cart & Checkout Dialog
    if (showCartDialog) {
        QuickPosCheckoutDialog(
            viewModel = viewModel,
            accounts = accounts,
            customers = customers,
            allMaterials = rawMaterials,
            currency = currency,
            onDismiss = { showCartDialog = false },
            onTenderedRecorded = { tendered ->
                if (viewingSale == null) {
                    lastCheckoutTenderedAmount = tendered
                }
            },
            onSuccess = { createdSale ->
                showCartDialog = false
                viewingSaleIsReprint = false
                viewingSale = createdSale
            }
        )
    }

    // View Sale & PDF Dialog
    viewingSale?.let { sale ->
        InvoiceDetailsDialog(
            sale = sale,
            settings = settings ?: StoreSettingsEntity(),
            viewModel = viewModel,
            isReprint = viewingSaleIsReprint,
            tenderedAmount = if (!viewingSaleIsReprint) lastCheckoutTenderedAmount else null,
            onDismiss = {
                viewingSale = null
                viewingSaleIsReprint = true
                lastCheckoutTenderedAmount = null
                onClearSelectedSale()
            }
        )
    }

    // Real Camera Barcode Scanner
    if (showBarcodeScanner) {
        BarcodeScannerDialog(
            products = products,
            onProductFound = { foundProduct ->
                viewModel.addToCart(foundProduct)
                val currentCart = viewModel.cart.value
                val itemInCart = currentCart.find { it.product.id == foundProduct.id }
                val updatedQty = itemInCart?.quantity ?: 1.0
                viewModel.showMessage("✓ تمت إضافة: ${foundProduct.name} (الكمية: ${updatedQty.toInt()})")
            },
            onBarcodeScanned = { scannedCode ->
                val match = products.find { it.barcode.equals(scannedCode, ignoreCase = true) || it.sku.equals(scannedCode, ignoreCase = true) }
                if (match != null) {
                    viewModel.addToCart(match)
                    val currentCart = viewModel.cart.value
                    val itemInCart = currentCart.find { it.product.id == match.id }
                    val updatedQty = itemInCart?.quantity ?: 1.0
                    viewModel.showMessage("✓ تمت إضافة: ${match.name} (الكمية: ${updatedQty.toInt()})")
                } else {
                    viewModel.showMessage("لا يوجد منتج بهذا الباركود ($scannedCode)")
                }
            },
            onDismiss = { showBarcodeScanner = false }
        )
    }

    // Direct Quantity Input Dialog when tapping quantity badge or edit button
    productForDirectQty?.let { prod ->
        val existing = cart.find { it.product.id == prod.id && it.itemType != "CUSTOM_JOB" }
        val currentQty = existing?.quantity ?: 1.0
        val allowDec = prod.unit in listOf("متر", "سم", "كجم", "جرام", "لتر", "مل", "رول")
        val isService = prod.itemType == ItemType.SERVICE.name
        val maxStock = if (!isService) prod.currentStock else null

        QuantityInputDialog(
            currentQuantity = currentQty,
            title = "كمية: ${prod.name}",
            unit = prod.unit,
            allowDecimals = allowDec,
            minQuantity = 1.0,
            maxStock = maxStock,
            allowExceedStock = true,
            onDismiss = { productForDirectQty = null },
            onConfirm = { newQty ->
                if (existing != null) {
                    viewModel.updateCartItemQuantity(prod.id, newQty)
                } else {
                    viewModel.addToCart(prod, newQty)
                }
                productForDirectQty = null
            }
        )
    }
}

@Composable
fun PosProductCard(
    product: ProductEntity,
    currency: String,
    inCartQuantity: Double = 0.0,
    dimens: PosDimens = PosDimens.Normal,
    cashierMode: Boolean = false,
    onAddToCart: () -> Unit,
    onEditQuantity: () -> Unit
) {
    val isService = product.itemType == ItemType.SERVICE.name
    val isLow = !isService && product.currentStock <= product.minStock
    val isOut = !isService && product.currentStock <= 0
    val showStockPill = !cashierMode || (!isService && (isOut || isLow))

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onAddToCart() }
            .testTag("pos_product_card_${product.id}"),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Stock pill or service tag (in Cashier mode, only show when out or low stock)
                if (showStockPill) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = when {
                            isService -> Color(0xFF673AB7).copy(alpha = 0.15f)
                            isOut -> Color.Red.copy(alpha = 0.15f)
                            isLow -> Color(0xFFED6C02).copy(alpha = 0.15f)
                            else -> Color(0xFF2E7D32).copy(alpha = 0.15f)
                        },
                        modifier = Modifier.testTag("pos_product_stock_badge_${product.id}")
                    ) {
                        Text(
                            text = when {
                                isService -> "🛠️ خدمة"
                                isOut -> "نفد"
                                else -> "${product.currentStock.toInt()} ${product.unit}"
                            },
                            color = when {
                                isService -> Color(0xFF673AB7)
                                isOut -> Color.Red
                                isLow -> Color(0xFFED6C02)
                                else -> Color(0xFF2E7D32)
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(4.dp))
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (inCartQuantity > 0) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(end = 4.dp)
                                .clickable { onEditQuantity() }
                        ) {
                            Text(
                                text = String.format(Locale.US, "%.0f", inCartQuantity),
                                color = MaterialTheme.colorScheme.onPrimary,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    IconButton(
                        onClick = onEditQuantity,
                        modifier = Modifier.size(28.dp).padding(end = 2.dp)
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = "تحديد كمية", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
                    }
                    IconButton(
                        onClick = onAddToCart,
                        modifier = Modifier.size(28.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "إضافة", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                    }
                }
            }

            if (!product.imageUri.isNullOrBlank()) {
                val context = LocalContext.current
                val imageRequest = remember(context, product.imageUri) {
                    coil.request.ImageRequest.Builder(context)
                        .data(product.imageUri)
                        .size(coil.size.Size(160, 160))
                        .precision(coil.size.Precision.INEXACT)
                        .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                        .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                        .crossfade(false)
                        .build()
                }
                Spacer(modifier = Modifier.height(4.dp))
                coil.compose.AsyncImage(
                    model = imageRequest,
                    contentDescription = product.name,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(70.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = product.name,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = dimens.productNameMaxLines,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = String.format(Locale.US, "%.2f %s", product.sellPrice, currency),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = dimens.priceFontSize,
                    fontWeight = FontWeight.Bold
                ),
                color = if (isService) Color(0xFF673AB7) else MaterialTheme.colorScheme.primary
            )
        }
    }
}

// ----------------- CUSTOM JOB DIALOG (شغل مخصص) -----------------
@Composable
fun CustomJobDialog(
    materials: List<ProductEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onAddJob: (
        title: String,
        description: String,
        quantity: Double,
        unitPrice: Double,
        materials: List<CustomJobMaterialInput>,
        notes: String
    ) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var quantityInput by remember { mutableStateOf("1") }
    var unitPriceInput by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }

    var usedMaterials by remember { mutableStateOf<List<CustomJobMaterialInput>>(emptyList()) }
    var showAddMaterialDialog by remember { mutableStateOf(false) }

    val quantity = quantityInput.toDoubleOrNull() ?: 1.0
    val unitPrice = unitPriceInput.toDoubleOrNull() ?: 0.0
    val totalMaterialsCost = remember(usedMaterials) { usedMaterials.sumOf { it.totalCost } }
    val totalRevenue = quantity * unitPrice
    val profit = totalRevenue - totalMaterialsCost

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.92f)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("📝 إضافة شغل مخصص", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                        Text("للأعمال والطلبات الخاصة غير المسجلة كمنتج دائم", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = null) }
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        OutlinedTextField(
                            value = title,
                            onValueChange = { title = it },
                            label = { Text("اسم الشغل (مثال: دعوات فرح أحمد، تصميم لوجو) *") },
                            modifier = Modifier.fillMaxWidth().testTag("custom_job_title_input"),
                            singleLine = true
                        )
                    }

                    item {
                        OutlinedTextField(
                            value = description,
                            onValueChange = { description = it },
                            label = { Text("الوصف (مثال: 100 دعوة + 100 ظرف + تصميم خاص)") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    item {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = quantityInput,
                                onValueChange = { quantityInput = it },
                                label = { Text("الكمية *") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = unitPriceInput,
                                onValueChange = { unitPriceInput = it },
                                label = { Text("سعر البيع للوحدة ($currency) *") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1.5f).testTag("custom_job_price_input"),
                                singleLine = true
                            )
                        }
                    }

                    // Materials section (الخامات المستهلكة)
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
                                        Text("الخامات المستخدمة (اختياري)", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                                        Text("تُخصم من المخزون وتُحسب كتكلفة", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Button(
                                        onClick = { showAddMaterialDialog = true },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("إضافة خامة", fontSize = 11.sp)
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                if (usedMaterials.isEmpty()) {
                                    Text(
                                        text = "لم يتم تحديد خامات. (إذا كان العمل بدون خامات ملموسة يمكنك تركه فارغاً).",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    usedMaterials.forEachIndexed { index, mat ->
                                        val allowDec = mat.unit in listOf("متر", "سم", "كجم", "جرام", "لتر", "مل", "رول")
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.surface,
                                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(8.dp).fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text("🧱 ${mat.materialName}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                                    Text(
                                                        "تكلفة: %.2f %s / %s".format(mat.unitCost, currency, mat.unit),
                                                        fontSize = 11.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    UnifiedQuantityStepper(
                                                        quantity = mat.quantity,
                                                        onQuantityChange = { newQ ->
                                                            usedMaterials = usedMaterials.mapIndexed { i, m ->
                                                                if (i == index) m.copy(quantity = newQ) else m
                                                            }
                                                        },
                                                        unit = mat.unit,
                                                        title = "خامة: ${mat.materialName}",
                                                        allowDecimals = allowDec,
                                                        minQuantity = if (allowDec) 0.01 else 1.0,
                                                        canDeleteWhenMin = true,
                                                        onDelete = {
                                                            usedMaterials = usedMaterials.filterIndexed { i, _ -> i != index }
                                                        }
                                                    )
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    IconButton(
                                                        onClick = {
                                                            usedMaterials = usedMaterials.filterIndexed { i, _ -> i != index }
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
                                        Text("إجمالي تكلفة الخامات:", style = MaterialTheme.typography.labelMedium)
                                        Text(String.format(Locale.US, "%.2f %s", totalMaterialsCost, currency), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }

                    // Cost & Profit Summary Card
                    item {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("إجمالي سعر البيع للعميل:")
                                    Text(String.format(Locale.US, "%.2f %s", totalRevenue, currency), fontWeight = FontWeight.Bold)
                                }
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("تكلفة الخامات:")
                                    Text(
                                        if (usedMaterials.isNotEmpty()) String.format(Locale.US, "%.2f %s", totalMaterialsCost, currency)
                                        else "الربح غير مكتمل (بدون خامات مسجلة)",
                                        color = if (usedMaterials.isNotEmpty()) MaterialTheme.colorScheme.onSurface else Color(0xFFED6C02),
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                if (usedMaterials.isNotEmpty()) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("الربح المتوقع قبل المصروفات:", fontWeight = FontWeight.Bold)
                                        Text(String.format(Locale.US, "%.2f %s", profit, currency), fontWeight = FontWeight.Bold, color = Color(0xFF2E7D32))
                                    }
                                }
                            }
                        }
                    }

                    item {
                        OutlinedTextField(
                            value = notes,
                            onValueChange = { notes = it },
                            label = { Text("ملاحظات إضافية") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("إلغاء")
                    }
                    Button(
                        onClick = {
                            if (title.isBlank() || unitPrice <= 0) return@Button
                            onAddJob(title.trim(), description.trim(), quantity, unitPrice, usedMaterials, notes.trim())
                        },
                        enabled = title.isNotBlank() && unitPrice > 0,
                        modifier = Modifier.weight(1.8f).testTag("confirm_add_custom_job")
                    ) {
                        Text("إضافة إلى الفاتورة")
                    }
                }
            }
        }
    }

    if (showAddMaterialDialog) {
        AddMaterialToJobDialog(
            materials = materials,
            onDismiss = { showAddMaterialDialog = false },
            onAdd = { chosenMat, qty ->
                usedMaterials = usedMaterials + CustomJobMaterialInput(
                    materialId = chosenMat.id,
                    materialName = chosenMat.name,
                    quantity = qty,
                    unitCost = chosenMat.buyPrice,
                    unit = chosenMat.unit
                )
                showAddMaterialDialog = false
            }
        )
    }
}

@Composable
fun AddMaterialToJobDialog(
    materials: List<ProductEntity>,
    onDismiss: () -> Unit,
    onAdd: (ProductEntity, Double) -> Unit
) {
    var selectedMat by remember { mutableStateOf<ProductEntity?>(materials.firstOrNull()) }
    var qty by remember { mutableStateOf(1.0) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("إضافة خامة مستخدمة", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Spacer(modifier = Modifier.height(8.dp))

                if (materials.isEmpty()) {
                    Text("⚠️ لا توجد خامات مسجلة في المتجر. أضف خامات أولاً من قائمة \"الأصناف\" حتى تستطيع حساب استهلاكها.", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("إغلاق") }
                } else {
                    Text("اختر الخامة:", style = MaterialTheme.typography.labelMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    LazyColumn(modifier = Modifier.heightIn(max = 160.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(materials, key = { it.id }, contentType = { "material" }) { mat ->
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    selectedMat = mat
                                },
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
                                        Text("المتوفر: ${mat.currentStock} ${mat.unit}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text("تكلفة: ${mat.buyPrice} / ${mat.unit}", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    selectedMat?.let { mat ->
                        val allowDec = mat.unit in listOf("متر", "سم", "كجم", "جرام", "لتر", "مل", "رول") || true
                        Text("الكمية المستهلكة بالعملية (${mat.unit}):", style = MaterialTheme.typography.labelMedium)
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            UnifiedQuantityStepper(
                                quantity = qty,
                                onQuantityChange = { qty = it },
                                unit = mat.unit,
                                title = "كمية خامة: ${mat.name}",
                                allowDecimals = allowDec,
                                minQuantity = 0.01,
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
                            Text("إضافة")
                        }
                    }
                }
            }
        }
    }
}

// Helper function to check if customer is cash customer
fun isCashCustomer(customer: CustomerEntity?): Boolean {
    if (customer == null) return true
    val clean = customer.name.trim()
    return clean == "عميل نقدي" || clean == "عميل نقدي (افتراضي)" || clean == "عميل نقدي (عام)" || clean == "نقدي"
}

fun normalizeArabicDigits(str: String): String = str
    .replace('٠', '0').replace('١', '1').replace('٢', '2')
    .replace('٣', '3').replace('٤', '4').replace('٥', '5')
    .replace('٦', '6').replace('٧', '7').replace('٨', '8')
    .replace('٩', '9').replace('٫', '.').replace(',', '.')
    .trim()

// ----------------- QUICK CHECKOUT & CART DIALOG -----------------
@Composable
fun QuickPosCheckoutDialog(
    viewModel: MainViewModel,
    accounts: List<AccountEntity>,
    customers: List<CustomerEntity>,
    allMaterials: List<ProductEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onTenderedRecorded: (Double?) -> Unit = {},
    onSuccess: (SaleEntity) -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().dialogMaxWidth(720.dp).fillMaxHeight(0.92f)
        ) {
            PosCartPanel(
                viewModel = viewModel,
                accounts = accounts,
                customers = customers,
                allMaterials = allMaterials,
                currency = currency,
                showCloseButton = true,
                onDismiss = onDismiss,
                onTenderedRecorded = onTenderedRecorded,
                onSuccess = onSuccess
            )
        }
    }
}

@Composable
fun PosCartPanel(
    viewModel: MainViewModel,
    accounts: List<AccountEntity>,
    customers: List<CustomerEntity>,
    allMaterials: List<ProductEntity>,
    currency: String,
    showCloseButton: Boolean = false,
    onDismiss: () -> Unit = {},
    onTenderedRecorded: (Double?) -> Unit = {},
    onSuccess: (SaleEntity) -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val posPrefs by PosPrefs.state.collectAsStateWithLifecycle()
    val cashierMode = posPrefs.cashierModeEnabled
    val dimens = PosDimens.forMode(cashierMode)

    val cart by viewModel.cart.collectAsStateWithLifecycle()
    val selectedCustomer by viewModel.selectedCustomer.collectAsStateWithLifecycle()
    val discount by viewModel.posDiscount.collectAsStateWithLifecycle()
    val taxEnabled by viewModel.posTaxEnabled.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val canViewCost = (currentUser?.hasPermission(Permissions.PRODUCTS_VIEW_COST) == true) && !cashierMode

    var showCustomerPicker by remember { mutableStateOf(false) }
    var openPickerForDeferred by remember { mutableStateOf(false) }
    var itemForMaterialsEdit by remember { mutableStateOf<CartItem?>(null) }
    var discountInput by remember { mutableStateOf(if (discount > 0) discount.toString() else "") }
    var isDiscountPercent by remember { mutableStateOf(false) }
    var showHoldCartDialog by remember { mutableStateOf(false) }
    var holdCartLabelInput by remember { mutableStateOf("") }
    var advancedOptionsExpanded by remember(cashierMode) { mutableStateOf(false) }
    val showAdvancedOptions = !cashierMode || advancedOptionsExpanded

    val grossAmount = remember(cart) { cart.sumOf { it.unitPrice * it.quantity } }
    val itemDiscountsTotal = remember(cart) { cart.sumOf { it.discount } }
    val enteredVal = normalizeArabicDigits(discountInput).toDoubleOrNull() ?: 0.0
    val invoiceDiscount = if (isDiscountPercent) {
        ((grossAmount - itemDiscountsTotal).coerceAtLeast(0.0) * (enteredVal / 100.0))
    } else {
        enteredVal
    }

    // Synchronize discountInput and isDiscountPercent when viewModel.posDiscount changes externally (e.g. resume/hold/clear)
    LaunchedEffect(discount) {
        val curVal = normalizeArabicDigits(discountInput).toDoubleOrNull() ?: 0.0
        val curComputed = if (isDiscountPercent) {
            ((grossAmount - itemDiscountsTotal).coerceAtLeast(0.0) * (curVal / 100.0))
        } else {
            curVal
        }
        if (kotlin.math.abs(curComputed - discount) > 0.005) {
            isDiscountPercent = false
            discountInput = if (discount <= 0.005) {
                ""
            } else {
                val asInt = discount.toInt()
                if (kotlin.math.abs(discount - asInt.toDouble()) < 0.005) {
                    asInt.toString()
                } else {
                    String.format(Locale.US, "%.2f", discount)
                }
            }
        }
    }

    val totalDiscount = itemDiscountsTotal + invoiceDiscount
    val netAmount = (grossAmount - totalDiscount).coerceAtLeast(0.0)
    val taxAmount = if (taxEnabled) netAmount * 0.14 else 0.0
    val grandTotal = (netAmount + taxAmount).coerceAtLeast(0.0)

    val isCurrentCustomerCash = isCashCustomer(selectedCustomer)
    val paymentMethods = listOf("نقدي", "فيزا / بطاقة", "محفظة إلكترونية", "تحويل بنكي", "آجل (مديونية)")
    var selectedMethod by remember { mutableStateOf("نقدي") }
    var selectedAccountId by remember { mutableStateOf(accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id) }
    var paidAmountInput by remember { mutableStateOf(String.format(Locale.US, "%.2f", grandTotal)) }
    var tenderedAmountInput by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }

    LaunchedEffect(grandTotal) {
        if (selectedMethod != "آجل (مديونية)") {
            paidAmountInput = String.format(Locale.US, "%.2f", grandTotal)
        }
    }

    LaunchedEffect(selectedCustomer) {
        if (isCashCustomer(selectedCustomer) && selectedMethod == "آجل (مديونية)") {
            selectedMethod = "نقدي"
            paidAmountInput = String.format(Locale.US, "%.2f", grandTotal)
        }
    }

    // Reset tendered input whenever cart, grandTotal, payment method, or selected customer changes
    LaunchedEffect(cart, grandTotal, selectedMethod, selectedCustomer) {
        tenderedAmountInput = ""
    }

    val parsedPaid = normalizeArabicDigits(paidAmountInput).toDoubleOrNull()
    val paidAmount = parsedPaid ?: if (selectedMethod == "آجل (مديونية)") 0.0 else grandTotal
    val remaining = (grandTotal - paidAmount).coerceAtLeast(0.0)
    val showTenderedSection = selectedMethod != "آجل (مديونية)" && remaining <= 0.001
    val parsedTendered = normalizeArabicDigits(tenderedAmountInput).toDoubleOrNull()
    val recordedTendered = if (showTenderedSection && parsedTendered != null && parsedTendered > 0.0) {
        parsedTendered
    } else {
        null
    }
    LaunchedEffect(recordedTendered) {
        onTenderedRecorded(recordedTendered)
    }
    val isDeferredWithoutCustomer = remaining > 0.001 && isCurrentCustomerCash
    var showUnreliableWarning by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "سلة البيع وإتمام الفاتورة",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "${cart.size} أصناف مختارة",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (cart.isNotEmpty()) {
                            OutlinedButton(
                                onClick = {
                                    holdCartLabelInput = ""
                                    showHoldCartDialog = true
                                },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("hold_cart_button")
                            ) {
                                Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("تعليق", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }
                        if (showCloseButton) {
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Default.Close, contentDescription = "إغلاق")
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Customer Selection Bar
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                    modifier = Modifier.fillMaxWidth().clickable { showCustomerPicker = true }
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val currentCust = selectedCustomer
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Person, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = currentCust?.name ?: "عميل نقدي (عام)",
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    if (currentCust?.isUnreliable == true) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = Color(0xFFFFEBEE),
                                            modifier = Modifier.testTag("pos_selected_unreliable_badge")
                                        ) {
                                            Text(
                                                text = "⚠️ غير ملتزم",
                                                color = Color(0xFFC62828),
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = currentCust?.let { "هاتف: ${it.phone} • الرصيد: %.2f %s".format(it.balance, currency) } ?: "اختيار عميل (اختياري)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (currentCust != null) {
                            TextButton(onClick = { viewModel.selectCustomer(null) }) {
                                Text("إلغاء", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                            }
                        } else {
                            TextButton(onClick = { showCustomerPicker = true }) {
                                Text("تغيير", fontSize = 12.sp)
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Cart Items List
                if (cart.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("السلة فارغة، اختر منتجات أو خدمات من القائمة", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(cart, key = { it.product.id }, contentType = { "cart_item" }) { item ->
                            CartItemRow(
                                item = item,
                                currency = currency,
                                canViewCost = canViewCost,
                                dimens = dimens,
                                cashierMode = cashierMode,
                                showAdvancedItemOptions = showAdvancedOptions,
                                onQuantityChange = { viewModel.updateCartItemQuantity(item.product.id, it) },
                                onPriceChange = { viewModel.updateCartItemPrice(item.product.id, it) },
                                onDiscountChange = { viewModel.updateCartItemDiscount(item.product.id, it) },
                                onNotesChange = { viewModel.updateCartItemNotes(item.product.id, it) },
                                onRemove = { viewModel.removeFromCart(item.product.id) },
                                onManageMaterials = { itemForMaterialsEdit = item }
                            )
                        }

                        // Financial & Payment Section
                        item {
                            Divider(modifier = Modifier.padding(vertical = 6.dp))

                            if (cashierMode) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .clickable { advancedOptionsExpanded = !advancedOptionsExpanded }
                                        .testTag("pos_advanced_options_toggle")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "خيارات متقدمة (الخصم، الملاحظات، الخامات)",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Icon(
                                            imageVector = if (advancedOptionsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            // 1. Gross Total (الإجمالي)
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("الإجمالي:", style = MaterialTheme.typography.bodyMedium)
                                Text(String.format(Locale.US, "%.2f %s", grossAmount, currency), fontWeight = FontWeight.Bold)
                            }

                            // 2. Discounts (الخصم) - shown in Normal mode or when advancedOptionsExpanded in Cashier mode
                            if (showAdvancedOptions) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text("الخصم على الفاتورة:", style = MaterialTheme.typography.bodyMedium)
                                        if (itemDiscountsTotal > 0) {
                                            Text("خصم أصناف: %.2f %s".format(itemDiscountsTotal, currency), fontSize = 10.sp, color = Color(0xFFC62828))
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.surfaceVariant,
                                            modifier = Modifier.height(38.dp)
                                        ) {
                                            Row(modifier = Modifier.padding(2.dp)) {
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = if (!isDiscountPercent) MaterialTheme.colorScheme.primary else Color.Transparent,
                                                    modifier = Modifier.clickable {
                                                        isDiscountPercent = false
                                                        val newDisc = normalizeArabicDigits(discountInput).toDoubleOrNull() ?: 0.0
                                                        viewModel.setPosDiscount(newDisc)
                                                    }
                                                ) {
                                                    Text(
                                                        text = currency,
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = if (!isDiscountPercent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
                                                    )
                                                }
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = if (isDiscountPercent) MaterialTheme.colorScheme.primary else Color.Transparent,
                                                    modifier = Modifier.clickable {
                                                        isDiscountPercent = true
                                                        val entered = normalizeArabicDigits(discountInput).toDoubleOrNull() ?: 0.0
                                                        val newDisc = ((grossAmount - itemDiscountsTotal).coerceAtLeast(0.0) * (entered / 100.0))
                                                        viewModel.setPosDiscount(newDisc)
                                                    }
                                                ) {
                                                    Text(
                                                        text = "%",
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = if (isDiscountPercent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(6.dp))
                                        OutlinedTextField(
                                            value = discountInput,
                                            onValueChange = { newText ->
                                                discountInput = newText
                                                val entered = normalizeArabicDigits(newText).toDoubleOrNull() ?: 0.0
                                                val computed = if (isDiscountPercent) {
                                                    ((grossAmount - itemDiscountsTotal).coerceAtLeast(0.0) * (entered / 100.0))
                                                } else {
                                                    entered
                                                }
                                                viewModel.setPosDiscount(computed)
                                            },
                                            placeholder = { Text("0.0") },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier
                                                .width(85.dp)
                                                .height(48.dp)
                                                .testTag("pos_discount_input"),
                                            singleLine = true,
                                            shape = RoundedCornerShape(8.dp)
                                        )
                                    }
                                }
                            }

                            if (totalDiscount > 0) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("إجمالي الخصومات:", style = MaterialTheme.typography.bodySmall, color = Color(0xFFC62828))
                                    Text(String.format(Locale.US, "-%.2f %s", totalDiscount, currency), fontWeight = FontWeight.Bold, color = Color(0xFFC62828), style = MaterialTheme.typography.bodyMedium)
                                }
                            }

                            // Tax Toggle Row (always visible)
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilterChip(
                                    selected = taxEnabled,
                                    onClick = { viewModel.togglePosTax(!taxEnabled) },
                                    label = { Text("تطبيق الضريبة (14%)", fontSize = 12.sp) },
                                    modifier = Modifier
                                        .heightIn(min = dimens.chipHeight)
                                        .testTag("pos_tax_toggle")
                                )
                                if (taxEnabled) {
                                    Text(
                                        text = String.format(Locale.US, "+%.2f %s", taxAmount, currency),
                                        fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }

                            // 3. Net Total (الصافي)
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("الصافي المطلوب:", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        text = String.format(Locale.US, "%.2f %s", grandTotal, currency),
                                        style = MaterialTheme.typography.titleLarge.copy(
                                            fontSize = dimens.grandTotalFontSize,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.testTag("pos_grand_total_text")
                                    )
                                }
                            }

                            val isDeferredWithoutCustomer = remaining > 0.001 && isCurrentCustomerCash

                            // Payment method pills
                            Text("طريقة الدفع:", style = MaterialTheme.typography.labelMedium)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                                items(paymentMethods, key = { it }, contentType = { "payment_method" }) { method ->
                                    val isMethodSelected = selectedMethod == method
                                    val isDeferredOption = method == "آجل (مديونية)"
                                    FilterChip(
                                        selected = isMethodSelected,
                                        onClick = {
                                            if (isDeferredOption && isCurrentCustomerCash) {
                                                viewModel.showMessage("الدفع الآجل غير متاح للعميل النقدي. يرجى اختيار عميل مسجل أو تسجيل عميل جديد.")
                                                openPickerForDeferred = true
                                                showCustomerPicker = true
                                            } else {
                                                selectedMethod = method
                                                if (isDeferredOption) {
                                                    paidAmountInput = "0"
                                                } else {
                                                    paidAmountInput = String.format(Locale.US, "%.2f", grandTotal)
                                                }
                                            }
                                        },
                                        modifier = Modifier.heightIn(min = dimens.chipHeight),
                                        label = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                if (isDeferredOption && isCurrentCustomerCash) {
                                                    Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.error)
                                                    Spacer(modifier = Modifier.width(3.dp))
                                                }
                                                Text(
                                                    text = if (isDeferredOption && isCurrentCustomerCash) "آجل (يتطلب عميل)" else method,
                                                    color = if (isDeferredOption && isCurrentCustomerCash) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified
                                                )
                                            }
                                        }
                                    )
                                }
                            }

                            // Paid and Remaining Row
                            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = paidAmountInput,
                                    onValueChange = { paidAmountInput = it },
                                    label = { Text("المبلغ المدفوع") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f).testTag("paid_amount_input"),
                                    singleLine = true,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                OutlinedTextField(
                                    value = String.format(Locale.US, "%.2f %s", remaining, currency),
                                    onValueChange = {},
                                    label = { Text("المتبقي (آجل)") },
                                    readOnly = true,
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    shape = RoundedCornerShape(8.dp)
                                )
                            }

                            // Change Calculator & Quick Cash Amounts (only when full payment & not deferred)
                            if (showTenderedSection) {
                                val quickAmounts = remember(grandTotal) { suggestCashAmounts(grandTotal) }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "فئات نقدية سريعة وحاسبة الباقي:",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    contentPadding = PaddingValues(vertical = 4.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    item(key = "exact") {
                                        OutlinedButton(
                                            onClick = {
                                                try {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                } catch (_: Throwable) {
                                                }
                                                tenderedAmountInput = String.format(Locale.US, "%.2f", grandTotal)
                                            },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier
                                                .heightIn(min = dimens.quickCashButtonHeight)
                                                .testTag("quick_cash_exact")
                                        ) {
                                            Text("بالظبط", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                        }
                                    }
                                    items(quickAmounts, key = { it }) { amount ->
                                        val amountInt = amount.toInt()
                                        val isWhole = kotlin.math.abs(amount - amountInt.toDouble()) < 0.001
                                        val displayText = if (isWhole) amountInt.toString() else String.format(Locale.US, "%.2f", amount)
                                        OutlinedButton(
                                            onClick = {
                                                try {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                } catch (_: Throwable) {
                                                }
                                                tenderedAmountInput = displayText
                                            },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier
                                                .heightIn(min = dimens.quickCashButtonHeight)
                                                .testTag("quick_cash_$amountInt")
                                        ) {
                                            Text("$displayText $currency", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                        }
                                    }
                                }

                                OutlinedTextField(
                                    value = tenderedAmountInput,
                                    onValueChange = { tenderedAmountInput = normalizeArabicDigits(it) },
                                    label = { Text("المبلغ المستلم من العميل") },
                                    placeholder = { Text(String.format(Locale.US, "%.2f", grandTotal)) },
                                    trailingIcon = {
                                        if (tenderedAmountInput.isNotEmpty()) {
                                            IconButton(onClick = { tenderedAmountInput = "" }) {
                                                Icon(Icons.Default.Close, contentDescription = "مسح")
                                            }
                                        }
                                    },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .testTag("tendered_amount_input"),
                                    singleLine = true,
                                    shape = RoundedCornerShape(8.dp)
                                )

                                if (tenderedAmountInput.isNotBlank() && parsedTendered != null) {
                                    val changeDiff = calculateChangeDue(grandTotal, parsedTendered)
                                    val isEnough = parsedTendered >= grandTotal - 0.001
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (isEnough) Color(0xFFE8F5E9) else Color(0xFFFFEBEE),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = if (isEnough) {
                                                "الباقي للعميل: ${String.format(Locale.US, "%.2f %s", changeDiff.coerceAtLeast(0.0), currency)}"
                                            } else {
                                                val shortage = calculateChangeDue(parsedTendered, grandTotal).coerceAtLeast(0.0)
                                                "ناقص ${String.format(Locale.US, "%.2f %s", shortage, currency)}"
                                            },
                                            color = if (isEnough) Color(0xFF2E7D32) else Color(0xFFD32F2F),
                                            fontSize = if (isEnough) 24.sp else 16.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                                .testTag("change_due_text")
                                        )
                                    }
                                }
                            }

                            // Warning if debt on cash customer
                            if (isDeferredWithoutCustomer) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = Color(0xFFFFEBEE),
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFD32F2F), modifier = Modifier.size(22.dp))
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "يوجد متبقي آجل (${String.format(Locale.US, "%.2f %s", remaining, currency)})",
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 12.sp,
                                                    color = Color(0xFFD32F2F)
                                                )
                                                Text(
                                                    text = "لا يمكن البيع الآجل أو تسجيل مديونية على «عميل نقدي». يُشترط تسجيل عميل جديد أو تحديد عميل مسجل لتسجيل المديونية في حسابه.",
                                                    fontSize = 11.sp,
                                                    color = Color(0xFFB71C1C)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Button(
                                                onClick = {
                                                    openPickerForDeferred = true
                                                    showCustomerPicker = true
                                                },
                                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                                shape = RoundedCornerShape(8.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Icon(Icons.Default.PersonSearch, contentDescription = null, modifier = Modifier.size(14.dp))
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text("تحديد / تسجيل عميل", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            } else if (!isCurrentCustomerCash && remaining > 0.001) {
                                selectedCustomer?.let { cust ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = Color(0xFFE8F5E9),
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(Icons.Default.AccountBalance, contentDescription = null, tint = Color(0xFF2E7D32), modifier = Modifier.size(20.dp))
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Column {
                                                Text(
                                                    text = "سيتم تسجيل متبقي ${String.format(Locale.US, "%.2f %s", remaining, currency)} كمديونية على العميل: ${cust.name}",
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 12.sp,
                                                    color = Color(0xFF2E7D32)
                                                )
                                                val newBalance = cust.balance + remaining
                                                Text(
                                                    text = "الرصيد الحالي: ${String.format(Locale.US, "%.2f %s", cust.balance, currency)} ⬅ الرصيد بعد الفاتورة: ${String.format(Locale.US, "%.2f %s", newBalance, currency)}",
                                                    fontSize = 11.sp,
                                                    color = Color(0xFF1B5E20)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Notes
                            if (showAdvancedOptions) {
                                OutlinedTextField(
                                    value = notes,
                                    onValueChange = { notes = it },
                                    label = { Text("ملاحظات الفاتورة (اختياري)") },
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    singleLine = true,
                                    shape = RoundedCornerShape(8.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Checkout Button
                    Button(
                        onClick = {
                            if (isDeferredWithoutCustomer) {
                                viewModel.showMessage("لا يمكن البيع الآجل لعميل نقدي. يرجى تسجيل أو تحديد عميل مسجل لتسجيل المتبقي الآجل على حسابه.")
                                openPickerForDeferred = true
                                showCustomerPicker = true
                                return@Button
                            }
                            if (selectedCustomer?.isUnreliable == true && (selectedMethod == "آجل (مديونية)" || remaining > 0.001)) {
                                showUnreliableWarning = true
                                return@Button
                            }
                            viewModel.setPosDiscount(invoiceDiscount)
                            viewModel.checkoutSale(
                                paidAmount = paidAmount,
                                paymentMethod = selectedMethod,
                                accountId = selectedAccountId,
                                notes = notes,
                                onSuccess = onSuccess
                            )
                        },
                        enabled = !isDeferredWithoutCustomer,
                        modifier = Modifier.fillMaxWidth().height(52.dp).testTag("confirm_checkout_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (isDeferredWithoutCustomer) {
                            Icon(Icons.Default.Lock, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("سجل عميلاً لحفظ المتبقي كمديونية", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        } else if (remaining > 0.001 && selectedCustomer != null) {
                            Icon(Icons.Default.AccountBalance, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("إتمام البيع وتسجيل المديونية (${String.format(Locale.US, "%.2f %s", remaining, currency)})", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        } else {
                            Icon(Icons.Default.CheckCircle, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("إتمام البيع وحفظ الفاتورة", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                    }
                }
            }
        }
    }

    // Hold Current Cart Dialog
    if (showHoldCartDialog) {
        val defaultLabelHint = selectedCustomer?.takeIf { !isCashCustomer(it) }?.name ?: "فاتورة معلّقة"
        AlertDialog(
            onDismissRequest = { showHoldCartDialog = false },
            title = { Text("تعليق الفاتورة الحالية", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "يمكنك كتابة اسم أو علامة مميزة للفاتورة لسهولة الرجوع إليها لاحقاً:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = holdCartLabelInput,
                        onValueChange = { holdCartLabelInput = it },
                        label = { Text("اسم / وصف الفاتورة المعلّقة (اختياري)") },
                        placeholder = { Text(defaultLabelHint) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("hold_cart_label_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.setPosDiscount(invoiceDiscount)
                        val held = viewModel.holdCurrentCart(holdCartLabelInput)
                        showHoldCartDialog = false
                        if (held && showCloseButton) {
                            onDismiss()
                        }
                    },
                    modifier = Modifier.testTag("confirm_hold_cart_button")
                ) {
                    Text("تعليق الفاتورة")
                }
            },
            dismissButton = {
                TextButton(onClick = { showHoldCartDialog = false }) {
                    Text("إلغاء")
                }
            }
        )
    }

    if (showCustomerPicker) {
        CustomerPickerDialog(
            customers = customers,
            forDeferredPayment = openPickerForDeferred,
            onSelect = { cust ->
                if (openPickerForDeferred) {
                    if (cust != null && !isCashCustomer(cust)) {
                        viewModel.selectCustomer(cust)
                        selectedMethod = "آجل (مديونية)"
                        paidAmountInput = "0"
                        viewModel.showMessage("تم ربط الفاتورة بالعميل «${cust.name}» وتفعيل الدفع الآجل بنجاح.")
                    } else {
                        viewModel.showMessage("لم يتم تفعيل الآجل: العميل النقدي لا يقبل تسجيل مديونية.")
                        viewModel.selectCustomer(null)
                        selectedMethod = "نقدي"
                        paidAmountInput = String.format(Locale.US, "%.2f", grandTotal)
                    }
                    openPickerForDeferred = false
                } else {
                    viewModel.selectCustomer(cust)
                    if (isCashCustomer(cust) && (selectedMethod == "آجل (مديونية)" || remaining > 0.001)) {
                        selectedMethod = "نقدي"
                        paidAmountInput = String.format(Locale.US, "%.2f", grandTotal)
                        viewModel.showMessage("تم ضبط طريقة الدفع إلى نقدي؛ لأن العميل النقدي لا يقبل الآجل.")
                    }
                }
                showCustomerPicker = false
            },
            onAddNewCustomer = { newCust ->
                viewModel.saveCustomer(newCust) {
                    viewModel.selectCustomer(newCust)
                    if (openPickerForDeferred) {
                        selectedMethod = "آجل (مديونية)"
                        paidAmountInput = "0"
                        viewModel.showMessage("تم تسجيل العميل «${newCust.name}» وتفعيل الدفع الآجل بنجاح.")
                        openPickerForDeferred = false
                    }
                    showCustomerPicker = false
                }
            },
            onDismiss = {
                openPickerForDeferred = false
                showCustomerPicker = false
            }
        )
    }

    // Dialog to edit used materials for a specific service or custom job in the cart
    itemForMaterialsEdit?.let { item ->
        EditCartItemMaterialsDialog(
            cartItem = item,
            availableMaterials = allMaterials,
            currency = currency,
            onDismiss = { itemForMaterialsEdit = null },
            onSaveMaterials = { updatedMats ->
                viewModel.updateCartItemMaterials(item.id, updatedMats)
                itemForMaterialsEdit = null
            }
        )
    }

    if (showUnreliableWarning && selectedCustomer != null) {
        val cust = selectedCustomer!!
        UnreliableCustomerWarningDialog(
            customer = cust,
            currency = currency,
            actionDescription = "بيع آجل / متبقي في نقطة البيع",
            onProceed = {
                showUnreliableWarning = false
                viewModel.logUnreliableCustomerProceed(
                    customerId = cust.id,
                    customerName = cust.name,
                    contextAction = "POS_CREDIT_SALE"
                )
                viewModel.setPosDiscount(invoiceDiscount)
                viewModel.checkoutSale(
                    paidAmount = paidAmount,
                    paymentMethod = selectedMethod,
                    accountId = selectedAccountId,
                    notes = notes,
                    onSuccess = onSuccess
                )
            },
            onCancel = { showUnreliableWarning = false }
        )
    }
}

private fun formatHeldRelativeTime(createdAt: Long, nowMs: Long): String {
    val diffMs = (nowMs - createdAt).coerceAtLeast(0L)
    val minutes = diffMs / 60_000L
    return when {
        minutes < 1L -> "الآن"
        minutes < 60L -> "منذ $minutes د"
        minutes < 1440L -> "منذ ${minutes / 60L} س"
        else -> "منذ ${minutes / 1440L} يوم"
    }
}

@Composable
fun HeldSalesDialog(
    heldSales: List<HeldSaleSummary>,
    currency: String,
    nowMs: Long = System.currentTimeMillis(),
    onResume: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var pendingDeleteId by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth(620.dp)
                .fillMaxHeight(0.85f)
                .testTag("held_sales_dialog")
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "الفواتير المعلّقة (${heldSales.size})",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "تُحفظ محلياً على هذا الجهاز لمدة 7 أيام (بحد أقصى 20 فاتورة)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (heldSales.isEmpty()) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        EmptyState(
                            icon = Icons.Default.PauseCircleOutline,
                            title = "لا توجد فواتير معلّقة",
                            message = "يمكنك تعليق أي سلة بيع نشطة بالضغط على زر «تعليق» للرجوع إليها لاحقاً"
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(heldSales, key = { it.id }, contentType = { "held_sale" }) { summary ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("held_sale_card_${summary.id}"),
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                )
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = summary.label,
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                            modifier = Modifier.weight(1f)
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer
                                        ) {
                                            Text(
                                                text = formatHeldRelativeTime(summary.createdAt, nowMs),
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(6.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "الأصناف: ${summary.itemCount} • العميل: ${summary.customerName.ifBlank { "عميل نقدي" }}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = String.format(Locale.US, "%.2f %s", summary.approximateTotal, currency),
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }

                                    Text(
                                        text = "بواسطة: ${summary.createdByName}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )

                                    Spacer(modifier = Modifier.height(8.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Button(
                                            onClick = { onResume(summary.id) },
                                            modifier = Modifier
                                                .weight(1.6f)
                                                .testTag("held_resume_${summary.id}"),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("استرجاع", fontWeight = FontWeight.Bold)
                                        }
                                        OutlinedButton(
                                            onClick = { pendingDeleteId = summary.id },
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("held_delete_${summary.id}"),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("حذف")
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

    pendingDeleteId?.let { idToDelete ->
        AlertDialog(
            onDismissRequest = { pendingDeleteId = null },
            title = { Text("حذف الفاتورة المعلّقة", fontWeight = FontWeight.Bold) },
            text = { Text("هل أنت متأكد من حذف هذه الفاتورة المعلّقة نهائياً؟") },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteId = null
                        onDelete(idToDelete)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_delete_held_$idToDelete")
                ) {
                    Text("تأكيد الحذف")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteId = null }) {
                    Text("إلغاء")
                }
            }
        )
    }
}

@Composable
fun EditCartItemMaterialsDialog(
    cartItem: CartItem,
    availableMaterials: List<ProductEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onSaveMaterials: (List<CustomJobMaterialInput>) -> Unit
) {
    var mats by remember { mutableStateOf(cartItem.customMaterials) }
    var showAddDialog by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.75f)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "الخامات المستخدمة: ${cartItem.displayName}",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = "يمكنك تعديل الخامات التي ستُخصم من المخزون وتُحسب كتكلفة لهذه العملية",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("قائمة الخامات:", fontWeight = FontWeight.SemiBold)
                    Button(
                        onClick = { showAddDialog = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("إضافة خامة", fontSize = 11.sp)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                if (mats.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("لا توجد خامات مخصصة. انقر فوق \"إضافة خامة\" لتحديد استهلاك الخامات.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(mats, key = { it.materialId }, contentType = { "material" }) { m ->
                            val allowDec = m.unit in listOf("متر", "سم", "كجم", "جرام", "لتر", "مل", "رول")
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("🧱 ${m.materialName}", fontWeight = FontWeight.Bold)
                                        Text("تكلفة: %.2f %s / %s".format(m.unitCost, currency, m.unit), fontSize = 11.sp)
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        UnifiedQuantityStepper(
                                            quantity = m.quantity,
                                            onQuantityChange = { newQ ->
                                                mats = mats.map {
                                                    if (it.materialId == m.materialId) it.copy(quantity = newQ) else it
                                                }
                                            },
                                            unit = m.unit,
                                            title = "خامة: ${m.materialName}",
                                            allowDecimals = allowDec,
                                            minQuantity = if (allowDec) 0.01 else 1.0,
                                            canDeleteWhenMin = true,
                                            onDelete = { mats = mats.filterNot { it.materialId == m.materialId } }
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        IconButton(onClick = { mats = mats.filterNot { it.materialId == m.materialId } }) {
                                            Icon(Icons.Default.Delete, contentDescription = null, tint = Color.Red, modifier = Modifier.size(20.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                val totalCost = remember(mats) { mats.sumOf { it.totalCost } }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("إجمالي تكلفة الخامات:", fontWeight = FontWeight.Bold)
                    Text(String.format(Locale.US, "%.2f %s", totalCost, currency), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = { onSaveMaterials(mats) },
                        modifier = Modifier.weight(1.5f)
                    ) {
                        Text("حفظ الخامات")
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddMaterialToJobDialog(
            materials = availableMaterials,
            onDismiss = { showAddDialog = false },
            onAdd = { chosenMat, qty ->
                mats = mats + CustomJobMaterialInput(
                    materialId = chosenMat.id,
                    materialName = chosenMat.name,
                    quantity = qty,
                    unitCost = chosenMat.buyPrice,
                    unit = chosenMat.unit
                )
                showAddDialog = false
            }
        )
    }
}

@Composable
fun CustomerPickerDialog(
    customers: List<CustomerEntity>,
    forDeferredPayment: Boolean = false,
    onSelect: (CustomerEntity?) -> Unit,
    onAddNewCustomer: ((CustomerEntity) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }

    val filtered = remember(customers, query, forDeferredPayment) {
        val activeCustomers = customers.filter { it.isActive && (!forDeferredPayment || !isCashCustomer(it)) }
        if (query.isBlank()) activeCustomers else activeCustomers.filter { it.name.contains(query, ignoreCase = true) || it.phone.contains(query) }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.82f)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (forDeferredPayment) "تحديد عميل للدفع الآجل" else "اختيار العميل",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        if (forDeferredPayment) {
                            Text(
                                text = "يُشترط تسجيل عميل لربط المديونية بحسابه",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    if (onAddNewCustomer != null) {
                        Button(
                            onClick = { showAddDialog = true },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("add_new_customer_btn")
                        ) {
                            Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("+ إضافة عميل جديد", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("ابحث بالاسم أو الهاتف...") },
                    modifier = Modifier.fillMaxWidth().testTag("customer_search_input"),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Default Cash Customer (Only when NOT forDeferredPayment)
                if (!forDeferredPayment) {
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { onSelect(null) },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f))
                    ) {
                        Text(
                            text = "عميل نقدي (افتراضي)",
                            modifier = Modifier.padding(12.dp),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                if (filtered.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(16.dp)) {
                            Icon(
                                if (forDeferredPayment) Icons.Default.Lock else Icons.Default.PersonSearch,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(40.dp)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = if (forDeferredPayment) "لا يوجد عملاء مسجلون حالياً. يجب تسجيل عميل جديد أولاً لتسجيل المديونية في حسابه." else "لا توجد نتائج مطابقة",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                            if (onAddNewCustomer != null) {
                                Spacer(modifier = Modifier.height(12.dp))
                                Button(onClick = { showAddDialog = true }) {
                                    Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("+ تسجيل عميل جديد الآن")
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(filtered, key = { it.id }, contentType = { "customer" }) { c ->
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable { onSelect(c) },
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(c.name, fontWeight = FontWeight.Bold)
                                            if (c.isUnreliable) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = Color(0xFFFFEBEE),
                                                    modifier = Modifier.testTag("picker_unreliable_badge_${c.id}")
                                                ) {
                                                    Text(
                                                        text = "⚠️ غير ملتزم",
                                                        color = Color(0xFFC62828),
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Text(c.phone.ifBlank { "بدون هاتف" }, style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (c.balance > 0) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = Color(0xFFFFEBEE)
                                        ) {
                                            Text(
                                                text = "مديونية سابقة: %.2f".format(c.balance),
                                                color = Color(0xFFD32F2F),
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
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

    if (showAddDialog && onAddNewCustomer != null) {
        QuickAddCustomerDialog(
            existingCustomers = customers,
            onDismiss = { showAddDialog = false },
            onSaveAndSelect = { newCust ->
                showAddDialog = false
                onAddNewCustomer(newCust)
            }
        )
    }
}

@Composable
fun QuickAddCustomerDialog(
    existingCustomers: List<CustomerEntity>,
    onDismiss: () -> Unit,
    onSaveAndSelect: (CustomerEntity) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var initialBalance by remember { mutableStateOf("0") }
    var creditLimit by remember { mutableStateOf("5000") }

    var duplicateCustomer by remember { mutableStateOf<CustomerEntity?>(null) }
    var showDuplicateAlert by remember { mutableStateOf(false) }

    fun proceedSave(forceNew: Boolean = false) {
        val trimmedPhone = phone.trim()
        if (!forceNew && trimmedPhone.isNotBlank()) {
            val duplicate = existingCustomers.find { DuplicateGuard.normalizePhone(it.phone) == DuplicateGuard.normalizePhone(trimmedPhone) }
            if (duplicate != null) {
                duplicateCustomer = duplicate
                showDuplicateAlert = true
                return
            }
        }
        val newCustomer = CustomerEntity(
            name = name.trim(),
            phone = trimmedPhone,
            whatsapp = trimmedPhone,
            address = address.trim(),
            notes = notes.trim(),
            balance = initialBalance.toDoubleOrNull() ?: 0.0,
            creditLimit = creditLimit.toDoubleOrNull() ?: 5000.0,
            isActive = true
        )
        onSaveAndSelect(newCustomer)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.85f)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "إضافة عميل جديد",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إلغاء")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            label = { Text("اسم العميل *") },
                            modifier = Modifier.fillMaxWidth().testTag("quick_customer_name_input"),
                            singleLine = true
                        )
                    }

                    item {
                        OutlinedTextField(
                            value = phone,
                            onValueChange = { phone = it },
                            label = { Text("رقم الهاتف / واتساب *") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            modifier = Modifier.fillMaxWidth().testTag("quick_customer_phone_input"),
                            singleLine = true
                        )
                    }

                    item {
                        OutlinedTextField(
                            value = address,
                            onValueChange = { address = it },
                            label = { Text("العنوان") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }

                    item {
                        OutlinedTextField(
                            value = notes,
                            onValueChange = { notes = it },
                            label = { Text("ملاحظات") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }

                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = initialBalance,
                                onValueChange = { initialBalance = it },
                                label = { Text("رصيد افتتاحي (عليه)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = creditLimit,
                                onValueChange = { creditLimit = it },
                                label = { Text("حد الائتمان") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("إلغاء")
                    }
                    Button(
                        onClick = { proceedSave(false) },
                        enabled = name.isNotBlank(),
                        modifier = Modifier.weight(1.5f).testTag("save_quick_customer_btn")
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("حفظ واختيار العميل", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    val dupCust = duplicateCustomer
    if (showDuplicateAlert && dupCust != null) {
        AlertDialog(
            onDismissRequest = { showDuplicateAlert = false },
            title = { Text("العميل مسجل من قبل", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "رقم الهاتف ($phone) مسجل مسبقاً للعميل «${dupCust.name}».\n\nلا يمكن تسجيل عميلين بنفس رقم الموبايل. هل تريد اختيار هذا العميل المسجل بالفعل؟"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDuplicateAlert = false
                        onSaveAndSelect(dupCust)
                    }
                ) {
                    Text("اختيار العميل السابق (${dupCust.name})")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showDuplicateAlert = false
                    }
                ) {
                    Text("إلغاء")
                }
            }
        )
    }
}

@Composable
fun CartItemRow(
    item: CartItem,
    currency: String,
    canViewCost: Boolean = true,
    dimens: PosDimens = PosDimens.Normal,
    cashierMode: Boolean = false,
    showAdvancedItemOptions: Boolean = true,
    onQuantityChange: (Double) -> Unit,
    onPriceChange: (Double) -> Unit,
    onDiscountChange: (Double) -> Unit = {},
    onNotesChange: (String) -> Unit = {},
    onRemove: () -> Unit,
    onManageMaterials: () -> Unit
) {
    val isCustomJob = item.itemType == "CUSTOM_JOB"
    val isService = item.itemType == ItemType.SERVICE.name
    var showItemDiscountDialog by remember { mutableStateOf(false) }
    var showItemNoteDialog by remember { mutableStateOf(false) }
    val effectiveCanViewCost = canViewCost && !cashierMode

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1.2f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = item.displayName,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = when {
                                isCustomJob -> Color(0xFFE65100).copy(alpha = 0.15f)
                                isService -> Color(0xFF673AB7).copy(alpha = 0.15f)
                                else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                            }
                        ) {
                            Text(
                                text = when {
                                    isCustomJob -> "شغل مخصص"
                                    isService -> "خدمة"
                                    else -> "منتج"
                                },
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = when {
                                    isCustomJob -> Color(0xFFE65100)
                                    isService -> Color(0xFF673AB7)
                                    else -> MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = String.format(Locale.US, "%.2f %s", item.unitPrice, currency),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (showAdvancedItemOptions) {
                            Spacer(modifier = Modifier.width(6.dp))
                            if (item.discount > 0) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFFFFEBEE),
                                    modifier = Modifier.clickable { showItemDiscountDialog = true }
                                ) {
                                    Text(
                                        text = "خصم: -%.2f %s".format(item.discount, currency),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFC62828),
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                    )
                                }
                            } else {
                                TextButton(
                                    onClick = { showItemDiscountDialog = true },
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                    modifier = Modifier.height(24.dp)
                                ) {
                                    Text("+ خصم", fontSize = 10.sp, color = MaterialTheme.colorScheme.secondary)
                                }
                            }
                            if (cashierMode || item.notes.isNotBlank()) {
                                Spacer(modifier = Modifier.width(4.dp))
                                TextButton(
                                    onClick = { showItemNoteDialog = true },
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                    modifier = Modifier
                                        .height(24.dp)
                                        .testTag("cart_item_note_button_${item.product.id}")
                                ) {
                                    Text(
                                        text = if (item.notes.isBlank()) "+ ملاحظة" else "📝 ملاحظة",
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                // Unified Quantity Stepper (- [ qty ] +) with direct keyboard input
                val allowDecimals = item.product.unit in listOf("متر", "سم", "كجم", "جرام", "لتر", "مل", "رول")
                val maxStock = if (!isService && !isCustomJob) item.product.currentStock else null

                UnifiedQuantityStepper(
                    quantity = item.quantity,
                    onQuantityChange = onQuantityChange,
                    unit = item.product.unit,
                    title = item.displayName,
                    allowDecimals = allowDecimals,
                    maxStock = maxStock,
                    allowExceedStock = true,
                    canDeleteWhenMin = true,
                    onDelete = onRemove,
                    buttonSize = dimens.cartStepperButtonSize
                )

                Spacer(modifier = Modifier.width(6.dp))

                // Subtotal
                Text(
                    text = String.format(Locale.US, "%.2f %s", item.subtotal, currency),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            // Material and Cost/Profit row for services & custom jobs
            if ((isService || isCustomJob) && (showAdvancedItemOptions || effectiveCanViewCost)) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (showAdvancedItemOptions) {
                        // Materials inspect button
                        OutlinedButton(
                            onClick = onManageMaterials,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(28.dp)
                        ) {
                            Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (item.customMaterials.isEmpty()) "+ تحديد الخامات" else "الخامات (${item.customMaterials.size})",
                                fontSize = 10.sp
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.width(4.dp))
                    }

                    // Profit display (never shown in Cashier mode)
                    if (effectiveCanViewCost) {
                        if (item.hasKnownCost) {
                            Text(
                                text = "ربح: %.2f %s".format(item.profit, currency),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF2E7D32)
                            )
                        } else {
                            Text(
                                text = "الربح غير مكتمل",
                                fontSize = 10.sp,
                                color = Color(0xFFED6C02),
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }

    if (showItemNoteDialog) {
        var noteText by remember { mutableStateOf(item.notes) }
        AlertDialog(
            onDismissRequest = { showItemNoteDialog = false },
            title = { Text("ملاحظة على: ${item.displayName}", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = noteText,
                    onValueChange = { noteText = it },
                    label = { Text("ملاحظة السطر") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onNotesChange(noteText.trim())
                        showItemNoteDialog = false
                    }
                ) {
                    Text("حفظ")
                }
            },
            dismissButton = {
                TextButton(onClick = { showItemNoteDialog = false }) {
                    Text("إلغاء")
                }
            }
        )
    }

    if (showItemDiscountDialog) {
        var inputVal by remember { mutableStateOf(if (item.discount > 0) item.discount.toString() else "") }
        var isPercent by remember { mutableStateOf(false) }
        val itemTotal = item.unitPrice * item.quantity

        AlertDialog(
            onDismissRequest = { showItemDiscountDialog = false },
            title = { Text("خصم على: ${item.displayName}", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)) },
            text = {
                Column {
                    Text("إجمالي الصنف قبل الخصم: %.2f %s".format(itemTotal, currency), style = MaterialTheme.typography.bodySmall)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.height(38.dp)
                        ) {
                            Row(modifier = Modifier.padding(2.dp)) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (!isPercent) MaterialTheme.colorScheme.primary else Color.Transparent,
                                    modifier = Modifier.clickable { isPercent = false }
                                ) {
                                    Text(
                                        text = currency,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (!isPercent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (isPercent) MaterialTheme.colorScheme.primary else Color.Transparent,
                                    modifier = Modifier.clickable { isPercent = true }
                                ) {
                                    Text(
                                        text = "%",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isPercent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = inputVal,
                            onValueChange = { inputVal = it },
                            placeholder = { Text("0.0") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val num = inputVal.toDoubleOrNull() ?: 0.0
                        val finalD = if (isPercent) {
                            (itemTotal * (num / 100.0)).coerceIn(0.0, itemTotal)
                        } else {
                            num.coerceIn(0.0, itemTotal)
                        }
                        onDiscountChange(finalD)
                        showItemDiscountDialog = false
                    }
                ) {
                    Text("تطبيق الخصم")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (item.discount > 0) {
                        TextButton(
                            onClick = {
                                onDiscountChange(0.0)
                                showItemDiscountDialog = false
                            }
                        ) {
                            Text("إلغاء الخصم", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    OutlinedButton(onClick = { showItemDiscountDialog = false }) {
                        Text("إغلاق")
                    }
                }
            }
        )
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@Composable
fun InvoicesHistoryView(
    viewModel: MainViewModel,
    currency: String,
    onSelectSale: (SaleEntity) -> Unit,
    onPrintSale: ((SaleEntity) -> Unit)? = null
) {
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
    val filtered by remember(viewModel) {
        snapshotFlow { queryState }
            .flatMapLatest { (q, lim) -> viewModel.getSalesHistoryPaged(q, lim) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val searchState by rememberUpdatedState(debouncedSearch)
    val matchingCount by remember(viewModel) {
        snapshotFlow { searchState }
            .flatMapLatest { q -> viewModel.getSalesHistoryMatchingCount(q) }
    }.collectAsStateWithLifecycle(initialValue = 0)

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = { Text("ابحث برقم الفاتورة أو اسم العميل أو الهاتف...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            modifier = Modifier.fillMaxWidth().testTag("sales_history_search_input"),
            singleLine = true,
            shape = RoundedCornerShape(12.dp)
        )

        Spacer(modifier = Modifier.height(10.dp))

        if (filtered.isEmpty()) {
            EmptyState(
                icon = Icons.Default.ReceiptLong,
                title = "لا توجد فواتير مطابقة",
                message = "ابدأ بإنشاء أول فاتورة بيع من نقطة البيع POS"
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(filtered, key = { it.id }, contentType = { "sale" }) { sale ->
                    RecentSaleCard(
                        sale = sale,
                        currency = currency,
                        onClick = { onSelectSale(sale) },
                        onPrintClick = if (onPrintSale != null) {
                            { onPrintSale(sale) }
                        } else null
                    )
                }
                if (filtered.size < matchingCount) {
                    item(key = "load_more_sales") {
                        OutlinedButton(
                            onClick = { limit += 200 },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .testTag("load_more_sales_button")
                        ) {
                            Text("عرض المزيد (${filtered.size} من $matchingCount)")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun InvoiceDetailsDialog(
    sale: SaleEntity,
    settings: StoreSettingsEntity,
    viewModel: MainViewModel,
    isReprint: Boolean = false,
    tenderedAmount: Double? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val canReturnSale = currentUser?.hasPermission(Permissions.SALES_RETURN) == true
    val canViewCost = currentUser?.hasPermission(Permissions.PRODUCTS_VIEW_COST) == true
    var items by remember { mutableStateOf<List<SaleItemEntity>>(emptyList()) }
    var materials by remember { mutableStateOf<List<SaleItemMaterialEntity>>(emptyList()) }
    var showReturnDialog by remember { mutableStateOf(false) }

    LaunchedEffect(sale.id) {
        val details = viewModel.getSaleDetails(sale.id)
        items = details.second
        materials = viewModel.getMaterialsForSale(sale.id)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.92f)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "فاتورة بيع #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)}",
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            when (sale.status) {
                                "RETURNED" -> StatusBadge(text = "مرتجع كلي", color = Color(0xFFD32F2F))
                                "PARTIALLY_RETURNED" -> StatusBadge(text = "مرتجع جزئي", color = Color(0xFFE65100))
                                "VOIDED" -> StatusBadge(text = "ملغاة", color = Color.Gray)
                                else -> StatusBadge(text = "مكتملة", color = Color(0xFF2E7D32))
                            }
                        }
                        Text(
                            text = SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()).format(Date(sale.createdAt)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                if (sale.status == "VOIDED") {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Cancel, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "فاتورة ملغاة - تم استرجاع المخزون وعكس التأثير المالي",
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp
                            )
                        }
                    }
                } else if (sale.status == "RETURNED") {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        color = Color(0xFFFFEBEE),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.AssignmentReturn, contentDescription = null, tint = Color(0xFFD32F2F), modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "تم رد الفاتورة بالكامل (مرتجع كلي) - لا يمكن إرجاعها مرة أخرى",
                                color = Color(0xFFD32F2F),
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp
                            )
                        }
                    }
                } else if (sale.status == "PARTIALLY_RETURNED") {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        color = Color(0xFFFFF3E0),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFE65100), modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "فاتورة بها مرتجع جزئي - يمكن إرجاع باقي الأصناف المتبقية",
                                color = Color(0xFFE65100),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                Divider(modifier = Modifier.padding(vertical = 8.dp))

                // Info Rows
                Text("العميل: ${sale.customerName}", fontWeight = FontWeight.Bold)
                Text("طريقة الدفع: ${sale.paymentMethod} • الكاشير: ${sale.userName}", style = MaterialTheme.typography.bodySmall)
                if (sale.notes.isNotBlank()) {
                    Text("ملاحظة: ${sale.notes}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Items list
                Text("الأصناف والخدمات في الفاتورة:", style = MaterialTheme.typography.labelLarge)
                LazyColumn(modifier = Modifier.weight(1f).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(items, key = { it.id }, contentType = { "sale_item" }) { item ->
                        val itemMats = remember(materials, item.id) { materials.filter { it.saleItemId == item.id } }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(item.productName, fontWeight = FontWeight.SemiBold)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = when (item.itemType) {
                                                "CUSTOM_JOB" -> Color(0xFFE65100).copy(alpha = 0.15f)
                                                ItemType.SERVICE.name -> Color(0xFF673AB7).copy(alpha = 0.15f)
                                                else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                            }
                                        ) {
                                            Text(
                                                text = when (item.itemType) {
                                                    "CUSTOM_JOB" -> "شغل مخصص"
                                                    ItemType.SERVICE.name -> "خدمة"
                                                    else -> "منتج"
                                                },
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = when (item.itemType) {
                                                    "CUSTOM_JOB" -> Color(0xFFE65100)
                                                    ItemType.SERVICE.name -> Color(0xFF673AB7)
                                                    else -> MaterialTheme.colorScheme.primary
                                                },
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = String.format(Locale.US, "%.2f %s", item.subtotal, settings.currencySymbol),
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text("${item.quantity} × ${item.unitPrice}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                                // If raw materials were consumed for this item:
                                if (itemMats.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(6.dp)) {
                                            Text("الخامات المستهلكة للتنفيذ:", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            itemMats.forEach { mat ->
                                                val costSuffix = if (canViewCost) " (تكلفة: %.2f %s)".format(mat.totalCost, settings.currencySymbol) else ""
                                                Text(
                                                    "• ${mat.materialName}: ${mat.quantityConsumed} ${mat.unit}$costSuffix",
                                                    fontSize = 10.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Financial Box
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("المجموع الفرعي:")
                            Text("%.2f %s".format(sale.totalAmount, settings.currencySymbol))
                        }
                        if (sale.discountAmount > 0) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("الخصم:")
                                Text("-%.2f %s".format(sale.discountAmount, settings.currencySymbol))
                            }
                        }
                        if (sale.taxAmount > 0) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("الضريبة:")
                                Text("+%.2f %s".format(sale.taxAmount, settings.currencySymbol))
                            }
                        }
                        Divider(modifier = Modifier.padding(vertical = 4.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("الصافي النهائي:", fontWeight = FontWeight.Bold)
                            Text(String.format(Locale.US, "%.2f %s", sale.finalAmount, settings.currencySymbol), fontWeight = FontWeight.Bold)
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("المدفوع: %.2f | المتبقي: %.2f".format(sale.paidAmount, sale.remainingAmount), style = MaterialTheme.typography.bodySmall)
                        }
                        if (!isReprint && tenderedAmount != null && tenderedAmount > 0.0) {
                            val changeAmount = calculateChangeDue(sale.finalAmount, tenderedAmount).coerceAtLeast(0.0)
                            Spacer(modifier = Modifier.height(6.dp))
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFFE8F5E9),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "المستلم: %.2f %s | الباقي: %.2f %s",
                                        tenderedAmount,
                                        settings.currencySymbol,
                                        changeAmount,
                                        settings.currencySymbol
                                    ),
                                    color = Color(0xFF2E7D32),
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                        .testTag("invoice_tendered_change_summary")
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Actions: Print, Share PDF, Share Image, WhatsApp, Return
                val products by viewModel.products.collectAsStateWithLifecycle()
                val customers by viewModel.customers.collectAsStateWithLifecycle()
                val productsById = remember(products) { products.associateBy { it.id } }
                val customerPhone = remember(customers, sale.customerId) {
                    customers.find { it.id == sale.customerId }?.phone.orEmpty()
                }
                val invoiceDocument = remember(sale, items, settings, customerPhone, productsById, isReprint) {
                    InvoiceDocument.fromSale(
                        sale = sale,
                        items = items,
                        settings = settings,
                        customerPhone = customerPhone,
                        productsById = productsById,
                        isReprint = isReprint
                    )
                }

                val failedPrintState by PrintCoordinator.failedPrintState.collectAsStateWithLifecycle()

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (failedPrintState != null) {
                        FailedPrintRetryBanner(
                            failedState = failedPrintState!!,
                            onDismiss = { PrintCoordinator.dismissFailedPrintState() }
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            onClick = {
                                PrintCoordinator(context, viewModel.customPrinterTransportFactory).print(invoiceDocument, settings) { msg ->
                                    viewModel.showMessage(msg)
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1.25f)
                                .testTag("invoice_print_button")
                        ) {
                            Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (!isReprint) "طباعة الفاتورة" else "طباعة",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        OutlinedButton(
                            onClick = {
                                val pdfFile = PdfInvoiceGenerator.generateInvoicePdf(
                                    context = context,
                                    document = invoiceDocument,
                                    settings = settings
                                )
                                if (pdfFile != null) {
                                    ShareHelper.sharePdfFile(context, pdfFile, "فاتورة #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)}")
                                } else {
                                    viewModel.showMessage("حدث خطأ أثناء إنشاء ملف PDF")
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(0.85f)
                                .testTag("invoice_pdf_button")
                        ) {
                            Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("PDF", fontSize = 12.sp)
                        }

                        OutlinedButton(
                            onClick = {
                                val pngFile = PdfInvoiceGenerator.generateInvoicePng(
                                    context = context,
                                    document = invoiceDocument,
                                    settings = settings
                                )
                                if (pngFile != null) {
                                    ShareHelper.shareImageFile(context, pngFile, "فاتورة #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)}")
                                } else {
                                    viewModel.showMessage("حدث خطأ أثناء إنشاء صورة الفاتورة")
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1.1f)
                                .testTag("invoice_share_image_button")
                        ) {
                            Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("مشاركة كصورة", fontSize = 11.sp)
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = {
                                ShareHelper.shareInvoiceViaWhatsApp(
                                    context = context,
                                    sale = sale,
                                    items = items,
                                    customerPhone = customerPhone.ifBlank { null },
                                    settings = settings
                                )
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = Color(0xFF2E7D32)
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("invoice_whatsapp_button")
                        ) {
                            Icon(Icons.Default.Send, contentDescription = null, modifier = Modifier.size(15.dp), tint = Color(0xFF25D366))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("واتساب", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }

                        if (sale.status != "RETURNED" && sale.status != "VOIDED" && canReturnSale) {
                            FilledTonalButton(
                                onClick = { showReturnDialog = true },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = Color(0xFFFFF3E0),
                                    contentColor = Color(0xFFE65100)
                                )
                            ) {
                                Icon(Icons.Default.AssignmentReturn, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(3.dp))
                                Text("مرتجع", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        } else if (sale.status == "RETURNED") {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFFFFEBEE),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(6.dp)) {
                                    Text("مرتجع كلي", fontSize = 10.sp, color = Color(0xFFD32F2F), fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showReturnDialog) {
        CreateSaleReturnDialog(
            sale = sale,
            items = items,
            viewModel = viewModel,
            currency = settings.currencySymbol,
            onDismiss = { showReturnDialog = false },
            onSuccess = {
                showReturnDialog = false
                onDismiss()
            }
        )
    }
}

@Composable
fun CreateSaleReturnDialog(
    sale: SaleEntity,
    items: List<SaleItemEntity>,
    viewModel: MainViewModel,
    currency: String,
    onDismiss: () -> Unit,
    onSuccess: () -> Unit
) {
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val activeCustomers by viewModel.activeCustomers.collectAsStateWithLifecycle()
    val customer = remember(activeCustomers, sale.customerId) {
        activeCustomers.find { it.id == sale.customerId }
    }
    var selectedAccountId by remember { mutableStateOf(accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id) }
    var reason by remember { mutableStateOf("") }
    var refundMode by remember { mutableStateOf("AUTO") }

    var previouslyReturnedItems by remember { mutableStateOf<List<ReturnItemEntity>>(emptyList()) }
    LaunchedEffect(sale.id) {
        previouslyReturnedItems = viewModel.getReturnedItemsForSale(sale.id)
    }

    val returnQuantities = remember {
        mutableStateMapOf<String, Double>().apply {
            items.forEach { this[it.id] = 0.0 }
        }
    }

    val selectedItemsToReturn by remember {
        derivedStateOf { items.filter { (returnQuantities[it.id] ?: 0.0) > 0.0 } }
    }
    val totalRefund by remember {
        derivedStateOf {
            selectedItemsToReturn.sumOf { item ->
                val qty = returnQuantities[item.id] ?: 0.0
                qty * item.unitPrice
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.85f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("عمل مرتجع للفاتورة #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)}", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                        Text("حدد الكميات المراد إرجاعها للمخزون ورد قيمتها", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = null) }
                }

                if (sale.remainingAmount > 0) {
                    Surface(
                        color = Color(0xFFFFF3E0),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFE65100), modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "الفاتورة عليها متبقي قدره ${String.format(Locale.US, "%.2f %s", sale.remainingAmount, currency)}. سيتم خصم المرتجع أولاً لتخفيض مديونية العميل بدون كسر رصيده أو سحب كاش غير مدفوع.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFE65100)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(items, key = { it.id }, contentType = { "sale_item" }) { item ->
                        val returnedSoFar = previouslyReturnedItems.filter { it.productId == item.productId }.sumOf { it.quantity }
                        val remainingToReturn = (item.quantity - returnedSoFar).coerceAtLeast(0.0)
                        val currentReturnQty = returnQuantities[item.id] ?: 0.0
                        val isSelected = currentReturnQty > 0.0
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (remainingToReturn <= 0.0) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
                                else if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            )
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(item.productName, fontWeight = FontWeight.Bold)
                                        if (remainingToReturn <= 0.0) {
                                            Text(
                                                text = "تم إرجاع كامل الكمية سابقاً (${item.quantity} من ${item.quantity})",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color(0xFFD32F2F)
                                            )
                                        } else {
                                            Text(
                                                text = "الكمية بالفاتورة: ${item.quantity} • المتاح للإرجاع: $remainingToReturn • سعر الوحدة: ${item.unitPrice} $currency",
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    if (remainingToReturn > 0.0) {
                                        UnifiedQuantityStepper(
                                            quantity = currentReturnQty,
                                            onQuantityChange = { newQ ->
                                                returnQuantities[item.id] = newQ.coerceIn(0.0, remainingToReturn)
                                            },
                                            unit = "قطعة",
                                            title = "كمية المرتجع: ${item.productName}",
                                            allowDecimals = false,
                                            minQuantity = 0.0,
                                            maxStock = remainingToReturn,
                                            allowExceedStock = false,
                                            canDeleteWhenMin = false
                                        )
                                    }
                                }
                                if (currentReturnQty > 0.0) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "المبلغ المردود: %.2f %s".format(currentReturnQty * item.unitPrice, currency),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }

                    item {
                        Spacer(modifier = Modifier.height(6.dp))
                        OutlinedTextField(
                            value = reason,
                            onValueChange = { reason = it },
                            label = { Text("سبب المرتجع أو ملاحظة (اختياري)") },
                            placeholder = { Text("مثال: عيب مصنعي أو استبدال") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }

                    if (accounts.isNotEmpty()) {
                        item {
                            Text("خزينة / حساب رد المبلغ النقدي:", style = MaterialTheme.typography.labelMedium)
                            Spacer(modifier = Modifier.height(4.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(accounts, key = { it.id }, contentType = { "account" }) { acc ->
                                    FilterChip(
                                        selected = selectedAccountId == acc.id,
                                        onClick = { selectedAccountId = acc.id },
                                        label = { Text(acc.name) }
                                    )
                                }
                            }
                        }
                    }

                    // Customer account and refund strategy selector
                    if (customer != null) {
                        item {
                            Spacer(modifier = Modifier.height(6.dp))
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        text = "العميل: ${customer.name}",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    val balanceText = when {
                                        customer.balance > 0.001 -> "عليه مديونية حالية: %.2f %s".format(customer.balance, currency)
                                        customer.balance < -0.001 -> "له رصيد دائن حالي: %.2f %s".format(-customer.balance, currency)
                                        else -> "حسابه مسدد وخالص (0.00 %s)".format(currency)
                                    }
                                    val balanceColor = when {
                                        customer.balance > 0.001 -> Color.Red
                                        customer.balance < -0.001 -> Color(0xFF0288D1)
                                        else -> Color(0xFF2E7D32)
                                    }
                                    Text(
                                        text = "رصيد العميل الحالي في النظام: $balanceText",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = balanceColor
                                    )

                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text("طريقة معالجة المرتجع:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    Spacer(modifier = Modifier.height(4.dp))

                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        FilterChip(
                                            selected = refundMode == "CASH",
                                            onClick = { refundMode = "CASH" },
                                            label = { Text("رد نقدي للعميل", fontSize = 11.sp) }
                                        )
                                        if (customer.balance > 0.001) {
                                            FilterChip(
                                                selected = refundMode == "DEBT_OFFSET",
                                                onClick = { refundMode = "DEBT_OFFSET" },
                                                label = { Text("خصم من المديونية", fontSize = 11.sp) }
                                            )
                                        }
                                        FilterChip(
                                            selected = refundMode == "CUSTOMER_CREDIT",
                                            onClick = { refundMode = "CUSTOMER_CREDIT" },
                                            label = { Text("رصيد دائن للعميل", fontSize = 11.sp) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Divider()
                Spacer(modifier = Modifier.height(8.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("إجمالي المبلغ المسترجع:", fontWeight = FontWeight.Bold)
                    Text("%.2f %s".format(totalRefund, currency), fontWeight = FontWeight.Bold, color = Color(0xFFE65100))
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = {
                            val itemsToReturn = selectedItemsToReturn.map { item ->
                                val qty = returnQuantities[item.id] ?: 0.0
                                ReturnItemEntity(
                                    returnId = "",
                                    productId = item.productId,
                                    productName = item.productName,
                                    quantity = qty,
                                    unitPrice = item.unitPrice,
                                    subtotal = qty * item.unitPrice
                                )
                            }
                            viewModel.returnSale(sale.id, itemsToReturn, reason.ifBlank { "طلب العميل" }, selectedAccountId, refundMode) {
                                onSuccess()
                            }
                        },
                        enabled = totalRefund > 0,
                        modifier = Modifier.weight(1.5f),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE65100))
                    ) {
                        Text("تأكيد المرتجع")
                    }
                }
            }
        }
    }
}

@Composable
fun RecentSaleCard(
    sale: SaleEntity,
    currency: String,
    onClick: () -> Unit,
    onPrintClick: (() -> Unit)? = null
) {
    val df = remember { SimpleDateFormat("hh:mm a - yyyy/MM/dd", Locale.getDefault()) }
    Card(
        modifier = Modifier.fillMaxWidth().clickable { onClick() },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier.padding(14.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val isVoided = sale.status == "VOIDED"
                val isPaid = sale.remainingAmount <= 0.001
                val isPartial = sale.paidAmount > 0 && sale.remainingAmount > 0.001
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("فاتورة #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.width(8.dp))
                    if (isVoided) {
                        StatusBadge(
                            text = "ملغاة",
                            color = Color.Gray
                        )
                    } else if (sale.status == "RETURNED") {
                        StatusBadge(
                            text = "مرتجع كلي",
                            color = Color(0xFFD32F2F)
                        )
                    } else if (sale.status == "PARTIALLY_RETURNED") {
                        StatusBadge(
                            text = "مرتجع جزئي",
                            color = Color(0xFFE65100)
                        )
                    } else {
                        StatusBadge(
                            text = if (isPaid) "مدفوعة" else if (isPartial) "مدفوع جزئي" else "آجل",
                            color = if (isPaid) Color(0xFF2E7D32) else if (isPartial) Color(0xFFED6C02) else Color(0xFFD32F2F)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("العميل: ${sale.customerName} • ${sale.paymentMethod}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(df.format(Date(sale.createdAt)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = String.format(Locale.US, "%.2f %s", sale.finalAmount, currency),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (sale.remainingAmount > 0.001) {
                        Text(
                            text = "متبقي: ${String.format(Locale.US, "%.2f", sale.remainingAmount)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.Red
                        )
                    }
                }
                if (onPrintClick != null) {
                    Spacer(modifier = Modifier.width(6.dp))
                    IconButton(
                        onClick = onPrintClick,
                        modifier = Modifier.testTag("history_print_sale_${sale.id}")
                    ) {
                        Icon(
                            Icons.Default.Print,
                            contentDescription = "طباعة الفاتورة",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

fun filterPosProducts(
    products: List<ProductEntity>,
    searchQuery: String,
    selectedCategoryId: String?,
    selectedTypeFilter: String
): List<ProductEntity> {
    val hasQuery = searchQuery.isNotBlank()
    return products.filter { p ->
        val matchType = when (selectedTypeFilter) {
            "PRODUCT" -> p.itemType == ItemType.PRODUCT.name
            "SERVICE" -> p.itemType == ItemType.SERVICE.name
            else -> p.itemType != ItemType.MATERIAL.name
        }
        val matchesCategory = selectedCategoryId == null || p.categoryId == selectedCategoryId
        val matchesQuery = !hasQuery ||
                p.name.contains(searchQuery, ignoreCase = true) ||
                p.barcode.contains(searchQuery, ignoreCase = true) ||
                p.sku.contains(searchQuery, ignoreCase = true)
        matchType && matchesCategory && matchesQuery && p.isActive
    }
}


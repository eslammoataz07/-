package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.*
import com.example.ui.MainViewModel
import com.example.ui.ResumeMode
import com.example.ui.ResumeResult
import com.example.ui.components.BarcodeScannerDialog
import com.example.ui.components.EmptyState
import com.example.ui.components.QuantityInputDialog
import com.example.ui.components.WidthClass
import com.example.ui.components.rememberWidthClass
import com.example.util.invoice.InvoiceDocument
import com.example.util.invoice.PrintCoordinator
import com.example.util.scan.PosPrefs
import com.example.util.scan.ProductScanLookupResult
import com.example.util.scan.ScanBurstDetector
import com.example.util.scan.cleanScannedCode
import com.example.util.scan.rememberScanFeedback
import com.example.util.scan.resolveProductByCode
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PosScreen(
    viewModel: MainViewModel,
    initialSelectedSale: SaleEntity? = null,
    onClearSelectedSale: () -> Unit = {}
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0: POS, 1: History
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedCategoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedTypeFilter by rememberSaveable { mutableStateOf("ALL") } // ALL, PRODUCT, SERVICE
    var showCartDialog by rememberSaveable { mutableStateOf(false) }
    var showCustomJobDialog by rememberSaveable { mutableStateOf(false) }
    var viewingSale by remember { mutableStateOf<SaleEntity?>(initialSelectedSale) }
    var viewingSaleIsReprint by rememberSaveable { mutableStateOf(true) }
    var lastCheckoutTenderedAmount by rememberSaveable { mutableStateOf<Double?>(null) }
    var showBarcodeScanner by rememberSaveable { mutableStateOf(false) }
    var productForDirectQty by remember { mutableStateOf<ProductEntity?>(null) }
    var showHeldSalesDialog by rememberSaveable { mutableStateOf(false) }
    var pendingResumeHeldSaleId by rememberSaveable { mutableStateOf<String?>(null) }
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
        viewModel.refreshHeldSalesAsync()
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
    val showThumbsInPos by viewModel.showThumbsInPos.collectAsStateWithLifecycle()
    val productThumbMap by viewModel.productThumbMap.collectAsStateWithLifecycle()
    val mediaEnabled = settings?.mediaEnabled == true
    val currency = settings?.currencySymbol ?: "ج.م"

    LaunchedEffect(customers) {
        viewModel.refreshHeldSalesAsync()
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

    val reservedStockMap by viewModel.reservedStockMap.collectAsStateWithLifecycle()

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

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            PosSyncStatusIndicator(viewModel = viewModel)
        }

        val failedPrintState by PrintCoordinator.failedPrintState.collectAsStateWithLifecycle()
        ThermalPrintingProgressBanner(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        if (failedPrintState != null) {
            FailedPrintRetryBanner(
                failedState = failedPrintState!!,
                onDismiss = { PrintCoordinator.dismissFailedPrintState() },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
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
                                val reservedQty = reservedStockMap[product.id] ?: 0.0
                                PosProductCard(
                                    product = product,
                                    currency = currency,
                                    inCartQuantity = inCart,
                                    reservedQuantity = reservedQty,
                                    dimens = dimens,
                                    cashierMode = cashierMode,
                                    thumbHash = if (mediaEnabled && showThumbsInPos) productThumbMap[product.id] else null,
                                    mediaStorage = if (mediaEnabled && showThumbsInPos) viewModel.mediaStorage else null,
                                    showLegacyImage = showThumbsInPos,
                                    onAddToCart = { viewModel.addToCart(product) },
                                    onEditQuantity = { productForDirectQty = product }
                                )
                            }
                        }
                    }

                    // Bottom Cart Summary Bar (Hidden in EXPANDED since PosCartPanel is permanently visible alongside)
                    if (!isExpanded) {
                        val cartTotal = remember(cart) { com.example.util.sumMoney(cart.map { it.subtotal }) }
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
                        val paymentLines = viewModel.getSalePaymentBreakdown(saleToPrint.id).map {
                            com.example.util.invoice.InvoicePaymentLine(
                                method = it.method,
                                accountName = it.accountName,
                                amount = it.amount
                            )
                        }
                        val custPhone = customers.find { it.id == saleToPrint.customerId }?.phone.orEmpty()
                        val doc = InvoiceDocument.fromSale(
                            sale = saleToPrint,
                            items = details.second,
                            settings = effectiveSettings,
                            customerPhone = custPhone,
                            productsById = productsById,
                            isReprint = true,
                            paymentLines = paymentLines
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
                viewModel.showMessage("✓ تمت إضافة: ${foundProduct.name} (الكمية: ${com.example.util.UnitPolicy.formatQty(updatedQty)})")
            },
            onBarcodeScanned = { scannedCode ->
                val match = products.find { it.barcode.equals(scannedCode, ignoreCase = true) || it.sku.equals(scannedCode, ignoreCase = true) }
                if (match != null) {
                    viewModel.addToCart(match)
                    val currentCart = viewModel.cart.value
                    val itemInCart = currentCart.find { it.product.id == match.id }
                    val updatedQty = itemInCart?.quantity ?: 1.0
                    viewModel.showMessage("✓ تمت إضافة: ${match.name} (الكمية: ${com.example.util.UnitPolicy.formatQty(updatedQty)})")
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
        val allowDec = prod.allowDecimalQty
        val isService = prod.itemType == ItemType.SERVICE.name
        val maxStock = if (!isService) prod.currentStock else null

        QuantityInputDialog(
            currentQuantity = currentQty,
            title = "كمية: ${prod.name}",
            unit = prod.unit,
            allowDecimals = allowDec,
            minQuantity = if (allowDec) 0.001 else 1.0,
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
    reservedQuantity: Double = 0.0,
    dimens: PosDimens = PosDimens.Normal,
    cashierMode: Boolean = false,
    thumbHash: String? = null,
    mediaStorage: com.example.util.media.MediaStorage? = null,
    showLegacyImage: Boolean = true,
    onAddToCart: () -> Unit,
    onEditQuantity: () -> Unit
) {
    val isService = product.itemType == ItemType.SERVICE.name
    val hasReserved = !isService && reservedQuantity > 0.001
    val availableStock = if (isService) 0.0 else (product.currentStock - reservedQuantity)
    val isLow = !isService && availableStock <= product.minStock
    val isOut = !isService && availableStock <= 0
    val showStockPill = !cashierMode || (!isService && (isOut || isLow || hasReserved))

    fun fmtStock(v: Double): String = com.example.util.UnitPolicy.formatQty(v)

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
                // Stock pill or service tag (in Cashier mode, only show when out, low, or reserved)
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
                                hasReserved -> "متاح ${fmtStock(availableStock)} (محجوز ${fmtStock(reservedQuantity)})"
                                isOut -> "نفد"
                                else -> "${com.example.util.UnitPolicy.formatQty(product.currentStock)} ${product.unit}"
                            },
                            color = when {
                                isService -> Color(0xFF673AB7)
                                isOut -> Color.Red
                                isLow -> Color(0xFFED6C02)
                                else -> Color(0xFF2E7D32)
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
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

            Spacer(modifier = Modifier.height(6.dp))

            val hasMediaThumb = !thumbHash.isNullOrBlank() && mediaStorage != null
            val hasLegacyImage = !hasMediaThumb && showLegacyImage && !product.imageUri.isNullOrBlank()
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (hasMediaThumb) {
                    com.example.ui.components.MediaLocalThumbBox(
                        thumbHash = thumbHash,
                        storage = mediaStorage!!,
                        contentDescriptionText = product.name,
                        size = if (cashierMode) 40.dp else 44.dp,
                        cornerRadius = 8.dp
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Image,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                } else if (hasLegacyImage) {
                    val context = LocalContext.current
                    val imageRequest = remember(context, product.imageUri) {
                        coil.request.ImageRequest.Builder(context)
                            .data(product.imageUri)
                            .size(coil.size.Size(96, 96))
                            .precision(coil.size.Precision.INEXACT)
                            .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                            .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                            .crossfade(false)
                            .build()
                    }
                    coil.compose.AsyncImage(
                        model = imageRequest,
                        contentDescription = product.name,
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier
                            .size(if (cashierMode) 40.dp else 44.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = product.name,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = dimens.productNameMaxLines,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(modifier = Modifier.height(2.dp))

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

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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.AccountEntity
import com.example.data.model.ProductEntity
import com.example.data.model.PurchaseEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SupplierEntity
import com.example.ui.MainViewModel
import com.example.ui.PurchaseCartItem
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.components.BarcodeScannerDialog
import com.example.ui.components.EmptyState
import com.example.ui.components.UnifiedQuantityStepper
import com.example.ui.components.dialogMaxWidth
import com.example.util.PdfInvoiceGenerator
import com.example.util.ShareHelper
import com.example.util.invoice.InvoiceDocument
import com.example.util.invoice.PrintCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalCoroutinesApi::class)
@Composable
fun PurchasesScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(0) }
    val totalPurchasesCount by viewModel.totalPurchasesCount.collectAsStateWithLifecycle()
    val products by viewModel.products.collectAsStateWithLifecycle()
    val suppliers by viewModel.suppliers.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val purchaseCart by viewModel.purchaseCart.collectAsStateWithLifecycle()
    val selectedSupplier by viewModel.selectedSupplier.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val purchaseDocCounts by viewModel.purchaseDocCounts.collectAsStateWithLifecycle()
    val showThumbsInPos by viewModel.showThumbsInPos.collectAsStateWithLifecycle()
    val productThumbMap by viewModel.productThumbMap.collectAsStateWithLifecycle()
    val mediaEnabled = settings?.mediaEnabled == true
    val currency = settings?.currencySymbol ?: "ج.م"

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
    val purchases by remember(viewModel) {
        snapshotFlow { queryState }
            .flatMapLatest { (q, lim) -> viewModel.getPurchasesHistoryPaged(q, lim) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val searchState by rememberUpdatedState(debouncedSearch)
    val matchingCount by remember(viewModel) {
        snapshotFlow { searchState }
            .flatMapLatest { q -> viewModel.getPurchasesHistoryMatchingCount(q) }
    }.collectAsStateWithLifecycle(initialValue = 0)

    var showProductPicker by remember { mutableStateOf(false) }
    var showSupplierPicker by remember { mutableStateOf(false) }
    var showBarcodeScanner by remember { mutableStateOf(false) }
    var viewingPurchase by remember { mutableStateOf<PurchaseEntity?>(null) }
    var returningPurchase by remember { mutableStateOf<PurchaseEntity?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("إدارة المشتريات والتوريدات", fontWeight = FontWeight.Bold) },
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
                .testTag("purchases_screen")
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("فاتورة شراء جديدة") },
                    icon = { Icon(Icons.Default.AddShoppingCart, contentDescription = null) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("سجل المشتريات ($totalPurchasesCount)") },
                    icon = { Icon(Icons.Default.History, contentDescription = null) }
                )
            }

            if (selectedTab == 0) {
                // New Purchase Form
                NewPurchaseForm(
                    viewModel = viewModel,
                    products = products,
                    suppliers = suppliers,
                    accounts = accounts,
                    purchaseCart = purchaseCart,
                    selectedSupplier = selectedSupplier,
                    currency = currency,
                    onOpenProductPicker = { showProductPicker = true },
                    onOpenSupplierPicker = { showSupplierPicker = true },
                    onOpenBarcodeScanner = { showBarcodeScanner = true },
                    onSuccess = { selectedTab = 1 }
                )
            } else {
                // Purchases History List
                Column(modifier = Modifier.fillMaxSize()) {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        placeholder = { Text("ابحث برقم الفاتورة أو اسم المورد أو الهاتف...") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .testTag("purchases_search_input"),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp)
                    )

                    if (purchases.isEmpty()) {
                        EmptyState(
                            icon = Icons.Default.ShoppingBag,
                            title = "لا توجد فواتير شراء",
                            message = "قم بإنشاء أول فاتورة شراء لتسجيل التوريدات وتزويد المخزون"
                        )
                    } else {
                        val effectiveSettings = settings ?: StoreSettingsEntity()
                        val productsById = remember(products) { products.associateBy { it.id } }
                        val canManagePurchases = currentUser?.hasPermission(com.example.data.model.Permissions.PURCHASES_MANAGE) == true
                        LazyColumn(
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(purchases, key = { it.id }, contentType = { "purchase" }) { purchase ->
                                PurchaseHistoryCard(
                                    purchase = purchase,
                                    currency = currency,
                                    docCount = purchaseDocCounts[purchase.id] ?: 0,
                                    onClick = { viewingPurchase = purchase },
                                    onReturnClick = if (canManagePurchases && purchase.status != "VOIDED") {
                                        { returningPurchase = purchase }
                                    } else null,
                                    onPrintClick = {
                                        scope.launch {
                                            val details = viewModel.getPurchaseDetails(purchase.id)
                                            val supPhone = suppliers.find { it.id == purchase.supplierId }?.phone.orEmpty()
                                            val doc = InvoiceDocument.fromPurchase(
                                                purchase = purchase,
                                                items = details.second,
                                                settings = effectiveSettings,
                                                supplierPhone = supPhone,
                                                userName = currentUser?.fullName.orEmpty(),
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
                            if (purchases.size < matchingCount) {
                                item(key = "load_more_purchases") {
                                    OutlinedButton(
                                        onClick = { limit += 200 },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp)
                                            .testTag("load_more_purchases_button")
                                    ) {
                                        Text("عرض المزيد (${purchases.size} من $matchingCount)")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Purchase Details & Void Dialog
    viewingPurchase?.let { p ->
        PurchaseDetailsDialog(
            purchase = p,
            currency = currency,
            viewModel = viewModel,
            onReturnRequested = { returningPurchase = p },
            onDismiss = { viewingPurchase = null }
        )
    }

    returningPurchase?.let { p ->
        CreatePurchaseReturnDialog(
            purchase = p,
            viewModel = viewModel,
            currency = currency,
            onDismiss = { returningPurchase = null },
            onSuccess = {
                returningPurchase = null
                viewingPurchase = null
            }
        )
    }

    // Barcode Scanner for Purchases
    if (showBarcodeScanner) {
        BarcodeScannerDialog(
            products = products,
            onProductFound = { foundProduct ->
                if (foundProduct.itemType != com.example.data.model.ItemType.SERVICE.name) {
                    viewModel.addToPurchaseCart(foundProduct)
                    viewModel.showMessage("✓ تمت إضافة: ${foundProduct.name} لفاتورة الشراء")
                } else {
                    viewModel.showMessage("الخدمات ليس لها مخزون للشراء")
                }
            },
            onBarcodeScanned = { code ->
                val match = products.find { it.barcode.equals(code, ignoreCase = true) || it.sku.equals(code, ignoreCase = true) }
                if (match != null && match.itemType != com.example.data.model.ItemType.SERVICE.name) {
                    viewModel.addToPurchaseCart(match)
                    viewModel.showMessage("✓ تمت إضافة: ${match.name} لفاتورة الشراء")
                } else if (match != null) {
                    viewModel.showMessage("الخدمات ليس لها مخزون للشراء")
                } else {
                    viewModel.showMessage("لا يوجد صنف مسجل بهذا الباركود ($code)")
                }
            },
            onDismiss = { showBarcodeScanner = false }
        )
    }

    // Pickers
    if (showProductPicker) {
        ProductPickerForPurchaseDialog(
            products = products,
            productThumbMap = if (mediaEnabled && showThumbsInPos) productThumbMap else emptyMap(),
            mediaStorage = if (mediaEnabled && showThumbsInPos) viewModel.mediaStorage else null,
            onSelect = {
                viewModel.addToPurchaseCart(it)
                showProductPicker = false
            },
            onDismiss = { showProductPicker = false }
        )
    }

    if (showSupplierPicker) {
        SupplierPickerDialog(
            suppliers = suppliers,
            onSelect = {
                viewModel.selectSupplier(it)
                showSupplierPicker = false
            },
            onDismiss = { showSupplierPicker = false }
        )
    }
}

@Composable
fun NewPurchaseForm(
    viewModel: MainViewModel,
    products: List<ProductEntity>,
    suppliers: List<SupplierEntity>,
    accounts: List<AccountEntity>,
    purchaseCart: List<PurchaseCartItem>,
    selectedSupplier: SupplierEntity?,
    currency: String,
    onOpenProductPicker: () -> Unit,
    onOpenSupplierPicker: () -> Unit,
    onOpenBarcodeScanner: () -> Unit,
    onSuccess: () -> Unit
) {
    val subtotal = remember(purchaseCart) { com.example.util.sumMoney(purchaseCart.map { it.subtotal }) }
    val isCheckoutInProgress by viewModel.isPurchaseCheckoutInProgress.collectAsStateWithLifecycle()
    var paidAmountInput by remember { mutableStateOf(if (subtotal > 0) String.format(Locale.US, "%.2f", subtotal) else "") }
    var selectedAccountId by remember { mutableStateOf(accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id) }
    var paymentMethod by remember { mutableStateOf("نقدي") }
    var notes by remember { mutableStateOf("") }
    var showNegativeTreasuryConfirm by remember { mutableStateOf(false) }
    var itemForPriceEdit by remember { mutableStateOf<PurchaseCartItem?>(null) }

    LaunchedEffect(subtotal) {
        paidAmountInput = String.format(Locale.US, "%.2f", subtotal)
    }

    val parsedPaidAmount = com.example.util.UnitPolicy.parseStrictPaymentAmountOrNull(paidAmountInput)
    val paidAmountError: String? = if (purchaseCart.isNotEmpty()) {
        when {
            paidAmountInput.isBlank() -> "يرجى إدخال المبلغ المدفوع"
            parsedPaidAmount == null -> "صيغة المبلغ المدفوع غير صالحة (بدون فواصل آلاف مثل 1,000)"
            else -> null
        }
    } else {
        null
    }
    val paidAmount = parsedPaidAmount ?: 0.0
    val remaining = com.example.util.round2((subtotal - paidAmount).coerceAtLeast(0.0))
    val selectedAccount = remember(accounts, selectedAccountId) {
        accounts.firstOrNull { it.id == selectedAccountId }
    }
    val projectedAccountBalance = remember(selectedAccount, paidAmount) {
        if (selectedAccount != null) com.example.util.round2(selectedAccount.balance - paidAmount) else 0.0
    }
    val wouldTurnTreasuryNegative = parsedPaidAmount != null && paidAmount > 0.005 && selectedAccount != null && projectedAccountBalance < -0.005

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        // Supplier Selector Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenSupplierPicker() }
        ) {
            Row(
                modifier = Modifier.padding(14.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.LocalShipping, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text("المورد:", style = MaterialTheme.typography.labelSmall)
                        Text(selectedSupplier?.name ?: "مورد عام (نقدي)", fontWeight = FontWeight.Bold)
                    }
                }
                Text("تغيير المورد", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Add Products & Barcode Scanner Actions Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onOpenProductPicker,
                modifier = Modifier.weight(1f).testTag("add_item_to_purchase_button")
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(6.dp))
                Text("إضافة أصناف للفاتورة")
            }
            IconButton(
                onClick = onOpenBarcodeScanner,
                modifier = Modifier
                    .size(48.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp))
                    .testTag("purchase_barcode_scanner_button")
            ) {
                Icon(Icons.Default.QrCodeScanner, contentDescription = "مسح باركود", tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Items in Purchase Cart with UnifiedQuantityStepper (- [ qty ] +)
        if (purchaseCart.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("لم يتم اختيار أي أصناف بعد", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(purchaseCart, key = { it.product.id }, contentType = { "purchase_cart_item" }) { item ->
                    val isMaterial = item.product.itemType == com.example.data.model.ItemType.MATERIAL.name
                    val allowDecimals = item.product.allowDecimalQty

                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp).fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(item.product.name, fontWeight = FontWeight.Bold)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = if (isMaterial) androidx.compose.ui.graphics.Color(0xFFE65100).copy(alpha = 0.15f)
                                        else MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                    ) {
                                        Text(
                                            text = if (isMaterial) "خامة" else "منتج",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isMaterial) androidx.compose.ui.graphics.Color(0xFFE65100) else MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                val lastBuyPrice = com.example.util.round2(item.product.buyPrice)
                                val isAboveSellPrice = item.product.sellPrice > 0.0 && item.unitBuyPrice > item.product.sellPrice + 0.005
                                Spacer(modifier = Modifier.height(4.dp))
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .clickable { itemForPriceEdit = item }
                                        .testTag("purchase_item_price_button_${item.product.id}")
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "سعر الشراء: ${PurchaseCartItem.formatUnitPrice(item.unitBuyPrice)} $currency • الإجمالي: ${String.format(Locale.US, "%.2f", item.subtotal)} $currency",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Icon(
                                            imageVector = Icons.Default.Edit,
                                            contentDescription = "تعديل سعر الشراء",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                    if (lastBuyPrice > 0.0) {
                                        Text(
                                            text = "آخر سعر شراء: ${String.format(Locale.US, "%.2f", lastBuyPrice)} $currency",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.testTag("purchase_item_last_price_${item.product.id}")
                                        )
                                    }
                                    if (isAboveSellPrice) {
                                        Text(
                                            text = "تنبيه: سعر الشراء أعلى من سعر البيع (${String.format(Locale.US, "%.2f", item.product.sellPrice)} $currency)",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.testTag("purchase_item_above_sell_warning_${item.product.id}")
                                        )
                                    }
                                }
                            }

                            UnifiedQuantityStepper(
                                quantity = item.quantity,
                                onQuantityChange = { newQty ->
                                    viewModel.updatePurchaseCartItem(item.product.id, newQty, item.unitBuyPrice)
                                },
                                unit = item.product.unit,
                                title = "كمية الشراء: ${item.product.name}",
                                allowDecimals = allowDecimals,
                                minQuantity = if (allowDecimals) 0.001 else 1.0,
                                canDeleteWhenMin = true,
                                onDelete = { viewModel.updatePurchaseCartItem(item.product.id, 0.0, 0.0) }
                            )
                        }
                    }
                }
            }
        }

        Divider(modifier = Modifier.padding(vertical = 8.dp))

        // Total & Payment
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("إجمالي الفاتورة:", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
            Text(String.format(Locale.US, "%.2f %s", subtotal, currency), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = MaterialTheme.colorScheme.primary)
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = paidAmountInput,
                onValueChange = { paidAmountInput = it },
                label = { Text("المدفوع نقداً") },
                isError = paidAmountError != null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f).testTag("purchase_paid_amount_input"),
                singleLine = true
            )
            OutlinedTextField(
                value = if (parsedPaidAmount != null) String.format(Locale.US, "%.2f", remaining) else "-",
                onValueChange = {},
                readOnly = true,
                label = { Text("المتبقي (آجل للمورد)") },
                modifier = Modifier.weight(1f)
            )
        }

        val purchaseValidationError = when {
            purchaseCart.isEmpty() -> null
            paidAmountError != null -> paidAmountError
            paidAmount < 0.0 -> "المبلغ المدفوع لا يمكن أن يكون سالباً"
            paidAmount > subtotal + 0.005 -> "المبلغ المدفوع أكبر من إجمالي فاتورة الشراء"
            paidAmount > 0.0 && selectedAccountId.isNullOrBlank() -> "يرجى اختيار الخزينة أو الحساب لسداد الدفعة"
            remaining > 0.0 && selectedSupplier == null -> "الشراء بالآجل يتطلب تحديد مورد مسجل"
            else -> null
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (purchaseValidationError != null) {
                Text(
                    text = purchaseValidationError,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f).testTag("purchase_validation_error")
                )
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
            TextButton(
                onClick = {
                    paidAmountInput = String.format(Locale.US, "%.2f", subtotal)
                },
                enabled = purchaseCart.isNotEmpty(),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("purchase_full_pay_button")
            ) {
                Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("دفع كامل", fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }

        if (purchaseValidationError == null && wouldTurnTreasuryNegative && selectedAccount != null) {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth().testTag("purchase_negative_balance_warning")
            ) {
                Text(
                    text = "تنبيه: رصيد «${selectedAccount.name}» الحالي (${String.format(Locale.US, "%.2f", selectedAccount.balance)} $currency) أقل من المدفوع وسيصبح سالباً (${String.format(Locale.US, "%.2f", projectedAccountBalance)} $currency).",
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Button(
            onClick = {
                if (purchaseCart.isEmpty() || parsedPaidAmount == null) return@Button
                if (wouldTurnTreasuryNegative) {
                    showNegativeTreasuryConfirm = true
                } else {
                    viewModel.checkoutPurchase(
                        paidAmount = paidAmount,
                        paymentMethod = paymentMethod,
                        accountId = selectedAccountId,
                        notes = notes,
                        onSuccess = onSuccess
                    )
                }
            },
            enabled = purchaseCart.isNotEmpty() && purchaseValidationError == null && !isCheckoutInProgress,
            modifier = Modifier.fillMaxWidth().testTag("confirm_purchase_button")
        ) {
            if (isCheckoutInProgress) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("جاري حفظ الفاتورة...")
            } else {
                Icon(Icons.Default.Save, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("حفظ فاتورة الشراء وتحديث المخزون")
            }
        }
    }

    if (showNegativeTreasuryConfirm && selectedAccount != null) {
        AlertDialog(
            onDismissRequest = { showNegativeTreasuryConfirm = false },
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("تحذير: السحب سيجعل رصيد الحساب سالباً", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "رصيد «${selectedAccount.name}» الحالي (${String.format(Locale.US, "%.2f", selectedAccount.balance)} $currency) أقل من المبلغ المدفوع (${String.format(Locale.US, "%.2f", paidAmount)} $currency)، وسيصبح الرصيد ${String.format(Locale.US, "%.2f", projectedAccountBalance)} $currency.\n\nهل تريد المتابعة وتسجيل العملية؟"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isCheckoutInProgress) return@Button
                        showNegativeTreasuryConfirm = false
                        viewModel.checkoutPurchase(
                            paidAmount = paidAmount,
                            paymentMethod = paymentMethod,
                            accountId = selectedAccountId,
                            notes = notes,
                            onSuccess = onSuccess
                        )
                    },
                    enabled = !isCheckoutInProgress,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("متابعة وتسجيل السحب")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showNegativeTreasuryConfirm = false }) {
                    Text("تراجع")
                }
            }
        )
    }

    itemForPriceEdit?.let { editingItem ->
        EditPurchaseItemPriceDialog(
            item = editingItem,
            currency = currency,
            onDismiss = { itemForPriceEdit = null },
            onConfirm = { newUnitBuyPrice ->
                viewModel.updatePurchaseCartItem(editingItem.product.id, editingItem.quantity, newUnitBuyPrice)
                itemForPriceEdit = null
            }
        )
    }
}

@Composable
fun EditPurchaseItemPriceDialog(
    item: PurchaseCartItem,
    currency: String,
    onDismiss: () -> Unit,
    onConfirm: (newUnitBuyPrice: Double) -> Unit
) {
    var editByTotal by remember(item.product.id) { mutableStateOf(false) }
    var valueInput by remember(item.product.id) {
        mutableStateOf(PurchaseCartItem.formatUnitPrice(item.unitBuyPrice))
    }

    val parsedInput = com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(
        normalizeArabicDigits(valueInput)
    )
    val resolvedUnitPrice = when {
        parsedInput == null -> null
        editByTotal -> PurchaseCartItem.deriveUnitBuyPriceFromTotal(parsedInput, item.quantity)
        else -> if (parsedInput == 0.0) 0.0 else parsedInput
    }
    val previewLineSubtotal = resolvedUnitPrice?.let {
        com.example.util.calcLineGross(it, item.quantity)
    }
    val inputError = when {
        valueInput.isBlank() -> "يرجى إدخال السعر"
        parsedInput == null -> "صيغة المبلغ غير صالحة"
        resolvedUnitPrice == null -> "تعذر حساب سعر الوحدة"
        else -> null
    }
    val isAboveSellPrice = resolvedUnitPrice != null &&
        item.product.sellPrice > 0.0 &&
        resolvedUnitPrice > item.product.sellPrice + 0.005

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("purchase_price_edit_dialog"),
        title = {
            Text(
                text = "تعديل سعر الشراء: ${item.product.name}",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "الكمية: ${com.example.util.UnitPolicy.formatQty(item.quantity)} ${item.product.unit} • آخر سعر شراء: ${String.format(Locale.US, "%.2f", com.example.util.round2(item.product.buyPrice))} $currency",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (item.product.sellPrice > 0.0) {
                    Text(
                        text = "سعر البيع الحالي: ${String.format(Locale.US, "%.2f", com.example.util.round2(item.product.sellPrice))} $currency",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !editByTotal,
                        onClick = {
                            if (editByTotal) {
                                editByTotal = false
                                valueInput = PurchaseCartItem.formatUnitPrice(resolvedUnitPrice ?: item.unitBuyPrice)
                            }
                        },
                        label = { Text("سعر الوحدة") },
                        modifier = Modifier.testTag("purchase_price_mode_unit")
                    )
                    FilterChip(
                        selected = editByTotal,
                        onClick = {
                            if (!editByTotal) {
                                editByTotal = true
                                val currentSub = previewLineSubtotal ?: item.subtotal
                                valueInput = String.format(Locale.US, "%.2f", currentSub)
                            }
                        },
                        label = { Text("إجمالي البند") },
                        modifier = Modifier.testTag("purchase_price_mode_total")
                    )
                }

                OutlinedTextField(
                    value = valueInput,
                    onValueChange = { valueInput = it },
                    label = {
                        Text(
                            if (editByTotal) "إجمالي البند ($currency)"
                            else "سعر شراء الوحدة ($currency)"
                        )
                    },
                    isError = valueInput.isNotBlank() && parsedInput == null,
                    supportingText = inputError?.let { msg -> { Text(msg) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("purchase_price_edit_input"),
                    singleLine = true
                )

                if (resolvedUnitPrice != null && previewLineSubtotal != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "سعر الوحدة المحسوب: ${PurchaseCartItem.formatUnitPrice(resolvedUnitPrice)} $currency",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("purchase_price_preview_unit")
                            )
                            Text(
                                text = "إجمالي البند: ${String.format(Locale.US, "%.2f", previewLineSubtotal)} $currency",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("purchase_price_preview_total")
                            )
                        }
                    }
                }

                if (isAboveSellPrice) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().testTag("purchase_price_dialog_above_sell_warning")
                    ) {
                        Text(
                            text = "تنبيه: سعر الشراء الجديد أعلى من سعر البيع (${String.format(Locale.US, "%.2f", com.example.util.round2(item.product.sellPrice))} $currency)",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("إلغاء")
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val finalUnit = resolvedUnitPrice ?: return@Button
                    onConfirm(finalUnit)
                },
                enabled = resolvedUnitPrice != null,
                modifier = Modifier.testTag("purchase_price_edit_save_button")
            ) {
                Text("حفظ السعر")
            }
        }
    )
}

@Composable
fun PurchaseHistoryCard(
    purchase: PurchaseEntity,
    currency: String,
    docCount: Int = 0,
    onClick: () -> Unit,
    onReturnClick: (() -> Unit)? = null,
    onPrintClick: (() -> Unit)? = null
) {
    val df = remember { SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()) }
    val isVoided = purchase.status == "VOIDED"
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth().clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(14.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("فاتورة توريد #${com.example.util.InvoiceNumbering.format(purchase.invoiceNumber)}", fontWeight = FontWeight.Bold)
                    if (docCount > 0) {
                        Spacer(modifier = Modifier.width(6.dp))
                        com.example.ui.components.PurchaseDocCountBadge(count = docCount)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    if (isVoided) {
                        com.example.ui.components.StatusBadge(text = "ملغاة", color = androidx.compose.ui.graphics.Color.Gray)
                    }
                }
                Text("المورد: ${purchase.supplierName} • ${df.format(Date(purchase.createdAt))}", style = MaterialTheme.typography.bodySmall)
                if (!isVoided && purchase.remainingAmount > 0) {
                    Text("متبقي للمورد: ${purchase.remainingAmount} $currency", color = androidx.compose.ui.graphics.Color.Red, style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = String.format(Locale.US, "%.2f %s", purchase.finalAmount, currency),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (isVoided) androidx.compose.ui.graphics.Color.Gray else MaterialTheme.colorScheme.primary
                    )
                    Text(purchase.paymentMethod, style = MaterialTheme.typography.labelSmall)
                }
                if (onReturnClick != null && !isVoided) {
                    IconButton(
                        onClick = onReturnClick,
                        modifier = Modifier.testTag("history_return_purchase_${purchase.id}")
                    ) {
                        Icon(
                            Icons.Default.AssignmentReturn,
                            contentDescription = "مرتجع مشتريات",
                            tint = androidx.compose.ui.graphics.Color(0xFFE65100)
                        )
                    }
                }
                if (onPrintClick != null) {
                    IconButton(
                        onClick = onPrintClick,
                        modifier = Modifier.testTag("history_print_purchase_${purchase.id}")
                    ) {
                        Icon(
                            Icons.Default.Print,
                            contentDescription = "طباعة فاتورة الشراء",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun PurchaseDetailsDialog(
    purchase: PurchaseEntity,
    currency: String,
    viewModel: MainViewModel,
    isReprint: Boolean = true,
    onReturnRequested: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    var items by remember { mutableStateOf<List<com.example.data.model.PurchaseItemEntity>>(emptyList()) }
    var activeReturns by remember(purchase.id) { mutableStateOf<List<com.example.data.model.ReturnEntity>>(emptyList()) }
    var showVoidDialog by remember { mutableStateOf(false) }
    var voidReason by remember { mutableStateOf("طلب المستخدم") }
    val isVoided = purchase.status == "VOIDED"

    LaunchedEffect(purchase.id) {
        val details = viewModel.getPurchaseDetails(purchase.id)
        items = details.second
        activeReturns = viewModel.getActivePurchaseReturnsForInvoice(purchase.id)
    }
    val totalReturnedOnPurchase = remember(activeReturns) { com.example.util.sumMoney(activeReturns.map { it.totalAmount }) }

    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.85f)) {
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
                                text = "فاتورة شراء #${com.example.util.InvoiceNumbering.format(purchase.invoiceNumber)}",
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                            )
                            if (isVoided) {
                                Spacer(modifier = Modifier.width(8.dp))
                                com.example.ui.components.StatusBadge(text = "ملغاة", color = androidx.compose.ui.graphics.Color.Gray)
                            }
                        }
                        Text(
                            text = SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()).format(Date(purchase.createdAt)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                if (isVoided) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Cancel, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "فاتورة شراء ملغاة - تم خصم المخزون المستلم وعكس المبالغ للخزينة",
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                Divider(modifier = Modifier.padding(vertical = 10.dp))

                Text("المورد: ${purchase.supplierName}", fontWeight = FontWeight.Bold)
                Text("طريقة السداد: ${purchase.paymentMethod}", style = MaterialTheme.typography.bodySmall)

                Spacer(modifier = Modifier.height(10.dp))
                Text("الأصناف المشتراة:", style = MaterialTheme.typography.labelLarge)

                LazyColumn(modifier = Modifier.weight(1f).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(items, key = { it.id }, contentType = { "purchase_item" }) { item ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(item.productName, fontWeight = FontWeight.SemiBold)
                                    Text("${item.quantity} × ${item.unitBuyPrice} $currency", style = MaterialTheme.typography.bodySmall)
                                }
                                Text(
                                    text = String.format(Locale.US, "%.2f %s", item.subtotal, currency),
                                    fontWeight = FontWeight.Bold
                                )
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
                            Text("إجمالي الفاتورة:", fontWeight = FontWeight.Bold)
                            Text(String.format(Locale.US, "%.2f %s", purchase.finalAmount, currency), fontWeight = FontWeight.Bold)
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("المدفوع: %.2f | المتبقي: %.2f".format(purchase.paidAmount, purchase.remainingAmount), style = MaterialTheme.typography.bodySmall)
                        }
                        if (totalReturnedOnPurchase > 0.005) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("إجمالي المرتجعات:", style = MaterialTheme.typography.bodySmall, color = androidx.compose.ui.graphics.Color(0xFFE65100))
                                Text(
                                    text = String.format(Locale.US, "%.2f %s", totalReturnedOnPurchase, currency),
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                    color = androidx.compose.ui.graphics.Color(0xFFE65100)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                val context = LocalContext.current
                val settingsState by viewModel.storeSettings.collectAsStateWithLifecycle()
                val effectiveSettings = settingsState ?: StoreSettingsEntity()
                val products by viewModel.products.collectAsStateWithLifecycle()
                val suppliers by viewModel.suppliers.collectAsStateWithLifecycle()
                val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
                val productsById = remember(products) { products.associateBy { it.id } }
                val supplierPhone = remember(suppliers, purchase.supplierId) {
                    suppliers.find { it.id == purchase.supplierId }?.phone.orEmpty()
                }
                val purchaseDoc = remember(purchase, items, effectiveSettings, supplierPhone, currentUser, productsById, isReprint) {
                    InvoiceDocument.fromPurchase(
                        purchase = purchase,
                        items = items,
                        settings = effectiveSettings,
                        supplierPhone = supplierPhone,
                        userName = currentUser?.fullName.orEmpty(),
                        productsById = productsById,
                        isReprint = isReprint
                    )
                }

                val failedPrintState by PrintCoordinator.failedPrintState.collectAsStateWithLifecycle()
                ThermalPrintingProgressBanner(modifier = Modifier.padding(bottom = 6.dp))
                if (failedPrintState != null) {
                    FailedPrintRetryBanner(
                        failedState = failedPrintState!!,
                        onDismiss = { PrintCoordinator.dismissFailedPrintState() },
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = {
                            PrintCoordinator(context, viewModel.customPrinterTransportFactory).print(purchaseDoc, effectiveSettings) { msg ->
                                viewModel.showMessage(msg)
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1.1f)
                            .testTag("purchase_print_button")
                    ) {
                        Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("طباعة", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }

                    OutlinedButton(
                        onClick = {
                            val pdfFile = PdfInvoiceGenerator.generateInvoicePdf(
                                context = context,
                                document = purchaseDoc,
                                settings = effectiveSettings
                            )
                            if (pdfFile != null) {
                                ShareHelper.sharePdfFile(context, pdfFile, "فاتورة شراء #${com.example.util.InvoiceNumbering.format(purchase.invoiceNumber)}")
                            } else {
                                viewModel.showMessage("حدث خطأ أثناء إنشاء ملف PDF")
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(0.9f)
                            .testTag("purchase_pdf_button")
                    ) {
                        Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text("PDF", fontSize = 12.sp)
                    }

                    OutlinedButton(
                        onClick = {
                            val pngFile = PdfInvoiceGenerator.generateInvoicePng(
                                context = context,
                                document = purchaseDoc,
                                settings = effectiveSettings
                            )
                            if (pngFile != null) {
                                ShareHelper.shareImageFile(context, pngFile, "فاتورة شراء #${com.example.util.InvoiceNumbering.format(purchase.invoiceNumber)}")
                            } else {
                                viewModel.showMessage("حدث خطأ أثناء إنشاء صورة الفاتورة")
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1.1f)
                            .testTag("purchase_share_image_button")
                    ) {
                        Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text("مشاركة كصورة", fontSize = 11.sp)
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = {
                            val pdfFile = PdfInvoiceGenerator.generateInvoicePdf(
                                context = context,
                                document = purchaseDoc,
                                settings = effectiveSettings
                            )
                            if (pdfFile != null) {
                                ShareHelper.sharePdfToWhatsApp(
                                    context = context,
                                    file = pdfFile,
                                    title = "فاتورة شراء #${com.example.util.InvoiceNumbering.format(purchase.invoiceNumber)}",
                                    recipientPhone = supplierPhone.ifBlank { null },
                                    defaultCountryCode = effectiveSettings.defaultCountryCode
                                )
                            } else {
                                viewModel.showMessage("حدث خطأ أثناء إنشاء ملف PDF")
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = androidx.compose.ui.graphics.Color(0xFF1B5E20)),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("purchase_whatsapp_pdf_button")
                    ) {
                        Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text("PDF واتساب", fontSize = 11.sp)
                    }

                    OutlinedButton(
                        onClick = {
                            val pngFile = PdfInvoiceGenerator.generateInvoicePng(
                                context = context,
                                document = purchaseDoc,
                                settings = effectiveSettings
                            )
                            if (pngFile != null) {
                                ShareHelper.shareImageToWhatsApp(
                                    context = context,
                                    file = pngFile,
                                    title = "فاتورة شراء #${com.example.util.InvoiceNumbering.format(purchase.invoiceNumber)}",
                                    recipientPhone = supplierPhone.ifBlank { null },
                                    defaultCountryCode = effectiveSettings.defaultCountryCode
                                )
                            } else {
                                viewModel.showMessage("حدث خطأ أثناء إنشاء صورة الفاتورة")
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = androidx.compose.ui.graphics.Color(0xFF1B5E20)),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("purchase_whatsapp_image_button")
                    ) {
                        Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text("صورة واتساب", fontSize = 11.sp)
                    }
                }

                val canManagePurchases = currentUser?.hasPermission(com.example.data.model.Permissions.PURCHASES_MANAGE) == true
                if (canManagePurchases) {
                    Spacer(modifier = Modifier.height(8.dp))
                    com.example.ui.components.PurchaseDocsSection(
                        purchaseId = purchase.id,
                        viewModel = viewModel,
                        currentUser = currentUser,
                        mediaEnabled = effectiveSettings.mediaEnabled
                    )
                }
                if (!isVoided && canManagePurchases && onReturnRequested != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Button(
                        onClick = onReturnRequested,
                        colors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color(0xFFE65100)),
                        modifier = Modifier.fillMaxWidth().testTag("purchase_details_return_button")
                    ) {
                        Icon(Icons.Default.AssignmentReturn, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("مرتجع مشتريات", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                if (!isVoided) {
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { showVoidDialog = true },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("إلغاء فاتورة الشراء", fontSize = 12.sp)
                    }
                }
            }
        }
    }

    if (showVoidDialog) {
        AlertDialog(
            onDismissRequest = { showVoidDialog = false },
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("⚠️ إلغاء فاتورة الشراء؟", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text("سيتم خصم الكميات الموردة من المخزون، وعكس سداد التكلفة للخزينة، وإلغاء مديونية المورد المرتبطة.\n\nلن يتم حذف الفاتورة نهائياً، بل ستُسجل كفاتورة ملغاة للحفاظ على تسلسل الأرقام وتاريخ العمليات.")
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = voidReason,
                        onValueChange = { voidReason = it },
                        label = { Text("سبب الإلغاء") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.voidPurchase(purchase.id, voidReason.ifBlank { "طلب المستخدم" }) {
                            showVoidDialog = false
                            onDismiss()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("تأكيد الإلغاء")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showVoidDialog = false }) {
                    Text("تراجع")
                }
            }
        )
    }
}

@Composable
fun ProductPickerForPurchaseDialog(
    products: List<ProductEntity>,
    onSelect: (ProductEntity) -> Unit,
    onDismiss: () -> Unit,
    productThumbMap: Map<String, String> = emptyMap(),
    mediaStorage: com.example.util.media.MediaStorage? = null
) {
    var search by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf("ALL") } // ALL, PRODUCT, MATERIAL
    var showPickerBarcodeScanner by remember { mutableStateOf(false) }

    val purchasableItems = remember(products) {
        products.filter { it.isActive && it.itemType != com.example.data.model.ItemType.SERVICE.name }
    }

    val filtered = remember(purchasableItems, search, selectedType) {
        purchasableItems.filter { p ->
            val matchType = when (selectedType) {
                "PRODUCT" -> p.itemType == com.example.data.model.ItemType.PRODUCT.name
                "MATERIAL" -> p.itemType == com.example.data.model.ItemType.MATERIAL.name
                else -> true
            }
            val matchSearch = search.isBlank() || p.name.contains(search, ignoreCase = true) || p.sku.contains(search) || p.barcode.contains(search)
            matchType && matchSearch
        }
    }

    if (showPickerBarcodeScanner) {
        BarcodeScannerDialog(
            products = purchasableItems,
            onProductFound = { found ->
                onSelect(found)
                showPickerBarcodeScanner = false
            },
            onBarcodeScanned = { code ->
                val match = purchasableItems.find { it.barcode.equals(code, ignoreCase = true) || it.sku.equals(code, ignoreCase = true) }
                if (match != null) {
                    onSelect(match)
                    showPickerBarcodeScanner = false
                } else {
                    search = code
                }
            },
            onDismiss = { showPickerBarcodeScanner = false }
        )
    }

    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.75f)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("اختر صنفاً للتوريد (منتج أو خامة)", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Spacer(modifier = Modifier.height(8.dp))

                // Type filter chips
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = selectedType == "ALL",
                        onClick = { selectedType = "ALL" },
                        label = { Text("الكل") }
                    )
                    FilterChip(
                        selected = selectedType == "PRODUCT",
                        onClick = { selectedType = "PRODUCT" },
                        label = { Text("📦 منتجات") }
                    )
                    FilterChip(
                        selected = selectedType == "MATERIAL",
                        onClick = { selectedType = "MATERIAL" },
                        label = { Text("🧱 خامات") }
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        placeholder = { Text("بحث بالاسم، الكود، الباركود...") },
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    IconButton(
                        onClick = { showPickerBarcodeScanner = true },
                        modifier = Modifier.size(50.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp))
                    ) {
                        Icon(Icons.Default.QrCodeScanner, contentDescription = "مسح باركود", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))

                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(filtered, key = { it.id }, contentType = { "product" }) { p ->
                        val isMaterial = p.itemType == com.example.data.model.ItemType.MATERIAL.name
                        val thumbHash = if (mediaStorage != null) productThumbMap[p.id] else null
                        Card(
                            modifier = Modifier.fillMaxWidth().clickable { onSelect(p) },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (!thumbHash.isNullOrBlank() && mediaStorage != null) {
                                    com.example.ui.components.MediaLocalThumbBox(
                                        thumbHash = thumbHash,
                                        storage = mediaStorage,
                                        contentDescriptionText = p.name,
                                        size = 38.dp,
                                        cornerRadius = 8.dp
                                    ) {
                                        Box(modifier = Modifier.fillMaxSize())
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(p.name, fontWeight = FontWeight.Bold)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = if (isMaterial) androidx.compose.ui.graphics.Color(0xFFE65100).copy(alpha = 0.15f)
                                            else MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                        ) {
                                            Text(
                                                text = if (isMaterial) "خامة" else "منتج",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (isMaterial) androidx.compose.ui.graphics.Color(0xFFE65100) else MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    Text("المخزون الحالي: ${com.example.util.UnitPolicy.formatQty(p.currentStock)} ${p.unit}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text("تكلفة الوحدة: ${p.buyPrice} / ${p.unit}", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SupplierPickerDialog(
    suppliers: List<SupplierEntity>,
    onSelect: (SupplierEntity?) -> Unit,
    onDismiss: () -> Unit
) {
    val activeSuppliers = remember(suppliers) { suppliers.filter { it.isActive } }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.6f)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("اختيار المورد", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Spacer(modifier = Modifier.height(8.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth().clickable { onSelect(null) },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                        ) {
                            Text("مورد عام (نقدي)", modifier = Modifier.padding(12.dp), fontWeight = FontWeight.Bold)
                        }
                    }
                    items(activeSuppliers, key = { it.id }, contentType = { "supplier" }) { s ->
                        Card(
                            modifier = Modifier.fillMaxWidth().clickable { onSelect(s) },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Row(modifier = Modifier.padding(12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(s.name, fontWeight = FontWeight.Bold)
                                Text(s.phone)
                            }
                        }
                    }
                }
            }
        }
    }
}

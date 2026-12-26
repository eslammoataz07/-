package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.*
import com.example.ui.CartItem
import com.example.ui.MainViewModel
import com.example.ui.components.UnifiedQuantityStepper
import com.example.ui.components.dialogMaxWidth
import com.example.util.scan.PosPrefs
import com.example.util.scan.calculateChangeDue
import com.example.util.scan.suggestCashAmounts
import java.util.Locale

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
    val storeSettings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val isCheckoutInProgress by viewModel.isCheckoutInProgress.collectAsStateWithLifecycle()
    val isCustomerSaving by viewModel.isCustomerSaving.collectAsStateWithLifecycle()
    val canViewCost = (currentUser?.hasPermission(Permissions.PRODUCTS_VIEW_COST) == true) && !cashierMode
    val canApplyDiscount = currentUser?.hasPermission(Permissions.POS_DISCOUNT) == true
    val canChangePriceTier = currentUser?.hasPermission(Permissions.POS_PRICE_TIER) == true
    val suggestedDiscountPct by viewModel.posDefaultDiscountSuggestedPercent.collectAsStateWithLifecycle()
    val appliedMerchantDiscountPct by viewModel.posMerchantDiscountAppliedPercent.collectAsStateWithLifecycle()
    val merchantDiscountDismissed by viewModel.posMerchantDiscountDismissed.collectAsStateWithLifecycle()
    val showThumbsInPos by viewModel.showThumbsInPos.collectAsStateWithLifecycle()
    val productThumbMap by viewModel.productThumbMap.collectAsStateWithLifecycle()
    val mediaEnabled = storeSettings?.mediaEnabled == true

    var showCustomerPicker by rememberSaveable { mutableStateOf(false) }
    var openPickerForDeferred by rememberSaveable { mutableStateOf(false) }
    var itemForMaterialsEdit by remember { mutableStateOf<CartItem?>(null) }
    var discountInput by rememberSaveable { mutableStateOf(if (discount > 0) discount.toString() else "") }
    var isDiscountPercent by rememberSaveable { mutableStateOf(false) }
    var showHoldCartDialog by rememberSaveable { mutableStateOf(false) }
    var holdCartLabelInput by rememberSaveable { mutableStateOf("") }
    var advancedOptionsExpanded by rememberSaveable(cashierMode) { mutableStateOf(false) }
    val showAdvancedOptions = !cashierMode || advancedOptionsExpanded

    val saleLineInputs = remember(cart) {
        cart.map { com.example.util.SaleLineInput(it.unitPrice, it.quantity, it.discount) }
    }
    val baseTotals = remember(saleLineInputs) {
        com.example.util.SaleTotalsCalculator.calculateWithRate(
            lines = saleLineInputs,
            invoiceDiscount = 0.0,
            taxEnabled = false,
            taxPercent = 0.0
        )
    }
    val grossAmount = baseTotals.grossAmount
    val itemDiscountsTotal = baseTotals.itemDiscounts
    val preInvoiceDiscountBase = baseTotals.netBeforeTax
    val parsedDiscountInput = if (discountInput.isBlank()) {
        0.0
    } else {
        com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(discountInput)
    }
    val discountInputError: String? = when {
        discountInput.isBlank() -> null
        parsedDiscountInput == null -> "صيغة الخصم غير صالحة"
        isDiscountPercent && parsedDiscountInput > 100.0 -> "نسبة الخصم بين 0 و 100"
        else -> null
    }
    val enteredVal = parsedDiscountInput ?: 0.0
    val invoiceDiscount = if (isDiscountPercent) {
        com.example.util.calcPercentAmount(preInvoiceDiscountBase, enteredVal)
    } else {
        com.example.util.round2(enteredVal)
    }

    // Synchronize discountInput and isDiscountPercent when viewModel.posDiscount changes externally (e.g. resume/hold/clear)
    LaunchedEffect(discount) {
        if (discountInputError != null) return@LaunchedEffect
        val curVal = if (discountInput.isBlank()) 0.0 else (com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(discountInput) ?: return@LaunchedEffect)
        val curComputed = if (isDiscountPercent) {
            com.example.util.calcPercentAmount(preInvoiceDiscountBase, curVal)
        } else {
            com.example.util.round2(curVal)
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

    val invoiceTotals = com.example.util.SaleTotalsCalculator.calculate(
        lines = saleLineInputs,
        invoiceDiscount = invoiceDiscount,
        posTaxEnabled = taxEnabled,
        settings = storeSettings
    )
    val taxPercent = invoiceTotals.taxPercent
    val effectiveTaxEnabled = invoiceTotals.taxEnabled
    val totalDiscount = invoiceTotals.totalDiscount
    val netAmount = invoiceTotals.netBeforeTax
    val taxAmount = invoiceTotals.taxAmount
    val grandTotal = invoiceTotals.finalAmount

    val isCurrentCustomerCash = isCashCustomer(selectedCustomer)
    val paymentMethods = listOf("نقدي", "فيزا / بطاقة", "محفظة إلكترونية", "تحويل بنكي", "آجل (مديونية)")
    val splitPaidMethods = listOf("نقدي", "فيزا / بطاقة", "محفظة إلكترونية", "تحويل بنكي")
    var selectedMethod by rememberSaveable { mutableStateOf("نقدي") }
    var selectedAccountId by rememberSaveable { mutableStateOf(accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id) }
    var paidAmountInput by rememberSaveable { mutableStateOf(String.format(Locale.US, "%.2f", grandTotal)) }
    var tenderedAmountInput by rememberSaveable { mutableStateOf("") }
    var notes by rememberSaveable { mutableStateOf("") }

    // Split payment state (optional; default off so single-payment cashier speed is untouched)
    var isSplitPaymentMode by rememberSaveable { mutableStateOf(false) }
    var splitLineCounter by rememberSaveable { mutableIntStateOf(2) }
    var splitLines by remember {
        mutableStateOf(
            listOf(
                SplitPaymentDraftRow(
                    rowId = 1,
                    method = "نقدي",
                    accountId = accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id,
                    amountInput = "",
                    tenderedInput = ""
                ),
                SplitPaymentDraftRow(
                    rowId = 2,
                    method = "فيزا / بطاقة",
                    accountId = accounts.firstOrNull { !it.isDefault }?.id
                        ?: accounts.firstOrNull { it.isDefault }?.id
                        ?: accounts.firstOrNull()?.id,
                    amountInput = "",
                    tenderedInput = ""
                )
            )
        )
    }

    LaunchedEffect(accounts) {
        val defaultAccId = accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id
        if (selectedAccountId == null && defaultAccId != null) {
            selectedAccountId = defaultAccId
        }
        if (defaultAccId != null && splitLines.any { it.accountId == null }) {
            splitLines = splitLines.map { row ->
                if (row.accountId == null) row.copy(accountId = defaultAccId) else row
            }
        }
    }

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
    LaunchedEffect(cart, grandTotal, selectedMethod, selectedCustomer, isSplitPaymentMode) {
        tenderedAmountInput = ""
    }

    val splitDraftPaidSum = remember(splitLines) {
        com.example.util.sumMoney(
            splitLines.map { row ->
                val v = com.example.util.UnitPolicy.parseStrictPaymentAmountOrNull(row.amountInput) ?: 0.0
                if (v > 0.0) com.example.util.round2(v) else 0.0
            }
        )
    }
    val splitExceedsTotal = isSplitPaymentMode && splitDraftPaidSum > grandTotal + 0.001
    val splitRemaining = if (isSplitPaymentMode) {
        com.example.util.round2((grandTotal - splitDraftPaidSum).coerceAtLeast(0.0))
    } else 0.0
    val splitHasInvalidLine = isSplitPaymentMode && (
        splitLines.isEmpty() ||
            splitLines.any { row ->
                val v = com.example.util.UnitPolicy.parseStrictPaymentAmountOrNull(row.amountInput)
                val isCashRow = com.example.util.SplitPaymentCalculator.isCashMethod(row.method)
                val invalidTendered = isCashRow &&
                    row.tenderedInput.isNotBlank() &&
                    com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(row.tenderedInput) == null
                v == null || v <= 0.0 || row.accountId.isNullOrBlank() || invalidTendered
            }
        )
    val splitPaymentLinesToSubmit: List<com.example.util.SalePaymentLine> = if (isSplitPaymentMode) {
        buildList {
            splitLines.forEach { row ->
                val amt = com.example.util.UnitPolicy.parseStrictPaymentAmountOrNull(row.amountInput) ?: 0.0
                val tendered = if (row.tenderedInput.isBlank()) null
                else com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(row.tenderedInput)?.let { com.example.util.round2(it) }
                if (amt > 0.0) {
                    add(
                        com.example.util.SalePaymentLine(
                            method = row.method,
                            accountId = row.accountId,
                            amount = amt,
                            tenderedAmount = tendered
                        )
                    )
                }
            }
            if (splitRemaining > 0.001) {
                add(
                    com.example.util.SalePaymentLine(
                        method = com.example.util.SplitPaymentCalculator.CREDIT_METHOD_LABEL,
                        accountId = null,
                        amount = splitRemaining
                    )
                )
            }
        }
    } else {
        emptyList()
    }

    val parsedPaid = com.example.util.UnitPolicy.parseStrictPaymentAmountOrNull(paidAmountInput)
    val paidAmountError: String? = if (!isSplitPaymentMode) {
        when {
            paidAmountInput.isBlank() -> "يرجى إدخال المبلغ المدفوع"
            parsedPaid == null -> "صيغة المبلغ المدفوع غير صالحة (بدون فواصل آلاف مثل 1,000)"
            else -> null
        }
    } else {
        null
    }
    val hasInvalidSinglePaid = !isSplitPaymentMode && paidAmountError != null
    val paymentTotals = com.example.util.SaleTotalsCalculator.calculate(
        lines = saleLineInputs,
        invoiceDiscount = invoiceDiscount,
        posTaxEnabled = taxEnabled,
        settings = storeSettings,
        paidAmount = parsedPaid ?: 0.0
    )
    val paidAmount = if (isSplitPaymentMode) splitDraftPaidSum.coerceAtMost(grandTotal) else paymentTotals.paidAmount
    val remaining = if (isSplitPaymentMode) splitRemaining else paymentTotals.remainingAmount
    val showTenderedSection = !isSplitPaymentMode && !hasInvalidSinglePaid && selectedMethod != "آجل (مديونية)" && remaining <= 0.001
    val parsedTendered = if (tenderedAmountInput.isBlank()) null
    else com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(tenderedAmountInput)
    val tenderedAmountError = if (showTenderedSection && tenderedAmountInput.isNotBlank() && parsedTendered == null) {
        "صيغة المبلغ المستلم غير صالحة"
    } else null
    val recordedTendered = if (showTenderedSection && parsedTendered != null && parsedTendered > 0.0) {
        parsedTendered
    } else {
        null
    }
    LaunchedEffect(recordedTendered) {
        onTenderedRecorded(recordedTendered)
    }
    val isDeferredWithoutCustomer = !hasInvalidSinglePaid && remaining > 0.001 && isCurrentCustomerCash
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
                                enabled = !isCheckoutInProgress,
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
                                    if (com.example.data.model.CustomerPricing.isMerchant(currentCust)) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = Color(0xFFE3F2FD),
                                            modifier = Modifier.testTag("pos_selected_merchant_badge")
                                        ) {
                                            Text(
                                                text = "تاجر • ${com.example.data.model.CustomerPricing.effectiveTierForCustomer(currentCust).labelAr}",
                                                color = Color(0xFF1565C0),
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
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
                                canChangePriceTier = canChangePriceTier,
                                thumbHash = if (mediaEnabled && showThumbsInPos) productThumbMap[item.product.id] else null,
                                mediaStorage = if (mediaEnabled && showThumbsInPos) viewModel.mediaStorage else null,
                                onPriceTierChange = { tier -> viewModel.setCartItemPriceTier(item.product.id, tier) },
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
                                                        val parsed = if (discountInput.isBlank()) 0.0
                                                        else com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(discountInput)
                                                        if (parsed != null) {
                                                            viewModel.setPosDiscount(com.example.util.round2(parsed))
                                                        }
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
                                                        val parsed = if (discountInput.isBlank()) 0.0
                                                        else com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(discountInput)
                                                        if (parsed != null && parsed <= 100.0) {
                                                            val newDisc = com.example.util.calcPercentAmount(preInvoiceDiscountBase, parsed)
                                                            viewModel.setPosDiscount(newDisc)
                                                        }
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
                                                val parsed = if (newText.isBlank()) 0.0
                                                else com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(newText)
                                                if (parsed != null && (!isDiscountPercent || parsed <= 100.0)) {
                                                    val computed = if (isDiscountPercent) {
                                                        com.example.util.calcPercentAmount(preInvoiceDiscountBase, parsed)
                                                    } else {
                                                        com.example.util.round2(parsed)
                                                    }
                                                    viewModel.setPosDiscount(computed)
                                                }
                                            },
                                            placeholder = { Text("0.0") },
                                            isError = discountInputError != null,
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
                                if (discountInputError != null) {
                                    Text(
                                        text = discountInputError,
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(bottom = 4.dp)
                                            .testTag("pos_discount_error")
                                    )
                                }
                            }

                            val sugMerchantPct = suggestedDiscountPct
                            if (sugMerchantPct != null && sugMerchantPct > 0.0 && !merchantDiscountDismissed) {
                                val sugAmount = com.example.util.calcPercentAmount(preInvoiceDiscountBase, sugMerchantPct)
                                val isApplied = appliedMerchantDiscountPct != null
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = Color(0xFFF3E5F5),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .testTag("pos_merchant_discount_banner")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = if (isApplied) {
                                                    "خصم تاجر مقترح مطبّق ${com.example.util.formatCurrencyAmount(sugMerchantPct)}% (= ${String.format(Locale.US, "%.2f", sugAmount)} $currency)"
                                                } else {
                                                    "خصم التاجر المقترح ${com.example.util.formatCurrencyAmount(sugMerchantPct)}% (= ${String.format(Locale.US, "%.2f", sugAmount)} $currency)"
                                                },
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                color = Color(0xFF6A1B9A)
                                            )
                                            if (!canApplyDiscount) {
                                                Text(
                                                    text = "يتطلب صلاحية تطبيق الخصومات",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (isApplied) {
                                                TextButton(
                                                    onClick = { viewModel.clearAppliedMerchantDiscount() },
                                                    modifier = Modifier.testTag("pos_merchant_discount_clear")
                                                ) {
                                                    Text("إلغاء", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                                                }
                                            } else {
                                                TextButton(
                                                    onClick = { viewModel.applySuggestedMerchantDiscount() },
                                                    enabled = canApplyDiscount,
                                                    modifier = Modifier.testTag("pos_merchant_discount_apply")
                                                ) {
                                                    Text("تطبيق", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                }
                                                TextButton(
                                                    onClick = { viewModel.dismissSuggestedMerchantDiscount() },
                                                    modifier = Modifier.testTag("pos_merchant_discount_dismiss")
                                                ) {
                                                    Text("تجاهل", fontSize = 11.sp)
                                                }
                                            }
                                        }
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
                                    selected = effectiveTaxEnabled,
                                    onClick = { viewModel.togglePosTax(!taxEnabled) },
                                    label = { Text("تطبيق الضريبة (${com.example.util.formatCurrencyAmount(taxPercent)}%)", fontSize = 12.sp) },
                                    modifier = Modifier
                                        .heightIn(min = dimens.chipHeight)
                                        .testTag("pos_tax_toggle")
                                )
                                if (effectiveTaxEnabled) {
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

                            val isDeferredWithoutCustomer = !hasInvalidSinglePaid && remaining > 0.001 && isCurrentCustomerCash

                            // Payment method header + Split Payment toggle
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("طريقة الدفع:", style = MaterialTheme.typography.labelMedium)
                                FilterChip(
                                    selected = isSplitPaymentMode,
                                    onClick = {
                                        isSplitPaymentMode = !isSplitPaymentMode
                                        if (isSplitPaymentMode) {
                                            val defaultAccId = selectedAccountId
                                                ?: accounts.firstOrNull { it.isDefault }?.id
                                                ?: accounts.firstOrNull()?.id
                                            val secondAccId = accounts.firstOrNull { it.id != defaultAccId }?.id ?: defaultAccId
                                            val firstMethod = if (selectedMethod == "آجل (مديونية)") "نقدي" else selectedMethod
                                            val secondMethod = if (firstMethod == "نقدي") "فيزا / بطاقة" else "نقدي"
                                            splitLineCounter = 2
                                            splitLines = listOf(
                                                SplitPaymentDraftRow(
                                                    rowId = 1,
                                                    method = firstMethod,
                                                    accountId = defaultAccId,
                                                    amountInput = if (grandTotal > 0.0) String.format(Locale.US, "%.2f", com.example.util.round2(grandTotal / 2.0)) else "",
                                                    tenderedInput = ""
                                                ),
                                                SplitPaymentDraftRow(
                                                    rowId = 2,
                                                    method = secondMethod,
                                                    accountId = secondAccId,
                                                    amountInput = if (grandTotal > 0.0) String.format(Locale.US, "%.2f", com.example.util.round2(grandTotal - com.example.util.round2(grandTotal / 2.0))) else "",
                                                    tenderedInput = ""
                                                )
                                            )
                                        }
                                    },
                                    label = { Text("دفع مقسّم", fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                                    modifier = Modifier
                                        .heightIn(min = 36.dp)
                                        .testTag("pos_split_payment_toggle")
                                )
                            }

                            if (!isSplitPaymentMode) {
                                // Standard Single-Payment Mode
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
                                        isError = paidAmountError != null,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.weight(1f).testTag("paid_amount_input"),
                                        singleLine = true,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    OutlinedTextField(
                                        value = if (hasInvalidSinglePaid) "-" else String.format(Locale.US, "%.2f %s", remaining, currency),
                                        onValueChange = {},
                                        label = { Text("المتبقي (آجل)") },
                                        readOnly = true,
                                        modifier = Modifier.weight(1f),
                                        singleLine = true,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (paidAmountError != null) {
                                        Text(
                                            text = paidAmountError,
                                            color = MaterialTheme.colorScheme.error,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.weight(1f).testTag("pos_paid_amount_error")
                                        )
                                    } else {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                    TextButton(
                                        onClick = {
                                            if (selectedMethod == "آجل (مديونية)") {
                                                selectedMethod = "نقدي"
                                            }
                                            paidAmountInput = String.format(Locale.US, "%.2f", grandTotal)
                                        },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("pos_full_pay_button")
                                    ) {
                                        Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("دفع كامل", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    }
                                }
                            } else {
                                // Split Payment Multi-Line UI
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp)
                                        .testTag("pos_split_payment_section")
                                ) {
                                    splitLines.forEachIndexed { idx, row ->
                                        val parsedRowAmount = com.example.util.UnitPolicy.parseStrictPaymentAmountOrNull(row.amountInput)
                                        val rowAmountError = when {
                                            row.amountInput.isBlank() -> "يرجى إدخال المبلغ"
                                            parsedRowAmount == null -> "صيغة المبلغ غير صالحة"
                                            parsedRowAmount <= 0.0 -> "يجب أن يكون أكبر من الصفر"
                                            else -> null
                                        }
                                        val rowAmount = parsedRowAmount ?: 0.0
                                        val otherLinesSum = com.example.util.sumMoney(
                                            splitLines.filterIndexed { i, _ -> i != idx }.map {
                                                val v = com.example.util.UnitPolicy.parseStrictPaymentAmountOrNull(it.amountInput) ?: 0.0
                                                if (v > 0.0) com.example.util.round2(v) else 0.0
                                            }
                                        )
                                        val remainingForThisRow = com.example.util.round2((grandTotal - otherLinesSum).coerceAtLeast(0.0))
                                        val isCashRow = com.example.util.SplitPaymentCalculator.isCashMethod(row.method)
                                        val rowTendered = if (row.tenderedInput.isBlank()) null
                                        else com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(row.tenderedInput)
                                        val rowTenderedError = if (isCashRow && row.tenderedInput.isNotBlank() && rowTendered == null) {
                                            "صيغة المبلغ غير صالحة"
                                        } else null

                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(10.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = "دفعة #${idx + 1}",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = FontWeight.Bold,
                                                        color = MaterialTheme.colorScheme.primary
                                                    )
                                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                        if (remainingForThisRow > 0.001) {
                                                            TextButton(
                                                                onClick = {
                                                                    splitLines = splitLines.mapIndexed { i, r ->
                                                                        if (i == idx) r.copy(amountInput = String.format(Locale.US, "%.2f", remainingForThisRow)) else r
                                                                    }
                                                                },
                                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                                                modifier = Modifier.height(28.dp)
                                                            ) {
                                                                Text("الباقي (${String.format(Locale.US, "%.2f", remainingForThisRow)})", fontSize = 10.sp)
                                                            }
                                                        }
                                                        if (splitLines.size > 1) {
                                                            IconButton(
                                                                onClick = {
                                                                    splitLines = splitLines.filterIndexed { i, _ -> i != idx }
                                                                },
                                                                modifier = Modifier.size(32.dp).testTag("pos_split_remove_line_$idx")
                                                            ) {
                                                                Icon(Icons.Default.Delete, contentDescription = "حذف السطر", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                                            }
                                                        }
                                                    }
                                                }

                                                LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    items(splitPaidMethods, key = { "${row.rowId}_$it" }) { method ->
                                                        FilterChip(
                                                            selected = row.method == method,
                                                            onClick = {
                                                                splitLines = splitLines.mapIndexed { i, r ->
                                                                    if (i == idx) r.copy(method = method) else r
                                                                }
                                                            },
                                                            label = { Text(method, fontSize = 11.sp) }
                                                        )
                                                    }
                                                }

                                                if (accounts.isNotEmpty()) {
                                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                        items(accounts, key = { "${row.rowId}_${it.id}" }) { acc ->
                                                            FilterChip(
                                                                selected = row.accountId == acc.id,
                                                                onClick = {
                                                                    splitLines = splitLines.mapIndexed { i, r ->
                                                                        if (i == idx) r.copy(accountId = acc.id) else r
                                                                    }
                                                                },
                                                                label = { Text(acc.name, fontSize = 11.sp) }
                                                            )
                                                        }
                                                    }
                                                }

                                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    OutlinedTextField(
                                                        value = row.amountInput,
                                                        onValueChange = { txt ->
                                                            val clean = normalizeArabicDigits(txt)
                                                            splitLines = splitLines.mapIndexed { i, r ->
                                                                if (i == idx) r.copy(amountInput = clean) else r
                                                            }
                                                        },
                                                        label = { Text("المبلغ ($currency)") },
                                                        isError = row.amountInput.isNotBlank() && rowAmountError != null,
                                                        supportingText = rowAmountError?.let { err -> { Text(err) } },
                                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                        singleLine = true,
                                                        modifier = Modifier.weight(1f).testTag("pos_split_amount_$idx"),
                                                        shape = RoundedCornerShape(8.dp)
                                                    )
                                                    if (isCashRow) {
                                                        OutlinedTextField(
                                                            value = row.tenderedInput,
                                                            onValueChange = { txt ->
                                                                val clean = normalizeArabicDigits(txt)
                                                                splitLines = splitLines.mapIndexed { i, r ->
                                                                    if (i == idx) r.copy(tenderedInput = clean) else r
                                                                }
                                                            },
                                                            label = { Text("المستلم (اختياري)") },
                                                            isError = rowTenderedError != null,
                                                            supportingText = rowTenderedError?.let { err -> { Text(err) } },
                                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                            singleLine = true,
                                                            modifier = Modifier.weight(1f).testTag("pos_split_tendered_$idx"),
                                                            shape = RoundedCornerShape(8.dp)
                                                        )
                                                    }
                                                }

                                                if (isCashRow && rowTendered != null && rowAmount > 0.0 && rowTendered > rowAmount + 0.001) {
                                                    val changeDue = com.example.util.round2(rowTendered - rowAmount)
                                                    Text(
                                                        text = "الباقي للعميل (فكة): ${String.format(Locale.US, "%.2f %s", changeDue, currency)} — يُحفظ فقط ${String.format(Locale.US, "%.2f %s", rowAmount, currency)}",
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = Color(0xFF2E7D32)
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    OutlinedButton(
                                        onClick = {
                                            splitLineCounter += 1
                                            val defaultAccId = accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id
                                            val rem = com.example.util.round2((grandTotal - splitDraftPaidSum).coerceAtLeast(0.0))
                                            splitLines = splitLines + SplitPaymentDraftRow(
                                                rowId = splitLineCounter,
                                                method = "محفظة إلكترونية",
                                                accountId = defaultAccId,
                                                amountInput = if (rem > 0.001) String.format(Locale.US, "%.2f", rem) else "",
                                                tenderedInput = ""
                                            )
                                        },
                                        modifier = Modifier.fillMaxWidth().testTag("pos_split_add_line_button"),
                                        shape = RoundedCornerShape(8.dp)
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("إضافة دفعة أخرى")
                                    }

                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (splitExceedsTotal) Color(0xFFFFEBEE) else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text("مجموع الدفعات:", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                                                Text(
                                                    String.format(Locale.US, "%.2f %s", splitDraftPaidSum, currency),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (splitExceedsTotal) Color(0xFFD32F2F) else MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text("المتبقي (آجل):", style = MaterialTheme.typography.bodySmall)
                                                Text(
                                                    String.format(Locale.US, "%.2f %s", splitRemaining, currency),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (splitRemaining > 0.001) Color(0xFFE65100) else Color(0xFF2E7D32)
                                                )
                                            }
                                            if (splitExceedsTotal) {
                                                Text(
                                                    text = "مجموع الدفعات يتجاوز إجمالي الفاتورة بمقدار ${String.format(Locale.US, "%.2f %s", com.example.util.round2(splitDraftPaidSum - grandTotal), currency)}",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color(0xFFD32F2F)
                                                )
                                            }
                                        }
                                    }
                                }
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
                                    isError = tenderedAmountError != null,
                                    supportingText = tenderedAmountError?.let { err -> { Text(err) } },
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
                            } else if (!hasInvalidSinglePaid && !isCurrentCustomerCash && remaining > 0.001) {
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
                            if (isCheckoutInProgress) return@Button
                            if (discountInputError != null) {
                                viewModel.showMessage(discountInputError)
                                return@Button
                            }
                            if (tenderedAmountError != null) {
                                viewModel.showMessage(tenderedAmountError)
                                return@Button
                            }
                            if (hasInvalidSinglePaid) {
                                viewModel.showMessage(paidAmountError ?: "يرجى إدخال مبلغ مدفوع صالح")
                                return@Button
                            }
                            if (isSplitPaymentMode) {
                                if (splitExceedsTotal) {
                                    viewModel.showMessage("مجموع الدفعات المقسّمة أكبر من إجمالي الفاتورة")
                                    return@Button
                                }
                                if (splitHasInvalidLine) {
                                    viewModel.showMessage("تأكد من إدخال مبلغ صحيح وحساب خزينة لكل سطر دفع")
                                    return@Button
                                }
                            }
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
                            val effectiveNotesForSale = if (appliedMerchantDiscountPct != null && invoiceDiscount > 0.0) {
                                val tag = "خصم تاجر مقترح ${com.example.util.formatCurrencyAmount(appliedMerchantDiscountPct!!)}%"
                                if (notes.contains("خصم تاجر مقترح")) notes else if (notes.isBlank()) tag else "$notes | $tag"
                            } else notes
                            viewModel.setPosDiscount(invoiceDiscount, preserveMerchantSource = appliedMerchantDiscountPct != null)
                            viewModel.checkoutSale(
                                paidAmount = paidAmount,
                                paymentMethod = if (isSplitPaymentMode) com.example.util.SplitPaymentCalculator.MIXED_PAYMENT_LABEL else selectedMethod,
                                accountId = selectedAccountId,
                                notes = effectiveNotesForSale,
                                paymentLines = if (isSplitPaymentMode) splitPaymentLinesToSubmit else emptyList(),
                                onSuccess = onSuccess
                            )
                        },
                        enabled = !hasInvalidSinglePaid && discountInputError == null && tenderedAmountError == null && !isDeferredWithoutCustomer && !isCheckoutInProgress && !splitExceedsTotal && !splitHasInvalidLine,
                        modifier = Modifier.fillMaxWidth().height(52.dp).testTag("confirm_checkout_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (isCheckoutInProgress) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp).testTag("checkout_progress_indicator"),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("جاري حفظ الفاتورة...", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        } else if (hasInvalidSinglePaid) {
                            Icon(Icons.Default.ErrorOutline, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("أدخل مبلغاً مدفوعاً صالحاً", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        } else if (isDeferredWithoutCustomer) {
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
            canManageCustomers = currentUser == null || currentUser?.hasPermission(Permissions.CUSTOMERS_MANAGE) == true,
            isCustomerSaving = isCustomerSaving,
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
            isProcessing = isCheckoutInProgress,
            onProceed = {
                if (isCheckoutInProgress) return@UnreliableCustomerWarningDialog
                showUnreliableWarning = false
                viewModel.logUnreliableCustomerProceed(
                    customerId = cust.id,
                    customerName = cust.name,
                    contextAction = "POS_CREDIT_SALE"
                )
                val effectiveNotesForUnreliable = if (appliedMerchantDiscountPct != null && invoiceDiscount > 0.0) {
                    val tag = "خصم تاجر مقترح ${com.example.util.formatCurrencyAmount(appliedMerchantDiscountPct!!)}%"
                    if (notes.contains("خصم تاجر مقترح")) notes else if (notes.isBlank()) tag else "$notes | $tag"
                } else notes
                viewModel.setPosDiscount(invoiceDiscount, preserveMerchantSource = appliedMerchantDiscountPct != null)
                viewModel.checkoutSale(
                    paidAmount = paidAmount,
                    paymentMethod = if (isSplitPaymentMode) com.example.util.SplitPaymentCalculator.MIXED_PAYMENT_LABEL else selectedMethod,
                    accountId = selectedAccountId,
                    notes = effectiveNotesForUnreliable,
                    paymentLines = if (isSplitPaymentMode) splitPaymentLinesToSubmit else emptyList(),
                    onSuccess = onSuccess
                )
            },
            onCancel = {
                if (!isCheckoutInProgress) showUnreliableWarning = false
            }
        )
    }
}

private data class SplitPaymentDraftRow(
    val rowId: Int,
    val method: String,
    val accountId: String?,
    val amountInput: String,
    val tenderedInput: String
)

@Composable
fun CartItemRow(
    item: CartItem,
    currency: String,
    canViewCost: Boolean = true,
    dimens: PosDimens = PosDimens.Normal,
    cashierMode: Boolean = false,
    showAdvancedItemOptions: Boolean = true,
    canChangePriceTier: Boolean = true,
    thumbHash: String? = null,
    mediaStorage: com.example.util.media.MediaStorage? = null,
    onPriceTierChange: (com.example.data.model.PriceTier) -> Unit = {},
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
    var showTierMenu by remember { mutableStateOf(false) }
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
                if (!thumbHash.isNullOrBlank() && mediaStorage != null && !isCustomJob) {
                    com.example.ui.components.MediaLocalThumbBox(
                        thumbHash = thumbHash,
                        storage = mediaStorage,
                        contentDescriptionText = item.displayName,
                        size = 36.dp,
                        cornerRadius = 6.dp
                    ) {}
                    Spacer(modifier = Modifier.width(8.dp))
                }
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
                        if (!isCustomJob) {
                            val appliedTier = com.example.data.model.PriceTier.fromString(item.priceTier)
                            Spacer(modifier = Modifier.width(6.dp))
                            Box {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = when (appliedTier) {
                                        com.example.data.model.PriceTier.WHOLESALE -> Color(0xFFE3F2FD)
                                        com.example.data.model.PriceTier.SPECIAL -> Color(0xFFF3E5F5)
                                        com.example.data.model.PriceTier.RETAIL -> MaterialTheme.colorScheme.surface
                                    },
                                    modifier = Modifier
                                        .clickable(enabled = canChangePriceTier) { showTierMenu = true }
                                        .testTag("cart_item_tier_badge_${item.product.id}")
                                ) {
                                    Text(
                                        text = appliedTier.labelAr,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = when (appliedTier) {
                                            com.example.data.model.PriceTier.WHOLESALE -> Color(0xFF1565C0)
                                            com.example.data.model.PriceTier.SPECIAL -> Color(0xFF6A1B9A)
                                            com.example.data.model.PriceTier.RETAIL -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showTierMenu,
                                    onDismissRequest = { showTierMenu = false }
                                ) {
                                    com.example.data.model.PriceTier.entries.forEach { tier ->
                                        DropdownMenuItem(
                                            text = { Text(tier.labelAr) },
                                            onClick = {
                                                showTierMenu = false
                                                onPriceTierChange(tier)
                                            }
                                        )
                                    }
                                }
                            }
                        }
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
                    if (!item.priceTierHint.isNullOrBlank()) {
                        Text(
                            text = item.priceTierHint,
                            fontSize = 10.sp,
                            color = Color(0xFFB45309),
                            modifier = Modifier.testTag("cart_item_tier_hint_${item.product.id}")
                        )
                    }
                }

                // Unified Quantity Stepper (- [ qty ] +) with direct keyboard input
                val allowDecimals = item.product.allowDecimalQty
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
        val itemTotal = com.example.util.calcLineGross(item.unitPrice, item.quantity)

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
                        val parsedItemDisc = if (inputVal.isBlank()) 0.0
                        else com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(inputVal)
                        val itemDiscError = when {
                            inputVal.isBlank() -> null
                            parsedItemDisc == null -> "صيغة الخصم غير صالحة"
                            isPercent && parsedItemDisc > 100.0 -> "النسبة بين 0 و 100"
                            else -> null
                        }
                        OutlinedTextField(
                            value = inputVal,
                            onValueChange = { inputVal = it },
                            placeholder = { Text("0.0") },
                            isError = itemDiscError != null,
                            supportingText = itemDiscError?.let { err -> { Text(err) } },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f).testTag("cart_item_discount_input"),
                            singleLine = true
                        )
                    }
                }
            },
            confirmButton = {
                val parsedItemDisc = if (inputVal.isBlank()) 0.0
                else com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(inputVal)
                val itemDiscValid = parsedItemDisc != null && (!isPercent || parsedItemDisc <= 100.0)
                Button(
                    onClick = {
                        val num = parsedItemDisc ?: return@Button
                        if (isPercent && num > 100.0) return@Button
                        val finalD = if (isPercent) {
                            com.example.util.calcPercentAmount(itemTotal, num).coerceIn(0.0, itemTotal)
                        } else {
                            com.example.util.round2(num).coerceIn(0.0, itemTotal)
                        }
                        onDiscountChange(finalD)
                        showItemDiscountDialog = false
                    },
                    enabled = itemDiscValid,
                    modifier = Modifier.testTag("cart_item_discount_confirm_button")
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

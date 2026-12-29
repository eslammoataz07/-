package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.*
import com.example.ui.CartItem
import com.example.ui.MainViewModel
import com.example.ui.components.UnifiedQuantityStepper
import com.example.ui.components.dialogMaxWidth
import com.example.util.SaleLineInput
import com.example.util.SalePaymentLine
import com.example.util.SaleTotalsCalculator
import com.example.util.SplitPaymentCalculator
import com.example.util.UnitPolicy
import com.example.util.calcLineGross
import com.example.util.calcPercentAmount
import com.example.util.formatCurrencyAmount
import com.example.util.round2
import com.example.util.scan.PosPrefs
import com.example.util.sumMoney
import java.util.Locale
import kotlin.math.abs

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
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp)
                .dialogMaxWidth(720.dp)
                .fillMaxHeight(0.95f)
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
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val isLargeFont = density.fontScale >= 1.25f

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
    var discountTaxExpanded by rememberSaveable { mutableStateOf(discount > 0.005) }
    val showAdvancedOptions = !cashierMode || advancedOptionsExpanded

    // Keep exact existing calculations via SaleTotalsCalculator
    val saleLineInputs = remember(cart) {
        cart.map { SaleLineInput(it.unitPrice, it.quantity, it.discount) }
    }
    val baseTotals = remember(saleLineInputs) {
        SaleTotalsCalculator.calculateWithRate(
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
        UnitPolicy.parseNonNegativeAmountOrNull(discountInput)
    }
    val discountInputError: String? = when {
        discountInput.isBlank() -> null
        parsedDiscountInput == null -> "صيغة الخصم غير صالحة"
        isDiscountPercent && parsedDiscountInput > 100.0 -> "نسبة الخصم بين 0 و 100"
        else -> null
    }
    val enteredVal = parsedDiscountInput ?: 0.0
    val invoiceDiscount = if (isDiscountPercent) {
        calcPercentAmount(preInvoiceDiscountBase, enteredVal)
    } else {
        round2(enteredVal)
    }

    // Synchronize discountInput and isDiscountPercent when viewModel.posDiscount changes externally (e.g. resume/hold/clear)
    LaunchedEffect(discount) {
        if (discountInputError != null) return@LaunchedEffect
        val curVal = if (discountInput.isBlank()) 0.0 else (UnitPolicy.parseNonNegativeAmountOrNull(discountInput) ?: return@LaunchedEffect)
        val curComputed = if (isDiscountPercent) {
            calcPercentAmount(preInvoiceDiscountBase, curVal)
        } else {
            round2(curVal)
        }
        if (abs(curComputed - discount) > 0.005) {
            isDiscountPercent = false
            discountInput = if (discount <= 0.005) {
                ""
            } else {
                val asInt = discount.toInt()
                if (abs(discount - asInt.toDouble()) < 0.005) {
                    asInt.toString()
                } else {
                    String.format(Locale.US, "%.2f", discount)
                }
            }
        }
        // Auto-expand discount/tax section when a discount is actively loaded (e.g. resuming a held cart)
        if (discount > 0.005) {
            discountTaxExpanded = true
        }
    }

    LaunchedEffect(discountInputError) {
        if (discountInputError != null) {
            discountTaxExpanded = true
        }
    }

    val invoiceTotals = SaleTotalsCalculator.calculate(
        lines = saleLineInputs,
        invoiceDiscount = invoiceDiscount,
        posTaxEnabled = taxEnabled,
        settings = storeSettings
    )
    val taxPercent = invoiceTotals.taxPercent
    val effectiveTaxEnabled = invoiceTotals.taxEnabled
    val totalDiscount = invoiceTotals.totalDiscount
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

    // Split payment state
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

    LaunchedEffect(cart, grandTotal, selectedMethod, selectedCustomer, isSplitPaymentMode) {
        tenderedAmountInput = ""
    }

    val splitDraftPaidSum = remember(splitLines) {
        sumMoney(
            splitLines.map { row ->
                val v = UnitPolicy.parseStrictPaymentAmountOrNull(row.amountInput) ?: 0.0
                if (v > 0.0) round2(v) else 0.0
            }
        )
    }
    val splitExceedsTotal = isSplitPaymentMode && splitDraftPaidSum > grandTotal + 0.001
    val splitRemaining = if (isSplitPaymentMode) {
        round2((grandTotal - splitDraftPaidSum).coerceAtLeast(0.0))
    } else 0.0
    val splitHasInvalidLine = isSplitPaymentMode && (
        splitLines.isEmpty() ||
            splitLines.any { row ->
                val v = UnitPolicy.parseStrictPaymentAmountOrNull(row.amountInput)
                val isCashRow = SplitPaymentCalculator.isCashMethod(row.method)
                val invalidTendered = isCashRow &&
                    row.tenderedInput.isNotBlank() &&
                    UnitPolicy.parseNonNegativeAmountOrNull(row.tenderedInput) == null
                v == null || v <= 0.0 || row.accountId.isNullOrBlank() || invalidTendered
            }
        )
    val splitPaymentLinesToSubmit: List<SalePaymentLine> = if (isSplitPaymentMode) {
        buildList {
            splitLines.forEach { row ->
                val amt = UnitPolicy.parseStrictPaymentAmountOrNull(row.amountInput) ?: 0.0
                val tendered = if (row.tenderedInput.isBlank()) null
                else UnitPolicy.parseNonNegativeAmountOrNull(row.tenderedInput)?.let { round2(it) }
                if (amt > 0.0) {
                    add(
                        SalePaymentLine(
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
                    SalePaymentLine(
                        method = SplitPaymentCalculator.CREDIT_METHOD_LABEL,
                        accountId = null,
                        amount = splitRemaining
                    )
                )
            }
        }
    } else {
        emptyList()
    }

    val parsedPaid = UnitPolicy.parseStrictPaymentAmountOrNull(paidAmountInput)
    val paidAmountError: String? = if (!isSplitPaymentMode) {
        when {
            paidAmountInput.isBlank() -> "يرجى إدخال المبلغ المدفوع"
            parsedPaid == null -> "صيغة المبلغ المدفوع غير صالحة (بدون فواصل آلاف مثل 1,000)"
            else -> null
        }
    } else null
    val hasInvalidSinglePaid = !isSplitPaymentMode && paidAmountError != null
    val paymentTotals = SaleTotalsCalculator.calculate(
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
    else UnitPolicy.parseNonNegativeAmountOrNull(tenderedAmountInput)
    val tenderedAmountError = if (showTenderedSection && tenderedAmountInput.isNotBlank() && parsedTendered == null) {
        "صيغة المبلغ المستلم غير صالحة"
    } else null
    val recordedTendered = if (showTenderedSection && parsedTendered != null && parsedTendered > 0.0) {
        parsedTendered
    } else null
    LaunchedEffect(recordedTendered) {
        onTenderedRecorded(recordedTendered)
    }
    val isDeferredWithoutCustomer = !hasInvalidSinglePaid && remaining > 0.001 && isCurrentCustomerCash
    var showUnreliableWarning by remember { mutableStateOf(false) }

    val checkoutAction: () -> Unit = {
        if (!isCheckoutInProgress) {
            when {
                discountInputError != null -> viewModel.showMessage(discountInputError)
                tenderedAmountError != null -> viewModel.showMessage(tenderedAmountError)
                hasInvalidSinglePaid -> viewModel.showMessage(paidAmountError ?: "يرجى إدخال مبلغ مدفوع صالح")
                isSplitPaymentMode && splitExceedsTotal -> viewModel.showMessage("مجموع الدفعات المقسّمة أكبر من إجمالي الفاتورة")
                isSplitPaymentMode && splitHasInvalidLine -> viewModel.showMessage("تأكد من إدخال مبلغ صحيح وحساب خزينة لكل سطر دفع")
                isDeferredWithoutCustomer -> {
                    viewModel.showMessage("لا يمكن البيع الآجل لعميل نقدي. يرجى تسجيل أو تحديد عميل مسجل لتسجيل المتبقي الآجل على حسابه.")
                    openPickerForDeferred = true
                    showCustomerPicker = true
                }
                selectedCustomer?.isUnreliable == true && (selectedMethod == "آجل (مديونية)" || remaining > 0.001) -> {
                    showUnreliableWarning = true
                }
                else -> {
                    val effectiveNotesForSale = if (appliedMerchantDiscountPct != null && invoiceDiscount > 0.0) {
                        val tag = "خصم تاجر مقترح ${formatCurrencyAmount(appliedMerchantDiscountPct!!)}%"
                        if (notes.contains("خصم تاجر مقترح")) notes else if (notes.isBlank()) tag else "$notes | $tag"
                    } else notes
                    viewModel.setPosDiscount(invoiceDiscount, preserveMerchantSource = appliedMerchantDiscountPct != null)
                    viewModel.checkoutSale(
                        paidAmount = paidAmount,
                        paymentMethod = if (isSplitPaymentMode) SplitPaymentCalculator.MIXED_PAYMENT_LABEL else selectedMethod,
                        accountId = selectedAccountId,
                        notes = effectiveNotesForSale,
                        paymentLines = if (isSplitPaymentMode) splitPaymentLinesToSubmit else emptyList(),
                        onSuccess = onSuccess
                    )
                }
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().imePadding()) {
        val isCompactWidth = maxWidth < 380.dp

        Column(modifier = Modifier.fillMaxSize()) {
            // 1. Fixed compact header: title, item count, hold, close
            CartHeaderBar(
                itemCount = cart.size,
                showHoldButton = cart.isNotEmpty(),
                holdEnabled = !isCheckoutInProgress,
                showCloseButton = showCloseButton,
                isCompactWidth = isCompactWidth,
                onHoldClick = {
                    holdCartLabelInput = ""
                    showHoldCartDialog = true
                },
                onCloseClick = onDismiss
            )

            // 2. Single-line compact customer bar with "تغيير"
            CompactCustomerBar(
                selectedCustomer = selectedCustomer,
                currency = currency,
                onChangeClick = { showCustomerPicker = true },
                onClearClick = { viewModel.selectCustomer(null) }
            )

            // 3. Largest area: scrollable cart items + collapsible discount/tax + payment options
            if (cart.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ShoppingCart,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = "السلة فارغة، اختر منتجات أو خدمات من القائمة",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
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
                            isLargeFont = isLargeFont,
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

                    // Collapsible options, discount/tax, and payment controls
                    item(key = "checkout_controls") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp, bottom = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

                            if (cashierMode) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .clickable { advancedOptionsExpanded = !advancedOptionsExpanded }
                                        .testTag("pos_advanced_options_toggle")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .padding(horizontal = 12.dp, vertical = 10.dp)
                                            .fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "خيارات متقدمة (الخصم، الملاحظات، الخامات)",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(
                                            imageVector = if (advancedOptionsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                            contentDescription = if (advancedOptionsExpanded) "طي" else "توسيع",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            // Keep tax accessible even when Cashier advanced options are collapsed
                            if (!showAdvancedOptions) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FilterChip(
                                        selected = effectiveTaxEnabled,
                                        onClick = { viewModel.togglePosTax(!taxEnabled) },
                                        label = {
                                            Text(
                                                "تطبيق الضريبة (${formatCurrencyAmount(taxPercent)}%)",
                                                fontSize = 12.sp,
                                                maxLines = 1
                                            )
                                        },
                                        modifier = Modifier
                                            .heightIn(min = maxOf(48.dp, dimens.chipHeight))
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
                            } else {
                                // Collapsible "خصم وضريبة" section with live active summary
                                DiscountTaxCollapsibleCard(
                                    expanded = discountTaxExpanded,
                                    onToggleExpand = { discountTaxExpanded = !discountTaxExpanded },
                                    currency = currency,
                                    grossAmount = grossAmount,
                                    itemDiscountsTotal = itemDiscountsTotal,
                                    totalDiscount = totalDiscount,
                                    preInvoiceDiscountBase = preInvoiceDiscountBase,
                                    discountInput = discountInput,
                                    discountInputError = discountInputError,
                                    isDiscountPercent = isDiscountPercent,
                                    effectiveTaxEnabled = effectiveTaxEnabled,
                                    taxEnabled = taxEnabled,
                                    taxPercent = taxPercent,
                                    taxAmount = taxAmount,
                                    notes = notes,
                                    onNotesChange = { notes = it },
                                    onSelectDiscountMode = { percent ->
                                        isDiscountPercent = percent
                                        val parsed = if (discountInput.isBlank()) 0.0
                                        else UnitPolicy.parseNonNegativeAmountOrNull(discountInput)
                                        if (parsed != null && (!percent || parsed <= 100.0)) {
                                            val newDisc = if (percent) {
                                                calcPercentAmount(preInvoiceDiscountBase, parsed)
                                            } else {
                                                round2(parsed)
                                            }
                                            viewModel.setPosDiscount(newDisc)
                                        }
                                    },
                                    onDiscountInputChange = { newText ->
                                        discountInput = newText
                                        val parsed = if (newText.isBlank()) 0.0
                                        else UnitPolicy.parseNonNegativeAmountOrNull(newText)
                                        if (parsed != null && (!isDiscountPercent || parsed <= 100.0)) {
                                            val computed = if (isDiscountPercent) {
                                                calcPercentAmount(preInvoiceDiscountBase, parsed)
                                            } else {
                                                round2(parsed)
                                            }
                                            viewModel.setPosDiscount(computed)
                                        }
                                    },
                                    onToggleTax = { enabled -> viewModel.togglePosTax(enabled) }
                                )
                            }

                            // Suggested merchant discount banner stays visible whenever applicable
                            val sugMerchantPct = suggestedDiscountPct
                            if (sugMerchantPct != null && sugMerchantPct > 0.0 && !merchantDiscountDismissed) {
                                MerchantDiscountBanner(
                                    suggestedPercent = sugMerchantPct,
                                    preInvoiceDiscountBase = preInvoiceDiscountBase,
                                    currency = currency,
                                    isApplied = appliedMerchantDiscountPct != null,
                                    canApplyDiscount = canApplyDiscount,
                                    onApply = { viewModel.applySuggestedMerchantDiscount() },
                                    onClear = { viewModel.clearAppliedMerchantDiscount() },
                                    onDismiss = { viewModel.dismissSuggestedMerchantDiscount() }
                                )
                            }

                            // Paid & Remaining inputs inside scrollable controls
                            if (!isSplitPaymentMode) {
                                SinglePaymentInputs(
                                    paidAmountInput = paidAmountInput,
                                    paidAmountError = paidAmountError,
                                    hasInvalidSinglePaid = hasInvalidSinglePaid,
                                    remaining = remaining,
                                    currency = currency,
                                    onPaidAmountChange = { paidAmountInput = it },
                                    onFullPayClick = {
                                        if (selectedMethod == "آجل (مديونية)") {
                                            selectedMethod = "نقدي"
                                        }
                                        paidAmountInput = String.format(Locale.US, "%.2f", grandTotal)
                                    }
                                )
                            } else {
                                SplitPaymentSection(
                                    splitLines = splitLines,
                                    splitPaidMethods = splitPaidMethods,
                                    accounts = accounts,
                                    grandTotal = grandTotal,
                                    splitDraftPaidSum = splitDraftPaidSum,
                                    splitRemaining = splitRemaining,
                                    splitExceedsTotal = splitExceedsTotal,
                                    currency = currency,
                                    onSplitLinesChange = { splitLines = it },
                                    onAddLine = {
                                        splitLineCounter += 1
                                        val defaultAccId = accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id
                                        val rem = round2((grandTotal - splitDraftPaidSum).coerceAtLeast(0.0))
                                        splitLines = splitLines + SplitPaymentDraftRow(
                                            rowId = splitLineCounter,
                                            method = "محفظة إلكترونية",
                                            accountId = defaultAccId,
                                            amountInput = if (rem > 0.001) String.format(Locale.US, "%.2f", rem) else "",
                                            tenderedInput = ""
                                        )
                                    }
                                )
                            }

                            if (showTenderedSection) {
                                CashTenderedSection(
                                    grandTotal = grandTotal,
                                    currency = currency,
                                    tenderedAmountInput = tenderedAmountInput,
                                    parsedTendered = parsedTendered,
                                    tenderedAmountError = tenderedAmountError,
                                    dimens = dimens,
                                    haptic = haptic,
                                    onTenderedChange = { tenderedAmountInput = it }
                                )
                            }

                            DeferredCustomerNotice(
                                isDeferredWithoutCustomer = isDeferredWithoutCustomer,
                                hasInvalidSinglePaid = hasInvalidSinglePaid,
                                isCurrentCustomerCash = isCurrentCustomerCash,
                                remaining = remaining,
                                selectedCustomer = selectedCustomer,
                                currency = currency,
                                onPickCustomer = {
                                    openPickerForDeferred = true
                                    showCustomerPicker = true
                                }
                            )
                        }
                    }
                }

                // 4. Fixed payment methods row pinned above sticky checkout bar
                if (cart.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 2.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 2.dp)
                            ) {
                                PaymentMethodsRow(
                                    paymentMethods = paymentMethods,
                                    selectedMethod = selectedMethod,
                                    isSplitPaymentMode = isSplitPaymentMode,
                                    isCurrentCustomerCash = isCurrentCustomerCash,
                                    dimens = dimens,
                                    onSelectMethod = { method ->
                                        isSplitPaymentMode = false
                                        if (method == "آجل (مديونية)" && isCurrentCustomerCash) {
                                            viewModel.showMessage("الدفع الآجل غير متاح للعميل النقدي. يرجى اختيار عميل مسجل أو تسجيل عميل جديد.")
                                            openPickerForDeferred = true
                                            showCustomerPicker = true
                                        } else {
                                            selectedMethod = method
                                            paidAmountInput = if (method == "آجل (مديونية)") {
                                                "0"
                                            } else {
                                                String.format(Locale.US, "%.2f", grandTotal)
                                            }
                                        }
                                    },
                                    onToggleSplit = {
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
                                                    amountInput = if (grandTotal > 0.0) String.format(Locale.US, "%.2f", round2(grandTotal / 2.0)) else "",
                                                    tenderedInput = ""
                                                ),
                                                SplitPaymentDraftRow(
                                                    rowId = 2,
                                                    method = secondMethod,
                                                    accountId = secondAccId,
                                                    amountInput = if (grandTotal > 0.0) String.format(Locale.US, "%.2f", round2(grandTotal - round2(grandTotal / 2.0))) else "",
                                                    tenderedInput = ""
                                                )
                                            )
                                        }
                                    }
                                )
                            }
                        }
                    }
                }

                // 5. Sticky bottom bar: net total + remaining credit + checkout button with active method
                StickyCheckoutBar(
                    grandTotal = grandTotal,
                    remaining = remaining,
                    currency = currency,
                    paymentMethodLabel = if (isSplitPaymentMode) SplitPaymentCalculator.MIXED_PAYMENT_LABEL else selectedMethod,
                    dimens = dimens,
                    selectedCustomer = selectedCustomer,
                    isCheckoutInProgress = isCheckoutInProgress,
                    hasInvalidSinglePaid = hasInvalidSinglePaid,
                    isDeferredWithoutCustomer = isDeferredWithoutCustomer,
                    enabled = !hasInvalidSinglePaid && discountInputError == null && tenderedAmountError == null &&
                        !isDeferredWithoutCustomer && !isCheckoutInProgress && !splitExceedsTotal && !splitHasInvalidLine,
                    isCompactWidth = isCompactWidth,
                    isLargeFont = isLargeFont,
                    onCheckoutClick = checkoutAction
                )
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
                    val tag = "خصم تاجر مقترح ${formatCurrencyAmount(appliedMerchantDiscountPct!!)}%"
                    if (notes.contains("خصم تاجر مقترح")) notes else if (notes.isBlank()) tag else "$notes | $tag"
                } else notes
                viewModel.setPosDiscount(invoiceDiscount, preserveMerchantSource = appliedMerchantDiscountPct != null)
                viewModel.checkoutSale(
                    paidAmount = paidAmount,
                    paymentMethod = if (isSplitPaymentMode) SplitPaymentCalculator.MIXED_PAYMENT_LABEL else selectedMethod,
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

/**
 * بطاقة صنف مضغوطة في سطرين اساسيين:
 * - السطر 1: الاسم (مع صورة مصغّرة/نوع إن لزم) + إجمالي السطر
 * - السطر 2: أداة الكمية + السعر وفئته + قائمة الخيارات الإضافية + زر الحذف
 * مع عرض شارات الخصم/الملاحظة/الخامات/الربح/التلميح فقط عند وجودها.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CartItemRow(
    item: CartItem,
    currency: String,
    canViewCost: Boolean = true,
    dimens: PosDimens = PosDimens.Normal,
    cashierMode: Boolean = false,
    showAdvancedItemOptions: Boolean = true,
    canChangePriceTier: Boolean = true,
    isLargeFont: Boolean = false,
    thumbHash: String? = null,
    mediaStorage: com.example.util.media.MediaStorage? = null,
    onPriceTierChange: (PriceTier) -> Unit = {},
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
    var showOptionsMenu by remember { mutableStateOf(false) }
    val effectiveCanViewCost = canViewCost && !cashierMode
    val appliedTier = PriceTier.fromString(item.priceTier)
    val hasExtraInfoRow = item.discount > 0 ||
        item.notes.isNotBlank() ||
        !item.priceTierHint.isNullOrBlank() ||
        ((isService || isCustomJob) && (item.customMaterials.isNotEmpty() || effectiveCanViewCost))

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            // Line 1: Name (+ optional thumb/type tag) and Subtotal
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!thumbHash.isNullOrBlank() && mediaStorage != null && !isCustomJob) {
                    com.example.ui.components.MediaLocalThumbBox(
                        thumbHash = thumbHash,
                        storage = mediaStorage,
                        contentDescriptionText = item.displayName,
                        size = 32.dp,
                        cornerRadius = 6.dp
                    ) {}
                }
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = item.displayName,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = if (isLargeFont) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isCustomJob || isService) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = if (isCustomJob) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            }
                        ) {
                            Text(
                                text = if (isCustomJob) "مخصص" else "خدمة",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isCustomJob) {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
                Text(
                    text = String.format(Locale.US, "%.2f %s", item.subtotal, currency),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
            }

            // Line 2: Quantity stepper, unit price + tier badge, options menu, and delete
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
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

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = String.format(Locale.US, "%.2f", item.unitPrice),
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!isCustomJob) {
                        Box {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = when (appliedTier) {
                                    PriceTier.WHOLESALE -> MaterialTheme.colorScheme.secondaryContainer
                                    PriceTier.SPECIAL -> MaterialTheme.colorScheme.tertiaryContainer
                                    PriceTier.RETAIL -> MaterialTheme.colorScheme.surfaceContainerHighest
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clickable(enabled = canChangePriceTier) { showTierMenu = true }
                                    .testTag("cart_item_tier_badge_${item.product.id}")
                            ) {
                                Text(
                                    text = appliedTier.labelAr,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = when (appliedTier) {
                                        PriceTier.WHOLESALE -> MaterialTheme.colorScheme.onSecondaryContainer
                                        PriceTier.SPECIAL -> MaterialTheme.colorScheme.onTertiaryContainer
                                        PriceTier.RETAIL -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = showTierMenu,
                                onDismissRequest = { showTierMenu = false }
                            ) {
                                PriceTier.entries.forEach { tier ->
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
                }

                if (showAdvancedItemOptions || isService || isCustomJob) {
                    Box {
                        IconButton(
                            onClick = { showOptionsMenu = true },
                            modifier = Modifier.testTag("cart_item_options_button_${item.product.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "خيارات الصنف",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = showOptionsMenu,
                            onDismissRequest = { showOptionsMenu = false }
                        ) {
                            if (showAdvancedItemOptions) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            if (item.discount > 0) "تعديل الخصم (-${String.format(Locale.US, "%.2f", item.discount)})"
                                            else "خصم على الصنف"
                                        )
                                    },
                                    leadingIcon = { Icon(Icons.Default.Percent, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    onClick = {
                                        showOptionsMenu = false
                                        showItemDiscountDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (item.notes.isBlank()) "إضافة ملاحظة" else "تعديل الملاحظة") },
                                    leadingIcon = { Icon(Icons.Default.EditNote, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    onClick = {
                                        showOptionsMenu = false
                                        showItemNoteDialog = true
                                    }
                                )
                            }
                            if ((isService || isCustomJob) && showAdvancedItemOptions) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            if (item.customMaterials.isEmpty()) "تحديد الخامات"
                                            else "الخامات (${item.customMaterials.size})"
                                        )
                                    },
                                    leadingIcon = { Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    onClick = {
                                        showOptionsMenu = false
                                        onManageMaterials()
                                    }
                                )
                            }
                            if (!isCustomJob && canChangePriceTier) {
                                DropdownMenuItem(
                                    text = { Text("فئة السعر (${appliedTier.labelAr})") },
                                    leadingIcon = { Icon(Icons.Default.LocalOffer, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    onClick = {
                                        showOptionsMenu = false
                                        showTierMenu = true
                                    }
                                )
                            }
                        }
                    }
                }

                IconButton(
                    onClick = onRemove,
                    modifier = Modifier.testTag("cart_item_remove_${item.product.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "حذف الصنف",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Optional compact chips row shown ONLY when extra metadata/options are active
            if (hasExtraInfoRow) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 8.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (item.discount > 0 && showAdvancedItemOptions) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clickable { showItemDiscountDialog = true }
                        ) {
                            Text(
                                text = "خصم: -%.2f %s".format(item.discount, currency),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (item.notes.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clickable { showItemNoteDialog = true }
                                .testTag("cart_item_note_button_${item.product.id}")
                        ) {
                            Text(
                                text = "ملاحظة: ${item.notes}",
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if ((isService || isCustomJob) && item.customMaterials.isNotEmpty() && showAdvancedItemOptions) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clickable { onManageMaterials() }
                        ) {
                            Text(
                                text = "الخامات (${item.customMaterials.size})",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if ((isService || isCustomJob) && effectiveCanViewCost) {
                        Text(
                            text = if (item.hasKnownCost) "ربح: %.2f %s".format(item.profit, currency) else "الربح غير مكتمل",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (item.hasKnownCost) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.align(Alignment.CenterVertically)
                        )
                    }
                    if (!item.priceTierHint.isNullOrBlank()) {
                        Text(
                            text = item.priceTierHint,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier
                                .align(Alignment.CenterVertically)
                                .testTag("cart_item_tier_hint_${item.product.id}")
                        )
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
        val itemTotal = calcLineGross(item.unitPrice, item.quantity)

        AlertDialog(
            onDismissRequest = { showItemDiscountDialog = false },
            title = { Text("خصم على: ${item.displayName}", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("إجمالي الصنف قبل الخصم: %.2f %s".format(itemTotal, currency), style = MaterialTheme.typography.bodySmall)
                    val parsedItemDisc = if (inputVal.isBlank()) 0.0
                    else UnitPolicy.parseNonNegativeAmountOrNull(inputVal)
                    val itemDiscError = when {
                        inputVal.isBlank() -> null
                        parsedItemDisc == null -> "صيغة الخصم غير صالحة"
                        isPercent && parsedItemDisc > 100.0 -> "النسبة بين 0 و 100"
                        else -> null
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Row(modifier = Modifier.padding(2.dp)) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (!isPercent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clickable { isPercent = false }
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                                    ) {
                                        Text(
                                            text = currency,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (!isPercent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (isPercent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clickable { isPercent = true }
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                    ) {
                                        Text(
                                            text = "%",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isPercent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                        OutlinedTextField(
                            value = inputVal,
                            onValueChange = { inputVal = it },
                            placeholder = { Text("0.0") },
                            isError = itemDiscError != null,
                            supportingText = itemDiscError?.let { err -> { Text(err) } },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("cart_item_discount_input"),
                            singleLine = true
                        )
                    }
                }
            },
            confirmButton = {
                val parsedItemDisc = if (inputVal.isBlank()) 0.0
                else UnitPolicy.parseNonNegativeAmountOrNull(inputVal)
                val itemDiscValid = parsedItemDisc != null && (!isPercent || parsedItemDisc <= 100.0)
                Button(
                    onClick = {
                        val num = parsedItemDisc ?: return@Button
                        if (isPercent && num > 100.0) return@Button
                        val finalD = if (isPercent) {
                            calcPercentAmount(itemTotal, num).coerceIn(0.0, itemTotal)
                        } else {
                            round2(num).coerceIn(0.0, itemTotal)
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

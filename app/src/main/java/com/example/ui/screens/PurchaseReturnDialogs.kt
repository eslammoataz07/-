package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.*
import com.example.ui.MainViewModel
import com.example.ui.components.StatusBadge
import com.example.ui.components.dialogMaxWidth
import com.example.util.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CreatePurchaseReturnDialog(
    purchase: PurchaseEntity,
    viewModel: MainViewModel,
    currency: String,
    onDismiss: () -> Unit,
    onSuccess: (ReturnEntity) -> Unit = {}
) {
    val isInProgress by viewModel.isPurchaseReturnInProgress.collectAsStateWithLifecycle()
    val products by viewModel.products.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val productsById = remember(products) { products.associateBy { it.id } }

    var purchaseItems by remember(purchase.id) { mutableStateOf<List<PurchaseItemEntity>>(emptyList()) }
    var priorActiveReturns by remember(purchase.id) { mutableStateOf<List<ReturnEntity>>(emptyList()) }
    var priorActiveItems by remember(purchase.id) { mutableStateOf<List<ReturnItemEntity>>(emptyList()) }
    var isLoaded by remember(purchase.id) { mutableStateOf(false) }

    val returnQuantities = remember(purchase.id) { mutableStateMapOf<String, Double>() }
    var reason by remember(purchase.id) { mutableStateOf("") }
    var refundMode by remember(purchase.id) { mutableStateOf(PurchaseReturnCalculator.MODE_AUTO) }
    var selectedAccountId by remember(purchase.id) {
        mutableStateOf(purchase.accountId.orEmpty())
    }
    var accountMenuExpanded by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    val attemptReturnId = remember(purchase.id) { UUID.randomUUID().toString() }

    LaunchedEffect(purchase.id) {
        val details = viewModel.getPurchaseDetails(purchase.id)
        purchaseItems = details.second
        priorActiveReturns = viewModel.getActivePurchaseReturnsForInvoice(purchase.id)
        priorActiveItems = viewModel.getReturnedItemsForPurchase(purchase.id)
        if (selectedAccountId.isBlank()) {
            selectedAccountId = accounts.firstOrNull { it.isDefault }?.id
                ?: accounts.firstOrNull()?.id.orEmpty()
        }
        isLoaded = true
    }

    LaunchedEffect(accounts) {
        if (selectedAccountId.isBlank() && accounts.isNotEmpty()) {
            selectedAccountId = accounts.firstOrNull { it.isDefault }?.id ?: accounts.first().id
        }
    }

    val hasRegisteredSupplier = !purchase.supplierId.isNullOrBlank()
    val priorReturnedTotal = remember(priorActiveReturns) { sumMoney(priorActiveReturns.map { it.totalAmount }) }
    val priorCashRefunded = remember(priorActiveReturns) { sumMoney(priorActiveReturns.map { it.cashRefunded }) }

    val requestedLines = remember(returnQuantities.toMap(), purchaseItems) {
        purchaseItems.mapNotNull { pItem ->
            val q = UnitPolicy.roundQty(returnQuantities[pItem.id] ?: 0.0)
            if (q > 0.0001) {
                PurchaseReturnLineInput(purchaseItemId = pItem.id, requestedQuantity = q)
            } else null
        }
    }

    val previewCalc = remember(purchase, purchaseItems, priorActiveItems, priorReturnedTotal, requestedLines) {
        runCatching {
            PurchaseReturnCalculator.calculate(
                purchase = purchase,
                purchaseItems = purchaseItems,
                priorReturnedItems = priorActiveItems,
                priorReturnedTotal = priorReturnedTotal,
                requestedLines = requestedLines
            )
        }.getOrNull()
    }

    val previewError = remember(purchase, purchaseItems, priorActiveItems, priorReturnedTotal, requestedLines) {
        if (requestedLines.isEmpty()) null
        else runCatching {
            PurchaseReturnCalculator.calculate(
                purchase = purchase,
                purchaseItems = purchaseItems,
                priorReturnedItems = priorActiveItems,
                priorReturnedTotal = priorReturnedTotal,
                requestedLines = requestedLines
            )
        }.exceptionOrNull()?.message
    }

    val previewSettlement = remember(previewCalc, purchase, priorCashRefunded, refundMode, hasRegisteredSupplier) {
        val total = previewCalc?.totalRefund ?: 0.0
        if (total <= 0.0) {
            PurchaseReturnSettlement(0.0, 0.0, 0.0, 0.0)
        } else {
            runCatching {
                PurchaseReturnCalculator.computeSettlement(
                    totalRefund = total,
                    purchaseRemainingUnpaid = round2(purchase.remainingAmount.coerceAtLeast(0.0)),
                    purchasePaidTotal = round2((purchase.paidAmount - priorCashRefunded).coerceAtLeast(0.0)),
                    refundMode = refundMode,
                    hasRegisteredSupplier = hasRegisteredSupplier
                )
            }.getOrNull()
        }
    }

    val selectedAccount = accounts.find { it.id == selectedAccountId }
    val needsAccount = (previewSettlement?.cashRefunded ?: 0.0) > 0.005

    Dialog(onDismissRequest = { if (!isInProgress) onDismiss() }) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .fillMaxHeight(0.9f)
                .testTag("create_purchase_return_dialog")
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "مرتجع مشتريات #${InvoiceNumbering.format(purchase.invoiceNumber)}",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "المورد: ${purchase.supplierName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = { if (!isInProgress) onDismiss() },
                        enabled = !isInProgress
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                if (!isLoaded) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(purchaseItems, key = { it.id }) { pItem ->
                            val alreadyRet = priorActiveItems
                                .filter { it.saleItemId == pItem.id }
                                .sumOf { it.quantity }
                            val returnable = UnitPolicy.roundQty((pItem.quantity - alreadyRet).coerceAtLeast(0.0))
                            val currentQty = returnQuantities[pItem.id] ?: 0.0
                            val prod = productsById[pItem.productId]
                            val allowDecimal = prod?.allowDecimalQty ?: UnitPolicy.hasFractionalPart(pItem.quantity)
                            val step = if (allowDecimal) 0.5 else 1.0

                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = pItem.productName,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = "${round2(pItem.unitBuyPrice)} $currency",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Text(
                                        text = "مشتراة: ${UnitPolicy.formatQty(pItem.quantity)} • مرتجع سابق: ${UnitPolicy.formatQty(alreadyRet)} • متاح: ${UnitPolicy.formatQty(returnable)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (returnable > 0.0001) {
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            OutlinedIconButton(
                                                onClick = {
                                                    if (!isInProgress) {
                                                        returnQuantities[pItem.id] = UnitPolicy.roundQty(
                                                            (currentQty - step).coerceIn(0.0, returnable)
                                                        )
                                                    }
                                                },
                                                enabled = !isInProgress && currentQty > 0.0,
                                                modifier = Modifier.testTag("pr_dec_${pItem.id}")
                                            ) {
                                                Icon(Icons.Default.Remove, contentDescription = "إنقاص")
                                            }
                                            Text(
                                                text = UnitPolicy.formatQty(currentQty),
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.widthIn(min = 36.dp)
                                            )
                                            OutlinedIconButton(
                                                onClick = {
                                                    if (!isInProgress) {
                                                        returnQuantities[pItem.id] = UnitPolicy.roundQty(
                                                            (currentQty + step).coerceIn(0.0, returnable)
                                                        )
                                                    }
                                                },
                                                enabled = !isInProgress && currentQty < returnable - 0.0001,
                                                modifier = Modifier.testTag("pr_inc_${pItem.id}")
                                            ) {
                                                Icon(Icons.Default.Add, contentDescription = "زيادة")
                                            }
                                            Spacer(modifier = Modifier.weight(1f))
                                            TextButton(
                                                onClick = {
                                                    if (!isInProgress) {
                                                        returnQuantities[pItem.id] = returnable
                                                    }
                                                },
                                                enabled = !isInProgress,
                                                modifier = Modifier.testTag("pr_max_${pItem.id}")
                                            ) {
                                                Text("الكل", fontSize = 12.sp)
                                            }
                                        }
                                    } else {
                                        Text(
                                            text = "تم إرجاع كامل كمية هذا الصنف مسبقاً",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.outline
                                        )
                                    }
                                }
                            }
                        }

                        item {
                            Spacer(modifier = Modifier.height(4.dp))
                            OutlinedTextField(
                                value = reason,
                                onValueChange = { reason = it },
                                label = { Text("سبب المرتجع") },
                                placeholder = { Text("مثال: تالف، خطأ توريد، منتهي الصلاحية") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("purchase_return_reason_input"),
                                enabled = !isInProgress,
                                singleLine = true
                            )
                        }

                        item {
                            Text("طريقة التسوية المالية:", style = MaterialTheme.typography.labelLarge)
                            Spacer(modifier = Modifier.height(4.dp))
                            val modes = buildList {
                                add(PurchaseReturnCalculator.MODE_AUTO to "تلقائي")
                                if (hasRegisteredSupplier) {
                                    add(PurchaseReturnCalculator.MODE_DEBT_OFFSET to "خصم من الدين")
                                }
                                add(PurchaseReturnCalculator.MODE_CASH to "رد نقدي")
                                if (hasRegisteredSupplier) {
                                    add(PurchaseReturnCalculator.MODE_SUPPLIER_CREDIT to "رصيد دائن")
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                modes.forEach { (key, label) ->
                                    FilterChip(
                                        selected = refundMode == key,
                                        onClick = { if (!isInProgress) refundMode = key },
                                        enabled = !isInProgress,
                                        label = { Text(label, fontSize = 12.sp) },
                                        modifier = Modifier.testTag("pr_mode_$key")
                                    )
                                }
                            }
                        }

                        if (needsAccount) {
                            item {
                                ExposedDropdownMenuBox(
                                    expanded = accountMenuExpanded,
                                    onExpandedChange = { if (!isInProgress) accountMenuExpanded = it }
                                ) {
                                    OutlinedTextField(
                                        value = selectedAccount?.name ?: "اختر الخزينة لاستلام الرد",
                                        onValueChange = {},
                                        readOnly = true,
                                        label = { Text("خزينة الاستلام النقدي") },
                                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = accountMenuExpanded) },
                                        modifier = Modifier
                                            .menuAnchor()
                                            .fillMaxWidth()
                                            .testTag("purchase_return_account_picker")
                                    )
                                    ExposedDropdownMenu(
                                        expanded = accountMenuExpanded,
                                        onDismissRequest = { accountMenuExpanded = false }
                                    ) {
                                        accounts.forEach { acc ->
                                            DropdownMenuItem(
                                                text = { Text("${acc.name} (${String.format(Locale.US, "%.2f", acc.balance)} $currency)") },
                                                onClick = {
                                                    selectedAccountId = acc.id
                                                    accountMenuExpanded = false
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            if (previewError != null) {
                                Text(
                                    text = previewError,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            } else if (previewSettlement != null && previewSettlement.totalRefund > 0.0) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        SummaryRow("إجمالي قيمة المرتجع", previewSettlement.totalRefund, currency, bold = true)
                                        SummaryRow("الخصم من الدين", previewSettlement.debtOffset, currency)
                                        SummaryRow("النقدي للخزينة", previewSettlement.cashRefunded, currency)
                                        SummaryRow("الرصيد الدائن عند المورد", previewSettlement.creditIssued, currency)
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = {
                            if (!isInProgress && requestedLines.isNotEmpty() && previewSettlement != null) {
                                showConfirm = true
                            }
                        },
                        enabled = !isInProgress &&
                            requestedLines.isNotEmpty() &&
                            previewError == null &&
                            previewSettlement != null &&
                            (!needsAccount || selectedAccount != null),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("purchase_return_submit_button")
                    ) {
                        if (isInProgress) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("جاري تسجيل المرتجع...")
                        } else {
                            Icon(Icons.Default.AssignmentReturn, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("مراجعة وتأكيد المرتجع")
                        }
                    }
                }
            }
        }
    }

    if (showConfirm && previewSettlement != null) {
        val itemsPayload = requestedLines.mapNotNull { line ->
            val pItem = purchaseItems.find { it.id == line.purchaseItemId } ?: return@mapNotNull null
            ReturnItemEntity(
                productId = pItem.productId,
                productName = pItem.productName,
                quantity = line.requestedQuantity,
                unitPrice = pItem.unitBuyPrice,
                saleItemId = pItem.id,
                itemType = ItemType.PRODUCT.name,
                unitCost = pItem.unitBuyPrice
            )
        }
        AlertDialog(
            onDismissRequest = { if (!isInProgress) showConfirm = false },
            title = { Text("تأكيد مرتجع المشتريات", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    buildString {
                        appendLine("فاتورة شراء #${InvoiceNumbering.format(purchase.invoiceNumber)} — ${purchase.supplierName}")
                        appendLine("إجمالي القيمة: ${String.format(Locale.US, "%.2f", previewSettlement.totalRefund)} $currency")
                        appendLine("• الخصم من الدين: ${String.format(Locale.US, "%.2f", previewSettlement.debtOffset)} $currency")
                        appendLine("• النقدي للخزينة: ${String.format(Locale.US, "%.2f", previewSettlement.cashRefunded)} $currency")
                        appendLine("• الرصيد الدائن: ${String.format(Locale.US, "%.2f", previewSettlement.creditIssued)} $currency")
                    }.trim()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isInProgress) return@Button
                        showConfirm = false
                        viewModel.createPurchaseReturn(
                            purchaseId = purchase.id,
                            itemsToReturn = itemsPayload,
                            reason = reason.ifBlank { "مرتجع للمورد" },
                            refundAccountId = if (needsAccount) selectedAccountId else null,
                            refundMode = refundMode,
                            returnId = attemptReturnId,
                            onSuccess = { created ->
                                onSuccess(created)
                                onDismiss()
                            }
                        )
                    },
                    enabled = !isInProgress,
                    modifier = Modifier.testTag("purchase_return_confirm_button")
                ) {
                    Text("تأكيد نهائي")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showConfirm = false },
                    enabled = !isInProgress
                ) {
                    Text("تراجع")
                }
            }
        )
    }
}

@Composable
private fun SummaryRow(label: String, amount: Double, currency: String, bold: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            style = MaterialTheme.typography.bodySmall
        )
        Text(
            text = String.format(Locale.US, "%.2f %s", amount, currency),
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
fun PurchaseReturnReceiptDialog(
    returnEntity: ReturnEntity,
    viewModel: MainViewModel,
    settings: StoreSettingsEntity,
    isVoided: Boolean = false,
    canVoid: Boolean = false,
    onDismiss: () -> Unit,
    onVoided: () -> Unit = {}
) {
    val context = LocalContext.current
    val currency = settings.currencySymbol.ifBlank { "ج.م" }
    val suppliers by viewModel.suppliers.collectAsStateWithLifecycle()
    val supplierPhone = remember(suppliers, returnEntity.entityId) {
        suppliers.find { it.id == returnEntity.entityId }?.phone.orEmpty()
    }
    var items by remember(returnEntity.id) { mutableStateOf<List<ReturnItemEntity>>(emptyList()) }
    var showVoidDialog by remember { mutableStateOf(false) }
    var voidReason by remember { mutableStateOf("") }
    val dateStr = remember(returnEntity.createdAt) {
        SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(Date(returnEntity.createdAt))
    }

    LaunchedEffect(returnEntity.id) {
        items = viewModel.getReturnItemsByReturnId(returnEntity.id)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .testTag("purchase_return_receipt_dialog")
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "مرتجع مشتريات RET-${InvoiceNumbering.format(returnEntity.returnNumber)}",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        if (isVoided) {
                            StatusBadge(text = "ملغي", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                Text("فاتورة الشراء الأصلية: #${InvoiceNumbering.format(returnEntity.originalInvoiceNumber)}", style = MaterialTheme.typography.bodySmall)
                Text("المورد: ${returnEntity.entityName}", fontWeight = FontWeight.SemiBold)
                Text("التاريخ: $dateStr • المستخدم: ${returnEntity.userName}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (returnEntity.reason.isNotBlank()) {
                    Text("السبب: ${returnEntity.reason}", style = MaterialTheme.typography.bodySmall)
                }

                HorizontalDivider()

                items.forEach { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${item.productName} (${UnitPolicy.formatQty(item.quantity)} × ${round2(item.unitPrice)})",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f %s", item.subtotal, currency),
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }

                HorizontalDivider()
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        SummaryRow("إجمالي المرتجع", returnEntity.totalAmount, currency, bold = true)
                        if (returnEntity.debtOffset > 0.005) SummaryRow("خصم من الدين", returnEntity.debtOffset, currency)
                        if (returnEntity.cashRefunded > 0.005) SummaryRow("رد نقدي للخزينة", returnEntity.cashRefunded, currency)
                        if (returnEntity.creditIssued > 0.005) SummaryRow("رصيد دائن عند المورد", returnEntity.creditIssued, currency)
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = {
                            val text = SupplierReceiptGenerator.formatPurchaseReturnWhatsAppText(
                                ret = returnEntity,
                                items = items,
                                settings = settings,
                                isVoided = isVoided
                            )
                            WhatsAppLauncher.openChat(
                                context = context,
                                rawPhone = supplierPhone,
                                message = text,
                                defaultCountryCode = settings.defaultCountryCode,
                                allowEmptyPhone = true,
                                onError = { viewModel.showMessage(it) }
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B5E20)),
                        modifier = Modifier.weight(1f).testTag("pr_receipt_whatsapp_btn")
                    ) {
                        Icon(Icons.Default.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("واتساب", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            val file = SupplierReceiptGenerator.generatePurchaseReturnPdf(
                                context = context,
                                ret = returnEntity,
                                items = items,
                                settings = settings,
                                isVoided = isVoided,
                                thermal80mm = false
                            )
                            if (file != null) {
                                ShareHelper.sharePdfFile(context, file, "مرتجع مشتريات RET-${InvoiceNumbering.format(returnEntity.returnNumber)}")
                            } else {
                                viewModel.showMessage("تعذر إنشاء ملف PDF للمرتجع")
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("pr_receipt_pdf_btn")
                    ) {
                        Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("PDF", fontSize = 12.sp)
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = {
                            val file = SupplierReceiptGenerator.generatePurchaseReturnPdf(
                                context = context,
                                ret = returnEntity,
                                items = items,
                                settings = settings,
                                isVoided = isVoided,
                                thermal80mm = true
                            )
                            if (file != null) {
                                ShareHelper.sharePdfFile(context, file, "حراري مرتجع مشتريات RET-${InvoiceNumbering.format(returnEntity.returnNumber)}")
                            } else {
                                viewModel.showMessage("تعذر إنشاء الإيصال الحراري للمرتجع")
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("pr_receipt_thermal_btn")
                    ) {
                        Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("حراري 80مم", fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            val file = SupplierReceiptGenerator.generatePurchaseReturnPdf(
                                context = context,
                                ret = returnEntity,
                                items = items,
                                settings = settings,
                                isVoided = isVoided,
                                thermal80mm = false
                            )
                            if (file != null) {
                                ShareHelper.sharePdfToWhatsApp(
                                    context = context,
                                    file = file,
                                    title = "مرتجع مشتريات RET-${InvoiceNumbering.format(returnEntity.returnNumber)}",
                                    recipientPhone = supplierPhone.ifBlank { null },
                                    defaultCountryCode = settings.defaultCountryCode
                                )
                            } else {
                                viewModel.showMessage("تعذر إنشاء ملف PDF للمرتجع")
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("pr_receipt_wa_pdf_btn")
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("PDF واتساب", fontSize = 11.sp)
                    }
                }

                if (canVoid && !isVoided) {
                    OutlinedButton(
                        onClick = { showVoidDialog = true },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth().testTag("pr_receipt_void_btn")
                    ) {
                        Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("إلغاء مرتجع المشتريات")
                    }
                }
            }
        }
    }

    if (showVoidDialog) {
        AlertDialog(
            onDismissRequest = { showVoidDialog = false },
            title = { Text("إلغاء مرتجع المشتريات؟", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("سيتم استرجاع الكميات للمخزون وعكس القيود المالية وحساب المورد. يرجى كتابة سبب الإلغاء:")
                    OutlinedTextField(
                        value = voidReason,
                        onValueChange = { voidReason = it },
                        label = { Text("سبب الإلغاء (إلزامي)") },
                        modifier = Modifier.fillMaxWidth().testTag("pr_void_reason_input"),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.voidPurchaseReturn(
                            returnId = returnEntity.id,
                            reason = voidReason.trim(),
                            onSuccess = {
                                showVoidDialog = false
                                onVoided()
                                onDismiss()
                            }
                        )
                    },
                    enabled = voidReason.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("pr_void_confirm_btn")
                ) {
                    Text("تأكيد الإلغاء")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showVoidDialog = false }) { Text("تراجع") }
            }
        )
    }
}

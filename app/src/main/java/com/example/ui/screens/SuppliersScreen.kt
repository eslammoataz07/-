package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.model.AccountEntity
import com.example.data.model.Permissions
import com.example.data.model.PurchaseEntity
import com.example.data.model.ReturnEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SupplierEntity
import com.example.data.repository.SupplierPaymentReceipt
import com.example.ui.MainViewModel
import com.example.ui.components.EmptyState
import com.example.ui.components.FabSafeAnimatedVisibility
import com.example.ui.components.StatusBadge
import com.example.ui.components.dialogMaxWidth
import com.example.ui.components.fabSafeBottomPadding
import com.example.ui.components.rememberFabVisibility
import com.example.util.InvoiceNumbering
import com.example.util.PhoneNumberFormatter
import com.example.util.ShareHelper
import com.example.util.SupplierReceiptGenerator
import com.example.util.WhatsAppLauncher
import com.example.util.round2
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SuppliersScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    val context = LocalContext.current

    val suppliers by viewModel.suppliers.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val isSupplierPaymentInProgress by viewModel.isSupplierPaymentInProgress.collectAsStateWithLifecycle()
    val cloudSyncState by viewModel.cloudSyncManager.state.collectAsStateWithLifecycle()
    val pendingSupplierIds = cloudSyncState.pendingRowIdsByTable[com.example.cloud.SyncTableRegistry.TABLE_SUPPLIERS].orEmpty()
    val currency = settings?.currencySymbol ?: "ج.م"
    val canManageSuppliers = currentUser?.hasPermission(Permissions.SUPPLIERS_MANAGE) == true

    var search by remember { mutableStateOf("") }
    var selectedActiveFilter by remember { mutableStateOf("ACTIVE") } // ACTIVE (default: نشط), ALL (الكل), INACTIVE (معطل)
    var supplierToEdit by remember { mutableStateOf<SupplierEntity?>(null) }
    var isNewSupplier by remember { mutableStateOf(false) }
    var showSupplierDialog by remember { mutableStateOf(false) }
    var supplierForPayment by remember { mutableStateOf<SupplierEntity?>(null) }
    var supplierForStatement by remember { mutableStateOf<SupplierEntity?>(null) }
    var voucherToView by remember { mutableStateOf<SupplierPaymentReceipt?>(null) }
    var voucherToVoid by remember { mutableStateOf<SupplierPaymentReceipt?>(null) }

    val coroutineScope = rememberCoroutineScope()
    var supplierToDeleteSafely by remember { mutableStateOf<SupplierEntity?>(null) }
    var supplierBlockedFromDelete by remember { mutableStateOf<SupplierEntity?>(null) }

    val filtered = remember(suppliers, search, selectedActiveFilter) {
        suppliers.filter { s ->
            val matchActive = when (selectedActiveFilter) {
                "ACTIVE" -> s.isActive
                "INACTIVE" -> !s.isActive
                else -> true
            }
            val matchQuery = search.isBlank() || s.name.contains(search, ignoreCase = true) || s.phone.contains(search)
            matchActive && matchQuery
        }
    }

    val listState = rememberLazyListState()
    val fabVisible = rememberFabVisibility(listState)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("إدارة الموردين والمستحقات", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                }
            )
        },
        floatingActionButton = {
            FabSafeAnimatedVisibility(visible = fabVisible) {
                FloatingActionButton(
                    onClick = {
                        supplierToEdit = SupplierEntity(name = "")
                        isNewSupplier = true
                        showSupplierDialog = true
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.testTag("add_supplier_fab")
                ) {
                    Icon(Icons.Default.Add, contentDescription = "إضافة مورد")
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .testTag("suppliers_screen")
        ) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("بحث عن مورد بالاسم أو الهاتف...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (search.isNotEmpty()) {
                        IconButton(onClick = { search = "" }) { Icon(Icons.Default.Close, contentDescription = null) }
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("supplier_search_input"),
                shape = RoundedCornerShape(12.dp),
                singleLine = true
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Active / Inactive / All Status Filter (الافتراضي: نشط فقط)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                FilterChip(
                    selected = selectedActiveFilter == "ACTIVE",
                    onClick = { selectedActiveFilter = "ACTIVE" },
                    label = { Text("النشط (${suppliers.count { it.isActive }})") }
                )
                FilterChip(
                    selected = selectedActiveFilter == "ALL",
                    onClick = { selectedActiveFilter = "ALL" },
                    label = { Text("الكل (${suppliers.size})") }
                )
                FilterChip(
                    selected = selectedActiveFilter == "INACTIVE",
                    onClick = { selectedActiveFilter = "INACTIVE" },
                    label = { Text("معطل (${suppliers.count { !it.isActive }})") }
                )
            }

            if (filtered.isEmpty()) {
                EmptyState(
                    icon = Icons.Default.LocalShipping,
                    title = "لا يوجد موردون مطابقون",
                    message = if (selectedActiveFilter == "INACTIVE") "لا يوجد موردون معطلون" else "أضف بيانات الموردين لمتابعة فواتير التوريد والمديونيات المستحقة",
                    actionText = "إضافة مورد جديد",
                    onActionClick = {
                        supplierToEdit = SupplierEntity(name = "")
                        isNewSupplier = true
                        showSupplierDialog = true
                    }
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(bottom = fabSafeBottomPadding()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(filtered, key = { it.id }, contentType = { "supplier" }) { supplier ->
                        SupplierRowCard(
                            supplier = supplier,
                            currency = currency,
                            isPendingSync = supplier.id in pendingSupplierIds,
                            onEdit = {
                                supplierToEdit = supplier
                                isNewSupplier = false
                                showSupplierDialog = true
                            },
                            onToggleActive = { viewModel.toggleSupplierActive(supplier) },
                            onDelete = {
                                coroutineScope.launch {
                                    val hasHistory = viewModel.supplierHasHistory(supplier.id)
                                    if (hasHistory) {
                                        supplierBlockedFromDelete = supplier
                                    } else {
                                        supplierToDeleteSafely = supplier
                                    }
                                }
                            },
                            onPayment = { supplierForPayment = supplier },
                            onStatement = { supplierForStatement = supplier },
                            onWhatsApp = {
                                com.example.util.WhatsAppLauncher.openChat(
                                    context = context,
                                    rawPhone = supplier.phone,
                                    defaultCountryCode = settings?.defaultCountryCode ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE,
                                    allowEmptyPhone = false,
                                    onError = { viewModel.showMessage(it) }
                                )
                            }
                        )
                    }
                }
            }
        }
    }

    // Dialog 1: Supplier Blocked From Delete because of History
    supplierBlockedFromDelete?.let { supp ->
        AlertDialog(
            onDismissRequest = { supplierBlockedFromDelete = null },
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFED6C02)) },
            title = { Text("تعذر حذف المورد نهائياً", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text("المورد '${supp.name}' لديه معاملات سابقة (فواتير شراء، مدفوعات، أو رصيد مستحق).")
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "لحماية السجلات المحاسبية وتكاليف المخزون لا يمكن حذفه نهائياً.\nيمكنك تعطيل المورد حتى لا يظهر في فواتير الشراء الجديدة مع الحفاظ على كافة فواتيره القديمة وكشف حسابه.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.toggleSupplierActive(supp)
                        supplierBlockedFromDelete = null
                    }
                ) {
                    Text(if (supp.isActive) "تعطيل المورد الآن" else "المورد معطل بالفعل")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { supplierBlockedFromDelete = null }) {
                    Text("إلغاء")
                }
            }
        )
    }

    // Dialog 2: Safe Confirmation Dialog for Brand New Supplier (No History)
    supplierToDeleteSafely?.let { supp ->
        AlertDialog(
            onDismissRequest = { supplierToDeleteSafely = null },
            icon = { Icon(Icons.Default.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("⚠️ حذف المورد؟", fontWeight = FontWeight.Bold) },
            text = {
                Text("هل أنت متأكد من حذف المورد:\n\n'${supp.name}'؟\n\nلا يمكن التراجع عن هذه العملية.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteSupplier(supp)
                        supplierToDeleteSafely = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("حذف")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { supplierToDeleteSafely = null }) {
                    Text("إلغاء")
                }
            }
        )
    }

    if (showSupplierDialog && supplierToEdit != null) {
        SupplierFormDialog(
            supplier = supplierToEdit!!,
            isNew = isNewSupplier,
            defaultCountryCode = settings?.defaultCountryCode ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE,
            onDismiss = { showSupplierDialog = false },
            onSave = { updated ->
                viewModel.saveSupplier(updated) { showSupplierDialog = false }
            }
        )
    }

    supplierForPayment?.let { supplier ->
        val openPurchasesForSupplier by remember(supplier.id) {
            viewModel.getOpenPurchasesForSupplierFlow(supplier.id)
        }.collectAsStateWithLifecycle(initialValue = emptyList())

        SupplierPaymentDialog(
            supplier = supplier,
            accounts = accounts,
            currency = currency,
            openPurchases = openPurchasesForSupplier,
            isSubmitting = isSupplierPaymentInProgress,
            onDismiss = { supplierForPayment = null },
            onConfirmWithDetails = { amount, accountId, notes, paymentMethod, paymentDateMillis, targetPurchaseId ->
                viewModel.recordSupplierPayment(
                    supplierId = supplier.id,
                    amount = amount,
                    accountId = accountId,
                    notes = notes,
                    paymentDate = paymentDateMillis,
                    paymentMethod = paymentMethod,
                    targetPurchaseId = targetPurchaseId,
                    onReceipt = { receipt ->
                        supplierForPayment = null
                        voucherToView = receipt
                    }
                )
            }
        )
    }

    supplierForStatement?.let { supplier ->
        SupplierStatementDialog(
            supplier = supplier,
            viewModel = viewModel,
            currency = currency,
            onOpenVoucher = { voucher -> voucherToView = voucher },
            onDismiss = { supplierForStatement = null }
        )
    }

    voucherToView?.let { receipt ->
        SupplierPaymentReceiptDialog(
            receipt = receipt,
            settings = settings ?: StoreSettingsEntity(),
            canVoid = canManageSuppliers,
            onDismiss = { voucherToView = null },
            onVoidRequested = { voucherToVoid = receipt },
            onMessage = { viewModel.showMessage(it) }
        )
    }

    voucherToVoid?.let { receipt ->
        VoidSupplierPaymentReasonDialog(
            voucherNumber = receipt.voucherNumber,
            totalAmount = receipt.totalAmount,
            currency = currency,
            onDismiss = { voucherToVoid = null },
            onConfirm = { reason ->
                viewModel.voidSupplierPayment(receipt.voucherNumber, reason) {
                    voucherToVoid = null
                    voucherToView = null
                }
            }
        )
    }
}

@Composable
fun SupplierRowCard(
    supplier: SupplierEntity,
    currency: String,
    isPendingSync: Boolean = false,
    onEdit: () -> Unit,
    onToggleActive: () -> Unit,
    onDelete: () -> Unit,
    onPayment: () -> Unit,
    onStatement: () -> Unit,
    onWhatsApp: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth().testTag("supplier_card_${supplier.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = supplier.name,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (supplier.isActive) MaterialTheme.colorScheme.onSurface else Color.Gray
                        )
                        if (!supplier.isActive) {
                            Spacer(modifier = Modifier.width(6.dp))
                            StatusBadge(text = "معطل", color = Color.Gray)
                        }
                        if (isPendingSync) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(modifier = Modifier.testTag("pending_sync_badge_${supplier.id}")) {
                                StatusBadge(text = "مزامنة معلّقة", color = Color(0xFFD97706))
                            }
                        }
                    }
                    Text(
                        text = "${supplier.phone} • ${supplier.address.ifBlank { "العنوان غير محدد" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                val hasDebt = supplier.balance > 0
                StatusBadge(
                    text = if (hasDebt) "مستحق له: %.2f %s".format(supplier.balance, currency) else "حساب خالص",
                    color = if (hasDebt) Color.Red else Color(0xFF2E7D32)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (supplier.balance > 0) {
                        Button(
                            onClick = onPayment,
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("سداد دفعة", fontSize = 12.sp)
                        }
                    }
                    OutlinedButton(
                        onClick = onStatement,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("كشف حساب", fontSize = 12.sp)
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onWhatsApp, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.Send, contentDescription = "واتساب", tint = Color(0xFF25D366))
                    }
                    IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.Edit, contentDescription = "تعديل", tint = MaterialTheme.colorScheme.primary)
                    }

                    Box {
                        var menuExpanded by remember { mutableStateOf(false) }
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.size(36.dp).testTag("supplier_more_menu_${supplier.id}")
                        ) {
                            Icon(Icons.Default.MoreVert, contentDescription = "المزيد", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }

                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("تعديل المورد") },
                                onClick = {
                                    menuExpanded = false
                                    onEdit()
                                },
                                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                            )
                            DropdownMenuItem(
                                text = { Text("عرض الحساب وكشف المشتريات") },
                                onClick = {
                                    menuExpanded = false
                                    onStatement()
                                },
                                leadingIcon = { Icon(Icons.Default.AccountBalance, contentDescription = null) }
                            )
                            DropdownMenuItem(
                                text = { Text(if (supplier.balance > 0) "سداد دفعة للمورد" else "تسجيل دفعة مقدمة للمورد") },
                                onClick = {
                                    menuExpanded = false
                                    onPayment()
                                },
                                leadingIcon = { Icon(Icons.Default.Payment, contentDescription = null) }
                            )
                            DropdownMenuItem(
                                text = { Text("مراسلة WhatsApp") },
                                onClick = {
                                    menuExpanded = false
                                    onWhatsApp()
                                },
                                leadingIcon = { Icon(Icons.Default.Send, contentDescription = null, tint = Color(0xFF25D366)) }
                            )
                            DropdownMenuItem(
                                text = { Text(if (supplier.isActive) "تعطيل المورد" else "إعادة تفعيل المورد") },
                                onClick = {
                                    menuExpanded = false
                                    onToggleActive()
                                },
                                leadingIcon = {
                                    Icon(
                                        if (supplier.isActive) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = null,
                                        tint = if (supplier.isActive) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary
                                    )
                                }
                            )
                            Divider()
                            DropdownMenuItem(
                                text = { Text("حذف المورد", color = MaterialTheme.colorScheme.error) },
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

@Composable
fun SupplierFormDialog(
    supplier: SupplierEntity,
    isNew: Boolean,
    defaultCountryCode: String = com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE,
    onDismiss: () -> Unit,
    onSave: (SupplierEntity) -> Unit
) {
    var name by remember { mutableStateOf(supplier.name) }
    var phone by remember { mutableStateOf(supplier.phone) }
    var address by remember { mutableStateOf(supplier.address) }
    var initialBalance by remember { mutableStateOf(if (supplier.balance != 0.0) supplier.balance.toString() else "0") }

    val parsedOpeningBalance = if (!isNew) {
        round2(supplier.balance)
    } else {
        com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(
            normalizeArabicDigits(initialBalance)
        )?.let { round2(it) }
    }
    val openingBalanceError = if (isNew && parsedOpeningBalance == null) {
        if (initialBalance.isBlank()) "يرجى إدخال الرصيد الافتتاحي أو 0"
        else "صيغة الرصيد الافتتاحي غير صالحة"
    } else null

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(
                    text = if (isNew) "إضافة مورد جديد" else "تعديل بيانات المورد",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("اسم المورد / الشركة *") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text("رقم الهاتف / واتساب") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth().testTag("supplier_phone_input"),
                    singleLine = true
                )
                Spacer(modifier = Modifier.height(4.dp))
                com.example.ui.components.PhoneNumberHintAndPreview(
                    rawPhone = phone,
                    defaultCountryCode = defaultCountryCode,
                    previewTestTag = "supplier_phone_preview"
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text("العنوان / المنطقة") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                if (isNew) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = initialBalance,
                        onValueChange = { initialBalance = it },
                        label = { Text("رصيد افتتاحي مستحق للمورد") },
                        isError = openingBalanceError != null,
                        supportingText = openingBalanceError?.let { err -> { Text(err) } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("supplier_opening_balance_input"),
                        singleLine = true
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = {
                            if (name.isBlank()) return@Button
                            val finalBalance = if (isNew) parsedOpeningBalance ?: return@Button else supplier.balance
                            onSave(
                                supplier.copy(
                                    name = name.trim(),
                                    phone = phone.trim(),
                                    address = address.trim(),
                                    balance = finalBalance
                                )
                            )
                        },
                        enabled = name.isNotBlank() && (!isNew || parsedOpeningBalance != null),
                        modifier = Modifier.weight(1.5f).testTag("save_supplier_button")
                    ) {
                        Text("حفظ البيانات")
                    }
                }
            }
        }
    }
}

@Composable
fun SupplierPaymentDialog(
    supplier: SupplierEntity,
    accounts: List<AccountEntity>,
    currency: String,
    openPurchases: List<PurchaseEntity> = emptyList(),
    isSubmitting: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: ((amount: Double, accountId: String, notes: String) -> Unit)? = null,
    onConfirmWithDetails: ((amount: Double, accountId: String, notes: String, paymentMethod: String, paymentDateMillis: Long, targetPurchaseId: String?) -> Unit)? = null
) {
    val initialAmount = remember(supplier.id) {
        val defaultAmt = maxOf(0.0, supplier.balance)
        if (defaultAmt > 0.005) String.format(Locale.US, "%.2f", round2(defaultAmt)) else ""
    }
    var amountInput by remember(supplier.id) { mutableStateOf(initialAmount) }
    var selectedAccountId by remember { mutableStateOf(accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id ?: "") }
    var paymentMethod by remember { mutableStateOf("نقدي") }
    var selectedDateOffsetDays by remember { mutableIntStateOf(0) } // 0=اليوم، 1=أمس، 2=قبل يومين
    var selectedPurchaseId by remember { mutableStateOf<String?>(null) }
    var notes by remember { mutableStateOf("سداد مستحقات توريد") }
    var showExtraConfirmDialog by remember { mutableStateOf(false) }

    val paymentMethods = remember { listOf("نقدي", "تحويل بنكي", "فودافون كاش", "إنستاباي", "شيك") }
    val dateOptions = remember { listOf(0 to "اليوم", 1 to "أمس", 2 to "قبل يومين") }

    val parsedAmount = round2(
        PhoneNumberFormatter.normalizeArabicDigits(amountInput).toDoubleOrNull() ?: 0.0
    )
    val selectedAccount = remember(accounts, selectedAccountId) {
        accounts.firstOrNull { it.id == selectedAccountId }
    }
    val openDue = round2(maxOf(0.0, supplier.balance))
    val isOverpayment = parsedAmount > openDue + 0.005
    val excessCreditPreview = if (isOverpayment) round2(parsedAmount - openDue) else 0.0
    val projectedTreasuryAfter = if (selectedAccount != null) round2(selectedAccount.balance - parsedAmount) else 0.0
    val wouldTurnTreasuryNegative = parsedAmount > 0.005 && selectedAccount != null && projectedTreasuryAfter < -0.005

    fun dispatchConfirm() {
        val dateMillis = System.currentTimeMillis() - (selectedDateOffsetDays * 24L * 60L * 60L * 1000L)
        if (onConfirmWithDetails != null) {
            onConfirmWithDetails(parsedAmount, selectedAccountId, notes, paymentMethod, dateMillis, selectedPurchaseId)
        } else {
            onConfirm?.invoke(parsedAmount, selectedAccountId, notes)
        }
    }

    Dialog(onDismissRequest = { if (!isSubmitting) onDismiss() }) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .testTag("supplier_payment_dialog")
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text("سداد دفعة للمورد: ${supplier.name}", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Text(
                    text = if (supplier.balance > 0.005) {
                        "إجمالي المستحق له: %.2f %s".format(Locale.US, supplier.balance, currency)
                    } else if (supplier.balance < -0.005) {
                        "رصيد مقدم لدى المورد: %.2f %s".format(Locale.US, -supplier.balance, currency)
                    } else {
                        "الحساب خالص (0.00 $currency)"
                    },
                    color = if (supplier.balance > 0.005) Color.Red else Color(0xFF2E7D32),
                    style = MaterialTheme.typography.bodySmall
                )

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = amountInput,
                    onValueChange = { amountInput = it },
                    label = { Text("المبلغ المسدد ($currency)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("supplier_payment_amount_input"),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(10.dp))
                Text("الحساب المالي المسحوب منه:", style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                    items(accounts, key = { it.id }, contentType = { "account" }) { acc ->
                        FilterChip(
                            selected = selectedAccountId == acc.id,
                            onClick = { selectedAccountId = acc.id },
                            label = { Text("${acc.name} (${String.format(Locale.US, "%.0f", acc.balance)})") }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text("طريقة الدفع:", style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                    items(paymentMethods) { method ->
                        FilterChip(
                            selected = paymentMethod == method,
                            onClick = { paymentMethod = method },
                            label = { Text(method, fontSize = 12.sp) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text("تاريخ السداد:", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                    dateOptions.forEach { (daysAgo, label) ->
                        FilterChip(
                            selected = selectedDateOffsetDays == daysAgo,
                            onClick = { selectedDateOffsetDays = daysAgo },
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }

                if (openPurchases.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("توزيع الدفعة على فواتير الشراء:", style = MaterialTheme.typography.labelMedium)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                        item(key = "auto_fifo_po") {
                            FilterChip(
                                selected = selectedPurchaseId == null,
                                onClick = { selectedPurchaseId = null },
                                label = { Text("تلقائي (الأقدم أولاً)", fontSize = 11.sp) }
                            )
                        }
                        items(openPurchases, key = { it.id }) { po ->
                            FilterChip(
                                selected = selectedPurchaseId == po.id,
                                onClick = { selectedPurchaseId = po.id },
                                label = {
                                    Text(
                                        "#${InvoiceNumbering.format(po.invoiceNumber)} (%.0f)".format(Locale.US, po.remainingAmount),
                                        fontSize = 11.sp
                                    )
                                }
                            )
                        }
                    }
                }

                if (isOverpayment || wouldTurnTreasuryNegative) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (isOverpayment) {
                                Text(
                                    text = "تنبيه: المبلغ يتجاوز المستحق للمورد؛ سيتم تسجيل ${String.format(Locale.US, "%.2f", excessCreditPreview)} $currency كرصيد مقدم / دائن لدى المورد.",
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            if (wouldTurnTreasuryNegative && selectedAccount != null) {
                                Text(
                                    text = "تنبيه: رصيد «${selectedAccount.name}» الحالي (${String.format(Locale.US, "%.2f", selectedAccount.balance)} $currency) أقل من مبلغ السداد وسيصبح سالباً (${String.format(Locale.US, "%.2f", projectedTreasuryAfter)} $currency).",
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("supplier_payment_negative_balance_warning")
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("ملاحظة (اختياري)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(16.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, enabled = !isSubmitting, modifier = Modifier.weight(1f)) {
                        Text("إلغاء")
                    }
                    Button(
                        onClick = {
                            if (parsedAmount > 0.0 && selectedAccountId.isNotBlank()) {
                                if (isOverpayment || wouldTurnTreasuryNegative) {
                                    showExtraConfirmDialog = true
                                } else {
                                    dispatchConfirm()
                                }
                            }
                        },
                        enabled = parsedAmount > 0.0 && selectedAccountId.isNotBlank() && !isSubmitting,
                        modifier = Modifier.weight(1.5f).testTag("confirm_supplier_payment_button")
                    ) {
                        if (isSubmitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("جاري الحفظ...")
                        } else {
                            Text("تأكيد السداد")
                        }
                    }
                }
            }
        }
    }

    if (showExtraConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showExtraConfirmDialog = false },
            modifier = Modifier.testTag("supplier_payment_confirm_dialog"),
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = {
                Text(
                    if (wouldTurnTreasuryNegative) "تحذير: السداد سيجعل رصيد الحساب سالباً" else "تأكيد السداد",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                val lines = buildList {
                    if (isOverpayment) {
                        add("• المبلغ المسدد (${String.format(Locale.US, "%.2f", parsedAmount)} $currency) أكبر من المستحق للمورد (${String.format(Locale.US, "%.2f", openDue)} $currency). سيتم تسجيل الفائض (${String.format(Locale.US, "%.2f", excessCreditPreview)} $currency) كدفعة مقدمة.")
                    }
                    if (wouldTurnTreasuryNegative && selectedAccount != null) {
                        add("• رصيد «${selectedAccount.name}» الحالي (${String.format(Locale.US, "%.2f", selectedAccount.balance)} $currency) أقل من مبلغ السداد، وسيصبح رصيد الحساب سالباً (${String.format(Locale.US, "%.2f", projectedTreasuryAfter)} $currency).")
                    }
                }.joinToString("\n\n")
                Text(lines)
            },
            confirmButton = {
                Button(
                    onClick = {
                        showExtraConfirmDialog = false
                        dispatchConfirm()
                    },
                    enabled = !isSubmitting,
                    colors = if (wouldTurnTreasuryNegative) {
                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    modifier = Modifier.testTag("confirm_supplier_payment_override_button")
                ) {
                    Text(if (wouldTurnTreasuryNegative) "متابعة وتسجيل السداد" else "تأكيد ومتابعة")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showExtraConfirmDialog = false },
                    modifier = Modifier.testTag("cancel_supplier_payment_override_button")
                ) { Text("تراجع") }
            }
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun SupplierStatementDialog(
    supplier: SupplierEntity,
    viewModel: MainViewModel,
    currency: String,
    onOpenVoucher: (SupplierPaymentReceipt) -> Unit = {},
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var statementTab by remember { mutableIntStateOf(0) } // 0=فواتير, 1=سندات, 2=مرتجعات, 3=كشف الحركات
    var limit by remember(supplier.id) { mutableIntStateOf(200) }
    val queryParams by rememberUpdatedState(Pair(supplier.id, limit))
    val purchases by remember(viewModel) {
        snapshotFlow { queryParams }
            .flatMapLatest { (id, lim) -> viewModel.getSupplierPurchasesPaged(id, lim) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val supplierIdState by rememberUpdatedState(supplier.id)
    val matchingCount by remember(viewModel) {
        snapshotFlow { supplierIdState }
            .flatMapLatest { id -> viewModel.getSupplierPurchasesMatchingCount(id) }
    }.collectAsStateWithLifecycle(initialValue = 0)

    val paymentVouchers by remember(supplier.id) {
        viewModel.getSupplierPaymentsPaged(supplier.id, 100)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val supplierReturns by remember(supplier.id) {
        viewModel.getReturnsForSupplierPaged(supplier.id, 100)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val ledgerEntries by remember(supplier.id) {
        viewModel.getSupplierLedger(supplier.id)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val voidedReturnIds by remember(viewModel) {
        viewModel.getVoidedPurchaseReturnIdsFlow()
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val voidedReturnSet = remember(voidedReturnIds) { voidedReturnIds.toSet() }

    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val canManagePurchases = currentUser?.hasPermission(Permissions.PURCHASES_MANAGE) == true
    var viewingReturn by remember { mutableStateOf<ReturnEntity?>(null) }

    val df = remember { SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.85f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("كشف حساب المورد", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "إغلاق") }
                }

                Text(supplier.name, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text(
                    text = if (supplier.balance >= 0) {
                        "المتبقي له: %.2f %s".format(Locale.US, supplier.balance, currency)
                    } else {
                        "رصيد مقدم لدينا: %.2f %s".format(Locale.US, -supplier.balance, currency)
                    },
                    color = if (supplier.balance > 0.005) Color.Red else Color(0xFF2E7D32),
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(8.dp))
                ScrollableTabRow(selectedTabIndex = statementTab, edgePadding = 0.dp) {
                    Tab(
                        selected = statementTab == 0,
                        onClick = { statementTab = 0 },
                        text = { Text("الفواتير ($matchingCount)", fontSize = 11.sp) }
                    )
                    Tab(
                        selected = statementTab == 1,
                        onClick = { statementTab = 1 },
                        text = { Text("السندات (${paymentVouchers.size})", fontSize = 11.sp) }
                    )
                    Tab(
                        selected = statementTab == 2,
                        onClick = { statementTab = 2 },
                        text = { Text("المرتجعات (${supplierReturns.size})", fontSize = 11.sp) },
                        modifier = Modifier.testTag("supplier_returns_tab")
                    )
                    Tab(
                        selected = statementTab == 3,
                        onClick = { statementTab = 3 },
                        text = { Text("الحركات (${ledgerEntries.size})", fontSize = 11.sp) },
                        modifier = Modifier.testTag("supplier_ledger_tab")
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))

                when (statementTab) {
                    0 -> {
                        if (purchases.isEmpty()) {
                            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Text("لا توجد فواتير توريد مسجلة لهذا المورد", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(purchases, key = { it.id }, contentType = { "purchase" }) { p ->
                                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))) {
                                        Row(
                                            modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Text("فاتورة شراء #${InvoiceNumbering.format(p.invoiceNumber)}", fontWeight = FontWeight.Bold)
                                                    if (p.status == "VOIDED") {
                                                        StatusBadge(text = "ملغاة", color = Color.Gray)
                                                    }
                                                }
                                                Text("المدفوع: %.2f | المتبقي: %.2f".format(Locale.US, p.paidAmount, p.remainingAmount), style = MaterialTheme.typography.bodySmall)
                                            }
                                            Text("%.2f %s".format(Locale.US, p.finalAmount, currency), fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                                if (purchases.size < matchingCount) {
                                    item(key = "load_more_supplier_purchases") {
                                        OutlinedButton(
                                            onClick = { limit += 200 },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 8.dp)
                                                .testTag("load_more_supplier_purchases_button")
                                        ) {
                                            Text("عرض المزيد (${purchases.size} من $matchingCount)")
                                        }
                                    }
                                }
                            }
                        }
                    }
                    1 -> {
                        if (paymentVouchers.isEmpty()) {
                            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Text("لا توجد سندات سداد مسجلة لهذا المورد", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(paymentVouchers, key = { it.refNumber }, contentType = { "supplier_voucher" }) { row ->
                                    val isVoided = row.isVoided == 1
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                scope.launch {
                                                    val voucher = viewModel.getSupplierPaymentByNumber(row.refNumber)
                                                    if (voucher != null) {
                                                        onOpenVoucher(voucher)
                                                    } else {
                                                        viewModel.showMessage("تعذر تحميل تفاصيل السند ${row.refNumber}")
                                                    }
                                                }
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Text(row.refNumber, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                                    if (isVoided) {
                                                        StatusBadge(text = "ملغي", color = MaterialTheme.colorScheme.error)
                                                    }
                                                }
                                                Text(df.format(Date(row.date)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Text(
                                                text = "%.2f %s".format(Locale.US, row.totalAmount, currency),
                                                fontWeight = FontWeight.Bold,
                                                color = if (isVoided) Color.Gray else Color(0xFF2E7D32)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    2 -> {
                        if (supplierReturns.isEmpty()) {
                            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Text("لا توجد مرتجعات مشتريات لهذا المورد", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(supplierReturns, key = { it.id }, contentType = { "supplier_return" }) { ret ->
                                    val isVoided = ret.id in voidedReturnSet
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { viewingReturn = ret }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Text("مرتجع RET-${InvoiceNumbering.format(ret.returnNumber)}", fontWeight = FontWeight.Bold, color = Color(0xFF0277BD))
                                                    if (isVoided) {
                                                        StatusBadge(text = "ملغي", color = MaterialTheme.colorScheme.error)
                                                    }
                                                }
                                                Text(
                                                    "فاتورة #${InvoiceNumbering.format(ret.originalInvoiceNumber)} • ${df.format(Date(ret.createdAt))}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                if (ret.reason.isNotBlank()) {
                                                    Text(ret.reason, style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                            Text(
                                                text = "%.2f %s".format(Locale.US, ret.totalAmount, currency),
                                                fontWeight = FontWeight.Bold,
                                                color = if (isVoided) Color.Gray else Color(0xFF0277BD)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        if (ledgerEntries.isEmpty()) {
                            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Text("لا توجد حركات مالية مسجلة لهذا المورد", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(ledgerEntries, key = { it.id }, contentType = { "supplier_ledger" }) { entry ->
                                    val label = SupplierReceiptGenerator.supplierLedgerTypeLabelAr(entry.type)
                                    val isCredit = entry.credit > 0.005
                                    val amt = if (isCredit) entry.credit else entry.debit
                                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))) {
                                        Row(
                                            modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text("$label ${if (entry.refNumber.isNotBlank()) "(${entry.refNumber})" else ""}", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                                Text(df.format(Date(entry.date)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                if (entry.notes.isNotBlank()) {
                                                    Text(entry.notes, style = MaterialTheme.typography.labelSmall, maxLines = 2)
                                                }
                                            }
                                            Column(horizontalAlignment = Alignment.End) {
                                                Text(
                                                    text = "${if (isCredit) "-" else "+"}%.2f %s".format(Locale.US, amt, currency),
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (isCredit) Color(0xFF2E7D32) else Color(0xFFC62828),
                                                    fontSize = 12.sp
                                                )
                                                Text("رصيد: %.2f".format(Locale.US, entry.runningBalance), style = MaterialTheme.typography.labelSmall)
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
    }

    viewingReturn?.let { ret ->
        PurchaseReturnReceiptDialog(
            returnEntity = ret,
            viewModel = viewModel,
            settings = settings ?: StoreSettingsEntity(),
            isVoided = ret.id in voidedReturnSet,
            canVoid = canManagePurchases,
            onDismiss = { viewingReturn = null }
        )
    }
}

@Composable
fun SupplierPaymentReceiptDialog(
    receipt: SupplierPaymentReceipt,
    settings: StoreSettingsEntity,
    canVoid: Boolean = false,
    onDismiss: () -> Unit,
    onVoidRequested: (() -> Unit)? = null,
    onMessage: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val currency = settings.currencySymbol.ifBlank { "ج.م" }
    val dateStr = remember(receipt.date) {
        SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(Date(receipt.date))
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .testTag("supplier_payment_receipt_dialog")
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Default.ReceiptLong,
                            contentDescription = null,
                            tint = if (receipt.isVoided) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                        Column {
                            Text(
                                text = "سند سداد لمورد",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = receipt.voucherNumber,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (receipt.isVoided) {
                        StatusBadge(text = "ملغي", color = MaterialTheme.colorScheme.error)
                    } else {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق")
                        }
                    }
                }

                HorizontalDivider()

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SupplierReceiptInfoRow("المورد", receipt.supplierName)
                        if (receipt.supplierPhone.isNotBlank()) SupplierReceiptInfoRow("الهاتف", receipt.supplierPhone)
                        SupplierReceiptInfoRow("التاريخ", dateStr)
                        SupplierReceiptInfoRow("الخزينة", receipt.accountName)
                        if (receipt.paymentMethod.isNotBlank()) {
                            SupplierReceiptInfoRow("طريقة الدفع", receipt.paymentMethod)
                        }
                        SupplierReceiptInfoRow("المسؤول", receipt.userName)
                        HorizontalDivider()
                        SupplierReceiptInfoRow(
                            "المبلغ المسدد",
                            "%.2f %s".format(Locale.US, receipt.totalAmount, currency),
                            highlight = true
                        )
                        SupplierReceiptInfoRow("الرصيد قبل السداد", "%.2f %s".format(Locale.US, receipt.balanceBefore, currency))
                        SupplierReceiptInfoRow("الرصيد بعد السداد", "%.2f %s".format(Locale.US, receipt.balanceAfter, currency), highlight = true)
                    }
                }

                if (receipt.allocations.isNotEmpty()) {
                    Text("فواتير الشراء المسددة:", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
                    receipt.allocations.forEach { alloc ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "فاتورة شراء #${InvoiceNumbering.format(alloc.invoiceNumber)}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "%.2f %s".format(Locale.US, alloc.amountApplied, currency),
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFF2E7D32)
                            )
                        }
                    }
                }

                if (receipt.excessCreditAmount > 0.005) {
                    Text(
                        text = "دفعة مقدمة / رصيد زائد لدى المورد: %.2f %s".format(Locale.US, receipt.excessCreditAmount, currency),
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Color(0xFF0288D1)
                    )
                }

                if (receipt.notes.isNotBlank()) {
                    Text(
                        text = "ملاحظات: ${receipt.notes}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val msg = SupplierReceiptGenerator.formatWhatsAppVoucherText(receipt, settings)
                            WhatsAppLauncher.openChat(
                                context = context,
                                rawPhone = receipt.supplierPhone,
                                message = msg,
                                defaultCountryCode = settings.defaultCountryCode,
                                allowEmptyPhone = true,
                                onError = onMessage
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B5E20)),
                        modifier = Modifier.weight(1f).testTag("supplier_voucher_whatsapp_btn")
                    ) {
                        Icon(Icons.Default.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("واتساب", fontSize = 12.sp)
                    }

                    OutlinedButton(
                        onClick = {
                            val file = SupplierReceiptGenerator.generatePaymentVoucherPdf(context, receipt, settings, thermal80mm = false)
                            if (file != null) {
                                ShareHelper.shareFile(context, file, "application/pdf", "سند ${receipt.voucherNumber}")
                            } else {
                                onMessage("تعذر إنشاء ملف PDF للسند")
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("supplier_voucher_pdf_btn")
                    ) {
                        Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("PDF", fontSize = 12.sp)
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val file = SupplierReceiptGenerator.generatePaymentVoucherPdf(context, receipt, settings, thermal80mm = true)
                            if (file != null) {
                                ShareHelper.shareFile(context, file, "application/pdf", "سند حراري ${receipt.voucherNumber}")
                            } else {
                                onMessage("تعذر إنشاء السند الحراري")
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("supplier_voucher_thermal_btn")
                    ) {
                        Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("حراري 80mm", fontSize = 12.sp)
                    }

                    if (canVoid && !receipt.isVoided && onVoidRequested != null && receipt.voucherNumber != "PAY-SUPP") {
                        OutlinedButton(
                            onClick = onVoidRequested,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.weight(1f).testTag("supplier_voucher_void_btn")
                        ) {
                            Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("إلغاء السند", fontSize = 12.sp)
                        }
                    } else {
                        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                            Text("إغلاق")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SupplierReceiptInfoRow(label: String, value: String, highlight: Boolean = false) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = value,
            style = if (highlight) MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold) else MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
fun VoidSupplierPaymentReasonDialog(
    voucherNumber: String,
    totalAmount: Double,
    currency: String,
    onDismiss: () -> Unit,
    onConfirm: (reason: String) -> Unit
) {
    var reason by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("void_supplier_payment_reason_dialog"),
        icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text("إلغاء سند سداد المورد ($voucherNumber)", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "سيتم إرجاع مبلغ %.2f %s إلى الخزينة وإعادة فتح فواتير الشراء المسددة وتسجيل قيد عكسي في كشف حساب المورد.".format(Locale.US, totalAmount, currency),
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text("سبب الإلغاء (إجباري) *") },
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth().testTag("void_supplier_payment_reason_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (reason.isNotBlank()) onConfirm(reason.trim()) },
                enabled = reason.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("void_supplier_payment_confirm_btn")
            ) {
                Text("تأكيد الإلغاء")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("تراجع") }
        }
    )
}

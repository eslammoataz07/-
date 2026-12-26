package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.example.data.model.CustomerEntity
import com.example.data.model.Permissions
import com.example.data.model.SaleEntity
import com.example.ui.MainViewModel
import com.example.ui.components.EmptyState
import com.example.ui.components.FabSafeAnimatedVisibility
import com.example.ui.components.StatusBadge
import com.example.ui.components.dialogMaxWidth
import com.example.ui.components.fabSafeBottomPadding
import com.example.ui.components.rememberFabVisibility
import com.example.util.ShareHelper
import com.example.util.filterCustomers
import com.example.util.isDebtor
import com.example.util.round2
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import java.net.URLEncoder
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomersScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    val context = LocalContext.current

    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val canCollect = currentUser?.hasPermission(Permissions.CUSTOMERS_COLLECT) == true
    val canAdjustBalance = currentUser?.hasPermission(Permissions.CUSTOMERS_ADJUST_BALANCE) == true
    val canManageCustomers = currentUser == null || currentUser?.hasPermission(Permissions.CUSTOMERS_MANAGE) == true

    val customers by viewModel.customers.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val cloudSyncState by viewModel.cloudSyncManager.state.collectAsStateWithLifecycle()
    val isCustomerSaving by viewModel.isCustomerSaving.collectAsStateWithLifecycle()
    val isCustomerActionSaving by viewModel.isCustomerActionSaving.collectAsStateWithLifecycle()
    val pendingCustomerIds = cloudSyncState.pendingRowIdsByTable[com.example.cloud.SyncTableRegistry.TABLE_CUSTOMERS].orEmpty()
    val currency = settings?.currencySymbol ?: "ج.م"

    var search by remember { mutableStateOf("") }
    var selectedActiveFilter by rememberSaveable { mutableStateOf("ACTIVE") } // ACTIVE (default: نشط), ALL (الكل), INACTIVE (معطل)
    var onlyDebtors by rememberSaveable { mutableStateOf(false) }
    var onlyUnreliable by rememberSaveable { mutableStateOf(false) }
    var selectedCustomerTypeFilter by rememberSaveable { mutableStateOf("ALL") } // ALL, RETAIL, MERCHANT
    var selectedProfileCustomerId by rememberSaveable { mutableStateOf<String?>(null) }
    var customerToEdit by remember { mutableStateOf<CustomerEntity?>(null) }
    var isNewCustomer by remember { mutableStateOf(false) }
    var showCustomerDialog by remember { mutableStateOf(false) }
    var customerForPayment by remember { mutableStateOf<CustomerEntity?>(null) }
    var preselectedSaleForPayment by remember { mutableStateOf<SaleEntity?>(null) }
    var customerForCreditPayout by remember { mutableStateOf<CustomerEntity?>(null) }
    var customerForBalanceAdjustment by remember { mutableStateOf<CustomerEntity?>(null) }
    var customerForStatement by remember { mutableStateOf<CustomerEntity?>(null) }
    var generatedReceipt by remember { mutableStateOf<com.example.data.repository.CustomerPaymentReceipt?>(null) }
    var receiptToVoid by remember { mutableStateOf<com.example.data.repository.CustomerPaymentReceipt?>(null) }
    var showDebtAgingDialog by remember { mutableStateOf(false) }
    var showMergeDuplicatesDialog by remember { mutableStateOf(false) }

    val coroutineScope = rememberCoroutineScope()
    var customerToDeleteSafely by remember { mutableStateOf<CustomerEntity?>(null) }
    var customerBlockedFromDelete by remember { mutableStateOf<CustomerEntity?>(null) }

    val overdueSummaries by remember(viewModel) {
        viewModel.getCustomerOverdueSummaries()
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val overdueByCustomerId = remember(overdueSummaries) {
        overdueSummaries.associateBy { it.customerId }
    }
    val activeSettings = settings ?: com.example.data.model.StoreSettingsEntity()

    val filteredCustomers = remember(customers, search, selectedActiveFilter, onlyDebtors, onlyUnreliable, selectedCustomerTypeFilter) {
        filterCustomers(customers, search, selectedActiveFilter, onlyDebtors, onlyUnreliable, selectedCustomerTypeFilter)
    }

    val statusMatchedCustomers = remember(customers, selectedActiveFilter) {
        customers.filter { c ->
            when (selectedActiveFilter) {
                "ACTIVE" -> c.isActive
                "INACTIVE" -> !c.isActive
                else -> true
            }
        }
    }
    val retailCount = remember(statusMatchedCustomers) {
        statusMatchedCustomers.count { !com.example.data.model.CustomerPricing.isMerchant(it) }
    }
    val merchantCount = remember(statusMatchedCustomers) {
        statusMatchedCustomers.count { com.example.data.model.CustomerPricing.isMerchant(it) }
    }
    val debtorsCount = remember(statusMatchedCustomers) { statusMatchedCustomers.count { isDebtor(it) } }
    val unreliableCount = remember(statusMatchedCustomers) { statusMatchedCustomers.count { it.isUnreliable } }
    val hiddenInactiveDebtorsCount = remember(customers) { customers.count { !it.isActive && isDebtor(it) } }

    val profileCustomer = remember(customers, selectedProfileCustomerId) {
        selectedProfileCustomerId?.let { id -> customers.firstOrNull { it.id == id } }
    }

    if (profileCustomer != null) {
        CustomerProfileScreen(
            customer = profileCustomer,
            viewModel = viewModel,
            accounts = accounts,
            settings = activeSettings,
            canCollect = canCollect,
            canAdjustBalance = canAdjustBalance,
            canManageCustomers = canManageCustomers,
            onEditCustomer = { cust ->
                customerToEdit = cust
                isNewCustomer = false
                showCustomerDialog = true
            },
            onRequestCollectPayment = { cust, sale ->
                customerForPayment = cust
                preselectedSaleForPayment = sale
            },
            onRequestPayoutCredit = { cust ->
                customerForCreditPayout = cust
            },
            onRequestAdjustBalance = { cust ->
                customerForBalanceAdjustment = cust
            },
            onBack = { selectedProfileCustomerId = null }
        )
    } else {
    val listState = rememberLazyListState()
    val fabVisible = rememberFabVisibility(listState)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("إدارة العملاء والمديونيات", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showDebtAgingDialog = true },
                        modifier = Modifier.testTag("customers_debt_aging_btn")
                    ) {
                        Icon(Icons.Default.Assessment, contentDescription = "أعمار الديون")
                    }
                    if (canManageCustomers) {
                        IconButton(
                            onClick = { showMergeDuplicatesDialog = true },
                            modifier = Modifier.testTag("customers_merge_duplicates_btn")
                        ) {
                            Icon(Icons.Default.MergeType, contentDescription = "دمج العملاء المكررين")
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            FabSafeAnimatedVisibility(visible = fabVisible) {
                FloatingActionButton(
                    onClick = {
                        customerToEdit = CustomerEntity(name = "")
                        isNewCustomer = true
                        showCustomerDialog = true
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.testTag("add_customer_fab")
                ) {
                    Icon(Icons.Default.PersonAdd, contentDescription = "إضافة عميل")
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .testTag("customers_screen")
        ) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("بحث عن عميل بالاسم أو الهاتف...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (search.isNotEmpty()) {
                        IconButton(onClick = { search = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "مسح")
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("customer_search_input"),
                shape = RoundedCornerShape(12.dp),
                singleLine = true
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Active / Inactive / All Status Filter (الافتراضي: نشط فقط)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                FilterChip(
                    selected = selectedActiveFilter == "ACTIVE",
                    onClick = { selectedActiveFilter = "ACTIVE" },
                    label = { Text("النشط (${customers.count { it.isActive }})") }
                )
                FilterChip(
                    selected = selectedActiveFilter == "ALL",
                    onClick = { selectedActiveFilter = "ALL" },
                    label = { Text("الكل (${customers.size})") }
                )
                FilterChip(
                    selected = selectedActiveFilter == "INACTIVE",
                    onClick = { selectedActiveFilter = "INACTIVE" },
                    label = { Text("معطل (${customers.count { !it.isActive }})") }
                )
            }

            // Secondary Independent Filters (الكل / عملاء / تجار / مديون / غير ملتزم)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 10.dp)
            ) {
                FilterChip(
                    selected = selectedCustomerTypeFilter == "ALL",
                    onClick = { selectedCustomerTypeFilter = "ALL" },
                    label = { Text("كل الأنواع (${statusMatchedCustomers.size})") },
                    modifier = Modifier.testTag("customer_type_filter_all")
                )
                FilterChip(
                    selected = selectedCustomerTypeFilter == "RETAIL",
                    onClick = { selectedCustomerTypeFilter = "RETAIL" },
                    label = { Text("عملاء ($retailCount)") },
                    modifier = Modifier.testTag("customer_type_filter_retail")
                )
                FilterChip(
                    selected = selectedCustomerTypeFilter == "MERCHANT",
                    onClick = { selectedCustomerTypeFilter = "MERCHANT" },
                    label = { Text("تجار ($merchantCount)") },
                    modifier = Modifier.testTag("customer_type_filter_merchant")
                )
                FilterChip(
                    selected = onlyDebtors,
                    onClick = { onlyDebtors = !onlyDebtors },
                    label = { Text("مديون ($debtorsCount)") },
                    modifier = Modifier.testTag("customer_filter_debtors")
                )
                FilterChip(
                    selected = onlyUnreliable,
                    onClick = { onlyUnreliable = !onlyUnreliable },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = { Text("غير ملتزم ($unreliableCount)") },
                    modifier = Modifier.testTag("customer_filter_unreliable")
                )
            }

            if (onlyDebtors && selectedActiveFilter == "ACTIVE" && hiddenInactiveDebtorsCount > 0) {
                Card(
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .testTag("customers_hidden_debtors_hint")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "يوجد $hiddenInactiveDebtorsCount عميل معطل عليهم مديونية",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { selectedActiveFilter = "ALL" },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("عرض الكل", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            if (onlyDebtors) {
                val totalDisplayedDebt = remember(filteredCustomers) {
                    round2(filteredCustomers.filter { isDebtor(it) }.sumOf { it.balance })
                }
                Text(
                    text = "إجمالي المديونية: %.2f %s".format(totalDisplayedDebt, currency),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .testTag("customers_debt_total")
                )
            }

            if (filteredCustomers.isEmpty()) {
                val emptyMessage = when {
                    onlyDebtors && onlyUnreliable -> "لا يوجد عملاء مديونون وغير ملتزمون"
                    onlyDebtors -> "لا يوجد عملاء مديونون"
                    onlyUnreliable -> "لا يوجد عملاء غير ملتزمين"
                    selectedActiveFilter == "INACTIVE" -> "لا يوجد عملاء معطلين"
                    else -> "أضف عملاء المتجر لمتابعة معاملاتهم وديونهم"
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    EmptyState(
                        icon = Icons.Default.People,
                        title = "لا يوجد عملاء مطابقين",
                        message = emptyMessage,
                        actionText = "إضافة عميل جديد",
                        onActionClick = {
                            customerToEdit = CustomerEntity(name = "")
                            isNewCustomer = true
                            showCustomerDialog = true
                        }
                    )
                    if (onlyDebtors || onlyUnreliable) {
                        TextButton(
                            onClick = {
                                onlyDebtors = false
                                onlyUnreliable = false
                            },
                            modifier = Modifier.testTag("customers_clear_filters_btn")
                        ) {
                            Text("مسح الفلاتر")
                        }
                    }
                }
            } else {
                LaunchedEffect(selectedActiveFilter, onlyDebtors, onlyUnreliable, search) {
                    listState.scrollToItem(0)
                }
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(bottom = fabSafeBottomPadding()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f).testTag("customers_lazy_column")
                ) {
                    items(filteredCustomers, key = { it.id }, contentType = { "customer" }) { customer ->
                        val overdueInfo = overdueByCustomerId[customer.id]
                        val overdueDays = com.example.util.CustomerAccountUtils.daysOverdueFromDueDate(overdueInfo?.oldestDueDate)
                        CustomerRowCard(
                            customer = customer,
                            currency = currency,
                            canCollect = canCollect,
                            canAdjustBalance = canAdjustBalance,
                            isPendingSync = customer.id in pendingCustomerIds,
                            overdueDays = overdueDays,
                            onOpenProfile = { selectedProfileCustomerId = customer.id },
                            onEdit = {
                                customerToEdit = customer
                                isNewCustomer = false
                                showCustomerDialog = true
                            },
                            onToggleActive = { viewModel.toggleCustomerActive(customer) },
                            onDelete = {
                                coroutineScope.launch {
                                    val hasHistory = viewModel.customerHasHistory(customer.id)
                                    if (hasHistory) {
                                        customerBlockedFromDelete = customer
                                    } else {
                                        customerToDeleteSafely = customer
                                    }
                                }
                            },
                            onPayment = {
                                if (canCollect) {
                                    customerForPayment = customer
                                    preselectedSaleForPayment = null
                                }
                            },
                            onPayoutCredit = { if (canCollect) customerForCreditPayout = customer },
                            onAdjustBalance = { if (canAdjustBalance) customerForBalanceAdjustment = customer },
                            onStatement = { selectedProfileCustomerId = customer.id },
                            onWhatsApp = {
                                com.example.util.WhatsAppLauncher.openChat(
                                    context = context,
                                    rawPhone = customer.phone,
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
    }

    // Dialog 1: Customer Blocked From Delete because of History
    productBlockedDialog@ customerBlockedFromDelete?.let { cust ->
        AlertDialog(
            onDismissRequest = { customerBlockedFromDelete = null },
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFED6C02)) },
            title = { Text("تعذر حذف العميل نهائياً", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text("العميل '${cust.name}' لديه معاملات سابقة (فواتير، طلبات، مدفوعات، أو رصيد متبقي).")
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "لحماية السجلات المحاسبية والمالية لا يمكن حذفه نهائياً.\nيمكنك تعطيل العميل حتى لا يظهر في الفواتير الجديدة مع الحفاظ على كافة معاملاته وكشف حسابه السابق.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.toggleCustomerActive(cust)
                        customerBlockedFromDelete = null
                    }
                ) {
                    Text(if (cust.isActive) "تعطيل العميل الآن" else "العميل معطل بالفعل")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { customerBlockedFromDelete = null }) {
                    Text("إلغاء")
                }
            }
        )
    }

    // Dialog 2: Safe Confirmation Dialog for Brand New Customer (No History)
    customerToDeleteSafely?.let { cust ->
        AlertDialog(
            onDismissRequest = { customerToDeleteSafely = null },
            icon = { Icon(Icons.Default.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("⚠️ حذف العميل؟", fontWeight = FontWeight.Bold) },
            text = {
                Text("هل أنت متأكد من حذف العميل:\n\n'${cust.name}'؟\n\nلا يمكن التراجع عن هذه العملية.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteCustomer(cust)
                        customerToDeleteSafely = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("حذف")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { customerToDeleteSafely = null }) {
                    Text("إلغاء")
                }
            }
        )
    }

    // Add / Edit Dialog
    if (showCustomerDialog && customerToEdit != null) {
        CustomerFormDialog(
            customer = customerToEdit!!,
            isNew = isNewCustomer,
            canManageCustomers = canManageCustomers,
            isSaving = isCustomerSaving,
            defaultCountryCode = settings?.defaultCountryCode ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE,
            onDismiss = { showCustomerDialog = false },
            onSave = { updated ->
                viewModel.saveCustomer(updated) {
                    showCustomerDialog = false
                }
            }
        )
    }

    // Record Payment Dialog (تحصيل مديونية + إيصال رسمي)
    customerForPayment?.let { customer ->
        val openInvoicesForPayment by remember(customer.id) {
            viewModel.getOpenInvoicesForCustomerFlow(customer.id, 30)
        }.collectAsStateWithLifecycle(initialValue = emptyList())
        CustomerPaymentDialog(
            customer = customer,
            accounts = accounts,
            currency = currency,
            openInvoices = openInvoicesForPayment,
            preselectedSaleId = preselectedSaleForPayment?.id,
            isSaving = isCustomerActionSaving,
            onDismiss = {
                customerForPayment = null
                preselectedSaleForPayment = null
            },
            onConfirmWithDetails = { amount, accountId, notes, paymentMethod, paymentDateMillis, targetSaleId ->
                viewModel.recordCustomerPaymentWithReceipt(
                    customerId = customer.id,
                    amount = amount,
                    accountId = accountId,
                    notes = notes,
                    paymentMethod = paymentMethod,
                    paymentDate = paymentDateMillis,
                    targetSaleId = targetSaleId
                ) { receipt ->
                    customerForPayment = null
                    preselectedSaleForPayment = null
                    generatedReceipt = receipt
                }
            }
        )
    }

    // Payment Receipt Dialog (إيصال التحصيل الرسمي)
    generatedReceipt?.let { receipt ->
        CustomerPaymentReceiptDialog(
            receipt = receipt,
            settings = activeSettings,
            canVoid = canAdjustBalance,
            onDismiss = { generatedReceipt = null },
            onVoidRequested = { receiptToVoid = receipt },
            onMessage = { viewModel.showMessage(it) }
        )
    }

    // Void Payment Reason Dialog
    receiptToVoid?.let { receipt ->
        VoidPaymentReasonDialog(
            receiptNumber = receipt.receiptNumber,
            totalAmount = receipt.totalAmount,
            currency = currency,
            onDismiss = { receiptToVoid = null },
            onConfirm = { reason ->
                viewModel.voidCustomerPayment(receipt.receiptNumber, reason) {
                    receiptToVoid = null
                    generatedReceipt = null
                }
            }
        )
    }

    // Debt Aging Dialog
    if (showDebtAgingDialog) {
        val allOpenSales by remember(viewModel) {
            viewModel.getAllOpenCreditSalesForAging()
        }.collectAsStateWithLifecycle(initialValue = emptyList())
        val customersById = remember(customers) { customers.associateBy { it.id } }
        DebtAgingDialog(
            openSales = allOpenSales,
            customersById = customersById,
            settings = activeSettings,
            onDismiss = { showDebtAgingDialog = false },
            onSendReminder = { cust, sale, overdueDays ->
                val msg = com.example.util.CustomerAccountUtils.formatPaymentReminderMessage(
                    template = activeSettings.whatsappPaymentReminderTemplate,
                    customerName = cust.name,
                    dueAmount = cust.balance,
                    currency = currency,
                    storeName = activeSettings.storeName,
                    oldestOverdueInvoiceNumber = sale.invoiceNumber,
                    oldestOverdueDays = overdueDays
                )
                com.example.util.WhatsAppLauncher.openChat(
                    context = context,
                    rawPhone = cust.phone,
                    message = msg,
                    defaultCountryCode = activeSettings.defaultCountryCode,
                    allowEmptyPhone = false,
                    onError = { viewModel.showMessage(it) }
                )
            }
        )
    }

    // Merge Duplicate Customers Dialog (uses indexed SQL query on phoneNormalized)
    if (showMergeDuplicatesDialog) {
        var indexedDuplicateGroups by remember { mutableStateOf<List<com.example.util.DuplicateCustomerGroup>>(emptyList()) }
        LaunchedEffect(showMergeDuplicatesDialog, customers.size, activeSettings.defaultCountryCode) {
            indexedDuplicateGroups = viewModel.findDuplicateCustomerGroupsFromDb()
        }
        DuplicateCustomersMergeDialog(
            customers = customers,
            defaultCountryCode = activeSettings.defaultCountryCode,
            currency = currency,
            preloadedGroups = indexedDuplicateGroups,
            onDismiss = { showMergeDuplicatesDialog = false },
            onMerge = { sourceId, targetId, adminPin ->
                viewModel.mergeDuplicateCustomers(sourceId, targetId, adminPin) {
                    showMergeDuplicatesDialog = false
                }
            }
        )
    }

    // Payout Credit Dialog (صرف رصيد دائن للعميل نقداً من الخزينة)
    customerForCreditPayout?.let { customer ->
        CustomerCreditPayoutDialog(
            customer = customer,
            accounts = accounts,
            currency = currency,
            isSaving = isCustomerActionSaving,
            onDismiss = { customerForCreditPayout = null },
            onConfirm = { amount, accountId, notes ->
                viewModel.payoutCustomerCredit(customer.id, amount, accountId, notes) {
                    customerForCreditPayout = null
                }
            }
        )
    }

    // Manual Balance Adjustment Dialog (تسوية وتصحيح الرصيد يدوياً)
    customerForBalanceAdjustment?.let { customer ->
        CustomerBalanceAdjustmentDialog(
            customer = customer,
            currency = currency,
            isSaving = isCustomerActionSaving,
            onDismiss = { customerForBalanceAdjustment = null },
            onConfirm = { newBalance, reason ->
                viewModel.adjustCustomerBalance(customer.id, newBalance, reason) {
                    customerForBalanceAdjustment = null
                }
            }
        )
    }

    // Customer Statement Dialog
    customerForStatement?.let { customer ->
        CustomerStatementDialog(
            customer = customer,
            viewModel = viewModel,
            currency = currency,
            onDismiss = { customerForStatement = null }
        )
    }
}

@Composable
fun CustomerRowCard(
    customer: CustomerEntity,
    currency: String,
    canCollect: Boolean = true,
    canAdjustBalance: Boolean = true,
    isPendingSync: Boolean = false,
    overdueDays: Int = 0,
    onOpenProfile: () -> Unit = {},
    onEdit: () -> Unit,
    onToggleActive: () -> Unit,
    onDelete: () -> Unit,
    onPayment: () -> Unit,
    onPayoutCredit: () -> Unit,
    onAdjustBalance: () -> Unit,
    onStatement: () -> Unit,
    onWhatsApp: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenProfile() }
            .testTag("customer_card_${customer.id}")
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
                            text = customer.name,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (customer.isActive) MaterialTheme.colorScheme.onSurface else Color.Gray
                        )
                        if (com.example.data.model.CustomerPricing.isMerchant(customer)) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(modifier = Modifier.testTag("customer_merchant_badge_${customer.id}")) {
                                StatusBadge(text = "تاجر", color = Color(0xFF1565C0))
                            }
                        }
                        if (overdueDays > 0) {
                            Spacer(modifier = Modifier.width(6.dp))
                            StatusBadge(text = "متأخر $overdueDays يوم", color = MaterialTheme.colorScheme.error)
                        }
                        if (customer.isUnreliable) {
                            Spacer(modifier = Modifier.width(6.dp))
                            StatusBadge(text = "⚠️ غير ملتزم", color = Color(0xFFD97706))
                        }
                        if (!customer.isActive) {
                            Spacer(modifier = Modifier.width(6.dp))
                            StatusBadge(text = "معطل", color = Color.Gray)
                        }
                        if (isPendingSync) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(modifier = Modifier.testTag("pending_sync_badge_${customer.id}")) {
                                StatusBadge(text = "مزامنة معلّقة", color = Color(0xFFD97706))
                            }
                        }
                    }
                    Text(
                        text = "${customer.phone} • ${customer.address.ifBlank { "العنوان غير محدد" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (customer.isUnreliable && customer.unreliableReason.isNotBlank()) {
                        Text(
                            text = "سبب التنبيه: ${customer.unreliableReason}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color(0xFFB45309)
                        )
                    }
                }

                // Balance status
                val hasDebt = customer.balance > 0.001
                val hasCredit = customer.balance < -0.001
                StatusBadge(
                    text = when {
                        hasDebt -> "مديونية: %.2f %s".format(customer.balance, currency)
                        hasCredit -> "له رصيد دائن: %.2f %s".format(-customer.balance, currency)
                        else -> "حساب خالص (صفر)"
                    },
                    color = when {
                        hasDebt -> Color.Red
                        hasCredit -> Color(0xFF0288D1)
                        else -> Color(0xFF2E7D32)
                    }
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(8.dp))

            // Action row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (customer.balance > 0.001 && canCollect) {
                        Button(
                            onClick = onPayment,
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("تحصيل دفعة", fontSize = 12.sp)
                        }
                    } else if (customer.balance < -0.001 && canCollect) {
                        Button(
                            onClick = onPayoutCredit,
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0288D1)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.PriceCheck, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("صرف الرصيد", fontSize = 12.sp)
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
                            modifier = Modifier.size(36.dp).testTag("customer_more_menu_${customer.id}")
                        ) {
                            Icon(Icons.Default.MoreVert, contentDescription = "المزيد", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }

                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("تعديل العميل") },
                                onClick = {
                                    menuExpanded = false
                                    onEdit()
                                },
                                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                            )
                            DropdownMenuItem(
                                text = { Text("عرض الحساب وكشف العمليات") },
                                onClick = {
                                    menuExpanded = false
                                    onStatement()
                                },
                                leadingIcon = { Icon(Icons.Default.AccountBalance, contentDescription = null) }
                            )
                            if (customer.balance > 0.001 && canCollect) {
                                DropdownMenuItem(
                                    text = { Text("تسجيل دفعة نقدية (تحصيل)") },
                                    onClick = {
                                        menuExpanded = false
                                        onPayment()
                                    },
                                    leadingIcon = { Icon(Icons.Default.Payment, contentDescription = null) }
                                )
                            }
                            if (customer.balance < -0.001 && canCollect) {
                                DropdownMenuItem(
                                    text = { Text("صرف الرصيد الدائن نقداً") },
                                    onClick = {
                                        menuExpanded = false
                                        onPayoutCredit()
                                    },
                                    leadingIcon = { Icon(Icons.Default.PriceCheck, contentDescription = null, tint = Color(0xFF0288D1)) }
                                )
                            }
                            if (canAdjustBalance) {
                                DropdownMenuItem(
                                    text = { Text("تسوية / تعديل الرصيد يدوياً") },
                                    onClick = {
                                        menuExpanded = false
                                        onAdjustBalance()
                                    },
                                    leadingIcon = { Icon(Icons.Default.Tune, contentDescription = null) }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("مراسلة WhatsApp") },
                                onClick = {
                                    menuExpanded = false
                                    onWhatsApp()
                                },
                                leadingIcon = { Icon(Icons.Default.Send, contentDescription = null, tint = Color(0xFF25D366)) }
                            )
                            DropdownMenuItem(
                                text = { Text(if (customer.isActive) "تعطيل العميل" else "إعادة تفعيل العميل") },
                                onClick = {
                                    menuExpanded = false
                                    onToggleActive()
                                },
                                leadingIcon = {
                                    Icon(
                                        if (customer.isActive) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = null,
                                        tint = if (customer.isActive) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary
                                    )
                                }
                            )
                            Divider()
                            DropdownMenuItem(
                                text = { Text("حذف العميل", color = MaterialTheme.colorScheme.error) },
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
fun CustomerFormDialog(
    customer: CustomerEntity,
    isNew: Boolean,
    canManageCustomers: Boolean = true,
    isSaving: Boolean = false,
    defaultCountryCode: String = com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE,
    onDismiss: () -> Unit,
    onSave: (CustomerEntity) -> Unit
) {
    var name by remember { mutableStateOf(customer.name) }
    var phone by remember { mutableStateOf(customer.phone) }
    var address by remember { mutableStateOf(customer.address) }
    var initialBalance by remember { mutableStateOf(if (customer.balance != 0.0) customer.balance.toString() else "0") }
    var creditLimit by remember {
        mutableStateOf(
            when {
                customer.creditLimit > 0 -> customer.creditLimit.toString()
                isNew -> "5000"
                else -> ""
            }
        )
    }
    var creditDays by remember { mutableStateOf(if (customer.creditDays > 0) customer.creditDays.toString() else "0") }
    var isUnreliable by remember { mutableStateOf(customer.isUnreliable) }
    var unreliableReason by remember { mutableStateOf(customer.unreliableReason) }
    var customerType by remember {
        mutableStateOf(com.example.data.model.CustomerType.normalize(customer.customerType))
    }
    var defaultPriceTier by remember {
        mutableStateOf(com.example.data.model.CustomerPricing.effectiveTierForCustomer(customer).name)
    }
    var defaultDiscountPercentText by remember {
        mutableStateOf(
            if (customer.defaultDiscountPercent > 0.0) customer.defaultDiscountPercent.toString() else ""
        )
    }

    val parsedInitialBalance = if (!isNew) {
        customer.balance
    } else if (initialBalance.isBlank()) {
        0.0
    } else {
        com.example.util.UnitPolicy.parseSignedAmountOrNull(initialBalance)
    }
    val initialBalanceError = if (isNew && initialBalance.isNotBlank() && parsedInitialBalance == null) {
        "صيغة الرصيد غير صالحة"
    } else null

    val parsedCreditLimit = if (creditLimit.isBlank()) {
        0.0
    } else {
        com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(creditLimit)
    }
    val creditLimitError = if (creditLimit.isNotBlank() && parsedCreditLimit == null) {
        "صيغة الحد الائتماني غير صالحة"
    } else null

    val normalizedCreditDays = com.example.util.UnitPolicy.normalizeDecimalInput(creditDays)
    val parsedCreditDays = when {
        normalizedCreditDays.isEmpty() -> 0
        !Regex("^[0-9]+$").matches(normalizedCreditDays) -> null
        else -> normalizedCreditDays.toIntOrNull()
    }
    val creditDaysError = if (creditDays.isNotBlank() && parsedCreditDays == null) {
        "أدخل عدداً صحيحاً موجباً"
    } else null

    val parsedDiscount = if (defaultDiscountPercentText.isBlank()) {
        0.0
    } else {
        com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(defaultDiscountPercentText)
    }
    val discountError = when {
        defaultDiscountPercentText.isBlank() -> null
        parsedDiscount == null -> "صيغة النسبة غير صالحة"
        parsedDiscount > 100.0 -> "أدخل نسبة بين 0 و 100"
        else -> null
    }
    val hasNumericError = initialBalanceError != null || creditLimitError != null || creditDaysError != null || discountError != null

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = if (isNew) "إضافة عميل جديد" else "تعديل بيانات العميل",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("اسم العميل *") },
                    modifier = Modifier.fillMaxWidth().testTag("customer_name_input"),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text("رقم الهاتف / واتساب") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth().testTag("customer_phone_input"),
                    singleLine = true
                )
                Spacer(modifier = Modifier.height(4.dp))
                com.example.ui.components.PhoneNumberHintAndPreview(
                    rawPhone = phone,
                    defaultCountryCode = defaultCountryCode,
                    previewTestTag = "customer_phone_preview"
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text("العنوان") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                if (isNew) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = initialBalance,
                        onValueChange = { initialBalance = it },
                        label = { Text("رصيد افتتاحي (مديونية سابقة)") },
                        isError = initialBalanceError != null,
                        supportingText = initialBalanceError?.let { err -> { Text(err) } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("customer_initial_balance_input"),
                        singleLine = true
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = creditLimit,
                        onValueChange = { creditLimit = it },
                        label = { Text("الحد الائتماني") },
                        placeholder = { Text("0 (بدون حد)") },
                        isError = creditLimitError != null,
                        supportingText = {
                            Text(creditLimitError ?: "اتركها فارغة أو 0 = بدون حد ائتماني")
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("customer_credit_limit_input"),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = creditDays,
                        onValueChange = { creditDays = it },
                        label = { Text("فترة السماح (أيام)") },
                        placeholder = { Text("0") },
                        isError = creditDaysError != null,
                        supportingText = creditDaysError?.let { err -> { Text(err) } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("customer_credit_days_input"),
                        singleLine = true
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Customer Type (عميل / تاجر) + Default Price Tier + Default Discount %
                Text(
                    text = "نوع العميل",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
                Spacer(modifier = Modifier.height(4.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val types = listOf(
                        com.example.data.model.CustomerType.RETAIL,
                        com.example.data.model.CustomerType.MERCHANT
                    )
                    types.forEachIndexed { idx, type ->
                        val selected = customerType == type.name
                        SegmentedButton(
                            selected = selected,
                            enabled = canManageCustomers,
                            onClick = {
                                customerType = type.name
                                defaultPriceTier = com.example.data.model.CustomerType.defaultPriceTierFor(type.name).name
                            },
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = types.size),
                            modifier = Modifier.testTag("customer_type_toggle_${type.name}")
                        ) {
                            Text(type.labelAr)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "فئة السعر الافتراضية",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                ) {
                    com.example.data.model.PriceTier.entries.forEach { tier ->
                        FilterChip(
                            selected = defaultPriceTier == tier.name,
                            enabled = canManageCustomers,
                            onClick = { defaultPriceTier = tier.name },
                            label = { Text(tier.labelAr) },
                            modifier = Modifier.testTag("customer_price_tier_${tier.name}")
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = defaultDiscountPercentText,
                    onValueChange = {
                        defaultDiscountPercentText = it
                    },
                    enabled = canManageCustomers,
                    label = { Text("نسبة خصم التاجر المقترح (%)") },
                    placeholder = { Text("0") },
                    isError = discountError != null,
                    supportingText = {
                        Text(
                            discountError ?: "اقتراح اختياري يُعرض عند اختيار العميل ولا يُطبّق تلقائياً (0 = غير مفعّل)"
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("customer_default_discount_input"),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("عميل غير ملتزم", fontWeight = FontWeight.Bold)
                        Text(
                            "إظهار شارة تحذير وتنبيه عند البيع الآجل أو إنشاء طلب غير مدفوع مسبقاً",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = isUnreliable,
                        enabled = canManageCustomers,
                        onCheckedChange = { isUnreliable = it },
                        modifier = Modifier.testTag("customer_unreliable_switch")
                    )
                }

                if (isUnreliable) {
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedTextField(
                        value = unreliableReason,
                        onValueChange = { unreliableReason = it },
                        enabled = canManageCustomers,
                        label = { Text("سبب عدم الالتزام (اختياري)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("customer_unreliable_reason_input")
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = {
                            if (isSaving || name.isBlank() || hasNumericError) return@Button
                            val finalCreditLimit = parsedCreditLimit ?: return@Button
                            val finalCreditDays = parsedCreditDays ?: return@Button
                            val finalInitBal = parsedInitialBalance ?: return@Button
                            val finalDiscount = parsedDiscount ?: return@Button
                            val updated = customer.copy(
                                name = name.trim(),
                                phone = phone.trim(),
                                address = address.trim(),
                                balance = finalInitBal,
                                creditLimit = finalCreditLimit,
                                creditDays = finalCreditDays,
                                customerType = customerType,
                                defaultPriceTier = defaultPriceTier,
                                defaultDiscountPercent = com.example.util.round2(finalDiscount),
                                isUnreliable = isUnreliable,
                                unreliableReason = if (isUnreliable) unreliableReason.trim() else ""
                            )
                            onSave(updated)
                        },
                        enabled = name.isNotBlank() && !hasNumericError && !isSaving,
                        modifier = Modifier.weight(1.5f).testTag("save_customer_button")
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
                            Text("حفظ البيانات")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun UnreliableCustomerWarningDialog(
    customer: CustomerEntity,
    currency: String = "ج.م",
    actionDescription: String = "",
    isProcessing: Boolean = false,
    onProceed: () -> Unit,
    onCancel: () -> Unit
) {
    UnreliableCustomerWarningDialog(
        customerName = customer.name,
        unreliableReason = customer.unreliableReason,
        currentDebt = customer.balance,
        currency = currency,
        isProcessing = isProcessing,
        onProceed = onProceed,
        onCancel = onCancel
    )
}

@Composable
fun UnreliableCustomerWarningDialog(
    customerName: String,
    unreliableReason: String,
    currentDebt: Double,
    currency: String = "ج.م",
    isProcessing: Boolean = false,
    onProceed: () -> Unit,
    onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isProcessing) onCancel() },
        modifier = Modifier.testTag("unreliable_customer_warning_dialog"),
        icon = {
            Icon(
                imageVector = Icons.Default.WarningAmber,
                contentDescription = null,
                tint = Color(0xFFD97706),
                modifier = Modifier.size(34.dp)
            )
        },
        title = {
            Text(
                text = "⚠️ تنبيه: عميل غير ملتزم",
                fontWeight = FontWeight.Bold,
                color = Color(0xFFB45309)
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "أنت على وشك إتمام عملية غير مدفوعة بالكامل مع عميل مسجل كغير ملتزم:",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "اسم العميل: $customerName",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = "السبب المسجل: ${unreliableReason.ifBlank { "غير محدد" }}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF92400E)
                )
                Text(
                    text = "إجمالي المديونية الحالية: %.2f %s".format(currentDebt, currency),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (!isProcessing) onProceed() },
                enabled = !isProcessing,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD97706)),
                modifier = Modifier.testTag("unreliable_customer_proceed_btn")
            ) {
                if (isProcessing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("جاري الحفظ...", fontWeight = FontWeight.Bold)
                } else {
                    Text("متابعة", fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onCancel,
                enabled = !isProcessing,
                modifier = Modifier.testTag("unreliable_customer_cancel_btn")
            ) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
fun CustomerPaymentDialog(
    customer: CustomerEntity,
    accounts: List<AccountEntity>,
    currency: String,
    openInvoices: List<SaleEntity> = emptyList(),
    preselectedSaleId: String? = null,
    isSaving: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: ((amount: Double, accountId: String, notes: String) -> Unit)? = null,
    onConfirmWithDetails: ((amount: Double, accountId: String, notes: String, paymentMethod: String, paymentDateMillis: Long, targetSaleId: String?) -> Unit)? = null
) {
    val preselectedSale = remember(openInvoices, preselectedSaleId) {
        preselectedSaleId?.let { id -> openInvoices.firstOrNull { it.id == id } }
    }
    val initialAmount = remember(customer.id, preselectedSale?.id) {
        val defaultAmt = preselectedSale?.let {
            com.example.util.CustomerAccountUtils.effectiveOpenRemaining(it)
        } ?: maxOf(0.0, customer.balance)
        if (defaultAmt > 0.005) String.format(Locale.US, "%.2f", round2(defaultAmt)) else ""
    }
    var amountInput by remember(customer.id, preselectedSale?.id) { mutableStateOf(initialAmount) }
    var selectedAccountId by remember { mutableStateOf(accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id ?: "") }
    var paymentMethod by remember { mutableStateOf("نقدي") }
    var selectedDateOffsetDays by remember { mutableIntStateOf(0) } // 0=اليوم، 1=أمس، 2=قبل يومين
    var selectedSaleId by remember(preselectedSaleId) { mutableStateOf(preselectedSaleId) }
    var notes by remember { mutableStateOf("سداد دفعة من الحساب") }

    val paymentMethods = remember { listOf("نقدي", "تحويل بنكي", "فودافون كاش", "إنستاباي", "شيك") }
    val dateOptions = remember { listOf(0 to "اليوم", 1 to "أمس", 2 to "قبل يومين") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text("تحصيل دفعة من العميل: ${customer.name}", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Text("إجمالي المديونية الحالية: %.2f %s".format(Locale.US, customer.balance, currency), color = Color.Red, style = MaterialTheme.typography.bodySmall)

                Spacer(modifier = Modifier.height(12.dp))

                val parsedPaymentAmount = com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(amountInput)?.let { round2(it) }
                val paymentAmountError = when {
                    amountInput.isBlank() -> "يرجى إدخال المبلغ المحصل"
                    parsedPaymentAmount == null -> "صيغة المبلغ غير صالحة"
                    parsedPaymentAmount <= 0.0 -> "المبلغ يجب أن يكون أكبر من الصفر"
                    else -> null
                }
                val isPaymentAmountValid = parsedPaymentAmount != null && parsedPaymentAmount > 0.0

                OutlinedTextField(
                    value = amountInput,
                    onValueChange = { amountInput = it },
                    label = { Text("المبلغ المحصل ($currency)") },
                    isError = amountInput.isNotBlank() && !isPaymentAmountValid,
                    supportingText = paymentAmountError?.let { msg -> { Text(msg) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("payment_amount_input"),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(10.dp))
                Text("الحساب المستلم للمبلغ:", style = MaterialTheme.typography.labelMedium)
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                    items(accounts, key = { it.id }, contentType = { "account" }) { acc ->
                        FilterChip(
                            selected = selectedAccountId == acc.id,
                            onClick = { selectedAccountId = acc.id },
                            label = { Text(acc.name) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text("طريقة الدفع:", style = MaterialTheme.typography.labelMedium)
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                    items(paymentMethods) { method ->
                        FilterChip(
                            selected = paymentMethod == method,
                            onClick = { paymentMethod = method },
                            label = { Text(method, fontSize = 12.sp) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text("تاريخ التحصيل:", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                    dateOptions.forEach { (daysAgo, label) ->
                        FilterChip(
                            selected = selectedDateOffsetDays == daysAgo,
                            onClick = { selectedDateOffsetDays = daysAgo },
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }

                if (openInvoices.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("توزيع الدفعة على الفواتير:", style = MaterialTheme.typography.labelMedium)
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                        item(key = "auto_fifo") {
                            FilterChip(
                                selected = selectedSaleId == null,
                                onClick = { selectedSaleId = null },
                                label = { Text("تلقائي (الأقدم أولاً)", fontSize = 11.sp) }
                            )
                        }
                        items(openInvoices, key = { it.id }) { sale ->
                            val openRem = com.example.util.CustomerAccountUtils.effectiveOpenRemaining(sale)
                            FilterChip(
                                selected = selectedSaleId == sale.id,
                                onClick = { selectedSaleId = sale.id },
                                label = {
                                    Text(
                                        "#${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)} (%.0f)".format(Locale.US, openRem),
                                        fontSize = 11.sp
                                    )
                                }
                            )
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
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = {
                            if (isSaving) return@Button
                            val amount = parsedPaymentAmount ?: return@Button
                            if (amount > 0.0 && selectedAccountId.isNotBlank()) {
                                val dateMillis = System.currentTimeMillis() - (selectedDateOffsetDays * 24L * 60L * 60L * 1000L)
                                if (onConfirmWithDetails != null) {
                                    onConfirmWithDetails(amount, selectedAccountId, notes, paymentMethod, dateMillis, selectedSaleId)
                                } else {
                                    onConfirm?.invoke(amount, selectedAccountId, notes)
                                }
                            }
                        },
                        enabled = isPaymentAmountValid && selectedAccountId.isNotBlank() && !isSaving,
                        modifier = Modifier.weight(1.5f).testTag("confirm_payment_button")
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
                            Text("تأكيد التحصيل")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CustomerCreditPayoutDialog(
    customer: CustomerEntity,
    accounts: List<AccountEntity>,
    currency: String,
    isSaving: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (amount: Double, accountId: String, notes: String) -> Unit
) {
    val defaultCreditAmount = if (customer.balance < 0) -customer.balance else 0.0
    var amountInput by remember { mutableStateOf(defaultCreditAmount.toString()) }
    var selectedAccountId by remember { mutableStateOf(accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id ?: "") }
    var notes by remember { mutableStateOf("صرف رصيد دائن نقداً للعميل") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(
                    text = "صرف رصيد دائن للعميل نقداً",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = "العميل: ${customer.name}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "الرصيد الدائن الحالي للعميل: %.2f %s".format(defaultCreditAmount, currency),
                    color = Color(0xFF0288D1),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodySmall
                )

                Spacer(modifier = Modifier.height(12.dp))

                val parsedAmount = com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(
                    normalizeArabicDigits(amountInput)
                )?.let { round2(it) }
                val amountError = when {
                    amountInput.isBlank() -> null
                    parsedAmount == null -> "صيغة المبلغ غير صالحة"
                    parsedAmount <= 0.0 -> "المبلغ يجب أن يكون أكبر من الصفر"
                    else -> null
                }
                val isAmountValid = parsedAmount != null && parsedAmount > 0.0

                OutlinedTextField(
                    value = amountInput,
                    onValueChange = { amountInput = it },
                    label = { Text("المبلغ المراد صرفه نقداً للعميل ($currency)") },
                    isError = amountError != null,
                    supportingText = amountError?.let { err -> { Text(err) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().testTag("credit_payout_amount_input"),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(10.dp))
                Text("الخزينة المنصرف منها المبلغ:", style = MaterialTheme.typography.labelMedium)
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                    items(accounts, key = { it.id }, contentType = { "account" }) { acc ->
                        FilterChip(
                            selected = selectedAccountId == acc.id,
                            onClick = { selectedAccountId = acc.id },
                            label = { Text(acc.name) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("ملاحظة أو سبب الصرف") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(16.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = {
                            if (isSaving) return@Button
                            val amount = parsedAmount ?: return@Button
                            if (amount > 0.0 && selectedAccountId.isNotBlank()) {
                                onConfirm(amount, selectedAccountId, notes)
                            }
                        },
                        enabled = isAmountValid && selectedAccountId.isNotBlank() && !isSaving,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0288D1)),
                        modifier = Modifier.weight(1.5f).testTag("confirm_credit_payout_button")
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
                            Text("تأكيد صرف الرصيد")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CustomerBalanceAdjustmentDialog(
    customer: CustomerEntity,
    currency: String,
    isSaving: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (newBalance: Double, reason: String) -> Unit
) {
    var newBalanceInput by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("تصحيح محاسبي للرصيد") }
    var pendingNewBalance by remember { mutableStateOf<Double?>(null) }

    val parsedNewBalance = com.example.util.UnitPolicy.parseSignedAmountOrNull(
        normalizeArabicDigits(newBalanceInput)
    )
    val isBalanceInvalid = newBalanceInput.isNotBlank() && parsedNewBalance == null
    val balanceMessage = when {
        newBalanceInput.isBlank() -> "يرجى إدخال الرصيد الجديد"
        parsedNewBalance == null -> "صيغة الرصيد غير صالحة"
        else -> null
    }
    val oldBalance = round2(customer.balance)

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(
                    text = "تسوية وتصحيح رصيد العميل يدوياً",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
                Text("العميل: ${customer.name}", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "الرصيد الحالي في النظام: %.2f %s".format(Locale.US, oldBalance, currency),
                    color = if (oldBalance > 0) Color.Red else Color(0xFF0288D1),
                    style = MaterialTheme.typography.bodySmall
                )

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = newBalanceInput,
                    onValueChange = { newBalanceInput = it },
                    label = { Text("الرصيد الجديد المطلوب تحديده ($currency)") },
                    isError = isBalanceInvalid,
                    supportingText = balanceMessage?.let { msg -> { Text(msg) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().testTag("adjust_balance_input"),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledTonalButton(
                        onClick = { newBalanceInput = "0.0" },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("تصفير الحساب (0.00)", fontSize = 11.sp)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text("سبب التسوية (سيتم حفظه في سجل العمليات)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(16.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = {
                            val newBal = parsedNewBalance ?: return@Button
                            pendingNewBalance = newBal
                        },
                        enabled = parsedNewBalance != null,
                        modifier = Modifier.weight(1.5f).testTag("adjust_balance_save_button")
                    ) {
                        Text("حفظ وتعديل الرصيد")
                    }
                }
            }
        }
    }

    pendingNewBalance?.let { targetNewBalance ->
        val diff = round2(targetNewBalance - oldBalance)
        val diffPrefix = if (diff > 0.0) "+" else ""
        AlertDialog(
            onDismissRequest = { pendingNewBalance = null },
            modifier = Modifier.testTag("adjust_balance_confirm_dialog"),
            title = { Text("تأكيد تعديل الرصيد", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "الرصيد القديم: %.2f %s".format(Locale.US, oldBalance, currency),
                        modifier = Modifier.testTag("adjust_balance_old_text")
                    )
                    Text(
                        text = "الرصيد الجديد: %.2f %s".format(Locale.US, targetNewBalance, currency),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("adjust_balance_new_text")
                    )
                    Text(
                        text = "الفرق: %s%.2f %s".format(Locale.US, diffPrefix, diff, currency),
                        color = when {
                            diff > 0.0 -> Color(0xFFD32F2F)
                            diff < 0.0 -> Color(0xFF2E7D32)
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("adjust_balance_diff_text")
                    )
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingNewBalance = null }) {
                    Text("تراجع")
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isSaving) return@Button
                        pendingNewBalance = null
                        onConfirm(targetNewBalance, reason.ifBlank { "تسوية رصيد يدوية" })
                    },
                    enabled = !isSaving,
                    modifier = Modifier.testTag("adjust_balance_confirm_button")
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
                        Text("تأكيد الحفظ")
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun CustomerStatementDialog(
    customer: CustomerEntity,
    viewModel: MainViewModel,
    currency: String,
    onDismiss: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    var debouncedSearch by remember { mutableStateOf("") }
    var limit by remember(customer.id) { mutableIntStateOf(200) }

    LaunchedEffect(search, customer.id) {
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

    val queryParams by rememberUpdatedState(Triple(customer, debouncedSearch, limit))
    val sales by remember(viewModel) {
        snapshotFlow { queryParams }
            .flatMapLatest { (cust, q, lim) ->
                viewModel.getCustomerSalesPaged(cust.id, cust.name, cust.phone, q, lim)
            }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val countParams by rememberUpdatedState(Pair(customer, debouncedSearch))
    val matchingCount by remember(viewModel) {
        snapshotFlow { countParams }
            .flatMapLatest { (cust, q) ->
                viewModel.getCustomerSalesMatchingCount(cust.id, cust.name, cust.phone, q)
            }
    }.collectAsStateWithLifecycle(initialValue = 0)

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.8f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("كشف حساب العميل", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = null) }
                }

                Text(customer.name, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text("الرصيد المتبقي: %.2f %s".format(customer.balance, currency), fontWeight = FontWeight.SemiBold, color = if (customer.balance > 0) Color.Red else Color(0xFF2E7D32))

                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("ابحث برقم الفاتورة...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth().testTag("customer_sales_search_input"),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Divider()
                Spacer(modifier = Modifier.height(8.dp))

                if (sales.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("لا توجد فواتير مسجلة لهذا العميل بعد", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(sales, key = { it.id }, contentType = { "sale" }) { s ->
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))) {
                                Row(
                                    modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column {
                                        Text("فاتورة #${com.example.util.InvoiceNumbering.format(s.invoiceNumber)}", fontWeight = FontWeight.Bold)
                                        Text("المدفوع: %.2f | المتبقي: %.2f".format(s.paidAmount, s.remainingAmount), style = MaterialTheme.typography.bodySmall)
                                    }
                                    Text("%.2f %s".format(s.finalAmount, currency), fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        if (sales.size < matchingCount) {
                            item(key = "load_more_customer_sales") {
                                OutlinedButton(
                                    onClick = { limit += 200 },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp)
                                        .testTag("load_more_customer_sales_button")
                                ) {
                                    Text("عرض المزيد (${sales.size} من $matchingCount)")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.model.AccountEntity
import com.example.data.model.PurchaseEntity
import com.example.data.model.SupplierEntity
import com.example.ui.MainViewModel
import com.example.ui.components.EmptyState
import com.example.ui.components.StatusBadge
import com.example.ui.components.dialogMaxWidth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    val cloudSyncState by viewModel.cloudSyncManager.state.collectAsStateWithLifecycle()
    val pendingSupplierIds = cloudSyncState.pendingRowIdsByTable[com.example.cloud.SyncTableRegistry.TABLE_SUPPLIERS].orEmpty()
    val currency = settings?.currencySymbol ?: "ج.م"

    var search by remember { mutableStateOf("") }
    var selectedActiveFilter by remember { mutableStateOf("ACTIVE") } // ACTIVE (default: نشط), ALL (الكل), INACTIVE (معطل)
    var supplierToEdit by remember { mutableStateOf<SupplierEntity?>(null) }
    var isNewSupplier by remember { mutableStateOf(false) }
    var showSupplierDialog by remember { mutableStateOf(false) }
    var supplierForPayment by remember { mutableStateOf<SupplierEntity?>(null) }
    var supplierForStatement by remember { mutableStateOf<SupplierEntity?>(null) }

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
        SupplierPaymentDialog(
            supplier = supplier,
            accounts = accounts,
            currency = currency,
            onDismiss = { supplierForPayment = null },
            onConfirm = { amount, accountId, notes ->
                viewModel.recordSupplierPayment(supplier.id, amount, accountId, notes)
                supplierForPayment = null
            }
        )
    }

    supplierForStatement?.let { supplier ->
        SupplierStatementDialog(
            supplier = supplier,
            viewModel = viewModel,
            currency = currency,
            onDismiss = { supplierForStatement = null }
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
                            if (supplier.balance > 0) {
                                DropdownMenuItem(
                                    text = { Text("سداد دفعة للمورد") },
                                    onClick = {
                                        menuExpanded = false
                                        onPayment()
                                    },
                                    leadingIcon = { Icon(Icons.Default.Payment, contentDescription = null) }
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
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = {
                            if (name.isBlank()) return@Button
                            onSave(
                                supplier.copy(
                                    name = name.trim(),
                                    phone = phone.trim(),
                                    address = address.trim(),
                                    balance = initialBalance.toDoubleOrNull() ?: supplier.balance
                                )
                            )
                        },
                        enabled = name.isNotBlank(),
                        modifier = Modifier.weight(1.5f)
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
    onDismiss: () -> Unit,
    onConfirm: (amount: Double, accountId: String, notes: String) -> Unit
) {
    var amountInput by remember { mutableStateOf(supplier.balance.toString()) }
    var selectedAccountId by remember { mutableStateOf(accounts.firstOrNull()?.id ?: "") }
    var notes by remember { mutableStateOf("سداد مستحقات توريد") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("سداد دفعة للمورد: ${supplier.name}", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Text("إجمالي المستحق له: %.2f %s".format(supplier.balance, currency), color = Color.Red, style = MaterialTheme.typography.bodySmall)

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = amountInput,
                    onValueChange = { amountInput = it },
                    label = { Text("المبلغ المسدد ($currency)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(10.dp))
                Text("الحساب المالي المسحوب منه:", style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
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
                    label = { Text("ملاحظة (اختياري)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(16.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = {
                            val amount = amountInput.toDoubleOrNull() ?: 0.0
                            if (amount > 0 && selectedAccountId.isNotBlank()) {
                                onConfirm(amount, selectedAccountId, notes)
                            }
                        },
                        modifier = Modifier.weight(1.5f)
                    ) {
                        Text("تأكيد السداد")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun SupplierStatementDialog(
    supplier: SupplierEntity,
    viewModel: MainViewModel,
    currency: String,
    onDismiss: () -> Unit
) {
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

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.75f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("كشف حساب المورد", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = null) }
                }

                Text(supplier.name, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text("المتبقي له: %.2f %s".format(supplier.balance, currency), color = Color.Red, fontWeight = FontWeight.Bold)

                Spacer(modifier = Modifier.height(10.dp))
                Divider()
                Spacer(modifier = Modifier.height(8.dp))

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
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column {
                                        Text("فاتورة شراء #${com.example.util.InvoiceNumbering.format(p.invoiceNumber)}", fontWeight = FontWeight.Bold)
                                        Text("المدفوع: %.2f | المتبقي: %.2f".format(p.paidAmount, p.remainingAmount), style = MaterialTheme.typography.bodySmall)
                                    }
                                    Text("%.2f %s".format(p.finalAmount, currency), fontWeight = FontWeight.Bold)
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
        }
    }
}

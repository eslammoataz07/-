package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.AccountEntity
import com.example.data.model.ExpenseEntity
import com.example.data.model.IncomeEntity
import com.example.ui.MainViewModel
import com.example.ui.components.EmptyState
import com.example.ui.components.FabSafeAnimatedVisibility
import com.example.ui.components.dialogMaxWidth
import com.example.ui.components.fabSafeBottomPadding
import com.example.ui.components.rememberFabVisibility
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalCoroutinesApi::class)
@Composable
fun ExpensesIncomeScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    var selectedTab by remember { mutableIntStateOf(0) }
    val totalExpensesCount by viewModel.totalExpensesCount.collectAsStateWithLifecycle()
    val totalIncomesCount by viewModel.totalIncomesCount.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val currency = settings?.currencySymbol ?: "ج.م"

    var search by remember { mutableStateOf("") }
    var debouncedSearch by remember { mutableStateOf("") }
    var expensesLimit by remember { mutableIntStateOf(200) }
    var incomesLimit by remember { mutableIntStateOf(200) }

    LaunchedEffect(search) {
        val trimmed = search.trim()
        if (trimmed.isEmpty()) {
            debouncedSearch = ""
            expensesLimit = 200
            incomesLimit = 200
        } else {
            kotlinx.coroutines.delay(250)
            debouncedSearch = trimmed
            expensesLimit = 200
            incomesLimit = 200
        }
    }

    val expQueryState by rememberUpdatedState(Pair(debouncedSearch, expensesLimit))
    val expenses by remember(viewModel) {
        snapshotFlow { expQueryState }
            .flatMapLatest { (q, lim) -> viewModel.getExpensesHistoryPaged(q, lim) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val incQueryState by rememberUpdatedState(Pair(debouncedSearch, incomesLimit))
    val incomes by remember(viewModel) {
        snapshotFlow { incQueryState }
            .flatMapLatest { (q, lim) -> viewModel.getIncomesHistoryPaged(q, lim) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val searchState by rememberUpdatedState(debouncedSearch)
    val matchingExpensesCount by remember(viewModel) {
        snapshotFlow { searchState }
            .flatMapLatest { q -> viewModel.getExpensesHistoryMatchingCount(q) }
    }.collectAsStateWithLifecycle(initialValue = 0)

    val matchingIncomesCount by remember(viewModel) {
        snapshotFlow { searchState }
            .flatMapLatest { q -> viewModel.getIncomesHistoryMatchingCount(q) }
    }.collectAsStateWithLifecycle(initialValue = 0)

    var showAddExpenseDialog by remember { mutableStateOf(false) }
    var showAddIncomeDialog by remember { mutableStateOf(false) }
    var expenseToDelete by remember { mutableStateOf<ExpenseEntity?>(null) }
    var incomeToDelete by remember { mutableStateOf<IncomeEntity?>(null) }
    val expensesListState = rememberLazyListState()
    val incomesListState = rememberLazyListState()
    val expensesFabVisible = rememberFabVisibility(expensesListState)
    val incomesFabVisible = rememberFabVisibility(incomesListState)
    val fabVisible = if (selectedTab == 0) expensesFabVisible else incomesFabVisible

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("المصروفات والإيرادات", fontWeight = FontWeight.Bold) },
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
                        if (selectedTab == 0) showAddExpenseDialog = true
                        else showAddIncomeDialog = true
                    },
                    containerColor = if (selectedTab == 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    contentColor = Color.White,
                    modifier = Modifier.testTag("add_expense_income_fab")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("expenses_income_screen")
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("المصروفات ($totalExpensesCount)") },
                    icon = { Icon(Icons.Default.MoneyOff, contentDescription = null) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("الإيرادات الأخرى ($totalIncomesCount)") },
                    icon = { Icon(Icons.Default.AttachMoney, contentDescription = null) }
                )
            }

            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("ابحث بالتصنيف، المصدر، الملاحظات، أو الخزينة...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .testTag("expenses_income_search_input"),
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )

            if (selectedTab == 0) {
                // Expenses List
                if (expenses.isEmpty()) {
                    EmptyState(
                        icon = Icons.Default.MoneyOff,
                        title = "لا توجد مصروفات مسجلة",
                        message = "سجل مصروفات المحل مثل الإيجار والكهرباء والرواتب لحساب الأرباح الصافية بدقة"
                    )
                } else {
                    LazyColumn(
                        state = expensesListState,
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = fabSafeBottomPadding()
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(expenses, key = { it.id }, contentType = { "expense" }) { exp ->
                            ExpenseRowCard(
                                expense = exp,
                                currency = currency,
                                onDelete = { expenseToDelete = exp }
                            )
                        }
                        if (expenses.size < matchingExpensesCount) {
                            item(key = "load_more_expenses") {
                                OutlinedButton(
                                    onClick = { expensesLimit += 200 },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp)
                                        .testTag("load_more_expenses_button")
                                ) {
                                    Text("عرض المزيد (${expenses.size} من $matchingExpensesCount)")
                                }
                            }
                        }
                    }
                }
            } else {
                // Incomes List
                if (incomes.isEmpty()) {
                    EmptyState(
                        icon = Icons.Default.AttachMoney,
                        title = "لا توجد إيرادات مسجلة",
                        message = "سجل الإيرادات المتنوعة والعمولات لتضاف لرصيد الخزينة"
                    )
                } else {
                    LazyColumn(
                        state = incomesListState,
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = fabSafeBottomPadding()
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(incomes, key = { it.id }, contentType = { "income" }) { inc ->
                            IncomeRowCard(
                                income = inc,
                                currency = currency,
                                onDelete = { incomeToDelete = inc }
                            )
                        }
                        if (incomes.size < matchingIncomesCount) {
                            item(key = "load_more_incomes") {
                                OutlinedButton(
                                    onClick = { incomesLimit += 200 },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp)
                                        .testTag("load_more_incomes_button")
                                ) {
                                    Text("عرض المزيد (${incomes.size} من $matchingIncomesCount)")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Safe Delete Dialogs
    expenseToDelete?.let { exp ->
        AlertDialog(
            onDismissRequest = { expenseToDelete = null },
            icon = { Icon(Icons.Default.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("⚠️ حذف المصروف؟", fontWeight = FontWeight.Bold) },
            text = {
                Text("هل أنت متأكد من حذف هذا المصروف: '${exp.category}' بقيمة ${String.format(Locale.US, "%.2f %s", exp.amount, currency)}؟\n\nسيتم استرجاع وإيداع المبلغ في رصيد الخزينة/الحساب تلقائياً.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteExpenseSafe(exp)
                        expenseToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("حذف المصروف")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { expenseToDelete = null }) {
                    Text("إلغاء")
                }
            }
        )
    }

    incomeToDelete?.let { inc ->
        AlertDialog(
            onDismissRequest = { incomeToDelete = null },
            icon = { Icon(Icons.Default.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("⚠️ حذف الإيراد؟", fontWeight = FontWeight.Bold) },
            text = {
                Text("هل أنت متأكد من حذف هذا الإيراد: '${inc.source}' بقيمة ${String.format(Locale.US, "%.2f %s", inc.amount, currency)}؟\n\nسيتم خصم المبلغ من رصيد الخزينة/الحساب المرتبط به تلقائياً.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteIncomeSafe(inc)
                        incomeToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("حذف الإيراد")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { incomeToDelete = null }) {
                    Text("إلغاء")
                }
            }
        )
    }

    if (showAddExpenseDialog) {
        AddExpenseDialog(
            accounts = accounts,
            currency = currency,
            onDismiss = { showAddExpenseDialog = false },
            onValidationError = { msg -> viewModel.showMessage(msg) },
            onConfirm = { cat, amt, accId, notes ->
                if (accId.isBlank() || accounts.none { it.id == accId }) {
                    viewModel.showMessage("اختر الخزينة")
                } else {
                    viewModel.addExpense(cat, amt, accId, notes) { showAddExpenseDialog = false }
                }
            }
        )
    }

    if (showAddIncomeDialog) {
        AddIncomeDialog(
            accounts = accounts,
            currency = currency,
            onDismiss = { showAddIncomeDialog = false },
            onConfirm = { src, amt, accId, notes ->
                if (accId.isBlank() || accounts.none { it.id == accId }) {
                    viewModel.showMessage("اختر الخزينة")
                } else {
                    viewModel.addIncome(src, amt, accId, notes) { showAddIncomeDialog = false }
                }
            }
        )
    }
}

@Composable
fun ExpenseRowCard(
    expense: ExpenseEntity,
    currency: String,
    onDelete: () -> Unit
) {
    val df = remember { SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()) }
    var menuExpanded by remember { mutableStateOf(false) }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(expense.category, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Text(
                    text = "${expense.notes.ifBlank { "بدون تفاصيل" }} • ${df.format(Date(expense.date))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = String.format(Locale.US, "-%.2f %s", expense.amount, currency),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.Red
                )
                Spacer(modifier = Modifier.width(4.dp))
                Box {
                    IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.MoreVert, contentDescription = "المزيد", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("حذف المصروف", color = MaterialTheme.colorScheme.error) },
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

@Composable
fun IncomeRowCard(
    income: IncomeEntity,
    currency: String,
    onDelete: () -> Unit
) {
    val df = remember { SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()) }
    var menuExpanded by remember { mutableStateOf(false) }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(income.source, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Text(
                    text = "${income.notes.ifBlank { "إيراد إضافي" }} • ${df.format(Date(income.date))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = String.format(Locale.US, "+%.2f %s", income.amount, currency),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color(0xFF2E7D32)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Box {
                    IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.MoreVert, contentDescription = "المزيد", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("حذف الإيراد", color = MaterialTheme.colorScheme.error) },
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

@Composable
fun AddExpenseDialog(
    accounts: List<AccountEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onValidationError: (String) -> Unit = {},
    onConfirm: (category: String, amount: Double, accountId: String, notes: String) -> Unit
) {
    val categories = listOf("إيجار المحل", "كهرباء ومياه", "بضاعة ونواقص", "شحن وتوصيل", "رواتب موظفين", "صيانة وأدوات", "دعاية وإعلان", "أخرى")
    var selectedCategory by remember { mutableStateOf(categories.first()) }
    var customCategory by remember { mutableStateOf("") }
    var amountInput by remember { mutableStateOf("") }
    var selectedAccountId by remember { mutableStateOf(accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id ?: "") }
    var notes by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("تسجيل مصروف سريع 💸", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                Spacer(modifier = Modifier.height(12.dp))

                val parsedExpenseAmount = com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(amountInput)
                val expenseAmountError = when {
                    amountInput.isBlank() -> null
                    parsedExpenseAmount == null -> "صيغة المبلغ غير صالحة"
                    parsedExpenseAmount <= 0.0 -> "مبلغ المصروف يجب أن يكون أكبر من الصفر"
                    else -> null
                }

                // 1. Amount First
                OutlinedTextField(
                    value = amountInput,
                    onValueChange = {
                        amountInput = com.example.util.UnitPolicy.normalizeDecimalInput(it)
                        errorMessage = null
                    },
                    label = { Text("قيمة المبلغ ($currency) *") },
                    isError = expenseAmountError != null,
                    supportingText = expenseAmountError?.let { err -> { Text(err) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("expense_amount_input"),
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp)
                )

                Spacer(modifier = Modifier.height(10.dp))

                // 2. Category Quick Chips
                Text("نوع المصروف:", style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                    items(categories, key = { it }) { cat ->
                        FilterChip(
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = cat },
                            label = { Text(cat) }
                        )
                    }
                }

                if (selectedCategory == "أخرى") {
                    OutlinedTextField(
                        value = customCategory,
                        onValueChange = { customCategory = it },
                        label = { Text("اكتب نوع المصروف") },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                // 3. Notes (Optional)
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("ملاحظة أو بيان (اختياري)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp)
                )

                Spacer(modifier = Modifier.height(6.dp))
                Text("الخصم من خزينة:", style = MaterialTheme.typography.labelSmall)
                if (accounts.isEmpty()) {
                    Text(
                        text = "اختر الخزينة (لا توجد خزينة مسجلة حالياً)",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 2.dp)) {
                        items(accounts, key = { it.id }, contentType = { "account" }) { acc ->
                            FilterChip(
                                selected = selectedAccountId == acc.id,
                                onClick = {
                                    selectedAccountId = acc.id
                                    errorMessage = null
                                },
                                label = { Text(acc.name) }
                            )
                        }
                    }
                }

                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = errorMessage!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("expense_error_message")
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = {
                            val amt = parsedExpenseAmount
                            val finalCat = if (selectedCategory == "أخرى" && customCategory.isNotBlank()) customCategory else selectedCategory
                            if (selectedAccountId.isBlank() || accounts.none { it.id == selectedAccountId }) {
                                errorMessage = "اختر الخزينة"
                                onValidationError("اختر الخزينة")
                                return@Button
                            }
                            if (amt == null) {
                                errorMessage = "صيغة المبلغ غير صالحة"
                                onValidationError("صيغة المبلغ غير صالحة")
                                return@Button
                            }
                            if (amt <= 0.0) {
                                errorMessage = "مبلغ المصروف يجب أن يكون أكبر من الصفر"
                                onValidationError("مبلغ المصروف يجب أن يكون أكبر من الصفر")
                                return@Button
                            }
                            errorMessage = null
                            onConfirm(finalCat, amt, selectedAccountId, notes)
                        },
                        enabled = parsedExpenseAmount != null && parsedExpenseAmount > 0.0,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.weight(1.8f).testTag("save_expense_button")
                    ) {
                        Text("حفظ المصروف", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun AddIncomeDialog(
    accounts: List<AccountEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onConfirm: (source: String, amount: Double, accountId: String, notes: String) -> Unit
) {
    val presetSources = listOf("إيراد خدمات", "عمولات وتسويق", "استرداد مبالغ", "شحن إضافي", "أخرى")
    var selectedSource by remember { mutableStateOf(presetSources.first()) }
    var customSource by remember { mutableStateOf("") }
    var amountInput by remember { mutableStateOf("") }
    var selectedAccountId by remember { mutableStateOf(accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id ?: "") }
    var notes by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("تسجيل إيراد سريع 💰", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                Spacer(modifier = Modifier.height(12.dp))

                val parsedIncomeAmount = com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(amountInput)
                val incomeAmountError = when {
                    amountInput.isBlank() -> null
                    parsedIncomeAmount == null -> "صيغة المبلغ غير صالحة"
                    parsedIncomeAmount <= 0.0 -> "مبلغ الإيراد يجب أن يكون أكبر من الصفر"
                    else -> null
                }

                // 1. Amount
                OutlinedTextField(
                    value = amountInput,
                    onValueChange = {
                        amountInput = com.example.util.UnitPolicy.normalizeDecimalInput(it)
                        errorMessage = null
                    },
                    label = { Text("قيمة الإيراد ($currency) *") },
                    isError = incomeAmountError != null,
                    supportingText = incomeAmountError?.let { err -> { Text(err) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("income_amount_input"),
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp)
                )

                Spacer(modifier = Modifier.height(10.dp))

                // 2. Source chips
                Text("مصدر الإيراد:", style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                    items(presetSources, key = { it }) { src ->
                        FilterChip(
                            selected = selectedSource == src,
                            onClick = { selectedSource = src },
                            label = { Text(src) }
                        )
                    }
                }

                if (selectedSource == "أخرى") {
                    OutlinedTextField(
                        value = customSource,
                        onValueChange = { customSource = it },
                        label = { Text("اكتب مصدر الإيراد") },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("ملاحظات (اختياري)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp)
                )

                Spacer(modifier = Modifier.height(6.dp))
                Text("الإيداع في خزينة:", style = MaterialTheme.typography.labelSmall)
                if (accounts.isEmpty()) {
                    Text(
                        text = "اختر الخزينة (لا توجد خزينة مسجلة حالياً)",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 2.dp)) {
                        items(accounts, key = { it.id }, contentType = { "account" }) { acc ->
                            FilterChip(
                                selected = selectedAccountId == acc.id,
                                onClick = {
                                    selectedAccountId = acc.id
                                    errorMessage = null
                                },
                                label = { Text(acc.name) }
                            )
                        }
                    }
                }

                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = errorMessage!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("income_error_message")
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = {
                            val amt = parsedIncomeAmount
                            val finalSrc = if (selectedSource == "أخرى" && customSource.isNotBlank()) customSource else selectedSource
                            if (selectedAccountId.isBlank() || accounts.none { it.id == selectedAccountId }) {
                                errorMessage = "اختر الخزينة"
                                return@Button
                            }
                            if (amt == null) {
                                errorMessage = "صيغة المبلغ غير صالحة"
                                return@Button
                            }
                            if (amt <= 0.0) {
                                errorMessage = "مبلغ الإيراد يجب أن يكون أكبر من الصفر"
                                return@Button
                            }
                            errorMessage = null
                            onConfirm(finalSrc, amt, selectedAccountId, notes)
                        },
                        enabled = parsedIncomeAmount != null && parsedIncomeAmount > 0.0,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                        modifier = Modifier.weight(1.8f).testTag("save_income_button")
                    ) {
                        Text("حفظ الإيراد", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

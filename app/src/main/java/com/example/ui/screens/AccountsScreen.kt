package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import com.example.data.model.AccountType
import com.example.data.model.Permissions
import com.example.ui.MainViewModel
import com.example.ui.components.FabSafeAnimatedVisibility
import com.example.ui.components.StatCard
import com.example.ui.components.dialogMaxWidth
import com.example.ui.components.fabSafeBottomPadding
import com.example.ui.components.rememberFabVisibility
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val canTransferOrAdd = currentUser?.hasPermission(Permissions.ACCOUNTS_TRANSFER) == true

    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val totalBalance by viewModel.totalAccountsBalance.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val currency = settings?.currencySymbol ?: "ج.م"

    var showAddAccountDialog by remember { mutableStateOf(false) }
    var showTransferDialog by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val fabVisible = rememberFabVisibility(listState)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("الحسابات والخزائن المالية", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                }
            )
        },
        floatingActionButton = {
            if (canTransferOrAdd) {
                FabSafeAnimatedVisibility(visible = fabVisible) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ExtendedFloatingActionButton(
                            onClick = { showTransferDialog = true },
                            icon = { Icon(Icons.Default.SwapHoriz, contentDescription = null) },
                            text = { Text("تحويل بين الحسابات") },
                            containerColor = MaterialTheme.colorScheme.secondary,
                            contentColor = MaterialTheme.colorScheme.onSecondary
                        )
                        FloatingActionButton(
                            onClick = { showAddAccountDialog = true },
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "إضافة حساب")
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .testTag("accounts_screen")
        ) {
            // Total liquidity card
            StatCard(
                title = "إجمالي السيولة النقدية المتاحة",
                value = String.format(Locale.US, "%.2f %s", totalBalance ?: 0.0, currency),
                subtitle = "مجموع أرصدة الخزائن والبنوك والمحافظ",
                icon = Icons.Default.AccountBalance,
                color = Color(0xFF2E7D32)
            )

            Spacer(modifier = Modifier.height(16.dp))

            Text("قائمة الحسابات والخزائن:", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))

            Spacer(modifier = Modifier.height(8.dp))

            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = fabSafeBottomPadding(isExtendedFab = true)),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(accounts, key = { it.id }, contentType = { "account" }) { account ->
                    AccountCard(account = account, currency = currency)
                }
            }
        }
    }

    if (showAddAccountDialog) {
        AddAccountDialog(
            currency = currency,
            onDismiss = { showAddAccountDialog = false },
            onConfirm = { name, type, balance ->
                viewModel.addAccount(name, type, balance) { showAddAccountDialog = false }
            }
        )
    }

    if (showTransferDialog && accounts.size >= 2) {
        TransferMoneyDialog(
            accounts = accounts,
            currency = currency,
            onDismiss = { showTransferDialog = false },
            onConfirm = { fromId, toId, amount, notes ->
                viewModel.transferBetweenAccounts(fromId, toId, amount, notes) {
                    showTransferDialog = false
                }
            }
        )
    }
}

@Composable
fun AccountCard(account: AccountEntity, currency: String) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(16.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .background(
                            when (account.type) {
                                AccountType.BANK.name -> Color(0xFF1565C0).copy(alpha = 0.12f)
                                AccountType.WALLET.name -> Color(0xFFE65100).copy(alpha = 0.12f)
                                AccountType.SHIPPING_COMPANY.name -> Color(0xFF6A1B9A).copy(alpha = 0.12f)
                                else -> Color(0xFF2E7D32).copy(alpha = 0.12f)
                            },
                            RoundedCornerShape(12.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = when (account.type) {
                            AccountType.BANK.name -> Icons.Default.AccountBalance
                            AccountType.WALLET.name -> Icons.Default.PhoneAndroid
                            AccountType.SHIPPING_COMPANY.name -> Icons.Default.LocalShipping
                            else -> Icons.Default.Payments
                        },
                        contentDescription = null,
                        tint = when (account.type) {
                            AccountType.BANK.name -> Color(0xFF1565C0)
                            AccountType.WALLET.name -> Color(0xFFE65100)
                            AccountType.SHIPPING_COMPANY.name -> Color(0xFF6A1B9A)
                            else -> Color(0xFF2E7D32)
                        }
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(account.name, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                    Text(
                        text = when (account.type) {
                            AccountType.BANK.name -> "حساب بنكي"
                            AccountType.WALLET.name -> "محفظة إلكترونية"
                            AccountType.SHIPPING_COMPANY.name -> "مع شركة الشحن"
                            else -> "خزينة كاش"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = String.format(Locale.US, "%.2f %s", account.balance, currency),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
                if (account.isDefault) {
                    Text("الحساب الافتراضي", style = MaterialTheme.typography.labelSmall, color = Color(0xFF2E7D32))
                }
            }
        }
    }
}

@Composable
fun AddAccountDialog(
    currency: String,
    onDismiss: () -> Unit,
    onConfirm: (name: String, type: String, initialBalance: Double) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf(AccountType.CASH_DRAWER.name) }
    var balanceInput by remember { mutableStateOf("0") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("إضافة حساب مالي جديد", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("اسم الحساب (مثلاً: بنك مصر، فودافون كاش، شركة شحن)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text("نوع الحساب:", style = MaterialTheme.typography.labelMedium)
                androidx.compose.foundation.lazy.LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item {
                        FilterChip(
                            selected = selectedType == AccountType.CASH_DRAWER.name,
                            onClick = { selectedType = AccountType.CASH_DRAWER.name },
                            label = { Text("خزينة") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = selectedType == AccountType.BANK.name,
                            onClick = { selectedType = AccountType.BANK.name },
                            label = { Text("بنك") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = selectedType == AccountType.WALLET.name,
                            onClick = { selectedType = AccountType.WALLET.name },
                            label = { Text("محفظة") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = selectedType == AccountType.SHIPPING_COMPANY.name,
                            onClick = { selectedType = AccountType.SHIPPING_COMPANY.name },
                            label = { Text("شركة شحن") },
                            modifier = Modifier.testTag("account_type_shipping_company")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                val parsedOpeningBalance = if (balanceInput.isBlank()) 0.0
                    else com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(balanceInput)
                val openingBalanceError = if (balanceInput.isNotBlank() && parsedOpeningBalance == null) {
                    "صيغة الرصيد الافتتاحي غير صالحة"
                } else null

                OutlinedTextField(
                    value = balanceInput,
                    onValueChange = { balanceInput = com.example.util.UnitPolicy.normalizeDecimalInput(it) },
                    label = { Text("الرصيد الافتتاحي ($currency)") },
                    isError = openingBalanceError != null,
                    supportingText = openingBalanceError?.let { err -> { Text(err) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("account_opening_balance_input"),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(16.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = {
                            if (name.isNotBlank() && parsedOpeningBalance != null) {
                                onConfirm(name.trim(), selectedType, parsedOpeningBalance)
                            }
                        },
                        enabled = name.isNotBlank() && parsedOpeningBalance != null,
                        modifier = Modifier.weight(1.5f).testTag("confirm_add_account_button")
                    ) {
                        Text("إضافة الحساب")
                    }
                }
            }
        }
    }
}

@Composable
fun TransferMoneyDialog(
    accounts: List<AccountEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onConfirm: (fromId: String, toId: String, amount: Double, notes: String) -> Unit
) {
    var fromAccountId by remember { mutableStateOf(accounts.firstOrNull()?.id ?: "") }
    var toAccountId by remember { mutableStateOf(accounts.getOrNull(1)?.id ?: "") }
    var amountInput by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("تحويل سيولة داخلية") }
    var showNegativeBalanceConfirm by remember { mutableStateOf(false) }

    val fromAccount = accounts.firstOrNull { it.id == fromAccountId }
    val parsedTransferAmount = com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(amountInput)
    val transferAmountError = when {
        amountInput.isBlank() -> null
        parsedTransferAmount == null -> "صيغة المبلغ غير صالحة"
        parsedTransferAmount <= 0.0 -> "المبلغ المحول يجب أن يكون أكبر من الصفر"
        else -> null
    }
    val projectedFromBalance = if (fromAccount != null && parsedTransferAmount != null) {
        com.example.util.round2(fromAccount.balance - parsedTransferAmount)
    } else {
        null
    }
    val wouldTurnSourceNegative = transferAmountError == null &&
        parsedTransferAmount != null &&
        parsedTransferAmount > 0.0 &&
        fromAccount != null &&
        projectedFromBalance != null &&
        projectedFromBalance < -0.005

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text("تحويل مالي بين الحسابات", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Spacer(modifier = Modifier.height(12.dp))

                Text("من الحساب (المرسل):", style = MaterialTheme.typography.labelSmall)
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(accounts, key = { it.id }, contentType = { "account" }) { acc ->
                        FilterChip(
                            selected = fromAccountId == acc.id,
                            onClick = {
                                fromAccountId = acc.id
                                if (toAccountId == acc.id) {
                                    toAccountId = accounts.firstOrNull { it.id != acc.id }?.id ?: ""
                                }
                            },
                            label = { Text(acc.name) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text("إلى الحساب (المستلم):", style = MaterialTheme.typography.labelSmall)
                val availableTargets = accounts.filter { it.id != fromAccountId }
                if (availableTargets.isEmpty()) {
                    Text(
                        text = "يجب وجود حسابين مختلفين على الأقل لإجراء التحويل",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                } else {
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(availableTargets, key = { it.id }, contentType = { "account" }) { acc ->
                            FilterChip(
                                selected = toAccountId == acc.id,
                                onClick = { toAccountId = acc.id },
                                label = { Text(acc.name) }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = amountInput,
                    onValueChange = { amountInput = com.example.util.UnitPolicy.normalizeDecimalInput(it) },
                    label = { Text("المبلغ المحول ($currency)") },
                    isError = transferAmountError != null,
                    supportingText = transferAmountError?.let { err -> { Text(err) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("transfer_amount_input"),
                    singleLine = true
                )

                if (wouldTurnSourceNegative && fromAccount != null && projectedFromBalance != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().testTag("transfer_negative_balance_warning")
                    ) {
                        Text(
                            text = "تنبيه: رصيد «${fromAccount.name}» الحالي (${String.format(Locale.US, "%.2f", fromAccount.balance)} $currency) أقل من مبلغ التحويل وسيصبح سالباً (${String.format(Locale.US, "%.2f", projectedFromBalance)} $currency).",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("ملاحظات") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(16.dp))

                val isTransferValid = parsedTransferAmount != null &&
                    parsedTransferAmount > 0.0 &&
                    fromAccountId.isNotBlank() &&
                    toAccountId.isNotBlank() &&
                    fromAccountId != toAccountId

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        onClick = {
                            if (isTransferValid && parsedTransferAmount != null) {
                                if (wouldTurnSourceNegative) {
                                    showNegativeBalanceConfirm = true
                                } else {
                                    onConfirm(fromAccountId, toAccountId, parsedTransferAmount, notes)
                                }
                            }
                        },
                        enabled = isTransferValid,
                        modifier = Modifier.weight(1.5f).testTag("confirm_transfer_button")
                    ) {
                        Text("تأكيد التحويل")
                    }
                }
            }
        }
    }

    if (showNegativeBalanceConfirm && fromAccount != null && parsedTransferAmount != null && projectedFromBalance != null) {
        AlertDialog(
            onDismissRequest = { showNegativeBalanceConfirm = false },
            modifier = Modifier.testTag("transfer_negative_balance_dialog"),
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("تحذير: رصيد الحساب سيصبح سالباً", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "رصيد «${fromAccount.name}» الحالي (${String.format(Locale.US, "%.2f", fromAccount.balance)} $currency) أقل من مبلغ التحويل (${String.format(Locale.US, "%.2f", parsedTransferAmount)} $currency)، وسيصبح سالباً (${String.format(Locale.US, "%.2f", projectedFromBalance)} $currency). هل تريد المتابعة؟",
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showNegativeBalanceConfirm = false
                        onConfirm(fromAccountId, toAccountId, parsedTransferAmount, notes)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_transfer_override_button")
                ) {
                    Text("متابعة التحويل")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showNegativeBalanceConfirm = false },
                    modifier = Modifier.testTag("cancel_transfer_override_button")
                ) {
                    Text("تراجع")
                }
            }
        )
    }
}

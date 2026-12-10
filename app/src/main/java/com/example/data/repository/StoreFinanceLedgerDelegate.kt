package com.example.data.repository

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.util.round2
import kotlinx.coroutines.flow.first
import java.util.UUID

/**
 * Internal domain delegate for Treasury Accounts, Customer/Supplier Payments,
 * Personal Withdrawals/Deposits, Transfers, Expenses/Incomes, and Reconciliation.
 */
internal class StoreFinanceLedgerDelegate(
    private val db: AppDatabase,
    private val repo: StoreRepository
) {
    suspend fun payoutCustomerCredit(
        customerId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_COLLECT, "صرف رصيد للعميل")
        require(amount > 0) { "مبلغ الصرف يجب أن يكون أكبر من الصفر" }
        val customer = db.customerDao().getCustomerById(customerId)
            ?: throw IllegalArgumentException("العميل غير موجود")
        val availableCredit = if (customer.balance < 0) -customer.balance else 0.0
        require(amount <= availableCredit + 0.001) { "المبلغ يتجاوز الرصيد الدائن المتاح ($availableCredit ج.م)" }

        repo.postCustomerEntry(
            customerId = customerId,
            type = CustomerLedgerType.CREDIT_PAYOUT.name,
            debit = amount,
            credit = 0.0,
            userId = currentUser?.id ?: "",
            notes = "صرف رصيد دائن نقداً: $notes"
        )

        db.accountDao().adjustAccountBalance(accountId, -amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.CUSTOMER_CREDIT_PAYOUT.name,
                amount = amount,
                referenceId = customerId,
                referenceNumber = "PAYOUT-CREDIT",
                category = "صرف رصيد دائن",
                notes = "صرف رصيد دائن للعميل ${customer.name}: $notes",
                userId = currentUser?.id ?: ""
            )
        )

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "صرف رصيد دائن لعميل",
                details = "صرف $amount ج.م نقداً للعميل ${customer.name}"
            )
        )
    }

    suspend fun adjustCustomerBalance(
        customerId: String,
        newBalance: Double,
        reason: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_ADJUST_BALANCE, "تعديل رصيد العميل")
        require(reason.isNotBlank()) { "سبب التسوية إجباري" }
        val customer = db.customerDao().getCustomerById(customerId)
            ?: throw IllegalArgumentException("العميل غير موجود")
        val oldBalance = customer.balance
        val diff = round2(newBalance - oldBalance)
        if (diff != 0.0) {
            val debit = if (diff > 0) diff else 0.0
            val credit = if (diff < 0) -diff else 0.0
            repo.postCustomerEntry(
                customerId = customerId,
                type = CustomerLedgerType.ADJUSTMENT.name,
                debit = debit,
                credit = credit,
                userId = currentUser?.id ?: "",
                notes = "تسوية رصيد: $reason"
            )
        }
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تسوية رصيد عميل",
                details = "تعديل رصيد العميل ${customer.name} من $oldBalance إلى $newBalance ج.م - السبب: $reason"
            )
        )
    }

    // Customer Debt Payment (FIFO distribution across open invoices)
    suspend fun recordCustomerPayment(
        customerId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_COLLECT, "تحصيل دفعة من العميل")
        require(amount > 0) { "مبلغ التحصيل يجب أن يكون أكبر من الصفر" }
        val customer = db.customerDao().getCustomerById(customerId)
            ?: throw IllegalArgumentException("العميل غير موجود")

        // 1. Distribute payment FIFO across open invoices for this customer
        var remainingToDistribute = amount
        val openInvoices = db.saleDao().getOpenInvoicesForCustomer(customerId)

        for (sale in openInvoices) {
            if (remainingToDistribute <= 0.0001) break
            val unpaidInvoiceRemaining = round2(maxOf(0.0, sale.remainingAmount - sale.debtOffsetAmount))
            if (unpaidInvoiceRemaining > 0) {
                val payForThis = minOf(unpaidInvoiceRemaining, remainingToDistribute)
                val newPaid = round2(sale.paidAmount + payForThis)
                val newRemaining = round2(maxOf(0.0, sale.remainingAmount - payForThis))
                db.saleDao().updateSale(sale.copy(paidAmount = newPaid, remainingAmount = newRemaining))
                remainingToDistribute = round2(remainingToDistribute - payForThis)
            }
        }

        // 2. Post payment entry to ledger (excess over debt naturally creates store credit)
        repo.postCustomerEntry(
            customerId = customerId,
            type = CustomerLedgerType.PAYMENT.name,
            debit = 0.0,
            credit = amount,
            userId = currentUser?.id ?: "",
            notes = "سداد دفعة من العميل: $notes"
        )

        // 3. Receive cash into treasury account
        db.accountDao().adjustAccountBalance(accountId, amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.CUSTOMER_PAYMENT.name,
                amount = amount,
                referenceId = customerId,
                referenceNumber = "PAY-CUST",
                category = "تحصيل مديونية",
                notes = "تحصيل دفعة من العميل ${customer.name}: $notes",
                userId = currentUser?.id ?: ""
            )
        )

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تحصيل من عميل",
                details = "تحصيل $amount ج.م من ${customer.name}"
            )
        )
    }

    // Supplier Debt Payment
    suspend fun recordSupplierPayment(
        supplierId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.SUPPLIERS_MANAGE, "سداد دفعة لمورد")
        require(amount > 0) { "مبلغ السداد يجب أن يكون أكبر من الصفر" }
        val supplier = db.supplierDao().getSupplierById(supplierId) ?: return@withTransaction
        repo.postSupplierEntry(
            supplierId = supplierId,
            type = SupplierLedgerType.PAYMENT.name,
            debit = 0.0,
            credit = amount,
            userId = currentUser?.id ?: "",
            notes = "سداد دفعة للمورد: $notes"
        )
        db.accountDao().adjustAccountBalance(accountId, -amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.SUPPLIER_PAYMENT.name,
                amount = amount,
                referenceId = supplierId,
                referenceNumber = "PAY-SUPP",
                category = "سداد مورد",
                notes = "سداد دفعة للمورد ${supplier.name}: $notes",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "سداد دفعة لمورد",
                details = "سداد $amount ج.م للمورد ${supplier.name}"
            )
        )
    }

    // Personal Transactions (السحب والإيداع الشخصي لصاحب المشروع)
    suspend fun recordPersonalWithdrawal(
        amount: Double,
        accountId: String,
        notes: String,
        date: Long = System.currentTimeMillis(),
        currentUser: UserEntity?
    ) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "تسجيل سحب شخصي")
        if (amount <= 0.0) {
            throw IllegalArgumentException("مبلغ السحب الشخصي يجب أن يكون أكبر من الصفر")
        }
        if (accountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب")
        }
        db.accountDao().getAccountById(accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد غير موجود")
        db.accountDao().adjustAccountBalance(accountId, -amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.PERSONAL_WITHDRAWAL.name,
                amount = amount,
                category = "سحب شخصي",
                notes = notes.ifBlank { "سحب شخصي لصاحب المشروع" },
                date = date,
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "سحب شخصي",
                details = "سحب شخصي بمبلغ $amount ج.م"
            )
        )
    }

    suspend fun recordPersonalDeposit(
        amount: Double,
        accountId: String,
        notes: String,
        date: Long = System.currentTimeMillis(),
        currentUser: UserEntity?
    ) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "تسجيل إيداع شخصي")
        if (amount <= 0.0) {
            throw IllegalArgumentException("مبلغ الإيداع الشخصي يجب أن يكون أكبر من الصفر")
        }
        if (accountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب")
        }
        db.accountDao().getAccountById(accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد غير موجود")
        db.accountDao().adjustAccountBalance(accountId, amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.PERSONAL_DEPOSIT.name,
                amount = amount,
                category = "إيداع شخصي",
                notes = notes.ifBlank { "إيداع شخصي من صاحب المشروع" },
                date = date,
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "إيداع شخصي",
                details = "إيداع شخصي بمبلغ $amount ج.م"
            )
        )
    }

    // Transfer between accounts
    suspend fun transferBetweenAccounts(
        fromAccountId: String,
        toAccountId: String,
        amount: Double,
        notes: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.ACCOUNTS_TRANSFER, "التحويل بين الحسابات والخزائن")
        if (amount <= 0.0) {
            throw IllegalArgumentException("مبلغ التحويل يجب أن يكون أكبر من الصفر")
        }
        if (fromAccountId.isBlank() || toAccountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد حساب المصدر وحساب الوجهة")
        }
        if (fromAccountId == toAccountId) {
            throw IllegalArgumentException("لا يمكن التحويل من الحساب إلى نفس الحساب")
        }
        val fromAccount = db.accountDao().getAccountById(fromAccountId)
            ?: throw IllegalArgumentException("حساب المصدر غير موجود")
        val toAccount = db.accountDao().getAccountById(toAccountId)
            ?: throw IllegalArgumentException("حساب الوجهة غير موجود")

        db.accountDao().adjustAccountBalance(fromAccountId, -amount)
        db.accountDao().adjustAccountBalance(toAccountId, amount)

        val txId = UUID.randomUUID().toString()
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = txId,
                accountId = fromAccountId,
                targetAccountId = toAccountId,
                type = TransactionType.TRANSFER_OUT.name,
                amount = amount,
                category = "تحويل داخلي",
                notes = "تحويل إلى ${toAccount.name}: $notes",
                userId = currentUser?.id ?: ""
            )
        )
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = toAccountId,
                targetAccountId = fromAccountId,
                type = TransactionType.TRANSFER_IN.name,
                amount = amount,
                category = "تحويل داخلي",
                notes = "تحويل وارد من ${fromAccount.name}: $notes",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تحويل بين الحسابات",
                details = "تحويل $amount ج.م من ${fromAccount.name} إلى ${toAccount.name}"
            )
        )
    }

    // Expenses & Incomes
    suspend fun addExpense(expense: ExpenseEntity, currentUser: UserEntity?) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "تسجيل مصروف")
        if (expense.amount <= 0.0) {
            throw IllegalArgumentException("مبلغ المصروف يجب أن يكون أكبر من الصفر")
        }
        if (expense.accountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب للمصروف")
        }
        db.accountDao().getAccountById(expense.accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد للمصروف غير موجود")
        db.expenseDao().insertExpense(expense)
        db.accountDao().adjustAccountBalance(expense.accountId, -expense.amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = expense.accountId,
                type = TransactionType.EXPENSE.name,
                amount = expense.amount,
                category = expense.category,
                notes = "مصروف: ${expense.category} - ${expense.notes}",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تسجيل مصروف",
                details = "${expense.category}: ${expense.amount} ج.م"
            )
        )
    }

    suspend fun addIncome(income: IncomeEntity, currentUser: UserEntity?) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "تسجيل إيراد إضافي")
        if (income.amount <= 0.0) {
            throw IllegalArgumentException("مبلغ الإيراد يجب أن يكون أكبر من الصفر")
        }
        if (income.accountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب للإيراد")
        }
        db.accountDao().getAccountById(income.accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد للإيراد غير موجود")
        db.incomeDao().insertIncome(income)
        db.accountDao().adjustAccountBalance(income.accountId, income.amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = income.accountId,
                type = TransactionType.INCOME.name,
                amount = income.amount,
                category = income.source,
                notes = "إيراد: ${income.source} - ${income.notes}",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تسجيل إيراد إضافي",
                details = "${income.source}: ${income.amount} ج.م"
            )
        )
    }

    // Reconciliation Checks (فحص التطابق)
    suspend fun getCustomerReconciliationDiscrepancies(): List<CustomerDiscrepancy> {
        val customers = db.customerDao().getAllCustomersList()
        val discrepancies = mutableListOf<CustomerDiscrepancy>()
        for (c in customers) {
            val openSales = db.saleDao().getOpenInvoicesForCustomer(c.id)
            val openInvoicesSum = round2(openSales.sumOf { maxOf(0.0, it.remainingAmount - it.debtOffsetAmount) })
            val ledgerEntries = db.customerLedgerDao().getLedgerForCustomerSync(c.id)
            val ledgerBal = ledgerEntries.lastOrNull()?.runningBalance ?: 0.0
            val diff = round2(c.balance - openInvoicesSum)
            if (Math.abs(c.balance - ledgerBal) > 0.01 || (c.balance > 0 && Math.abs(diff) > 0.01)) {
                discrepancies.add(
                    CustomerDiscrepancy(
                        customer = c,
                        cachedBalance = c.balance,
                        ledgerBalance = ledgerBal,
                        openInvoicesSum = openInvoicesSum,
                        difference = diff
                    )
                )
            }
        }
        return discrepancies
    }

    suspend fun reconcileCustomer(customerId: String, reason: String, currentUser: UserEntity?) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_ADJUST_BALANCE, "تسوية رصيد العميل")
        val customer = db.customerDao().getCustomerById(customerId) ?: return@withTransaction
        val openSales = db.saleDao().getOpenInvoicesForCustomer(customerId)
        val openInvoicesSum = round2(openSales.sumOf { maxOf(0.0, it.remainingAmount - it.debtOffsetAmount) })
        adjustCustomerBalance(
            customerId = customerId,
            newBalance = openInvoicesSum,
            reason = "تسوية فحص التطابق مع الفواتير النشطة: $reason",
            currentUser = currentUser
        )
    }

    suspend fun getSupplierReconciliationDiscrepancies(): List<SupplierDiscrepancy> {
        val suppliers = db.supplierDao().getAllSuppliers().first()
        val discrepancies = mutableListOf<SupplierDiscrepancy>()
        for (s in suppliers) {
            val ledgerEntries = db.supplierLedgerDao().getLedgerForSupplierSync(s.id)
            val ledgerBal = ledgerEntries.lastOrNull()?.runningBalance ?: 0.0
            val diff = round2(s.balance - ledgerBal)
            if (Math.abs(diff) > 0.01) {
                discrepancies.add(
                    SupplierDiscrepancy(
                        supplier = s,
                        cachedBalance = s.balance,
                        ledgerBalance = ledgerBal,
                        difference = diff
                    )
                )
            }
        }
        return discrepancies
    }
}

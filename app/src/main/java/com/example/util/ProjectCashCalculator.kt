package com.example.util

import com.example.data.model.TransactionType
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

data class ProjectCashSummary(
    val initialBalance: Double = 0.0,
    val salesCash: Double = 0.0,
    val customerCollections: Double = 0.0,
    val otherIncomes: Double = 0.0,
    val personalDeposits: Double = 0.0,
    val purchaseReturnCollects: Double = 0.0,
    val purchasesCash: Double = 0.0,
    val expensesCash: Double = 0.0,
    val supplierPayments: Double = 0.0,
    val saleRefunds: Double = 0.0,
    val personalWithdrawals: Double = 0.0,
    val customerCreditPayouts: Double = 0.0,
    val adjustments: Double = 0.0,
    val transferIn: Double = 0.0,
    val transferOut: Double = 0.0,
    val totalMoneyIn: Double = 0.0,
    val totalMoneyOut: Double = 0.0,
    val expectedProjectCash: Double = 0.0,
    val transferImbalance: Double = 0.0
)

data class PeriodCashSummary(
    val moneyIn: Double = 0.0,
    val moneyOut: Double = 0.0,
    val personalWithdrawals: Double = 0.0,
    val personalDeposits: Double = 0.0,
    val adjustments: Double = 0.0,
    val netCashFlow: Double = 0.0,
    val transferImbalance: Double = 0.0
)

data class CashReconciliationReport(
    val actualAccountsBalance: Double,
    val periodExpectedCash: Double,
    val allTimeExpectedCash: Double,
    val difference: Double,
    val allTimeDifference: Double,
    val transferIn: Double,
    val transferOut: Double,
    val transferImbalance: Double,
    val isMatched: Boolean,
    val reasons: List<String>
)

/**
 * Single source of truth for calculating cumulative expected project cash ("المفروض يكون معايا"),
 * period cash inflows/outflows, and reconciliation against actual account balances.
 *
 * Sign conventions match IntegrityChecker and LedgerRecomputer across all 15 TransactionTypes:
 * - Inflows (+): INITIAL_BALANCE, SALE_PAYMENT, CUSTOMER_PAYMENT, INCOME, PERSONAL_DEPOSIT, PURCHASE_RETURN_COLLECT
 * - Outflows (-): PURCHASE_PAYMENT, EXPENSE, SUPPLIER_PAYMENT, SALE_RETURN_REFUND, PERSONAL_WITHDRAWAL, CUSTOMER_CREDIT_PAYOUT
 * - Signed (add as-is): ADJUSTMENT (used for voids/deletes/manual balance adjustments)
 * - Excluded (zero-sum across all accounts): TRANSFER_IN, TRANSFER_OUT
 */
object ProjectCashCalculator {

    private fun amountOf(totalsByType: Map<String, Double>, type: TransactionType): Double {
        return round2(totalsByType[type.name] ?: 0.0)
    }

    private fun normalizeZero(value: Double): Double = if (value == 0.0) 0.0 else value

    fun calculateCumulative(totalsByType: Map<String, Double>): ProjectCashSummary {
        val initialBalance = amountOf(totalsByType, TransactionType.INITIAL_BALANCE)
        val salesCash = amountOf(totalsByType, TransactionType.SALE_PAYMENT)
        val customerCollections = amountOf(totalsByType, TransactionType.CUSTOMER_PAYMENT)
        val otherIncomes = amountOf(totalsByType, TransactionType.INCOME)
        val personalDeposits = amountOf(totalsByType, TransactionType.PERSONAL_DEPOSIT)
        val purchaseReturnCollects = amountOf(totalsByType, TransactionType.PURCHASE_RETURN_COLLECT)

        val purchasesCash = amountOf(totalsByType, TransactionType.PURCHASE_PAYMENT)
        val expensesCash = amountOf(totalsByType, TransactionType.EXPENSE)
        val supplierPayments = amountOf(totalsByType, TransactionType.SUPPLIER_PAYMENT)
        val saleRefunds = amountOf(totalsByType, TransactionType.SALE_RETURN_REFUND)
        val personalWithdrawals = amountOf(totalsByType, TransactionType.PERSONAL_WITHDRAWAL)
        val customerCreditPayouts = amountOf(totalsByType, TransactionType.CUSTOMER_CREDIT_PAYOUT)

        val adjustments = amountOf(totalsByType, TransactionType.ADJUSTMENT)
        val transferIn = amountOf(totalsByType, TransactionType.TRANSFER_IN)
        val transferOut = amountOf(totalsByType, TransactionType.TRANSFER_OUT)

        val totalMoneyIn = sumMoney(
            listOf(
                initialBalance,
                salesCash,
                customerCollections,
                otherIncomes,
                personalDeposits,
                purchaseReturnCollects
            )
        )
        val totalMoneyOut = sumMoney(
            listOf(
                purchasesCash,
                expensesCash,
                supplierPayments,
                saleRefunds,
                personalWithdrawals,
                customerCreditPayouts
            )
        )

        val expectedCash = normalizeZero(
            BigDecimal(totalMoneyIn.toString())
                .subtract(BigDecimal(totalMoneyOut.toString()))
                .add(BigDecimal(adjustments.toString()))
                .setScale(2, RoundingMode.HALF_UP)
                .toDouble()
        )
        val transferImbalance = normalizeZero(
            BigDecimal(transferIn.toString())
                .subtract(BigDecimal(transferOut.toString()))
                .setScale(2, RoundingMode.HALF_UP)
                .toDouble()
        )

        return ProjectCashSummary(
            initialBalance = initialBalance,
            salesCash = salesCash,
            customerCollections = customerCollections,
            otherIncomes = otherIncomes,
            personalDeposits = personalDeposits,
            purchaseReturnCollects = purchaseReturnCollects,
            purchasesCash = purchasesCash,
            expensesCash = expensesCash,
            supplierPayments = supplierPayments,
            saleRefunds = saleRefunds,
            personalWithdrawals = personalWithdrawals,
            customerCreditPayouts = customerCreditPayouts,
            adjustments = adjustments,
            transferIn = transferIn,
            transferOut = transferOut,
            totalMoneyIn = totalMoneyIn,
            totalMoneyOut = totalMoneyOut,
            expectedProjectCash = expectedCash,
            transferImbalance = transferImbalance
        )
    }

    fun calculatePeriod(totalsByType: Map<String, Double>): PeriodCashSummary {
        val summary = calculateCumulative(totalsByType)
        val positiveAdjustment = if (summary.adjustments > 0.0) summary.adjustments else 0.0
        val negativeAdjustmentMagnitude = if (summary.adjustments < 0.0) round2(-summary.adjustments) else 0.0

        val periodIn = sumMoney(listOf(summary.totalMoneyIn, positiveAdjustment))
        val periodOut = sumMoney(listOf(summary.totalMoneyOut, negativeAdjustmentMagnitude))

        return PeriodCashSummary(
            moneyIn = periodIn,
            moneyOut = periodOut,
            personalWithdrawals = summary.personalWithdrawals,
            personalDeposits = summary.personalDeposits,
            adjustments = summary.adjustments,
            netCashFlow = summary.expectedProjectCash,
            transferImbalance = summary.transferImbalance
        )
    }

    fun reconcile(
        actualAccountsBalance: Double,
        periodExpectedCash: Double,
        allTimeExpectedCash: Double,
        transferIn: Double = 0.0,
        transferOut: Double = 0.0
    ): CashReconciliationReport {
        val actual = round2(actualAccountsBalance)
        val periodExp = round2(periodExpectedCash)
        val allTimeExp = round2(allTimeExpectedCash)
        val tIn = round2(transferIn)
        val tOut = round2(transferOut)

        val diff = normalizeZero(
            BigDecimal(actual.toString())
                .subtract(BigDecimal(periodExp.toString()))
                .setScale(2, RoundingMode.HALF_UP)
                .toDouble()
        )
        val allTimeDiff = normalizeZero(
            BigDecimal(actual.toString())
                .subtract(BigDecimal(allTimeExp.toString()))
                .setScale(2, RoundingMode.HALF_UP)
                .toDouble()
        )
        val transferImbalance = normalizeZero(
            BigDecimal(tIn.toString())
                .subtract(BigDecimal(tOut.toString()))
                .setScale(2, RoundingMode.HALF_UP)
                .toDouble()
        )
        val isMatched = abs(diff) < 0.005

        val reasons = mutableListOf<String>()
        if (!isMatched) {
            if (abs(allTimeDiff) < 0.005) {
                reasons.add(
                    "تاريخ نهاية الفترة المختارة أقدم من حركات مالية أحدث؛ عند احتساب كل الحركات حتى الآن يتطابق الرصيد الفعلي (${formatCurrencyAmount(actual)}) مع المفروض (${formatCurrencyAmount(allTimeExp)}) بدون فرق."
                )
            }
            if (abs(transferImbalance) >= 0.005) {
                reasons.add(
                    "عدم توازن في التحويلات الداخلية بين الحسابات: إجمالي الوارد (${formatCurrencyAmount(tIn)}) لا يساوي الصادر (${formatCurrencyAmount(tOut)}) بفارق ${formatCurrencyAmount(transferImbalance)}."
                )
            }
            if (abs(allTimeDiff) >= 0.005) {
                reasons.add(
                    "يوجد فرق فعلي قدره ${formatCurrencyAmount(allTimeDiff)} بين مجموع أرصدة الحسابات (${formatCurrencyAmount(actual)}) وصافي الحركات المسجلة بالكامل (${formatCurrencyAmount(allTimeExp)}). يُنصح بتشغيل فحص سلامة البيانات من الإعدادات لمعرفة الحساب المتأثر."
                )
            }
        }

        return CashReconciliationReport(
            actualAccountsBalance = actual,
            periodExpectedCash = periodExp,
            allTimeExpectedCash = allTimeExp,
            difference = diff,
            allTimeDifference = allTimeDiff,
            transferIn = tIn,
            transferOut = tOut,
            transferImbalance = transferImbalance,
            isMatched = isMatched,
            reasons = reasons
        )
    }
}

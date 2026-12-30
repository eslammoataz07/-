package com.example.cloud

import com.example.util.UnitPolicy
import com.example.util.round2
import kotlin.math.abs

enum class ParityStatus {
    SYNCING,
    MATCHED,
    MISMATCH,
    UNAVAILABLE
}

data class SummaryMetricDiff(
    val key: String,
    val labelAr: String,
    val localCount: Int,
    val remoteCount: Int,
    val localTotal: Double,
    val remoteTotal: Double
) {
    val hasDiff: Boolean
        get() = localCount != remoteCount || abs(localTotal - remoteTotal) > 0.005
}

data class EntityBalanceDiff(
    val categoryAr: String,
    val id: String,
    val name: String,
    val localValue: Double,
    val remoteValue: Double,
    val missingOnLocal: Boolean = false,
    val missingOnRemote: Boolean = false
)

data class OrderParityDiff(
    val id: String,
    val orderNumber: Long,
    val customerName: String,
    val missingOnLocal: Boolean = false,
    val missingOnRemote: Boolean = false,
    val changedFieldsAr: List<String> = emptyList(),
    val localSummaryAr: String = "",
    val remoteSummaryAr: String = ""
)

data class CustomerLedgerParityDiff(
    val id: String,
    val customerId: String,
    val missingOnLocal: Boolean = false,
    val missingOnRemote: Boolean = false,
    val changedFieldsAr: List<String> = emptyList(),
    val localSummaryAr: String = "",
    val remoteSummaryAr: String = ""
)

data class DeviceParityComparison(
    val localState: RemoteDeviceState,
    val remoteState: RemoteDeviceState,
    val status: ParityStatus,
    val statusLabelAr: String,
    val reasonAr: String,
    val summaryDiffs: List<SummaryMetricDiff> = emptyList(),
    val productDiffs: List<EntityBalanceDiff> = emptyList(),
    val customerDiffs: List<EntityBalanceDiff> = emptyList(),
    val accountDiffs: List<EntityBalanceDiff> = emptyList(),
    val orderDiffs: List<OrderParityDiff> = emptyList(),
    val ledgerDiffs: List<CustomerLedgerParityDiff> = emptyList()
) {
    val totalEntityDiffCount: Int
        get() = productDiffs.size + customerDiffs.size + accountDiffs.size + orderDiffs.size + ledgerDiffs.size
}

/**
 * مقارنة قراءة فقط (بلا أي تصحيح تلقائي) بين ملخص الجهاز المحلي وملخص جهاز آخر.
 * لا يُجرى الحكم بالمطابقة أو الاختلاف إلا بعد استلام كل جهاز لجميع ملفات الآخر
 * وخلو كلا الجهازين من عمليات محلية معلّقة.
 */
fun compareDeviceParity(
    localState: RemoteDeviceState,
    remoteState: RemoteDeviceState
): DeviceParityComparison {
    val localPending = localState.pendingOutboxCount > 0
    val remotePending = remoteState.pendingOutboxCount > 0
    val localAppliedRemote = localState.lastAppliedSeqByDevice[remoteState.deviceId] ?: 0L
    val remoteAppliedLocal = remoteState.lastAppliedSeqByDevice[localState.deviceId] ?: 0L
    val localMissingRemote = localAppliedRemote < remoteState.lastUploadedSeq
    val remoteMissingLocal = remoteAppliedLocal < localState.lastUploadedSeq

    if (localPending || remotePending || localMissingRemote || remoteMissingLocal) {
        val reasons = ArrayList<String>(4)
        if (localPending) reasons.add("هذا الجهاز لديه ${localState.pendingOutboxCount} عملية محلية لم تُرفع بعد")
        if (remotePending) reasons.add("${remoteState.deviceName.ifBlank { remoteState.deviceId }} لديه ${remoteState.pendingOutboxCount} عملية لم تُرفع بعد")
        if (localMissingRemote) reasons.add("هذا الجهاز لم يستلم ملفات ${remoteState.deviceName.ifBlank { remoteState.deviceId }} ($localAppliedRemote/${remoteState.lastUploadedSeq})")
        if (remoteMissingLocal) reasons.add("${remoteState.deviceName.ifBlank { remoteState.deviceId }} لم يستلم ملفات هذا الجهاز ($remoteAppliedLocal/${localState.lastUploadedSeq})")
        return DeviceParityComparison(
            localState = localState,
            remoteState = remoteState,
            status = ParityStatus.SYNCING,
            statusLabelAr = "لسه بيتزامن",
            reasonAr = reasons.joinToString(" • ")
        )
    }

    val localSum = localState.paritySummary
    val remoteSum = remoteState.paritySummary
    if (localSum == null || remoteSum == null) {
        val reason = if (remoteSum == null) {
            "الجهاز الآخر يستخدم إصداراً قديماً ولم ينشر ملخص التطابق بعد."
        } else {
            "الملخص المحلي غير متوفر بعد."
        }
        return DeviceParityComparison(
            localState = localState,
            remoteState = remoteState,
            status = ParityStatus.UNAVAILABLE,
            statusLabelAr = "ملخص غير متوفر",
            reasonAr = reason
        )
    }

    val summaryMetrics = listOf(
        SummaryMetricDiff(
            key = "sales",
            labelAr = "المبيعات",
            localCount = localSum.salesCount,
            remoteCount = remoteSum.salesCount,
            localTotal = round2(localSum.salesTotal),
            remoteTotal = round2(remoteSum.salesTotal)
        ),
        SummaryMetricDiff(
            key = "returns",
            labelAr = "المرتجعات",
            localCount = localSum.returnsCount,
            remoteCount = remoteSum.returnsCount,
            localTotal = round2(localSum.returnsTotal),
            remoteTotal = round2(remoteSum.returnsTotal)
        ),
        SummaryMetricDiff(
            key = "collections",
            labelAr = "التحصيلات",
            localCount = localSum.collectionsCount,
            remoteCount = remoteSum.collectionsCount,
            localTotal = round2(localSum.collectionsTotal),
            remoteTotal = round2(remoteSum.collectionsTotal)
        )
    )

    val productDiffs = diffQtyEntries(
        categoryAr = "الأصناف",
        localList = localSum.productStocks,
        remoteList = remoteSum.productStocks
    )
    val customerDiffs = diffAmountEntries(
        categoryAr = "العملاء",
        localList = localSum.customerBalances,
        remoteList = remoteSum.customerBalances
    )
    val accountDiffs = diffAmountEntries(
        categoryAr = "الحسابات والخزينة",
        localList = localSum.accountBalances,
        remoteList = remoteSum.accountBalances
    )

    val orderDiffs = diffOrders(
        localList = localSum.orders,
        remoteList = remoteSum.orders
    )
    val ledgerDiffs = diffCustomerLedgerEntries(
        localList = localSum.customerLedgerEntries,
        remoteList = remoteSum.customerLedgerEntries
    )

    val hasAnyDiff = summaryMetrics.any { it.hasDiff } ||
        productDiffs.isNotEmpty() ||
        customerDiffs.isNotEmpty() ||
        accountDiffs.isNotEmpty() ||
        orderDiffs.isNotEmpty() ||
        ledgerDiffs.isNotEmpty()

    return if (!hasAnyDiff) {
        DeviceParityComparison(
            localState = localState,
            remoteState = remoteState,
            status = ParityStatus.MATCHED,
            statusLabelAr = "متطابق",
            reasonAr = "كل الأرقام والطلبات وقيود العملاء والمخزون متطابقة تماماً بين الجهازين.",
            summaryDiffs = summaryMetrics
        )
    } else {
        val parts = ArrayList<String>()
        val sumDiffCount = summaryMetrics.count { it.hasDiff }
        if (sumDiffCount > 0) parts.add("$sumDiffCount فرق في الملخص")
        if (orderDiffs.isNotEmpty()) parts.add("${orderDiffs.size} طلب")
        if (ledgerDiffs.isNotEmpty()) parts.add("${ledgerDiffs.size} قيد عميل")
        if (productDiffs.isNotEmpty()) parts.add("${productDiffs.size} صنف")
        if (customerDiffs.isNotEmpty()) parts.add("${customerDiffs.size} عميل")
        if (accountDiffs.isNotEmpty()) parts.add("${accountDiffs.size} حساب")
        DeviceParityComparison(
            localState = localState,
            remoteState = remoteState,
            status = ParityStatus.MISMATCH,
            statusLabelAr = "يوجد فرق",
            reasonAr = "تم رصد فروقات في: ${parts.joinToString(" • ")}. (مراجعة فقط — بلا تصحيح تلقائي)",
            summaryDiffs = summaryMetrics,
            productDiffs = productDiffs,
            customerDiffs = customerDiffs,
            accountDiffs = accountDiffs,
            orderDiffs = orderDiffs,
            ledgerDiffs = ledgerDiffs
        )
    }
}

internal fun diffQtyEntries(
    categoryAr: String,
    localList: List<NamedQtyEntry>,
    remoteList: List<NamedQtyEntry>
): List<EntityBalanceDiff> {
    val localMap = localList.associateBy { it.id }
    val remoteMap = remoteList.associateBy { it.id }
    val allIds = (localMap.keys + remoteMap.keys).sorted()
    val diffs = ArrayList<EntityBalanceDiff>()
    for (id in allIds) {
        val l = localMap[id]
        val r = remoteMap[id]
        val lv = UnitPolicy.roundQty(l?.qty ?: 0.0)
        val rv = UnitPolicy.roundQty(r?.qty ?: 0.0)
        val missingL = l == null
        val missingR = r == null
        if (missingL || missingR || abs(lv - rv) > 0.0005) {
            diffs.add(
                EntityBalanceDiff(
                    categoryAr = categoryAr,
                    id = id,
                    name = l?.name?.ifBlank { r?.name.orEmpty() } ?: r?.name.orEmpty().ifBlank { id },
                    localValue = lv,
                    remoteValue = rv,
                    missingOnLocal = missingL,
                    missingOnRemote = missingR
                )
            )
        }
    }
    return diffs
}

internal fun diffAmountEntries(
    categoryAr: String,
    localList: List<NamedAmountEntry>,
    remoteList: List<NamedAmountEntry>
): List<EntityBalanceDiff> {
    val localMap = localList.associateBy { it.id }
    val remoteMap = remoteList.associateBy { it.id }
    val allIds = (localMap.keys + remoteMap.keys).sorted()
    val diffs = ArrayList<EntityBalanceDiff>()
    for (id in allIds) {
        val l = localMap[id]
        val r = remoteMap[id]
        val lv = round2(l?.amount ?: 0.0)
        val rv = round2(r?.amount ?: 0.0)
        val missingL = l == null
        val missingR = r == null
        if (missingL || missingR || abs(lv - rv) > 0.005) {
            diffs.add(
                EntityBalanceDiff(
                    categoryAr = categoryAr,
                    id = id,
                    name = l?.name?.ifBlank { r?.name.orEmpty() } ?: r?.name.orEmpty().ifBlank { id },
                    localValue = lv,
                    remoteValue = rv,
                    missingOnLocal = missingL,
                    missingOnRemote = missingR
                )
            )
        }
    }
    return diffs
}

internal fun canonicalOrderItems(items: List<OrderItemParityEntry>): List<String> =
    items.map {
        "${it.productId}|${UnitPolicy.roundQty(it.quantity)}|${round2(it.unitPrice)}|${round2(it.discount)}|${round2(it.subtotal)}"
    }.sorted()

private fun orderSummaryLine(o: OrderParityEntry): String =
    "حالة=${o.status} | دفع=${o.paymentStatus}/${o.paymentMethod} | إجمالي=${round2(o.finalAmount)} | عربون=${round2(o.depositAmount)} | عميل=${o.customerId ?: "-"} | أصناف=${o.items.size}"

private fun ledgerSummaryLine(l: CustomerLedgerParityEntry): String =
    "عميل=${l.customerId} | نوع=${l.type} | مرجع=${l.refNumber.ifBlank { l.refId ?: "-" }} | مدين=${round2(l.debit)} | دائن=${round2(l.credit)}"

fun diffOrders(
    localList: List<OrderParityEntry>,
    remoteList: List<OrderParityEntry>
): List<OrderParityDiff> {
    val localMap = localList.associateBy { it.id }
    val remoteMap = remoteList.associateBy { it.id }
    val allIds = (localMap.keys + remoteMap.keys).sorted()
    val diffs = ArrayList<OrderParityDiff>()
    for (id in allIds) {
        val l = localMap[id]
        val r = remoteMap[id]
        if (l == null && r != null) {
            diffs.add(
                OrderParityDiff(
                    id = id,
                    orderNumber = r.orderNumber,
                    customerName = r.customerName,
                    missingOnLocal = true,
                    changedFieldsAr = listOf("غير موجود على هذا الجهاز"),
                    localSummaryAr = "غير موجود",
                    remoteSummaryAr = orderSummaryLine(r)
                )
            )
            continue
        }
        if (r == null && l != null) {
            diffs.add(
                OrderParityDiff(
                    id = id,
                    orderNumber = l.orderNumber,
                    customerName = l.customerName,
                    missingOnRemote = true,
                    changedFieldsAr = listOf("غير موجود على الجهاز الآخر"),
                    localSummaryAr = orderSummaryLine(l),
                    remoteSummaryAr = "غير موجود"
                )
            )
            continue
        }
        if (l == null || r == null) continue
        val changed = ArrayList<String>()
        if (l.status != r.status) changed.add("الحالة")
        if (l.paymentStatus != r.paymentStatus || l.paymentMethod != r.paymentMethod) changed.add("الدفع")
        if (abs(round2(l.finalAmount) - round2(r.finalAmount)) > 0.005) changed.add("الإجمالي")
        if (abs(round2(l.depositAmount) - round2(r.depositAmount)) > 0.005) changed.add("العربون")
        if (l.customerId != r.customerId) changed.add("العميل")
        if (canonicalOrderItems(l.items) != canonicalOrderItems(r.items)) changed.add("الأصناف")
        if (changed.isNotEmpty()) {
            diffs.add(
                OrderParityDiff(
                    id = id,
                    orderNumber = if (l.orderNumber > 0L) l.orderNumber else r.orderNumber,
                    customerName = l.customerName.ifBlank { r.customerName },
                    changedFieldsAr = changed,
                    localSummaryAr = orderSummaryLine(l),
                    remoteSummaryAr = orderSummaryLine(r)
                )
            )
        }
    }
    return diffs
}

fun diffCustomerLedgerEntries(
    localList: List<CustomerLedgerParityEntry>,
    remoteList: List<CustomerLedgerParityEntry>
): List<CustomerLedgerParityDiff> {
    val localMap = localList.associateBy { it.id }
    val remoteMap = remoteList.associateBy { it.id }
    val allIds = (localMap.keys + remoteMap.keys).sorted()
    val diffs = ArrayList<CustomerLedgerParityDiff>()
    for (id in allIds) {
        val l = localMap[id]
        val r = remoteMap[id]
        if (l == null && r != null) {
            diffs.add(
                CustomerLedgerParityDiff(
                    id = id,
                    customerId = r.customerId,
                    missingOnLocal = true,
                    changedFieldsAr = listOf("غير موجود على هذا الجهاز"),
                    localSummaryAr = "غير موجود",
                    remoteSummaryAr = ledgerSummaryLine(r)
                )
            )
            continue
        }
        if (r == null && l != null) {
            diffs.add(
                CustomerLedgerParityDiff(
                    id = id,
                    customerId = l.customerId,
                    missingOnRemote = true,
                    changedFieldsAr = listOf("غير موجود على الجهاز الآخر"),
                    localSummaryAr = ledgerSummaryLine(l),
                    remoteSummaryAr = "غير موجود"
                )
            )
            continue
        }
        if (l == null || r == null) continue
        val changed = ArrayList<String>()
        if (l.customerId != r.customerId) changed.add("العميل")
        if (l.type != r.type) changed.add("النوع")
        if (l.refId != r.refId || l.refNumber != r.refNumber) changed.add("المرجع")
        if (abs(round2(l.debit) - round2(r.debit)) > 0.005) changed.add("المدين")
        if (abs(round2(l.credit) - round2(r.credit)) > 0.005) changed.add("الدائن")
        if (changed.isNotEmpty()) {
            diffs.add(
                CustomerLedgerParityDiff(
                    id = id,
                    customerId = l.customerId.ifBlank { r.customerId },
                    changedFieldsAr = changed,
                    localSummaryAr = ledgerSummaryLine(l),
                    remoteSummaryAr = ledgerSummaryLine(r)
                )
            )
        }
    }
    return diffs
}

/**
 * توليد تقرير نصي واضح (UTF-8) بكل الطلبات وقيود `customer_ledger` والأرصدة المختلفة أو المفقودة بين الأجهزة.
 */
fun formatParityReportText(
    comparisons: List<DeviceParityComparison>,
    generatedAt: Long = System.currentTimeMillis()
): String {
    val sb = StringBuilder()
    sb.appendLine("تقرير تطابق الأجهزة — متجري")
    sb.appendLine("وقت التقرير (ms): $generatedAt")
    sb.appendLine("=".repeat(56))
    if (comparisons.isEmpty()) {
        sb.appendLine("لا توجد مقارنات متاحة.")
        return sb.toString()
    }
    for (c in comparisons) {
        val localName = c.localState.deviceName.ifBlank { c.localState.deviceId }
        val remoteName = c.remoteState.deviceName.ifBlank { c.remoteState.deviceId }
        sb.appendLine()
        sb.appendLine("المقارنة: $localName (محلي)  <->  $remoteName (آخر)")
        sb.appendLine("الحالة: ${c.statusLabelAr}")
        sb.appendLine("السبب: ${c.reasonAr}")
        if (c.orderDiffs.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("--- فروقات الطلبات الأونلاين (${c.orderDiffs.size}) ---")
            for (d in c.orderDiffs) {
                val tag = when {
                    d.missingOnLocal -> "[موجود على الآخر فقط]"
                    d.missingOnRemote -> "[موجود على المحلي فقط]"
                    else -> "[مختلف: ${d.changedFieldsAr.joinToString("، ")}]"
                }
                sb.appendLine("• طلب #${d.orderNumber} (${d.id}) ${d.customerName} $tag")
                sb.appendLine("  محلي: ${d.localSummaryAr}")
                sb.appendLine("  آخر : ${d.remoteSummaryAr}")
            }
        }
        if (c.ledgerDiffs.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("--- فروقات قيود كشف حساب العملاء customer_ledger (${c.ledgerDiffs.size}) ---")
            for (d in c.ledgerDiffs) {
                val tag = when {
                    d.missingOnLocal -> "[موجود على الآخر فقط]"
                    d.missingOnRemote -> "[موجود على المحلي فقط]"
                    else -> "[مختلف: ${d.changedFieldsAr.joinToString("، ")}]"
                }
                sb.appendLine("• قيد ${d.id} (عميل: ${d.customerId}) $tag")
                sb.appendLine("  محلي: ${d.localSummaryAr}")
                sb.appendLine("  آخر : ${d.remoteSummaryAr}")
            }
        }
        if (c.customerDiffs.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("--- فروقات أرصدة العملاء (${c.customerDiffs.size}) ---")
            for (d in c.customerDiffs) {
                sb.appendLine("• ${d.name} (${d.id}) | محلي=${d.localValue} | آخر=${d.remoteValue}")
            }
        }
        if (c.accountDiffs.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("--- فروقات الحسابات والخزينة (${c.accountDiffs.size}) ---")
            for (d in c.accountDiffs) {
                sb.appendLine("• ${d.name} (${d.id}) | محلي=${d.localValue} | آخر=${d.remoteValue}")
            }
        }
        if (c.productDiffs.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("--- فروقات مخزون الأصناف (${c.productDiffs.size}) ---")
            for (d in c.productDiffs) {
                sb.appendLine("• ${d.name} (${d.id}) | محلي=${d.localValue} | آخر=${d.remoteValue}")
            }
        }
        sb.appendLine("-".repeat(56))
    }
    return sb.toString()
}

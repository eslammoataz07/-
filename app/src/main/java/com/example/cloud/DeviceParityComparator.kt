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

data class DeviceParityComparison(
    val localState: RemoteDeviceState,
    val remoteState: RemoteDeviceState,
    val status: ParityStatus,
    val statusLabelAr: String,
    val reasonAr: String,
    val summaryDiffs: List<SummaryMetricDiff> = emptyList(),
    val productDiffs: List<EntityBalanceDiff> = emptyList(),
    val customerDiffs: List<EntityBalanceDiff> = emptyList(),
    val accountDiffs: List<EntityBalanceDiff> = emptyList()
) {
    val totalEntityDiffCount: Int
        get() = productDiffs.size + customerDiffs.size + accountDiffs.size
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

    val hasAnyDiff = summaryMetrics.any { it.hasDiff } ||
        productDiffs.isNotEmpty() ||
        customerDiffs.isNotEmpty() ||
        accountDiffs.isNotEmpty()

    return if (!hasAnyDiff) {
        DeviceParityComparison(
            localState = localState,
            remoteState = remoteState,
            status = ParityStatus.MATCHED,
            statusLabelAr = "متطابق",
            reasonAr = "كل الأرقام والأرصدة والمخزون متطابقة تماماً بين الجهازين.",
            summaryDiffs = summaryMetrics
        )
    } else {
        val parts = ArrayList<String>()
        val sumDiffCount = summaryMetrics.count { it.hasDiff }
        if (sumDiffCount > 0) parts.add("$sumDiffCount فرق في الملخص")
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
            accountDiffs = accountDiffs
        )
    }
}

private fun diffQtyEntries(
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

private fun diffAmountEntries(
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

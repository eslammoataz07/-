package com.example.util.reports

import com.example.data.local.dao.CategorySalesAggregate
import com.example.data.local.dao.DamagedWriteOffByProductRow
import com.example.data.local.dao.DamagedWriteOffByReasonRow
import com.example.data.local.dao.DamagedWriteOffSummary
import com.example.data.local.dao.ExpenseCategoryTotal
import com.example.data.local.dao.ProductSalesSummaryRow
import com.example.data.local.dao.SalesGroupSummaryRow
import com.example.data.model.AccountEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.DamagedStockEntryEntity
import com.example.data.model.ExpenseEntity
import com.example.data.model.FinancialTransactionEntity
import com.example.data.model.IncomeEntity
import com.example.data.model.ProductEntity
import com.example.data.model.PurchaseEntity
import com.example.data.model.ReturnEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SupplierEntity
import com.example.domain.model.DateRangeBounds
import com.example.domain.model.UnifiedFinancialReport
import com.example.util.CashReconciliationReport
import com.example.util.PaymentMethodReportRow
import com.example.util.PeriodCashSummary
import com.example.util.ProjectCashSummary
import java.io.File

/**
 * أنواع التقارير المدعومة في التصدير اليدوي (PDF وExcel).
 * لا توجد أي تقارير مجدولة في هذه المرحلة.
 */
enum class ReportExportType(
    val titleAr: String,
    val shortTitleAr: String,
    val fileSlug: String,
    val descriptionAr: String
) {
    COMPREHENSIVE_PNL(
        titleAr = "تقرير الأرباح والخسائر والملخص الشامل",
        shortTitleAr = "الملخص والأرباح والخسائر",
        fileSlug = "pnl_summary",
        descriptionAr = "صافي المبيعات والمرتجعات والضريبة والمصروفات والإيرادات وصافي الربح وطرق الدفع"
    ),
    SALES_DETAILED(
        titleAr = "تقرير المبيعات المفصّل",
        shortTitleAr = "المبيعات المفصّلة",
        fileSlug = "sales_detailed",
        descriptionAr = "المبيعات اليومية، حسب الصنف والتصنيف والعميل والكاشير وطريقة الدفع، وكل الفواتير"
    ),
    PURCHASES(
        titleAr = "تقرير المشتريات",
        shortTitleAr = "المشتريات",
        fileSlug = "purchases",
        descriptionAr = "إجمالي فواتير الشراء والمدفوع والمتبقي وتفاصيل الموردين خلال الفترة"
    ),
    EXPENSES_AND_INCOMES(
        titleAr = "تقرير المصروفات والإيرادات الأخرى",
        shortTitleAr = "المصروفات والإيرادات",
        fileSlug = "expenses_incomes",
        descriptionAr = "توزيع المصروفات حسب البند وتفاصيل المصروفات والإيرادات الأخرى"
    ),
    RETURNS(
        titleAr = "تقرير المرتجعات",
        shortTitleAr = "المرتجعات",
        fileSlug = "returns",
        descriptionAr = "مرتجعات المبيعات والمشتريات والمبالغ المستردة نقداً أو خصماً من الدين"
    ),
    INVENTORY_AND_LOW_STOCK(
        titleAr = "تقرير المخزون ونواقص المخزون",
        shortTitleAr = "المخزون والنواقص",
        fileSlug = "inventory_stock",
        descriptionAr = "الرصيد الفعلي والمحجوز للأوردرات المفتوحة والمتاح للبيع ونواقص المخزون"
    ),
    PARTIES_BALANCES_AND_AGING(
        titleAr = "تقرير أرصدة العملاء والموردين وأعمار الديون",
        shortTitleAr = "العملاء والموردون والديون",
        fileSlug = "parties_aging",
        descriptionAr = "أرصدة العملاء والموردين وتحليل أعمار ديون الفواتير الآجلة المفتوحة"
    ),
    ACCOUNTS_AND_CASH_RECONCILIATION(
        titleAr = "تقرير حركة الخزائن ومطابقة النقدية",
        shortTitleAr = "الخزائن ومطابقة النقدية",
        fileSlug = "accounts_cash",
        descriptionAr = "أرصدة الخزائن والبنوك والمحافظ، مطابقة النقدية المتوقعة والفعلية، وحركات الفترة"
    ),
    DAMAGED_AND_WRITEOFF(
        titleAr = "تقرير التالف والهالك",
        shortTitleAr = "التالف والهالك",
        fileSlug = "damaged_writeoff",
        descriptionAr = "رصيد التالف قيد المعالجة بالتكلفة وخسائر الهالك حسب السبب والصنف خلال الفترة"
    )
}

enum class ReportExportFormat(
    val labelAr: String,
    val extension: String,
    val mimeType: String
) {
    PDF(
        labelAr = "PDF",
        extension = "pdf",
        mimeType = "application/pdf"
    ),
    EXCEL(
        labelAr = "Excel (.xlsx)",
        extension = "xlsx",
        mimeType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    )
}

data class ReportExportRequest(
    val type: ReportExportType,
    val format: ReportExportFormat,
    val bounds: DateRangeBounds,
    val outputFile: File? = null,
    val maxRowsPerExcelSheet: Int = DEFAULT_MAX_ROWS_PER_EXCEL_SHEET,
    val maxPdfDetailRows: Int = DEFAULT_MAX_PDF_DETAIL_ROWS
) {
    companion object {
        const val DEFAULT_MAX_ROWS_PER_EXCEL_SHEET = 50_000
        const val DEFAULT_MAX_PDF_DETAIL_ROWS = 1_500
    }
}

data class ReportExportProgress(
    val percent: Int,
    val message: String,
    val processedRows: Int = 0,
    val totalRows: Int = 0
)

data class ReportExportResult(
    val file: File,
    val type: ReportExportType,
    val format: ReportExportFormat,
    val rowCount: Int,
    val pageOrSheetCount: Int,
    val generatedAtMillis: Long,
    val periodLabel: String,
    val costAndProfitIncluded: Boolean
)

/**
 * سطر مبيعات يومية محسوبة بتوقيت القاهرة (Africa/Cairo).
 */
data class DailySalesReportRow(
    val dateLabel: String,
    val invoiceCount: Int,
    val grossSales: Double,
    val finalSales: Double
)

/**
 * صف جرد مخزون مع التفريق بين الفعلي والمحجوز والمتاح.
 */
data class InventoryReportRow(
    val product: ProductEntity,
    val categoryName: String,
    val physicalStock: Double,
    val reservedStock: Double,
    val availableStock: Double,
    val isLowStock: Boolean,
    val costValue: Double?,
    val retailValue: Double,
    val damagedPendingQty: Double = 0.0,
    val damagedPendingCostValue: Double? = null
)

/**
 * صف أعمار ديون عميل بناءً على الفواتير الآجلة المفتوحة.
 */
data class CustomerAgingRow(
    val customerId: String,
    val customerName: String,
    val phone: String,
    val currentBalance: Double,
    val bucket0To30: Double,
    val bucket31To60: Double,
    val bucket61To90: Double,
    val bucketOver90: Double,
    val openInvoicesCount: Int
)

/**
 * البيانات المُحمّلة والمُفلترة بالصلاحيات لتوليد التقرير (PDF أو Excel) من نفس مصدر الحقيقة للشاشة.
 */
data class LoadedReportData(
    val type: ReportExportType,
    val bounds: DateRangeBounds,
    val periodDisplayRange: String,
    val generatedAtMillis: Long,
    val exportedByName: String,
    val settings: StoreSettingsEntity,
    val currency: String,
    val canViewProfit: Boolean,
    val canViewCost: Boolean,
    val unifiedReport: UnifiedFinancialReport? = null,
    val paymentMethodBreakdown: List<PaymentMethodReportRow> = emptyList(),
    val dailySales: List<DailySalesReportRow> = emptyList(),
    val productSales: List<ProductSalesSummaryRow> = emptyList(),
    val categorySales: List<CategorySalesAggregate> = emptyList(),
    val customerSales: List<SalesGroupSummaryRow> = emptyList(),
    val cashierSales: List<SalesGroupSummaryRow> = emptyList(),
    val activeSalesCount: Int = 0,
    val purchases: List<PurchaseEntity> = emptyList(),
    val expenses: List<ExpenseEntity> = emptyList(),
    val expensesByCategory: List<ExpenseCategoryTotal> = emptyList(),
    val incomes: List<IncomeEntity> = emptyList(),
    val returns: List<ReturnEntity> = emptyList(),
    val inventoryRows: List<InventoryReportRow> = emptyList(),
    val lowStockRows: List<InventoryReportRow> = emptyList(),
    val customers: List<CustomerEntity> = emptyList(),
    val suppliers: List<SupplierEntity> = emptyList(),
    val customerAgingRows: List<CustomerAgingRow> = emptyList(),
    val accounts: List<AccountEntity> = emptyList(),
    val accountNameMap: Map<String, String> = emptyMap(),
    val cumulativeCash: ProjectCashSummary? = null,
    val periodCash: PeriodCashSummary? = null,
    val cashReconciliation: CashReconciliationReport? = null,
    val transactions: List<FinancialTransactionEntity> = emptyList(),
    val damagedEntries: List<DamagedStockEntryEntity> = emptyList(),
    val damagedWriteOffByReason: List<DamagedWriteOffByReasonRow> = emptyList(),
    val damagedWriteOffByProduct: List<DamagedWriteOffByProductRow> = emptyList(),
    val damagedWriteOffSummary: DamagedWriteOffSummary? = null,
    val damagedPendingTotalQty: Double = 0.0,
    val damagedPendingTotalCostValue: Double? = null,
    val damagedImageCounts: Map<String, Int> = emptyMap()
) {
    /** هل يُسمح بإظهار أرقام التكلفة والربح معاً في التقرير */
    val allowProfitAndCost: Boolean get() = canViewProfit && canViewCost
}

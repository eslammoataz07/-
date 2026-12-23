package com.example.domain.model

data class UnifiedFinancialReport(
    val grossSales: Double = 0.0,          // إجمالي المبيعات قبل الضريبة والخصم
    val returnsTotal: Double = 0.0,        // إجمالي المرتجعات
    val netSales: Double = 0.0,            // صافي المبيعات (grossSales - returnsTotal)
    val totalCost: Double = 0.0,           // صافي تكلفة البضاعة المباعة COGS
    val grossProfit: Double = 0.0,         // مجمل الربح التجاري (netSales - totalCost)
    val expensesTotal: Double = 0.0,       // إجمالي المصروفات
    val otherIncomeTotal: Double = 0.0,    // إجمالي الإيرادات الإضافية
    val netProfit: Double = 0.0,           // صافي الربح النهائي (grossProfit + otherIncomeTotal - expensesTotal)
    val taxCollected: Double = 0.0,        // الضريبة المحصلة الصافية
    val totalMarginPercent: Double = 0.0,  // نسبة هامش الربح
    val cashSales: Double = 0.0,           // المبيعات النقدية
    val creditSales: Double = 0.0,         // المبيعات الآجلة
    val invoiceCount: Int = 0,
    val returnCount: Int = 0,
    val hasMissingCost: Boolean = false,
    val damagedWriteOffLoss: Double = 0.0,  // خسائر الهالك (WRITE_OFF فقط، بدون أثر نقدي)
    val damagedWriteOffCount: Int = 0
)

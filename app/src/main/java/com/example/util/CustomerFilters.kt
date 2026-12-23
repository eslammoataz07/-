package com.example.util

import com.example.data.model.CustomerEntity

/**
 * Checks whether a customer has a positive debt balance after standard 2-decimal monetary rounding.
 * Balances <= 0.005 (e.g. 0.004, 0.0, or negative advance payments) are not considered debtors.
 */
fun isDebtor(c: CustomerEntity): Boolean {
    return c.balance > 0.005 && round2(c.balance) > 0.0
}

/**
 * Pure filtering and sorting function for the Customers screen.
 * Combines active status, search query, debtor filter, and unreliable filter with AND logic.
 * When [onlyDebtors] is true, results are sorted descending by balance (largest debt first).
 */
fun filterCustomers(
    customers: List<CustomerEntity>,
    search: String,
    activeFilter: String,
    onlyDebtors: Boolean,
    onlyUnreliable: Boolean,
    customerTypeFilter: String = "ALL"
): List<CustomerEntity> {
    val filtered = customers.filter { c ->
        val matchActive = when (activeFilter) {
            "ACTIVE" -> c.isActive
            "INACTIVE" -> !c.isActive
            else -> true
        }
        val matchType = when (customerTypeFilter) {
            "MERCHANT" -> com.example.data.model.CustomerPricing.isMerchant(c)
            "RETAIL" -> !com.example.data.model.CustomerPricing.isMerchant(c)
            else -> true
        }
        val matchQuery = search.isBlank() || c.name.contains(search, ignoreCase = true) || c.phone.contains(search)
        val matchDebtor = !onlyDebtors || isDebtor(c)
        val matchUnreliable = !onlyUnreliable || c.isUnreliable
        matchActive && matchType && matchQuery && matchDebtor && matchUnreliable
    }
    return if (onlyDebtors) {
        filtered.sortedByDescending { it.balance }
    } else {
        filtered
    }
}

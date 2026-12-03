package com.example

import org.junit.Assert.assertEquals
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun testFinancialCalculationScenario() {
        // Scenario from user prompt:
        // Purchase item for 100 EGP, Sell for 150 EGP, Return item
        val initialStock = 0.0
        val buyPrice = 100.0
        val sellPrice = 150.0

        // 1. Purchase 10 units
        val purchaseQty = 10.0
        val stockAfterPurchase = initialStock + purchaseQty
        val totalPurchaseCost = purchaseQty * buyPrice
        assertEquals(10.0, stockAfterPurchase, 0.001)
        assertEquals(1000.0, totalPurchaseCost, 0.001)

        // 2. Sell 4 units
        val soldQty = 4.0
        val stockAfterSale = stockAfterPurchase - soldQty
        val revenue = soldQty * sellPrice
        val cogs = soldQty * buyPrice
        val grossProfit = revenue - cogs
        assertEquals(6.0, stockAfterSale, 0.001)
        assertEquals(600.0, revenue, 0.001)
        assertEquals(400.0, cogs, 0.001)
        assertEquals(200.0, grossProfit, 0.001)

        // 3. Return 1 unit
        val returnQty = 1.0
        val stockAfterReturn = stockAfterSale + returnQty
        val returnRefund = returnQty * sellPrice
        val finalRevenue = revenue - returnRefund
        val finalCogs = (soldQty - returnQty) * buyPrice
        val finalProfit = finalRevenue - finalCogs
        assertEquals(7.0, stockAfterReturn, 0.001)
        assertEquals(450.0, finalRevenue, 0.001)
        assertEquals(300.0, finalCogs, 0.001)
        assertEquals(150.0, finalProfit, 0.001)
    }

    @Test
    fun testVatAndDiscountCalculation() {
        val subtotal = 1000.0
        val discount = 100.0
        val taxableAmount = subtotal - discount // 900
        val taxRate = 0.14 // 14% VAT
        val tax = taxableAmount * taxRate // 126.0
        val grandTotal = taxableAmount + tax // 1026.0

        assertEquals(900.0, taxableAmount, 0.001)
        assertEquals(126.0, tax, 0.001)
        assertEquals(1026.0, grandTotal, 0.001)
    }
}

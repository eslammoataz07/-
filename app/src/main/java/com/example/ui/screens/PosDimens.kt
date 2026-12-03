package com.example.ui.screens

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Dimension and typography tokens for the POS screen in Normal mode vs. Simplified Cashier mode.
 */
data class PosDimens(
    val gridMinCellSize: Dp,
    val productNameMaxLines: Int,
    val priceFontSize: TextUnit,
    val cartStepperButtonSize: Dp,
    val grandTotalFontSize: TextUnit,
    val chipHeight: Dp,
    val quickCashButtonHeight: Dp
) {
    companion object {
        val Normal = PosDimens(
            gridMinCellSize = 150.dp,
            productNameMaxLines = 2,
            priceFontSize = 14.sp,
            cartStepperButtonSize = 40.dp,
            grandTotalFontSize = 20.sp,
            chipHeight = 36.dp,
            quickCashButtonHeight = 48.dp
        )

        val Cashier = PosDimens(
            gridMinCellSize = 170.dp,
            productNameMaxLines = 2,
            priceFontSize = 18.sp,
            cartStepperButtonSize = 56.dp,
            grandTotalFontSize = 30.sp,
            chipHeight = 52.dp,
            quickCashButtonHeight = 56.dp
        )

        fun forMode(cashierModeEnabled: Boolean): PosDimens =
            if (cashierModeEnabled) Cashier else Normal
    }
}

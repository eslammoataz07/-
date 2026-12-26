package com.example

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.model.AccountEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.SupplierEntity
import com.example.data.model.TransactionType
import com.example.ui.screens.AddPersonalTransactionDialog
import com.example.ui.screens.CashAuditDialog
import com.example.ui.screens.CustomerBalanceAdjustmentDialog
import com.example.ui.screens.CustomerCreditPayoutDialog
import com.example.ui.screens.SupplierFormDialog
import com.example.util.UnitPolicy
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NumericDialogsValidationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleAccount = AccountEntity(
        id = "acc_cash",
        name = "الخزينة",
        type = "CASH_DRAWER",
        balance = 5000.0,
        isDefault = true
    )

    private val sampleCustomer = CustomerEntity(
        id = "cust_1",
        name = "أحمد محمود",
        phone = "01012345678",
        balance = 100.25
    )

    private val sampleCreditCustomer = CustomerEntity(
        id = "cust_2",
        name = "سارة علي",
        phone = "01098765432",
        balance = -200.0
    )

    @Test
    fun parseSignedAmountOrNull_normalizesArabicDigits_andRejectsInvalid() {
        assertEquals(250.5, UnitPolicy.parseSignedAmountOrNull("٢٥٠٫٥٠")!!, 0.0001)
        assertEquals(-100.25, UnitPolicy.parseSignedAmountOrNull("-١٠٠٫٢٥")!!, 0.0001)
        assertEquals(-50.5, UnitPolicy.parseSignedAmountOrNull("−۵۰،٥")!!, 0.0001)
        assertEquals(0.0, UnitPolicy.parseSignedAmountOrNull("٠")!!, 0.0001)
        assertEquals(-0.5, UnitPolicy.parseSignedAmountOrNull("-.٥")!!, 0.0001)
        assertEquals(12.35, UnitPolicy.parseSignedAmountOrNull("12.345")!!, 0.0001)
        assertEquals(0.0, UnitPolicy.parseSignedAmountOrNull("-0.00")!!, 0.0001)

        listOf("", "   ", "-", "+", "abc", "12..5", "١٢abc", "NaN", "Infinity", "--5").forEach { bad ->
            assertNull("Expected null for invalid signed amount '$bad'", UnitPolicy.parseSignedAmountOrNull(bad))
        }
    }

    @Test
    fun customerBalanceAdjustmentDialog_startsEmpty_validatesArabicDigits_andRequiresConfirmation() {
        var confirmedBalance: Double? = null
        var confirmedReason: String? = null

        composeRule.setContent {
            MaterialTheme {
                CustomerBalanceAdjustmentDialog(
                    customer = sampleCustomer,
                    currency = "ج.م",
                    onDismiss = {},
                    onConfirm = { newBal, reason ->
                        confirmedBalance = newBal
                        confirmedReason = reason
                    }
                )
            }
        }

        // Starts empty, NOT 0.0, and save button is disabled
        composeRule.onNodeWithTag("adjust_balance_input").assert(hasText(""))
        composeRule.onNodeWithText("يرجى إدخال الرصيد الجديد").assertExists()
        composeRule.onNodeWithTag("adjust_balance_save_button").assertIsNotEnabled()

        // Invalid input shows error and keeps save button disabled (no fallback to 0)
        composeRule.onNodeWithTag("adjust_balance_input").performTextInput("abc")
        composeRule.onNodeWithText("صيغة الرصيد غير صالحة").assertExists()
        composeRule.onNodeWithTag("adjust_balance_save_button").assertIsNotEnabled()

        // Valid Arabic digits enable save
        composeRule.onNodeWithTag("adjust_balance_input").performTextReplacement("٢٥٠٫٥٠")
        composeRule.onNodeWithTag("adjust_balance_save_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        // Confirmation dialog appears with old, new, and diff; onConfirm NOT called yet
        assertNull(confirmedBalance)
        composeRule.onNodeWithTag("adjust_balance_confirm_dialog").assertExists()
        composeRule.onNodeWithTag("adjust_balance_old_text").assertTextContains("100.25", substring = true)
        composeRule.onNodeWithTag("adjust_balance_new_text").assertTextContains("250.50", substring = true)
        composeRule.onNodeWithTag("adjust_balance_diff_text").assertTextContains("+150.25", substring = true)

        // Cancel confirmation does not save
        composeRule.onNodeWithText("تراجع").performClick()
        composeRule.waitForIdle()
        assertNull(confirmedBalance)

        // Try negative Arabic balance and confirm
        composeRule.onNodeWithTag("adjust_balance_input").performTextReplacement("-٥٠٫٧٥")
        composeRule.onNodeWithTag("adjust_balance_save_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("adjust_balance_new_text").assertTextContains("-50.75", substring = true)
        composeRule.onNodeWithTag("adjust_balance_diff_text").assertTextContains("-151.00", substring = true)

        composeRule.onNodeWithTag("adjust_balance_confirm_button").performClick()
        composeRule.waitForIdle()
        assertEquals(-50.75, confirmedBalance!!, 0.0001)
        assertNotNull(confirmedReason)
    }

    @Test
    fun customerCreditPayoutDialog_normalizesArabicDigits_andRejectsInvalid() {
        var paidAmount: Double? = null

        composeRule.setContent {
            MaterialTheme {
                CustomerCreditPayoutDialog(
                    customer = sampleCreditCustomer,
                    accounts = listOf(sampleAccount),
                    currency = "ج.م",
                    onDismiss = {},
                    onConfirm = { amount, _, _ -> paidAmount = amount }
                )
            }
        }

        composeRule.onNodeWithTag("credit_payout_amount_input").performTextReplacement("abc")
        composeRule.onNodeWithText("صيغة المبلغ غير صالحة").assertExists()
        composeRule.onNodeWithTag("confirm_credit_payout_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("credit_payout_amount_input").performTextReplacement("٠")
        composeRule.onNodeWithText("المبلغ يجب أن يكون أكبر من الصفر").assertExists()
        composeRule.onNodeWithTag("confirm_credit_payout_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("credit_payout_amount_input").performTextReplacement("١٢٥٫٥٠")
        composeRule.onNodeWithTag("confirm_credit_payout_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(125.5, paidAmount!!, 0.0001)
    }

    @Test
    fun cashAuditDialog_normalizesArabicDigits_andShowsErrorOnInvalid() {
        composeRule.setContent {
            MaterialTheme {
                CashAuditDialog(
                    expectedCash = 3000.0,
                    currency = "ج.م",
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("actual_cash_input").performTextInput("abc")
        composeRule.onNodeWithText("صيغة المبلغ غير صالحة").assertExists()
        composeRule.onNodeWithText("الفرق بين المتوقع والفعلي:").assertDoesNotExist()

        composeRule.onNodeWithTag("actual_cash_input").performTextReplacement("-50")
        composeRule.onNodeWithText("صيغة المبلغ غير صالحة").assertExists()
        composeRule.onNodeWithText("الفرق بين المتوقع والفعلي:").assertDoesNotExist()

        composeRule.onNodeWithTag("actual_cash_input").performTextReplacement("٣٢٥٠٫٧٥")
        composeRule.onNodeWithText("الفرق بين المتوقع والفعلي:").assertExists()
        composeRule.onNodeWithText("+250.75 ج.م").assertExists()
    }

    @Test
    fun addPersonalTransactionDialog_normalizesArabicDigits_andRejectsInvalid() {
        var savedType: TransactionType? = null
        var savedAmount: Double? = null

        composeRule.setContent {
            MaterialTheme {
                AddPersonalTransactionDialog(
                    accounts = listOf(sampleAccount),
                    currency = "ج.م",
                    onDismiss = {},
                    onConfirm = { type, amount, _, _, _ ->
                        savedType = type
                        savedAmount = amount
                    }
                )
            }
        }

        composeRule.onNodeWithTag("personal_tx_amount_input").performTextInput("xyz")
        composeRule.onNodeWithText("صيغة المبلغ غير صالحة").assertExists()
        composeRule.onNodeWithTag("save_personal_tx_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("personal_tx_amount_input").performTextReplacement("٠")
        composeRule.onNodeWithText("المبلغ يجب أن يكون أكبر من الصفر").assertExists()
        composeRule.onNodeWithTag("save_personal_tx_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("personal_tx_amount_input").performTextReplacement("٥٠٠٫٢٥")
        composeRule.onNodeWithTag("save_personal_tx_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(TransactionType.PERSONAL_WITHDRAWAL, savedType)
        assertEquals(500.25, savedAmount!!, 0.0001)
    }

    @Test
    fun supplierFormDialog_normalizesArabicOpeningBalance_andRejectsBlankOrInvalid() {
        var savedSupplier: SupplierEntity? = null
        val newSupplier = SupplierEntity(id = "sup_1", name = "مورد النور", phone = "01012345678")

        composeRule.setContent {
            MaterialTheme {
                SupplierFormDialog(
                    supplier = newSupplier,
                    isNew = true,
                    onDismiss = {},
                    onSave = { savedSupplier = it }
                )
            }
        }

        // Blank opening balance must disable save without falling back to 0
        composeRule.onNodeWithTag("supplier_opening_balance_input").performTextReplacement("")
        composeRule.onNodeWithText("يرجى إدخال الرصيد الافتتاحي أو 0").assertExists()
        composeRule.onNodeWithTag("save_supplier_button").assertIsNotEnabled()

        // Invalid text disables save with error
        composeRule.onNodeWithTag("supplier_opening_balance_input").performTextReplacement("abc")
        composeRule.onNodeWithText("صيغة الرصيد الافتتاحي غير صالحة").assertExists()
        composeRule.onNodeWithTag("save_supplier_button").assertIsNotEnabled()

        // Negative opening balance rejected
        composeRule.onNodeWithTag("supplier_opening_balance_input").performTextReplacement("-20")
        composeRule.onNodeWithText("صيغة الرصيد الافتتاحي غير صالحة").assertExists()
        composeRule.onNodeWithTag("save_supplier_button").assertIsNotEnabled()

        // Valid Arabic digits save exact rounded value
        composeRule.onNodeWithTag("supplier_opening_balance_input").performTextReplacement("١٢٠٠٫٥٠")
        composeRule.onNodeWithTag("save_supplier_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertNotNull(savedSupplier)
        assertEquals(1200.5, savedSupplier!!.balance, 0.0001)
    }
}

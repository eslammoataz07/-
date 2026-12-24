package com.example

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.CustomerType
import com.example.data.model.OrderEntity
import com.example.data.model.OrderItemEntity
import com.example.data.model.OrderStatus
import com.example.data.model.Permissions
import com.example.data.model.PriceTier
import com.example.data.model.ProductEntity
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import com.example.data.model.SaleStatus
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.util.SecurityUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FollowUpItem1And2Test {

    private lateinit var app: MatgariApp
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var salesWithDiscountNoTier: UserEntity
    private lateinit var salesNoDiscountNoTier: UserEntity
    private lateinit var account: AccountEntity
    private lateinit var product: ProductEntity
    private lateinit var merchant: CustomerEntity
    private lateinit var retailCustomer: CustomerEntity

    @Before
    fun setUp() = runBlocking(Dispatchers.IO) {
        app = ApplicationProvider.getApplicationContext()
        context = app
        db = app.database
        db.clearAllTables()
        repo = StoreRepository(db)

        val salt = SecurityUtils.generateSalt()
        admin = UserEntity(
            id = "u_admin_f12",
            username = "admin_f12",
            pinHash = SecurityUtils.hashPin("1234", salt),
            pinSalt = salt,
            fullName = "مدير",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        salesWithDiscountNoTier = UserEntity(
            id = "u_sales_disc",
            username = "sales_disc",
            fullName = "بائع بخصم بدون فئة",
            role = UserRole.SALES.name,
            permissions = Permissions.getDefaultPermissionsForRole(UserRole.SALES).joinToString(","),
            isActive = true
        )
        salesNoDiscountNoTier = UserEntity(
            id = "u_sales_plain",
            username = "sales_plain",
            fullName = "بائع عادي",
            role = UserRole.CUSTOM.name,
            permissions = listOf(Permissions.POS_SELL, Permissions.ORDERS_MANAGE, Permissions.PRODUCTS_VIEW, Permissions.CUSTOMERS_VIEW).joinToString(","),
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(salesWithDiscountNoTier)
        db.userDao().insertUser(salesNoDiscountNoTier)
        db.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, allowNegativeStock = true, currencySymbol = "ج.م"))

        account = AccountEntity(id = "acc_f12", name = "خزينة", balance = 0.0, isDefault = true)
        repo.insertAccount(account, admin)

        product = ProductEntity(
            id = "p_f12",
            name = "صنف تسعير",
            sellPrice = 100.0,
            wholesalePrice = 80.0,
            specialPrice = 75.0,
            minAllowedPrice = 70.0,
            buyPrice = 50.0,
            currentStock = 50.0,
            isActive = true
        )
        db.productDao().insertProduct(product)

        merchant = CustomerEntity(
            id = "c_merc_f12",
            name = "تاجر",
            customerType = CustomerType.MERCHANT.name,
            defaultPriceTier = PriceTier.WHOLESALE.name,
            defaultDiscountPercent = 7.5
        )
        retailCustomer = CustomerEntity(
            id = "c_ret_f12",
            name = "عميل عادي",
            customerType = CustomerType.RETAIL.name,
            defaultPriceTier = PriceTier.RETAIL.name,
            defaultDiscountPercent = 0.0
        )
        repo.insertCustomer(merchant, admin)
        repo.insertCustomer(retailCustomer, admin)
    }

    @Test
    fun newPermissions_defaultAdminOnly_notGrantedToOtherRoles() {
        assertTrue(Permissions.getDefaultPermissionsForRole(UserRole.ADMIN).contains(Permissions.POS_PRICE_TIER))
        assertTrue(Permissions.getDefaultPermissionsForRole(UserRole.ADMIN).contains(Permissions.INVENTORY_WRITE_OFF))

        for (role in listOf(UserRole.SALES, UserRole.ACCOUNTANT, UserRole.WAREHOUSE, UserRole.CUSTOM)) {
            val perms = Permissions.getDefaultPermissionsForRole(role)
            assertFalse("$role must NOT have POS_PRICE_TIER by default", perms.contains(Permissions.POS_PRICE_TIER))
            assertFalse("$role must NOT have INVENTORY_WRITE_OFF by default", perms.contains(Permissions.INVENTORY_WRITE_OFF))
        }
        assertTrue(Permissions.getAllDefinitions().any { it.key == Permissions.POS_PRICE_TIER && it.group == "المبيعات ونقاط البيع" })
        assertTrue(Permissions.getAllDefinitions().any { it.key == Permissions.INVENTORY_WRITE_OFF && it.group == "المنتجات والمخزون" })
    }

    @Test
    fun merchantDiscount_neverAutoApplied_applyOnlyWithPermission_dismissChangesNothing_qirshRounding() {
        val vm = MainViewModel(app, SavedStateHandle())
        app.authManager.setCurrentUserForTesting(salesWithDiscountNoTier)
        app.authManager.setAuthReadyForTesting(true)

        // Add product price 100.0 (odd qty 1.33 -> 133 * 0.8 = 106.4 wholesale; 106.4 * 7.5% = 7.98)
        vm.addToCart(product, 1.0)
        // Select merchant: tier MUST auto-apply to WHOLESALE (80.0), discount MUST stay 0.0!
        vm.selectCustomer(merchant)
        assertEquals(80.0, vm.cart.value.single().unitPrice, 0.001)
        assertEquals(PriceTier.WHOLESALE.name, vm.cart.value.single().priceTier)
        assertEquals(0.0, vm.posDiscount.value, 0.001)
        assertEquals(7.5, vm.posDefaultDiscountSuggestedPercent.value ?: 0.0, 0.001)

        // Dismiss changes nothing
        vm.dismissSuggestedMerchantDiscount()
        assertTrue(vm.posMerchantDiscountDismissed.value)
        assertEquals(0.0, vm.posDiscount.value, 0.001)

        // Without POS_DISCOUNT, apply MUST fail and keep discount = 0.0
        app.authManager.setCurrentUserForTesting(salesNoDiscountNoTier)
        assertFalse(vm.applySuggestedMerchantDiscount())
        assertEquals(0.0, vm.posDiscount.value, 0.001)

        // With POS_DISCOUNT, apply succeeds and rounds accurately to 0.01
        app.authManager.setCurrentUserForTesting(salesWithDiscountNoTier)
        vm.updateCartItemQuantity(product.id, 1.33) // 1.33 * 80 = 106.40; 7.5% = 7.98
        assertTrue(vm.applySuggestedMerchantDiscount())
        assertEquals(7.98, vm.posDiscount.value, 0.001)

        // Rounding check: 1 unit of special/custom 10.01? Use retail customer? Test 0.01 rounding via 33.33% or 1.01
        val merchantOdd = merchant.copy(id = "c_odd", defaultDiscountPercent = 3.33)
        vm.selectCustomer(merchantOdd)
        // Switching customer clears previously applied merchant discount and NEVER auto-applies!
        assertEquals(0.0, vm.posDiscount.value, 0.001)
        assertNull(vm.posMerchantDiscountAppliedPercent.value)
        vm.updateCartItemQuantity(product.id, 1.0) // 80.00 * 3.33% = 2.664 -> 2.66
        assertTrue(vm.applySuggestedMerchantDiscount())
        assertEquals(2.66, vm.posDiscount.value, 0.0001)

        // Retail customer with 0% shows no suggestion banner
        vm.selectCustomer(retailCustomer)
        assertNull(vm.posDefaultDiscountSuggestedPercent.value)
        assertEquals(0.0, vm.posDiscount.value, 0.001)
    }

    @Test
    fun posPriceTier_enforcedInViewModel_andCreateSale_andCreateOrder_andUpdateOrder() = runBlocking {
        val vm = MainViewModel(app, SavedStateHandle())
        app.authManager.setCurrentUserForTesting(salesNoDiscountNoTier)
        vm.addToCart(product, 1.0)

        // Auto-apply customer's default tier works WITHOUT POS_PRICE_TIER
        vm.selectCustomer(merchant)
        assertEquals(PriceTier.WHOLESALE.name, vm.cart.value.single().priceTier)
        assertEquals(80.0, vm.cart.value.single().unitPrice, 0.001)

        // Manual change in ViewModel blocked without POS_PRICE_TIER
        vm.setCartItemPriceTier(product.id, PriceTier.SPECIAL)
        assertEquals(PriceTier.WHOLESALE.name, vm.cart.value.single().priceTier)

        // Admin can change manually
        app.authManager.setCurrentUserForTesting(admin)
        vm.setCartItemPriceTier(product.id, PriceTier.SPECIAL)
        assertEquals(PriceTier.SPECIAL.name, vm.cart.value.single().priceTier)
        assertEquals(75.0, vm.cart.value.single().unitPrice, 0.001)

        // Repo createSale: merchant default WHOLESALE succeeds without POS_PRICE_TIER
        val okMerchantSale = SaleEntity(
            id = "s_ok_merc",
            customerId = merchant.id,
            customerName = merchant.name,
            totalAmount = 80.0,
            finalAmount = 80.0,
            paidAmount = 80.0,
            remainingAmount = 0.0,
            accountId = account.id,
            paymentMethod = "نقدي",
            status = SaleStatus.COMPLETED.name,
            notes = "خصم تاجر مقترح 7.5%"
        )
        val okItem = SaleItemEntity(
            saleId = okMerchantSale.id,
            productId = product.id,
            productName = product.name,
            quantity = 1.0,
            unitPrice = 80.0,
            buyCost = 50.0,
            subtotal = 80.0,
            priceTier = PriceTier.WHOLESALE.name
        )
        repo.createSale(okMerchantSale, listOf(okItem), currentUser = salesNoDiscountNoTier)
        val auditSale = db.auditLogDao().getAllAuditLogsList().first().firstOrNull { it.details.contains("خصم تاجر مقترح") }
        assertNotNull("Expected sale audit log to include suggested merchant discount source", auditSale)

        // Repo createSale: manual override to SPECIAL without POS_PRICE_TIER MUST FAIL
        val badOverrideSale = okMerchantSale.copy(id = "s_bad_tier", totalAmount = 75.0, finalAmount = 75.0, paidAmount = 75.0)
        val badOverrideItem = okItem.copy(id = "si_bad_tier", saleId = badOverrideSale.id, unitPrice = 75.0, subtotal = 75.0, priceTier = PriceTier.SPECIAL.name)
        val saleFail = runCatching { repo.createSale(badOverrideSale, listOf(badOverrideItem), currentUser = salesNoDiscountNoTier) }
        assertTrue("Expected manual tier override without POS_PRICE_TIER to fail", saleFail.isFailure)

        // Repo createSale: spoofing wholesale price under RETAIL tag for retail customer MUST FAIL
        val spoofSale = okMerchantSale.copy(id = "s_spoof_tier", customerId = retailCustomer.id, customerName = retailCustomer.name)
        val spoofItem = okItem.copy(id = "si_spoof_tier", saleId = spoofSale.id, priceTier = PriceTier.RETAIL.name, unitPrice = 80.0, subtotal = 80.0)
        val spoofFail = runCatching { repo.createSale(spoofSale, listOf(spoofItem), currentUser = salesNoDiscountNoTier) }
        assertTrue("Expected price spoofing another tier to fail", spoofFail.isFailure)

        // Repo createOrder: manual tier override without POS_PRICE_TIER MUST FAIL
        val badOrder = OrderEntity(
            id = "o_bad_tier",
            customerId = retailCustomer.id,
            customerName = retailCustomer.name,
            customerPhone = "01000000000",
            itemsTotal = 75.0,
            finalAmount = 75.0,
            paymentMethod = "عند الاستلام",
            status = OrderStatus.NEW.name
        )
        val badOrderItem = OrderItemEntity(
            id = "oi_bad_tier",
            orderId = badOrder.id,
            productId = product.id,
            productName = product.name,
            quantity = 1.0,
            unitPrice = 75.0,
            subtotal = 75.0,
            priceTier = PriceTier.SPECIAL.name
        )
        assertTrue(runCatching { repo.createOrder(badOrder, listOf(badOrderItem), salesNoDiscountNoTier) }.isFailure)

        // Admin creates order with SPECIAL tier + merchant discount note
        val adminOrder = badOrder.copy(id = "o_admin_special", notes = "خصم تاجر مقترح 7.5%")
        val created = repo.createOrder(adminOrder, listOf(badOrderItem.copy(orderId = adminOrder.id)), admin)
        assertTrue(db.auditLogDao().getAllAuditLogsList().first().any { it.action == "إنشاء طلب جديد" && it.details.contains("خصم تاجر مقترح") })

        // Sales user without POS_PRICE_TIER can update notes on that order keeping unchanged SPECIAL line
        val editedOrder = created.copy(notes = "ملاحظة محدثة | خصم تاجر مقترح 7.5%")
        repo.updateOrder(created.id, editedOrder, listOf(badOrderItem.copy(orderId = created.id)), salesNoDiscountNoTier)

        // Sales user changing that line to WHOLESALE without POS_PRICE_TIER MUST FAIL
        val changedItem = badOrderItem.copy(orderId = created.id, unitPrice = 80.0, subtotal = 80.0, priceTier = PriceTier.WHOLESALE.name)
        assertTrue(
            runCatching {
                repo.updateOrder(created.id, editedOrder.copy(itemsTotal = 80.0, finalAmount = 80.0), listOf(changedItem), salesNoDiscountNoTier)
            }.isFailure
        )
    }
}

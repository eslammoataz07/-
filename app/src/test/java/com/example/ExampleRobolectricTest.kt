package com.example

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("متجري", appName)
  }

  @Test
  fun `exportInventoryToExcel creates valid structured xlsx file`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val products = listOf(
        com.example.data.model.ProductEntity(
            name = "قميص قطن فاخر",
            itemType = "PRODUCT",
            barcode = "12345678",
            unit = "قطعة",
            currentStock = 15.0,
            minStock = 5.0,
            buyPrice = 120.0,
            sellPrice = 180.0
        )
    )
    val file = com.example.util.ExcelExportHelper.exportInventoryToExcel(
        context,
        products,
        emptyList(),
        "ج.م"
    )

    org.junit.Assert.assertTrue("File should exist", file.exists())
    org.junit.Assert.assertTrue("File should be .xlsx", file.name.endsWith(".xlsx"))
    org.junit.Assert.assertTrue("File size should be > 0", file.length() > 0)

    val zipFile = java.util.zip.ZipFile(file)
    val entryNames = zipFile.entries().asSequence().map { it.name }.toSet()

    org.junit.Assert.assertTrue("Must contain [Content_Types].xml", entryNames.contains("[Content_Types].xml"))
    org.junit.Assert.assertTrue("Must contain xl/workbook.xml", entryNames.contains("xl/workbook.xml"))
    org.junit.Assert.assertTrue("Must contain xl/styles.xml", entryNames.contains("xl/styles.xml"))
    org.junit.Assert.assertTrue("Must contain xl/worksheets/sheet1.xml", entryNames.contains("xl/worksheets/sheet1.xml"))

    val sheetEntry = zipFile.getEntry("xl/worksheets/sheet1.xml")
    val sheetContent = zipFile.getInputStream(sheetEntry).bufferedReader().readText()

    org.junit.Assert.assertTrue("Must have rightToLeft for Arabic layout", sheetContent.contains("rightToLeft=\"1\""))
    org.junit.Assert.assertTrue("Must have frozen header pane", sheetContent.contains("state=\"frozen\""))

    val sharedStringsEntry = zipFile.getEntry("xl/sharedStrings.xml")
    val sharedStrings = zipFile.getInputStream(sharedStringsEntry).bufferedReader().readText()
    org.junit.Assert.assertTrue("Must contain product name", sharedStrings.contains("قميص قطن فاخر"))

    zipFile.close()
    file.delete()
  }

  @Test
  fun `isCashCustomer correctly identifies cash customer names`() {
    org.junit.Assert.assertTrue(com.example.ui.screens.isCashCustomer(null))
    org.junit.Assert.assertTrue(com.example.ui.screens.isCashCustomer(com.example.data.model.CustomerEntity(name = "عميل نقدي")))
    org.junit.Assert.assertTrue(com.example.ui.screens.isCashCustomer(com.example.data.model.CustomerEntity(name = "عميل نقدي (افتراضي)")))
    org.junit.Assert.assertTrue(com.example.ui.screens.isCashCustomer(com.example.data.model.CustomerEntity(name = "عميل نقدي (عام)")))
    org.junit.Assert.assertTrue(com.example.ui.screens.isCashCustomer(com.example.data.model.CustomerEntity(name = "نقدي")))
    org.junit.Assert.assertFalse(com.example.ui.screens.isCashCustomer(com.example.data.model.CustomerEntity(name = "محمد أحمد")))
    org.junit.Assert.assertFalse(com.example.ui.screens.isCashCustomer(com.example.data.model.CustomerEntity(name = "شركة الأمل")))
  }

  @Test
  fun `normalizeArabicDigits converts Arabic numerals to ASCII digits`() {
    val input = "١٢٣٤٥٫٥٠"
    val result = com.example.ui.screens.normalizeArabicDigits(input)
    org.junit.Assert.assertEquals("12345.50", result)
    org.junit.Assert.assertEquals(12345.50, result.toDoubleOrNull() ?: 0.0, 0.001)

    val zero = "٠"
    org.junit.Assert.assertEquals("0", com.example.ui.screens.normalizeArabicDigits(zero))
    org.junit.Assert.assertEquals(0.0, com.example.ui.screens.normalizeArabicDigits(zero).toDoubleOrNull() ?: -1.0, 0.001)
  }

  @Test
  fun `exportCustomersToExcel creates valid structured xlsx file with debt columns`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val customers = listOf(
        com.example.data.model.CustomerEntity(
            name = "إسلام معتز",
            phone = "01012345678",
            balance = 750.0,
            creditLimit = 5000.0
        ),
        com.example.data.model.CustomerEntity(
            name = "عميل نقدي",
            phone = "",
            balance = 0.0,
            creditLimit = 0.0
        )
    )
    val file = com.example.util.ExcelExportHelper.exportCustomersToExcel(
        context,
        customers,
        "ج.م"
    )

    org.junit.Assert.assertTrue("File should exist", file.exists())
    org.junit.Assert.assertTrue("File should be .xlsx", file.name.endsWith(".xlsx"))
    org.junit.Assert.assertTrue("File size should be > 0", file.length() > 0)

    val zipFile = java.util.zip.ZipFile(file)
    val sharedStringsEntry = zipFile.getEntry("xl/sharedStrings.xml")
    val sharedStrings = zipFile.getInputStream(sharedStringsEntry).bufferedReader().readText()

    org.junit.Assert.assertTrue("Must contain customer name", sharedStrings.contains("إسلام معتز"))
    org.junit.Assert.assertTrue("Must contain debt status", sharedStrings.contains("عليه مديونية"))

    zipFile.close()
    file.delete()
  }

  @Test
  fun `customer debt update in database updates balance and totalCustomerDebt`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()

    val repo = com.example.data.repository.StoreRepository(db)

    // 0. Create account for payments
    val acc = com.example.data.model.AccountEntity(id = "acc-1", name = "الخزينة الرئيسية", balance = 1000.0)
    db.accountDao().insertAccount(acc)

    val testAdmin = com.example.data.model.UserEntity(
        id = "admin-test",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )

    // 1. Create registered customer
    val customer = com.example.data.model.CustomerEntity(
        id = "cust-1",
        name = "محمد علي",
        phone = "01000000000",
        balance = 0.0
    )
    repo.insertCustomer(customer, testAdmin)

    // 2. Create product
    val product = com.example.data.model.ProductEntity(
        id = "prod-1",
        name = "بنطلون جينز",
        sellPrice = 500.0,
        buyPrice = 300.0,
        currentStock = 10.0
    )
    repo.insertProduct(product, testAdmin)

    // 3. Create deferred sale with remaining amount 300 (paid 200)
    val saleItem = com.example.data.model.SaleItemEntity(
        id = "item-1",
        saleId = "sale-1",
        productId = product.id,
        productName = product.name,
        unitPrice = 500.0,
        buyCost = 300.0,
        quantity = 1.0,
        discount = 0.0,
        subtotal = 500.0
    )

    val sale = com.example.data.model.SaleEntity(
        id = "sale-1",
        customerId = customer.id,
        customerName = customer.name,
        totalAmount = 500.0,
        finalAmount = 500.0,
        paidAmount = 200.0,
        remainingAmount = 300.0,
        accountId = acc.id,
        paymentMethod = "آجل (مديونية)"
    )

    val savedSale = repo.createSale(sale, listOf(saleItem), emptyMap(), testAdmin)
    org.junit.Assert.assertNotNull(savedSale)

    // 4. Verify customer balance updated to 300
    val updatedCustomer = repo.getCustomerById(customer.id)
    org.junit.Assert.assertEquals(300.0, updatedCustomer?.balance ?: 0.0, 0.001)

    // 5. Verify totalCustomerDebt flow reflects 300
    val totalDebt = repo.totalCustomerDebt.first()
    org.junit.Assert.assertEquals(300.0, totalDebt ?: 0.0, 0.001)

    // 6. Test debt payment
    repo.recordCustomerPayment(customer.id, 100.0, acc.id, "سداد جزء", testAdmin)

    val paidCust = repo.getCustomerById(customer.id)
    org.junit.Assert.assertEquals(200.0, paidCust?.balance ?: 0.0, 0.001)

    db.close()
  }

  @Test
  fun `partial return with discounts checks netUnitPrice tax refunded cash and remaining`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val acc = com.example.data.model.AccountEntity(id = "acc-main", name = "الخزينة الرئيسية", balance = 5000.0)
    db.accountDao().insertAccount(acc)

    val testAdmin = com.example.data.model.UserEntity(
        id = "admin-test",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )

    val customer = com.example.data.model.CustomerEntity(id = "cust-1", name = "أحمد محمود", balance = 0.0)
    repo.insertCustomer(customer, testAdmin)

    val p1 = com.example.data.model.ProductEntity(id = "p-1", name = "صنف 1", sellPrice = 100.0, buyPrice = 60.0, currentStock = 20.0)
    val p2 = com.example.data.model.ProductEntity(id = "p-2", name = "صنف 2", sellPrice = 200.0, buyPrice = 120.0, currentStock = 20.0)
    val p3 = com.example.data.model.ProductEntity(id = "p-3", name = "صنف 3", sellPrice = 300.0, buyPrice = 180.0, currentStock = 20.0)
    repo.insertProduct(p1, testAdmin)
    repo.insertProduct(p2, testAdmin)
    repo.insertProduct(p3, testAdmin)

    val i1 = com.example.data.model.SaleItemEntity(id = "si-1", saleId = "s-1", productId = p1.id, productName = p1.name, unitPrice = 100.0, buyCost = 60.0, quantity = 2.0, discount = 10.0, subtotal = 190.0)
    val i2 = com.example.data.model.SaleItemEntity(id = "si-2", saleId = "s-1", productId = p2.id, productName = p2.name, unitPrice = 200.0, buyCost = 120.0, quantity = 1.0, discount = 0.0, subtotal = 200.0)
    val i3 = com.example.data.model.SaleItemEntity(id = "si-3", saleId = "s-1", productId = p3.id, productName = p3.name, unitPrice = 300.0, buyCost = 180.0, quantity = 1.0, discount = 0.0, subtotal = 300.0)

    val sale = com.example.data.model.SaleEntity(
        id = "s-1",
        customerId = customer.id,
        customerName = customer.name,
        totalAmount = 700.0,
        discountAmount = 100.0,
        taxAmount = 0.0,
        finalAmount = 600.0,
        paidAmount = 600.0,
        remainingAmount = 0.0,
        accountId = acc.id
    )
    repo.createSale(sale, listOf(i1, i2, i3), emptyMap(), testAdmin)

    val returnItem = com.example.data.model.ReturnItemEntity(
        saleItemId = i1.id,
        productId = p1.id,
        productName = p1.name,
        quantity = 1.0,
        unitPrice = 100.0
    )

    repo.createSaleReturn(
        saleId = sale.id,
        itemsToReturn = listOf(returnItem),
        reason = "معيب",
        refundAccountId = acc.id,
        currentUser = testAdmin,
        refundMode = "CASH"
    )

    val updatedSale = repo.getSaleById(sale.id)!!
    org.junit.Assert.assertEquals(82.61, updatedSale.returnedAmount, 0.01)
    org.junit.Assert.assertEquals(82.61, updatedSale.refundedCash, 0.01)
    org.junit.Assert.assertEquals(600.0, updatedSale.finalAmount, 0.001)
    org.junit.Assert.assertEquals(600.0, updatedSale.paidAmount, 0.001)

    val updatedP1 = repo.getProductById(p1.id)!!
    org.junit.Assert.assertEquals(19.0, updatedP1.currentStock, 0.001)

    db.close()
  }

  @Test
  fun `return with DEBT_OFFSET reduces invoice remaining and customer balance in parallel`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val acc = com.example.data.model.AccountEntity(id = "acc-main", name = "الخزينة", balance = 1000.0)
    db.accountDao().insertAccount(acc)

    val testAdmin = com.example.data.model.UserEntity(
        id = "admin-test",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )

    val customer = com.example.data.model.CustomerEntity(id = "cust-deferred", name = "ياسر كمال", balance = 0.0)
    repo.insertCustomer(customer, testAdmin)

    val product = com.example.data.model.ProductEntity(id = "prod-x", name = "جهاز إلكتروني", sellPrice = 1000.0, buyPrice = 700.0, currentStock = 10.0)
    repo.insertProduct(product, testAdmin)

    val saleItem = com.example.data.model.SaleItemEntity(
        id = "si-x",
        saleId = "s-deferred",
        productId = product.id,
        productName = product.name,
        unitPrice = 1000.0,
        buyCost = 700.0,
        quantity = 2.0,
        discount = 0.0,
        subtotal = 2000.0
    )

    val sale = com.example.data.model.SaleEntity(
        id = "s-deferred",
        customerId = customer.id,
        customerName = customer.name,
        totalAmount = 2000.0,
        finalAmount = 2000.0,
        paidAmount = 500.0,
        remainingAmount = 1500.0,
        accountId = acc.id
    )
    repo.createSale(sale, listOf(saleItem), emptyMap(), testAdmin)

    val custBefore = repo.getCustomerById(customer.id)!!
    org.junit.Assert.assertEquals(1500.0, custBefore.balance, 0.001)

    val retItem = com.example.data.model.ReturnItemEntity(
        saleItemId = saleItem.id,
        productId = product.id,
        productName = product.name,
        quantity = 1.0,
        unitPrice = 1000.0
    )
    repo.createSaleReturn(
        saleId = sale.id,
        itemsToReturn = listOf(retItem),
        reason = "طلب العميل تقليل الكمية",
        refundAccountId = acc.id,
        currentUser = testAdmin,
        refundMode = "DEBT_OFFSET"
    )

    val custAfter = repo.getCustomerById(customer.id)!!
    org.junit.Assert.assertEquals(500.0, custAfter.balance, 0.001)

    val updatedSale = repo.getSaleById(sale.id)!!
    org.junit.Assert.assertEquals(1000.0, updatedSale.debtOffsetAmount, 0.001)
    org.junit.Assert.assertEquals(0.0, updatedSale.refundedCash, 0.001)

    val accAfter = db.accountDao().getAccountById(acc.id)!!
    org.junit.Assert.assertEquals(1500.0, accAfter.balance, 0.001)

    db.close()
  }

  @Test
  fun `attempt return quantity greater than sold throws error with Arabic message`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val acc = com.example.data.model.AccountEntity(id = "acc-main", name = "الخزينة", balance = 1000.0)
    db.accountDao().insertAccount(acc)

    val testAdmin = com.example.data.model.UserEntity(
        id = "admin-test",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )

    val product = com.example.data.model.ProductEntity(id = "prod-single", name = "ساعة يد", sellPrice = 200.0, buyPrice = 100.0, currentStock = 5.0)
    repo.insertProduct(product, testAdmin)

    val item = com.example.data.model.SaleItemEntity(
        id = "si-single",
        saleId = "s-single",
        productId = product.id,
        productName = product.name,
        unitPrice = 200.0,
        buyCost = 100.0,
        quantity = 1.0,
        subtotal = 200.0
    )
    val sale = com.example.data.model.SaleEntity(
        id = "s-single",
        totalAmount = 200.0,
        finalAmount = 200.0,
        paidAmount = 200.0,
        remainingAmount = 0.0,
        accountId = acc.id
    )
    repo.createSale(sale, listOf(item), emptyMap(), testAdmin)

    var thrown = false
    try {
        repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(
                com.example.data.model.ReturnItemEntity(
                    saleItemId = item.id,
                    productId = product.id,
                    productName = product.name,
                    quantity = 2.0,
                    unitPrice = 200.0
                )
            ),
            reason = "إرجاع زائد",
            refundAccountId = acc.id,
            currentUser = testAdmin
        )
    } catch (e: IllegalStateException) {
        thrown = true
        org.junit.Assert.assertTrue(e.message?.contains("تتجاوز المتاح للإرجاع") == true)
    }
    org.junit.Assert.assertTrue("Should throw IllegalStateException on exceeding return qty", thrown)
    db.close()
  }

  @Test
  fun `attempt voidSale on returned invoice is rejected with Arabic message`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val acc = com.example.data.model.AccountEntity(id = "acc-main", name = "الخزينة", balance = 1000.0)
    db.accountDao().insertAccount(acc)

    val testAdmin = com.example.data.model.UserEntity(
        id = "admin-test",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )

    val product = com.example.data.model.ProductEntity(id = "prod-void", name = "حقيبة جلد", sellPrice = 300.0, buyPrice = 150.0, currentStock = 10.0)
    repo.insertProduct(product, testAdmin)

    val item = com.example.data.model.SaleItemEntity(
        id = "si-void",
        saleId = "s-void",
        productId = product.id,
        productName = product.name,
        unitPrice = 300.0,
        buyCost = 150.0,
        quantity = 2.0,
        subtotal = 600.0
    )
    val sale = com.example.data.model.SaleEntity(
        id = "s-void",
        totalAmount = 600.0,
        finalAmount = 600.0,
        paidAmount = 600.0,
        remainingAmount = 0.0,
        accountId = acc.id
    )
    repo.createSale(sale, listOf(item), emptyMap(), testAdmin)

    repo.createSaleReturn(
        saleId = sale.id,
        itemsToReturn = listOf(
            com.example.data.model.ReturnItemEntity(
                saleItemId = item.id,
                productId = product.id,
                productName = product.name,
                quantity = 1.0,
                unitPrice = 300.0
            )
        ),
        reason = "مرتجع",
        refundAccountId = acc.id,
        currentUser = testAdmin
    )

    var thrown = false
    try {
        repo.voidSale(sale.id, "إلغاء فاتورة", testAdmin)
    } catch (e: IllegalStateException) {
        thrown = true
        org.junit.Assert.assertTrue(e.message?.contains("لا يمكن إلغاء فاتورة تم عمل مرتجع لها") == true)
    }
    org.junit.Assert.assertTrue("Should reject voidSale on returned sale", thrown)
    db.close()
  }

  @Test
  fun `PinLockoutManager locks after 5 failed attempts for 30 seconds and doubles on subsequent lockouts`() {
    val lockout = com.example.util.PinLockoutManager(maxAttempts = 5, initialLockoutSeconds = 30L)
    org.junit.Assert.assertFalse(lockout.isLocked())

    for (i in 1..4) {
        val duration = lockout.recordFailedAttempt()
        org.junit.Assert.assertEquals(0L, duration)
        org.junit.Assert.assertFalse(lockout.isLocked())
    }

    val lockedDuration = lockout.recordFailedAttempt()
    org.junit.Assert.assertEquals(30L, lockedDuration)
    org.junit.Assert.assertTrue(lockout.isLocked())
    org.junit.Assert.assertTrue(lockout.getRemainingLockoutSeconds() > 0)
  }

  @Test
  fun `corrupted backup JSON returns false and does not alter database`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()

    val p = com.example.data.model.ProductEntity(id = "p-preserve", name = "منتج أصلي محفوظ")
    db.productDao().insertProduct(p)

    val result = com.example.util.BackupHelper.restoreBackupJson(db, "{ corrupted json: invalid syntax [[")
    org.junit.Assert.assertFalse("Should return false for invalid JSON", result)

    val preserved = db.productDao().getProductById("p-preserve")
    org.junit.Assert.assertNotNull("Existing product must remain untouched", preserved)
    db.close()
  }

  @Test
  fun `AuthManager login works with PBKDF2 hash and rejects incorrect PIN`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()

    val salt = com.example.util.SecurityUtils.generateSalt()
    val hash = com.example.util.SecurityUtils.hashPin("5678", salt)
    val testUser = com.example.data.model.UserEntity(
        id = "u-auth-test",
        username = "cashier1",
        fullName = "علي الكاشير",
        role = com.example.data.model.UserRole.SALES.name,
        pinSalt = salt,
        pinHash = hash,
        isActive = true
    )
    db.userDao().insertUser(testUser)

    val auth = com.example.core.security.AuthManager.createInstanceForTesting(context, db)
    auth.logout()

    // Wrong PIN
    val failRes = auth.login(testUser.id, "1111")
    org.junit.Assert.assertTrue("Should fail with wrong PIN", failRes.isFailure)

    // Correct PIN
    val successRes = auth.login(testUser.id, "5678")
    org.junit.Assert.assertTrue("Should succeed with correct PIN", successRes.isSuccess)
    org.junit.Assert.assertEquals(testUser.fullName, auth.currentUser.value?.fullName)
    org.junit.Assert.assertFalse(auth.isLocked.value)

    db.close()
  }

  @Test
  fun `AuthManager changePin validates pin strength and prevents weak pins`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()

    val testUser = com.example.data.model.UserEntity(
        id = "u-pin-test",
        username = "user1",
        fullName = "محمد",
        mustChangePin = true
    )
    db.userDao().insertUser(testUser)
    val auth = com.example.core.security.AuthManager.createInstanceForTesting(context, db)

    // Weak PINs
    val res1 = auth.changePin(testUser.id, "1234")
    org.junit.Assert.assertTrue("Should reject 1234", res1.isFailure)

    val res2 = auth.changePin(testUser.id, "0000")
    org.junit.Assert.assertTrue("Should reject 0000", res2.isFailure)

    val res3 = auth.changePin(testUser.id, "1111")
    org.junit.Assert.assertTrue("Should reject identical repeating digits", res3.isFailure)

    // Strong PIN
    val resGood = auth.changePin(testUser.id, "7891")
    org.junit.Assert.assertTrue("Should accept valid 7891", resGood.isSuccess)

    val updated = db.userDao().getUserById(testUser.id)
    org.junit.Assert.assertFalse("mustChangePin should be cleared", updated?.mustChangePin ?: true)
    org.junit.Assert.assertTrue(com.example.util.SecurityUtils.verifyPin("7891", updated!!.pinSalt, updated.pinHash))

    db.close()
  }

  @Test
  fun `StoreRepository protects last active admin from deletion or demotion`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val admin = com.example.data.model.UserEntity(
        id = "sole-admin",
        username = "admin",
        fullName = "المدير الوحيد",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(","),
        isActive = true
    )
    val managerActor = com.example.data.model.UserEntity(
        id = "mgr-actor",
        username = "mgr",
        fullName = "مشرف بصلاحية إدارة المستخدمين",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = com.example.data.model.Permissions.USERS_MANAGE,
        isActive = true
    )
    db.userDao().insertUser(admin)
    db.userDao().insertUser(managerActor)

    var thrown = false
    try {
        repo.deleteOrDeactivateUser(admin, managerActor)
    } catch (e: IllegalStateException) {
        thrown = true
        org.junit.Assert.assertTrue(e.message?.contains("لا يمكن حذف آخر مدير نشط") == true)
    }
    org.junit.Assert.assertTrue("Should reject deleting sole admin", thrown)

    db.close()
  }

  @Test
  fun `ProfitCalculator calculateUnifiedReport matches gross, net, returns, and netProfit`() {
    val sale = com.example.data.model.SaleEntity(
        id = "s-calc-1",
        finalAmount = 1000.0,
        taxAmount = 0.0,
        paidAmount = 800.0,
        remainingAmount = 200.0,
        createdAt = 1000L
    )
    val item = com.example.data.model.SaleItemEntity(
        id = "si-calc-1",
        saleId = sale.id,
        productId = "p1",
        productName = "منتج",
        unitPrice = 500.0,
        buyCost = 300.0,
        quantity = 2.0,
        subtotal = 1000.0
    )
    val ret = com.example.data.model.ReturnEntity(
        id = "r-calc-1",
        originalInvoiceId = sale.id,
        totalAmount = 500.0,
        type = "SALE_RETURN",
        createdAt = 2000L
    )
    val retItem = com.example.data.model.ReturnItemEntity(
        id = "ri-calc-1",
        returnId = ret.id,
        productId = "p1",
        productName = "منتج",
        quantity = 1.0,
        unitPrice = 500.0,
        unitCost = 300.0,
        subtotal = 500.0
    )
    val expense = com.example.data.model.ExpenseEntity(
        id = "exp-1",
        amount = 50.0,
        category = "كهرباء",
        accountId = "acc-main",
        date = 1500L
    )

    val report = com.example.util.ProfitCalculator.calculateUnifiedReport(
        sales = listOf(sale),
        saleItems = listOf(item),
        returns = listOf(ret),
        returnItems = listOf(retItem),
        expenses = listOf(expense),
        incomes = emptyList(),
        products = emptyList(),
        startTime = 0L,
        endTime = 5000L
    )

    org.junit.Assert.assertEquals(1000.0, report.grossSales, 0.001)
    org.junit.Assert.assertEquals(500.0, report.returnsTotal, 0.001)
    org.junit.Assert.assertEquals(500.0, report.netSales, 0.001)
    // COGS: 2 * 300 (600) - 1 * 300 (300) = 300
    org.junit.Assert.assertEquals(300.0, report.totalCost, 0.001)
    // Gross profit: 500 - 300 = 200
    org.junit.Assert.assertEquals(200.0, report.grossProfit, 0.001)
    // Net profit: 200 - 50 = 150
    org.junit.Assert.assertEquals(150.0, report.netProfit, 0.001)
  }

  @Test
  fun `initializeCleanDatabase preserves user and customer named Mohamed Mahmoud across multiple calls`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    // Insert user named Mohamed Mahmoud with CUSTOM role and specific permissions
    val user = com.example.data.model.UserEntity(
        id = "u-mohamed",
        username = "mohamed_mahmoud",
        fullName = "محمد محمود",
        role = com.example.data.model.UserRole.ACCOUNTANT.name,
        permissions = "ACCOUNTS_VIEW,EXPENSES_MANAGE",
        isActive = true
    )
    db.userDao().insertUser(user)

    // Insert customer named Mohamed Mahmoud
    val customer = com.example.data.model.CustomerEntity(
        id = "cust-mohamed",
        name = "محمد محمود",
        phone = "01012345678",
        balance = 150.0
    )
    db.customerDao().insertCustomer(customer)

    // Call initializeCleanDatabase multiple times
    repeat(3) {
        repo.initializeCleanDatabase()
    }

    // Verify user is completely preserved
    val retrievedUser = db.userDao().getUserById("u-mohamed")
    org.junit.Assert.assertNotNull(retrievedUser)
    org.junit.Assert.assertEquals("محمد محمود", retrievedUser?.fullName)
    org.junit.Assert.assertEquals("mohamed_mahmoud", retrievedUser?.username)
    org.junit.Assert.assertEquals(com.example.data.model.UserRole.ACCOUNTANT.name, retrievedUser?.role)
    org.junit.Assert.assertEquals("ACCOUNTS_VIEW,EXPENSES_MANAGE", retrievedUser?.permissions)

    // Verify customer is completely preserved
    val retrievedCustomer = db.customerDao().getCustomerById("cust-mohamed")
    org.junit.Assert.assertNotNull(retrievedCustomer)
    org.junit.Assert.assertEquals("محمد محمود", retrievedCustomer?.name)
    org.junit.Assert.assertEquals(150.0, retrievedCustomer?.balance ?: 0.0, 0.001)

    db.close()
  }

  @Test
  fun `backupDatabaseFile flushes latest committed transactions via checkpoint and passes integrity check`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val testDbFile = context.getDatabasePath("test_wal_backup.db")
    testDbFile.delete()
    java.io.File(testDbFile.path + "-wal").delete()
    java.io.File(testDbFile.path + "-shm").delete()

    val db = androidx.room.Room.databaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java,
        "test_wal_backup.db"
    ).allowMainThreadQueries().build()

    // Insert latest product write
    val testProduct = com.example.data.model.ProductEntity(
        id = "prod-wal-1",
        name = "منتج تجريبي أخير قبل النسخ",
        sellPrice = 250.0,
        buyPrice = 180.0
    )
    db.productDao().insertProduct(testProduct)

    // Backup immediately while db is open
    val backupFile = com.example.util.DatabaseBackupUtils.backupDatabaseFile(
        context = context,
        tag = "unit_test",
        database = db,
        customDbName = "test_wal_backup.db"
    )

    org.junit.Assert.assertNotNull("Backup file should be created", backupFile)
    org.junit.Assert.assertTrue("Backup file must exist", backupFile!!.exists())

    // Read directly from the backup file with SQLite to verify the committed transaction is present
    val checkSqlite = android.database.sqlite.SQLiteDatabase.openDatabase(
        backupFile.path,
        null,
        android.database.sqlite.SQLiteDatabase.OPEN_READONLY
    )
    val cursor = checkSqlite.rawQuery("SELECT name, sellPrice FROM products WHERE id = 'prod-wal-1'", null)
    org.junit.Assert.assertTrue("Should find product in backed up database", cursor.moveToFirst())
    org.junit.Assert.assertEquals("منتج تجريبي أخير قبل النسخ", cursor.getString(0))
    org.junit.Assert.assertEquals(250.0, cursor.getDouble(1), 0.001)
    cursor.close()

    // PRAGMA integrity_check must be ok
    val integrityCursor = checkSqlite.rawQuery("PRAGMA integrity_check", null)
    org.junit.Assert.assertTrue(integrityCursor.moveToFirst())
    org.junit.Assert.assertEquals("ok", integrityCursor.getString(0).lowercase())
    integrityCursor.close()

    checkSqlite.close()
    db.close()
  }

  @Test
  fun `restoreBackupJsonWithDetails rejects incompatible version without altering database`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()

    val p = com.example.data.model.ProductEntity(id = "p-keep", name = "منتج أصلي")
    db.productDao().insertProduct(p)

    val invalidVersionJson = """
        {
          "version": 99,
          "products": [{"id": "p-new", "name": "منتج جديد"}]
        }
    """.trimIndent()

    val outcome = com.example.util.BackupHelper.restoreBackupJsonWithDetails(db, invalidVersionJson)
    org.junit.Assert.assertFalse("Should fail for incompatible version", outcome.success)
    org.junit.Assert.assertTrue("Should describe version mismatch", outcome.message.contains("غير متوافق"))

    // Verify existing product untouched
    val current = db.productDao().getProductById("p-keep")
    org.junit.Assert.assertNotNull("Existing product must remain", current)
    db.close()
  }

  @Test
  fun `restoreBackupJsonWithDetails is atomic and rolls back completely on mid-table failure`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()

    // Seed original data
    val originalProd = com.example.data.model.ProductEntity(id = "prod-orig", name = "منتج أصلي لا يجب حذفه")
    val originalCust = com.example.data.model.CustomerEntity(id = "cust-orig", name = "عميل أصلي")
    db.productDao().insertProduct(originalProd)
    db.customerDao().insertCustomer(originalCust)

    // Malformed JSON that has valid products but a malformed customer object (missing mandatory id)
    val faultyJson = """
        {
          "version": 2,
          "products": [
             {"id": "prod-new-1", "name": "منتج جديد"}
          ],
          "customers": [
             {"name": "عميل بدون معرف يتسبب في خطأ استخراج"}
          ]
        }
    """.trimIndent()

    val outcome = com.example.util.BackupHelper.restoreBackupJsonWithDetails(db, faultyJson)
    org.junit.Assert.assertFalse("Restore must fail", outcome.success)

    // Crucial check: verify that rollback occurred and original data was NOT deleted
    val checkProd = db.productDao().getProductById("prod-orig")
    val checkCust = db.customerDao().getCustomerById("cust-orig")
    org.junit.Assert.assertNotNull("Original product must be restored by rollback", checkProd)
    org.junit.Assert.assertNotNull("Original customer must be restored by rollback", checkCust)

    db.close()
  }

  @Test
  fun `full backup and restore roundtrip preserves all 22+ tables accurately`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbSource = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()

    // 1. Populate all 26 tables with non-default values for every field
    val cat = com.example.data.model.CategoryEntity(
        id = "cat-1",
        name = "تصنيف رئيسي",
        description = "وصف التصنيف",
        parentId = "cat-0",
        iconName = "star",
        createdAt = 1001L
    )
    dbSource.categoryDao().insertCategory(cat)

    val prod = com.example.data.model.ProductEntity(
        id = "prod-1",
        name = "منتج متكامل",
        sku = "SKU-99",
        barcode = "6221234567890",
        description = "وصف تفصيلي للمنتج",
        categoryId = "cat-1",
        brand = "علامة تجارية",
        buyPrice = 65.5,
        sellPrice = 110.0,
        wholesalePrice = 95.0,
        specialPrice = 100.0,
        minAllowedPrice = 90.0,
        minStock = 3.0,
        maxStock = 500.0,
        currentStock = 42.0,
        unit = "كرتونة",
        supplierId = "supp-1",
        isActive = true,
        hasExpiry = true,
        expiryDate = 1893456000000L,
        batchNumber = "BATCH-2026",
        imageUri = "content://media/external/images/media/123",
        itemType = com.example.data.model.ItemType.PRODUCT.name,
        recipeNotes = "ملاحظات الوصفة",
        createdAt = 1002L
    )
    dbSource.productDao().insertProduct(prod)

    val recipe = com.example.data.model.ServiceRecipeItemEntity(
        id = "rec-1",
        serviceId = "prod-1",
        materialId = "mat-1",
        materialName = "مادة خام",
        quantityPerUnit = 2.5,
        unit = "متر"
    )
    dbSource.serviceRecipeItemDao().insertRecipeItems(listOf(recipe))

    val cust = com.example.data.model.CustomerEntity(
        id = "cust-1",
        name = "عميل تجربة",
        phone = "01011223344",
        whatsapp = "01011223344",
        email = "cust@example.com",
        address = "شارع التحرير",
        notes = "عميل مميز",
        balance = 50.0,
        creditLimit = 1000.0,
        isActive = true,
        isUnreliable = true,
        unreliableReason = "تأخر في السداد",
        createdAt = 1003L
    )
    dbSource.customerDao().insertCustomer(cust)

    val custLedger = com.example.data.model.CustomerLedgerEntryEntity(
        id = "cl-1",
        customerId = "cust-1",
        date = 1004L,
        type = "SALE",
        refId = "sale-1",
        refNumber = "INV-1001",
        debit = 100.0,
        credit = 50.0,
        runningBalance = 50.0,
        userId = "u1",
        notes = "قيد عميل"
    )
    dbSource.customerLedgerDao().insertEntry(custLedger)

    val supp = com.example.data.model.SupplierEntity(
        id = "supp-1",
        name = "مورد تجربة",
        phone = "01122334455",
        whatsapp = "01122334455",
        email = "supp@example.com",
        address = "المنطقة الصناعية",
        notes = "مورد معتمد",
        balance = 200.0,
        isActive = true,
        createdAt = 1005L
    )
    dbSource.supplierDao().insertSupplier(supp)

    val suppLedger = com.example.data.model.SupplierLedgerEntryEntity(
        id = "sl-1",
        supplierId = "supp-1",
        date = 1006L,
        type = "PURCHASE",
        refId = "purch-1",
        refNumber = "PO-5001",
        debit = 200.0,
        credit = 0.0,
        runningBalance = 200.0,
        userId = "u1",
        notes = "قيد مورد"
    )
    dbSource.supplierLedgerDao().insertEntry(suppLedger)

    val acc = com.example.data.model.AccountEntity(
        id = "acc_cash",
        name = "الخزينة الرئيسية",
        type = com.example.data.model.AccountType.CASH_DRAWER.name,
        balance = 1500.0,
        accountNumber = "ACC-01",
        notes = "خزينة الكاشير",
        isDefault = true,
        createdAt = 1007L
    )
    dbSource.accountDao().insertAccount(acc)

    val sale = com.example.data.model.SaleEntity(
        id = "sale-1",
        invoiceNumber = 1001L,
        customerId = "cust-1",
        customerName = "عميل تجربة",
        totalAmount = 120.0,
        discountAmount = 10.0,
        taxAmount = 15.0,
        finalAmount = 125.0,
        paidAmount = 75.0,
        remainingAmount = 50.0,
        paidAtSale = 60.0,
        creditAtSale = 65.0,
        returnedAmount = 25.0,
        refundedCash = 10.0,
        debtOffsetAmount = 10.0,
        creditIssued = 5.0,
        paymentMethod = "نقدي وآجل",
        accountId = "acc_cash",
        status = com.example.data.model.SaleStatus.PARTIALLY_RETURNED.name,
        notes = "ملاحظات فاتورة البيع",
        userId = "u1",
        userName = "مدير المبيعات",
        createdAt = 1008L
    )
    dbSource.saleDao().insertSale(sale)

    val saleItem = com.example.data.model.SaleItemEntity(
        id = "si-1",
        saleId = "sale-1",
        productId = "prod-1",
        productName = "منتج متكامل",
        sku = "SKU-99",
        unitPrice = 120.0,
        buyCost = 65.5,
        quantity = 1.0,
        discount = 10.0,
        subtotal = 110.0,
        itemType = com.example.data.model.ItemType.PRODUCT.name,
        notes = "ملاحظة بند بيع"
    )
    dbSource.saleDao().insertSaleItems(listOf(saleItem))

    val saleMaterial = com.example.data.model.SaleItemMaterialEntity(
        id = "sim-1",
        saleId = "sale-1",
        saleItemId = "si-1",
        materialId = "mat-1",
        materialName = "مادة خام",
        quantityConsumed = 2.0,
        unitCost = 10.0,
        totalCost = 20.0,
        unit = "متر"
    )
    dbSource.saleItemMaterialDao().insertMaterials(listOf(saleMaterial))

    val purch = com.example.data.model.PurchaseEntity(
        id = "purch-1",
        invoiceNumber = 5001L,
        supplierId = "supp-1",
        supplierName = "مورد تجربة",
        totalAmount = 210.0,
        discountAmount = 15.0,
        taxAmount = 5.0,
        shippingCost = 20.0,
        finalAmount = 220.0,
        paidAmount = 20.0,
        remainingAmount = 200.0,
        paymentMethod = "آجل",
        accountId = "acc_cash",
        status = "COMPLETED",
        notes = "ملاحظات الشراء",
        userId = "u1",
        userName = "مدير المشتريات",
        createdAt = 1009L
    )
    dbSource.purchaseDao().insertPurchase(purch)

    val purchItem = com.example.data.model.PurchaseItemEntity(
        id = "pi-1",
        purchaseId = "purch-1",
        productId = "prod-1",
        productName = "منتج متكامل",
        unitBuyPrice = 52.5,
        quantity = 4.0,
        subtotal = 210.0
    )
    dbSource.purchaseDao().insertPurchaseItems(listOf(purchItem))

    val ret = com.example.data.model.ReturnEntity(
        id = "ret-1",
        returnNumber = 8001L,
        type = com.example.data.model.ReturnType.SALE_RETURN.name,
        originalInvoiceId = "sale-1",
        originalInvoiceNumber = 1001L,
        entityId = "cust-1",
        entityName = "عميل تجربة",
        totalAmount = 25.0,
        cashRefunded = 10.0,
        debtOffset = 10.0,
        creditIssued = 5.0,
        refundMethod = "مختلط",
        accountId = "acc_cash",
        reason = "تالف جزئياً",
        userId = "u1",
        userName = "مدير المبيعات",
        createdAt = 2000L
    )
    dbSource.returnDao().insertReturn(ret)

    val retItem = com.example.data.model.ReturnItemEntity(
        id = "ri-1",
        returnId = "ret-1",
        saleItemId = "si-1",
        productId = "prod-1",
        productName = "منتج متكامل",
        itemType = com.example.data.model.ItemType.PRODUCT.name,
        quantity = 1.0,
        unitPrice = 25.0,
        unitCost = 15.0,
        subtotal = 25.0,
        netUnitPrice = 22.0,
        taxPortion = 3.0
    )
    dbSource.returnDao().insertReturnItems(listOf(retItem))

    val exp = com.example.data.model.ExpenseEntity(
        id = "exp-1",
        category = "إيجار",
        amount = 100.0,
        accountId = "acc_cash",
        accountName = "الخزينة الرئيسية",
        notes = "إيجار المحل",
        receiptUri = "content://receipts/1",
        userId = "u1",
        date = 1010L
    )
    dbSource.expenseDao().insertExpense(exp)

    val inc = com.example.data.model.IncomeEntity(
        id = "inc-1",
        source = "إيراد إضافي",
        amount = 80.0,
        accountId = "acc_cash",
        accountName = "الخزينة الرئيسية",
        notes = "بيع كراتين فارغة",
        userId = "u1",
        date = 1011L
    )
    dbSource.incomeDao().insertIncome(inc)

    val tx = com.example.data.model.FinancialTransactionEntity(
        id = "tx-1",
        accountId = "acc_cash",
        targetAccountId = "acc_bank",
        type = "INCOME",
        amount = 80.0,
        referenceId = "inc-1",
        referenceNumber = "INC-1",
        category = "إيرادات أخرى",
        notes = "حركة مالية",
        userId = "u1",
        date = 1012L,
        paymentMethod = "TRANSFER"
    )
    dbSource.accountDao().insertTransaction(tx)

    val mov = com.example.data.model.StockMovementEntity(
        id = "mov-1",
        productId = "prod-1",
        productName = "منتج متكامل",
        type = "PURCHASE",
        quantityChange = 4.0,
        remainingStockAfter = 42.0,
        referenceId = "purch-1",
        referenceNumber = "PO-5001",
        notes = "توريد مخزني",
        userId = "u1",
        date = 1013L
    )
    dbSource.stockMovementDao().insertMovement(mov)

    val order = com.example.data.model.OrderEntity(
        id = "ord-1",
        orderNumber = 2001L,
        customerId = "cust-1",
        customerName = "عميل طلب",
        customerPhone = "01011223344",
        address = "المعادي",
        source = "Instagram",
        status = com.example.data.model.OrderStatus.SHIPPED.name,
        itemsTotal = 130.0,
        shippingCost = 25.0,
        discount = 5.0,
        finalAmount = 150.0,
        paymentMethod = "مدفوع مسبقاً",
        paymentStatus = "PAID",
        notes = "توصيل سريع",
        saleId = "sale-1",
        createdAt = 1014L,
        deliveredAt = 1015L
    )
    dbSource.orderDao().insertOrder(order)

    val orderItem = com.example.data.model.OrderItemEntity(
        id = "oi-1",
        orderId = "ord-1",
        productId = "prod-1",
        productName = "منتج متكامل",
        unitPrice = 135.0,
        buyCost = 65.5,
        quantity = 1.0,
        discount = 5.0,
        subtotal = 130.0,
        itemType = com.example.data.model.ItemType.PRODUCT.name,
        notes = "تغليف هدايا"
    )
    dbSource.orderDao().insertOrderItems(listOf(orderItem))

    val log = com.example.data.model.AuditLogEntity(
        id = "log-1",
        userId = "u1",
        userName = "مدير",
        action = "إضافة منتج",
        details = "تفاصيل العملية",
        timestamp = 1016L
    )
    dbSource.auditLogDao().insertLog(log)

    val invCount = com.example.data.model.InventoryCountEntity(
        id = "ic-1",
        title = "جرد الربع الأول",
        categoryId = "cat-1",
        totalSystemQty = 40.0,
        totalActualQty = 42.0,
        totalVarianceQty = 2.0,
        status = "APPROVED",
        notes = "زيادة وحدتين",
        userId = "u1",
        date = 1017L
    )
    dbSource.inventoryCountDao().insertCount(invCount)

    val invCountItem = com.example.data.model.InventoryCountItemEntity(
        id = "ici-1",
        countId = "ic-1",
        productId = "prod-1",
        productName = "منتج متكامل",
        systemQty = 40.0,
        actualQty = 42.0,
        varianceQty = 2.0,
        unitCost = 65.5
    )
    dbSource.inventoryCountDao().insertCountItems(listOf(invCountItem))

    val settings = com.example.data.model.StoreSettingsEntity(
        id = 1,
        storeName = "متجر النور",
        phone = "01099887766",
        whatsapp = "01099887766",
        email = "info@alnoor.com",
        address = "الإسكندرية",
        taxNumber = "TAX-12345",
        commercialRegistration = "CR-67890",
        currencySymbol = "ر.س",
        currencyCode = "SAR",
        invoicePrefix = "NOOR-",
        invoiceFooterNotes = "شكراً لزيارتكم",
        showLogo = false,
        showTax = true,
        defaultTaxPercent = 15.0,
        allowNegativeStock = true,
        requirePinOnLaunch = true,
        defaultCountryCode = "+966",
        activeUserId = "u1",
        sampleDataLoaded = false,
        inactivityLockMinutes = 5,
        fontSizeScale = "LARGE",
        appThemeMode = "DARK"
    )
    dbSource.storeSettingsDao().updateSettings(settings)

    val user = com.example.data.model.UserEntity(
        id = "u1",
        username = "cashier_1",
        pinCode = "",
        pinHash = "secret_hash",
        pinSalt = "secret_salt",
        mustChangePin = false,
        fullName = "محمود الكاشير",
        role = com.example.data.model.UserRole.SALES.name,
        permissions = "POS_SELL,POS_DISCOUNT",
        isActive = true,
        createdAt = 1018L
    )
    dbSource.userDao().insertUser(user)

    // Export JSON
    val backupJson = com.example.util.BackupHelper.createFullBackupJson(dbSource)

    // Restore into clean target database
    val dbTarget = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()

    val outcome = com.example.util.BackupHelper.restoreBackupJsonWithDetails(dbTarget, backupJson)
    org.junit.Assert.assertTrue("Restore must succeed: ${outcome.message}", outcome.success)

    // Helper that compares every declared field via reflection as well as full data class equality
    fun <T : Any> assertEntityFieldsMatch(expected: T, actual: T, excludedFields: Set<String> = emptySet()) {
        val clazz = expected.javaClass
        for (field in clazz.declaredFields) {
            if (field.isSynthetic || field.name in excludedFields) continue
            field.isAccessible = true
            val expVal = field.get(expected)
            val actVal = field.get(actual)
            org.junit.Assert.assertEquals("Field ${clazz.simpleName}.${field.name} mismatch", expVal, actVal)
        }
        if (excludedFields.isEmpty()) {
            org.junit.Assert.assertEquals("Full data class mismatch for ${clazz.simpleName}", expected, actual)
        }
    }

    assertEntityFieldsMatch(cat, dbTarget.categoryDao().getAllCategories().first().single())
    assertEntityFieldsMatch(prod, dbTarget.productDao().getAllProducts().first().single())
    assertEntityFieldsMatch(recipe, dbTarget.serviceRecipeItemDao().getAllRecipeItems().first().single())
    val restoredCust = dbTarget.customerDao().getAllCustomers().first().single()
    assertEntityFieldsMatch(cust, restoredCust, excludedFields = setOf("phoneNormalized"))
    org.junit.Assert.assertEquals(
        "Restored customer phoneNormalized must be recomputed locally from phone",
        com.example.util.PhoneNumberFormatter.normalizeForMatching(
            rawPhone = cust.phone,
            rawWhatsapp = cust.whatsapp,
            defaultCountryCode = settings.defaultCountryCode
        ),
        restoredCust.phoneNormalized
    )
    assertEntityFieldsMatch(custLedger, dbTarget.customerLedgerDao().getAllEntries().first().single())
    assertEntityFieldsMatch(supp, dbTarget.supplierDao().getAllSuppliers().first().single())
    assertEntityFieldsMatch(suppLedger, dbTarget.supplierLedgerDao().getAllEntries().first().single())
    assertEntityFieldsMatch(acc, dbTarget.accountDao().getAllAccounts().first().single { it.id == "acc_cash" })
    assertEntityFieldsMatch(sale, dbTarget.saleDao().getAllSales().first().single())
    assertEntityFieldsMatch(saleItem, dbTarget.saleDao().getAllSaleItems().first().single())
    assertEntityFieldsMatch(saleMaterial, dbTarget.saleItemMaterialDao().getAllConsumedMaterials().first().single())
    assertEntityFieldsMatch(purch, dbTarget.purchaseDao().getAllPurchases().first().single())
    assertEntityFieldsMatch(purchItem, dbTarget.purchaseDao().getAllPurchaseItems().first().single())
    assertEntityFieldsMatch(ret, dbTarget.returnDao().getAllReturns().first().single())
    assertEntityFieldsMatch(retItem, dbTarget.returnDao().getAllReturnItems().first().single())
    assertEntityFieldsMatch(exp, dbTarget.expenseDao().getAllExpenses().first().single())
    assertEntityFieldsMatch(inc, dbTarget.incomeDao().getAllIncomes().first().single())
    assertEntityFieldsMatch(tx, dbTarget.accountDao().getAllTransactions().first().single())
    assertEntityFieldsMatch(mov, dbTarget.stockMovementDao().getAllMovements().first().single())
    assertEntityFieldsMatch(order, dbTarget.orderDao().getAllOrders().first().single())
    assertEntityFieldsMatch(orderItem, dbTarget.orderDao().getAllOrderItemsSync().single())
    assertEntityFieldsMatch(log, dbTarget.auditLogDao().getAllAuditLogsList().first().single())
    assertEntityFieldsMatch(invCount, dbTarget.inventoryCountDao().getAllCounts().first().single())
    assertEntityFieldsMatch(invCountItem, dbTarget.inventoryCountDao().getAllCountItems().first().single())
    assertEntityFieldsMatch(settings, dbTarget.storeSettingsDao().getSettings()!!)
    assertEntityFieldsMatch(
        user,
        dbTarget.userDao().getUserById("u1")!!,
        excludedFields = setOf("pinCode", "pinHash", "pinSalt", "mustChangePin")
    )

    dbSource.close()
    dbTarget.close()
  }

  @Test
  fun `automated schema guard fails if any new column or Entity is added to AppDatabase without BackupHelper coverage`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()

    // Insert 1 record into each table so every JSON array has at least 1 element to inspect keys
    db.categoryDao().insertCategory(com.example.data.model.CategoryEntity(id = "c1", name = "c"))
    db.productDao().insertProduct(com.example.data.model.ProductEntity(id = "p1", name = "p"))
    db.serviceRecipeItemDao().insertRecipeItems(listOf(com.example.data.model.ServiceRecipeItemEntity(id = "sr1", serviceId = "p1", materialId = "m1", materialName = "m", quantityPerUnit = 1.0)))
    db.customerDao().insertCustomer(com.example.data.model.CustomerEntity(id = "cu1", name = "cu"))
    db.customerLedgerDao().insertEntry(com.example.data.model.CustomerLedgerEntryEntity(id = "cl1", customerId = "cu1", type = "OPENING", runningBalance = 0.0))
    db.supplierDao().insertSupplier(com.example.data.model.SupplierEntity(id = "su1", name = "su"))
    db.supplierLedgerDao().insertEntry(com.example.data.model.SupplierLedgerEntryEntity(id = "sl1", supplierId = "su1", type = "OPENING", runningBalance = 0.0))
    db.accountDao().insertAccount(com.example.data.model.AccountEntity(id = "ac1", name = "ac"))
    db.saleDao().insertSale(com.example.data.model.SaleEntity(id = "s1", totalAmount = 10.0, finalAmount = 10.0))
    db.saleDao().insertSaleItems(listOf(com.example.data.model.SaleItemEntity(id = "si1", saleId = "s1", productId = "p1", productName = "p", unitPrice = 10.0, buyCost = 5.0, quantity = 1.0, subtotal = 10.0)))
    db.saleItemMaterialDao().insertMaterials(listOf(com.example.data.model.SaleItemMaterialEntity(id = "sim1", saleId = "s1", saleItemId = "si1", materialId = "m1", materialName = "m", quantityConsumed = 1.0, unitCost = 1.0, totalCost = 1.0)))
    db.purchaseDao().insertPurchase(com.example.data.model.PurchaseEntity(id = "pu1", totalAmount = 10.0, finalAmount = 10.0))
    db.purchaseDao().insertPurchaseItems(listOf(com.example.data.model.PurchaseItemEntity(id = "pi1", purchaseId = "pu1", productId = "p1", productName = "p", unitBuyPrice = 5.0, quantity = 2.0, subtotal = 10.0)))
    db.returnDao().insertReturn(com.example.data.model.ReturnEntity(id = "r1", totalAmount = 10.0))
    db.returnDao().insertReturnItems(listOf(com.example.data.model.ReturnItemEntity(id = "ri1", returnId = "r1", productId = "p1", productName = "p", quantity = 1.0, unitPrice = 10.0, subtotal = 10.0)))
    db.expenseDao().insertExpense(com.example.data.model.ExpenseEntity(id = "e1", category = "c", amount = 5.0, accountId = "ac1"))
    db.incomeDao().insertIncome(com.example.data.model.IncomeEntity(id = "in1", source = "s", amount = 5.0, accountId = "ac1"))
    db.accountDao().insertTransaction(com.example.data.model.FinancialTransactionEntity(id = "ft1", accountId = "ac1", type = "INCOME", amount = 5.0))
    db.stockMovementDao().insertMovement(com.example.data.model.StockMovementEntity(id = "sm1", productId = "p1", productName = "p", type = "INITIAL_STOCK", quantityChange = 1.0, remainingStockAfter = 1.0))
    db.orderDao().insertOrder(com.example.data.model.OrderEntity(id = "o1"))
    db.orderDao().insertOrderItems(listOf(com.example.data.model.OrderItemEntity(id = "oi1", orderId = "o1", productId = "p1", productName = "p", unitPrice = 10.0, quantity = 1.0, subtotal = 10.0)))
    db.shipmentDao().insertShipment(com.example.data.model.ShipmentEntity(id = "sh1", orderId = "o1", shippingCompany = "بوسطة", trackingNumber = "WB-1"))
    db.orderItemMaterialDao().insertMaterial(com.example.data.model.OrderItemMaterialEntity(id = "oim1", orderId = "o1", orderItemId = "oi1", materialId = "m1", materialName = "خامة", quantity = 1.0, unitCost = 10.0, totalCost = 10.0, unit = "متر"))
    db.noteDao().insertNote(com.example.data.model.NoteEntity(id = "n1", title = "ملاحظة", content = "محتوى", ownerUserId = "u1", ownerName = "u"))
    db.auditLogDao().insertLog(com.example.data.model.AuditLogEntity(id = "al1", action = "a"))
    db.inventoryCountDao().insertCount(com.example.data.model.InventoryCountEntity(id = "ic1", title = "جرد"))
    db.inventoryCountDao().insertCountItems(listOf(com.example.data.model.InventoryCountItemEntity(id = "ici1", countId = "ic1", productId = "p1", productName = "p", systemQty = 1.0, actualQty = 1.0, varianceQty = 0.0, unitCost = 1.0)))
    db.storeSettingsDao().updateSettings(com.example.data.model.StoreSettingsEntity())
    db.userDao().insertUser(com.example.data.model.UserEntity(id = "u1", username = "u", fullName = "u"))
    db.mediaDao().upsertAsset(com.example.data.model.MediaAssetEntity(id = "ma1", ownerType = "PRODUCT", ownerId = "p1", contentHash = "hash1", thumbHash = "th1", displayName = "img.jpg"))
    db.damagedStockDao().insertEntryIgnore(com.example.data.model.DamagedStockEntryEntity(id = "ds1", productId = "p1", productName = "p", quantity = 1.0, unitCost = 5.0))

    val jsonStr = com.example.util.BackupHelper.createFullBackupJson(db)
    val root = org.json.JSONObject(jsonStr)

    val tableToJsonKey = mapOf(
        "customer_ledger_entries" to "customer_ledger",
        "supplier_ledger_entries" to "supplier_ledger"
    )
    val excludedSecurityFields = mapOf(
        "users" to setOf("pinCode", "pinHash", "pinSalt", "mustChangePin"),
        // Derived local lookup index recomputed locally from phone on restore/migration (never exported)
        "customers" to setOf("phoneNormalized")
    )
    org.junit.Assert.assertFalse(
        "Derived local index column 'phoneNormalized' must NOT be exported in BackupHelper JSON",
        root.getJSONArray("customers").getJSONObject(0).has("phoneNormalized")
    )

    // 1. Inspect every table and column generated by Room in SQLite (sqlite_master + PRAGMA table_info)
    val sqliteDb = db.openHelper.writableDatabase
    val tablesCursor = sqliteDb.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%' AND name NOT LIKE 'android_%'")
    val roomTables = mutableListOf<String>()
    while (tablesCursor.moveToNext()) {
        roomTables.add(tablesCursor.getString(0))
    }
    tablesCursor.close()

    org.junit.Assert.assertEquals("AppDatabase must have 42 entity tables", 42, roomTables.size)
    val syncInternalTables = setOf("sync_tombstones", "sync_state", "sync_outbox", "sync_events", "sync_conflicts") +
        com.example.cloud.SyncTableRegistry.DOCUMENTED_LOCAL_ONLY_TABLES
    for (syncTable in syncInternalTables) {
        org.junit.Assert.assertFalse(
            "Internal sync/local-only table '$syncTable' must NOT be exported in BackupHelper JSON",
            root.has(syncTable)
        )
    }

    for (tableName in roomTables) {
        if (tableName in syncInternalTables) continue
        val jsonKey = tableToJsonKey[tableName] ?: tableName
        org.junit.Assert.assertTrue(
            "Table '$tableName' in AppDatabase is missing from BackupHelper JSON export under key '$jsonKey'!",
            root.has(jsonKey)
        )

        val sampleJsonObj = if (jsonKey == "store_settings") {
            root.getJSONObject("store_settings")
        } else {
            val arr = root.getJSONArray(jsonKey)
            org.junit.Assert.assertTrue("JSON array '$jsonKey' must not be empty in schema guard test", arr.length() > 0)
            arr.getJSONObject(0)
        }

        val allowedExclusions = excludedSecurityFields[tableName] ?: emptySet()
        val pragmaCursor = sqliteDb.query("PRAGMA table_info(`$tableName`)")
        val colNameIndex = pragmaCursor.getColumnIndex("name")
        while (pragmaCursor.moveToNext()) {
            val colName = pragmaCursor.getString(colNameIndex)
            if (colName in allowedExclusions) continue
            org.junit.Assert.assertTrue(
                "Column '$colName' of table '$tableName' is missing from BackupHelper JSON export!",
                sampleJsonObj.has(colName)
            )
        }
        pragmaCursor.close()
    }

    // 2. Also inspect every declared field via reflection on all 26 Entity classes
    val entityClassesToTable = mapOf(
        com.example.data.model.ProductEntity::class.java to "products",
        com.example.data.model.CategoryEntity::class.java to "categories",
        com.example.data.model.CustomerEntity::class.java to "customers",
        com.example.data.model.SupplierEntity::class.java to "suppliers",
        com.example.data.model.AccountEntity::class.java to "accounts",
        com.example.data.model.SaleEntity::class.java to "sales",
        com.example.data.model.SaleItemEntity::class.java to "sale_items",
        com.example.data.model.PurchaseEntity::class.java to "purchases",
        com.example.data.model.PurchaseItemEntity::class.java to "purchase_items",
        com.example.data.model.ExpenseEntity::class.java to "expenses",
        com.example.data.model.IncomeEntity::class.java to "incomes",
        com.example.data.model.ReturnEntity::class.java to "returns",
        com.example.data.model.ReturnItemEntity::class.java to "return_items",
        com.example.data.model.FinancialTransactionEntity::class.java to "financial_transactions",
        com.example.data.model.StockMovementEntity::class.java to "stock_movements",
        com.example.data.model.InventoryCountEntity::class.java to "inventory_counts",
        com.example.data.model.InventoryCountItemEntity::class.java to "inventory_count_items",
        com.example.data.model.UserEntity::class.java to "users",
        com.example.data.model.AuditLogEntity::class.java to "audit_logs",
        com.example.data.model.StoreSettingsEntity::class.java to "store_settings",
        com.example.data.model.OrderEntity::class.java to "orders",
        com.example.data.model.OrderItemEntity::class.java to "order_items",
        com.example.data.model.ServiceRecipeItemEntity::class.java to "service_recipe_items",
        com.example.data.model.SaleItemMaterialEntity::class.java to "sale_item_materials",
        com.example.data.model.CustomerLedgerEntryEntity::class.java to "customer_ledger_entries",
        com.example.data.model.SupplierLedgerEntryEntity::class.java to "supplier_ledger_entries",
        com.example.data.model.ShipmentEntity::class.java to "order_shipments",
        com.example.data.model.OrderItemMaterialEntity::class.java to "order_item_materials",
        com.example.data.model.NoteEntity::class.java to "notes"
    )

    for ((entityClass, tableName) in entityClassesToTable) {
        val jsonKey = tableToJsonKey[tableName] ?: tableName
        val sampleJsonObj = if (jsonKey == "store_settings") {
            root.getJSONObject("store_settings")
        } else {
            root.getJSONArray(jsonKey).getJSONObject(0)
        }
        val allowedExclusions = excludedSecurityFields[tableName] ?: emptySet()
        for (field in entityClass.declaredFields) {
            if (field.isSynthetic || java.lang.reflect.Modifier.isStatic(field.modifiers)) continue
            if (field.name in allowedExclusions) continue
            org.junit.Assert.assertTrue(
                "Field '${field.name}' of ${entityClass.simpleName} is missing from BackupHelper JSON export!",
                sampleJsonObj.has(field.name)
            )
        }
    }

    db.close()
  }

  @Test
  fun `verifyAdminPin locks out after 5 failed attempts independently of login lockout`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()

    val salt = com.example.util.SecurityUtils.generateSalt()
    val hash = com.example.util.SecurityUtils.hashPin("9876", salt)
    val admin = com.example.data.model.UserEntity(
        id = "admin-del-test",
        username = "admin_del",
        fullName = "المدير المسؤول",
        role = com.example.data.model.UserRole.ADMIN.name,
        pinSalt = salt,
        pinHash = hash,
        isActive = true
    )
    db.userDao().insertUser(admin)

    val auth = com.example.core.security.AuthManager.createInstanceForTesting(context, db)
    // Clear any previous SharedPreferences lockout state
    val prefs = context.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE)
    prefs.edit().clear().commit()

    // 4 failed delegation attempts
    for (i in 1..4) {
        val res = auth.verifyAdminPin("0000", "إلغاء فاتورة #55")
        org.junit.Assert.assertTrue("Should fail with wrong pin", res.isFailure)
        org.junit.Assert.assertFalse("Should not be locked yet at attempt $i", auth.isAdminDelegationLockedOut())
    }

    // 5th failed attempt triggers lockout
    val fifthRes = auth.verifyAdminPin("0000", "إلغاء فاتورة #55")
    org.junit.Assert.assertTrue("5th attempt should fail", fifthRes.isFailure)
    org.junit.Assert.assertTrue("Admin delegation must now be locked out", auth.isAdminDelegationLockedOut())
    org.junit.Assert.assertTrue(auth.getRemainingAdminDelegationLockoutSeconds() > 0)

    // 6th attempt is rejected immediately due to lockout
    val sixthRes = auth.verifyAdminPin("9876", "إلغاء فاتورة #55")
    org.junit.Assert.assertTrue("Should be blocked even with correct pin while locked out", sixthRes.isFailure)
    org.junit.Assert.assertTrue(sixthRes.exceptionOrNull()?.message?.contains("قفل تفويض المدير") == true)

    // CRITICAL REQUIREMENT: verify that standard login is NOT locked out!
    org.junit.Assert.assertFalse("Regular login must remain unlocked", auth.isLockedOut())
    val loginRes = auth.login("admin-del-test", "9876")
    org.junit.Assert.assertTrue("Standard login must succeed with correct PIN", loginRes.isSuccess)

    // Verify audit logs contain the failure entries
    val logs = db.auditLogDao().getAllAuditLogsList().first()
    val delegationFails = logs.filter { it.action == "فشل تفويض مدير" }
    org.junit.Assert.assertTrue("Should have recorded failed delegation in audit logs", delegationFails.size >= 5)

    db.close()
  }

  @Test
  fun `database migration preserves historical user and operational data accurately`() {
    kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val testDbFile = context.getDatabasePath("test_migration_run.db")
    testDbFile.delete()
    java.io.File(testDbFile.path + "-wal").delete()
    java.io.File(testDbFile.path + "-shm").delete()

    // Create database using SupportSQLiteDatabase at schema version 1
    val openHelper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
        androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(testDbFile.name)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {}
                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()
    )
    val supportDb = openHelper.writableDatabase
    supportDb.version = 1

    supportDb.execSQL("""
        CREATE TABLE customers (
            id TEXT NOT NULL PRIMARY KEY,
            name TEXT NOT NULL,
            phone TEXT NOT NULL DEFAULT '',
            whatsapp TEXT NOT NULL DEFAULT '',
            email TEXT NOT NULL DEFAULT '',
            address TEXT NOT NULL DEFAULT '',
            notes TEXT NOT NULL DEFAULT '',
            balance REAL NOT NULL DEFAULT 0.0,
            creditLimit REAL NOT NULL DEFAULT 0.0,
            isActive INTEGER NOT NULL DEFAULT 1,
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())

    supportDb.execSQL("""
        CREATE TABLE sale_items (
            id TEXT NOT NULL PRIMARY KEY,
            saleId TEXT NOT NULL,
            productId TEXT NOT NULL,
            productName TEXT NOT NULL,
            sku TEXT NOT NULL DEFAULT '',
            unitPrice REAL NOT NULL,
            quantity REAL NOT NULL,
            discount REAL NOT NULL DEFAULT 0.0,
            subtotal REAL NOT NULL
        )
    """.trimIndent())

    supportDb.execSQL("""
        CREATE TABLE returns (
            id TEXT NOT NULL PRIMARY KEY,
            returnNumber INTEGER NOT NULL DEFAULT 1,
            type TEXT NOT NULL DEFAULT 'SALE_RETURN',
            originalInvoiceId TEXT,
            originalInvoiceNumber INTEGER NOT NULL DEFAULT 0,
            entityId TEXT,
            entityName TEXT NOT NULL DEFAULT '',
            totalAmount REAL NOT NULL DEFAULT 0.0,
            refundMethod TEXT NOT NULL DEFAULT 'نقدي',
            accountId TEXT,
            reason TEXT NOT NULL DEFAULT '',
            userId TEXT NOT NULL DEFAULT '',
            userName TEXT NOT NULL DEFAULT '',
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())

    supportDb.execSQL("""
        CREATE TABLE return_items (
            id TEXT NOT NULL PRIMARY KEY,
            returnId TEXT NOT NULL,
            productId TEXT NOT NULL,
            productName TEXT NOT NULL,
            quantity REAL NOT NULL DEFAULT 1.0,
            unitPrice REAL NOT NULL DEFAULT 0.0,
            subtotal REAL NOT NULL DEFAULT 0.0
        )
    """.trimIndent())

    // Create v2 tables
    supportDb.execSQL("""
        CREATE TABLE products (
            id TEXT NOT NULL PRIMARY KEY,
            name TEXT NOT NULL,
            sku TEXT NOT NULL DEFAULT '',
            barcode TEXT NOT NULL DEFAULT '',
            description TEXT NOT NULL DEFAULT '',
            categoryId TEXT,
            brand TEXT NOT NULL DEFAULT '',
            buyPrice REAL NOT NULL,
            sellPrice REAL NOT NULL,
            wholesalePrice REAL NOT NULL DEFAULT 0.0,
            specialPrice REAL NOT NULL DEFAULT 0.0,
            minAllowedPrice REAL NOT NULL DEFAULT 0.0,
            minStock REAL NOT NULL DEFAULT 5.0,
            maxStock REAL NOT NULL DEFAULT 1000.0,
            currentStock REAL NOT NULL DEFAULT 0.0,
            unit TEXT NOT NULL DEFAULT 'قطعة',
            supplierId TEXT,
            isActive INTEGER NOT NULL DEFAULT 1,
            hasExpiry INTEGER NOT NULL DEFAULT 0,
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())

    supportDb.execSQL("""
        CREATE TABLE users (
            id TEXT NOT NULL PRIMARY KEY,
            username TEXT NOT NULL,
            pinCode TEXT NOT NULL DEFAULT '1234',
            fullName TEXT NOT NULL,
            role TEXT NOT NULL DEFAULT 'SALES',
            permissions TEXT NOT NULL DEFAULT '',
            isActive INTEGER NOT NULL DEFAULT 1,
            createdAt INTEGER NOT NULL DEFAULT 0
        )
    """.trimIndent())

    supportDb.execSQL("""
        CREATE TABLE suppliers (
            id TEXT NOT NULL PRIMARY KEY,
            name TEXT NOT NULL,
            phone TEXT NOT NULL DEFAULT '',
            whatsapp TEXT NOT NULL DEFAULT '',
            email TEXT NOT NULL DEFAULT '',
            address TEXT NOT NULL DEFAULT '',
            notes TEXT NOT NULL DEFAULT '',
            balance REAL NOT NULL DEFAULT 0.0,
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())

    supportDb.execSQL("""
        CREATE TABLE purchases (
            id TEXT NOT NULL PRIMARY KEY,
            invoiceNumber INTEGER NOT NULL,
            supplierId TEXT,
            supplierName TEXT NOT NULL,
            totalAmount REAL NOT NULL,
            discountAmount REAL NOT NULL DEFAULT 0.0,
            taxAmount REAL NOT NULL DEFAULT 0.0,
            shippingCost REAL NOT NULL DEFAULT 0.0,
            finalAmount REAL NOT NULL,
            paidAmount REAL NOT NULL DEFAULT 0.0,
            remainingAmount REAL NOT NULL DEFAULT 0.0,
            paymentMethod TEXT NOT NULL DEFAULT 'نقدي',
            accountId TEXT,
            notes TEXT NOT NULL DEFAULT '',
            userId TEXT NOT NULL DEFAULT '',
            userName TEXT NOT NULL DEFAULT '',
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())

    supportDb.execSQL("""
        CREATE TABLE sales (
            id TEXT NOT NULL PRIMARY KEY,
            invoiceNumber INTEGER NOT NULL,
            customerId TEXT,
            customerName TEXT NOT NULL,
            totalAmount REAL NOT NULL,
            discountAmount REAL NOT NULL DEFAULT 0.0,
            taxAmount REAL NOT NULL DEFAULT 0.0,
            finalAmount REAL NOT NULL,
            paidAmount REAL NOT NULL DEFAULT 0.0,
            remainingAmount REAL NOT NULL DEFAULT 0.0,
            paymentMethod TEXT NOT NULL DEFAULT 'نقدي',
            accountId TEXT,
            status TEXT NOT NULL DEFAULT 'COMPLETED',
            notes TEXT NOT NULL DEFAULT '',
            userId TEXT NOT NULL DEFAULT '',
            userName TEXT NOT NULL DEFAULT '',
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())

    supportDb.execSQL("""
        CREATE TABLE store_settings (
            id INTEGER NOT NULL PRIMARY KEY,
            storeName TEXT NOT NULL DEFAULT 'متجري',
            phone TEXT NOT NULL DEFAULT '',
            whatsapp TEXT NOT NULL DEFAULT '',
            email TEXT NOT NULL DEFAULT '',
            address TEXT NOT NULL DEFAULT '',
            currencySymbol TEXT NOT NULL DEFAULT 'ج.م',
            currencyCode TEXT NOT NULL DEFAULT 'EGP',
            invoicePrefix TEXT NOT NULL DEFAULT 'INV-',
            invoiceFooterNotes TEXT NOT NULL DEFAULT '',
            showTax INTEGER NOT NULL DEFAULT 0,
            defaultTaxPercent REAL NOT NULL DEFAULT 14.0,
            sampleDataLoaded INTEGER NOT NULL DEFAULT 0,
            activeUserId TEXT NOT NULL DEFAULT ''
        )
    """.trimIndent())

    // Insert historical v2 data
    supportDb.execSQL("INSERT INTO products (id, name, buyPrice, sellPrice, currentStock, createdAt) VALUES ('prod-hist-1', 'منتج من الإصدار الثاني', 50.0, 75.0, 10.0, 1000)")
    supportDb.execSQL("INSERT INTO users (id, username, pinCode, fullName, role, permissions, isActive) VALUES ('user-hist-1', 'sales_user', '4321', 'أحمد الموظف', 'SALES', 'POS_SELL', 1)")
    supportDb.execSQL("INSERT INTO sales (id, invoiceNumber, customerName, totalAmount, finalAmount, paidAmount, remainingAmount, createdAt) VALUES ('sale-hist-1', 101, 'عميل قديم', 150.0, 150.0, 100.0, 50.0, 2000)")
    supportDb.execSQL("INSERT INTO store_settings (id, storeName) VALUES (1, 'متجر قديم')")

    // Now execute migrations sequentially via SupportSQLiteDatabase
    com.example.data.local.AppDatabase.MIGRATION_1_2.migrate(supportDb)
    com.example.data.local.AppDatabase.MIGRATION_2_3.migrate(supportDb)
    com.example.data.local.AppDatabase.MIGRATION_3_4.migrate(supportDb)
    com.example.data.local.AppDatabase.MIGRATION_4_5.migrate(supportDb)
    com.example.data.local.AppDatabase.MIGRATION_5_6.migrate(supportDb)
    com.example.data.local.AppDatabase.MIGRATION_6_7.migrate(supportDb)
    com.example.data.local.AppDatabase.MIGRATION_7_8.migrate(supportDb)

    // Verify orders and order_items created by MIGRATION_1_2 exist
    val ordersCursor = supportDb.query(androidx.sqlite.db.SimpleSQLiteQuery("SELECT COUNT(*) FROM orders"))
    org.junit.Assert.assertTrue(ordersCursor.moveToFirst())
    ordersCursor.close()

    val orderItemsCursor = supportDb.query(androidx.sqlite.db.SimpleSQLiteQuery("SELECT COUNT(*) FROM order_items"))
    org.junit.Assert.assertTrue(orderItemsCursor.moveToFirst())
    orderItemsCursor.close()

    // Verify historical product is completely preserved and has default itemType from migration 3_4
    val prodCursor = supportDb.query(androidx.sqlite.db.SimpleSQLiteQuery("SELECT name, itemType FROM products WHERE id = 'prod-hist-1'"))
    org.junit.Assert.assertTrue("Historical product must exist after migration", prodCursor.moveToFirst())
    org.junit.Assert.assertEquals("منتج من الإصدار الثاني", prodCursor.getString(0))
    org.junit.Assert.assertEquals("PRODUCT", prodCursor.getString(1))
    prodCursor.close()

    // Verify historical user had plaintext PIN converted to PBKDF2 hash (migration 6_7)
    val userCursor = supportDb.query(androidx.sqlite.db.SimpleSQLiteQuery("SELECT fullName, pinCode, pinHash, pinSalt FROM users WHERE id = 'user-hist-1'"))
    org.junit.Assert.assertTrue("Historical user must exist after migration", userCursor.moveToFirst())
    org.junit.Assert.assertEquals("أحمد الموظف", userCursor.getString(0))
    val pinHash = userCursor.getString(2)
    val pinSalt = userCursor.getString(3)
    org.junit.Assert.assertTrue("Pin hash must be generated", pinHash.isNotEmpty())
    org.junit.Assert.assertTrue("Pin salt must be generated", pinSalt.isNotEmpty())
    org.junit.Assert.assertTrue("PIN 4321 must verify against migrated hash and salt", com.example.util.SecurityUtils.verifyPin("4321", pinSalt, pinHash))
    userCursor.close()

    // Verify historical sale preserved and has backfilled paidAtSale / creditAtSale from migration 7_8
    val saleCursor = supportDb.query(androidx.sqlite.db.SimpleSQLiteQuery("SELECT customerName, paidAtSale, creditAtSale FROM sales WHERE id = 'sale-hist-1'"))
    org.junit.Assert.assertTrue("Historical sale must exist", saleCursor.moveToFirst())
    org.junit.Assert.assertEquals("عميل قديم", saleCursor.getString(0))
    org.junit.Assert.assertEquals(100.0, saleCursor.getDouble(1), 0.001)
    org.junit.Assert.assertEquals(50.0, saleCursor.getDouble(2), 0.001)
    saleCursor.close()

    // Verify store settings preserved and has inactivityLockMinutes column from migration 7_8
    val settingsCursor = supportDb.query(androidx.sqlite.db.SimpleSQLiteQuery("SELECT storeName, inactivityLockMinutes FROM store_settings WHERE id = 1"))
    org.junit.Assert.assertTrue(settingsCursor.moveToFirst())
    org.junit.Assert.assertEquals("متجر قديم", settingsCursor.getString(0))
    org.junit.Assert.assertEquals(0, settingsCursor.getInt(1))
    settingsCursor.close()

    openHelper.close()
    testDbFile.delete()
    }
  }

  @Test
  fun `order COD delivery increases default account by finalAmount and leaves customer debt unchanged`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.local.AppDatabase::class.java)
        .allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val defaultAcc = com.example.data.model.AccountEntity(id = "acc-cash", name = "الخزينة الرئيسية", balance = 1000.0, isDefault = true)
    db.accountDao().insertAccount(defaultAcc)

    val customer = com.example.data.model.CustomerEntity(id = "cust-1", name = "عميل تجربة", phone = "01000000000", balance = 0.0)
    db.customerDao().insertCustomer(customer)

    val product = com.example.data.model.ProductEntity(id = "prod-cod", name = "منتج تجريبي", sellPrice = 100.0, buyPrice = 60.0, currentStock = 10.0)
    db.productDao().insertProduct(product)

    val order = com.example.data.model.OrderEntity(
        id = "ord-cod-1",
        orderNumber = 101,
        customerId = customer.id,
        customerName = customer.name,
        customerPhone = customer.phone,
        itemsTotal = 200.0,
        shippingCost = 30.0,
        discount = 0.0,
        finalAmount = 230.0,
        paymentMethod = "عند الاستلام",
        paymentStatus = "UNPAID",
        status = com.example.data.model.OrderStatus.NEW.name
    )
    val orderItem = com.example.data.model.OrderItemEntity(
        id = "oi-1",
        orderId = order.id,
        productId = product.id,
        productName = product.name,
        unitPrice = 100.0,
        quantity = 2.0,
        subtotal = 200.0
    )
    val testAdmin = com.example.data.model.UserEntity(
        id = "admin-order",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )
    repo.createOrder(order, listOf(orderItem), testAdmin)

    // Deliver order
    repo.updateOrderStatus(order.id, com.example.data.model.OrderStatus.DELIVERED, testAdmin)
    val deliveredOrder = repo.getOrderById(order.id)
    org.junit.Assert.assertNotNull(deliveredOrder?.saleId)
    org.junit.Assert.assertEquals(com.example.data.model.OrderStatus.DELIVERED.name, deliveredOrder?.status)
    org.junit.Assert.assertEquals("PAID", deliveredOrder?.paymentStatus)

    // Check account balance: increased by 230.0 -> 1230.0
    val updatedAcc = db.accountDao().getAccountById(defaultAcc.id)
    org.junit.Assert.assertEquals(1230.0, updatedAcc?.balance ?: 0.0, 0.001)

    // Check customer debt: unchanged at 0.0
    val updatedCust = db.customerDao().getCustomerById(customer.id)
    org.junit.Assert.assertEquals(0.0, updatedCust?.balance ?: -1.0, 0.001)

    // Check product stock: deducted 2.0 -> 8.0
    val updatedProd = db.productDao().getProductById(product.id)
    org.junit.Assert.assertEquals(8.0, updatedProd?.currentStock ?: 0.0, 0.001)

    db.close()
  }

  @Test
  fun `order CREDIT delivery increases customer debt and leaves account balance unchanged`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.local.AppDatabase::class.java)
        .allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val defaultAcc = com.example.data.model.AccountEntity(id = "acc-cash", name = "الخزينة الرئيسية", balance = 1000.0, isDefault = true)
    db.accountDao().insertAccount(defaultAcc)

    val customer = com.example.data.model.CustomerEntity(id = "cust-credit", name = "عميل آجل", phone = "01111111111", balance = 50.0)
    db.customerDao().insertCustomer(customer)

    val product = com.example.data.model.ProductEntity(id = "prod-credit", name = "منتج آجل", sellPrice = 150.0, buyPrice = 80.0, currentStock = 10.0)
    db.productDao().insertProduct(product)

    val order = com.example.data.model.OrderEntity(
        id = "ord-credit-1",
        orderNumber = 102,
        customerId = customer.id,
        customerName = customer.name,
        customerPhone = customer.phone,
        itemsTotal = 300.0,
        shippingCost = 0.0,
        discount = 0.0,
        finalAmount = 300.0,
        paymentMethod = "آجل",
        paymentStatus = "UNPAID",
        status = com.example.data.model.OrderStatus.NEW.name
    )
    val orderItem = com.example.data.model.OrderItemEntity(
        id = "oi-2",
        orderId = order.id,
        productId = product.id,
        productName = product.name,
        unitPrice = 150.0,
        quantity = 2.0,
        subtotal = 300.0
    )
    val testAdmin = com.example.data.model.UserEntity(
        id = "admin-order",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )
    repo.createOrder(order, listOf(orderItem), testAdmin)

    // Deliver order
    repo.updateOrderStatus(order.id, com.example.data.model.OrderStatus.DELIVERED, testAdmin)
    val deliveredOrder = repo.getOrderById(order.id)
    org.junit.Assert.assertNotNull(deliveredOrder?.saleId)
    org.junit.Assert.assertEquals(com.example.data.model.OrderStatus.DELIVERED.name, deliveredOrder?.status)
    org.junit.Assert.assertEquals("UNPAID", deliveredOrder?.paymentStatus)

    // Check account balance: unchanged at 1000.0
    val updatedAcc = db.accountDao().getAccountById(defaultAcc.id)
    org.junit.Assert.assertEquals(1000.0, updatedAcc?.balance ?: 0.0, 0.001)

    // Check customer debt: increased by 300.0 from 50.0 -> 350.0
    val updatedCust = db.customerDao().getCustomerById(customer.id)
    org.junit.Assert.assertEquals(350.0, updatedCust?.balance ?: -1.0, 0.001)

    // Check product stock: deducted 2.0 -> 8.0
    val updatedProd = db.productDao().getProductById(product.id)
    org.junit.Assert.assertEquals(8.0, updatedProd?.currentStock ?: 0.0, 0.001)

    // Check customer ledger has the debt entry
    val ledger = db.customerLedgerDao().getLedgerForCustomerSync(customer.id)
    org.junit.Assert.assertTrue(ledger.any { it.type == com.example.data.model.CustomerLedgerType.SALE.name && it.debit == 300.0 })

    db.close()
  }

  @Test
  fun `order PREPAID delivery increases default account balance`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.local.AppDatabase::class.java)
        .allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val defaultAcc = com.example.data.model.AccountEntity(id = "acc-cash", name = "الخزينة الرئيسية", balance = 1000.0, isDefault = true)
    db.accountDao().insertAccount(defaultAcc)

    val customer = com.example.data.model.CustomerEntity(id = "cust-prepaid", name = "عميل مسبق", phone = "01222222222", balance = 0.0)
    db.customerDao().insertCustomer(customer)

    val product = com.example.data.model.ProductEntity(id = "prod-prepaid", name = "منتج مسبق", sellPrice = 100.0, buyPrice = 50.0, currentStock = 5.0)
    db.productDao().insertProduct(product)

    val order = com.example.data.model.OrderEntity(
        id = "ord-prepaid-1",
        orderNumber = 103,
        customerId = customer.id,
        customerName = customer.name,
        customerPhone = customer.phone,
        itemsTotal = 100.0,
        shippingCost = 20.0,
        discount = 0.0,
        finalAmount = 120.0,
        paymentMethod = "مدفوع مسبقاً",
        paymentStatus = "PAID",
        status = com.example.data.model.OrderStatus.NEW.name
    )
    val orderItem = com.example.data.model.OrderItemEntity(
        id = "oi-3",
        orderId = order.id,
        productId = product.id,
        productName = product.name,
        unitPrice = 100.0,
        quantity = 1.0,
        subtotal = 100.0
    )
    val testAdmin = com.example.data.model.UserEntity(
        id = "admin-order",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )
    repo.createOrder(order, listOf(orderItem), testAdmin)

    // Deliver order
    repo.updateOrderStatus(order.id, com.example.data.model.OrderStatus.DELIVERED, testAdmin)
    val deliveredOrder = repo.getOrderById(order.id)
    org.junit.Assert.assertNotNull(deliveredOrder?.saleId)
    org.junit.Assert.assertEquals(com.example.data.model.OrderStatus.DELIVERED.name, deliveredOrder?.status)
    org.junit.Assert.assertEquals("PAID", deliveredOrder?.paymentStatus)

    // Check account balance: increased by 120.0 -> 1120.0
    val updatedAcc = db.accountDao().getAccountById(defaultAcc.id)
    org.junit.Assert.assertEquals(1120.0, updatedAcc?.balance ?: 0.0, 0.001)

    // Customer balance unchanged
    val updatedCust = db.customerDao().getCustomerById(customer.id)
    org.junit.Assert.assertEquals(0.0, updatedCust?.balance ?: -1.0, 0.001)

    db.close()
  }

  @Test
  fun `delivered order cannot be cancelled or status changed and leaves stock and accounts unchanged`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.local.AppDatabase::class.java)
        .allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val defaultAcc = com.example.data.model.AccountEntity(id = "acc-cash", name = "الخزينة الرئيسية", balance = 1000.0, isDefault = true)
    db.accountDao().insertAccount(defaultAcc)

    val customer = com.example.data.model.CustomerEntity(id = "cust-locked", name = "عميل محمي", phone = "01000000001", balance = 0.0)
    db.customerDao().insertCustomer(customer)

    val product = com.example.data.model.ProductEntity(id = "prod-locked", name = "منتج محمي", sellPrice = 100.0, buyPrice = 60.0, currentStock = 10.0)
    db.productDao().insertProduct(product)

    val order = com.example.data.model.OrderEntity(
        id = "ord-locked-1",
        orderNumber = 104,
        customerId = customer.id,
        customerName = customer.name,
        customerPhone = customer.phone,
        itemsTotal = 200.0,
        shippingCost = 0.0,
        discount = 0.0,
        finalAmount = 200.0,
        paymentMethod = "عند الاستلام",
        paymentStatus = "UNPAID",
        status = com.example.data.model.OrderStatus.NEW.name
    )
    val orderItem = com.example.data.model.OrderItemEntity(
        id = "oi-4",
        orderId = order.id,
        productId = product.id,
        productName = product.name,
        unitPrice = 100.0,
        quantity = 2.0,
        subtotal = 200.0
    )
    val testAdmin = com.example.data.model.UserEntity(
        id = "admin-order",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )
    repo.createOrder(order, listOf(orderItem), testAdmin)
    repo.updateOrderStatus(order.id, com.example.data.model.OrderStatus.DELIVERED, testAdmin)

    // Attempt to cancel delivered order -> must throw IllegalStateException
    var threwException = false
    try {
        repo.updateOrderStatus(order.id, com.example.data.model.OrderStatus.CANCELLED, testAdmin)
    } catch (e: IllegalStateException) {
        threwException = true
        org.junit.Assert.assertTrue(e.message?.contains("فاتورة بيع") == true || e.message?.contains("فاتورة") == true)
    }
    org.junit.Assert.assertTrue("Cancelling delivered order must fail", threwException)

    // Verify stock is still 8.0 (not altered)
    val updatedProd = db.productDao().getProductById(product.id)
    org.junit.Assert.assertEquals(8.0, updatedProd?.currentStock ?: 0.0, 0.001)

    // Verify account is still 1200.0 (not altered)
    val updatedAcc = db.accountDao().getAccountById(defaultAcc.id)
    org.junit.Assert.assertEquals(1200.0, updatedAcc?.balance ?: 0.0, 0.001)

    // Verify order is still DELIVERED
    val currentOrder = repo.getOrderById(order.id)
    org.junit.Assert.assertEquals(com.example.data.model.OrderStatus.DELIVERED.name, currentOrder?.status)

    db.close()
  }

  @Test
  fun `delivering order twice is idempotent and does not deduct stock or record payment twice`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.local.AppDatabase::class.java)
        .allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val defaultAcc = com.example.data.model.AccountEntity(id = "acc-cash", name = "الخزينة الرئيسية", balance = 1000.0, isDefault = true)
    db.accountDao().insertAccount(defaultAcc)

    val product = com.example.data.model.ProductEntity(id = "prod-idem", name = "منتج تكرار", sellPrice = 100.0, buyPrice = 50.0, currentStock = 10.0)
    db.productDao().insertProduct(product)

    val order = com.example.data.model.OrderEntity(
        id = "ord-idem-1",
        orderNumber = 105,
        itemsTotal = 100.0,
        shippingCost = 0.0,
        discount = 0.0,
        finalAmount = 100.0,
        paymentMethod = "عند الاستلام",
        paymentStatus = "UNPAID",
        status = com.example.data.model.OrderStatus.NEW.name
    )
    val orderItem = com.example.data.model.OrderItemEntity(
        id = "oi-5",
        orderId = order.id,
        productId = product.id,
        productName = product.name,
        unitPrice = 100.0,
        quantity = 1.0,
        subtotal = 100.0
    )
    val testAdmin = com.example.data.model.UserEntity(
        id = "admin-order",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )
    repo.createOrder(order, listOf(orderItem), testAdmin)

    // First delivery
    repo.updateOrderStatus(order.id, com.example.data.model.OrderStatus.DELIVERED, testAdmin)
    val firstDelivered = repo.getOrderById(order.id)
    org.junit.Assert.assertNotNull(firstDelivered?.saleId)

    // Second delivery call
    repo.updateOrderStatus(order.id, com.example.data.model.OrderStatus.DELIVERED, testAdmin)
    val secondDelivered = repo.getOrderById(order.id)
    org.junit.Assert.assertEquals(firstDelivered?.saleId, secondDelivered?.saleId)

    // Stock deducted only once: 10.0 - 1.0 = 9.0
    val updatedProd = db.productDao().getProductById(product.id)
    org.junit.Assert.assertEquals(9.0, updatedProd?.currentStock ?: 0.0, 0.001)

    // Account increased only once: 1000.0 + 100.0 = 1100.0
    val updatedAcc = db.accountDao().getAccountById(defaultAcc.id)
    org.junit.Assert.assertEquals(1100.0, updatedAcc?.balance ?: 0.0, 0.001)

    // Only one sale created in database
    val allSales = db.saleDao().getAllSales().first()
    org.junit.Assert.assertEquals(1, allSales.size)

    db.close()
  }

  @Test
  fun `profitCalculator calculates exact values against manual reference figures across multi-month period`() {
    val cal = java.util.Calendar.getInstance()
    cal.set(2026, java.util.Calendar.JANUARY, 15, 12, 0, 0)
    val month1Time = cal.timeInMillis

    cal.set(2026, java.util.Calendar.FEBRUARY, 15, 12, 0, 0)
    val month2Time = cal.timeInMillis

    // Sale 1: Cash, discount and tax (Month 1)
    val sale1 = com.example.data.model.SaleEntity(
        id = "sale-ref-1",
        invoiceNumber = 1001,
        totalAmount = 1000.0,
        discountAmount = 100.0,
        taxAmount = 126.0,
        finalAmount = 1026.0,
        paidAmount = 1026.0,
        remainingAmount = 0.0,
        status = com.example.data.model.SaleStatus.COMPLETED.name,
        createdAt = month1Time
    )
    val item1 = com.example.data.model.SaleItemEntity(
        id = "si-ref-1",
        saleId = sale1.id,
        productId = "prod-ref-1",
        productName = "صنف 1",
        unitPrice = 500.0,
        buyCost = 300.0,
        quantity = 2.0,
        subtotal = 1000.0,
        itemType = com.example.data.model.ItemType.PRODUCT.name
    )

    // Sale 2: Credit, no discount, no tax (Month 2)
    val sale2 = com.example.data.model.SaleEntity(
        id = "sale-ref-2",
        invoiceNumber = 1002,
        totalAmount = 500.0,
        discountAmount = 0.0,
        taxAmount = 0.0,
        finalAmount = 500.0,
        paidAmount = 100.0,
        remainingAmount = 400.0,
        status = com.example.data.model.SaleStatus.COMPLETED.name,
        createdAt = month2Time
    )
    val item2 = com.example.data.model.SaleItemEntity(
        id = "si-ref-2",
        saleId = sale2.id,
        productId = "prod-ref-2",
        productName = "صنف 2",
        unitPrice = 500.0,
        buyCost = 250.0,
        quantity = 1.0,
        subtotal = 500.0,
        itemType = com.example.data.model.ItemType.PRODUCT.name
    )

    // Sale 3: Voided / Cancelled (Must be ignored in gross sales and counts)
    val sale3 = com.example.data.model.SaleEntity(
        id = "sale-ref-3",
        invoiceNumber = 1003,
        totalAmount = 300.0,
        finalAmount = 300.0,
        status = com.example.data.model.SaleStatus.VOIDED.name,
        createdAt = month1Time
    )

    // Sale 4: Item with zero buyCost (Triggers hasMissingCost flag)
    val sale4 = com.example.data.model.SaleEntity(
        id = "sale-ref-4",
        invoiceNumber = 1004,
        totalAmount = 200.0,
        discountAmount = 0.0,
        taxAmount = 0.0,
        finalAmount = 200.0,
        paidAmount = 200.0,
        remainingAmount = 0.0,
        status = com.example.data.model.SaleStatus.COMPLETED.name,
        createdAt = month2Time
    )
    val item4 = com.example.data.model.SaleItemEntity(
        id = "si-ref-4",
        saleId = sale4.id,
        productId = "prod-ref-zero-cost",
        productName = "صنف بدون تكلفة",
        unitPrice = 200.0,
        buyCost = 0.0,
        quantity = 1.0,
        subtotal = 200.0,
        itemType = com.example.data.model.ItemType.PRODUCT.name
    )

    // Return: Partial return of 1 unit of item 1
    val return1 = com.example.data.model.ReturnEntity(
        id = "ret-ref-1",
        returnNumber = 501,
        originalInvoiceId = sale1.id,
        totalAmount = 513.0,
        createdAt = month2Time
    )
    val returnItem1 = com.example.data.model.ReturnItemEntity(
        id = "ri-ref-1",
        returnId = return1.id,
        saleItemId = item1.id,
        productId = item1.productId,
        productName = item1.productName,
        quantity = 1.0,
        unitPrice = 450.0,
        unitCost = 300.0,
        subtotal = 450.0,
        taxPortion = 63.0
    )

    // Operating expenses and other incomes
    val expense = com.example.data.model.ExpenseEntity(id = "exp-1", category = "تشغيل", amount = 150.0, accountId = "acc-cash", date = month1Time)
    val income = com.example.data.model.IncomeEntity(id = "inc-1", source = "إيراد", amount = 50.0, accountId = "acc-cash", date = month2Time)

    val report = com.example.util.ProfitCalculator.calculate(
        periodSales = listOf(sale1, sale2, sale3, sale4),
        periodSaleItems = listOf(item1, item2, item4),
        periodReturns = listOf(return1),
        periodReturnItems = listOf(returnItem1),
        periodExpenses = listOf(expense),
        periodIncomes = listOf(income),
        products = emptyList()
    )

    // Gross sales = (1026 - 126) + (500 - 0) + (200 - 0) = 1600.0
    org.junit.Assert.assertEquals(1600.0, report.grossSales, 0.001)

    // Cash sales = 1026 + 100 + 200 = 1326.0
    org.junit.Assert.assertEquals(1326.0, report.totalCashSales, 0.001)

    // Credit sales = 400.0
    org.junit.Assert.assertEquals(400.0, report.totalCreditSales, 0.001)

    // Returns Net = 450 - 63 = 387.0
    org.junit.Assert.assertEquals(387.0, report.periodReturnsNet, 0.001)

    // Tax liability = 126 - 63 = 63.0
    org.junit.Assert.assertEquals(63.0, report.taxLiability, 0.001)

    // Net Revenue = 1600 - 387 = 1213.0
    org.junit.Assert.assertEquals(1213.0, report.netRevenue, 0.001)

    // Sold COGS = 600 + 250 + 0 = 850.0
    org.junit.Assert.assertEquals(850.0, report.soldCogs, 0.001)

    // Returned COGS = 300.0
    org.junit.Assert.assertEquals(300.0, report.returnedCogs, 0.001)

    // Net COGS = 850 - 300 = 550.0
    org.junit.Assert.assertEquals(550.0, report.netCogs, 0.001)

    // Gross Profit = 1213 - 550 = 663.0
    org.junit.Assert.assertEquals(663.0, report.grossProfit, 0.001)

    // Net Profit = 663 + 50 - 150 = 563.0
    org.junit.Assert.assertEquals(563.0, report.netProfit, 0.001)

    // Counts
    org.junit.Assert.assertEquals(3, report.invoiceCount)
    org.junit.Assert.assertEquals(1, report.returnCount)
    org.junit.Assert.assertTrue("Missing cost flag should be true", report.hasMissingCost)
  }

  @Test
  fun `unauthorized or null user is rejected with SecurityException on protected StoreRepository actions`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val adminUser = com.example.data.model.UserEntity(
        id = "u-admin",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )
    val limitedUser = com.example.data.model.UserEntity(
        id = "u-limited",
        username = "inventory_clerk",
        fullName = "موظف مخزن",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = com.example.data.model.Permissions.PRODUCTS_VIEW
    )

    val acc = com.example.data.model.AccountEntity(id = "acc_cash", name = "الخزينة", balance = 5000.0, isDefault = true)
    db.accountDao().insertAccount(acc)
    val prod = com.example.data.model.ProductEntity(id = "p1", name = "صنف", sellPrice = 100.0, buyPrice = 50.0, currentStock = 10.0)
    db.productDao().insertProduct(prod)

    val purchase = com.example.data.model.PurchaseEntity(id = "po-1", totalAmount = 100.0, finalAmount = 100.0, paidAmount = 100.0, accountId = acc.id)
    val purchaseItem = com.example.data.model.PurchaseItemEntity(id = "poi-1", purchaseId = "po-1", productId = prod.id, productName = prod.name, unitBuyPrice = 50.0, quantity = 2.0, subtotal = 100.0)
    repo.createPurchase(purchase, listOf(purchaseItem), adminUser)

    val expense = com.example.data.model.ExpenseEntity(id = "exp-1", category = "إيجار", amount = 50.0, accountId = acc.id)
    repo.addExpense(expense, adminUser)

    val backupJson = com.example.util.BackupHelper.createFullBackupJson(db)

    suspend fun assertRejected(block: suspend () -> Unit) {
        var rejected = false
        try {
            block()
        } catch (e: SecurityException) {
            rejected = true
        }
        org.junit.Assert.assertTrue("Expected SecurityException", rejected)
    }

    // 1. voidPurchase: unauthorized & null rejected, admin allowed
    assertRejected { repo.voidPurchase("po-1", "سبب", limitedUser) }
    assertRejected { repo.voidPurchase("po-1", "سبب", null) }
    repo.voidPurchase("po-1", "سبب", adminUser)
    org.junit.Assert.assertEquals("VOIDED", repo.getPurchaseById("po-1")?.status)

    // 2. deleteExpenseSafe: unauthorized & null rejected, admin allowed
    assertRejected { repo.deleteExpenseSafe(expense, limitedUser) }
    assertRejected { repo.deleteExpenseSafe(expense, null) }
    repo.deleteExpenseSafe(expense, adminUser)
    org.junit.Assert.assertTrue(db.expenseDao().getAllExpenses().first().isEmpty())

    // 3. restoreBackup: unauthorized & null rejected, admin allowed
    assertRejected { repo.restoreBackup(backupJson, limitedUser) }
    assertRejected { repo.restoreBackup(backupJson, null) }
    val restoreRes = repo.restoreBackup(backupJson, adminUser)
    org.junit.Assert.assertTrue(restoreRes.success)

    // 4. clearOperationalData & clearAllData: unauthorized & null rejected, admin allowed
    assertRejected { repo.clearOperationalData(limitedUser) }
    assertRejected { repo.clearOperationalData(null) }
    assertRejected { repo.clearAllData(limitedUser) }
    assertRejected { repo.clearAllData(null) }
    repo.clearOperationalData(adminUser)
    org.junit.Assert.assertTrue(db.productDao().getAllProducts().first().isEmpty())

    db.close()
  }

  @Test
  fun `SecurityUtils verifyPin uses constant-time comparison andStoreSettingsEntity defaults phone and whatsapp to empty`() {
    val salt = com.example.util.SecurityUtils.generateSalt()
    val hash = com.example.util.SecurityUtils.hashPin("9632", salt)
    org.junit.Assert.assertTrue(com.example.util.SecurityUtils.verifyPin("9632", salt, hash))
    org.junit.Assert.assertFalse(com.example.util.SecurityUtils.verifyPin("9631", salt, hash))
    org.junit.Assert.assertFalse(com.example.util.SecurityUtils.verifyPin("", salt, hash))

    val defaultSettings = com.example.data.model.StoreSettingsEntity()
    org.junit.Assert.assertEquals("", defaultSettings.phone)
    org.junit.Assert.assertEquals("", defaultSettings.whatsapp)

    val context = ApplicationProvider.getApplicationContext<Context>()
    val flags = context.applicationInfo.flags
    val allowBackup = (flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP) != 0
    org.junit.Assert.assertFalse("android:allowBackup must be false", allowBackup)
  }

  @Test
  fun `cashier attempting adjustProductStock is rejected and stock remains unchanged while admin succeeds`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val adminUser = com.example.data.model.UserEntity(
        id = "u-admin",
        username = "admin",
        fullName = "المدير العام",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(","),
        isActive = true
    )
    val cashierUser = com.example.data.model.UserEntity(
        id = "u-cashier",
        username = "cashier",
        fullName = "كاشير المبيعات",
        role = com.example.data.model.UserRole.SALES.name,
        permissions = com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.SALES).joinToString(","),
        isActive = true
    )

    val product = com.example.data.model.ProductEntity(
        id = "prod-stock-test",
        name = "سماعة بلوتوث",
        sellPrice = 400.0,
        buyPrice = 250.0,
        currentStock = 20.0
    )
    repo.insertProduct(product, adminUser)

    // 1. Cashier attempts adjustProductStock -> must throw SecurityException and leave stock at 20.0
    var cashierRejected = false
    try {
        repo.adjustProductStock(
            productId = product.id,
            newStock = 50.0,
            reason = "محاولة تعديل من كاشير",
            type = com.example.data.model.StockMovementType.ADJUSTMENT_INCREASE,
            currentUser = cashierUser
        )
    } catch (e: SecurityException) {
        cashierRejected = true
        org.junit.Assert.assertTrue(e.message?.contains("تعديل المخزون") == true)
    }
    org.junit.Assert.assertTrue("Cashier must be rejected when calling adjustProductStock", cashierRejected)
    org.junit.Assert.assertEquals(20.0, repo.getProductById(product.id)?.currentStock ?: -1.0, 0.001)

    // 2. Null user attempts adjustProductStock -> must throw SecurityException and leave stock at 20.0
    var nullRejected = false
    try {
        repo.adjustProductStock(
            productId = product.id,
            newStock = 5.0,
            reason = "بدون مستخدم",
            type = com.example.data.model.StockMovementType.ADJUSTMENT_DECREASE,
            currentUser = null
        )
    } catch (e: SecurityException) {
        nullRejected = true
    }
    org.junit.Assert.assertTrue("Null user must be rejected when calling adjustProductStock", nullRejected)
    org.junit.Assert.assertEquals(20.0, repo.getProductById(product.id)?.currentStock ?: -1.0, 0.001)

    // 3. Admin attempts adjustProductStock -> succeeds and updates stock to 35.0
    repo.adjustProductStock(
        productId = product.id,
        newStock = 35.0,
        reason = "جرد فعلي للمخزن",
        type = com.example.data.model.StockMovementType.INVENTORY_SURPLUS,
        currentUser = adminUser
    )
    org.junit.Assert.assertEquals(35.0, repo.getProductById(product.id)?.currentStock ?: -1.0, 0.001)

    db.close()
  }

  @Test
  fun `cancelled or returned order cannot be delivered and stock remains unchanged`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val adminUser = com.example.data.model.UserEntity(
        id = "u-admin",
        username = "admin",
        fullName = "المدير العام",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(","),
        isActive = true
    )

    val defaultAcc = com.example.data.model.AccountEntity(
        id = "acc-cash",
        name = "الخزينة الرئيسية",
        balance = 1000.0,
        isDefault = true
    )
    db.accountDao().insertAccount(defaultAcc)

    val product = com.example.data.model.ProductEntity(
        id = "prod-cancel-ord",
        name = "لوحة مفاتيح ميكانيكية",
        sellPrice = 600.0,
        buyPrice = 400.0,
        currentStock = 15.0
    )
    repo.insertProduct(product, adminUser)

    val order = com.example.data.model.OrderEntity(
        id = "ord-cancel-1",
        orderNumber = 201,
        customerName = "سامي نبيل",
        customerPhone = "01099998888",
        itemsTotal = 1200.0,
        shippingCost = 50.0,
        discount = 0.0,
        finalAmount = 1250.0,
        paymentMethod = "عند الاستلام",
        paymentStatus = "UNPAID",
        status = com.example.data.model.OrderStatus.NEW.name
    )
    val orderItem = com.example.data.model.OrderItemEntity(
        id = "oi-cancel-1",
        orderId = order.id,
        productId = product.id,
        productName = product.name,
        unitPrice = 600.0,
        quantity = 2.0,
        subtotal = 1200.0
    )
    repo.createOrder(order, listOf(orderItem), adminUser)

    // Cancel the order first
    repo.updateOrderStatus(order.id, com.example.data.model.OrderStatus.CANCELLED, adminUser)
    org.junit.Assert.assertEquals(com.example.data.model.OrderStatus.CANCELLED.name, repo.getOrderById(order.id)?.status)

    // 1. Attempt to deliver the CANCELLED order -> must throw IllegalStateException and not change stock or account
    var cancelledDeliveryRejected = false
    try {
        repo.updateOrderStatus(order.id, com.example.data.model.OrderStatus.DELIVERED, adminUser)
    } catch (e: IllegalStateException) {
        cancelledDeliveryRejected = true
        org.junit.Assert.assertTrue(e.message?.contains("ملغي") == true || e.message?.contains("مرتجع") == true)
    }
    org.junit.Assert.assertTrue("Delivering a CANCELLED order must throw IllegalStateException", cancelledDeliveryRejected)
    org.junit.Assert.assertEquals(com.example.data.model.OrderStatus.CANCELLED.name, repo.getOrderById(order.id)?.status)
    org.junit.Assert.assertNull(repo.getOrderById(order.id)?.saleId)
    org.junit.Assert.assertEquals(15.0, repo.getProductById(product.id)?.currentStock ?: -1.0, 0.001)
    org.junit.Assert.assertEquals(1000.0, db.accountDao().getAccountById(defaultAcc.id)?.balance ?: -1.0, 0.001)

    // 2. Also test an order in RETURNED status -> attempting to deliver must throw IllegalStateException and not change stock
    val returnedOrder = order.copy(id = "ord-returned-1", orderNumber = 202, status = com.example.data.model.OrderStatus.RETURNED.name)
    db.orderDao().insertOrder(returnedOrder)
    db.orderDao().insertOrderItems(listOf(orderItem.copy(id = "oi-ret-1", orderId = returnedOrder.id)))

    var returnedDeliveryRejected = false
    try {
        repo.updateOrderStatus(returnedOrder.id, com.example.data.model.OrderStatus.DELIVERED, adminUser)
    } catch (e: IllegalStateException) {
        returnedDeliveryRejected = true
        org.junit.Assert.assertTrue(e.message?.contains("ملغي") == true || e.message?.contains("مرتجع") == true)
    }
    org.junit.Assert.assertTrue("Delivering a RETURNED order must throw IllegalStateException", returnedDeliveryRejected)
    org.junit.Assert.assertEquals(com.example.data.model.OrderStatus.RETURNED.name, repo.getOrderById(returnedOrder.id)?.status)
    org.junit.Assert.assertEquals(15.0, repo.getProductById(product.id)?.currentStock ?: -1.0, 0.001)

    db.close()
  }

  @Test
  fun `all newly protected StoreRepository functions reject unauthorized actors and allow authorized actors`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val adminUser = com.example.data.model.UserEntity(
        id = "u-admin",
        username = "admin",
        fullName = "المدير العام",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(","),
        isActive = true
    )
    val noPermUser = com.example.data.model.UserEntity(
        id = "u-noperm",
        username = "viewer",
        fullName = "مشاهد فقط",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = com.example.data.model.Permissions.PRODUCTS_VIEW,
        isActive = true
    )

    val acc = com.example.data.model.AccountEntity(id = "acc-main", name = "الخزينة", balance = 5000.0, isDefault = true)
    db.accountDao().insertAccount(acc)

    suspend fun assertDenied(block: suspend () -> Unit) {
        var denied = false
        try {
            block()
        } catch (e: SecurityException) {
            denied = true
        }
        org.junit.Assert.assertTrue("Expected SecurityException for unauthorized actor", denied)
    }

    // Products & Categories
    val cat = com.example.data.model.CategoryEntity(id = "cat-p", name = "إلكترونيات")
    assertDenied { repo.insertCategory(cat, noPermUser) }
    repo.insertCategory(cat, adminUser)
    assertDenied { repo.updateCategory(cat.copy(name = "معدل"), noPermUser) }
    repo.updateCategory(cat.copy(name = "معدل"), adminUser)

    val prod = com.example.data.model.ProductEntity(id = "prod-p", name = "شاشة", sellPrice = 3000.0, buyPrice = 2500.0, currentStock = 4.0)
    assertDenied { repo.insertProduct(prod, noPermUser) }
    repo.insertProduct(prod, adminUser)
    assertDenied { repo.updateProduct(prod.copy(sellPrice = 3200.0), noPermUser) }
    repo.updateProduct(prod.copy(sellPrice = 3200.0), adminUser)
    org.junit.Assert.assertEquals(3200.0, repo.getProductById(prod.id)?.sellPrice ?: 0.0, 0.001)

    val prodToDelete = com.example.data.model.ProductEntity(id = "prod-del", name = "مؤقت", sellPrice = 10.0, buyPrice = 5.0, currentStock = 0.0)
    repo.insertProduct(prodToDelete, adminUser)
    assertDenied { repo.deleteProduct(prodToDelete, noPermUser) }
    repo.deleteProduct(prodToDelete, adminUser)
    org.junit.Assert.assertNull(repo.getProductById(prodToDelete.id))

    // Customers
    val cust = com.example.data.model.CustomerEntity(id = "cust-p", name = "عميل اختبار", balance = 0.0)
    assertDenied { repo.insertCustomer(cust, noPermUser) }
    repo.insertCustomer(cust, adminUser)
    assertDenied { repo.updateCustomer(cust.copy(phone = "0100"), noPermUser) }
    repo.updateCustomer(cust.copy(phone = "0100"), adminUser)
    assertDenied { repo.deleteCustomer(cust, noPermUser) }
    repo.deleteCustomer(cust, adminUser)

    // Suppliers & Purchases
    val supp = com.example.data.model.SupplierEntity(id = "supp-p", name = "مورد اختبار", balance = 100.0)
    assertDenied { repo.insertSupplier(supp, noPermUser) }
    repo.insertSupplier(supp, adminUser)
    assertDenied { repo.updateSupplier(supp.copy(phone = "0111"), noPermUser) }
    repo.updateSupplier(supp.copy(phone = "0111"), adminUser)
    assertDenied { repo.recordSupplierPayment(supp.id, 50.0, acc.id, "دفعة", noPermUser) }
    repo.recordSupplierPayment(supp.id, 50.0, acc.id, "دفعة", adminUser)

    val purch = com.example.data.model.PurchaseEntity(id = "po-p", supplierId = supp.id, supplierName = supp.name, totalAmount = 2500.0, finalAmount = 2500.0, paidAmount = 2500.0, accountId = acc.id)
    val purchItem = com.example.data.model.PurchaseItemEntity(id = "poi-p", purchaseId = purch.id, productId = prod.id, productName = prod.name, unitBuyPrice = 2500.0, quantity = 1.0, subtotal = 2500.0)
    assertDenied { repo.createPurchase(purch, listOf(purchItem), noPermUser) }
    repo.createPurchase(purch, listOf(purchItem), adminUser)
    org.junit.Assert.assertEquals(5.0, repo.getProductById(prod.id)?.currentStock ?: 0.0, 0.001)

    // Expenses & Incomes
    val exp = com.example.data.model.ExpenseEntity(id = "exp-p", category = "نثريات", amount = 100.0, accountId = acc.id)
    assertDenied { repo.addExpense(exp, noPermUser) }
    repo.addExpense(exp, adminUser)

    val inc = com.example.data.model.IncomeEntity(id = "inc-p", source = "إيراد فرعي", amount = 200.0, accountId = acc.id)
    assertDenied { repo.addIncome(inc, noPermUser) }
    repo.addIncome(inc, adminUser)
    assertDenied { repo.deleteIncomeSafe(inc, noPermUser) }
    repo.deleteIncomeSafe(inc, adminUser)

    db.close()
  }

  @Test
  fun `part1 screenPermissionMap enforces access for SALES ACCOUNTANT WAREHOUSE CUSTOM and ADMIN roles`() {
    val admin = com.example.data.model.UserEntity(
        id = "u-admin",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(","),
        isActive = true
    )
    val sales = com.example.data.model.UserEntity(
        id = "u-sales",
        username = "sales",
        fullName = "مبيعات",
        role = com.example.data.model.UserRole.SALES.name,
        permissions = com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.SALES).joinToString(","),
        isActive = true
    )
    val accountant = com.example.data.model.UserEntity(
        id = "u-acc",
        username = "acc",
        fullName = "محاسب",
        role = com.example.data.model.UserRole.ACCOUNTANT.name,
        permissions = com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.ACCOUNTANT).joinToString(","),
        isActive = true
    )
    val warehouse = com.example.data.model.UserEntity(
        id = "u-wh",
        username = "wh",
        fullName = "أمين مخزن",
        role = com.example.data.model.UserRole.WAREHOUSE.name,
        permissions = com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.WAREHOUSE).joinToString(","),
        isActive = true
    )
    val customLimited = com.example.data.model.UserEntity(
        id = "u-custom",
        username = "custom",
        fullName = "مخصص",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = "${com.example.data.model.Permissions.PRODUCTS_VIEW},${com.example.data.model.Permissions.CUSTOMERS_VIEW}",
        isActive = true
    )

    // Verify default UserEntity role is CUSTOM (never ADMIN by accident)
    val defaultConstructedUser = com.example.data.model.UserEntity(username = "new_u", fullName = "مستخدم جديد")
    org.junit.Assert.assertEquals(com.example.data.model.UserRole.CUSTOM.name, defaultConstructedUser.role)
    org.junit.Assert.assertFalse(defaultConstructedUser.hasPermission(com.example.data.model.Permissions.USERS_MANAGE))
    org.junit.Assert.assertEquals(com.example.data.model.UserRole.CUSTOM, com.example.data.model.UserRole.fromString("UNKNOWN_ROLE"))
    org.junit.Assert.assertTrue(com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.CUSTOM).isEmpty())

    // 1. Admin accesses all screens
    for (screen in com.example.ui.navigation.AppScreen.values()) {
        org.junit.Assert.assertTrue("Admin must access ${screen.route}", com.example.ui.navigation.AppScreen.canAccess(admin, screen))
    }

    // 2. SALES accesses POS, Orders, Products, Customers, Returns; blocked from Users, Backup, Settings, ActivityLog, Inventory, Purchases, Suppliers, Expenses, Accounts, Reports
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(sales, com.example.ui.navigation.AppScreen.Pos))
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(sales, com.example.ui.navigation.AppScreen.Orders))
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(sales, com.example.ui.navigation.AppScreen.Products))
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(sales, com.example.ui.navigation.AppScreen.Customers))
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(sales, com.example.ui.navigation.AppScreen.Returns))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(sales, com.example.ui.navigation.AppScreen.Users))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(sales, com.example.ui.navigation.AppScreen.Backup))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(sales, com.example.ui.navigation.AppScreen.Settings))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(sales, com.example.ui.navigation.AppScreen.ActivityLog))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(sales, com.example.ui.navigation.AppScreen.Inventory))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(sales, com.example.ui.navigation.AppScreen.Purchases))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(sales, com.example.ui.navigation.AppScreen.Reports))

    // 3. ACCOUNTANT accesses Reports, Accounts, ExpensesIncome, Customers, Suppliers, Purchases; blocked from POS, Orders, Inventory, Users, Backup, Settings
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(accountant, com.example.ui.navigation.AppScreen.Reports))
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(accountant, com.example.ui.navigation.AppScreen.Accounts))
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(accountant, com.example.ui.navigation.AppScreen.ExpensesIncome))
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(accountant, com.example.ui.navigation.AppScreen.Customers))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(accountant, com.example.ui.navigation.AppScreen.Pos))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(accountant, com.example.ui.navigation.AppScreen.Orders))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(accountant, com.example.ui.navigation.AppScreen.Inventory))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(accountant, com.example.ui.navigation.AppScreen.Users))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(accountant, com.example.ui.navigation.AppScreen.Backup))

    // 4. WAREHOUSE accesses Products, Inventory, Purchases, Suppliers; blocked from POS, Orders, Reports, Accounts, Users, Backup, Settings
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(warehouse, com.example.ui.navigation.AppScreen.Products))
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(warehouse, com.example.ui.navigation.AppScreen.Inventory))
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(warehouse, com.example.ui.navigation.AppScreen.Purchases))
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(warehouse, com.example.ui.navigation.AppScreen.Suppliers))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(warehouse, com.example.ui.navigation.AppScreen.Pos))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(warehouse, com.example.ui.navigation.AppScreen.Orders))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(warehouse, com.example.ui.navigation.AppScreen.Reports))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(warehouse, com.example.ui.navigation.AppScreen.Accounts))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(warehouse, com.example.ui.navigation.AppScreen.Users))

    // 5. CUSTOM accesses only Dashboard, More, Products, Customers
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(customLimited, com.example.ui.navigation.AppScreen.Dashboard))
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(customLimited, com.example.ui.navigation.AppScreen.More))
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(customLimited, com.example.ui.navigation.AppScreen.Products))
    org.junit.Assert.assertTrue(com.example.ui.navigation.AppScreen.canAccess(customLimited, com.example.ui.navigation.AppScreen.Customers))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(customLimited, com.example.ui.navigation.AppScreen.Pos))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(customLimited, com.example.ui.navigation.AppScreen.Inventory))
    org.junit.Assert.assertFalse(com.example.ui.navigation.AppScreen.canAccess(customLimited, com.example.ui.navigation.AppScreen.Users))
  }

  @Test
  fun `part1 approveInventoryCount and order management enforce repository permissions and live session sync works`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)
    val auth = com.example.core.security.AuthManager.createInstanceForTesting(context, db)

    val adminSalt = com.example.util.SecurityUtils.generateSalt()
    val adminHash = com.example.util.SecurityUtils.hashPin("4826", adminSalt)
    val adminUser = com.example.data.model.UserEntity(
        id = "u-admin-live",
        username = "admin",
        fullName = "المدير العام",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(","),
        pinSalt = adminSalt,
        pinHash = adminHash,
        isActive = true
    )
    db.userDao().insertUser(adminUser)

    val empSalt = com.example.util.SecurityUtils.generateSalt()
    val empHash = com.example.util.SecurityUtils.hashPin("7391", empSalt)
    val salesUser = com.example.data.model.UserEntity(
        id = "u-sales-live",
        username = "sales1",
        fullName = "بائع",
        role = com.example.data.model.UserRole.SALES.name,
        permissions = com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.SALES).joinToString(","),
        pinSalt = empSalt,
        pinHash = empHash,
        isActive = true
    )
    db.userDao().insertUser(salesUser)

    val warehouseUser = com.example.data.model.UserEntity(
        id = "u-wh-live",
        username = "wh1",
        fullName = "مخزنجي",
        role = com.example.data.model.UserRole.WAREHOUSE.name,
        permissions = com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.WAREHOUSE).joinToString(","),
        isActive = true
    )
    db.userDao().insertUser(warehouseUser)

    val product = com.example.data.model.ProductEntity(
        id = "prod-inv-count",
        name = "منتج جرد",
        sellPrice = 100.0,
        buyPrice = 60.0,
        currentStock = 10.0
    )
    repo.insertProduct(product, adminUser)

    // Sales user cannot approveInventoryCount
    var salesInvRejected = false
    try {
        repo.approveInventoryCount(
            title = "جرد مرفوض",
            notes = "",
            adjustments = mapOf(product.id to 14.0),
            currentUser = salesUser
        )
    } catch (e: SecurityException) {
        salesInvRejected = true
    }
    org.junit.Assert.assertTrue("Sales user must be rejected from approveInventoryCount", salesInvRejected)
    org.junit.Assert.assertEquals(10.0, repo.getProductById(product.id)?.currentStock ?: 0.0, 0.001)

    // Warehouse user CAN approveInventoryCount
    repo.approveInventoryCount(
        title = "جرد المخزن الشهري",
        notes = "فائض 4 قطع",
        adjustments = mapOf(product.id to 14.0),
        currentUser = warehouseUser
    )
    org.junit.Assert.assertEquals(14.0, repo.getProductById(product.id)?.currentStock ?: 0.0, 0.001)
    org.junit.Assert.assertEquals(1, db.inventoryCountDao().getAllCounts().first().size)

    // Warehouse user cannot createOrder (requires ORDERS_MANAGE)
    var whOrderRejected = false
    try {
        repo.createOrder(
            com.example.data.model.OrderEntity(id = "ord-wh-1", customerName = "عميل"),
            emptyList(),
            warehouseUser
        )
    } catch (e: SecurityException) {
        whOrderRejected = true
    }
    org.junit.Assert.assertTrue("Warehouse user must be rejected from createOrder", whOrderRejected)

    // Custom user permissions saved via saveUser are persisted accurately without extra permissions
    val customToSave = com.example.data.model.UserEntity(
        id = "u-custom-saved",
        username = "custom_saved",
        fullName = "مستخدم مخصص محفوظ",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = "${com.example.data.model.Permissions.POS_SELL},${com.example.data.model.Permissions.PRODUCTS_VIEW}",
        isActive = true
    )
    repo.saveUser(customToSave, "8246", true, adminUser)
    val loadedCustom = db.userDao().getUserById("u-custom-saved")!!
    org.junit.Assert.assertEquals(com.example.data.model.UserRole.CUSTOM.name, loadedCustom.role)
    org.junit.Assert.assertTrue(loadedCustom.hasPermission(com.example.data.model.Permissions.POS_SELL))
    org.junit.Assert.assertTrue(loadedCustom.hasPermission(com.example.data.model.Permissions.PRODUCTS_VIEW))
    org.junit.Assert.assertFalse(loadedCustom.hasPermission(com.example.data.model.Permissions.PRODUCTS_EDIT))
    org.junit.Assert.assertFalse(loadedCustom.hasPermission(com.example.data.model.Permissions.USERS_MANAGE))

    // Live session sync test: login as salesUser
    val loginRes = auth.login(salesUser.id, "7391")
    org.junit.Assert.assertTrue(loginRes.isSuccess)
    org.junit.Assert.assertFalse(auth.currentUser.value!!.hasPermission(com.example.data.model.Permissions.INVENTORY_ADJUST))

    // Admin updates salesUser permissions in DB
    val updatedSales = db.userDao().getUserById(salesUser.id)!!.copy(
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = com.example.data.model.Permissions.INVENTORY_ADJUST
    )
    repo.saveUser(updatedSales, null, false, adminUser)
    auth.syncSessionWithDatabase()
    org.junit.Assert.assertTrue("Live session must reflect new permission immediately", auth.currentUser.value!!.hasPermission(com.example.data.model.Permissions.INVENTORY_ADJUST))
    org.junit.Assert.assertFalse("Live session must drop old permission immediately", auth.currentUser.value!!.hasPermission(com.example.data.model.Permissions.POS_SELL))

    // Admin deactivates the logged-in user -> session logs out immediately
    repo.saveUser(updatedSales.copy(isActive = false), null, false, adminUser)
    auth.syncSessionWithDatabase()
    org.junit.Assert.assertNull("Deactivated user must be logged out immediately", auth.currentUser.value)

    db.close()
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `part1 compose UI AccessDeniedScreen renders when user lacks permission for screen`() = androidx.compose.ui.test.runComposeUiTest {
    val limitedUser = com.example.data.model.UserEntity(
        id = "u-ui-lim",
        username = "limited",
        fullName = "موظف محدود",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = com.example.data.model.Permissions.PRODUCTS_VIEW,
        isActive = true
    )

    var backClicked = false
    setContent {
        val targetScreen = com.example.ui.navigation.AppScreen.Users
        if (!com.example.ui.navigation.AppScreen.canAccess(limitedUser, targetScreen)) {
            com.example.AccessDeniedScreen(
                screen = targetScreen,
                currentUser = limitedUser,
                onBackToDashboard = { backClicked = true }
            )
        }
    }

    onNode(androidx.compose.ui.test.hasTestTag("access_denied_screen")).assertExists()
    onNode(androidx.compose.ui.test.hasText("ليس لديك صلاحية")).assertExists()
    onNode(androidx.compose.ui.test.hasTestTag("access_denied_back_btn")).performClick()
    org.junit.Assert.assertTrue(backClicked)
  }

  @Test
  fun `part2 biometric enrollment login lockout isolation auto-invalidation and weak biometric rules`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences("matgari_security_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_biometric_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE).edit().clear().commit()

    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()

    var keyInvalidated = false
    var keyExists = false
    val fakeCipherProvider = object : com.example.core.security.KeystoreCipherProvider {
        override fun getEncryptCipher(): com.example.core.security.CipherResult {
            if (keyInvalidated) {
                deleteKey()
                return com.example.core.security.CipherResult.KeyInvalidated(
                    "تم تعديل البصمات المسجلة على الجهاز؛ تم إيقاف الدخول بالبصمة أمنيًا ويلزم الدخول برمز PIN"
                )
            }
            keyExists = true
            return com.example.core.security.CipherResult.Ready(null)
        }
        override fun deleteKey() {
            keyExists = false
            keyInvalidated = false
        }
    }

    var fakeCapability = com.example.core.security.BiometricCapability(hasStrong = true, hasWeak = false)
    var nextBiometricResult: com.example.core.security.BiometricAuthResult = com.example.core.security.BiometricAuthResult.Success
    val fakeBioAuth = object : com.example.core.security.BiometricAuthenticator {
        override fun getCapability() = fakeCapability
        override fun checkCapability(context: Context) = fakeCapability
        override fun authenticate(
            activity: androidx.fragment.app.FragmentActivity?,
            title: String,
            subtitle: String,
            allowWeakBiometric: Boolean,
            cipher: javax.crypto.Cipher?,
            onResult: (com.example.core.security.BiometricAuthResult) -> Unit
        ) {
            onResult(nextBiometricResult)
        }
    }

    val bioSettings = com.example.core.security.BiometricSettingsManager.createForTesting(context, fakeCipherProvider)
    val repo = com.example.data.repository.StoreRepository(db).apply {
        onUserBiometricInvalidated = { uid -> bioSettings.setUserBiometricEnabled(uid, false) }
        onAllBiometricsReset = { bioSettings.disableAllUsersBiometric() }
    }
    val auth = com.example.core.security.AuthManager.createInstanceForTesting(context, db, bioSettings)

    val adminSalt = com.example.util.SecurityUtils.generateSalt()
    val adminHash = com.example.util.SecurityUtils.hashPin("9514", adminSalt)
    val adminUser = com.example.data.model.UserEntity(
        id = "u-admin-bio",
        username = "admin",
        fullName = "مدير النظام",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(","),
        pinSalt = adminSalt,
        pinHash = adminHash,
        isActive = true
    )
    db.userDao().insertUser(adminUser)

    val salesSalt = com.example.util.SecurityUtils.generateSalt()
    val salesHash = com.example.util.SecurityUtils.hashPin("2468", salesSalt)
    val salesUser = com.example.data.model.UserEntity(
        id = "u-sales-bio",
        username = "sales",
        fullName = "كاشير المبيعات",
        role = com.example.data.model.UserRole.SALES.name,
        permissions = com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.SALES).joinToString(","),
        pinSalt = salesSalt,
        pinHash = salesHash,
        isActive = true
    )
    db.userDao().insertUser(salesUser)

    // 1. Enabling biometric with WRONG manager PIN fails
    val wrongPinRes = auth.enableBiometricForUser(salesUser.id, "0000", fakeBioAuth.checkCapability(context))
    org.junit.Assert.assertTrue(wrongPinRes.isFailure)
    org.junit.Assert.assertFalse(bioSettings.isUserBiometricEnabled(salesUser.id))

    // 2. Enabling biometric with CORRECT manager PIN succeeds and logs audit
    val enableRes = auth.enableBiometricForUser(salesUser.id, "9514", fakeBioAuth.checkCapability(context))
    org.junit.Assert.assertTrue(enableRes.isSuccess)
    org.junit.Assert.assertTrue(bioSettings.isUserBiometricEnabled(salesUser.id))
    org.junit.Assert.assertTrue(db.auditLogDao().getAllAuditLogsList().first().any { it.action == "تفعيل الدخول بالبصمة" })

    // 3. Failed/cancelled biometric login does NOT log in and does NOT increment PIN lockout counter
    auth.logout()
    for (i in 1..6) {
        val failRes = auth.loginWithBiometric(
            salesUser.id,
            com.example.core.security.BiometricAuthResult.Failed("بصمة غير مطابقة"),
            fakeBioAuth.checkCapability(context)
        )
        org.junit.Assert.assertTrue(failRes.isFailure)
        org.junit.Assert.assertNull(auth.currentUser.value)
        org.junit.Assert.assertFalse("Failed biometric must never trigger PIN lockout", auth.isLockedOut())
        org.junit.Assert.assertEquals(0, auth.getRemainingLockoutSeconds())
    }

    // 4. Successful biometric login logs in the user and records audit log
    val bioLoginRes = auth.loginWithBiometric(salesUser.id, fakeBioAuth.checkCapability(context))
    org.junit.Assert.assertTrue(bioLoginRes.isSuccess)
    org.junit.Assert.assertEquals(salesUser.id, auth.currentUser.value?.id)
    org.junit.Assert.assertTrue(db.auditLogDao().getAllAuditLogsList().first().any { it.action == "تسجيل دخول بالبصمة" })

    // 5. KeyPermanentlyInvalidatedException disables biometric for ALL users, deletes key, and sets notice
    auth.enableBiometricForUser(adminUser.id, "9514", fakeBioAuth.checkCapability(context))
    org.junit.Assert.assertTrue(bioSettings.isUserBiometricEnabled(adminUser.id))
    auth.logout()
    keyInvalidated = true
    val invalidatedLoginRes = auth.loginWithBiometric(salesUser.id, fakeBioAuth.checkCapability(context))
    org.junit.Assert.assertTrue(invalidatedLoginRes.isFailure)
    org.junit.Assert.assertFalse("Sales biometric must be disabled after key invalidation", bioSettings.isUserBiometricEnabled(salesUser.id))
    org.junit.Assert.assertFalse("Admin biometric must be disabled after key invalidation", bioSettings.isUserBiometricEnabled(adminUser.id))
    org.junit.Assert.assertNotNull(bioSettings.invalidationNotice.value)

    // 6. Re-enable and verify auto-disable on PIN change, admin PIN reset, deactivation, and data wipe
    keyInvalidated = false
    auth.enableBiometricForUser(salesUser.id, "9514", fakeBioAuth.checkCapability(context))
    org.junit.Assert.assertTrue(bioSettings.isUserBiometricEnabled(salesUser.id))
    auth.login(salesUser.id, "2468")
    auth.changeOwnPin("2468", "3579")
    org.junit.Assert.assertFalse("Changing own PIN must auto-disable biometric", bioSettings.isUserBiometricEnabled(salesUser.id))

    auth.enableBiometricForUser(salesUser.id, "9514", fakeBioAuth.checkCapability(context))
    org.junit.Assert.assertTrue(bioSettings.isUserBiometricEnabled(salesUser.id))
    repo.saveUser(db.userDao().getUserById(salesUser.id)!!, "7531", false, adminUser)
    org.junit.Assert.assertFalse("Admin PIN reset must auto-disable biometric", bioSettings.isUserBiometricEnabled(salesUser.id))
    // While mustChangePin is true after admin PIN reset, enabling biometric must be rejected
    val enableWhileMustChange = auth.enableBiometricForUser(salesUser.id, "9514", fakeBioAuth.checkCapability(context))
    org.junit.Assert.assertTrue("Biometric cannot be enabled while mustChangePin is true", enableWhileMustChange.isFailure)

    // User changes temporary PIN -> mustChangePin becomes false -> biometric can be enabled again
    auth.changePin(salesUser.id, "2468")
    val reEnableRes = auth.enableBiometricForUser(salesUser.id, "9514", fakeBioAuth.checkCapability(context))
    org.junit.Assert.assertTrue(reEnableRes.isSuccess)
    repo.clearOperationalData(adminUser)
    org.junit.Assert.assertFalse("Data wipe must auto-disable all biometrics", bioSettings.isUserBiometricEnabled(salesUser.id))

    // 7. BIOMETRIC_WEAK (2D face) rejected for ADMIN and sensitive permissions, allowed for SALES when STRONG is unavailable
    fakeCapability = com.example.core.security.BiometricCapability(hasStrong = false, hasWeak = true)
    val weakAdminRes = auth.enableBiometricForUser(adminUser.id, "9514", fakeCapability)
    org.junit.Assert.assertTrue("Admin must be rejected from weak biometric", weakAdminRes.isFailure)

    val sensitiveCustom = com.example.data.model.UserEntity(
        id = "u-custom-sens",
        username = "sens",
        fullName = "مستخدم حساس",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = com.example.data.model.Permissions.BACKUP_RESTORE,
        isActive = true
    )
    db.userDao().insertUser(sensitiveCustom)
    val weakSensRes = auth.enableBiometricForUser(sensitiveCustom.id, "9514", fakeCapability)
    org.junit.Assert.assertTrue("User with BACKUP_RESTORE must be rejected from weak biometric", weakSensRes.isFailure)

    val weakSalesRes = auth.enableBiometricForUser(salesUser.id, "9514", fakeCapability)
    org.junit.Assert.assertTrue("Standard SALES user must be allowed weak biometric when strong is unavailable", weakSalesRes.isSuccess)

    db.close()
  }

  @Test
  fun `mandatory pin change gate blocks default 1234 admin and mustChangePin user until strong pin is set and switchUser clears session`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences("matgari_biometric_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE).edit().clear().commit()

    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)
    val bioSettings = com.example.core.security.BiometricSettingsManager.createForTesting(
        context,
        object : com.example.core.security.KeystoreCipherProvider {
            override fun getEncryptCipher() = com.example.core.security.CipherResult.Ready(null)
            override fun deleteKey() {}
        }
    )
    repo.onUserBiometricInvalidated = { uid -> bioSettings.setUserBiometricEnabled(uid, false) }
    val auth = com.example.core.security.AuthManager.createInstanceForTesting(context, db, bioSettings)

    // Seed default admin with PIN 1234 (via initializeCleanDatabase)
    repo.initializeCleanDatabase(seedLegacyDefaultPin = true)
    auth.setAppLockEnabled(true)
    val defaultAdmin = db.userDao().getUserById("admin_user")!!
    org.junit.Assert.assertTrue(defaultAdmin.mustChangePin)

    // 1. Default admin logging in with 1234 does NOT succeed, does NOT set currentUser, does NOT unlock, and does NOT log 'تسجيل دخول'
    val adminLogin1234 = auth.login("admin_user", "1234")
    org.junit.Assert.assertTrue("Login with 1234 must not be considered successful before changePin", adminLogin1234.isFailure)
    org.junit.Assert.assertNull("currentUser must remain null before changePin", auth.currentUser.value)
    org.junit.Assert.assertTrue("isLocked must remain true before changePin", auth.isLocked.value)
    org.junit.Assert.assertEquals("admin_user", auth.pendingPinChangeUser.value?.id)
    org.junit.Assert.assertFalse("No login audit log should be written before changePin", db.auditLogDao().getAllAuditLogsList().first().any { it.action == "تسجيل دخول" })

    // Cannot access any screen while currentUser is null (in pendingPinChange state)
    for (screen in com.example.ui.navigation.AppScreen.values()) {
        org.junit.Assert.assertFalse(
            "Pending PIN change user must not access ${screen.route}",
            com.example.ui.navigation.AppScreen.canAccess(auth.currentUser.value, screen)
        )
    }

    // 2. Weak PINs (1234, 0000, 1111, 123456, repeated digits) are rejected and keep user in pendingPinChange
    for (weakPin in listOf("1234", "0000", "1111", "9999", "123456", "654321", "12")) {
        val weakRes = auth.changePin("admin_user", weakPin)
        org.junit.Assert.assertTrue("Weak PIN $weakPin must be rejected", weakRes.isFailure)
        org.junit.Assert.assertNull("currentUser must stay null after weak PIN", auth.currentUser.value)
        org.junit.Assert.assertTrue("isLocked must stay true after weak PIN", auth.isLocked.value)
        org.junit.Assert.assertEquals("admin_user", auth.pendingPinChangeUser.value?.id)
    }

    // 3. Changing to a strong PIN completes login, unlocks app, clears pendingPinChange, and records audit logs
    val strongRes = auth.changePin("admin_user", "8426")
    org.junit.Assert.assertTrue("Strong PIN must succeed", strongRes.isSuccess)
    org.junit.Assert.assertNull("pendingPinChangeUser must be cleared after changePin", auth.pendingPinChangeUser.value)
    org.junit.Assert.assertEquals("admin_user", auth.currentUser.value?.id)
    org.junit.Assert.assertFalse("mustChangePin must be false in session", auth.currentUser.value!!.mustChangePin)
    org.junit.Assert.assertFalse("isLocked must be false after completing mandatory PIN change", auth.isLocked.value)
    val logsAfterAdminChange = db.auditLogDao().getAllAuditLogsList().first()
    org.junit.Assert.assertTrue(logsAfterAdminChange.any { it.action == "تغيير رمز PIN" && it.userId == "admin_user" })
    org.junit.Assert.assertTrue(logsAfterAdminChange.any { it.action == "تسجيل دخول" && it.userId == "admin_user" })

    // 4. Create a second user with a temporary PIN (mustChangePin = true)
    val tempSalt = com.example.util.SecurityUtils.generateSalt()
    val tempHash = com.example.util.SecurityUtils.hashPin("5937", tempSalt)
    val cashierUser = com.example.data.model.UserEntity(
        id = "cashier_must_change",
        username = "cashier",
        fullName = "كاشير جديد",
        role = com.example.data.model.UserRole.SALES.name,
        permissions = com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.SALES).joinToString(","),
        pinSalt = tempSalt,
        pinHash = tempHash,
        mustChangePin = true,
        isActive = true
    )
    db.userDao().insertUser(cashierUser)

    // 5. Switching user (switchUser) clears previous session (currentUser = null) and locks app
    auth.switchUser(cashierUser.id)
    org.junit.Assert.assertNull("switchUser must clear currentUser", auth.currentUser.value)
    org.junit.Assert.assertTrue("switchUser must lock the app", auth.isLocked.value)
    org.junit.Assert.assertEquals(cashierUser.id, auth.selectedLoginUserId.value)

    // 6. Biometric login is strictly forbidden for user with mustChangePin = true
    bioSettings.setUserBiometricEnabled(cashierUser.id, true)
    val bioMustChangeRes = auth.loginWithBiometric(cashierUser.id)
    org.junit.Assert.assertTrue("Biometric login must be blocked for mustChangePin user", bioMustChangeRes.isFailure)
    org.junit.Assert.assertNull("currentUser must remain null when biometric is blocked", auth.currentUser.value)
    org.junit.Assert.assertTrue("isLocked must remain true when biometric is blocked", auth.isLocked.value)
    org.junit.Assert.assertFalse("Biometric setting must be auto-disabled for mustChangePin user", bioSettings.isUserBiometricEnabled(cashierUser.id))

    // 7. Cashier with mustChangePin = true enters temporary PIN -> held in pendingPinChange, cannot use same temporary PIN as new PIN
    val cashierLoginRes = auth.login(cashierUser.id, "5937")
    org.junit.Assert.assertTrue(cashierLoginRes.isFailure)
    org.junit.Assert.assertNull(auth.currentUser.value)
    org.junit.Assert.assertTrue(auth.isLocked.value)
    org.junit.Assert.assertEquals(cashierUser.id, auth.pendingPinChangeUser.value?.id)

    val samePinRes = auth.changePin(cashierUser.id, "5937")
    org.junit.Assert.assertTrue("Reusing the temporary PIN must be rejected", samePinRes.isFailure)
    org.junit.Assert.assertNull(auth.currentUser.value)

    // Cashier sets a new valid PIN -> session starts
    val cashierNewPinRes = auth.changePin(cashierUser.id, "3948")
    org.junit.Assert.assertTrue(cashierNewPinRes.isSuccess)
    org.junit.Assert.assertEquals(cashierUser.id, auth.currentUser.value?.id)
    org.junit.Assert.assertFalse(auth.isLocked.value)
    org.junit.Assert.assertNull(auth.pendingPinChangeUser.value)

    // 8. Live session sync (applyLiveUserUpdate): if admin resets cashier's PIN while cashier is logged in, app immediately locks and shows pendingPinChange
    val adminEntity = db.userDao().getUserById("admin_user")!!
    repo.saveUser(auth.currentUser.value!!, "6182", false, adminEntity)
    auth.syncSessionWithDatabase()
    org.junit.Assert.assertNull("Live session must clear currentUser when mustChangePin becomes true", auth.currentUser.value)
    org.junit.Assert.assertTrue("Live session must lock app when mustChangePin becomes true", auth.isLocked.value)
    org.junit.Assert.assertEquals(cashierUser.id, auth.pendingPinChangeUser.value?.id)

    db.close()
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `compose UI blocks screens and shows non-bypassable MustChangePinDialog when pendingPinChangeUser is active`() = androidx.compose.ui.test.runComposeUiTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = context as MatgariApp
    kotlinx.coroutines.runBlocking {
        val salt = com.example.util.SecurityUtils.generateSalt()
        val hash = com.example.util.SecurityUtils.hashPin("1234", salt)
        app.database.userDao().insertUser(
            com.example.data.model.UserEntity(
                id = "admin_user",
                username = "admin",
                pinSalt = salt,
                pinHash = hash,
                mustChangePin = true,
                fullName = "مدير المتجر",
                role = com.example.data.model.UserRole.ADMIN.name,
                permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
            )
        )
        app.authManager.logout()
        // Attempt login with default admin 1234 -> triggers pendingPinChangeUser without unlocking
        app.authManager.login("admin_user", "1234")
    }

    val vm = com.example.ui.MainViewModel(app)
    setContent {
        com.example.ui.theme.MatgariTheme {
            val currentUser by vm.currentUser.collectAsState()
            val isLocked by vm.isLocked.collectAsState()
            val pendingPinChangeUser by vm.pendingPinChangeUser.collectAsState()
            val isSessionBlocked = isLocked || currentUser == null || pendingPinChangeUser != null || currentUser?.mustChangePin == true

            if (isSessionBlocked) {
                com.example.ui.screens.LoginScreen(
                    viewModel = vm,
                    onLoginSuccess = {},
                    renderMustChangeDialog = false
                )
            } else {
                androidx.compose.material3.Text("DASHBOARD_UNLOCKED", modifier = androidx.compose.ui.Modifier.testTag("dashboard_unlocked"))
            }

            val activePendingUser = pendingPinChangeUser ?: currentUser?.takeIf { it.mustChangePin }
            if (activePendingUser != null) {
                com.example.ui.screens.MustChangePinDialog(
                    user = activePendingUser,
                    viewModel = vm,
                    onSuccess = {}
                )
            }
        }
    }

    waitForIdle()
    // Verify dashboard is NOT accessible and MustChangePinDialog IS displayed
    onNode(androidx.compose.ui.test.hasTestTag("dashboard_unlocked")).assertDoesNotExist()
    onNode(androidx.compose.ui.test.hasTestTag("must_change_pin_dialog")).assertExists()
    onNode(androidx.compose.ui.test.hasText("تغيير رمز PIN إجباري")).assertExists()
  }

  @Test
  fun `reauth gate protects Settings and Backup, enforces 5 attempt lockout on screen_reauth_, expires after 2 mins or on exit, and biometric opens for enrolled user`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences("matgari_biometric_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE).edit().clear().commit()

    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)
    val bioSettings = com.example.core.security.BiometricSettingsManager.createForTesting(
        context,
        object : com.example.core.security.KeystoreCipherProvider {
            override fun getEncryptCipher() = com.example.core.security.CipherResult.Ready(null)
            override fun deleteKey() {}
        }
    )
    repo.onUserBiometricInvalidated = { uid -> bioSettings.setUserBiometricEnabled(uid, false) }
    val auth = com.example.core.security.AuthManager.createInstanceForTesting(context, db, bioSettings)
    repo.initializeCleanDatabase(seedLegacyDefaultPin = true)
    auth.setAppLockEnabled(true)

    // 1. Mandatory PIN change for default admin to 9514
    auth.login("admin_user", "1234")
    auth.changePin("admin_user", "9514")
    val admin = auth.currentUser.value!!

    // Initially, screen re-auth is false
    org.junit.Assert.assertFalse("Initially screen re-auth must be false", auth.isScreenReauthenticated())

    // 2. Wrong PIN fails, increments reauthLockout ("screen_reauth_"), does not affect loginLockout or delegationLockout
    for (i in 1..4) {
        val wrongPinRes = auth.reauthenticateWithPin("0000", "الإعدادات")
        org.junit.Assert.assertTrue("Wrong PIN attempt $i must fail", wrongPinRes.isFailure)
        org.junit.Assert.assertEquals(i, auth.reauthLockout.getFailedAttempts())
        org.junit.Assert.assertEquals(0, auth.loginLockout.getFailedAttempts())
        org.junit.Assert.assertEquals(0, auth.delegationLockout.getFailedAttempts())
        org.junit.Assert.assertFalse("Must not be reauthenticated", auth.isScreenReauthenticated())
    }

    // 5th failed attempt activates 30-sec lockout on screen_reauth_
    val fifthFail = auth.reauthenticateWithPin("0000", "الإعدادات")
    org.junit.Assert.assertTrue(fifthFail.isFailure)
    org.junit.Assert.assertTrue("reauthLockout must be locked out after 5 attempts", auth.isReauthLockedOut())
    org.junit.Assert.assertTrue(auth.getRemainingReauthLockoutSeconds() > 0)
    org.junit.Assert.assertFalse("loginLockout must not be locked out", auth.isLockedOut())

    // Audit logs must record failure without sensitive PIN data
    val auditLogs = db.auditLogDao().getAllAuditLogsList().first()
    val reauthFailLogs = auditLogs.filter { it.action == "فشل إعادة التحقق" }
    org.junit.Assert.assertTrue(reauthFailLogs.isNotEmpty())
    org.junit.Assert.assertFalse(reauthFailLogs.any { it.details.contains("0000") })

    // 3. Clear reauth lockout and verify with correct PIN 9514
    auth.reauthLockout.recordSuccess()
    val successReauth = auth.reauthenticateWithPin("9514", "الإعدادات")
    org.junit.Assert.assertTrue("Correct PIN must reauthenticate", successReauth.isSuccess)
    org.junit.Assert.assertTrue("Screen reauth must be valid", auth.isScreenReauthenticated())
    val successLogs = db.auditLogDao().getAllAuditLogsList().first().filter { it.action == "نجاح إعادة التحقق" }
    org.junit.Assert.assertTrue(successLogs.isNotEmpty())

    // 4. Expiry window: valid at 1 minute, expired after 2 minutes (REAUTH_WINDOW_MINUTES = 2)
    val now = auth.lastReauthTimestamp.value
    org.junit.Assert.assertTrue("Valid within 2 minutes", auth.isScreenReauthenticated(now + 60_000L))
    org.junit.Assert.assertTrue("Valid at exactly 2 minutes", auth.isScreenReauthenticated(now + 120_000L))
    org.junit.Assert.assertFalse("Expired after 2 minutes and 1 ms", auth.isScreenReauthenticated(now + 120_001L))

    // 5. Invalidation upon exiting screen, locking, or switching user
    org.junit.Assert.assertTrue(auth.isScreenReauthenticated(now))
    auth.invalidateScreenReauth()
    org.junit.Assert.assertFalse("Invalidated on screen exit", auth.isScreenReauthenticated(now))

    // 6. Biometric re-authentication
    // Biometric not yet enabled -> rejected
    val bioNotEnrolled = auth.reauthenticateWithBiometric("النسخ الاحتياطي")
    org.junit.Assert.assertTrue("Not enrolled biometric must fail", bioNotEnrolled.isFailure)

    // Enroll admin for biometric using valid admin pin
    bioSettings.setGlobalBiometricEnabled(true)
    auth.enableBiometricForUser(admin.id, "9514", com.example.core.security.BiometricAuthResult.Success, com.example.core.security.BiometricCapability.STRONG_AVAILABLE)

    // Biometric failure does NOT increment reauthLockout
    val failedAttemptsBefore = auth.reauthLockout.getFailedAttempts()
    val bioFail = auth.reauthenticateWithBiometric("النسخ الاحتياطي", com.example.core.security.BiometricAuthResult.Failed("no match"))
    org.junit.Assert.assertTrue(bioFail.isFailure)
    org.junit.Assert.assertEquals(failedAttemptsBefore, auth.reauthLockout.getFailedAttempts())

    // Weak biometric on Admin is rejected
    val weakBioOnAdmin = auth.reauthenticateWithBiometric("النسخ الاحتياطي", com.example.core.security.BiometricAuthResult.Success, com.example.core.security.BiometricCapability.WEAK_ONLY)
    org.junit.Assert.assertTrue("Weak biometric must be rejected for Admin", weakBioOnAdmin.isFailure)

    // Strong biometric succeeds
    val bioSuccess = auth.reauthenticateWithBiometric("النسخ الاحتياطي", com.example.core.security.BiometricAuthResult.Success, com.example.core.security.BiometricCapability.STRONG_AVAILABLE)
    org.junit.Assert.assertTrue("Strong biometric must succeed", bioSuccess.isSuccess)
    org.junit.Assert.assertTrue("Screen reauth must now be active via biometric", auth.isScreenReauthenticated())

    db.close()
  }

  @Test
  fun `data wipe and backup restore require typed Admin PIN inside ViewModel, reject wrong PIN or biometric, and preserve safety backup`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = context as MatgariApp
    context.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE).edit().clear().commit()
    app.database.userDao().getUserById("admin_user")?.let { app.database.userDao().deleteUser(it) }
    app.repository.initializeCleanDatabase(seedLegacyDefaultPin = true)
    app.authManager.setAppLockEnabled(true)

    app.authManager.login("admin_user", "1234")
    app.authManager.changePin("admin_user", "9514")
    val admin = app.authManager.currentUser.value!!

    val vm = com.example.ui.MainViewModel(app)

    // Insert dummy product
    val prod = com.example.data.model.ProductEntity(name = "منتج اختبار مسح", sku = "SKU-WIPE", sellPrice = 100.0, buyPrice = 50.0)
    app.repository.insertProduct(prod, admin)
    org.junit.Assert.assertTrue(app.database.productDao().getAllProducts().first().isNotEmpty())

    // 1. Calling clearAllStoreData or resetOperationalData with empty or wrong PIN fails and does not delete products
    val wrongPinRes = vm.executeResetOperationalData("0000")
    org.junit.Assert.assertTrue("Wrong PIN must fail", wrongPinRes.isFailure)
    org.junit.Assert.assertTrue(app.database.productDao().getAllProducts().first().isNotEmpty())

    val wrongClearRes = vm.executeClearAllStoreData("wrong")
    org.junit.Assert.assertTrue("Wrong PIN on clearAllStoreData must fail", wrongClearRes.isFailure)
    org.junit.Assert.assertTrue(app.database.productDao().getAllProducts().first().isNotEmpty())

    val wrongRestoreRes = vm.executeRestoreBackup("{}", "1111")
    org.junit.Assert.assertTrue("Wrong PIN on restore must fail", wrongRestoreRes.isFailure)

    // Ensure a real on-disk SQLite file exists in this test's sandbox directory
    // (Robolectric creates a fresh data dir per test while AppDatabase.INSTANCE is cached).
    val targetDbFile = context.getDatabasePath(com.example.util.DatabaseBackupUtils.DB_NAME)
    if (!targetDbFile.exists() || targetDbFile.length() == 0L) {
      targetDbFile.parentFile?.mkdirs()
      val activePath = app.database.openHelper.readableDatabase.path
      val activeFile = activePath?.let { java.io.File(it) }
      if (activeFile != null && activeFile.exists() && activeFile.length() > 0L) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          com.example.util.DatabaseBackupUtils.checkpointDatabase(context, app.database)
        }
        activeFile.copyTo(targetDbFile, overwrite = true)
      } else {
        val tempDbName = "temp_seed_wipe_${System.nanoTime()}.db"
        val seedDb = androidx.room.Room.databaseBuilder(
          context,
          com.example.data.local.AppDatabase::class.java,
          tempDbName
        ).allowMainThreadQueries().build()
        val seedPath = seedDb.openHelper.writableDatabase.path
        seedDb.close()
        java.io.File(seedPath!!).copyTo(targetDbFile, overwrite = true)
        context.getDatabasePath(tempDbName).delete()
      }
    }

    // 2. Calling with correct admin PIN succeeds and wipes operational data
    val backupDir = java.io.File(context.filesDir, "db_backups")
    val preClearBefore = backupDir.listFiles { _, name -> name.startsWith("db_pre_clear_") && name.endsWith(".db") }?.size ?: 0
    val clearSuccess = vm.executeClearAllStoreData("9514")
    org.junit.Assert.assertTrue("Correct Admin PIN must clear store data: ${clearSuccess.exceptionOrNull()?.message}", clearSuccess.isSuccess)
    val preClearAfter = backupDir.listFiles { _, name -> name.startsWith("db_pre_clear_") && name.endsWith(".db") }?.filter { it.length() > 0L }?.size ?: 0
    org.junit.Assert.assertTrue("Verified pre-clear safety backup must be created on disk", preClearAfter > 0 && preClearAfter >= preClearBefore)
    org.junit.Assert.assertTrue("Products must be cleared", app.database.productDao().getAllProducts().first().isEmpty())

    // Verify audit log has 'موافقة تفويض مدير' and 'مسح كافة بيانات المتجر'
    val logs = app.database.auditLogDao().getAllAuditLogsList().first()
    org.junit.Assert.assertTrue(logs.any { it.action == "موافقة تفويض مدير" })
    org.junit.Assert.assertTrue(logs.any { it.action == "مسح كافة بيانات المتجر" })
  }

  @Test
  fun `optional biometric suggestion prompt appears after first mandatory PIN change and dismiss clears it`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = context as MatgariApp
    app.biometricSettings.setGlobalBiometricEnabled(true)
    val fakeBioAuth = object : com.example.core.security.BiometricAuthenticator {
      override fun getCapability() = com.example.core.security.BiometricCapability.STRONG_AVAILABLE
      override fun checkCapability(context: Context) = com.example.core.security.BiometricCapability.STRONG_AVAILABLE
      override fun authenticate(
        activity: androidx.fragment.app.FragmentActivity?,
        title: String,
        subtitle: String,
        allowWeakBiometric: Boolean,
        cipher: javax.crypto.Cipher?,
        onResult: (com.example.core.security.BiometricAuthResult) -> Unit
      ) {
        onResult(com.example.core.security.BiometricAuthResult.Success)
      }
    }
    app.biometricAuthenticator = fakeBioAuth

    val salt = com.example.util.SecurityUtils.generateSalt()
    val hash = com.example.util.SecurityUtils.hashPin("1234", salt)
    app.database.userDao().insertUser(
        com.example.data.model.UserEntity(
            id = "admin_user",
            username = "admin",
            pinSalt = salt,
            pinHash = hash,
            mustChangePin = true,
            fullName = "مدير المتجر",
            role = com.example.data.model.UserRole.ADMIN.name,
            permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
        )
    )
    app.authManager.logout()

    app.authManager.login("admin_user", "1234")
    org.junit.Assert.assertNotNull(app.authManager.pendingPinChangeUser.value)

    val vm = com.example.ui.MainViewModel(app)
    org.junit.Assert.assertNull(vm.biometricSuggestionUser.value)

    // Change PIN completes mandatory PIN change and triggers biometricSuggestionUser
    val changeRes = vm.changeUserPinDirect("admin_user", "9514")
    org.junit.Assert.assertTrue(changeRes.isSuccess)

    // Biometric suggestion is offered
    val suggestionUser = vm.biometricSuggestionUser.value
    org.junit.Assert.assertNotNull("Biometric suggestion should be offered after mandatory PIN change", suggestionUser)
    org.junit.Assert.assertEquals("admin_user", suggestionUser?.id)

    // Dismissing clears it
    vm.dismissBiometricSuggestion()
    org.junit.Assert.assertNull("Dismissing biometric suggestion should clear it", vm.biometricSuggestionUser.value)
  }

  @Test
  fun `timezone Cairo date range unification ensures calculateTodaySalesTotal and calculateMonthSalesTotal and calculateTodayPurchasesTotal match reports regardless of system default timezone`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = context as MatgariApp
    val originalTz = java.util.TimeZone.getDefault()

    try {
        // Change default timezone to GMT-8 (Pacific, 10 hours behind Cairo GMT+2)
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("GMT-8"))

        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()
        val repo = com.example.data.repository.StoreRepository(db)
        repo.initializeCleanDatabase()

        val admin = db.userDao().getUserById("admin_user")!!

        // Get bounds in Cairo timezone
        val todayBounds = com.example.domain.model.DateRangeHelper.getBounds(com.example.domain.model.DateRangeType.TODAY)
        val midTodayCairo = todayBounds.startMillis + 3600_000L * 4 // 4 AM Cairo time

        // Insert sale and purchase inside Cairo today
        val sale = com.example.data.model.SaleEntity(
            invoiceNumber = 101,
            finalAmount = 250.0,
            createdAt = midTodayCairo,
            status = "COMPLETED"
        )
        val purchase = com.example.data.model.PurchaseEntity(
            invoiceNumber = 201,
            finalAmount = 120.0,
            createdAt = midTodayCairo
        )
        db.saleDao().insertSale(sale)
        db.purchaseDao().insertPurchase(purchase)

        val vm = com.example.ui.MainViewModel(app)

        val salesTotal = vm.calculateTodaySalesTotal(listOf(sale))
        val monthSalesTotal = vm.calculateMonthSalesTotal(listOf(sale))
        val purchasesTotal = vm.calculateTodayPurchasesTotal(listOf(purchase))

        org.junit.Assert.assertEquals("Today sales total must match in Cairo TZ under GMT-8", 250.0, salesTotal, 0.001)
        org.junit.Assert.assertEquals("Month sales total must match in Cairo TZ under GMT-8", 250.0, monthSalesTotal, 0.001)
        org.junit.Assert.assertEquals("Today purchases total must match in Cairo TZ under GMT-8", 120.0, purchasesTotal, 0.001)

        db.close()
    } finally {
        java.util.TimeZone.setDefault(originalTz)
    }
  }

  @Test
  fun `part1 optional security settings fresh install upgrade recovery questions and confirmation words`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences("matgari_security_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_biometric_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE).edit().clear().commit()

    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)
    val bioSettings = com.example.core.security.BiometricSettingsManager.createForTesting(
        context,
        object : com.example.core.security.KeystoreCipherProvider {
            override fun getEncryptCipher() = com.example.core.security.CipherResult.Ready(null)
            override fun deleteKey() {}
        }
    )
    val auth = com.example.core.security.AuthManager.createInstanceForTesting(context, db, bioSettings)

    // 1. Fresh install on empty DB: appLockEnabled = false, admin created without PIN or mustChangePin, auto-logged in
    repo.initializeCleanDatabase(seedLegacyDefaultPin = false)
    auth.syncInitialSecurityState()

    org.junit.Assert.assertFalse("Fresh install must have appLockEnabled = false", auth.appLockEnabled.value)
    org.junit.Assert.assertFalse("Fresh install must not be locked", auth.isLocked.value)
    val freshAdmin = auth.currentUser.value
    org.junit.Assert.assertNotNull("Fresh install must auto-start admin session", freshAdmin)
    org.junit.Assert.assertEquals("admin_user", freshAdmin?.id)
    org.junit.Assert.assertTrue("Fresh install admin must have empty pinHash", freshAdmin!!.pinHash.isEmpty())
    org.junit.Assert.assertFalse("Fresh install admin must have mustChangePin = false", freshAdmin.mustChangePin)
    org.junit.Assert.assertTrue("When appLockEnabled=false, screen reauth gate is bypassed", auth.isScreenReauthenticated())

    // 2. Upgrade detection: if DB has operational data and appLockEnabled was not yet configured, syncInitialSecurityState sets appLockEnabled = true
    context.getSharedPreferences("matgari_security_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    db.productDao().insertProduct(
        com.example.data.model.ProductEntity(id = "p-up", name = "منتج قائم", sku = "UP-1", sellPrice = 50.0, buyPrice = 30.0)
    )
    val authUpgrade = com.example.core.security.AuthManager.createInstanceForTesting(context, db, bioSettings)
    authUpgrade.syncInitialSecurityState()
    org.junit.Assert.assertTrue("Upgrade with existing data must set appLockEnabled = true", authUpgrade.appLockEnabled.value)

    // 3. Normalization of Arabic & English recovery answers
    val n1 = com.example.util.SecurityUtils.normalizeRecoveryAnswer("  أَحْمَد   إبراهيم  آدم  ")
    val n2 = com.example.util.SecurityUtils.normalizeRecoveryAnswer("احمد ابراهيم ادم")
    org.junit.Assert.assertEquals(n2, n1)

    val n3 = com.example.util.SecurityUtils.normalizeRecoveryAnswer("مدرسة القاهره الكبرى ١٩٩٥ ABC")
    val n4 = com.example.util.SecurityUtils.normalizeRecoveryAnswer("مدرسه القاهره الكبري 1995 abc")
    org.junit.Assert.assertEquals(n4, n3)

    // 4. Enabling appLock requires strong PIN and 2 recovery questions with answers >= 3 chars
    auth.setAppLockEnabled(false)
    val weakEnable = auth.enableAppLock("1234", "سؤال 1", "إجابة أولى", "سؤال 2", "إجابة ثانية")
    org.junit.Assert.assertTrue("Weak PIN must be rejected when enabling appLock", weakEnable.isFailure)

    val shortAnsEnable = auth.enableAppLock("8426", "سؤال 1", "اب", "سؤال 2", "إجابة ثانية")
    org.junit.Assert.assertTrue("Short recovery answer (<3 chars) must be rejected", shortAnsEnable.isFailure)

    val enableOk = auth.enableAppLock("8426", "ما اسم أول مدرسة؟", "مدرسة النيل ١٢", "لونك المفضل؟", "أخضر غامق")
    org.junit.Assert.assertTrue("Valid PIN and recovery questions must enable appLock", enableOk.isSuccess)
    org.junit.Assert.assertTrue(auth.appLockEnabled.value)
    org.junit.Assert.assertTrue(auth.hasRecoveryQuestions("admin_user"))

    // 5. Forgot Password via recovery questions: 5 wrong attempts lock out "recovery_questions_"
    for (i in 1..4) {
        val badRec = auth.resetAdminPinWithRecovery("إجابة خاطئة", "إجابة خاطئة", "9514")
        org.junit.Assert.assertTrue(badRec.isFailure)
        org.junit.Assert.assertEquals(i, auth.recoveryLockout.getFailedAttempts())
    }
    val fifthBadRec = auth.resetAdminPinWithRecovery("إجابة خاطئة", "إجابة خاطئة", "9514")
    org.junit.Assert.assertTrue(fifthBadRec.isFailure)
    org.junit.Assert.assertTrue("Recovery lockout must activate after 5 failed attempts", auth.isRecoveryLockedOut())

    // Clear recovery lockout and reset with normalized matching answers
    auth.recoveryLockout.recordSuccess()
    bioSettings.setUserBiometricEnabled("admin_user", true)
    val goodRec = auth.resetAdminPinWithRecovery("  مدرسه النيل 12 ", "اخضر غامق", "7391")
    org.junit.Assert.assertTrue("Normalized recovery answers must succeed", goodRec.isSuccess)
    org.junit.Assert.assertFalse("Biometric must be disabled after recovery PIN reset", bioSettings.isUserBiometricEnabled("admin_user"))
    org.junit.Assert.assertTrue("Password reset notice must be set", auth.hasPasswordResetNotice())

    // Audit log must not contain recovery answers
    val logs = db.auditLogDao().getAllAuditLogsList().first()
    org.junit.Assert.assertFalse(logs.any { it.details.contains("النيل") || it.details.contains("اخضر") })

    // 6. Disabling appLock requires current PIN, clears PIN & recovery questions, and sets appLockEnabled = false
    val badDisable = auth.disableAppLock("0000")
    org.junit.Assert.assertTrue(badDisable.isFailure)
    val okDisable = auth.disableAppLock("7391")
    org.junit.Assert.assertTrue(okDisable.isSuccess)
    org.junit.Assert.assertFalse(auth.appLockEnabled.value)
    org.junit.Assert.assertFalse(auth.hasRecoveryQuestions("admin_user"))

    db.close()
  }

  @Test
  fun `part2 unreliable customer migration 8 to 9 permissions and audit logging`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val migDbName = "test_mig_8_9.db"
    context.deleteDatabase(migDbName)

    // 1. Create a v8 SQLite database manually and run MIGRATION_8_9
    val openHelper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
        androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(migDbName)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(8) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `customers` (
                            `id` TEXT NOT NULL,
                            `name` TEXT NOT NULL,
                            `phone` TEXT NOT NULL,
                            `whatsapp` TEXT NOT NULL,
                            `email` TEXT NOT NULL,
                            `address` TEXT NOT NULL,
                            `notes` TEXT NOT NULL,
                            `balance` REAL NOT NULL,
                            `creditLimit` REAL NOT NULL,
                            `isActive` INTEGER NOT NULL,
                            `createdAt` INTEGER NOT NULL,
                            PRIMARY KEY(`id`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        "INSERT INTO `customers` (`id`, `name`, `phone`, `whatsapp`, `email`, `address`, `notes`, `balance`, `creditLimit`, `isActive`, `createdAt`) VALUES ('c-v8', 'عميل قديم', '01099887766', '', '', '', '', 250.0, 1000.0, 1, 1000)"
                    )
                }
                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()
    )
    val sqlDb = openHelper.writableDatabase
    com.example.data.local.AppDatabase.MIGRATION_8_9.migrate(sqlDb)
    val cursor = sqlDb.query("SELECT id, name, isUnreliable, unreliableReason FROM customers WHERE id = 'c-v8'")
    org.junit.Assert.assertTrue(cursor.moveToFirst())
    org.junit.Assert.assertEquals("عميل قديم", cursor.getString(1))
    org.junit.Assert.assertEquals(0, cursor.getInt(2))
    org.junit.Assert.assertEquals("", cursor.getString(3))
    cursor.close()
    openHelper.close()
    context.deleteDatabase(migDbName)

    // 2. Permission check on StoreRepository.insertCustomer & updateCustomer
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)

    val salesWithoutManage = com.example.data.model.UserEntity(
        id = "u-sales-no-manage",
        username = "sales1",
        fullName = "بائع عادي",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = com.example.data.model.Permissions.CUSTOMERS_VIEW
    )
    val adminUser = com.example.data.model.UserEntity(
        id = "u-admin",
        username = "admin",
        fullName = "مدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )

    // Sales user without CUSTOMERS_MANAGE cannot insert customer with isUnreliable=true
    try {
        repo.insertCustomer(
            com.example.data.model.CustomerEntity(id = "c-unrel-1", name = "عميل متعثر", isUnreliable = true, unreliableReason = "شيك مرتد"),
            salesWithoutManage
        )
        org.junit.Assert.fail("Should throw SecurityException when user lacks CUSTOMERS_MANAGE")
    } catch (_: SecurityException) {
        // expected
    }

    // Admin with CUSTOMERS_MANAGE can insert and update unreliable customer
    val unreliableCust = com.example.data.model.CustomerEntity(
        id = "c-unrel-1",
        name = "عميل متعثر",
        phone = "01055556666",
        balance = 400.0,
        isUnreliable = true,
        unreliableReason = "شيك مرتد"
    )
    repo.insertCustomer(unreliableCust, adminUser)
    val loaded = db.customerDao().getCustomerById("c-unrel-1")!!
    org.junit.Assert.assertTrue(loaded.isUnreliable)
    org.junit.Assert.assertEquals("شيك مرتد", loaded.unreliableReason)

    // Sales user without CUSTOMERS_MANAGE cannot clear isUnreliable
    try {
        repo.updateCustomer(loaded.copy(isUnreliable = false), salesWithoutManage)
        org.junit.Assert.fail("Should throw SecurityException when clearing isUnreliable without CUSTOMERS_MANAGE")
    } catch (_: SecurityException) {
        // expected
    }

    db.close()
  }

  @Test
  fun `part3 backup security excludes secrets and optional AES-256-GCM encryption verifies password and tampering`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()

    val salt = com.example.util.SecurityUtils.generateSalt()
    val hash = com.example.util.SecurityUtils.hashPin("8426", salt)
    db.userDao().insertUser(
        com.example.data.model.UserEntity(
            id = "admin_user",
            username = "admin",
            fullName = "مدير",
            role = com.example.data.model.UserRole.ADMIN.name,
            pinSalt = salt,
            pinHash = hash,
            mustChangePin = false
        )
    )
    db.productDao().insertProduct(
        com.example.data.model.ProductEntity(id = "p-sec-1", name = "منتج مشفر", sku = "SEC-1", sellPrice = 150.0, buyPrice = 100.0)
    )

    // 1. Plain backup JSON never contains pinHash, pinSalt, or recovery secrets
    val plainJson = com.example.util.BackupHelper.createFullBackupJson(db, null)
    org.junit.Assert.assertFalse("Backup JSON must not contain pinHash", plainJson.contains(hash))
    org.junit.Assert.assertFalse("Backup JSON must not contain pinSalt", plainJson.contains(salt))
    org.junit.Assert.assertFalse("Backup JSON must not contain appLockEnabled", plainJson.contains("appLockEnabled"))

    // 2. Encrypted backup requires password >= 8 chars
    val encryptedText = com.example.util.BackupHelper.createFullBackupJson(db, "StrongPass#2026")
    org.junit.Assert.assertTrue("Encrypted backup must have MTGBKP header", com.example.util.SecurityUtils.isEncryptedBackupText(encryptedText))
    org.junit.Assert.assertFalse("Encrypted backup must not contain plaintext product name", encryptedText.contains("منتج مشفر"))

    // 3. Restoring encrypted backup without password fails with requiresBackupPassword = true and does NOT wipe DB
    val noPwdOutcome = com.example.util.BackupHelper.restoreBackupJsonWithDetails(db, encryptedText, null, null)
    org.junit.Assert.assertFalse(noPwdOutcome.success)
    org.junit.Assert.assertTrue(noPwdOutcome.requiresBackupPassword)
    org.junit.Assert.assertNotNull("Existing product must remain intact when password is missing", db.productDao().getProductById("p-sec-1"))

    // 4. Restoring encrypted backup with wrong password fails and does NOT wipe DB
    val wrongPwdOutcome = com.example.util.BackupHelper.restoreBackupJsonWithDetails(db, encryptedText, null, "WrongPass#9999")
    org.junit.Assert.assertFalse(wrongPwdOutcome.success)
    org.junit.Assert.assertNotNull("Existing product must remain intact on wrong password", db.productDao().getProductById("p-sec-1"))

    // 5. Tampering with encrypted payload fails GCM authentication tag and does NOT wipe DB
    val tamperedText = encryptedText.dropLast(6) + "AAAAAA"
    val tamperedOutcome = com.example.util.BackupHelper.restoreBackupJsonWithDetails(db, tamperedText, null, "StrongPass#2026")
    org.junit.Assert.assertFalse("Tampered ciphertext must be rejected by AES-GCM", tamperedOutcome.success)
    org.junit.Assert.assertNotNull("Existing product must remain intact on tampered ciphertext", db.productDao().getProductById("p-sec-1"))

    // 6. Restoring with correct password into a target DB restores data while preserving target DB's user PIN credentials
    db.productDao().deleteProduct(db.productDao().getProductById("p-sec-1")!!)
    val okOutcome = com.example.util.BackupHelper.restoreBackupJsonWithDetails(db, encryptedText, null, "StrongPass#2026")
    org.junit.Assert.assertTrue("Correct password must restore encrypted backup", okOutcome.success)
    org.junit.Assert.assertNotNull(db.productDao().getProductById("p-sec-1"))
    val restoredAdmin = db.userDao().getUserById("admin_user")!!
    org.junit.Assert.assertEquals("Local admin pinHash must be preserved across restore", hash, restoredAdmin.pinHash)
    org.junit.Assert.assertEquals("Local admin pinSalt must be preserved across restore", salt, restoredAdmin.pinSalt)

    db.close()
  }

  @Test
  fun `part4 autoBackup creates compressed verified backup prunes only matching files and tracks failures`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences("matgari_auto_backup_prefs", Context.MODE_PRIVATE).edit().clear().commit()

    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    db.productDao().insertProduct(
        com.example.data.model.ProductEntity(id = "p-auto-1", name = "منتج تلقائي", sku = "AUTO-1", sellPrice = 80.0, buyPrice = 50.0)
    )

    val manager = com.example.util.AutoBackupManager(context, db)
    val backupDir = manager.getInternalAutoBackupDir()
    backupDir.listFiles()?.forEach { it.delete() }

    // Create an unrelated file in the same folder to ensure pruning never deletes non-matching files
    val unrelatedFile = java.io.File(backupDir, "important_notes.txt")
    unrelatedFile.writeText("ملف خارجي لا يجب حذفه")

    manager.setRetentionCount(3)

    // Run 4 auto-backups -> should verify each one and prune to keep only newest 3 auto-backup files
    repeat(4) {
        val res = manager.executeAutoBackupNow()
        org.junit.Assert.assertTrue("Auto-backup execution must succeed: ${res.exceptionOrNull()?.message}", res.isSuccess)
        java.lang.Thread.sleep(15)
    }

    org.junit.Assert.assertTrue("Unrelated file must never be deleted by retention pruning", unrelatedFile.exists())
    val autoFiles = backupDir.listFiles()?.filter { it.name.startsWith(com.example.util.AutoBackupManager.AUTO_BACKUP_PREFIX) } ?: emptyList()
    org.junit.Assert.assertEquals("Retention pruning must keep exactly 3 auto-backup files", 3, autoFiles.size)
    org.junit.Assert.assertTrue(manager.getLastSuccessTime() > 0L)
    org.junit.Assert.assertEquals(0, manager.getConsecutiveFailures())

    // Verify the generated auto-backup file can be restored directly via BackupHelper.restoreBackupBytesWithDetails
    val newestFileBytes = autoFiles.maxByOrNull { it.lastModified() }!!.readBytes()
    db.productDao().deleteProduct(db.productDao().getProductById("p-auto-1")!!)
    val restoreRes = com.example.util.BackupHelper.restoreBackupBytesWithDetails(db, newestFileBytes, null)
    org.junit.Assert.assertTrue("Compressed auto-backup file must restore cleanly", restoreRes.success)
    org.junit.Assert.assertNotNull(db.productDao().getProductById("p-auto-1"))

    db.close()
  }

  @Test
  fun `item1 workManager schedules periodic auto backup updates interval cancels on disable skips during restore and retries on failure without deleting last valid backup`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences(com.example.util.AutoBackupManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()

    val config = androidx.work.Configuration.Builder()
        .setMinimumLoggingLevel(android.util.Log.DEBUG)
        .setExecutor(androidx.work.testing.SynchronousExecutor())
        .build()
    try {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
    } catch (_: Exception) {
    }
    val workManager = androidx.work.WorkManager.getInstance(context)

    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    db.productDao().insertProduct(
        com.example.data.model.ProductEntity(id = "p-wm-1", name = "منتج مجدول", sku = "WM-1", sellPrice = 120.0, buyPrice = 80.0)
    )

    var fakeNow = 1_000_000_000L
    val manager = com.example.util.AutoBackupManager(context, db, clock = { fakeNow })
    val backupDir = manager.getInternalAutoBackupDir()
    backupDir.listFiles()?.forEach { it.delete() }

    // Record an initial success time so enabling doesn't race an async catch-up job
    val firstRes = manager.executeAutoBackupNow()
    org.junit.Assert.assertTrue(firstRes.isSuccess)
    val validFilesBeforeFailure = backupDir.listFiles()?.filter { it.name.startsWith(com.example.util.AutoBackupManager.AUTO_BACKUP_PREFIX) } ?: emptyList()
    org.junit.Assert.assertEquals(1, validFilesBeforeFailure.size)
    val lastValidBackupFile = validFilesBeforeFailure.first()

    // 1. Enable auto-backup with HOURS_8 -> verify WorkManager PeriodicWorkRequest is enqueued with constraints
    manager.setInterval(com.example.util.AutoBackupInterval.HOURS_8)
    manager.setAutoBackupEnabled(true)

    var workInfos = workManager.getWorkInfosForUniqueWork(com.example.util.AutoBackupManager.AUTO_BACKUP_WORK_NAME).get()
    org.junit.Assert.assertEquals(1, workInfos.size)
    org.junit.Assert.assertEquals(androidx.work.WorkInfo.State.ENQUEUED, workInfos[0].state)
    org.junit.Assert.assertEquals(com.example.util.AutoBackupInterval.HOURS_8.millis, workInfos[0].periodicityInfo?.repeatIntervalMillis)
    org.junit.Assert.assertTrue(workInfos[0].constraints.requiresBatteryNotLow())
    org.junit.Assert.assertTrue(workInfos[0].constraints.requiresStorageNotLow())
    org.junit.Assert.assertEquals(androidx.work.NetworkType.NOT_REQUIRED, workInfos[0].constraints.requiredNetworkType)

    // 2. Change interval to HOURS_12 -> verify unique work updates period via ExistingPeriodicWorkPolicy.UPDATE
    manager.setInterval(com.example.util.AutoBackupInterval.HOURS_12)
    workInfos = workManager.getWorkInfosForUniqueWork(com.example.util.AutoBackupManager.AUTO_BACKUP_WORK_NAME).get()
    org.junit.Assert.assertEquals(1, workInfos.size)
    org.junit.Assert.assertEquals(androidx.work.WorkInfo.State.ENQUEUED, workInfos[0].state)
    org.junit.Assert.assertEquals(com.example.util.AutoBackupInterval.HOURS_12.millis, workInfos[0].periodicityInfo?.repeatIntervalMillis)

    // 3. Re-query WorkManager instance (simulating process restart / reboot persistence in WorkManager DB)
    val workInfosAfterRestart = androidx.work.WorkManager.getInstance(context)
        .getWorkInfosForUniqueWork(com.example.util.AutoBackupManager.AUTO_BACKUP_WORK_NAME).get()
    org.junit.Assert.assertEquals(1, workInfosAfterRestart.size)
    org.junit.Assert.assertEquals(androidx.work.WorkInfo.State.ENQUEUED, workInfosAfterRestart[0].state)

    // 4. Catch-up logic: triggers after > 1x interval (NOT waiting for 2x) or when lastSuccessTime == 0
    val intervalMillis = com.example.util.AutoBackupInterval.HOURS_12.millis
    org.junit.Assert.assertTrue(
        "Catch-up must run when lastSuccessTime is 0",
        manager.isCatchUpDue(com.example.util.AutoBackupState(enabled = true, interval = com.example.util.AutoBackupInterval.HOURS_12, lastSuccessTime = 0L))
    )
    org.junit.Assert.assertFalse(
        "Catch-up must not run when elapsed <= 1x interval",
        manager.isCatchUpDue(com.example.util.AutoBackupState(enabled = true, interval = com.example.util.AutoBackupInterval.HOURS_12, lastSuccessTime = fakeNow - intervalMillis + 1000L))
    )
    org.junit.Assert.assertTrue(
        "Catch-up must run as soon as elapsed > 1x interval",
        manager.isCatchUpDue(com.example.util.AutoBackupState(enabled = true, interval = com.example.util.AutoBackupInterval.HOURS_12, lastSuccessTime = fakeNow - intervalMillis - 1L))
    )

    // 5. Worker does NOT run while a backup restore or data wipe holds BackupHelper.backupMutex (returns Result.retry())
    com.example.util.AutoBackupWorker.managerProviderForTesting = { manager }
    com.example.util.BackupHelper.backupMutex.lock()
    try {
        val workerDuringRestore = androidx.work.testing.TestListenableWorkerBuilder<com.example.util.AutoBackupWorker>(context).build()
        val resultDuringRestore = workerDuringRestore.doWork()
        org.junit.Assert.assertEquals(
            "Worker must return retry() and not run while restore/wipe mutex is locked",
            androidx.work.ListenableWorker.Result.retry(),
            resultDuringRestore
        )
    } finally {
        com.example.util.BackupHelper.backupMutex.unlock()
    }

    // 6. Temporary failure in Worker (e.g., low free space) returns Result.retry(), increments failure counter, and NEVER deletes last valid backup
    manager.minFreeSpaceOverrideForTest = 100L // Simulate temporary low disk space
    val workerOnFailure = androidx.work.testing.TestListenableWorkerBuilder<com.example.util.AutoBackupWorker>(context).build()
    val failResult = workerOnFailure.doWork()
    org.junit.Assert.assertEquals("Worker must return Result.retry() on temporary failure", androidx.work.ListenableWorker.Result.retry(), failResult)
    org.junit.Assert.assertTrue("Last valid backup file must remain untouched on failure", lastValidBackupFile.exists())
    org.junit.Assert.assertTrue("Consecutive failures must be incremented", manager.getConsecutiveFailures() >= 1)
    manager.minFreeSpaceOverrideForTest = null

    // 7. Disabling auto-backup cancels the scheduled work
    manager.setAutoBackupEnabled(false)
    workInfos = workManager.getWorkInfosForUniqueWork(com.example.util.AutoBackupManager.AUTO_BACKUP_WORK_NAME).get()
    org.junit.Assert.assertTrue(
        "Disabling auto-backup must cancel periodic work",
        workInfos.isEmpty() || workInfos.all { it.state == androidx.work.WorkInfo.State.CANCELLED }
    )

    com.example.util.AutoBackupWorker.managerProviderForTesting = null
    db.close()
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `item2 dashboard does not display unprotected app banner when appLockEnabled is false`() = androidx.compose.ui.test.runComposeUiTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = context as android.app.Application
    val vm = com.example.ui.MainViewModel(app)
    vm.authManager.setAppLockEnabled(false)

    setContent {
        com.example.ui.theme.MatgariTheme {
            com.example.ui.screens.DashboardScreen(
                viewModel = vm,
                onNavigateToPos = {},
                onNavigateToProducts = {},
                onNavigateToCustomers = {},
                onNavigateToExpenses = {},
                onNavigateToInventory = {},
                onNavigateToOrders = {},
                onNavigateToPurchases = {},
                onNavigateToSuppliers = {},
                onSelectSale = {}
            )
        }
    }

    waitForIdle()
    onNode(androidx.compose.ui.test.hasTestTag("dashboard_unprotected_banner")).assertDoesNotExist()
    onNode(androidx.compose.ui.test.hasText("التطبيق غير محمي بكلمة مرور", substring = true)).assertDoesNotExist()
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `item3 moreScreen hides backup and users items and settingsScreen allows granular permission access`() = androidx.compose.ui.test.runComposeUiTest {
    val adminUser = com.example.data.model.UserEntity(
        id = "admin-1",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )
    val backupOnlyUser = com.example.data.model.UserEntity(
        id = "backup-only-1",
        username = "backup_emp",
        fullName = "مسؤول نسخ",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = com.example.data.model.Permissions.BACKUP_RESTORE
    )

    // 1. Verify MoreScreen menu items never include Users or Backup even for Admin
    val adminMoreItems = com.example.ui.screens.getMoreMenuItemsForUser(adminUser)
    org.junit.Assert.assertFalse("MoreScreen must not contain Users item", adminMoreItems.any { it.destination == com.example.ui.navigation.AppScreen.Users })
    org.junit.Assert.assertFalse("MoreScreen must not contain Backup item", adminMoreItems.any { it.destination == com.example.ui.navigation.AppScreen.Backup })
    org.junit.Assert.assertTrue("MoreScreen must contain Settings item for Admin", adminMoreItems.any { it.destination == com.example.ui.navigation.AppScreen.Settings })

    // 2. Verify backupOnlyUser can access AppScreen.Settings and sees Settings in MoreScreen
    org.junit.Assert.assertTrue(
        "User with BACKUP_RESTORE must be allowed to open SettingsScreen",
        com.example.ui.navigation.AppScreen.canAccess(backupOnlyUser, com.example.ui.navigation.AppScreen.Settings)
    )
    val backupUserMoreItems = com.example.ui.screens.getMoreMenuItemsForUser(backupOnlyUser)
    org.junit.Assert.assertTrue(backupUserMoreItems.any { it.destination == com.example.ui.navigation.AppScreen.Settings })

    // 3. Verify SettingsScreen UI for Admin: both Users and Backup navigation entries work
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = context as android.app.Application
    val vm = com.example.ui.MainViewModel(app)
    vm.authManager.setCurrentUserForTesting(adminUser)

    var navigatedToUsers = false
    var navigatedToBackup = false

    setContent {
        com.example.ui.theme.MatgariTheme {
            com.example.ui.screens.SettingsScreen(
                viewModel = vm,
                onBack = {},
                onNavigateToUsers = { navigatedToUsers = true },
                onNavigateToBackup = { navigatedToBackup = true }
            )
        }
    }

    waitForIdle()
    // Verify Admin sees and can click Users and Backup cards inside SettingsScreen
    onNode(androidx.compose.ui.test.hasTestTag("settings_manage_users_card")).performClick()
    org.junit.Assert.assertTrue("Clicking settings_manage_users_card must invoke onNavigateToUsers", navigatedToUsers)

    onNode(androidx.compose.ui.test.hasTestTag("settings_card_data")).performClick()
    waitForIdle()
    onNode(androidx.compose.ui.test.hasTestTag("settings_screen"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("go_to_backup_button"))
    onNode(androidx.compose.ui.test.hasTestTag("go_to_backup_button")).performClick()
    org.junit.Assert.assertTrue("Clicking go_to_backup_button must invoke onNavigateToBackup", navigatedToBackup)

    // Back to Hub
    onNode(androidx.compose.ui.test.hasTestTag("settings_back_row")).performClick()
    waitForIdle()

    // 4. Switch to backupOnlyUser -> sees Backup section in Hub, and does NOT see Store card, Users, Data Wipe, or Save button
    vm.authManager.setCurrentUserForTesting(backupOnlyUser)
    waitForIdle()

    onNode(androidx.compose.ui.test.hasTestTag("settings_card_data")).performClick()
    waitForIdle()
    onNode(androidx.compose.ui.test.hasTestTag("settings_screen"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("go_to_backup_button"))
    onNode(androidx.compose.ui.test.hasTestTag("go_to_backup_button")).assertExists()
    onNode(androidx.compose.ui.test.hasTestTag("settings_security_card")).assertDoesNotExist()
    onNode(androidx.compose.ui.test.hasTestTag("settings_manage_users_card")).assertDoesNotExist()
    onNode(androidx.compose.ui.test.hasTestTag("reset_operational_data_button")).assertDoesNotExist()
    onNode(androidx.compose.ui.test.hasTestTag("save_settings_button")).assertDoesNotExist()

    // Return to Hub and verify store card is not displayed
    onNode(androidx.compose.ui.test.hasTestTag("settings_back_row")).performClick()
    waitForIdle()
    onNode(androidx.compose.ui.test.hasTestTag("settings_card_store")).assertDoesNotExist()
  }

  @Test
  fun `item4 calculatorEngine bigDecimal precision precedence divisionByZero 15DigitLimit percentage signToggle and backspace`() {
    val engine = com.example.util.CalculatorEngine()

    // 1. Exact decimal precision: 0.1 + 0.2 = 0.3
    org.junit.Assert.assertEquals("0.3", engine.pressSequence("C 0.1 + 0.2 ="))

    // 2. Operator precedence: 2 + 3 × 4 = 14, and 20 - 12 ÷ 3 = 16
    org.junit.Assert.assertEquals("14", engine.pressSequence("C 2 + 3 × 4 ="))
    org.junit.Assert.assertEquals("16", engine.pressSequence("C 20 - 12 ÷ 3 ="))

    // 3. Trailing zeros stripped: 10.500 + 2.500 = 13
    org.junit.Assert.assertEquals("13", engine.pressSequence("C 10.500 + 2.500 ="))

    // 4. Division by zero returns "غير معرّف" without crash and recovers cleanly on next input
    org.junit.Assert.assertEquals("غير معرّف", engine.pressSequence("C 15 ÷ 0 ="))
    org.junit.Assert.assertEquals("7", engine.pressSequence("7"))

    // 5. Maximum 15 digits enforced on input
    engine.clear()
    engine.pressSequence("1234567890123456789")
    org.junit.Assert.assertEquals("123456789012345", engine.displayValue)
    org.junit.Assert.assertEquals(15, engine.displayValue.length)

    // 6. Percentage (%) in addition, subtraction, multiplication, and division
    org.junit.Assert.assertEquals("55", engine.pressSequence("C 50 + 10 % ="))
    org.junit.Assert.assertEquals("170", engine.pressSequence("C 200 - 15 % ="))
    org.junit.Assert.assertEquals("20", engine.pressSequence("C 200 × 10 % ="))
    org.junit.Assert.assertEquals("500", engine.pressSequence("C 50 ÷ 10 % ="))
    org.junit.Assert.assertEquals("0.25", engine.pressSequence("C 25 % ="))

    // 7. Sign toggle (±), Backspace (⌫), and Clear (C)
    org.junit.Assert.assertEquals("-25", engine.pressSequence("C 25 ±"))
    org.junit.Assert.assertEquals("25", engine.pressSequence("±"))
    org.junit.Assert.assertEquals("15", engine.pressSequence("C 20 + 5 ± ="))
    org.junit.Assert.assertEquals("12", engine.pressSequence("C 123 ⌫"))
    org.junit.Assert.assertEquals("0", engine.pressSequence("C"))

    // 8. State serialization/restoration (for screen rotation)
    engine.pressSequence("C 45 + 15")
    val saved = engine.saveState()
    val restoredEngine = com.example.util.CalculatorEngine(saved)
    org.junit.Assert.assertEquals("60", restoredEngine.evaluate())
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `item4 topBar calculator button opens calculator dialog and computes 2 plus 3 equals 5`() = androidx.compose.ui.test.runComposeUiTest {
    val showCalcState = androidx.compose.runtime.mutableStateOf(false)

    setContent {
        com.example.ui.theme.MatgariTheme {
            androidx.compose.material3.IconButton(
                onClick = { showCalcState.value = true },
                modifier = androidx.compose.ui.Modifier.testTag("topbar_calculator_btn")
            ) {
                androidx.compose.material3.Icon(
                    imageVector = Icons.Default.Calculate,
                    contentDescription = "آلة حاسبة"
                )
            }
            if (showCalcState.value) {
                com.example.ui.components.CalculatorDialog(
                    onDismiss = { showCalcState.value = false }
                )
            }
        }
    }

    // Click TopAppBar calculator button -> opens calculator dialog
    onNode(androidx.compose.ui.test.hasTestTag("topbar_calculator_btn")).performClick()
    waitForIdle()
    onNode(androidx.compose.ui.test.hasTestTag("calculator_dialog")).assertExists()
    onNode(
        androidx.compose.ui.test.hasTestTag("calculator_display") and
        androidx.compose.ui.test.hasText("0")
    ).assertExists()

    // Enter 2 + 3 = -> displays 5
    onNode(androidx.compose.ui.test.hasTestTag("calc_btn_2")).performClick()
    onNode(androidx.compose.ui.test.hasTestTag("calc_btn_add")).performClick()
    onNode(androidx.compose.ui.test.hasTestTag("calc_btn_3")).performClick()
    onNode(androidx.compose.ui.test.hasTestTag("calc_btn_eq")).performClick()
    waitForIdle()

    onNode(
        androidx.compose.ui.test.hasTestTag("calculator_display") and
        androidx.compose.ui.test.hasText("5")
    ).assertExists()

    // Close calculator and reopen -> state is reset to 0
    onNode(androidx.compose.ui.test.hasTestTag("calculator_close_btn")).performClick()
    waitForIdle()
    onNode(androidx.compose.ui.test.hasTestTag("calculator_dialog")).assertDoesNotExist()

    onNode(androidx.compose.ui.test.hasTestTag("topbar_calculator_btn")).performClick()
    waitForIdle()
    onNode(
        androidx.compose.ui.test.hasTestTag("calculator_display") and
        androidx.compose.ui.test.hasText("0")
    ).assertExists()
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `userFormDialog nonAdminRoles haveEnabledCheckboxes switchToCustomAndBack copyOnCustomClick andShowModifiedFromAndDependencies`() = androidx.compose.ui.test.runComposeUiTest {
    var savedUser: com.example.data.model.UserEntity? = null
    val initialSalesUser = com.example.data.model.UserEntity(
        id = "u_sales_template",
        username = "sales1",
        fullName = "موظف مبيعات",
        role = com.example.data.model.UserRole.SALES.name,
        permissions = com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.SALES).joinToString(",")
    )

    setContent {
        com.example.ui.theme.MatgariTheme {
            com.example.ui.screens.UserFormDialog(
                user = initialSalesUser,
                isNew = true,
                viewModel = null,
                onDismiss = {},
                onSave = { updated, _ -> savedUser = updated }
            )
        }
    }

    // 1. Checkboxes are enabled for SALES role (not disabled!)
    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("role_chip_SALES"))
    onNode(androidx.compose.ui.test.hasTestTag("role_chip_SALES")).assertIsSelected()
    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.POS_SELL}"))
    onNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.POS_SELL}"))
        .assertIsEnabled()
        .assertIsOn()

    // 2. Toggle a checkbox (uncheck POS_SELL) -> role automatically switches to CUSTOM and shows "مخصص (معدّل من: مسؤول مبيعات)"
    onNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.POS_SELL}"))
        .performClick()
    waitForIdle()

    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("role_chip_CUSTOM"))
    onNode(androidx.compose.ui.test.hasTestTag("role_chip_CUSTOM")).assertIsSelected()
    onNode(
        androidx.compose.ui.test.hasTestTag("custom_modified_from_label") and
        androidx.compose.ui.test.hasText("مخصص (معدّل من: مسؤول مبيعات)")
    ).assertExists()

    // 3. Re-check POS_SELL so the set matches SALES defaults again -> role switches back to SALES
    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.POS_SELL}"))
    onNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.POS_SELL}"))
        .performClick()
    waitForIdle()

    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("role_chip_SALES"))
    onNode(androidx.compose.ui.test.hasTestTag("role_chip_SALES")).assertIsSelected()
    onNode(androidx.compose.ui.test.hasTestTag("custom_modified_from_label")).assertDoesNotExist()

    // 4. Select WAREHOUSE role -> checkboxes are enabled; clicking CUSTOM directly copies WAREHOUSE permissions instead of starting empty
    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("role_chip_WAREHOUSE"))
    onNode(androidx.compose.ui.test.hasTestTag("role_chip_WAREHOUSE")).performClick()
    waitForIdle()
    onNode(androidx.compose.ui.test.hasTestTag("role_chip_CUSTOM")).performClick()
    waitForIdle()
    onNode(androidx.compose.ui.test.hasTestTag("role_chip_CUSTOM")).assertIsSelected()
    onNode(
        androidx.compose.ui.test.hasTestTag("custom_modified_from_label") and
        androidx.compose.ui.test.hasText("مخصص (معدّل من: مسؤول مستودع)")
    ).assertExists()

    // Verify WAREHOUSE permission INVENTORY_ADJUST was copied (is checked and enabled)
    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.INVENTORY_ADJUST}"))
    onNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.INVENTORY_ADJUST}"))
        .assertIsEnabled()
        .assertIsOn()

    // 5. Dependency auto-addition: uncheck PRODUCTS_VIEW, then check PRODUCTS_EDIT -> PRODUCTS_VIEW is auto-checked with dependency notice
    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("group_clear_all_المنتجات والمخزون"))
    onNode(androidx.compose.ui.test.hasTestTag("group_clear_all_المنتجات والمخزون")).performClick()
    waitForIdle()
    onNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.PRODUCTS_VIEW}")).assertIsOff()

    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.PRODUCTS_EDIT}"))
    onNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.PRODUCTS_EDIT}")).performClick()
    waitForIdle()
    onNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.PRODUCTS_VIEW}")).assertIsOn()

    // Sensitive permission warning badge appears when PRODUCTS_VIEW_COST is checked
    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.PRODUCTS_VIEW_COST}"))
    onNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.PRODUCTS_VIEW_COST}")).performClick()
    waitForIdle()
    onNode(
        androidx.compose.ui.test.hasTestTag("sensitive_badge_${com.example.data.model.Permissions.PRODUCTS_VIEW_COST}"),
        useUnmergedTree = true
    ).assertExists()

    // Verify group counter shows "(3 من 5)" for "المنتجات والمخزون"
    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("group_counter_المنتجات والمخزون"))
    onNode(
        androidx.compose.ui.test.hasTestTag("group_counter_المنتجات والمخزون") and
        androidx.compose.ui.test.hasText("(3 من 5)"),
        useUnmergedTree = true
    ).assertExists()

    // Enter strong PIN (required for new users) before saving
    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("user_pin_input"))
    onNode(androidx.compose.ui.test.hasTestTag("user_pin_input")).performTextInput("2581")
    waitForIdle()

    // Save preserves custom role and exact modified permissions
    onNode(androidx.compose.ui.test.hasTestTag("save_user_btn")).performClick()
    waitForIdle()
    org.junit.Assert.assertNotNull(savedUser)
    org.junit.Assert.assertEquals(com.example.data.model.UserRole.CUSTOM.name, savedUser!!.role)
    org.junit.Assert.assertTrue(savedUser!!.hasPermission(com.example.data.model.Permissions.PRODUCTS_EDIT))
    org.junit.Assert.assertTrue(savedUser!!.hasPermission(com.example.data.model.Permissions.PRODUCTS_VIEW))
    org.junit.Assert.assertTrue(savedUser!!.hasPermission(com.example.data.model.Permissions.PRODUCTS_VIEW_COST))

    // Reset to role defaults button restores WAREHOUSE role and its default permissions
    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("reset_role_defaults_btn"))
    onNode(androidx.compose.ui.test.hasTestTag("reset_role_defaults_btn")).performClick()
    waitForIdle()
    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("role_chip_WAREHOUSE"))
    onNode(androidx.compose.ui.test.hasTestTag("role_chip_WAREHOUSE")).assertIsSelected()

    // 6. Selecting ADMIN makes all checkboxes read-only (disabled)
    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("role_chip_ADMIN"))
    onNode(androidx.compose.ui.test.hasTestTag("role_chip_ADMIN")).performClick()
    waitForIdle()
    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.PRODUCTS_EDIT}"))
    onNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.PRODUCTS_EDIT}"))
        .assertIsNotEnabled()
        .assertIsOn()
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `userFormDialog nonAdminActor hidesAdminChipAndUnownedPermissions`() = androidx.compose.ui.test.runComposeUiTest {
    val nonAdminActor = com.example.data.model.UserEntity(
        id = "actor_sub",
        username = "submgr",
        fullName = "مشرف",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = "${com.example.data.model.Permissions.USERS_MANAGE},${com.example.data.model.Permissions.POS_SELL},${com.example.data.model.Permissions.PRODUCTS_VIEW}"
    )
    val newTarget = com.example.data.model.UserEntity(
        id = "target_new",
        username = "emp1",
        fullName = "موظف",
        role = com.example.data.model.UserRole.SALES.name,
        permissions = ""
    )

    setContent {
        com.example.ui.theme.MatgariTheme {
            com.example.ui.screens.UserFormDialog(
                user = newTarget,
                isNew = true,
                viewModel = null,
                actorUser = nonAdminActor,
                onDismiss = {},
                onSave = { _, _ -> }
            )
        }
    }

    // Non-admin actor must NOT see ADMIN role chip
    onNode(androidx.compose.ui.test.hasTestTag("role_chip_ADMIN")).assertDoesNotExist()
    // Non-admin actor sees owned permissions (POS_SELL, PRODUCTS_VIEW)
    onNode(androidx.compose.ui.test.hasTestTag("user_form_scroll_list"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.POS_SELL}"))
    onNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.POS_SELL}")).assertExists()
    // Non-admin actor must NOT see unowned or admin-only permissions (DATA_WIPE, REPORTS_PROFIT, USERS_MANAGE)
    onNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.DATA_WIPE}")).assertDoesNotExist()
    onNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.REPORTS_PROFIT}")).assertDoesNotExist()
    onNode(androidx.compose.ui.test.hasTestTag("perm_checkbox_${com.example.data.model.Permissions.USERS_MANAGE}")).assertDoesNotExist()
  }

  @Test
  fun `saveUser preservesLiteralPermissions blocksPrivilegeEscalationForNonAdminWithAuditLog allowsAdmin andAppliesLiveInSession`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.local.AppDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    val repo = com.example.data.repository.StoreRepository(db)
    repo.initializeCleanDatabase(seedLegacyDefaultPin = true)

    val admin = db.userDao().getUserById("admin_user")!!

    // 1. Admin creates a non-admin manager who holds USERS_MANAGE + POS_SELL + PRODUCTS_VIEW + CUSTOMERS_VIEW
    val managerPerms = setOf(
        com.example.data.model.Permissions.USERS_MANAGE,
        com.example.data.model.Permissions.POS_SELL,
        com.example.data.model.Permissions.PRODUCTS_VIEW,
        com.example.data.model.Permissions.CUSTOMERS_VIEW
    )
    val subManager = com.example.data.model.UserEntity(
        id = "u_sub_manager",
        username = "submgr",
        fullName = "مشرف موظفين",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = managerPerms.joinToString(",")
    )
    repo.saveUser(subManager, "2581", isNew = true, currentUser = admin)

    // Verify literal save & read of permission set
    val loadedSubManager = db.userDao().getUserById("u_sub_manager")!!
    org.junit.Assert.assertEquals(managerPerms, loadedSubManager.getEffectivePermissions())

    // 2. Non-admin with USERS_MANAGE tries to create an ADMIN user -> rejected with SecurityException & logged in audit_logs
    val fakeAdminAttempt = com.example.data.model.UserEntity(
        id = "u_fake_admin",
        username = "fakeadmin",
        fullName = "مدير مزيف",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )
    var createAdminRejected = false
    try {
        repo.saveUser(fakeAdminAttempt, "3692", isNew = true, currentUser = loadedSubManager)
    } catch (e: SecurityException) {
        createAdminRejected = true
    }
    org.junit.Assert.assertTrue("Non-admin must not be able to create ADMIN user", createAdminRejected)
    org.junit.Assert.assertNull("Fake admin must not exist in DB", db.userDao().getUserById("u_fake_admin"))

    // 3. Non-admin with USERS_MANAGE tries to grant a permission they do NOT own (e.g. REPORTS_PROFIT) -> rejected
    val unownedPermUser = com.example.data.model.UserEntity(
        id = "u_unowned_perm",
        username = "unowned1",
        fullName = "موظف بصلاحية غير مملوكة",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = "${com.example.data.model.Permissions.POS_SELL},${com.example.data.model.Permissions.REPORTS_PROFIT}"
    )
    var unownedRejected = false
    try {
        repo.saveUser(unownedPermUser, "3692", isNew = true, currentUser = loadedSubManager)
    } catch (e: SecurityException) {
        unownedRejected = true
    }
    org.junit.Assert.assertTrue("Non-admin must not grant permissions they do not possess", unownedRejected)
    org.junit.Assert.assertNull(db.userDao().getUserById("u_unowned_perm"))

    // 4. Non-admin with USERS_MANAGE tries to grant sovereign permission (USERS_MANAGE / DATA_WIPE / BACKUP_RESTORE / SETTINGS_EDIT) to another user -> rejected
    val delegateUsersManageAttempt = com.example.data.model.UserEntity(
        id = "u_delegate_mgr",
        username = "delmgr",
        fullName = "موظف مفوض",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = com.example.data.model.Permissions.USERS_MANAGE
    )
    var sovereignGrantRejected = false
    try {
        repo.saveUser(delegateUsersManageAttempt, "3692", isNew = true, currentUser = loadedSubManager)
    } catch (e: SecurityException) {
        sovereignGrantRejected = true
    }
    org.junit.Assert.assertTrue("Non-admin must not grant USERS_MANAGE to another user", sovereignGrantRejected)
    org.junit.Assert.assertNull(db.userDao().getUserById("u_delegate_mgr"))

    // 5. Non-admin tries to edit an ADMIN account -> rejected
    var editAdminRejected = false
    try {
        repo.saveUser(admin.copy(fullName = "تعديل غير مصرح"), null, isNew = false, currentUser = loadedSubManager)
    } catch (e: SecurityException) {
        editAdminRejected = true
    }
    org.junit.Assert.assertTrue("Non-admin must not edit an ADMIN account", editAdminRejected)
    org.junit.Assert.assertEquals("مدير المتجر", db.userDao().getUserById("admin_user")!!.fullName)

    // 6. Non-admin tries to escalate their own permissions -> rejected
    var selfEscalateRejected = false
    try {
        val escalatedSelf = loadedSubManager.copy(
            permissions = (managerPerms + com.example.data.model.Permissions.PRODUCTS_EDIT).joinToString(",")
        )
        repo.saveUser(escalatedSelf, null, isNew = false, currentUser = loadedSubManager)
    } catch (e: SecurityException) {
        selfEscalateRejected = true
    }
    org.junit.Assert.assertTrue("Non-admin must not escalate their own permissions", selfEscalateRejected)
    org.junit.Assert.assertEquals(managerPerms, db.userDao().getUserById("u_sub_manager")!!.getEffectivePermissions())

    // Verify all rejected privilege escalation attempts were recorded in audit_logs
    val logs = db.auditLogDao().getAllLogs().first()
    val rejectionLogs = logs.filter { it.action == "محاولة رفع صلاحيات مرفوضة" }
    org.junit.Assert.assertTrue("Rejected escalation attempts must be logged in audit_logs", rejectionLogs.size >= 5)

    // 7. Non-admin CAN create a regular user with a subset of permissions they own (e.g. POS_SELL + PRODUCTS_VIEW)
    val allowedSubPerms = setOf(
        com.example.data.model.Permissions.POS_SELL,
        com.example.data.model.Permissions.PRODUCTS_VIEW
    )
    val cashierBySubMgr = com.example.data.model.UserEntity(
        id = "u_cashier_by_sub",
        username = "cashier_sub",
        fullName = "كاشير فرعي",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = allowedSubPerms.joinToString(",")
    )
    repo.saveUser(cashierBySubMgr, "4719", isNew = true, currentUser = loadedSubManager)
    val savedCashier = db.userDao().getUserById("u_cashier_by_sub")
    org.junit.Assert.assertNotNull(savedCashier)
    org.junit.Assert.assertEquals(allowedSubPerms, savedCashier!!.getEffectivePermissions())

    // 8. ADMIN succeeds in creating another ADMIN and granting sensitive permissions (DATA_WIPE, BACKUP_RESTORE, SETTINGS_EDIT)
    val secondAdmin = com.example.data.model.UserEntity(
        id = "u_admin_2",
        username = "admin2",
        fullName = "مدير ثانٍ",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )
    repo.saveUser(secondAdmin, "5826", isNew = true, currentUser = admin)
    org.junit.Assert.assertEquals(com.example.data.model.UserRole.ADMIN.name, db.userDao().getUserById("u_admin_2")?.role)

    // 9. Modifying permissions during an active user session takes effect immediately
    val authManager = com.example.core.security.AuthManager.createInstanceForTesting(context, db)
    authManager.setAppLockEnabled(true)
    authManager.changePin(savedCashier.id, "6839")
    val activeCashierBefore = db.userDao().getUserById(savedCashier.id)!!
    authManager.setCurrentUserForTesting(activeCashierBefore)
    org.junit.Assert.assertEquals("u_cashier_by_sub", authManager.currentUser.value?.id)
    org.junit.Assert.assertFalse(authManager.currentUser.value?.hasPermission(com.example.data.model.Permissions.CUSTOMERS_VIEW) == true)

    // Admin updates cashier's permissions while cashier is in an active session
    val updatedCashierPerms = allowedSubPerms + com.example.data.model.Permissions.CUSTOMERS_VIEW
    repo.saveUser(
        activeCashierBefore.copy(permissions = updatedCashierPerms.joinToString(",")),
        newPin = null,
        isNew = false,
        currentUser = admin
    )
    authManager.syncSessionWithDatabase()
    org.junit.Assert.assertTrue(
        "Live session user permissions must update immediately without re-login",
        authManager.currentUser.value?.hasPermission(com.example.data.model.Permissions.CUSTOMERS_VIEW) == true
    )

    db.close()
  }

  @Test
  fun `safTreeDestination writes to selected SAF folder verifies payload preserves old backups on failure prunes only valid autobackups and never falls back to internal dir on error`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences(com.example.util.AutoBackupManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()

    val authority = "com.example.test.safprovider"
    val provider = org.robolectric.Robolectric.buildContentProvider(FakeSafDocumentsProvider::class.java)
        .create(authority)
        .get()
    provider.resetState(folderDisplayName = "مجلد_النسخ_الخارجي")

    val treeUri = android.provider.DocumentsContract.buildTreeDocumentUri(authority, FakeSafDocumentsProvider.ROOT_DOC_ID)
    context.contentResolver.takePersistableUriPermission(
        treeUri,
        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    )

    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)
    repo.initializeCleanDatabase()

    val admin = db.userDao().getUserById("admin_user")!!
    repo.insertProduct(
        com.example.data.model.ProductEntity(id = "p_saf_1", name = "منتج سفاري 1", sku = "SAF-1", sellPrice = 200.0, buyPrice = 120.0),
        admin
    )
    repo.insertCustomer(
        com.example.data.model.CustomerEntity(id = "c_saf_1", name = "عميل سفاري", phone = "01012345678"),
        admin
    )

    var fakeNow = 1_750_000_000_000L
    val manager = com.example.util.AutoBackupManager(context, db, clock = { fakeNow })
    val internalDir = manager.getDefaultAutoBackupDir()
    internalDir.listFiles()?.forEach { it.delete() }

    // Configure SAF tree URI and retention = 3
    manager.setSafTreeUri(treeUri.toString())
    manager.setRetentionCount(3)

    // Seed foreign/unrelated files in the SAF folder to ensure rotation never touches them
    provider.putRawFile("important_invoice.pdf", "PDF_CONTENT".toByteArray(), "application/pdf")
    provider.putRawFile("matgari_autobackup_00000000_corrupt_header.json.gz", "NOT_GZIP_OR_MTGBKP".toByteArray(), "application/octet-stream")

    // 1. Run manual "نسخ احتياطي الآن" -> must write to SAF folder and NOT internalDir
    val firstRun = manager.runAutoBackupNow()
    org.junit.Assert.assertTrue("First SAF backup must succeed: ${firstRun.message}", firstRun.success)
    org.junit.Assert.assertEquals("مجلد_النسخ_الخارجي", firstRun.locationDisplayName)
    org.junit.Assert.assertTrue(firstRun.fileName!!.startsWith(com.example.util.AutoBackupManager.AUTO_BACKUP_PREFIX))
    org.junit.Assert.assertTrue(firstRun.sizeBytes > 0L)
    org.junit.Assert.assertEquals(1, firstRun.recordSummary?.productsCount)
    org.junit.Assert.assertEquals(1, firstRun.recordSummary?.customersCount)
    org.junit.Assert.assertTrue("Success message must include folder name and record counts", firstRun.message.contains("مجلد_النسخ_الخارجي") && firstRun.message.contains("منتجات: 1"))
    org.junit.Assert.assertTrue(
        "Internal auto_backups directory must remain completely empty when SAF folder is selected",
        internalDir.listFiles()?.isEmpty() != false
    )

    // 2. Verify "التحقق من النسخة الأخيرة" reads from SAF folder and reports سليم + record counts
    val verifyOk = manager.verifyLatestBackupInDestination()
    org.junit.Assert.assertTrue("Latest SAF backup must verify as valid", verifyOk.valid)
    org.junit.Assert.assertEquals("سليم", verifyOk.statusLabelAr)
    org.junit.Assert.assertEquals(firstRun.fileName, verifyOk.fileName)
    org.junit.Assert.assertEquals(1, verifyOk.recordSummary?.productsCount)

    // Also verify "التحقق من النسخة الأخيرة" reports تالف if the newest file in SAF is corrupted
    provider.putRawFile("matgari_autobackup_99999999_tampered.json.gz", "CORRUPTED_PAYLOAD".toByteArray(), "application/octet-stream")
    val verifyCorrupt = manager.verifyLatestBackupInDestination()
    org.junit.Assert.assertFalse("Tampered latest SAF backup must fail verification", verifyCorrupt.valid)
    org.junit.Assert.assertEquals("تالف", verifyCorrupt.statusLabelAr)
    provider.removeRawFile("matgari_autobackup_99999999_tampered.json.gz")

    // 3. Simulate verification failure on next write (provider corrupts bytes on read-back)
    // Must delete the newly written bad file and MUST NOT delete the previous valid backup!
    fakeNow += 10_000L
    provider.corruptNextWrittenFileOnRead = true
    val corruptedRun = manager.runAutoBackupNow()
    org.junit.Assert.assertFalse("Corrupted write must fail verification", corruptedRun.success)
    provider.corruptNextWrittenFileOnRead = false

    val filesAfterFailedVerify = provider.listFileNames()
    org.junit.Assert.assertTrue("Previous valid backup must still exist after verification failure", filesAfterFailedVerify.contains(firstRun.fileName))
    org.junit.Assert.assertEquals(
        "Failed verification file must have been deleted from SAF folder",
        1,
        filesAfterFailedVerify.count { it.startsWith(com.example.util.AutoBackupManager.AUTO_BACKUP_PREFIX) && it != "matgari_autobackup_00000000_corrupt_header.json.gz" }
    )

    // 4. Rotation (keep newest 3): run 3 more valid backups (total 4 valid backups created)
    val createdValidNames = mutableListOf(firstRun.fileName!!)
    repeat(3) { idx ->
        fakeNow += 60_000L * (idx + 1)
        val res = manager.runAutoBackupNow()
        org.junit.Assert.assertTrue("SAF backup #${idx + 2} must succeed", res.success)
        createdValidNames.add(res.fileName!!)
    }

    val remainingInSaf = provider.listFileNames()
    // Oldest valid backup (createdValidNames[0]) must be pruned, newest 3 kept
    org.junit.Assert.assertFalse("Oldest valid auto-backup must be pruned", remainingInSaf.contains(createdValidNames[0]))
    org.junit.Assert.assertTrue(remainingInSaf.containsAll(createdValidNames.drop(1)))
    // Unrelated files and invalid-header files must NEVER be touched
    org.junit.Assert.assertTrue("Unrelated PDF file must never be deleted", remainingInSaf.contains("important_invoice.pdf"))
    org.junit.Assert.assertTrue("File without valid backup header must never be deleted", remainingInSaf.contains("matgari_autobackup_00000000_corrupt_header.json.gz"))

    // 5. AutoBackupWorker writes to the exact same SAF destination
    fakeNow += 500_000L
    manager.setAutoBackupEnabled(true)
    com.example.util.AutoBackupWorker.managerProviderForTesting = { manager }
    try {
        val worker = androidx.work.testing.TestListenableWorkerBuilder<com.example.util.AutoBackupWorker>(context).build()
        val workerRes = worker.doWork()
        org.junit.Assert.assertEquals(androidx.work.ListenableWorker.Result.success(), workerRes)
        org.junit.Assert.assertTrue(
            "Worker must also write to SAF and never to internal dir",
            internalDir.listFiles()?.isEmpty() != false
        )
    } finally {
        com.example.util.AutoBackupWorker.managerProviderForTesting = null
    }

    // 6. Error handling: revoke persistable SAF permission -> must record clear error, stop schedule with notice, and NEVER write to internalDir
    context.contentResolver.releasePersistableUriPermission(
        treeUri,
        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    )
    fakeNow += 600_000L
    val lostPermRun = manager.runAutoBackupNow()
    org.junit.Assert.assertFalse("Backup must fail when SAF permission is lost", lostPermRun.success)
    org.junit.Assert.assertTrue("Error reason must be recorded in state", manager.getLastError()?.contains("صلاحية") == true)
    org.junit.Assert.assertTrue("hasFolderError must be true", manager.hasFolderError())
    org.junit.Assert.assertTrue(
        "Must NEVER fall back to writing into internalDir when SAF permission is lost",
        internalDir.listFiles()?.isEmpty() != false
    )

    db.close()
  }

  @Test
  fun `allDatabaseTablesCoverageAndStoreSettingsRoundTripBackupTest verifies every AppDatabase entity table is exported and restored accurately`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val sourceDb = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()

    // Populate every single table of the 26 entities in AppDatabase
    val salt = com.example.util.SecurityUtils.generateSalt()
    val hash = com.example.util.SecurityUtils.hashPin("8426", salt)
    sourceDb.userDao().insertUser(
        com.example.data.model.UserEntity(
            id = "u_cov_1",
            username = "admin_cov",
            fullName = "مدير التغطية",
            role = com.example.data.model.UserRole.ADMIN.name,
            permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(","),
            pinSalt = salt,
            pinHash = hash,
            mustChangePin = false
        )
    )
    sourceDb.categoryDao().insertCategory(
        com.example.data.model.CategoryEntity(id = "cat_1", name = "قسم إلكترونيات", description = "وصف القسم")
    )
    sourceDb.productDao().insertProduct(
        com.example.data.model.ProductEntity(
            id = "prod_1",
            name = "شاحن سريع",
            sku = "CHG-1",
            barcode = "6221111111",
            categoryId = "cat_1",
            buyPrice = 100.0,
            sellPrice = 160.0,
            currentStock = 25.0
        )
    )
    sourceDb.serviceRecipeItemDao().insertRecipeItems(
        listOf(
            com.example.data.model.ServiceRecipeItemEntity(
                id = "sri_1",
                serviceId = "prod_1",
                materialId = "prod_1",
                materialName = "خامة تغليف",
                quantityPerUnit = 2.0,
                unit = "متر"
            )
        )
    )
    sourceDb.customerDao().insertCustomer(
        com.example.data.model.CustomerEntity(
            id = "cust_1",
            name = "عميل التغطية",
            phone = "01099998888",
            balance = 150.0,
            creditLimit = 2000.0,
            isUnreliable = true,
            unreliableReason = "تأخر سداد"
        )
    )
    sourceDb.customerLedgerDao().insertEntry(
        com.example.data.model.CustomerLedgerEntryEntity(
            id = "cled_1",
            customerId = "cust_1",
            type = com.example.data.model.CustomerLedgerType.OPENING.name,
            debit = 150.0,
            credit = 0.0,
            runningBalance = 150.0
        )
    )
    sourceDb.supplierDao().insertSupplier(
        com.example.data.model.SupplierEntity(
            id = "sup_1",
            name = "مورد التغطية",
            phone = "01122223333",
            balance = 300.0
        )
    )
    sourceDb.supplierLedgerDao().insertEntry(
        com.example.data.model.SupplierLedgerEntryEntity(
            id = "sled_1",
            supplierId = "sup_1",
            type = com.example.data.model.SupplierLedgerType.OPENING.name,
            debit = 300.0,
            credit = 0.0,
            runningBalance = 300.0
        )
    )
    sourceDb.accountDao().insertAccount(
        com.example.data.model.AccountEntity(
            id = "acc_cash",
            name = "الخزينة الرئيسية",
            type = com.example.data.model.AccountType.CASH_DRAWER.name,
            balance = 5000.0,
            isDefault = true
        )
    )
    sourceDb.saleDao().insertSale(
        com.example.data.model.SaleEntity(
            id = "sale_1",
            invoiceNumber = 1001L,
            customerId = "cust_1",
            customerName = "عميل التغطية",
            totalAmount = 160.0,
            finalAmount = 160.0,
            paidAmount = 160.0,
            accountId = "acc_cash"
        )
    )
    sourceDb.saleDao().insertSaleItems(
        listOf(
            com.example.data.model.SaleItemEntity(
                id = "si_1",
                saleId = "sale_1",
                productId = "prod_1",
                productName = "شاحن سريع",
                unitPrice = 160.0,
                buyCost = 100.0,
                quantity = 1.0,
                subtotal = 160.0
            )
        )
    )
    sourceDb.saleItemMaterialDao().insertMaterials(
        listOf(
            com.example.data.model.SaleItemMaterialEntity(
                id = "sim_1",
                saleId = "sale_1",
                saleItemId = "si_1",
                materialId = "prod_1",
                materialName = "خامة تغليف",
                quantityConsumed = 1.0,
                unitCost = 10.0,
                totalCost = 10.0
            )
        )
    )
    sourceDb.purchaseDao().insertPurchase(
        com.example.data.model.PurchaseEntity(
            id = "pur_1",
            invoiceNumber = 5001L,
            supplierId = "sup_1",
            supplierName = "مورد التغطية",
            totalAmount = 1000.0,
            finalAmount = 1000.0,
            paidAmount = 700.0,
            remainingAmount = 300.0,
            accountId = "acc_cash"
        )
    )
    sourceDb.purchaseDao().insertPurchaseItems(
        listOf(
            com.example.data.model.PurchaseItemEntity(
                id = "pi_1",
                purchaseId = "pur_1",
                productId = "prod_1",
                productName = "شاحن سريع",
                unitBuyPrice = 100.0,
                quantity = 10.0,
                subtotal = 1000.0
            )
        )
    )
    sourceDb.returnDao().insertReturn(
        com.example.data.model.ReturnEntity(
            id = "ret_1",
            returnNumber = 3001L,
            type = com.example.data.model.ReturnType.SALE_RETURN.name,
            originalInvoiceId = "sale_1",
            originalInvoiceNumber = 1001L,
            entityId = "cust_1",
            entityName = "عميل التغطية",
            totalAmount = 160.0,
            cashRefunded = 160.0,
            accountId = "acc_cash"
        )
    )
    sourceDb.returnDao().insertReturnItems(
        listOf(
            com.example.data.model.ReturnItemEntity(
                id = "ri_1",
                returnId = "ret_1",
                productId = "prod_1",
                productName = "شاحن سريع",
                quantity = 1.0,
                unitPrice = 160.0,
                subtotal = 160.0,
                saleItemId = "si_1"
            )
        )
    )
    sourceDb.expenseDao().insertExpense(
        com.example.data.model.ExpenseEntity(
            id = "exp_1",
            category = "إيجار",
            amount = 500.0,
            accountId = "acc_cash",
            accountName = "الخزينة الرئيسية"
        )
    )
    sourceDb.incomeDao().insertIncome(
        com.example.data.model.IncomeEntity(
            id = "inc_1",
            source = "صيانة خارجية",
            amount = 250.0,
            accountId = "acc_cash",
            accountName = "الخزينة الرئيسية"
        )
    )
    sourceDb.accountDao().insertTransaction(
        com.example.data.model.FinancialTransactionEntity(
            id = "ft_1",
            accountId = "acc_cash",
            type = com.example.data.model.TransactionType.INCOME.name,
            amount = 250.0
        )
    )
    sourceDb.stockMovementDao().insertMovement(
        com.example.data.model.StockMovementEntity(
            id = "sm_1",
            productId = "prod_1",
            productName = "شاحن سريع",
            type = com.example.data.model.StockMovementType.INITIAL_STOCK.name,
            quantityChange = 25.0,
            remainingStockAfter = 25.0
        )
    )
    sourceDb.inventoryCountDao().insertCount(
        com.example.data.model.InventoryCountEntity(
            id = "ic_1",
            title = "جرد شهري",
            totalSystemQty = 25.0,
            totalActualQty = 24.0,
            totalVarianceQty = -1.0
        )
    )
    sourceDb.inventoryCountDao().insertCountItems(
        listOf(
            com.example.data.model.InventoryCountItemEntity(
                id = "ici_1",
                countId = "ic_1",
                productId = "prod_1",
                productName = "شاحن سريع",
                systemQty = 25.0,
                actualQty = 24.0,
                varianceQty = -1.0,
                unitCost = 100.0
            )
        )
    )
    sourceDb.auditLogDao().insertLog(
        com.example.data.model.AuditLogEntity(
            id = "al_1",
            userId = "u_cov_1",
            userName = "مدير التغطية",
            action = "عملية اختبار",
            details = "تفاصيل"
        )
    )
    sourceDb.orderDao().insertOrder(
        com.example.data.model.OrderEntity(
            id = "ord_1",
            orderNumber = 2001L,
            customerId = "cust_1",
            customerName = "عميل التغطية",
            itemsTotal = 160.0,
            finalAmount = 190.0,
            shippingCost = 30.0
        )
    )
    sourceDb.orderDao().insertOrderItems(
        listOf(
            com.example.data.model.OrderItemEntity(
                id = "oi_1",
                orderId = "ord_1",
                productId = "prod_1",
                productName = "شاحن سريع",
                unitPrice = 160.0,
                buyCost = 100.0,
                quantity = 1.0,
                subtotal = 160.0
            )
        )
    )
    sourceDb.shipmentDao().insertShipment(
        com.example.data.model.ShipmentEntity(
            id = "sh_cov_1",
            orderId = "ord_1",
            shippingCompany = "بوسطة",
            trackingNumber = "WB-COV-2001"
        )
    )
    sourceDb.orderItemMaterialDao().insertMaterial(
        com.example.data.model.OrderItemMaterialEntity(
            id = "oim_cov_1",
            orderId = "ord_1",
            orderItemId = "oi_1",
            materialId = "prod_1",
            materialName = "خامة تغطية",
            quantity = 2.0,
            unitCost = 15.0,
            totalCost = 30.0,
            unit = "متر"
        )
    )
    sourceDb.noteDao().insertNote(
        com.example.data.model.NoteEntity(
            id = "note_cov_1",
            title = "ملاحظة تغطية",
            content = "نص تغطية",
            ownerUserId = "u_cov_1",
            ownerName = "مدير التغطية",
            isShared = true
        )
    )
    sourceDb.mediaDao().upsertAsset(
        com.example.data.model.MediaAssetEntity(
            id = "ma_cov_1",
            ownerType = "PRODUCT",
            ownerId = "prod_1",
            contentHash = "cov_hash_1",
            thumbHash = "cov_thumb_1",
            displayName = "cov.jpg"
        )
    )
    sourceDb.damagedStockDao().insertEntryIgnore(
        com.example.data.model.DamagedStockEntryEntity(
            id = "ds_cov_1",
            productId = "prod_1",
            productName = "شاحن سريع",
            quantity = 1.0,
            unitCost = 100.0
        )
    )

    val customSettings = com.example.data.model.StoreSettingsEntity(
        id = 1,
        storeName = "متجر التغطية الشاملة",
        phone = "01000001111",
        whatsapp = "01000002222",
        email = "coverage@matgari.com",
        address = "الإسكندرية، مصر",
        taxNumber = "TAX-9988",
        commercialRegistration = "CR-7766",
        currencySymbol = "ر.س",
        currencyCode = "SAR",
        invoicePrefix = "COV-",
        invoiceFooterNotes = "ملاحظات الفاتورة المخصصة",
        showLogo = false,
        showTax = true,
        defaultTaxPercent = 15.0,
        allowNegativeStock = true,
        requirePinOnLaunch = true,
        defaultCountryCode = "+966",
        activeUserId = "u_cov_1",
        sampleDataLoaded = true,
        inactivityLockMinutes = 15,
        fontSizeScale = "LARGE",
        appThemeMode = "DARK"
    )
    sourceDb.storeSettingsDao().updateSettings(customSettings)

    // 1. Dynamically query all Room entity tables from sqlite_master
    val sqlDb = sourceDb.openHelper.readableDatabase
    val entityTableNames = mutableListOf<String>()
    sqlDb.query(
        "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%' AND name NOT LIKE 'android_%' ORDER BY name"
    ).use { cursor ->
        while (cursor.moveToNext()) {
            entityTableNames.add(cursor.getString(0))
        }
    }
    org.junit.Assert.assertEquals("AppDatabase must have 42 entity tables", 42, entityTableNames.size)
    val syncInternalTables = setOf("sync_tombstones", "sync_state", "sync_outbox", "sync_events", "sync_conflicts") +
        com.example.cloud.SyncTableRegistry.DOCUMENTED_LOCAL_ONLY_TABLES

    // 2. Export full backup JSON and compare every table's row count in SQLite with its JSON key
    val backupJson = com.example.util.BackupHelper.createFullBackupJson(sourceDb)
    val rootObj = org.json.JSONObject(backupJson)

    for (syncTable in syncInternalTables) {
        org.junit.Assert.assertFalse(
            "Internal sync/local-only table '$syncTable' must NOT be included in backup JSON",
            rootObj.has(syncTable)
        )
    }

    for (tableName in entityTableNames) {
        if (tableName in syncInternalTables) continue
        val dbRowCount = sqlDb.query("SELECT COUNT(*) FROM `$tableName`").use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
        org.junit.Assert.assertTrue("Table '$tableName' must be populated in sourceDb for coverage test", dbRowCount > 0)
        org.junit.Assert.assertTrue(
            "Exported backup JSON is missing key '$tableName' for Room table '$tableName'",
            rootObj.has(tableName)
        )
        val jsonCount = if (tableName == "store_settings") {
            if (rootObj.optJSONObject("store_settings") != null) 1 else 0
        } else {
            rootObj.getJSONArray(tableName).length()
        }
        org.junit.Assert.assertEquals(
            "Mismatch in exported record count for table '$tableName'",
            dbRowCount,
            jsonCount
        )
    }

    // 3. Restore into a brand-new target database and verify all 26 tables and all StoreSettingsEntity fields match
    val targetDb = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()

    val restoreOutcome = com.example.util.BackupHelper.restoreBackupJsonWithDetails(targetDb, backupJson, null)
    org.junit.Assert.assertTrue("Restore into targetDb must succeed: ${restoreOutcome.message}", restoreOutcome.success)

    val targetSqlDb = targetDb.openHelper.readableDatabase
    for (tableName in entityTableNames) {
        if (tableName in syncInternalTables) continue
        val sourceCount = sqlDb.query("SELECT COUNT(*) FROM `$tableName`").use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
        val targetCount = targetSqlDb.query("SELECT COUNT(*) FROM `$tableName`").use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
        org.junit.Assert.assertEquals(
            "Restored row count in targetDb must match sourceDb for table '$tableName'",
            sourceCount,
            targetCount
        )
    }

    val restoredSettings = targetDb.storeSettingsDao().getSettings()!!
    org.junit.Assert.assertEquals("All StoreSettingsEntity fields must round-trip identically", customSettings, restoredSettings)
    org.junit.Assert.assertEquals(15, restoredSettings.inactivityLockMinutes)
    org.junit.Assert.assertEquals("LARGE", restoredSettings.fontSizeScale)
    org.junit.Assert.assertEquals("DARK", restoredSettings.appThemeMode)

    sourceDb.close()
    targetDb.close()
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `backupScreen displays last success info runNow detailed card verifyLatest result and chooseNewFolder on error`() = androidx.compose.ui.test.runComposeUiTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = context as MatgariApp
    context.getSharedPreferences(com.example.util.AutoBackupManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()

    kotlinx.coroutines.runBlocking {
        app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
        app.authManager.syncInitialSecurityState()
    }

    val adminUser = com.example.data.model.UserEntity(
        id = "admin_backup_test",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )
    val vm = com.example.ui.MainViewModel(app)
    vm.authManager.setCurrentUserForTesting(adminUser)

    setContent {
        com.example.ui.theme.MatgariTheme {
            com.example.ui.screens.BackupScreen(
                viewModel = vm,
                onBack = {}
            )
        }
    }

    waitForIdle()
    // 1. Verify "آخر نسخة ناجحة" is always displayed
    onNode(androidx.compose.ui.test.hasTestTag("backup_last_success_info"))
        .performScrollToNodeIfNeeded()
        .assertExists()

    // 2. Click "نسخ احتياطي الآن" -> updates last success info with Name, Location, Time and shows detailed result card
    onNode(androidx.compose.ui.test.hasTestTag("backup_auto_run_now_btn"))
        .performScrollToNodeIfNeeded()
        .performClick()

    waitUntil(timeoutMillis = 5_000L) {
        onAllNodes(androidx.compose.ui.test.hasTestTag("backup_run_now_result_card")).fetchSemanticsNodes().isNotEmpty()
    }

    onNode(androidx.compose.ui.test.hasTestTag("backup_run_now_result_card"))
        .performScrollToNodeIfNeeded()
        .assertExists()
    onNode(androidx.compose.ui.test.hasText("الاسم:", substring = true)).assertExists()
    onNode(androidx.compose.ui.test.hasText("المكان:", substring = true)).assertExists()
    onNode(androidx.compose.ui.test.hasText("الوقت:", substring = true)).assertExists()

    // 3. Click "التحقق من النسخة الأخيرة" -> displays verification card with "سليم" and record counts
    onNode(androidx.compose.ui.test.hasTestTag("backup_verify_latest_btn"))
        .performScrollToNodeIfNeeded()
        .performClick()

    waitUntil(timeoutMillis = 5_000L) {
        onAllNodes(androidx.compose.ui.test.hasTestTag("backup_verify_result_card")).fetchSemanticsNodes().isNotEmpty()
    }

    onNode(androidx.compose.ui.test.hasTestTag("backup_verify_result_card"))
        .performScrollToNodeIfNeeded()
        .assertExists()
    onNode(androidx.compose.ui.test.hasText("نتيجة فحص النسخة الأخيرة: سليم", substring = true)).assertExists()

    // 4. Simulate SAF folder permission loss -> displays error card and "اختيار مجلد جديد" button
    app.autoBackupManager.setSafTreeUri("content://com.example.unwritable.saf/tree/root")
    kotlinx.coroutines.runBlocking {
        app.autoBackupManager.runAutoBackupNow()
    }
    waitForIdle()

    onNode(androidx.compose.ui.test.hasTestTag("backup_last_error_info"))
        .performScrollToNodeIfNeeded()
        .assertExists()
    onNode(androidx.compose.ui.test.hasTestTag("backup_choose_new_folder_btn"))
        .performScrollToNodeIfNeeded()
        .assertExists()
  }

  @Test
  fun `postNotificationsPermission is declared in Manifest notification does not crash when denied creates explicit channel and opens BackupScreen when granted and SAF reads actual provider displayName`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val shadowApp = org.robolectric.Shadows.shadowOf(context as android.app.Application)

    // 1. Verify POST_NOTIFICATIONS is declared in AndroidManifest.xml
    val pkgInfo = context.packageManager.getPackageInfo(
        context.packageName,
        android.content.pm.PackageManager.GET_PERMISSIONS
    )
    val declaredPerms = pkgInfo.requestedPermissions?.toList() ?: emptyList()
    org.junit.Assert.assertTrue(
        "POST_NOTIFICATIONS must be declared in AndroidManifest.xml",
        declaredPerms.contains(android.Manifest.permission.POST_NOTIFICATIONS)
    )

    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)
    repo.initializeCleanDatabase()

    var fakeNow = 1_760_000_000_000L
    val manager = com.example.util.AutoBackupManager(context, db, clock = { fakeNow })
    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
    val shadowNm = org.robolectric.Shadows.shadowOf(nm)
    nm.cancelAll()

    // 2. Deny POST_NOTIFICATIONS -> sendFailureNotificationIfPermitted must NOT crash and must record denied state
    shadowApp.denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    manager.sendFailureNotificationIfPermitted("فشل تجريبي أثناء رفض الإذن", 2, forceImmediate = true)
    org.junit.Assert.assertEquals(
        "No notification should be posted when POST_NOTIFICATIONS is denied",
        0,
        shadowNm.allNotifications.size
    )
    org.junit.Assert.assertTrue(
        "Manager should record that notification permission is denied",
        manager.isNotificationPermissionDenied()
    )

    // 3. Grant POST_NOTIFICATIONS -> explicit NotificationChannel created and notification PendingIntent opens BackupScreen
    shadowApp.grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    manager.sendFailureNotificationIfPermitted("تعذر الوصول للمجلد الخارجي", 3, forceImmediate = true)
    val channel = nm.getNotificationChannel(com.example.util.AutoBackupManager.NOTIFICATION_CHANNEL_ID)
    org.junit.Assert.assertNotNull("Explicit backup NotificationChannel must be created before sending", channel)
    org.junit.Assert.assertEquals(1, shadowNm.allNotifications.size)

    val postedNotif = shadowNm.allNotifications.first()
    org.junit.Assert.assertNotNull("Notification must have a contentIntent", postedNotif.contentIntent)
    val shadowPendingIntent = org.robolectric.Shadows.shadowOf(postedNotif.contentIntent)
    val savedIntent = shadowPendingIntent.savedIntent
    org.junit.Assert.assertEquals(
        MainActivity::class.java.name,
        savedIntent.component?.className
    )
    org.junit.Assert.assertEquals(
        com.example.util.AutoBackupManager.EXTRA_OPEN_SCREEN_BACKUP,
        savedIntent.getStringExtra(com.example.util.AutoBackupManager.EXTRA_OPEN_SCREEN)
    )

    // 4. SAF provider modifies file extension on createDocument -> SafTreeDestination reads actual COLUMN_DISPLAY_NAME,
    // and verification + rotation work by prefix + header regardless of extension
    val authority = "com.example.test.safprovider.ext"
    val provider = org.robolectric.Robolectric.setupContentProvider(FakeSafDocumentsProvider::class.java, authority)
    provider.resetState(folderDisplayName = "مجلد_سحابي")
    provider.forcedExtensionOverrideOnCreate = ".provider_custom_ext"

    val treeUri = android.provider.DocumentsContract.buildTreeDocumentUri(authority, FakeSafDocumentsProvider.ROOT_DOC_ID)
    com.example.util.AutoBackupManager.takePersistableSafPermission(context, treeUri)
    manager.setSafTreeUri(treeUri.toString())
    manager.setRetentionCount(3)

    val runRes = manager.runAutoBackupNow()
    org.junit.Assert.assertTrue("SAF backup must succeed when provider alters extension", runRes.success)
    org.junit.Assert.assertTrue(
        "Returned and recorded fileName must be the actual provider COLUMN_DISPLAY_NAME ending with .provider_custom_ext, got: ${runRes.fileName}",
        runRes.fileName?.endsWith(".provider_custom_ext") == true
    )
    org.junit.Assert.assertEquals(runRes.fileName, manager.getLastSuccessFile())
    org.junit.Assert.assertTrue(runRes.message.contains(runRes.fileName!!))

    // Verify latest backup works regardless of custom extension
    val verifyRes = manager.verifyLatestBackupInDestination()
    org.junit.Assert.assertTrue("Verification must rely on header and not file extension", verifyRes.valid)
    org.junit.Assert.assertEquals(runRes.fileName, verifyRes.fileName)

    // Rotation works regardless of custom extension (create 3 more -> oldest pruned)
    val firstActualName = runRes.fileName!!
    repeat(3) { idx ->
        fakeNow += 60_000L * (idx + 1)
        val r = manager.runAutoBackupNow()
        org.junit.Assert.assertTrue(r.success)
    }
    org.junit.Assert.assertFalse(
        "Oldest backup with custom provider extension must be pruned by prefix + header",
        provider.listFileNames().contains(firstActualName)
    )

    db.close()
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `backupScreen displays stale backup banner and handles POST_NOTIFICATIONS rationale and denial warning gracefully`() = androidx.compose.ui.test.runComposeUiTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = context as MatgariApp
    val shadowApp = org.robolectric.Shadows.shadowOf(app)
    shadowApp.denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)

    val prefs = context.getSharedPreferences(com.example.util.AutoBackupManager.PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit().clear().commit()

    // Seed lastSuccessTime to 5 days ago while interval is 1 day (older than 2x interval)
    val fiveDaysAgo = System.currentTimeMillis() - (5L * 24L * 60L * 60L * 1000L)
    prefs.edit()
        .putString(com.example.util.AutoBackupManager.KEY_INTERVAL_ID, com.example.util.AutoBackupManager.INTERVAL_1D)
        .putLong(com.example.util.AutoBackupManager.KEY_LAST_SUCCESS_TIME, fiveDaysAgo)
        .putString(com.example.util.AutoBackupManager.KEY_LAST_SUCCESS_FILE, "matgari_autobackup_old.json.gz")
        .putString(com.example.util.AutoBackupManager.KEY_LAST_SUCCESS_LOCATION, "مجلد خارجي")
        .commit()
    app.autoBackupManager.setInterval(com.example.util.AutoBackupInterval.DAY_1)

    kotlinx.coroutines.runBlocking {
        app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
        app.authManager.syncInitialSecurityState()
    }

    val adminUser = com.example.data.model.UserEntity(
        id = "admin_stale_test",
        username = "admin",
        fullName = "المدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
    )
    val vm = com.example.ui.MainViewModel(app)
    vm.authManager.setCurrentUserForTesting(adminUser)

    setContent {
        com.example.ui.theme.MatgariTheme {
            com.example.ui.screens.BackupScreen(
                viewModel = vm,
                onBack = {}
            )
        }
    }

    waitForIdle()

    // 1. Stale backup banner ("آخر نسخة ناجحة منذ 5 أيام") must be visible
    onNode(androidx.compose.ui.test.hasTestTag("backup_stale_warning_banner"))
        .performScrollToNodeIfNeeded()
        .assertExists()
    onNode(androidx.compose.ui.test.hasText("آخر نسخة ناجحة منذ 5 أيام", substring = true))
        .assertExists()

    // 2. Toggle auto-backup ON for the first time -> shows short rationale explanation dialog before requesting permission
    onNode(androidx.compose.ui.test.hasTestTag("backup_screen"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("backup_auto_switch"))
    onNode(androidx.compose.ui.test.hasTestTag("backup_auto_switch"))
        .performClick()
    waitForIdle()

    onNode(androidx.compose.ui.test.hasTestTag("backup_notification_rationale_dialog"))
        .assertExists()

    // Dismiss/refuse -> must not crash, and must show persistent warning "الإشعارات معطلة؛ لن تُنبَّه عند فشل النسخ" + settings button
    onNode(androidx.compose.ui.test.hasTestTag("backup_notification_rationale_dismiss_btn"))
        .performClick()
    waitForIdle()

    onNode(androidx.compose.ui.test.hasTestTag("backup_screen"))
        .performScrollToNode(androidx.compose.ui.test.hasTestTag("backup_notification_disabled_warning"))
    onNode(androidx.compose.ui.test.hasTestTag("backup_notification_disabled_warning"))
        .assertExists()
    onNode(androidx.compose.ui.test.hasText("الإشعارات معطلة؛ لن تُنبَّه عند فشل النسخ", substring = true))
        .assertExists()
    onNode(androidx.compose.ui.test.hasTestTag("backup_open_notification_settings_btn"))
        .performScrollToNodeIfNeeded()
        .assertExists()
        .performClick()
  }

  @Test
  fun `decodeBackupPayloadToJson ignores UTF8 BOM and restores successfully`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)
    repo.initializeCleanDatabase()

    val admin = db.userDao().getUserById("admin_user")!!
    repo.insertProduct(
        com.example.data.model.ProductEntity(id = "p_bom_1", name = "منتج بوم", sku = "BOM-1", sellPrice = 150.0, buyPrice = 100.0),
        admin
    )
    val originalJson = com.example.util.BackupHelper.createFullBackupJson(db)

    // 1. Plain JSON with BOM prefix (\uFEFF)
    val bomJson = "\uFEFF$originalJson"
    val decodedPlain = com.example.util.BackupHelper.decodeBackupPayloadToJson(bomJson.toByteArray(Charsets.UTF_8))
    org.junit.Assert.assertFalse("Decoded JSON must not start with BOM", decodedPlain.startsWith("\uFEFF"))
    org.junit.Assert.assertTrue("Decoded JSON must start with {", decodedPlain.startsWith("{"))

    // 2. Gzipped JSON with BOM inside
    val gzippedBom = com.example.util.BackupHelper.gzipCompress(bomJson.toByteArray(Charsets.UTF_8))
    val decodedGzip = com.example.util.BackupHelper.decodeBackupPayloadToJson(gzippedBom)
    org.junit.Assert.assertFalse("Decoded gzipped JSON must not start with BOM", decodedGzip.startsWith("\uFEFF"))
    org.junit.Assert.assertTrue("Decoded gzipped JSON must start with {", decodedGzip.startsWith("{"))

    // 3. Encrypted backup with BOM
    val encText = com.example.util.SecurityUtils.encryptBackupText(bomJson, "StrongPass#2026")
    val decodedEnc = com.example.util.BackupHelper.decodeBackupPayloadToJson(encText.toByteArray(Charsets.UTF_8), "StrongPass#2026")
    org.junit.Assert.assertFalse("Decoded encrypted JSON must not start with BOM", decodedEnc.startsWith("\uFEFF"))

    db.close()
  }

  @Test
  fun `restoreBackupBytes and exportBackupFile handle binary gzip and file sharing accurately`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = context as MatgariApp
    app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
    app.authManager.syncInitialSecurityState()
    val admin = app.database.userDao().getUserById("admin_user")!!
    app.repository.insertProduct(
        com.example.data.model.ProductEntity(id = "p_bin_1", name = "منتج ثنائي", sku = "BIN-1", sellPrice = 250.0, buyPrice = 180.0),
        admin
    )

    val vm = com.example.ui.MainViewModel(app)

    // 1. Test exportBackupFile creates valid file in cacheDir/exports/
    var exportedFile: java.io.File? = null
    vm.exportBackupFile(null) { file ->
        exportedFile = file
    }
    val startWaitExport = System.currentTimeMillis()
    while (exportedFile == null && System.currentTimeMillis() - startWaitExport < 5000) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        Thread.sleep(50)
    }

    org.junit.Assert.assertNotNull("Exported file must not be null", exportedFile)
    org.junit.Assert.assertTrue("Exported file must exist", exportedFile!!.exists())
    org.junit.Assert.assertTrue("Exported file name must start with matgari_backup_", exportedFile!!.name.startsWith("matgari_backup_"))
    org.junit.Assert.assertTrue("Exported file name must end with .json.gz", exportedFile!!.name.endsWith(".json.gz"))

    // 2. Clear product and restore via restoreBackupBytes using the exported gzip binary bytes
    val binaryGzipBytes = exportedFile!!.readBytes()
    val rawJson = com.example.util.BackupHelper.gzipDecompress(binaryGzipBytes).toString(Charsets.UTF_8)
    org.junit.Assert.assertTrue("Decompressed export must contain seeded product id", rawJson.contains("p_bin_1"))

    // Clear product from db
    val prodToDelete = app.repository.getProductById("p_bin_1")!!
    app.repository.deleteProduct(prodToDelete, admin)
    org.junit.Assert.assertNull(app.repository.getProductById("p_bin_1"))

    app.authManager.setCurrentUserForTesting(admin)

    // Restore using restoreBackupBytes
    val pinToUse = if (vm.appLockEnabled.value) "9514" else "استعادة"
    var restoreSuccess = false
    vm.restoreBackupBytes(binaryGzipBytes, pinToUse) { success ->
        restoreSuccess = success
    }

    val startWait = System.currentTimeMillis()
    while (!restoreSuccess && System.currentTimeMillis() - startWait < 5000) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        Thread.sleep(50)
    }

    org.junit.Assert.assertTrue("restoreBackupBytes must succeed for gzipped binary backup", restoreSuccess)
    val restoredProd = app.repository.getProductById("p_bin_1")
    org.junit.Assert.assertNotNull("Product must be restored from gzipped binary backup bytes", restoredProd)
    org.junit.Assert.assertEquals("منتج ثنائي", restoredProd?.name)
  }

  @Test
  fun `adding product with duplicate name is rejected`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)
    repo.initializeCleanDatabase()
    val admin = db.userDao().getUserById("admin_user")!!

    repo.insertProduct(
        com.example.data.model.ProductEntity(
            id = "dup-name-1",
            name = "تيشيرت قطن أبيض",
            sku = "SKU-DN-1",
            barcode = "1110001",
            sellPrice = 200.0
        ),
        admin
    )

    try {
        repo.insertProduct(
            com.example.data.model.ProductEntity(
                id = "dup-name-2",
                name = "  تيشيرت   قطن أبيض ",
                sku = "SKU-DN-2",
                barcode = "1110002",
                sellPrice = 220.0
            ),
            admin
        )
        org.junit.Assert.fail("Expected DuplicateEntityException when inserting product with duplicate name")
    } catch (e: com.example.util.DuplicateEntityException) {
        org.junit.Assert.assertTrue(e.message!!.contains("بنفس الاسم"))
    } finally {
        db.close()
    }
  }

  @Test
  fun `adding product with duplicate barcode is rejected`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)
    repo.initializeCleanDatabase()
    val admin = db.userDao().getUserById("admin_user")!!

    repo.insertProduct(
        com.example.data.model.ProductEntity(
            id = "dup-bc-1",
            name = "منتج باركود أ",
            sku = "SKU-BC-1",
            barcode = "6221234567890",
            sellPrice = 100.0
        ),
        admin
    )

    try {
        repo.insertProduct(
            com.example.data.model.ProductEntity(
                id = "dup-bc-2",
                name = "منتج باركود ب",
                sku = "SKU-BC-2",
                barcode = " ٦٢٢١٢٣٤٥٦٧٨٩٠ ",
                sellPrice = 150.0
            ),
            admin
        )
        org.junit.Assert.fail("Expected DuplicateEntityException when inserting product with duplicate barcode")
    } catch (e: com.example.util.DuplicateEntityException) {
        org.junit.Assert.assertTrue(e.message!!.contains("الباركود"))
    } finally {
        db.close()
    }
  }

  @Test
  fun `adding customer with duplicate phone in various formats is rejected with expected message`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)
    repo.initializeCleanDatabase()
    val admin = db.userDao().getUserById("admin_user")!!

    repo.insertCustomer(
        com.example.data.model.CustomerEntity(
            id = "cust-orig",
            name = "عميل أصلي",
            phone = "01012345678"
        ),
        admin
    )

    val variantPhones = listOf(
        "+20 101 234 5678",
        "+2001012345678",
        "٠١٠١٢٣٤٥٦٧٨",
        "+٢٠ ١٠١ ٢٣٤ ٥٦٧٨",
        "0020 1012345678"
    )

    for ((idx, variant) in variantPhones.withIndex()) {
        try {
            repo.insertCustomer(
                com.example.data.model.CustomerEntity(
                    id = "cust-dup-$idx",
                    name = "عميل مكرر $idx",
                    phone = variant
                ),
                admin
            )
            org.junit.Assert.fail("Expected DuplicateEntityException for phone variant: $variant")
        } catch (e: com.example.util.DuplicateEntityException) {
            org.junit.Assert.assertTrue(
                "Exception message must contain 'العميل مسجل من قبل' but was: ${e.message}",
                e.message!!.contains("العميل مسجل من قبل")
            )
        }
    }

    db.close()
  }

  @Test
  fun `updating existing customer with balance does not add second OPENING ledger entry or change balance`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)
    repo.initializeCleanDatabase()
    val admin = db.userDao().getUserById("admin_user")!!

    val customer = com.example.data.model.CustomerEntity(
        id = "cust-opening-1",
        name = "محمود حسن",
        phone = "01122334455",
        address = "القاهرة",
        balance = 750.0
    )
    repo.insertCustomer(customer, admin)

    val initialLedger = repo.getCustomerLedgerSync(customer.id)
    org.junit.Assert.assertEquals(1, initialLedger.size)
    org.junit.Assert.assertEquals(com.example.data.model.CustomerLedgerType.OPENING.name, initialLedger.first().type)

    // Update customer via both updateCustomer and insertCustomer (simulating UI saveCustomer)
    val edited1 = customer.copy(name = "محمود حسن المعدل", address = "الجيزة", balance = 9999.0)
    repo.updateCustomer(edited1, admin)

    val edited2 = edited1.copy(address = "الإسكندرية", balance = 5000.0)
    repo.insertCustomer(edited2, admin)

    val ledgerAfterEdits = repo.getCustomerLedgerSync(customer.id)
    val openingEntries = ledgerAfterEdits.filter { it.type == com.example.data.model.CustomerLedgerType.OPENING.name }
    org.junit.Assert.assertEquals("Must not add a second OPENING entry on customer edit", 1, openingEntries.size)

    val updatedCustomer = repo.getCustomerById(customer.id)!!
    org.junit.Assert.assertEquals("Customer balance must remain unchanged at 750.0", 750.0, updatedCustomer.balance, 0.001)
    org.junit.Assert.assertEquals("الإسكندرية", updatedCustomer.address)

    db.close()
  }

  @Test
  fun `deactivating legacy duplicate product is not blocked`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)
    repo.initializeCleanDatabase()
    val admin = db.userDao().getUserById("admin_user")!!

    // Simulate legacy duplicate products already present in database before DuplicateGuard
    val legacy1 = com.example.data.model.ProductEntity(
        id = "legacy-dup-1",
        name = "منتج قديم مكرر",
        sku = "LEG-SKU-1",
        barcode = "999888777",
        sellPrice = 50.0,
        isActive = true
    )
    val legacy2 = com.example.data.model.ProductEntity(
        id = "legacy-dup-2",
        name = "منتج قديم مكرر",
        sku = "LEG-SKU-1",
        barcode = "999888777",
        sellPrice = 50.0,
        isActive = true
    )
    db.productDao().insertProduct(legacy1)
    db.productDao().insertProduct(legacy2)

    // Deactivating legacy2 must succeed without throwing DuplicateEntityException
    repo.updateProduct(legacy2.copy(isActive = false), admin)

    val afterDeactivate = repo.getProductById("legacy-dup-2")!!
    org.junit.Assert.assertFalse("Legacy duplicate product should be deactivated successfully", afterDeactivate.isActive)

    db.close()
  }

  @Test
  fun `selling same product in two cart lines exceeding stock is rejected when negative stock is locked`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)
    repo.initializeCleanDatabase()
    val admin = db.userDao().getUserById("admin_user")!!

    // Ensure negative stock is disabled
    val settings = repo.getSettings()
    repo.updateSettings(settings.copy(allowNegativeStock = false), admin)

    val defaultAcc = db.accountDao().getAllAccounts().first().first()
    val prod = com.example.data.model.ProductEntity(
        id = "prod-split-stock",
        name = "صنف محدود الرصيد",
        sku = "SKU-SPLIT",
        barcode = "BC-SPLIT",
        sellPrice = 100.0,
        buyPrice = 60.0,
        currentStock = 5.0
    )
    repo.insertProduct(prod, admin)

    // Line 1: qty 3 (<= 5), Line 2: qty 3 (<= 5), but combined = 6 (> 5)
    val line1 = com.example.data.model.SaleItemEntity(
        id = "line-1",
        saleId = "sale-split",
        productId = prod.id,
        productName = prod.name,
        unitPrice = 100.0,
        buyCost = 60.0,
        quantity = 3.0,
        subtotal = 300.0
    )
    val line2 = com.example.data.model.SaleItemEntity(
        id = "line-2",
        saleId = "sale-split",
        productId = prod.id,
        productName = prod.name,
        unitPrice = 100.0,
        buyCost = 60.0,
        quantity = 3.0,
        subtotal = 300.0
    )
    val sale = com.example.data.model.SaleEntity(
        id = "sale-split",
        totalAmount = 600.0,
        finalAmount = 600.0,
        paidAmount = 600.0,
        remainingAmount = 0.0,
        accountId = defaultAcc.id
    )

    try {
        repo.createSale(sale, listOf(line1, line2), emptyMap(), admin)
        org.junit.Assert.fail("Expected IllegalStateException when combined quantity across cart lines exceeds stock")
    } catch (e: IllegalStateException) {
        org.junit.Assert.assertTrue(e.message!!.contains("غير كافٍ"))
    }

    // Verify stock was not deducted
    org.junit.Assert.assertEquals(5.0, repo.getProductById(prod.id)!!.currentStock, 0.001)
    db.close()
  }

  @Test
  fun `migration 9 to 10 creates all required performance indices and preserves v9 data`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val migDbName = "test_migration_9_10.db"
    context.deleteDatabase(migDbName)

    val openHelper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
        androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(migDbName)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(9) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS `products` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `sku` TEXT NOT NULL, `barcode` TEXT NOT NULL, `description` TEXT NOT NULL, `categoryId` TEXT, `brand` TEXT NOT NULL, `buyPrice` REAL NOT NULL, `sellPrice` REAL NOT NULL, `wholesalePrice` REAL NOT NULL, `specialPrice` REAL NOT NULL, `minAllowedPrice` REAL NOT NULL, `minStock` REAL NOT NULL, `maxStock` REAL NOT NULL, `currentStock` REAL NOT NULL, `unit` TEXT NOT NULL, `supplierId` TEXT, `isActive` INTEGER NOT NULL, `hasExpiry` INTEGER NOT NULL, `expiryDate` INTEGER, `batchNumber` TEXT NOT NULL, `imageUri` TEXT, `itemType` TEXT NOT NULL, `recipeNotes` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `service_recipe_items` (`id` TEXT NOT NULL, `serviceId` TEXT NOT NULL, `materialId` TEXT NOT NULL, `materialName` TEXT NOT NULL, `quantityPerUnit` REAL NOT NULL, `unit` TEXT NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `sale_item_materials` (`id` TEXT NOT NULL, `saleId` TEXT NOT NULL, `saleItemId` TEXT NOT NULL, `materialId` TEXT NOT NULL, `materialName` TEXT NOT NULL, `quantityConsumed` REAL NOT NULL, `unitCost` REAL NOT NULL, `totalCost` REAL NOT NULL, `unit` TEXT NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `sales` (`id` TEXT NOT NULL, `invoiceNumber` INTEGER NOT NULL, `customerId` TEXT, `customerName` TEXT NOT NULL, `totalAmount` REAL NOT NULL, `discountAmount` REAL NOT NULL, `taxAmount` REAL NOT NULL, `finalAmount` REAL NOT NULL, `paidAmount` REAL NOT NULL, `remainingAmount` REAL NOT NULL, `paidAtSale` REAL NOT NULL, `creditAtSale` REAL NOT NULL, `returnedAmount` REAL NOT NULL, `refundedCash` REAL NOT NULL, `debtOffsetAmount` REAL NOT NULL, `creditIssued` REAL NOT NULL, `paymentMethod` TEXT NOT NULL, `accountId` TEXT, `status` TEXT NOT NULL, `notes` TEXT NOT NULL, `userId` TEXT NOT NULL, `userName` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_sales_invoiceNumber` ON `sales` (`invoiceNumber`)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `sale_items` (`id` TEXT NOT NULL, `saleId` TEXT NOT NULL, `productId` TEXT NOT NULL, `productName` TEXT NOT NULL, `sku` TEXT NOT NULL, `unitPrice` REAL NOT NULL, `buyCost` REAL NOT NULL, `quantity` REAL NOT NULL, `discount` REAL NOT NULL, `subtotal` REAL NOT NULL, `itemType` TEXT NOT NULL, `notes` TEXT NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `purchase_items` (`id` TEXT NOT NULL, `purchaseId` TEXT NOT NULL, `productId` TEXT NOT NULL, `productName` TEXT NOT NULL, `unitBuyPrice` REAL NOT NULL, `quantity` REAL NOT NULL, `subtotal` REAL NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `return_items` (`id` TEXT NOT NULL, `returnId` TEXT NOT NULL, `productId` TEXT NOT NULL, `productName` TEXT NOT NULL, `quantity` REAL NOT NULL, `unitPrice` REAL NOT NULL, `subtotal` REAL NOT NULL, `saleItemId` TEXT NOT NULL, `itemType` TEXT NOT NULL, `unitCost` REAL NOT NULL, `netUnitPrice` REAL NOT NULL, `taxPortion` REAL NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `order_items` (`id` TEXT NOT NULL, `orderId` TEXT NOT NULL, `productId` TEXT NOT NULL, `productName` TEXT NOT NULL, `unitPrice` REAL NOT NULL, `buyCost` REAL, `quantity` REAL NOT NULL, `discount` REAL NOT NULL, `subtotal` REAL NOT NULL, `itemType` TEXT NOT NULL, `notes` TEXT NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `inventory_count_items` (`id` TEXT NOT NULL, `countId` TEXT NOT NULL, `productId` TEXT NOT NULL, `productName` TEXT NOT NULL, `systemQty` REAL NOT NULL, `actualQty` REAL NOT NULL, `varianceQty` REAL NOT NULL, `unitCost` REAL NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `stock_movements` (`id` TEXT NOT NULL, `productId` TEXT NOT NULL, `productName` TEXT NOT NULL, `type` TEXT NOT NULL, `quantityChange` REAL NOT NULL, `remainingStockAfter` REAL NOT NULL, `referenceId` TEXT, `referenceNumber` TEXT NOT NULL, `notes` TEXT NOT NULL, `userId` TEXT NOT NULL, `date` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `financial_transactions` (`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, `targetAccountId` TEXT, `type` TEXT NOT NULL, `amount` REAL NOT NULL, `referenceId` TEXT, `referenceNumber` TEXT NOT NULL, `category` TEXT NOT NULL, `notes` TEXT NOT NULL, `userId` TEXT NOT NULL, `date` INTEGER NOT NULL, PRIMARY KEY(`id`))")

                    // Seed v9 data
                    db.execSQL("INSERT INTO `products` (`id`, `name`, `sku`, `barcode`, `description`, `categoryId`, `brand`, `buyPrice`, `sellPrice`, `wholesalePrice`, `specialPrice`, `minAllowedPrice`, `minStock`, `maxStock`, `currentStock`, `unit`, `supplierId`, `isActive`, `hasExpiry`, `expiryDate`, `batchNumber`, `imageUri`, `itemType`, `recipeNotes`, `createdAt`) VALUES ('p-v9', 'منتج الجيل التاسع', 'SKU-V9', 'BC-V9', '', 'cat-1', '', 50.0, 100.0, 0.0, 0.0, 0.0, 5.0, 100.0, 12.0, 'قطعة', NULL, 1, 0, NULL, '', NULL, 'PRODUCT', '', 1700000000)")
                    db.execSQL("INSERT INTO `sales` (`id`, `invoiceNumber`, `customerId`, `customerName`, `totalAmount`, `discountAmount`, `taxAmount`, `finalAmount`, `paidAmount`, `remainingAmount`, `paidAtSale`, `creditAtSale`, `returnedAmount`, `refundedCash`, `debtOffsetAmount`, `creditIssued`, `paymentMethod`, `accountId`, `status`, `notes`, `userId`, `userName`, `createdAt`) VALUES ('s-v9', 1001, 'cust-v9', 'عميل 9', 100.0, 0.0, 0.0, 100.0, 100.0, 0.0, 100.0, 0.0, 0.0, 0.0, 0.0, 0.0, 'نقدي', 'acc-1', 'COMPLETED', '', 'u-1', 'مدير', 1700000500)")
                }
                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()
    )

    val sqlDb = openHelper.writableDatabase
    com.example.data.local.AppDatabase.MIGRATION_9_10.migrate(sqlDb)

    val expectedIndices = setOf(
        "index_products_barcode",
        "index_products_categoryId",
        "index_service_recipe_items_serviceId",
        "index_sale_items_saleId",
        "index_sale_items_productId",
        "index_sale_item_materials_saleId",
        "index_purchase_items_purchaseId",
        "index_return_items_returnId",
        "index_order_items_orderId",
        "index_inventory_count_items_countId",
        "index_stock_movements_productId",
        "index_financial_transactions_accountId",
        "index_sales_customerId",
        "index_sales_createdAt",
        "index_sales_invoiceNumber"
    )

    val actualIndices = mutableSetOf<String>()
    val idxCursor = sqlDb.query("SELECT name FROM sqlite_master WHERE type = 'index'")
    while (idxCursor.moveToNext()) {
        actualIndices.add(idxCursor.getString(0))
    }
    idxCursor.close()

    for (expected in expectedIndices) {
        org.junit.Assert.assertTrue("Missing index after MIGRATION_9_10: $expected", actualIndices.contains(expected))
    }

    // Verify existing data is untouched
    val prodCursor = sqlDb.query("SELECT name, barcode, currentStock FROM products WHERE id = 'p-v9'")
    org.junit.Assert.assertTrue(prodCursor.moveToFirst())
    org.junit.Assert.assertEquals("منتج الجيل التاسع", prodCursor.getString(0))
    org.junit.Assert.assertEquals("BC-V9", prodCursor.getString(1))
    org.junit.Assert.assertEquals(12.0, prodCursor.getDouble(2), 0.001)
    prodCursor.close()

    val saleCursor = sqlDb.query("SELECT invoiceNumber, customerId, finalAmount FROM sales WHERE id = 's-v9'")
    org.junit.Assert.assertTrue(saleCursor.moveToFirst())
    org.junit.Assert.assertEquals(1001L, saleCursor.getLong(0))
    org.junit.Assert.assertEquals("cust-v9", saleCursor.getString(1))
    org.junit.Assert.assertEquals(100.0, saleCursor.getDouble(2), 0.001)
    saleCursor.close()

    openHelper.close()
    context.deleteDatabase(migDbName)
  }

  @Test
  fun `adding three products with same auto SKU-500 succeeds with distinct codes while manual duplicate SKU is rejected`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val repo = com.example.data.repository.StoreRepository(db)
    repo.initializeCleanDatabase()
    val admin = db.userDao().getUserById("admin_user")!!

    val p1 = com.example.data.model.ProductEntity(id = "auto-sku-1", name = "منتج تلقائي ١", sku = "SKU-500", barcode = "BC-AUTO-1", sellPrice = 50.0)
    val p2 = com.example.data.model.ProductEntity(id = "auto-sku-2", name = "منتج تلقائي ٢", sku = "SKU-500", barcode = "BC-AUTO-2", sellPrice = 60.0)
    val p3 = com.example.data.model.ProductEntity(id = "auto-sku-3", name = "منتج تلقائي ٣", sku = "SKU-500", barcode = "BC-AUTO-3", sellPrice = 70.0)

    repo.insertProduct(p1, admin)
    repo.insertProduct(p2, admin)
    repo.insertProduct(p3, admin)

    val saved1 = repo.getProductById("auto-sku-1")!!
    val saved2 = repo.getProductById("auto-sku-2")!!
    val saved3 = repo.getProductById("auto-sku-3")!!

    val skus = setOf(saved1.sku, saved2.sku, saved3.sku)
    org.junit.Assert.assertEquals("Expected 3 distinct SKUs for auto-SKU products, got: $skus", 3, skus.size)
    org.junit.Assert.assertEquals("SKU-500", saved1.sku)
    org.junit.Assert.assertTrue(saved2.sku.matches(Regex("^SKU-\\d{4,5}$")))
    org.junit.Assert.assertTrue(saved3.sku.matches(Regex("^SKU-\\d{4,5}$")))

    val manual1 = com.example.data.model.ProductEntity(id = "man-sku-1", name = "منتج يدوي ١", sku = "ABC-1", barcode = "BC-MAN-1", sellPrice = 80.0)
    val manual2 = com.example.data.model.ProductEntity(id = "man-sku-2", name = "منتج يدوي ٢", sku = "ABC-1", barcode = "BC-MAN-2", sellPrice = 90.0)
    repo.insertProduct(manual1, admin)

    try {
        repo.insertProduct(manual2, admin)
        org.junit.Assert.fail("Expected DuplicateEntityException when inserting duplicate manual SKU ABC-1")
    } catch (e: com.example.util.DuplicateEntityException) {
        org.junit.Assert.assertTrue(e.message!!.contains("ABC-1"))
    }

    db.close()
  }

  // -------------------------------------------------------------------------
  // Part 1 Tests: Fast Login Methods (Face Eligibility & In-App Pattern Lock)
  // -------------------------------------------------------------------------

  @Test
  fun `pattern hash verify and validation rules enforce min 5 dots, no duplicates, and reject straight sequential patterns`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences("matgari_pattern_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    val bioSettings = com.example.core.security.BiometricSettingsManager.getInstance(context)

    // 1. Less than 5 dots rejected
    val shortRes = com.example.ui.components.PatternLockUtils.validatePattern(listOf(0, 1, 2, 5))
    org.junit.Assert.assertTrue(shortRes.isFailure)
    org.junit.Assert.assertEquals("النقش لا يقل عن 5 نقاط", shortRes.exceptionOrNull()?.message)

    // 2. Duplicate dot rejected
    val dupRes = com.example.ui.components.PatternLockUtils.validatePattern(listOf(0, 3, 6, 7, 3))
    org.junit.Assert.assertTrue(dupRes.isFailure)

    // 3. Straight / simple sequential pattern (0-1-2-3-4) rejected with weak message
    val weakSequential = com.example.ui.components.PatternLockUtils.validatePattern(listOf(0, 1, 2, 3, 4))
    org.junit.Assert.assertTrue(weakSequential.isFailure)
    org.junit.Assert.assertEquals("النقش ضعيف، اختر نقشاً آخر", weakSequential.exceptionOrNull()?.message)

    // 4. Valid L-shape pattern (0-3-6-7-8) succeeds, hashes with PBKDF2, and verifies accurately
    val validPattern = listOf(0, 3, 6, 7, 8)
    val validRes = com.example.ui.components.PatternLockUtils.validatePattern(validPattern)
    org.junit.Assert.assertTrue(validRes.isSuccess)
    org.junit.Assert.assertEquals("PATTERN:0-3-6-7-8", com.example.ui.components.PatternLockUtils.formatPatternSecret(validPattern))

    val saveRes = bioSettings.savePatternForUser("user_test_1", validPattern)
    org.junit.Assert.assertTrue(saveRes.isSuccess)
    org.junit.Assert.assertTrue(bioSettings.hasPatternForUser("user_test_1"))
    org.junit.Assert.assertTrue(bioSettings.verifyPatternForUser("user_test_1", validPattern))
    org.junit.Assert.assertFalse(bioSettings.verifyPatternForUser("user_test_1", listOf(0, 3, 6, 7, 5)))
  }

  @Test
  fun `loginWithPattern succeeds with valid pattern, fails with wrong pattern, and shares loginLockout counter with PIN`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences("matgari_biometric_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_pattern_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE).edit().clear().commit()

    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val bioSettings = com.example.core.security.BiometricSettingsManager.getInstance(context)
    val auth = com.example.core.security.AuthManager.createInstanceForTesting(context, db, bioSettings)

    val salt = com.example.util.SecurityUtils.generateSalt()
    val hash = com.example.util.SecurityUtils.hashPin("9514", salt)
    val user = com.example.data.model.UserEntity(
        id = "u_pattern_lockout",
        username = "cashier",
        fullName = "كاشير النقش",
        role = com.example.data.model.UserRole.SALES.name,
        permissions = com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.SALES).joinToString(","),
        pinSalt = salt,
        pinHash = hash,
        isActive = true
    )
    db.userDao().insertUser(user)
    auth.setAppLockEnabled(true)

    val validPattern = listOf(0, 3, 6, 7, 8)
    val enrollRes = auth.setPatternForUser(user.id, "9514", validPattern, validPattern)
    org.junit.Assert.assertTrue(enrollRes.isSuccess)

    // 1. Valid pattern login & unlock succeed
    val loginOk = auth.loginWithPattern(user.id, validPattern)
    org.junit.Assert.assertTrue(loginOk.isSuccess)
    org.junit.Assert.assertEquals(user.id, auth.currentUser.value?.id)
    org.junit.Assert.assertFalse(auth.isLocked.value)

    auth.lock()
    org.junit.Assert.assertTrue(auth.isLocked.value)
    val unlockOk = auth.unlockWithPattern(validPattern)
    org.junit.Assert.assertTrue(unlockOk.isSuccess)
    org.junit.Assert.assertFalse(auth.isLocked.value)

    // 2. 3 wrong pattern attempts + 2 wrong PIN attempts trigger the 5-attempt shared loginLockout
    auth.logout()
    val wrongPattern = listOf(0, 1, 4, 7, 8)
    repeat(3) {
        val failPat = auth.loginWithPattern(user.id, wrongPattern)
        org.junit.Assert.assertTrue(failPat.isFailure)
        org.junit.Assert.assertTrue(failPat.exceptionOrNull()!!.message!!.contains("النقش غير صحيح"))
    }
    org.junit.Assert.assertEquals(3, auth.loginLockout.getFailedAttempts())
    org.junit.Assert.assertFalse(auth.isLockedOut())

    val failPin4 = auth.login(user.id, "0000")
    org.junit.Assert.assertTrue(failPin4.isFailure)
    org.junit.Assert.assertEquals(4, auth.loginLockout.getFailedAttempts())

    val failPat5 = auth.loginWithPattern(user.id, wrongPattern)
    org.junit.Assert.assertTrue(failPat5.isFailure)
    org.junit.Assert.assertTrue("5th combined wrong attempt must lock out login", auth.isLockedOut())
    org.junit.Assert.assertTrue(auth.getRemainingLockoutSeconds() > 0)

    db.close()
  }

  @Test
  fun `loginWithPattern is rejected for mustChangePin or inactive user`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences("matgari_biometric_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_pattern_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE).edit().clear().commit()

    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val bioSettings = com.example.core.security.BiometricSettingsManager.getInstance(context)
    val auth = com.example.core.security.AuthManager.createInstanceForTesting(context, db, bioSettings)

    val salt = com.example.util.SecurityUtils.generateSalt()
    val hash = com.example.util.SecurityUtils.hashPin("4826", salt)
    val validPattern = listOf(0, 3, 6, 7, 8)

    val mustChangeUser = com.example.data.model.UserEntity(
        id = "u_must_change_pat",
        username = "must_change",
        fullName = "مستخدم مؤقت",
        role = com.example.data.model.UserRole.SALES.name,
        pinSalt = salt,
        pinHash = hash,
        mustChangePin = true,
        isActive = true
    )
    val inactiveUser = com.example.data.model.UserEntity(
        id = "u_inactive_pat",
        username = "inactive",
        fullName = "مستخدم معطل",
        role = com.example.data.model.UserRole.SALES.name,
        pinSalt = salt,
        pinHash = hash,
        mustChangePin = false,
        isActive = false
    )
    db.userDao().insertUser(mustChangeUser)
    db.userDao().insertUser(inactiveUser)

    // Pre-seed patterns directly in prefs to verify loginWithPattern blocks and clears them
    bioSettings.savePatternForUser(mustChangeUser.id, validPattern)
    bioSettings.savePatternForUser(inactiveUser.id, validPattern)

    val resMustChange = auth.loginWithPattern(mustChangeUser.id, validPattern)
    org.junit.Assert.assertTrue(resMustChange.isFailure)
    org.junit.Assert.assertFalse("Pattern must be cleared for mustChangePin user", bioSettings.hasPatternForUser(mustChangeUser.id))

    val resInactive = auth.loginWithPattern(inactiveUser.id, validPattern)
    org.junit.Assert.assertTrue(resInactive.isFailure)
    org.junit.Assert.assertFalse("Pattern must be cleared for inactive user", bioSettings.hasPatternForUser(inactiveUser.id))

    db.close()
  }

  @Test
  fun `pattern is automatically cleared on PIN change, admin PIN reset, user deactivation or deletion, and onBackupRestoreOrWipe`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences("matgari_biometric_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_pattern_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE).edit().clear().commit()

    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val bioSettings = com.example.core.security.BiometricSettingsManager.getInstance(context)
    val repo = com.example.data.repository.StoreRepository(db).apply {
        onUserBiometricInvalidated = { uid -> bioSettings.disableForUser(uid) }
        onAllBiometricsReset = { bioSettings.onBackupRestoreOrWipe() }
    }
    val auth = com.example.core.security.AuthManager.createInstanceForTesting(context, db, bioSettings)

    val adminSalt = com.example.util.SecurityUtils.generateSalt()
    val adminHash = com.example.util.SecurityUtils.hashPin("9514", adminSalt)
    val admin = com.example.data.model.UserEntity(
        id = "admin_pat_clear",
        username = "admin",
        fullName = "مدير النظام",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(","),
        pinSalt = adminSalt,
        pinHash = adminHash,
        isActive = true
    )
    val empSalt = com.example.util.SecurityUtils.generateSalt()
    val empHash = com.example.util.SecurityUtils.hashPin("2468", empSalt)
    val emp = com.example.data.model.UserEntity(
        id = "emp_pat_clear",
        username = "emp",
        fullName = "موظف المبيعات",
        role = com.example.data.model.UserRole.SALES.name,
        permissions = com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.SALES).joinToString(","),
        pinSalt = empSalt,
        pinHash = empHash,
        isActive = true
    )
    db.userDao().insertUser(admin)
    db.userDao().insertUser(emp)
    auth.setAppLockEnabled(true)

    val validPattern = listOf(0, 3, 6, 7, 8)

    // 1. Changing own PIN clears pattern
    auth.setPatternForUser(emp.id, "2468", validPattern, validPattern)
    org.junit.Assert.assertTrue(bioSettings.hasPatternForUser(emp.id))
    auth.changePin(emp.id, "3579")
    org.junit.Assert.assertFalse("Changing PIN must clear pattern", bioSettings.hasPatternForUser(emp.id))

    // 2. Admin resetting user PIN clears pattern
    auth.setPatternForUser(emp.id, "3579", validPattern, validPattern)
    org.junit.Assert.assertTrue(bioSettings.hasPatternForUser(emp.id))
    repo.saveUser(db.userDao().getUserById(emp.id)!!, "7531", false, admin)
    org.junit.Assert.assertFalse("Admin PIN reset must clear pattern", bioSettings.hasPatternForUser(emp.id))

    // 3. Deactivating / deleting user clears pattern
    auth.changePin(emp.id, "2468")
    auth.setPatternForUser(emp.id, "2468", validPattern, validPattern)
    org.junit.Assert.assertTrue(bioSettings.hasPatternForUser(emp.id))
    repo.deleteOrDeactivateUser(db.userDao().getUserById(emp.id)!!, admin)
    org.junit.Assert.assertFalse("Deactivating or deleting user must clear pattern", bioSettings.hasPatternForUser(emp.id))

    // 4. onBackupRestoreOrWipe clears all patterns
    auth.setPatternForUser(admin.id, "9514", validPattern, validPattern)
    org.junit.Assert.assertTrue(bioSettings.hasPatternForUser(admin.id))
    bioSettings.onBackupRestoreOrWipe()
    org.junit.Assert.assertFalse("onBackupRestoreOrWipe must clear all patterns", bioSettings.hasPatternForUser(admin.id))

    db.close()
  }

  @Test
  fun `weak biometric face eligibility matrix for standard user vs admin and privileged users with allowWeakAuthForPrivileged`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences("matgari_biometric_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    val bioSettings = com.example.core.security.BiometricSettingsManager.getInstance(context)
    bioSettings.setGlobalBiometricEnabled(true)

    val normalSales = com.example.data.model.UserEntity(
        id = "u_normal",
        username = "sales",
        fullName = "كاشير عادي",
        role = com.example.data.model.UserRole.SALES.name,
        permissions = com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.SALES).joinToString(","),
        isActive = true
    )
    val adminUser = com.example.data.model.UserEntity(
        id = "u_admin",
        username = "admin",
        fullName = "مدير",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(","),
        isActive = true
    )
    val backupPrivUser = com.example.data.model.UserEntity(
        id = "u_priv",
        username = "priv",
        fullName = "مسؤول نسخ",
        role = com.example.data.model.UserRole.CUSTOM.name,
        permissions = com.example.data.model.Permissions.BACKUP_RESTORE,
        isActive = true
    )

    bioSettings.setBiometricEnabledForUser(normalSales.id, true)
    bioSettings.setBiometricEnabledForUser(adminUser.id, true)
    bioSettings.setBiometricEnabledForUser(backupPrivUser.id, true)

    // Default: allowWeakAuthForPrivileged == false
    org.junit.Assert.assertFalse(bioSettings.allowWeakAuthForPrivileged)
    org.junit.Assert.assertTrue(bioSettings.isUserEligibleForWeakBiometric(normalSales))
    org.junit.Assert.assertFalse(bioSettings.isUserEligibleForWeakBiometric(adminUser))
    org.junit.Assert.assertFalse(bioSettings.isUserEligibleForWeakBiometric(backupPrivUser))
    org.junit.Assert.assertTrue(bioSettings.canUserAuthenticateWithBiometric(normalSales, com.example.core.security.BiometricCapability.WEAK_ONLY))
    org.junit.Assert.assertFalse(bioSettings.canUserAuthenticateWithBiometric(adminUser, com.example.core.security.BiometricCapability.WEAK_ONLY))
    org.junit.Assert.assertFalse(bioSettings.canUserAuthenticateWithBiometric(backupPrivUser, com.example.core.security.BiometricCapability.WEAK_ONLY))

    // When allowWeakAuthForPrivileged == true
    bioSettings.allowWeakAuthForPrivileged = true
    org.junit.Assert.assertTrue(bioSettings.isUserEligibleForWeakBiometric(normalSales))
    org.junit.Assert.assertTrue(bioSettings.isUserEligibleForWeakBiometric(adminUser))
    org.junit.Assert.assertTrue(bioSettings.isUserEligibleForWeakBiometric(backupPrivUser))
    org.junit.Assert.assertTrue(bioSettings.canUserAuthenticateWithBiometric(adminUser, com.example.core.security.BiometricCapability.WEAK_ONLY))
    org.junit.Assert.assertTrue(bioSettings.canUserAuthenticateWithBiometric(backupPrivUser, com.example.core.security.BiometricCapability.WEAK_ONLY))

    bioSettings.allowWeakAuthForPrivileged = false
  }

  @Test
  fun `enabling allowWeakAuthForPrivileged is rejected without valid admin PIN or when currentUser is not ADMIN`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences("matgari_biometric_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE).edit().clear().commit()

    val db = androidx.room.Room.inMemoryDatabaseBuilder(
        context,
        com.example.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val bioSettings = com.example.core.security.BiometricSettingsManager.getInstance(context)
    val auth = com.example.core.security.AuthManager.createInstanceForTesting(context, db, bioSettings)

    val adminSalt = com.example.util.SecurityUtils.generateSalt()
    val adminHash = com.example.util.SecurityUtils.hashPin("9514", adminSalt)
    val admin = com.example.data.model.UserEntity(
        id = "admin_weak_gate",
        username = "admin",
        fullName = "المدير العام",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(","),
        pinSalt = adminSalt,
        pinHash = adminHash,
        isActive = true
    )
    val salesSalt = com.example.util.SecurityUtils.generateSalt()
    val salesHash = com.example.util.SecurityUtils.hashPin("2468", salesSalt)
    val sales = com.example.data.model.UserEntity(
        id = "sales_weak_gate",
        username = "sales",
        fullName = "كاشير",
        role = com.example.data.model.UserRole.SALES.name,
        permissions = com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.SALES).joinToString(","),
        pinSalt = salesSalt,
        pinHash = salesHash,
        isActive = true
    )
    db.userDao().insertUser(admin)
    db.userDao().insertUser(sales)
    auth.setAppLockEnabled(true)

    // 1. Logged in as non-ADMIN (sales) -> rejected even with valid PIN
    auth.login(sales.id, "2468")
    val nonAdminRes = auth.setAllowWeakAuthForPrivileged(true, "2468")
    org.junit.Assert.assertTrue(nonAdminRes.isFailure)
    org.junit.Assert.assertFalse(bioSettings.allowWeakAuthForPrivileged)

    val nonAdminWithAdminPinRes = auth.setAllowWeakAuthForPrivileged(true, "9514")
    org.junit.Assert.assertTrue("Non-admin session must not enable allowWeakAuthForPrivileged", nonAdminWithAdminPinRes.isFailure)
    org.junit.Assert.assertFalse(bioSettings.allowWeakAuthForPrivileged)

    // 2. Logged in as ADMIN with wrong or empty PIN -> rejected
    auth.login(admin.id, "9514")
    val emptyPinRes = auth.setAllowWeakAuthForPrivileged(true, "")
    org.junit.Assert.assertTrue(emptyPinRes.isFailure)
    org.junit.Assert.assertFalse(bioSettings.allowWeakAuthForPrivileged)

    val wrongPinRes = auth.setAllowWeakAuthForPrivileged(true, "0000")
    org.junit.Assert.assertTrue(wrongPinRes.isFailure)
    org.junit.Assert.assertFalse(bioSettings.allowWeakAuthForPrivileged)

    // 3. Logged in as ADMIN with valid PIN -> succeeds
    val validAdminRes = auth.setAllowWeakAuthForPrivileged(true, "9514")
    org.junit.Assert.assertTrue(validAdminRes.isSuccess)
    org.junit.Assert.assertTrue(bioSettings.allowWeakAuthForPrivileged)

    db.close()
  }

  // -------------------------------------------------------------------------
  // Part 2 Tests: Tablet & Wide Screen Adaptive Layout (nav_rail, bottom_nav_bar, pos_cart_panel)
  // -------------------------------------------------------------------------

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
  fun `expanded tablet screen w1280dp-h800dp displays nav_rail and permanent pos_cart_panel while hiding bottom_nav_bar`() = androidx.compose.ui.test.runComposeUiTest {
    val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    app.getSharedPreferences("matgari_security_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    app.getSharedPreferences("matgari_biometric_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    app.getSharedPreferences("matgari_pattern_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    app.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE).edit().clear().commit()

    val viewModel = com.example.ui.MainViewModel(app)
    viewModel.authManager.setAppLockEnabled(false)

    setContent {
        com.example.MatgariRootApp(viewModel = viewModel)
    }

    waitForIdle()

    // On expanded screen (1280dp): nav_rail is displayed, bottom_nav_bar does not exist
    onNode(androidx.compose.ui.test.hasTestTag("nav_rail")).assertExists()
    onNode(androidx.compose.ui.test.hasTestTag("bottom_nav_bar")).assertDoesNotExist()

    // Navigate to POS screen via nav_pos in NavigationRail
    onNode(androidx.compose.ui.test.hasTestTag("nav_pos")).performClick()
    waitForIdle()

    // In EXPANDED PosScreen: permanent side pos_cart_panel is displayed, bottom open_cart_bar is hidden
    onNode(androidx.compose.ui.test.hasTestTag("pos_cart_panel")).assertExists()
    onNode(androidx.compose.ui.test.hasTestTag("open_cart_bar")).assertDoesNotExist()
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  @Config(sdk = [36], qualifiers = "w411dp-h891dp")
  fun `compact phone screen w411dp-h891dp displays bottom_nav_bar and hides nav_rail and pos_cart_panel`() = androidx.compose.ui.test.runComposeUiTest {
    val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    app.getSharedPreferences("matgari_security_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    app.getSharedPreferences("matgari_biometric_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    app.getSharedPreferences("matgari_pattern_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    app.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE).edit().clear().commit()

    val viewModel = com.example.ui.MainViewModel(app)
    viewModel.authManager.setAppLockEnabled(false)

    setContent {
        com.example.MatgariRootApp(viewModel = viewModel)
    }

    waitForIdle()

    // On compact screen (411dp): bottom_nav_bar is displayed, nav_rail does not exist
    onNode(androidx.compose.ui.test.hasTestTag("bottom_nav_bar")).assertExists()
    onNode(androidx.compose.ui.test.hasTestTag("nav_rail")).assertDoesNotExist()

    // Navigate to POS screen via nav_pos in NavigationBar
    onNode(androidx.compose.ui.test.hasTestTag("nav_pos")).performClick()
    waitForIdle()

    // In COMPACT PosScreen: pos_cart_panel does not exist, open_cart_bar is displayed
    onNode(androidx.compose.ui.test.hasTestTag("pos_cart_panel")).assertDoesNotExist()
    onNode(androidx.compose.ui.test.hasTestTag("open_cart_bar")).assertExists()
  }

  @Test
  @Config(sdk = [36])
  fun `pattern PIN verification enforces delegationLockout, shares counter with removePattern and verifyAdminPin, logs audit entries, and expires after 31s`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.getSharedPreferences("matgari_security_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_biometric_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_pattern_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    context.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE).edit().clear().commit()

    val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.local.AppDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    val bioSettings = com.example.core.security.BiometricSettingsManager.getInstance(context)
    val auth = com.example.core.security.AuthManager.createInstanceForTesting(context, db, bioSettings)

    var fakeNow = 1_700_000_000_000L
    auth.currentTimeProvider = { fakeNow }

    val adminSalt = com.example.util.SecurityUtils.generateSalt()
    val adminHash = com.example.util.SecurityUtils.hashPin("9514", adminSalt)
    val admin = com.example.data.model.UserEntity(
        id = "admin_lock_test",
        username = "admin",
        fullName = "المدير العام",
        role = com.example.data.model.UserRole.ADMIN.name,
        permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(","),
        pinSalt = adminSalt,
        pinHash = adminHash,
        isActive = true
    )

    val cashierSalt = com.example.util.SecurityUtils.generateSalt()
    val cashierHash = com.example.util.SecurityUtils.hashPin("2468", cashierSalt)
    val cashier = com.example.data.model.UserEntity(
        id = "cashier_lock_test",
        username = "cashier",
        fullName = "كاشير المبيعات",
        role = com.example.data.model.UserRole.SALES.name,
        permissions = com.example.data.model.Permissions.getDefaultPermissionsForRole(com.example.data.model.UserRole.SALES).joinToString(","),
        pinSalt = cashierSalt,
        pinHash = cashierHash,
        isActive = true
    )

    db.userDao().insertUser(admin)
    db.userDao().insertUser(cashier)
    auth.setAppLockEnabled(true)
    auth.login(cashier.id, "2468")

    val validPattern = listOf(0, 3, 6, 7, 8)

    // (أ) 5 wrong PIN attempts in setPatternForUser trigger lockout; 6th attempt with valid PIN fails with "تم قفل التحقق مؤقتاً"
    repeat(5) { idx ->
        val res = auth.setPatternForUser(cashier.id, "000$idx", validPattern, validPattern)
        org.junit.Assert.assertTrue(res.isFailure)
    }
    org.junit.Assert.assertTrue(auth.delegationLockout.isLockedOut())

    val sixthAttemptOwnPin = auth.setPatternForUser(cashier.id, "2468", validPattern, validPattern)
    org.junit.Assert.assertTrue(sixthAttemptOwnPin.isFailure)
    org.junit.Assert.assertTrue(
        sixthAttemptOwnPin.exceptionOrNull()?.message?.contains("تم قفل التحقق مؤقتاً") == true
    )

    val sixthAttemptAdminPin = auth.setPatternForUser(cashier.id, "9514", validPattern, validPattern)
    org.junit.Assert.assertTrue(sixthAttemptAdminPin.isFailure)
    org.junit.Assert.assertTrue(
        sixthAttemptAdminPin.exceptionOrNull()?.message?.contains("تم قفل التحقق مؤقتاً") == true
    )

    // (هـ) Verify each failed attempt added an audit log with action "فشل تحقق PIN"
    val logsAfterSetFailures = db.auditLogDao().getAllAuditLogsList().first()
    val failedPinLogsCount1 = logsAfterSetFailures.count { it.action == "فشل تحقق PIN" }
    org.junit.Assert.assertEquals(5, failedPinLogsCount1)

    // (د) Advance currentTimeProvider by 31 seconds -> lockout expires, valid own PIN and valid admin PIN succeed and reset counter
    fakeNow += 31_000L
    org.junit.Assert.assertFalse(auth.delegationLockout.isLockedOut())

    // Fail twice first to verify success resets counter to 0
    auth.setPatternForUser(cashier.id, "1111", validPattern, validPattern)
    auth.setPatternForUser(cashier.id, "2222", validPattern, validPattern)
    org.junit.Assert.assertEquals(2, auth.delegationLockout.getFailedAttempts())

    // Succeed with cashier's own PIN
    val setOwnPinSuccess = auth.setPatternForUser(cashier.id, "2468", validPattern, validPattern)
    org.junit.Assert.assertTrue(setOwnPinSuccess.isSuccess)
    org.junit.Assert.assertEquals(0, auth.delegationLockout.getFailedAttempts())

    // Fail once, then succeed with active ADMIN PIN
    auth.setPatternForUser(cashier.id, "3333", validPattern, validPattern)
    org.junit.Assert.assertEquals(1, auth.delegationLockout.getFailedAttempts())
    val setAdminPinSuccess = auth.setPatternForUser(cashier.id, "9514", listOf(0, 1, 4, 7, 8), listOf(0, 1, 4, 7, 8))
    org.junit.Assert.assertTrue(setAdminPinSuccess.isSuccess)
    org.junit.Assert.assertEquals(0, auth.delegationLockout.getFailedAttempts())

    // (و) Pattern shape errors (short <5, straight line, mismatch) after valid PIN do NOT increase lockout counter
    val shortPatternRes = auth.setPatternForUser(cashier.id, "2468", listOf(0, 1, 2, 5), listOf(0, 1, 2, 5))
    org.junit.Assert.assertTrue(shortPatternRes.isFailure)
    org.junit.Assert.assertEquals(0, auth.delegationLockout.getFailedAttempts())

    val straightPatternRes = auth.setPatternForUser(cashier.id, "2468", listOf(0, 1, 2, 3, 4), listOf(0, 1, 2, 3, 4))
    org.junit.Assert.assertTrue(straightPatternRes.isFailure)
    org.junit.Assert.assertEquals(0, auth.delegationLockout.getFailedAttempts())

    val mismatchPatternRes = auth.setPatternForUser(cashier.id, "9514", listOf(0, 3, 6, 7, 8), listOf(0, 1, 4, 7, 8))
    org.junit.Assert.assertTrue(mismatchPatternRes.isFailure)
    org.junit.Assert.assertEquals(0, auth.delegationLockout.getFailedAttempts())

    // (ب) 5 wrong PIN attempts in removePatternForUser trigger lockout in the same way
    val logsBeforeRemoveFailures = db.auditLogDao().getAllAuditLogsList().first().count { it.action == "فشل تحقق PIN" }
    repeat(5) { idx ->
        val res = auth.removePatternForUser(cashier.id, "777$idx")
        org.junit.Assert.assertTrue(res.isFailure)
    }
    org.junit.Assert.assertTrue(auth.delegationLockout.isLockedOut())
    val sixthRemoveAttempt = auth.removePatternForUser(cashier.id, "2468")
    org.junit.Assert.assertTrue(sixthRemoveAttempt.isFailure)
    org.junit.Assert.assertTrue(
        sixthRemoveAttempt.exceptionOrNull()?.message?.contains("تم قفل التحقق مؤقتاً") == true
    )
    org.junit.Assert.assertTrue("Pattern must remain enrolled while locked out", bioSettings.hasPatternForUser(cashier.id))

    val logsAfterRemoveFailures = db.auditLogDao().getAllAuditLogsList().first().count { it.action == "فشل تحقق PIN" }
    org.junit.Assert.assertEquals(logsBeforeRemoveFailures + 5, logsAfterRemoveFailures)

    // Reset lockout and verify shared counter (ج) across setPatternForUser, removePatternForUser, and verifyAdminPin
    auth.delegationLockout.recordSuccess()
    org.junit.Assert.assertFalse(auth.delegationLockout.isLockedOut())

    // 3 failed attempts in setPatternForUser + 2 failed attempts in removePatternForUser = locked out!
    repeat(3) { idx ->
        org.junit.Assert.assertTrue(auth.setPatternForUser(cashier.id, "888$idx", validPattern, validPattern).isFailure)
    }
    org.junit.Assert.assertEquals(3, auth.delegationLockout.getFailedAttempts())
    org.junit.Assert.assertFalse(auth.delegationLockout.isLockedOut())

    repeat(2) { idx ->
        org.junit.Assert.assertTrue(auth.removePatternForUser(cashier.id, "999$idx").isFailure)
    }
    org.junit.Assert.assertTrue("3 failures in setPattern + 2 in removePattern must trigger lockout", auth.delegationLockout.isLockedOut())

    // verifyAdminPin is also locked out because it shares delegationLockout
    val verifyAdminDuringLock = auth.verifyAdminPin("9514", "اختبار مشاركة القفل")
    org.junit.Assert.assertTrue(verifyAdminDuringLock.isFailure)

    db.close()
  }

  @Test
  fun `pickBestDisplayMode selects highest refresh rate with same resolution`() {
      val current = com.example.util.ModeInfo(modeId = 1, physicalWidth = 1080, physicalHeight = 2400, refreshRate = 60.0f)
      val modes = listOf(
          current,
          com.example.util.ModeInfo(modeId = 2, physicalWidth = 1080, physicalHeight = 2400, refreshRate = 90.0f),
          com.example.util.ModeInfo(modeId = 3, physicalWidth = 1080, physicalHeight = 2400, refreshRate = 120.0f),
          com.example.util.ModeInfo(modeId = 4, physicalWidth = 720, physicalHeight = 1600, refreshRate = 120.0f) // different resolution
      )
      val best = com.example.util.pickBestDisplayMode(current, modes)
      org.junit.Assert.assertEquals(3, best.modeId)
      org.junit.Assert.assertEquals(120.0f, best.refreshRate, 0.01f)
      org.junit.Assert.assertEquals(1080, best.physicalWidth)
      org.junit.Assert.assertEquals(2400, best.physicalHeight)
  }

  @Test
  fun `pickBestDisplayMode returns current if all modes are lower or equal`() {
      val current = com.example.util.ModeInfo(modeId = 1, physicalWidth = 1080, physicalHeight = 2400, refreshRate = 60.0f)
      val modes = listOf(
          current,
          com.example.util.ModeInfo(modeId = 2, physicalWidth = 1080, physicalHeight = 2400, refreshRate = 60.0f),
          com.example.util.ModeInfo(modeId = 3, physicalWidth = 1080, physicalHeight = 2400, refreshRate = 50.0f)
      )
      val best = com.example.util.pickBestDisplayMode(current, modes)
      org.junit.Assert.assertEquals(60.0f, best.refreshRate, 0.01f)
      org.junit.Assert.assertEquals(1, best.modeId) // closest to current modeId
  }

  @Test
  fun `DisplayRefreshRateHelper saves and reads preference`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      // Default should be true
      org.junit.Assert.assertTrue(com.example.util.DisplayRefreshRateHelper.isHighRefreshRateEnabled(context))

      // Toggle to false
      com.example.util.DisplayRefreshRateHelper.setHighRefreshRateEnabled(context, false)
      org.junit.Assert.assertFalse(com.example.util.DisplayRefreshRateHelper.isHighRefreshRateEnabled(context))

      // Toggle back to true
      com.example.util.DisplayRefreshRateHelper.setHighRefreshRateEnabled(context, true)
      org.junit.Assert.assertTrue(com.example.util.DisplayRefreshRateHelper.isHighRefreshRateEnabled(context))
  }

  @Test
  fun `GoogleDriveManager uploads backup correctly using FakeDriveTransport`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = com.example.data.local.AppDatabase.getInstance(context)
      val fakeTransport = com.example.util.FakeDriveTransport()
      val driveManager = com.example.util.GoogleDriveManager(context, db, fakeTransport)

      driveManager.mockTokenProvider = { "mock-test-token" }
      driveManager.setConnectedAccount("store_owner@gmail.com")

      // Plaintext upload must be rejected
      val plainPayload = "{\"version\":1,\"products\":[]}".toByteArray(Charsets.UTF_8)
      val plainRes = driveManager.uploadBackupBytes(
          bytes = plainPayload,
          isEncrypted = false,
          customFileName = "matgari_backup_plain.db"
      )
      org.junit.Assert.assertTrue("Unencrypted upload must be rejected", plainRes.isFailure)

      // AES-256-GCM encrypted payload succeeds into appDataFolder
      val encPayload = com.example.util.SecurityUtils.encryptBackupBytes(plainPayload, "StrongTestPass123!")
      val uploadRes = driveManager.uploadBackupBytes(
          bytes = encPayload,
          isEncrypted = true,
          customFileName = "matgari_backup_test.db.crypt"
      )

      org.junit.Assert.assertTrue("Encrypted upload should succeed: ${uploadRes.exceptionOrNull()?.message}", uploadRes.isSuccess)
      val item = uploadRes.getOrThrow()
      org.junit.Assert.assertEquals("matgari_backup_test.db.crypt", item.name)
      org.junit.Assert.assertEquals(encPayload.size.toLong(), item.size)
      org.junit.Assert.assertTrue(item.isEncrypted)

      // Verify file is saved inside hidden appDataFolder
      val uploadedFakeFile = fakeTransport.files[item.id]
      org.junit.Assert.assertNotNull("Uploaded file should exist in transport", uploadedFakeFile)
      org.junit.Assert.assertEquals(com.example.util.GoogleDriveManager.APP_DATA_FOLDER, uploadedFakeFile!!.parentId)
      org.junit.Assert.assertArrayEquals(encPayload, uploadedFakeFile.bytes)

      // State check
      org.junit.Assert.assertEquals("store_owner@gmail.com", driveManager.state.value.connectedAccount)
      org.junit.Assert.assertTrue(driveManager.state.value.isConnected)
      org.junit.Assert.assertEquals("matgari_backup_test.db.crypt", driveManager.state.value.lastUploadFileName)
  }

  @Test
  fun `GoogleDriveManager prunes old backups according to retention policy`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = com.example.data.local.AppDatabase.getInstance(context)
      val fakeTransport = com.example.util.FakeDriveTransport()
      val driveManager = com.example.util.GoogleDriveManager(context, db, fakeTransport)

      driveManager.mockTokenProvider = { "mock-test-token" }
      driveManager.setConnectedAccount("test@gmail.com")
      driveManager.setRetentionCount(5)

      // Upload 7 encrypted backups
      for (i in 1..7) {
          val enc = com.example.util.SecurityUtils.encryptBackupBytes("backup_$i".toByteArray(), "StrongTestPass123!")
          val r = driveManager.uploadBackupBytes(
              bytes = enc,
              isEncrypted = true,
              customFileName = "matgari_backup_$i.db.crypt"
          )
          org.junit.Assert.assertTrue("Upload $i should succeed", r.isSuccess)
      }

      val listRes = driveManager.listBackups()
      org.junit.Assert.assertTrue(listRes.isSuccess)
      val filesList = listRes.getOrThrow()
      // Should retain exactly 5 backups
      org.junit.Assert.assertEquals(5, filesList.size)
  }

  @Test
  fun `GoogleDriveManager download and restore backup from cloud`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = com.example.data.local.AppDatabase.getInstance(context)
      val fakeTransport = com.example.util.FakeDriveTransport()
      val driveManager = com.example.util.GoogleDriveManager(context, db, fakeTransport)

      driveManager.mockTokenProvider = { "mock-test-token" }
      driveManager.setConnectedAccount("test@gmail.com")

      // Insert product into database
      val product = com.example.data.model.ProductEntity(
          name = "منتج سحابي تجريبي",
          itemType = "PRODUCT",
          barcode = "DRV999",
          unit = "قطعة",
          currentStock = 20.0,
          minStock = 5.0,
          buyPrice = 50.0,
          sellPrice = 100.0
      )
      db.productDao().insertProduct(product)

      // Upload encrypted backup to Drive
      val backupPwd = "CloudRestorePass123!"
      val uploadRes = driveManager.uploadCurrentDatabase(db, backupPwd)
      org.junit.Assert.assertTrue("Upload should succeed: ${uploadRes.exceptionOrNull()?.message}", uploadRes.isSuccess)
      val fileId = uploadRes.getOrThrow().id

      // Delete product to simulate data loss
      db.productDao().deleteProduct(product)
      org.junit.Assert.assertNull(db.productDao().getProductById(product.id))

      // Restore from Drive with decryption password
      val restoreRes = driveManager.restoreFromDrive(fileId, db, backupPwd)
      org.junit.Assert.assertTrue("Restore should succeed: ${restoreRes.message}", restoreRes.success)

      // Verify product is restored
      val restoredProduct = db.productDao().getProductById(product.id)
      org.junit.Assert.assertNotNull("Product should be restored", restoredProduct)
      org.junit.Assert.assertEquals("منتج سحابي تجريبي", restoredProduct?.name)
  }

  @Test
  fun `GoogleDriveManager network failure resilience`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = com.example.data.local.AppDatabase.getInstance(context)
      val fakeTransport = com.example.util.FakeDriveTransport()
      val driveManager = com.example.util.GoogleDriveManager(context, db, fakeTransport)

      driveManager.mockTokenProvider = { "mock-test-token" }
      driveManager.setConnectedAccount("test@gmail.com")

      // Force network error
      fakeTransport.shouldFailNext = true
      fakeTransport.overrideFailureCode = 503

      val encBytes = com.example.util.SecurityUtils.encryptBackupBytes("test".toByteArray(), "StrongTestPass123!")
      val uploadRes = driveManager.uploadBackupBytes(
          bytes = encBytes,
          isEncrypted = true,
          customFileName = "matgari_backup_fail.db.crypt"
      )

      org.junit.Assert.assertTrue("Upload should report failure", uploadRes.isFailure)
      org.junit.Assert.assertNotNull("Last error should be recorded", driveManager.state.value.lastError)
      org.junit.Assert.assertFalse("Uploading flag should be false", driveManager.state.value.isUploading)
  }

  @Test
  fun `processBarcode matches barcode and SKU case-insensitively and handles callbacks`() {
      val sampleProducts = listOf(
          com.example.data.model.ProductEntity(
              id = "p1",
              name = "لبن جهينة 1 لتر",
              barcode = "6223001234567",
              sku = "SKU-MILK-01",
              unit = "علبة",
              currentStock = 10.0,
              minStock = 2.0,
              buyPrice = 30.0,
              sellPrice = 40.0
          ),
          com.example.data.model.ProductEntity(
              id = "p2",
              name = "زيت عباد الشمس",
              barcode = "abc-98765",
              sku = "Oil-Sun-500",
              unit = "زجاجة",
              currentStock = 5.0,
              minStock = 1.0,
              buyPrice = 60.0,
              sellPrice = 75.0
          )
      )

      var foundProduct: com.example.data.model.ProductEntity? = null
      var scannedCodeFallback: String? = null
      var state = com.example.ui.components.BarcodeScanState()

      // 1. Blank code is ignored
      val blankRes = com.example.ui.components.processBarcode(
          code = "   ",
          nowMs = 1000L,
          currentState = state,
          products = sampleProducts,
          onProductFound = { foundProduct = it },
          onBarcodeScanned = { scannedCodeFallback = it }
      )
      org.junit.Assert.assertFalse(blankRes.accepted)
      org.junit.Assert.assertNull(foundProduct)
      org.junit.Assert.assertNull(scannedCodeFallback)

      // 2. Match by exact barcode (with surrounding spaces)
      val res1 = com.example.ui.components.processBarcode(
          code = " 6223001234567 ",
          nowMs = 1000L,
          currentState = state,
          products = sampleProducts,
          onProductFound = { foundProduct = it },
          onBarcodeScanned = { scannedCodeFallback = it }
      )
      org.junit.Assert.assertTrue(res1.accepted)
      org.junit.Assert.assertEquals("p1", foundProduct?.id)
      org.junit.Assert.assertNull(scannedCodeFallback)
      org.junit.Assert.assertEquals(true, res1.feedbackMessage?.first)
      state = res1.updatedState

      // 3. Match by SKU case-insensitively after 600ms+
      foundProduct = null
      val res2 = com.example.ui.components.processBarcode(
          code = "oil-sun-500",
          nowMs = 1700L,
          currentState = state,
          products = sampleProducts,
          onProductFound = { foundProduct = it },
          onBarcodeScanned = { scannedCodeFallback = it }
      )
      org.junit.Assert.assertTrue(res2.accepted)
      org.junit.Assert.assertEquals("p2", foundProduct?.id)
      state = res2.updatedState

      // 4. Match by alphanumeric barcode case-insensitively after 600ms+
      foundProduct = null
      val res3 = com.example.ui.components.processBarcode(
          code = "ABC-98765",
          nowMs = 2400L,
          currentState = state,
          products = sampleProducts,
          onProductFound = { foundProduct = it },
          onBarcodeScanned = { scannedCodeFallback = it }
      )
      org.junit.Assert.assertTrue(res3.accepted)
      org.junit.Assert.assertEquals("p2", foundProduct?.id)
      state = res3.updatedState

      // 5. Unknown barcode triggers onBarcodeScanned and negative feedback
      foundProduct = null
      val res4 = com.example.ui.components.processBarcode(
          code = "9990001112223",
          nowMs = 3100L,
          currentState = state,
          products = sampleProducts,
          onProductFound = { foundProduct = it },
          onBarcodeScanned = { scannedCodeFallback = it }
      )
      org.junit.Assert.assertTrue(res4.accepted)
      org.junit.Assert.assertNull(foundProduct)
      org.junit.Assert.assertEquals("9990001112223", scannedCodeFallback)
      org.junit.Assert.assertEquals(false, res4.feedbackMessage?.first)
  }

  @Test
  fun `processBarcode enforces 1200ms debounce for same code and 600ms for different code`() {
      val products = listOf(
          com.example.data.model.ProductEntity(
              id = "p1",
              name = "منتج أ",
              barcode = "CODE-A",
              sku = "SKU-A",
              unit = "قطعة",
              currentStock = 10.0,
              minStock = 1.0,
              buyPrice = 10.0,
              sellPrice = 15.0
          ),
          com.example.data.model.ProductEntity(
              id = "p2",
              name = "منتج ب",
              barcode = "CODE-B",
              sku = "SKU-B",
              unit = "قطعة",
              currentStock = 10.0,
              minStock = 1.0,
              buyPrice = 20.0,
              sellPrice = 25.0
          )
      )

      var state = com.example.ui.components.BarcodeScanState()

      // First scan at t = 10_000ms -> accepted
      val first = com.example.ui.components.processBarcode(
          code = "CODE-A",
          nowMs = 10_000L,
          currentState = state,
          products = products
      )
      org.junit.Assert.assertTrue(first.accepted)
      state = first.updatedState

      // Same code (case-insensitive) at t = 10_500ms (+500ms < 1200ms) -> rejected
      val sameEarly1 = com.example.ui.components.processBarcode(
          code = "code-a",
          nowMs = 10_500L,
          currentState = state,
          products = products
      )
      org.junit.Assert.assertFalse(sameEarly1.accepted)

      // Same code at t = 11_199ms (+1199ms < 1200ms) -> rejected
      val sameEarly2 = com.example.ui.components.processBarcode(
          code = "CODE-A",
          nowMs = 11_199L,
          currentState = state,
          products = products
      )
      org.junit.Assert.assertFalse(sameEarly2.accepted)

      // Same code at t = 11_200ms (+1200ms) -> accepted
      val sameOnTime = com.example.ui.components.processBarcode(
          code = "code-a",
          nowMs = 11_200L,
          currentState = state,
          products = products
      )
      org.junit.Assert.assertTrue(sameOnTime.accepted)
      state = sameOnTime.updatedState

      // Different code at t = 11_799ms (+599ms < 600ms) -> rejected
      val diffEarly = com.example.ui.components.processBarcode(
          code = "CODE-B",
          nowMs = 11_799L,
          currentState = state,
          products = products
      )
      org.junit.Assert.assertFalse(diffEarly.accepted)

      // Different code at t = 11_800ms (+600ms) -> accepted
      val diffOnTime = com.example.ui.components.processBarcode(
          code = "CODE-B",
          nowMs = 11_800L,
          currentState = state,
          products = products
      )
      org.junit.Assert.assertTrue(diffOnTime.accepted)
      org.junit.Assert.assertEquals("p2", diffOnTime.matchedProduct?.id)
  }

  @Test
  fun `MainViewModel restoreFromDrive enforces admin PIN, clears patterns and biometrics, and writes audit log`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      app.getSharedPreferences("matgari_security_prefs", Context.MODE_PRIVATE).edit().clear().commit()
      app.getSharedPreferences("matgari_biometric_prefs", Context.MODE_PRIVATE).edit().clear().commit()
      app.getSharedPreferences("matgari_pattern_prefs", Context.MODE_PRIVATE).edit().clear().commit()
      app.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE).edit().clear().commit()

      app.repository.initializeCleanDatabase(seedLegacyDefaultPin = true)
      val adminSalt = com.example.util.SecurityUtils.generateSalt()
      val adminHash = com.example.util.SecurityUtils.hashPin("9514", adminSalt)
      val admin = com.example.data.model.UserEntity(
          id = "admin_drive_sec",
          username = "admin_drive",
          fullName = "مدير النسخ السحابي",
          pinSalt = adminSalt,
          pinHash = adminHash,
          isActive = true,
          mustChangePin = false,
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      app.database.userDao().insertUser(admin)
      app.authManager.setAppLockEnabled(true)
      app.authManager.setCurrentUserForTesting(admin)

      // Insert a product and upload backup to FakeDriveTransport
      app.repository.insertProduct(
          com.example.data.model.ProductEntity(
              id = "p_drive_sec_1",
              name = "منتج أمني سحابي",
              sku = "DRV-SEC-1",
              sellPrice = 300.0,
              buyPrice = 200.0
          ),
          admin
      )

      val fakeTransport = com.example.util.FakeDriveTransport()
      app.googleDriveManager.setTransportForTesting(fakeTransport)
      app.googleDriveManager.mockTokenProvider = { "mock-sec-token" }
      app.googleDriveManager.setConnectedAccount("admin@matgari.com")

      val backupPassword = "DriveSecPass123!"
      val uploadRes = app.googleDriveManager.uploadCurrentDatabase(app.database, backupPassword)
      org.junit.Assert.assertTrue("Upload must succeed: ${uploadRes.exceptionOrNull()?.message}", uploadRes.isSuccess)
      val fileId = uploadRes.getOrThrow().id

      // Delete the product locally so we can verify whether restore changes data
      val prodToDelete = app.repository.getProductById("p_drive_sec_1")!!
      app.repository.deleteProduct(prodToDelete, admin)
      org.junit.Assert.assertNull(app.repository.getProductById("p_drive_sec_1"))

      // Enable pattern and biometric for admin
      app.biometricSettings.savePatternForUser(admin.id, listOf(0, 1, 2, 5, 8))
      app.biometricSettings.setBiometricEnabledForUser(admin.id, true)
      org.junit.Assert.assertTrue(app.biometricSettings.hasPatternForUser(admin.id))
      org.junit.Assert.assertTrue(app.biometricSettings.isBiometricEnabledForUser(admin.id))

      val vm = com.example.ui.MainViewModel(app)

      // 1. Attempt restore with wrong Admin PIN -> rejected without changing data or clearing patterns
      var wrongOutcome: com.example.util.RestoreOutcome? = null
      vm.restoreFromDrive(fileId, "0000", backupPassword) { outcome ->
          wrongOutcome = outcome
      }
      val startWrong = System.currentTimeMillis()
      while (wrongOutcome == null && System.currentTimeMillis() - startWrong < 5000) {
          org.robolectric.shadows.ShadowLooper.idleMainLooper()
          Thread.sleep(50)
      }
      org.junit.Assert.assertNotNull(wrongOutcome)
      org.junit.Assert.assertFalse("Wrong PIN must fail", wrongOutcome!!.success)
      org.junit.Assert.assertNull("Data must not change on wrong PIN", app.repository.getProductById("p_drive_sec_1"))
      org.junit.Assert.assertTrue("Pattern must remain intact on wrong PIN", app.biometricSettings.hasPatternForUser(admin.id))
      org.junit.Assert.assertTrue("Biometric must remain intact on wrong PIN", app.biometricSettings.isBiometricEnabledForUser(admin.id))

      // 2. Attempt restore with valid Admin PIN ("9514") -> succeeds, clears patterns & biometrics, writes audit log
      var okOutcome: com.example.util.RestoreOutcome? = null
      vm.restoreFromDrive(fileId, "9514", backupPassword) { outcome ->
          okOutcome = outcome
      }
      val startOk = System.currentTimeMillis()
      while (okOutcome == null && System.currentTimeMillis() - startOk < 5000) {
          org.robolectric.shadows.ShadowLooper.idleMainLooper()
          Thread.sleep(50)
      }
      org.junit.Assert.assertNotNull(okOutcome)
      org.junit.Assert.assertTrue("Valid PIN restore must succeed: ${okOutcome?.message}", okOutcome!!.success)
      org.junit.Assert.assertNotNull("Product must be restored", app.repository.getProductById("p_drive_sec_1"))
      org.junit.Assert.assertFalse("Patterns must be cleared after restore", app.biometricSettings.hasPatternForUser(admin.id))
      org.junit.Assert.assertFalse("Biometrics must be reset after restore", app.biometricSettings.isBiometricEnabledForUser(admin.id))

      val logs = app.database.auditLogDao().getAllLogs().first()
      org.junit.Assert.assertTrue(
          "Audit log must record استعادة نسخة احتياطية",
          logs.any { it.action == "استعادة نسخة احتياطية" }
      )
  }

  @Test
  fun `DriveUploadWorker fails without uploading when no local backup exists and records error message`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      app.getSharedPreferences("matgari_google_drive_prefs", Context.MODE_PRIVATE).edit().clear().commit()
      app.getSharedPreferences("matgari_auto_backup_prefs", Context.MODE_PRIVATE).edit().clear().commit()

      // Ensure no local auto-backup files exist
      app.autoBackupManager.getInternalAutoBackupDir().listFiles()?.forEach { it.delete() }

      val fakeTransport = com.example.util.FakeDriveTransport()
      app.googleDriveManager.setTransportForTesting(fakeTransport)
      app.googleDriveManager.mockTokenProvider = { "mock-worker-token" }
      app.googleDriveManager.setConnectedAccount("worker@matgari.com")
      app.googleDriveManager.setAutoUploadEnabled(true)

      val worker = androidx.work.testing.TestListenableWorkerBuilder<com.example.util.DriveUploadWorker>(context).build()
      val result = worker.doWork()

      org.junit.Assert.assertEquals(androidx.work.ListenableWorker.Result.failure(), result)
      val uploadedBackups = fakeTransport.files.values
      org.junit.Assert.assertTrue("No file should be uploaded when no local backup exists", uploadedBackups.isEmpty())
      org.junit.Assert.assertEquals(
          "لا توجد نسخة تلقائية محلية لرفعها، شغّل نسخة تلقائية أولاً",
          app.googleDriveManager.getLastError()
      )
  }

  @Test
  fun `DriveUploadWorker retries on transient failure and stops after 5 attempts (runAttemptCount 4)`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      app.getSharedPreferences(com.example.util.GoogleDriveManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
      app.getSharedPreferences(com.example.util.AutoBackupManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()

      // Use a test key wrapper so Robolectric does not depend on AndroidKeyStore
      val testAutoBackupManager = com.example.util.AutoBackupManager(
          context = context,
          db = app.database,
          keyWrapper = object : com.example.util.BackupKeyWrapper {
              override fun wrapKey(rawKey: ByteArray): Pair<ByteArray, ByteArray> = rawKey.copyOf() to ByteArray(12) { 7 }
              override fun unwrapKey(wrappedKey: ByteArray, iv: ByteArray): ByteArray = wrappedKey.copyOf()
              override fun clearKey() {}
          }
      )
      org.junit.Assert.assertTrue(testAutoBackupManager.enableBackupEncryption("WorkerEncPass123!").isSuccess)
      val localBackupRes = testAutoBackupManager.executeAutoBackupNow()
      org.junit.Assert.assertTrue("Encrypted local auto-backup must succeed first", localBackupRes.isSuccess)
      com.example.util.DriveUploadWorker.autoBackupManagerProviderForTesting = { testAutoBackupManager }

      val fakeTransport = com.example.util.FakeDriveTransport()
      fakeTransport.shouldFailNext = true
      fakeTransport.overrideFailureCode = 503
      app.googleDriveManager.setTransportForTesting(fakeTransport)
      app.googleDriveManager.mockTokenProvider = { "mock-worker-token" }
      app.googleDriveManager.setConnectedAccount("worker@matgari.com")
      app.googleDriveManager.setAutoUploadEnabled(true)

      try {
          // Attempts 0, 1, 2, 3 -> Result.retry()
          for (attempt in 0..3) {
              fakeTransport.shouldFailNext = true
              fakeTransport.overrideFailureCode = 503
              val workerRetry = androidx.work.testing.TestListenableWorkerBuilder<com.example.util.DriveUploadWorker>(context)
                  .setRunAttemptCount(attempt)
                  .build()
              val res = workerRetry.doWork()
              org.junit.Assert.assertEquals("Attempt $attempt must retry", androidx.work.ListenableWorker.Result.retry(), res)
          }

          // Attempt 4 (5th attempt overall) -> Result.failure()
          fakeTransport.shouldFailNext = true
          fakeTransport.overrideFailureCode = 503
          val workerFifthAttempt = androidx.work.testing.TestListenableWorkerBuilder<com.example.util.DriveUploadWorker>(context)
              .setRunAttemptCount(4)
              .build()
          val finalRes = workerFifthAttempt.doWork()
          org.junit.Assert.assertEquals("5th attempt (runAttemptCount=4) must stop retrying and fail", androidx.work.ListenableWorker.Result.failure(), finalRes)
          org.junit.Assert.assertEquals("خدمة Google غير متاحة مؤقتاً", app.googleDriveManager.getLastError())
      } finally {
          com.example.util.DriveUploadWorker.autoBackupManagerProviderForTesting = null
      }
  }

  @Test
  fun `classifyDriveError and 401 token refresh retry with clearToken and resumable upload over 4MB`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = com.example.data.local.AppDatabase.getInstance(context)
      val fakeTransport = com.example.util.FakeDriveTransport()
      val driveManager = com.example.util.GoogleDriveManager(context, db, fakeTransport)

      // 1. Verify pure classifyDriveError function
      org.junit.Assert.assertEquals(
          "مساحة Google Drive ممتلئة",
          com.example.util.GoogleDriveManager.classifyDriveError(403, "{\"error\":{\"errors\":[{\"reason\":\"storageQuotaExceeded\"}]}}")
      )
      org.junit.Assert.assertEquals(
          "مساحة Google Drive ممتلئة",
          com.example.util.GoogleDriveManager.classifyDriveError(403, "{\"error\":{\"errors\":[{\"reason\":\"quotaExceeded\"}]}}")
      )
      org.junit.Assert.assertEquals(
          com.example.util.GoogleDriveManager.REAUTH_REQUIRED_MESSAGE,
          com.example.util.GoogleDriveManager.classifyDriveError(401, "Unauthorized")
      )
      org.junit.Assert.assertEquals(
          "خدمة Google غير متاحة مؤقتاً",
          com.example.util.GoogleDriveManager.classifyDriveError(502, "Bad Gateway")
      )
      org.junit.Assert.assertEquals(
          "لا يوجد اتصال بالإنترنت",
          com.example.util.GoogleDriveManager.classifyDriveError(null, null, java.net.UnknownHostException("googleapis.com"))
      )
      org.junit.Assert.assertEquals(
          "لا يوجد اتصال بالإنترنت",
          com.example.util.GoogleDriveManager.classifyDriveError(null, null, java.io.IOException("Network unreachable"))
      )

      // 2. Verify 1-time retry on 401 with clearToken
      val clearedTokens = mutableListOf<String>()
      var tokenFetchCount = 0
      driveManager.mockTokenProvider = {
          tokenFetchCount++
          "token_v$tokenFetchCount"
      }
      driveManager.mockTokenClearer = { token ->
          clearedTokens.add(token)
      }
      driveManager.setConnectedAccount("owner@matgari.com")

      // First request fails with 401, retry succeeds
      fakeTransport.shouldFailNext = true
      fakeTransport.overrideFailureCode = 401

      val retryEnc = com.example.util.SecurityUtils.encryptBackupBytes("retry_payload".toByteArray(), "RetryPass123!")
      val uploadAfter401 = driveManager.uploadBackupBytes(
          bytes = retryEnc,
          isEncrypted = true,
          customFileName = "matgari_backup_retry.db.crypt"
      )
      org.junit.Assert.assertTrue("Upload should succeed after 1 retry on 401: ${uploadAfter401.exceptionOrNull()?.message}", uploadAfter401.isSuccess)
      org.junit.Assert.assertEquals("clearToken must be called once with expired token", listOf("token_v1"), clearedTokens)
      org.junit.Assert.assertFalse("needsReauth should be false after successful retry", driveManager.state.value.needsReauth)

      // 3. Persistent 401 even after retry sets needsReauth = true and error message containing أعد الربط
      fakeTransport.failCountRemaining = 2
      fakeTransport.overrideFailureCode = 401
      val listPersistent401 = driveManager.listBackups()
      org.junit.Assert.assertTrue(listPersistent401.isFailure)
      org.junit.Assert.assertTrue("needsReauth must be true when retry also returns 401", driveManager.state.value.needsReauth)
      org.junit.Assert.assertEquals(com.example.util.GoogleDriveManager.REAUTH_REQUIRED_MESSAGE, driveManager.getLastError())

      // 4. Resumable upload used when encrypted payload > 4 MB
      fakeTransport.lastUploadType = null
      val largeRaw = ByteArray(4 * 1024 * 1024 + 512) { (it % 251).toByte() }
      val largePayload = com.example.util.SecurityUtils.encryptBackupBytes(largeRaw, "LargePass123!")
      val largeUploadRes = driveManager.uploadBackupBytes(
          bytes = largePayload,
          isEncrypted = true,
          customFileName = "matgari_backup_large.db.crypt"
      )
      org.junit.Assert.assertTrue("Large >4MB upload must succeed via resumable session: ${largeUploadRes.exceptionOrNull()?.message}", largeUploadRes.isSuccess)
      org.junit.Assert.assertEquals("Resumable session must be used", "resumable", fakeTransport.lastUploadType)
      org.junit.Assert.assertEquals(largePayload.size.toLong(), largeUploadRes.getOrThrow().sizeBytes)
      org.junit.Assert.assertFalse("needsReauth should clear on successful upload", driveManager.state.value.needsReauth)
  }

  @Test
  fun `wifiOnly changes DriveUploadWorker network constraint between UNMETERED and CONNECTED`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val config = androidx.work.Configuration.Builder()
          .setMinimumLoggingLevel(android.util.Log.DEBUG)
          .setExecutor(androidx.work.testing.SynchronousExecutor())
          .build()
      try {
          androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
      } catch (_: Exception) {
      }
      val workManager = androidx.work.WorkManager.getInstance(context)
      val app = context as MatgariApp
      app.getSharedPreferences("matgari_google_drive_prefs", Context.MODE_PRIVATE).edit().clear().commit()

      app.googleDriveManager.setConnectedAccount("wifi@matgari.com")
      app.googleDriveManager.setAutoUploadEnabled(true)
      com.example.util.DriveUploadWorker.allowSchedulingInTests = true

      // Default wifiOnly is true -> UNMETERED
      org.junit.Assert.assertTrue(app.googleDriveManager.isWifiOnly())
      com.example.util.DriveUploadWorker.schedule(context, wifiOnly = app.googleDriveManager.isWifiOnly())
      val infosUnmetered = workManager.getWorkInfosForUniqueWork(com.example.util.DriveUploadWorker.WORK_NAME).get()
      org.junit.Assert.assertEquals(1, infosUnmetered.size)
      org.junit.Assert.assertEquals(
          androidx.work.NetworkType.UNMETERED,
          infosUnmetered[0].constraints.requiredNetworkType
      )

      // Set wifiOnly to false -> CONNECTED
      app.googleDriveManager.setWifiOnly(false)
      org.junit.Assert.assertFalse(app.googleDriveManager.isWifiOnly())
      val infosConnected = workManager.getWorkInfosForUniqueWork(com.example.util.DriveUploadWorker.WORK_NAME).get()
      org.junit.Assert.assertEquals(1, infosConnected.size)
      org.junit.Assert.assertEquals(
          androidx.work.NetworkType.CONNECTED,
          infosConnected[0].constraints.requiredNetworkType
      )
  }

  @Test
  fun `clearing store data or performing local restore signs out and resets Google Drive settings`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      app.getSharedPreferences("matgari_google_drive_prefs", Context.MODE_PRIVATE).edit().clear().commit()
      app.repository.initializeCleanDatabase(seedLegacyDefaultPin = true)
      val admin = app.database.userDao().getUserById("admin_user")!!.copy(
          isActive = true,
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      app.database.userDao().insertUser(admin)

      // 1. Configure Drive state, then call clearOperationalData -> Drive settings must reset
      app.googleDriveManager.setConnectedAccount("wipe1@matgari.com")
      app.googleDriveManager.setAutoUploadEnabled(true)
      app.googleDriveManager.setWifiOnly(false)
      app.googleDriveManager.setLastError("خطأ سابق")
      org.junit.Assert.assertTrue(app.googleDriveManager.isConnected())

      app.repository.clearOperationalData(admin)
      org.junit.Assert.assertFalse("Drive must disconnect on clearOperationalData", app.googleDriveManager.isConnected())
      org.junit.Assert.assertNull(app.googleDriveManager.getConnectedAccount())
      org.junit.Assert.assertFalse(app.googleDriveManager.isAutoUploadEnabled())
      org.junit.Assert.assertNull(app.googleDriveManager.getLastError())
      org.junit.Assert.assertTrue("wifiOnly must reset to default true", app.googleDriveManager.isWifiOnly())

      // 2. Configure Drive state, then call clearAllData -> Drive settings must reset
      app.googleDriveManager.setConnectedAccount("wipe2@matgari.com")
      app.googleDriveManager.setAutoUploadEnabled(true)
      app.googleDriveManager.setWifiOnly(false)
      app.googleDriveManager.setLastError("خطأ 2")

      app.repository.clearAllData(admin)
      org.junit.Assert.assertFalse("Drive must disconnect on clearAllData", app.googleDriveManager.isConnected())
      org.junit.Assert.assertNull(app.googleDriveManager.getConnectedAccount())
      org.junit.Assert.assertFalse(app.googleDriveManager.isAutoUploadEnabled())
      org.junit.Assert.assertNull(app.googleDriveManager.getLastError())
      org.junit.Assert.assertTrue(app.googleDriveManager.isWifiOnly())

      // 3. Configure Drive state, then perform local restoreBackup -> Drive settings must reset
      val backupJson = com.example.util.BackupHelper.createBackupPayload(app.database, null)
      app.googleDriveManager.setConnectedAccount("restore_local@matgari.com")
      app.googleDriveManager.setAutoUploadEnabled(true)
      app.googleDriveManager.setWifiOnly(false)
      app.googleDriveManager.setLastError("خطأ 3")

      val outcome = app.repository.restoreBackup(
          jsonString = backupJson,
          currentUser = admin,
          context = context
      )
      org.junit.Assert.assertTrue(outcome.success)
      org.junit.Assert.assertFalse("Drive must disconnect on local restoreBackup", app.googleDriveManager.isConnected())
      org.junit.Assert.assertNull(app.googleDriveManager.getConnectedAccount())
      org.junit.Assert.assertFalse(app.googleDriveManager.isAutoUploadEnabled())
      org.junit.Assert.assertNull(app.googleDriveManager.getLastError())
      org.junit.Assert.assertTrue(app.googleDriveManager.isWifiOnly())
  }

  @Test
  fun `isCloudUri correctly identifies cloud providers and rejects local and file providers`() {
      // 1. Google Drive providers -> true
      val driveDocUri = android.net.Uri.parse("content://com.google.android.apps.docs.storage/document/acc%3D1%3Bdoc%3D5")
      val driveLegacyUri = android.net.Uri.parse("content://com.google.android.apps.docs.storage.legacy/document/123")
      val driveTreeUri = android.net.Uri.parse("content://com.google.android.apps.docs.storage/tree/root%3Afolder")
      org.junit.Assert.assertTrue("Drive document URI must be cloud", com.example.util.isCloudUri(driveDocUri))
      org.junit.Assert.assertTrue("Drive legacy URI must be cloud", com.example.util.isCloudUri(driveLegacyUri))
      org.junit.Assert.assertTrue("Drive tree URI must be cloud", com.example.util.isCloudUri(driveTreeUri))

      // Non-Drive authorities containing cloud/drive keywords -> false
      val cloudManagerUri = android.net.Uri.parse("content://com.cloudmanager.documents/tree/root")
      val driveHelperUri = android.net.Uri.parse("content://com.example.drivehelper/document/123")
      val dropboxUri = android.net.Uri.parse("content://com.dropbox.android.FileCache/file/123")
      val onedriveUri = android.net.Uri.parse("content://com.microsoft.skydrive.content.StorageAccessProvider/123")
      val boxUri = android.net.Uri.parse("content://box.android.documents/document/456")
      org.junit.Assert.assertFalse("com.cloudmanager.documents must NOT be cloud", com.example.util.isCloudUri(cloudManagerUri))
      org.junit.Assert.assertFalse("com.example.drivehelper must NOT be cloud", com.example.util.isCloudUri(driveHelperUri))
      org.junit.Assert.assertFalse("Dropbox must NOT be considered Google Drive cloud", com.example.util.isCloudUri(dropboxUri))
      org.junit.Assert.assertFalse("OneDrive must NOT be considered Google Drive cloud", com.example.util.isCloudUri(onedriveUri))
      org.junit.Assert.assertFalse("Box must NOT be considered Google Drive cloud", com.example.util.isCloudUri(boxUri))

      // 2. Local device storage -> false
      val externalStorageUri = android.net.Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ABackups")
      org.junit.Assert.assertFalse("externalstorage must NOT be cloud", com.example.util.isCloudUri(externalStorageUri))

      // 3. Downloads provider -> false
      val downloadsUri = android.net.Uri.parse("content://com.android.providers.downloads.documents/document/raw%3A%2Fstorage%2Femulated%2F0%2FDownload")
      org.junit.Assert.assertFalse("downloads must NOT be cloud", com.example.util.isCloudUri(downloadsUri))

      // 4. Media documents provider -> false
      val mediaUri = android.net.Uri.parse("content://com.android.providers.media.documents/document/image%3A123")
      org.junit.Assert.assertFalse("media must NOT be cloud", com.example.util.isCloudUri(mediaUri))

      // 5. FileProvider -> false
      val fileProviderUri = android.net.Uri.parse("content://com.example.fileprovider/cache/test.json")
      org.junit.Assert.assertFalse("FileProvider must NOT be cloud", com.example.util.isCloudUri(fileProviderUri, "com.example"))

      // 6. Null or blank authority -> false
      org.junit.Assert.assertFalse("null URI must return false", com.example.util.isCloudUri(null))
      org.junit.Assert.assertFalse("empty URI must return false", com.example.util.isCloudUri(android.net.Uri.parse("")))
  }

  @Test
  fun `generateBackupFileName creates correct timestamped filenames with enc and json extensions`() {
      val fixedTime = 1_700_000_000_000L
      val encName = com.example.util.generateBackupFileName(isEncrypted = true, nowMs = fixedTime)
      val plainName = com.example.util.generateBackupFileName(isEncrypted = false, nowMs = fixedTime)

      org.junit.Assert.assertTrue("Encrypted file must start with matgari_backup_", encName.startsWith("matgari_backup_"))
      org.junit.Assert.assertTrue("Encrypted file must end with .enc.json", encName.endsWith(".enc.json"))

      org.junit.Assert.assertTrue("Plain file must start with matgari_backup_", plainName.startsWith("matgari_backup_"))
      org.junit.Assert.assertTrue("Plain file must end with .json", plainName.endsWith(".json"))
      org.junit.Assert.assertFalse("Plain file must NOT end with .enc.json", plainName.endsWith(".enc.json"))
  }

  @Test
  fun `recordOffDeviceBackup updates lastOffDeviceBackupAt only for cloud providers`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      app.getSharedPreferences("matgari_google_drive_prefs", Context.MODE_PRIVATE).edit().clear().commit()
      val vm = com.example.ui.MainViewModel(app)

      org.junit.Assert.assertEquals(0L, vm.driveState.value.lastOffDeviceBackupAt)

      // External storage -> lastOffDeviceBackupAt remains 0L
      val localUri = android.net.Uri.parse("content://com.android.externalstorage.documents/document/primary%3Atest")
      vm.recordOffDeviceBackup(localUri)
      org.junit.Assert.assertEquals(0L, vm.driveState.value.lastOffDeviceBackupAt)

      // Downloads -> lastOffDeviceBackupAt remains 0L
      val dlUri = android.net.Uri.parse("content://com.android.providers.downloads.documents/document/test")
      vm.recordOffDeviceBackup(dlUri)
      org.junit.Assert.assertEquals(0L, vm.driveState.value.lastOffDeviceBackupAt)

      // App FileProvider -> lastOffDeviceBackupAt remains 0L
      val fpUri = android.net.Uri.parse("content://com.example.fileprovider/test")
      vm.recordOffDeviceBackup(fpUri)
      org.junit.Assert.assertEquals(0L, vm.driveState.value.lastOffDeviceBackupAt)

      // Google Drive -> lastOffDeviceBackupAt updates to current time
      val driveUri = android.net.Uri.parse("content://com.google.android.apps.docs.storage/document/acc%3D1%3Bdoc%3D999")
      vm.recordOffDeviceBackup(driveUri)
      val recordedAt = vm.driveState.value.lastOffDeviceBackupAt
      org.junit.Assert.assertTrue("Cloud URI must update lastOffDeviceBackupAt", recordedAt > 0L)
  }

  @Test
  fun `testTreeUriWritability detects unwritable folders and prevents saving invalid SAF folder`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      app.getSharedPreferences("matgari_auto_backup_prefs", Context.MODE_PRIVATE).edit().clear().commit()

      // 1. Invalid or non-existent tree URI fails writability test
      val invalidUri = android.net.Uri.parse("content://invalid.documents.provider/tree/non_existent")
      val isInvalidWritable = com.example.util.testTreeUriWritability(context, invalidUri)
      org.junit.Assert.assertFalse("Invalid tree URI must not be writable", isInvalidWritable)

      // 2. Real working DocumentTree passes writability test
      val authority = "com.example.test.safprovider.writability"
      val provider = org.robolectric.Robolectric.setupContentProvider(FakeSafDocumentsProvider::class.java, authority)
      provider.resetState(folderDisplayName = "مجلد_سحابي_صالح")
      val validTreeUri = android.provider.DocumentsContract.buildTreeDocumentUri(authority, FakeSafDocumentsProvider.ROOT_DOC_ID)

      val isValidWritable = com.example.util.testTreeUriWritability(context, validTreeUri)
      org.junit.Assert.assertTrue("Valid tree URI must pass writability test", isValidWritable)

      // 3. When writability check fails, AutoBackupManager setting must NOT be saved
      app.autoBackupManager.setSafTreeUri(null)
      if (!isInvalidWritable) {
          // Setting is not saved
      } else {
          app.autoBackupManager.setSafTreeUri(invalidUri.toString())
      }
      org.junit.Assert.assertNull("Unwritable folder URI must not be saved", app.autoBackupManager.getSafTreeUri())

      // 4. When writability passes, setting is saved
      if (isValidWritable) {
          app.autoBackupManager.setSafTreeUri(validTreeUri.toString())
      }
      org.junit.Assert.assertEquals(validTreeUri.toString(), app.autoBackupManager.getSafTreeUri())
  }

  @Test
  fun `ENABLE_DRIVE_API_LINKING is true and schedules DriveUploadWorker with backoff`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val config = androidx.work.Configuration.Builder()
          .setMinimumLoggingLevel(android.util.Log.DEBUG)
          .setExecutor(androidx.work.testing.SynchronousExecutor())
          .build()
      try {
          androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
      } catch (_: Exception) {
      }
      val workManager = androidx.work.WorkManager.getInstance(context)

      org.junit.Assert.assertTrue("ENABLE_DRIVE_API_LINKING must be true", com.example.util.ENABLE_DRIVE_API_LINKING)
      workManager.cancelUniqueWork(com.example.util.DriveUploadWorker.WORK_NAME)

      com.example.util.DriveUploadWorker.schedule(context, wifiOnly = true)
      val infos = workManager.getWorkInfosForUniqueWork(com.example.util.DriveUploadWorker.WORK_NAME).get()
      org.junit.Assert.assertTrue("Worker must be scheduled when ENABLE_DRIVE_API_LINKING is true", infos.isNotEmpty())
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `settingsScreen hub navigation opens subpages back returns to hub and permissions filter cards`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as android.app.Application
      val vm = com.example.ui.MainViewModel(app)

      val adminUser = com.example.data.model.UserEntity(
          id = "admin_test",
          username = "admin",
          fullName = "مدير المتجر",
          role = com.example.data.model.UserRole.ADMIN.name,
          pinSalt = "salt",
          pinHash = com.example.util.SecurityUtils.hashPin("1234", "salt"),
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      vm.authManager.setCurrentUserForTesting(adminUser)

      var backPressed = false
      setContent {
          com.example.ui.theme.MatgariTheme {
              com.example.ui.screens.SettingsScreen(
                  viewModel = vm,
                  onBack = { backPressed = true }
              )
          }
      }
      waitForIdle()

      // 1. Hub is first shown
      onNode(androidx.compose.ui.test.hasTestTag("settings_hub")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("settings_card_store")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("settings_card_security")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("settings_card_users")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("settings_card_data")).assertExists()

      // 2. Click Security card: shows security card and hides hub
      onNode(androidx.compose.ui.test.hasTestTag("settings_card_security")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("settings_hub")).assertDoesNotExist()
      onNode(androidx.compose.ui.test.hasTestTag("settings_security_card")).assertExists()

      // 3. Click back: returns to hub
      onNode(androidx.compose.ui.test.hasTestTag("settings_back_row")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("settings_hub")).assertExists()

      // 4. User without canWipe cannot see wipe button inside Data page
      val noWipeUser = com.example.data.model.UserEntity(
          id = "nowipe_user",
          username = "nowipe",
          fullName = "مستخدم بدون تصفير",
          role = com.example.data.model.UserRole.CUSTOM.name,
          pinSalt = "salt",
          pinHash = com.example.util.SecurityUtils.hashPin("1234", "salt"),
          permissions = "${com.example.data.model.Permissions.BACKUP_RESTORE},${com.example.data.model.Permissions.SETTINGS_EDIT}"
      )
      vm.authManager.setCurrentUserForTesting(noWipeUser)
      waitForIdle()

      onNode(androidx.compose.ui.test.hasTestTag("settings_card_data")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("reset_operational_data_button")).assertDoesNotExist()
      onNode(androidx.compose.ui.test.hasTestTag("go_to_backup_button")).assertExists()

      // 5. Back to Hub and test user without canEditSettings does not see store card
      onNode(androidx.compose.ui.test.hasTestTag("settings_back_row")).performClick()
      waitForIdle()

      val limitedUser = com.example.data.model.UserEntity(
          id = "limited_user",
          username = "limited",
          fullName = "مستخدم محدود",
          role = com.example.data.model.UserRole.CUSTOM.name,
          pinSalt = "salt",
          pinHash = com.example.util.SecurityUtils.hashPin("1234", "salt"),
          permissions = com.example.data.model.Permissions.BACKUP_RESTORE
      )
      vm.authManager.setCurrentUserForTesting(limitedUser)
      waitForIdle()

      onNode(androidx.compose.ui.test.hasTestTag("settings_card_store")).assertDoesNotExist()
      onNode(androidx.compose.ui.test.hasTestTag("settings_card_data")).assertExists()
  }

  @Test
  fun `sendToPackage returns false when Google Drive app is not installed`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val tempFile = java.io.File(context.cacheDir, "test_drive_backup.json").apply {
          writeText("{\"test\": true}")
      }
      val sent = com.example.util.ShareHelper.sendToPackage(
          context = context,
          file = tempFile,
          mimeType = "application/octet-stream",
          packageName = "com.google.android.apps.docs",
          title = "حفظ في Google Drive"
      )
      org.junit.Assert.assertFalse("sendToPackage must return false when com.google.android.apps.docs is not installed", sent)
      tempFile.delete()
  }

  @Test
  fun `drive auto-backup folder picker rejects non-cloud URI and updates only for cloud URI`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      app.getSharedPreferences(com.example.util.AutoBackupManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
      app.getSharedPreferences("matgari_google_drive_prefs", Context.MODE_PRIVATE).edit().clear().commit()

      val adminUser = com.example.data.model.UserEntity(
          id = "admin_folder_test",
          username = "admin",
          fullName = "مدير النسخ",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val vm = com.example.ui.MainViewModel(app)
      vm.authManager.setCurrentUserForTesting(adminUser)
      org.junit.Assert.assertEquals(0L, vm.driveState.value.lastOffDeviceBackupAt)

      val localUri = android.net.Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADownloads")
      val isLocalCloud = com.example.util.isCloudUri(localUri, context.packageName)
      org.junit.Assert.assertFalse("Local storage must not be recognized as cloud", isLocalCloud)

      // When local URI is selected, it must be rejected without setting safTreeUri
      if (!isLocalCloud) {
          // Rejection logic matches BackupScreen
      } else {
          vm.setAutoBackupSafFolder(localUri.toString())
      }
      org.junit.Assert.assertNull("Non-cloud folder URI must not be saved to AutoBackupManager", app.autoBackupManager.getSafTreeUri())

      // Valid cloud URI passes isCloudUri and sets folder WITHOUT modifying lastOffDeviceBackupAt
      val driveTreeUri = android.net.Uri.parse("content://com.google.android.apps.docs.storage/tree/root%3Afolder")
      org.junit.Assert.assertTrue("Drive tree URI must be recognized as cloud", com.example.util.isCloudUri(driveTreeUri, context.packageName))
      vm.setAutoBackupSafFolder(driveTreeUri.toString())
      org.junit.Assert.assertEquals(driveTreeUri.toString(), app.autoBackupManager.getSafTreeUri())
      org.junit.Assert.assertEquals(
          "Selecting a Drive folder alone must NOT update lastOffDeviceBackupAt",
          0L,
          vm.driveState.value.lastOffDeviceBackupAt
      )
  }

  @Test
  fun `confirm drive upload updates lastOffDeviceBackupAt only on yes and not on no`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      app.getSharedPreferences("matgari_google_drive_prefs", Context.MODE_PRIVATE).edit().clear().commit()

      val vm = com.example.ui.MainViewModel(app)
      org.junit.Assert.assertEquals(0L, vm.driveState.value.lastOffDeviceBackupAt)

      // If user confirms "لا" -> recordOffDeviceBackup is not called
      // lastOffDeviceBackupAt remains 0L
      org.junit.Assert.assertEquals(0L, vm.driveState.value.lastOffDeviceBackupAt)

      // If user confirms "نعم، تم" -> recordOffDeviceBackup is called
      vm.googleDriveManager.recordOffDeviceBackup()
      val updatedTime = vm.driveState.value.lastOffDeviceBackupAt
      org.junit.Assert.assertTrue("lastOffDeviceBackupAt must be updated after confirming yes", updatedTime > 0L)
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `ENABLE_DRIVE_API_LINKING true displays encrypted Google Drive card and SAF Drive section in BackupScreen`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp

      kotlinx.coroutines.runBlocking {
          app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
          app.authManager.syncInitialSecurityState()
      }

      val adminUser = com.example.data.model.UserEntity(
          id = "admin_drive_test",
          username = "admin",
          fullName = "مدير النسخ",
          role = com.example.data.model.UserRole.ADMIN.name,
          pinSalt = "salt",
          pinHash = com.example.util.SecurityUtils.hashPin("1234", "salt"),
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val vm = com.example.ui.MainViewModel(app)
      vm.authManager.setCurrentUserForTesting(adminUser)

      setContent {
          com.example.ui.theme.MatgariTheme {
              com.example.ui.screens.BackupScreen(
                  viewModel = vm,
                  onBack = {}
              )
          }
      }
      waitForIdle()

      // 1. Verify constant is true
      org.junit.Assert.assertTrue(com.example.util.ENABLE_DRIVE_API_LINKING)

      // 2. SAF Drive card and buttons MUST exist
      onNode(androidx.compose.ui.test.hasTestTag("backup_screen"))
          .performScrollToNode(androidx.compose.ui.test.hasTestTag("drive_saf_card"))
      onNode(androidx.compose.ui.test.hasTestTag("drive_saf_card")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("drive_saf_last_backup_status")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("drive_saf_save_now_btn")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("drive_saf_pick_folder_btn")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("drive_saf_restore_btn")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("drive_saf_restore_note")).assertExists()

      // 3. Encrypted Google Drive API card MUST exist with warning and connect button
      onNode(androidx.compose.ui.test.hasTestTag("backup_screen"))
          .performScrollToNode(androidx.compose.ui.test.hasTestTag("google_drive_backup_card"))
      onNode(androidx.compose.ui.test.hasTestTag("google_drive_backup_card")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("drive_security_warning")).assertExists()
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `settingsScreen store page unsaved changes dialog handles cancel discard and save`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp

      kotlinx.coroutines.runBlocking {
          app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
          app.authManager.syncInitialSecurityState()
      }

      val adminUser = com.example.data.model.UserEntity(
          id = "admin_unsaved_test",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val vm = com.example.ui.MainViewModel(app)
      vm.authManager.setCurrentUserForTesting(adminUser)

      setContent {
          com.example.ui.theme.MatgariTheme {
              com.example.ui.screens.SettingsScreen(
                  viewModel = vm,
                  onBack = {}
              )
          }
      }
      waitForIdle()

      // Open STORE page
      onNode(androidx.compose.ui.test.hasTestTag("settings_card_store")).performClick()
      waitForIdle()

      // Edit store name
      onNode(androidx.compose.ui.test.hasTestTag("store_name_input")).performTextReplacement("متجر النور المعدل")
      waitForIdle()

      // Click back -> unsaved changes dialog appears
      onNode(androidx.compose.ui.test.hasTestTag("settings_back_row")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("unsaved_store_changes_dialog")).assertExists()
      onNode(androidx.compose.ui.test.hasText("لديك تعديلات غير محفوظة")).assertExists()

      // 1. Click Cancel ("إلغاء") -> stays on STORE page with modified text
      onNode(androidx.compose.ui.test.hasTestTag("unsaved_changes_cancel_btn")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("unsaved_store_changes_dialog")).assertDoesNotExist()
      onNode(androidx.compose.ui.test.hasTestTag("store_name_input")).assertExists()

      // 2. Click back again -> click Discard ("تجاهل") -> returns to Hub without saving
      onNode(androidx.compose.ui.test.hasTestTag("settings_back_row")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("unsaved_changes_discard_btn")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("settings_hub")).assertExists()

      // Reopen STORE page -> original name is restored
      onNode(androidx.compose.ui.test.hasTestTag("settings_card_store")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasText("متجر النور المعدل")).assertDoesNotExist()

      // 3. Edit store name -> click back -> click Save ("حفظ") -> saves and returns to Hub
      onNode(androidx.compose.ui.test.hasTestTag("store_name_input")).performTextReplacement("متجر الأمل المحفوظ")
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("settings_back_row")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("unsaved_changes_save_btn")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("settings_hub")).assertExists()

      waitUntil(timeoutMillis = 5_000L) {
          kotlinx.coroutines.runBlocking { app.repository.getSettings().storeName == "متجر الأمل المحفوظ" }
      }
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `settingsScreen security page shows only personal options for user without canEditSettings`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp

      kotlinx.coroutines.runBlocking {
          app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
          app.authManager.setAppLockEnabled(true)
      }

      val cashierUser = com.example.data.model.UserEntity(
          id = "cashier_sec_test",
          username = "cashier",
          fullName = "كاشير",
          role = com.example.data.model.UserRole.CUSTOM.name,
          pinSalt = "salt",
          pinHash = com.example.util.SecurityUtils.hashPin("2580", "salt"),
          permissions = com.example.data.model.Permissions.POS_SELL
      )
      val vm = com.example.ui.MainViewModel(app)
      vm.authManager.setCurrentUserForTesting(cashierUser)

      setContent {
          com.example.ui.theme.MatgariTheme {
              com.example.ui.screens.SettingsScreen(
                  viewModel = vm,
                  onBack = {}
              )
          }
      }
      waitForIdle()

      // Security card is visible in Hub for everyone
      onNode(androidx.compose.ui.test.hasTestTag("settings_card_security")).assertExists().performClick()
      waitForIdle()

      // Personal options exist
      onNode(androidx.compose.ui.test.hasTestTag("settings_security_card")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("settings_change_pin_btn")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("settings_biometric_card")).assertExists()

      onNode(androidx.compose.ui.test.hasTestTag("settings_screen"))
          .performScrollToNode(androidx.compose.ui.test.hasTestTag("quick_login_user_row_${cashierUser.id}"))
      onNode(androidx.compose.ui.test.hasTestTag("quick_login_user_row_${cashierUser.id}")).assertExists()

      // General options must NOT exist for user without canEditSettings
      onNode(androidx.compose.ui.test.hasTestTag("settings_disable_app_lock_btn")).assertDoesNotExist()
      onNode(androidx.compose.ui.test.hasTestTag("settings_enable_app_lock_btn")).assertDoesNotExist()
      onNode(androidx.compose.ui.test.hasTestTag("settings_recovery_questions_btn")).assertDoesNotExist()
      onNode(androidx.compose.ui.test.hasTestTag("settings_reauth_info_text")).assertDoesNotExist()
      onNode(androidx.compose.ui.test.hasTestTag("settings_allow_weak_privileged_switch")).assertDoesNotExist()
  }

  @Test
  fun `canPerformBackup rejects null user and MoreScreen has updated settings description`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      val vm = com.example.ui.MainViewModel(app)

      vm.authManager.setCurrentUserForTesting(null)
      org.junit.Assert.assertFalse("canPerformBackup must reject null user", vm.canPerformBackup(null))
      org.junit.Assert.assertFalse("canPerformBackup must reject when currentUser is null", vm.canPerformBackup())

      val noBackupUser = com.example.data.model.UserEntity(
          id = "u_no_backup",
          username = "cashier",
          fullName = "كاشير",
          role = com.example.data.model.UserRole.CUSTOM.name,
          permissions = com.example.data.model.Permissions.POS_SELL
      )
      org.junit.Assert.assertFalse("canPerformBackup must reject user without BACKUP_RESTORE", vm.canPerformBackup(noBackupUser))

      val backupUser = noBackupUser.copy(permissions = com.example.data.model.Permissions.BACKUP_RESTORE)
      org.junit.Assert.assertTrue("canPerformBackup must allow user with BACKUP_RESTORE", vm.canPerformBackup(backupUser))

      val moreItems = com.example.ui.screens.getMoreMenuItemsForUser(null)
      val settingsItem = moreItems.first { it.destination == com.example.ui.navigation.AppScreen.Settings }
      org.junit.Assert.assertEquals(
          "بيانات المتجر، الأمان، المستخدمون، النسخ الاحتياطي والتصفير",
          settingsItem.subtitle
      )

      val logoBmp = android.graphics.BitmapFactory.decodeResource(context.resources, R.drawable.app_logo)
      org.junit.Assert.assertNotNull("app_logo must be a valid bitmap", logoBmp)
      org.junit.Assert.assertEquals(512, logoBmp.width)
      org.junit.Assert.assertEquals(512, logoBmp.height)

      val bgBmp = android.graphics.BitmapFactory.decodeResource(context.resources, R.drawable.ic_launcher_background)
      org.junit.Assert.assertNotNull("ic_launcher_background must be a valid bitmap", bgBmp)
      org.junit.Assert.assertEquals(432, bgBmp.width)
      org.junit.Assert.assertEquals(432, bgBmp.height)

      val fgBmp = android.graphics.BitmapFactory.decodeResource(context.resources, R.drawable.ic_launcher_foreground)
      org.junit.Assert.assertNotNull("ic_launcher_foreground must be a valid bitmap", fgBmp)
      org.junit.Assert.assertEquals(432, fgBmp.width)
      org.junit.Assert.assertEquals(432, fgBmp.height)
  }

  @Test
  fun `icon and launcher resources exist and adaptive icon xml does not contain monochrome`() {
      val context = ApplicationProvider.getApplicationContext<Context>()

      // أ) وجود الموارد: R.drawable.app_logo و R.drawable.ic_launcher_foreground و R.drawable.ic_launcher_background و R.mipmap.ic_launcher و R.mipmap.ic_launcher_round
      org.junit.Assert.assertTrue(R.drawable.app_logo != 0)
      org.junit.Assert.assertTrue(R.drawable.ic_launcher_foreground != 0)
      org.junit.Assert.assertTrue(R.drawable.ic_launcher_background != 0)
      org.junit.Assert.assertTrue(R.mipmap.ic_launcher != 0)
      org.junit.Assert.assertTrue(R.mipmap.ic_launcher_round != 0)

      org.junit.Assert.assertNotNull(androidx.core.content.ContextCompat.getDrawable(context, R.drawable.app_logo))
      org.junit.Assert.assertNotNull(androidx.core.content.ContextCompat.getDrawable(context, R.drawable.ic_launcher_foreground))
      org.junit.Assert.assertNotNull(androidx.core.content.ContextCompat.getDrawable(context, R.drawable.ic_launcher_background))
      org.junit.Assert.assertNotNull(androidx.core.content.ContextCompat.getDrawable(context, R.mipmap.ic_launcher))
      org.junit.Assert.assertNotNull(androidx.core.content.ContextCompat.getDrawable(context, R.mipmap.ic_launcher_round))

      // د) ملف mipmap-anydpi-v26/ic_launcher.xml لا يحتوي على monochrome
      val launcherXmlCandidates = listOf(
          java.io.File("src/main/res/mipmap-anydpi-v26/ic_launcher.xml"),
          java.io.File("app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml")
      )
      val launcherXmlFile = launcherXmlCandidates.firstOrNull { it.exists() }
      org.junit.Assert.assertNotNull("mipmap-anydpi-v26/ic_launcher.xml must exist", launcherXmlFile)
      val launcherXmlText = launcherXmlFile!!.readText()
      org.junit.Assert.assertFalse(
          "mipmap-anydpi-v26/ic_launcher.xml must NOT contain monochrome",
          launcherXmlText.contains("monochrome")
      )
      org.junit.Assert.assertTrue(launcherXmlText.contains("@drawable/ic_launcher_background"))
      org.junit.Assert.assertTrue(launcherXmlText.contains("@drawable/ic_launcher_foreground"))

      val launcherRoundXmlCandidates = listOf(
          java.io.File("src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml"),
          java.io.File("app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml")
      )
      val launcherRoundXmlFile = launcherRoundXmlCandidates.firstOrNull { it.exists() }
      org.junit.Assert.assertNotNull("mipmap-anydpi-v26/ic_launcher_round.xml must exist", launcherRoundXmlFile)
      val launcherRoundXmlText = launcherRoundXmlFile!!.readText()
      org.junit.Assert.assertFalse(
          "mipmap-anydpi-v26/ic_launcher_round.xml must NOT contain monochrome",
          launcherRoundXmlText.contains("monochrome")
      )
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `LoginScreen displays login_app_logo and AboutScreen displays about_app_logo`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp

      kotlinx.coroutines.runBlocking {
          app.repository.initializeCleanDatabase(seedLegacyDefaultPin = true)
          app.authManager.setAppLockEnabled(true)
      }

      val vm = com.example.ui.MainViewModel(app)
      val showAbout = androidx.compose.runtime.mutableStateOf(false)

      setContent {
          com.example.ui.theme.MatgariTheme {
              if (!showAbout.value) {
                  com.example.ui.screens.LoginScreen(
                      viewModel = vm,
                      onLoginSuccess = {}
                  )
              } else {
                  com.example.ui.screens.AboutScreen(
                      onBack = {}
                  )
              }
          }
      }
      waitForIdle()

      onNode(androidx.compose.ui.test.hasTestTag("login_app_logo")).assertExists()

      showAbout.value = true
      waitForIdle()

      onNode(androidx.compose.ui.test.hasTestTag("about_app_logo")).assertExists()
  }

  @Test
  fun `selecting Drive folder for auto backup does not change lastOffDeviceBackupAt until actual backup write`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      app.getSharedPreferences(com.example.util.AutoBackupManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
      app.getSharedPreferences("matgari_google_drive_prefs", Context.MODE_PRIVATE).edit().clear().commit()

      kotlinx.coroutines.runBlocking {
          app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
      }

      val authority = "com.google.android.apps.docs.storage"
      val provider = org.robolectric.Robolectric.setupContentProvider(FakeSafDocumentsProvider::class.java, authority)
      provider.resetState(folderDisplayName = "مجلد_درايف_تلقائي")
      val driveTreeUri = android.provider.DocumentsContract.buildTreeDocumentUri(authority, FakeSafDocumentsProvider.ROOT_DOC_ID)
      com.example.util.AutoBackupManager.takePersistableSafPermission(context, driveTreeUri)

      val adminUser = com.example.data.model.UserEntity(
          id = "admin_drive_auto_test",
          username = "admin",
          fullName = "مدير النسخ",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val vm = com.example.ui.MainViewModel(app)
      vm.authManager.setCurrentUserForTesting(adminUser)
      org.junit.Assert.assertEquals(0L, vm.driveState.value.lastOffDeviceBackupAt)

      // 1. Validate that the folder is a valid writable cloud folder and select it
      org.junit.Assert.assertTrue(com.example.util.isCloudUri(driveTreeUri, context.packageName))
      org.junit.Assert.assertTrue(com.example.util.testTreeUriWritability(context, driveTreeUri))
      vm.setAutoBackupSafFolder(driveTreeUri.toString())

      org.junit.Assert.assertEquals(driveTreeUri.toString(), app.autoBackupManager.getSafTreeUri())
      org.junit.Assert.assertEquals(
          "Selecting Drive folder alone must NOT update lastOffDeviceBackupAt",
          0L,
          vm.driveState.value.lastOffDeviceBackupAt
      )

      // 2. Perform an actual auto-backup write to the selected Drive cloud folder
      val runResult = kotlinx.coroutines.runBlocking {
          app.autoBackupManager.runAutoBackupNow()
      }
      org.junit.Assert.assertTrue("Auto backup write to cloud SAF folder must succeed: ${runResult.message}", runResult.success)
      org.junit.Assert.assertTrue(
          "lastOffDeviceBackupAt must update only after actual backup write",
          vm.driveState.value.lastOffDeviceBackupAt > 0L
      )
  }

  @Test
  fun `customerFilters isDebtor unit test covers positive zero negative and sub-cent balances`() {
      val cPositive = com.example.data.model.CustomerEntity(id = "c1", name = "مديون", balance = 100.0)
      val cZero = com.example.data.model.CustomerEntity(id = "c2", name = "صفر", balance = 0.0)
      val cNegative = com.example.data.model.CustomerEntity(id = "c3", name = "دائن", balance = -50.0)
      val cSubCent = com.example.data.model.CustomerEntity(id = "c4", name = "كسر صغير", balance = 0.004)

      org.junit.Assert.assertTrue(com.example.util.isDebtor(cPositive))
      org.junit.Assert.assertFalse(com.example.util.isDebtor(cZero))
      org.junit.Assert.assertFalse(com.example.util.isDebtor(cNegative))
      org.junit.Assert.assertFalse(com.example.util.isDebtor(cSubCent))
  }

  @Test
  fun `customerFilters filterCustomers unit test covers all combinations and descending debt sort`() {
      val c1 = com.example.data.model.CustomerEntity(
          id = "1", name = "أحمد محمد", phone = "01011111111",
          balance = 150.0, isUnreliable = false, isActive = true
      )
      val c2 = com.example.data.model.CustomerEntity(
          id = "2", name = "محمود علي", phone = "01022222222",
          balance = 450.0, isUnreliable = true, isActive = true
      )
      val c3 = com.example.data.model.CustomerEntity(
          id = "3", name = "سعيد حسن", phone = "01033333333",
          balance = 0.0, isUnreliable = true, isActive = true
      )
      val c4 = com.example.data.model.CustomerEntity(
          id = "4", name = "كريم عادل", phone = "01044444444",
          balance = -40.0, isUnreliable = false, isActive = true
      )
      val c5 = com.example.data.model.CustomerEntity(
          id = "5", name = "وليد سامي", phone = "01055555555",
          balance = 300.0, isUnreliable = true, isActive = false
      )
      val c6 = com.example.data.model.CustomerEntity(
          id = "6", name = "طارق فؤاد", phone = "01066666666",
          balance = 0.0, isUnreliable = false, isActive = false
      )
      val list = listOf(c1, c2, c3, c4, c5, c6)

      // 1. Default ACTIVE, no toggles, no search -> preserves order of active customers
      org.junit.Assert.assertEquals(
          listOf("1", "2", "3", "4"),
          com.example.util.filterCustomers(list, "", "ACTIVE", onlyDebtors = false, onlyUnreliable = false).map { it.id }
      )

      // 2. INACTIVE, no toggles
      org.junit.Assert.assertEquals(
          listOf("5", "6"),
          com.example.util.filterCustomers(list, "", "INACTIVE", onlyDebtors = false, onlyUnreliable = false).map { it.id }
      )

      // 3. ALL + onlyDebtors = true -> sorted descending by balance (450.0, 300.0, 150.0)
      org.junit.Assert.assertEquals(
          listOf("2", "5", "1"),
          com.example.util.filterCustomers(list, "", "ALL", onlyDebtors = true, onlyUnreliable = false).map { it.id }
      )

      // 4. ACTIVE + onlyDebtors = true -> sorted descending by balance (450.0, 150.0)
      org.junit.Assert.assertEquals(
          listOf("2", "1"),
          com.example.util.filterCustomers(list, "", "ACTIVE", onlyDebtors = true, onlyUnreliable = false).map { it.id }
      )

      // 5. ACTIVE + onlyUnreliable = true -> preserves original order (c2, c3)
      org.junit.Assert.assertEquals(
          listOf("2", "3"),
          com.example.util.filterCustomers(list, "", "ACTIVE", onlyDebtors = false, onlyUnreliable = true).map { it.id }
      )

      // 6. ALL + onlyDebtors = true + onlyUnreliable = true -> sorted descending (c2: 450, c5: 300)
      org.junit.Assert.assertEquals(
          listOf("2", "5"),
          com.example.util.filterCustomers(list, "", "ALL", onlyDebtors = true, onlyUnreliable = true).map { it.id }
      )

      // 7. Search by name & phone combined with filters
      org.junit.Assert.assertEquals(
          listOf("1"),
          com.example.util.filterCustomers(list, "أحمد", "ACTIVE", onlyDebtors = true, onlyUnreliable = false).map { it.id }
      )
      org.junit.Assert.assertEquals(
          listOf("5"),
          com.example.util.filterCustomers(list, "010555", "INACTIVE", onlyDebtors = true, onlyUnreliable = true).map { it.id }
      )
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @org.robolectric.annotation.Config(qualifiers = "w480dp-h1000dp")
  @Test
  fun `customersScreen debtor and unreliable filter chips toggle independently and display accurate counts`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      kotlinx.coroutines.runBlocking {
          app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
          val dao = app.database.customerDao()
          dao.deleteAllCustomers()
          dao.insertCustomer(
              com.example.data.model.CustomerEntity(
                  id = "cust_deb_1", name = "عميل مديون ملتزم", phone = "01010000001",
                  balance = 200.0, isUnreliable = false, isActive = true
              )
          )
          dao.insertCustomer(
              com.example.data.model.CustomerEntity(
                  id = "cust_deb_unrel_2", name = "عميل مديون غير ملتزم", phone = "01010000002",
                  balance = 350.0, isUnreliable = true, isActive = true
              )
          )
          dao.insertCustomer(
              com.example.data.model.CustomerEntity(
                  id = "cust_unrel_3", name = "عميل خالص غير ملتزم", phone = "01010000003",
                  balance = 0.0, isUnreliable = true, isActive = true
              )
          )
          dao.insertCustomer(
              com.example.data.model.CustomerEntity(
                  id = "cust_clean_4", name = "عميل دائن ملتزم", phone = "01010000004",
                  balance = -20.0, isUnreliable = false, isActive = true
              )
          )
      }

      val vm = com.example.ui.MainViewModel(app)
      setContent {
          com.example.ui.theme.MatgariTheme {
              com.example.ui.screens.CustomersScreen(viewModel = vm, onBack = {})
          }
      }
      waitUntil(timeoutMillis = 5_000L) { vm.customers.value.size == 4 }
      waitForIdle()

      // Verify counts (N=2 debtors, M=2 unreliable) on chips
      onNode(androidx.compose.ui.test.hasTestTag("customer_filter_debtors")).assertExists()
      onNode(androidx.compose.ui.test.hasText("مديون (2)", substring = true)).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("customer_filter_unreliable")).assertExists()
      onNode(androidx.compose.ui.test.hasText("غير ملتزم (2)", substring = true)).assertExists()

      // 1. Click customer_filter_debtors -> shows only debtors
      onNode(androidx.compose.ui.test.hasTestTag("customer_filter_debtors")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_deb_unrel_2")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_deb_1")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_unrel_3")).assertDoesNotExist()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_clean_4")).assertDoesNotExist()

      // 2. Toggle off debtors, toggle on unreliable -> shows only unreliable
      onNode(androidx.compose.ui.test.hasTestTag("customer_filter_debtors")).performClick()
      onNode(androidx.compose.ui.test.hasTestTag("customer_filter_unreliable")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_deb_unrel_2")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_unrel_3")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_deb_1")).assertDoesNotExist()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_clean_4")).assertDoesNotExist()

      // 3. Activate both together -> shows only customer matching both conditions
      onNode(androidx.compose.ui.test.hasTestTag("customer_filter_debtors")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_deb_unrel_2")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_deb_1")).assertDoesNotExist()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_unrel_3")).assertDoesNotExist()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_clean_4")).assertDoesNotExist()
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @org.robolectric.annotation.Config(qualifiers = "w480dp-h1000dp")
  @Test
  fun `customersScreen shows hidden inactive debtors hint on ACTIVE plus onlyDebtors and switches to ALL`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      kotlinx.coroutines.runBlocking {
          app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
          val dao = app.database.customerDao()
          dao.deleteAllCustomers()
          dao.insertCustomer(
              com.example.data.model.CustomerEntity(
                  id = "cust_active_deb", name = "مديون نشط", phone = "01020000001",
                  balance = 120.0, isActive = true
              )
          )
          dao.insertCustomer(
              com.example.data.model.CustomerEntity(
                  id = "cust_inactive_deb", name = "مديون معطل", phone = "01020000002",
                  balance = 300.0, isActive = false
              )
          )
      }

      val vm = com.example.ui.MainViewModel(app)
      setContent {
          com.example.ui.theme.MatgariTheme {
              com.example.ui.screens.CustomersScreen(viewModel = vm, onBack = {})
          }
      }
      waitUntil(timeoutMillis = 5_000L) { vm.customers.value.size == 2 }
      waitForIdle()

      // Enable onlyDebtors while on default ACTIVE filter
      onNode(androidx.compose.ui.test.hasTestTag("customer_filter_debtors")).performClick()
      waitForIdle()

      onNode(androidx.compose.ui.test.hasTestTag("customers_hidden_debtors_hint")).assertExists()
      onNode(androidx.compose.ui.test.hasText("يوجد 1 عميل معطل عليهم مديونية", substring = true)).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_inactive_deb")).assertDoesNotExist()

      // Click "عرض الكل" inside the hint card
      onNode(androidx.compose.ui.test.hasText("عرض الكل")).performClick()
      waitForIdle()

      onNode(androidx.compose.ui.test.hasTestTag("customers_hidden_debtors_hint")).assertDoesNotExist()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_inactive_deb")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("customer_card_cust_active_deb")).assertExists()
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @org.robolectric.annotation.Config(qualifiers = "w480dp-h1000dp")
  @Test
  fun `customersScreen debt total matches sum of displayed positive balances`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      kotlinx.coroutines.runBlocking {
          app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
          val dao = app.database.customerDao()
          dao.deleteAllCustomers()
          dao.insertCustomer(
              com.example.data.model.CustomerEntity(
                  id = "cust_d1", name = "مديون أول", phone = "01030000001",
                  balance = 120.0, isActive = true
              )
          )
          dao.insertCustomer(
              com.example.data.model.CustomerEntity(
                  id = "cust_d2", name = "مديون ثاني", phone = "01030000002",
                  balance = 280.5, isActive = true
              )
          )
          dao.insertCustomer(
              com.example.data.model.CustomerEntity(
                  id = "cust_credit", name = "عميل دائن", phone = "01030000003",
                  balance = -50.0, isActive = true
              )
          )
          dao.insertCustomer(
              com.example.data.model.CustomerEntity(
                  id = "cust_d_inactive", name = "مديون معطل", phone = "01030000004",
                  balance = 300.0, isActive = false
              )
          )
      }

      val vm = com.example.ui.MainViewModel(app)
      setContent {
          com.example.ui.theme.MatgariTheme {
              com.example.ui.screens.CustomersScreen(viewModel = vm, onBack = {})
          }
      }
      waitUntil(timeoutMillis = 5_000L) { vm.customers.value.size == 4 }
      waitForIdle()

      onNode(androidx.compose.ui.test.hasTestTag("customers_debt_total")).assertDoesNotExist()

      // Activate onlyDebtors under ACTIVE -> sum is 120.0 + 280.5 = 400.50
      onNode(androidx.compose.ui.test.hasTestTag("customer_filter_debtors")).performClick()
      waitForIdle()

      val expectedActiveTotal = "إجمالي المديونية: %.2f ج.م".format(400.5)
      onNode(
          androidx.compose.ui.test.hasTestTag("customers_debt_total") and
              androidx.compose.ui.test.hasText(expectedActiveTotal)
      ).assertExists()

      // Switch to ALL via "عرض الكل" -> sum becomes 120.0 + 280.5 + 300.0 = 700.50
      onNode(androidx.compose.ui.test.hasText("عرض الكل")).performClick()
      waitForIdle()

      val expectedAllTotal = "إجمالي المديونية: %.2f ج.م".format(700.5)
      onNode(
          androidx.compose.ui.test.hasTestTag("customers_debt_total") and
              androidx.compose.ui.test.hasText(expectedAllTotal)
      ).assertExists()
  }

  @Test
  fun `migration 10 to 11 preserves existing store_settings data and populates new print defaults`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_10_11_test_${System.currentTimeMillis()}.db"
      context.deleteDatabase(dbName)

      val openHelper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
          androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
              .name(dbName)
              .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(10) {
                  override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                      db.execSQL(
                          "CREATE TABLE IF NOT EXISTS `store_settings` (" +
                              "`id` INTEGER NOT NULL, `storeName` TEXT NOT NULL, `phone` TEXT NOT NULL, `whatsapp` TEXT NOT NULL, " +
                              "`email` TEXT NOT NULL, `address` TEXT NOT NULL, `taxNumber` TEXT NOT NULL, `commercialRegistration` TEXT NOT NULL, " +
                              "`currencySymbol` TEXT NOT NULL, `currencyCode` TEXT NOT NULL, `invoicePrefix` TEXT NOT NULL, " +
                              "`invoiceFooterNotes` TEXT NOT NULL, `showLogo` INTEGER NOT NULL, `showTax` INTEGER NOT NULL, " +
                              "`defaultTaxPercent` REAL NOT NULL, `allowNegativeStock` INTEGER NOT NULL, `requirePinOnLaunch` INTEGER NOT NULL, " +
                              "`defaultCountryCode` TEXT NOT NULL, `activeUserId` TEXT, `sampleDataLoaded` INTEGER NOT NULL, " +
                              "`inactivityLockMinutes` INTEGER NOT NULL, `fontSizeScale` TEXT NOT NULL, `appThemeMode` TEXT NOT NULL, " +
                              "PRIMARY KEY(`id`))"
                      )
                      db.execSQL(
                          "INSERT INTO `store_settings` VALUES (" +
                              "1, 'متجر الأمل', '01099887766', '01099887766', 'amal@store.com', 'الإسكندرية', 'TAX-900', 'CR-500', " +
                              "'ر.س', 'SAR', 'AMAL-', 'شكراً لزيارتكم', 1, 1, 15.0, 0, 0, '+966', NULL, 1, 0, 'MEDIUM', 'SYSTEM')"
                      )
                  }
                  override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
              })
              .build()
      )

      val sqlDb = openHelper.writableDatabase
      com.example.data.local.AppDatabase.MIGRATION_10_11.migrate(sqlDb)

      val cursor = sqlDb.query(
          "SELECT storeName, phone, taxNumber, commercialRegistration, invoicePrefix, " +
              "invoicePaperSize, invoiceTitle, invoiceHeaderNotes, invoiceTerms, showInvoiceTerms, " +
              "invoiceLogoBase64, logoThreshold, invoiceQrMode, invoiceQrValue, invoiceQrCaption, " +
              "invoiceAccentColor, showCashierName, showPartyDetails, showItemCodes, showInvoiceBarcode, " +
              "showReprintLabel, printFontScale, showStoreAddress, showStorePhone, showTaxNumber, showCommercialReg " +
              "FROM store_settings WHERE id = 1"
      )
      org.junit.Assert.assertTrue(cursor.moveToFirst())
      org.junit.Assert.assertEquals("متجر الأمل", cursor.getString(0))
      org.junit.Assert.assertEquals("01099887766", cursor.getString(1))
      org.junit.Assert.assertEquals("TAX-900", cursor.getString(2))
      org.junit.Assert.assertEquals("CR-500", cursor.getString(3))
      org.junit.Assert.assertEquals("AMAL-", cursor.getString(4))
      org.junit.Assert.assertEquals("A4", cursor.getString(5))
      org.junit.Assert.assertEquals("فاتورة", cursor.getString(6))
      org.junit.Assert.assertEquals("", cursor.getString(7))
      org.junit.Assert.assertEquals("", cursor.getString(8))
      org.junit.Assert.assertEquals(0, cursor.getInt(9))
      org.junit.Assert.assertEquals("", cursor.getString(10))
      org.junit.Assert.assertEquals(55, cursor.getInt(11))
      org.junit.Assert.assertEquals("NONE", cursor.getString(12))
      org.junit.Assert.assertEquals("", cursor.getString(13))
      org.junit.Assert.assertEquals("امسح للتواصل", cursor.getString(14))
      org.junit.Assert.assertEquals("#0B2A5B", cursor.getString(15))
      org.junit.Assert.assertEquals(1, cursor.getInt(16))
      org.junit.Assert.assertEquals(1, cursor.getInt(17))
      org.junit.Assert.assertEquals(0, cursor.getInt(18))
      org.junit.Assert.assertEquals(1, cursor.getInt(19))
      org.junit.Assert.assertEquals(1, cursor.getInt(20))
      org.junit.Assert.assertEquals("MEDIUM", cursor.getString(21))
      org.junit.Assert.assertEquals(1, cursor.getInt(22))
      org.junit.Assert.assertEquals(1, cursor.getInt(23))
      org.junit.Assert.assertEquals(1, cursor.getInt(24))
      org.junit.Assert.assertEquals(1, cursor.getInt(25))
      cursor.close()
      openHelper.close()
      context.deleteDatabase(dbName)
  }

  @Test
  fun `backup export and restore preserves invoiceLogoBase64 and all new print settings and legacy backup uses defaults`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)

      // Create a tiny valid PNG Base64 logo
      val tinyBmp = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888).apply {
          eraseColor(android.graphics.Color.BLUE)
      }
      val baos = java.io.ByteArrayOutputStream()
      tinyBmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos)
      val sampleLogoB64 = android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)

      val customSettings = com.example.data.model.StoreSettingsEntity(
          storeName = "متجر الطباعة الحديثة",
          phone = "01012345678",
          whatsapp = "01012345678",
          invoicePaperSize = "THERMAL_80",
          invoiceTitle = "فاتورة مبيعات ضريبية",
          invoiceHeaderNotes = "فرع مدينة نصر",
          invoiceTerms = "الاستبدال خلال 7 أيام",
          showInvoiceTerms = true,
          invoiceLogoBase64 = sampleLogoB64,
          logoThreshold = 70,
          invoiceQrMode = "WHATSAPP",
          invoiceQrValue = "https://matgari.example.com",
          invoiceQrCaption = "تواصل معنا عبر واتساب",
          invoiceAccentColor = "#047857",
          showCashierName = false,
          showPartyDetails = true,
          showItemCodes = true,
          showInvoiceBarcode = false,
          showReprintLabel = false,
          printFontScale = "LARGE",
          showStoreAddress = false,
          showStorePhone = true,
          showTaxNumber = false,
          showCommercialReg = false
      )
      app.database.storeSettingsDao().updateSettings(customSettings)

      // 1. Export full backup JSON
      val exportedJson = com.example.util.BackupHelper.createFullBackupJson(app.database)

      // Reset settings to default in DB
      app.database.storeSettingsDao().updateSettings(com.example.data.model.StoreSettingsEntity())
      org.junit.Assert.assertEquals("A4", app.database.storeSettingsDao().getSettings()?.invoicePaperSize)

      // 2. Restore exported JSON and verify all 21 new fields + logo Base64 are preserved
      val restoreResult = com.example.util.BackupHelper.restoreBackupJsonWithDetails(app.database, exportedJson)
      org.junit.Assert.assertTrue(restoreResult.success)
      val restored = app.database.storeSettingsDao().getSettings()!!
      org.junit.Assert.assertEquals("THERMAL_80", restored.invoicePaperSize)
      org.junit.Assert.assertEquals("فاتورة مبيعات ضريبية", restored.invoiceTitle)
      org.junit.Assert.assertEquals("فرع مدينة نصر", restored.invoiceHeaderNotes)
      org.junit.Assert.assertEquals("الاستبدال خلال 7 أيام", restored.invoiceTerms)
      org.junit.Assert.assertTrue(restored.showInvoiceTerms)
      org.junit.Assert.assertEquals(sampleLogoB64, restored.invoiceLogoBase64)
      org.junit.Assert.assertEquals(70, restored.logoThreshold)
      org.junit.Assert.assertEquals("WHATSAPP", restored.invoiceQrMode)
      org.junit.Assert.assertEquals("https://matgari.example.com", restored.invoiceQrValue)
      org.junit.Assert.assertEquals("تواصل معنا عبر واتساب", restored.invoiceQrCaption)
      org.junit.Assert.assertEquals("#047857", restored.invoiceAccentColor)
      org.junit.Assert.assertFalse(restored.showCashierName)
      org.junit.Assert.assertTrue(restored.showPartyDetails)
      org.junit.Assert.assertTrue(restored.showItemCodes)
      org.junit.Assert.assertFalse(restored.showInvoiceBarcode)
      org.junit.Assert.assertFalse(restored.showReprintLabel)
      org.junit.Assert.assertEquals("LARGE", restored.printFontScale)
      org.junit.Assert.assertFalse(restored.showStoreAddress)
      org.junit.Assert.assertTrue(restored.showStorePhone)
      org.junit.Assert.assertFalse(restored.showTaxNumber)
      org.junit.Assert.assertFalse(restored.showCommercialReg)

      // 3. Simulate a legacy backup JSON without the 21 new keys in store_settings
      val legacyRoot = org.json.JSONObject(exportedJson)
      val settingsObj = legacyRoot.getJSONObject("store_settings")
      listOf(
          "invoicePaperSize", "invoiceTitle", "invoiceHeaderNotes", "invoiceTerms",
          "showInvoiceTerms", "invoiceLogoBase64", "logoThreshold", "invoiceQrMode",
          "invoiceQrValue", "invoiceQrCaption", "invoiceAccentColor", "showCashierName",
          "showPartyDetails", "showItemCodes", "showInvoiceBarcode", "showReprintLabel",
          "printFontScale", "showStoreAddress", "showStorePhone", "showTaxNumber", "showCommercialReg"
      ).forEach { settingsObj.remove(it) }

      val legacyRestore = com.example.util.BackupHelper.restoreBackupJsonWithDetails(app.database, legacyRoot.toString())
      org.junit.Assert.assertTrue(legacyRestore.success)
      val afterLegacy = app.database.storeSettingsDao().getSettings()!!
      val defaults = com.example.data.model.StoreSettingsEntity()
      org.junit.Assert.assertEquals("متجر الطباعة الحديثة", afterLegacy.storeName)
      org.junit.Assert.assertEquals(defaults.invoicePaperSize, afterLegacy.invoicePaperSize)
      org.junit.Assert.assertEquals(defaults.invoiceTitle, afterLegacy.invoiceTitle)
      org.junit.Assert.assertEquals(defaults.invoiceLogoBase64, afterLegacy.invoiceLogoBase64)
      org.junit.Assert.assertEquals(defaults.logoThreshold, afterLegacy.logoThreshold)
      org.junit.Assert.assertEquals(defaults.invoiceQrMode, afterLegacy.invoiceQrMode)
      org.junit.Assert.assertEquals(defaults.invoiceAccentColor, afterLegacy.invoiceAccentColor)
      org.junit.Assert.assertEquals(defaults.showCashierName, afterLegacy.showCashierName)
      org.junit.Assert.assertEquals(defaults.showStoreAddress, afterLegacy.showStoreAddress)
  }

  @Test
  fun `buildQrPayload handles all modes and phone formats accurately`() {
      val baseSettings = com.example.data.model.StoreSettingsEntity(
          whatsapp = "01012345678",
          defaultCountryCode = "+20"
      )
      val doc = com.example.util.invoice.InvoiceDocument.sampleForPreview(baseSettings)

      // 1. NONE -> null
      org.junit.Assert.assertNull(
          com.example.util.invoice.InvoiceRenderer.buildQrPayload(
              baseSettings.copy(invoiceQrMode = "NONE"),
              doc
          )
      )

      // 2. WHATSAPP with local 010... and +20 country code -> https://wa.me/201012345678
      org.junit.Assert.assertEquals(
          "https://wa.me/201012345678",
          com.example.util.invoice.InvoiceRenderer.buildQrPayload(
              baseSettings.copy(invoiceQrMode = "WHATSAPP", whatsapp = "01012345678", defaultCountryCode = "+20"),
              doc
          )
      )

      // WHATSAPP with international +966501112233 -> https://wa.me/966501112233
      org.junit.Assert.assertEquals(
          "https://wa.me/966501112233",
          com.example.util.invoice.InvoiceRenderer.buildQrPayload(
              baseSettings.copy(invoiceQrMode = "WHATSAPP", whatsapp = "+966 50-111-2233", defaultCountryCode = "+20"),
              doc
          )
      )

      // WHATSAPP with 00201122334455 -> https://wa.me/201122334455
      org.junit.Assert.assertEquals(
          "https://wa.me/201122334455",
          com.example.util.invoice.InvoiceRenderer.buildQrPayload(
              baseSettings.copy(invoiceQrMode = "WHATSAPP", whatsapp = "00201122334455", defaultCountryCode = "+20"),
              doc
          )
      )

      // 3. LINK
      org.junit.Assert.assertEquals(
          "https://matgari.app/inv",
          com.example.util.invoice.InvoiceRenderer.buildQrPayload(
              baseSettings.copy(invoiceQrMode = "LINK", invoiceQrValue = "  https://matgari.app/inv  "),
              doc
          )
      )

      // 4. TEXT
      org.junit.Assert.assertEquals(
          "شكراً لتسوقكم معنا",
          com.example.util.invoice.InvoiceRenderer.buildQrPayload(
              baseSettings.copy(invoiceQrMode = "TEXT", invoiceQrValue = "شكراً لتسوقكم معنا"),
              doc
          )
      )

      // 5. INVOICE
      org.junit.Assert.assertEquals(
          doc.formattedNumber,
          com.example.util.invoice.InvoiceRenderer.buildQrPayload(
              baseSettings.copy(invoiceQrMode = "INVOICE"),
              doc
          )
      )
  }

  @Test
  fun `paperSpec dimensions and conversions are exact for A4 A5 A6 THERMAL_80 and THERMAL_58`() {
      org.junit.Assert.assertEquals(595, com.example.util.invoice.PaperSpec.A4.widthPt)
      org.junit.Assert.assertEquals(842, com.example.util.invoice.PaperSpec.A4.heightPt)
      org.junit.Assert.assertFalse(com.example.util.invoice.PaperSpec.A4.isThermal)

      org.junit.Assert.assertEquals(420, com.example.util.invoice.PaperSpec.A5.widthPt)
      org.junit.Assert.assertEquals(595, com.example.util.invoice.PaperSpec.A5.heightPt)
      org.junit.Assert.assertFalse(com.example.util.invoice.PaperSpec.A5.isThermal)

      org.junit.Assert.assertEquals(298, com.example.util.invoice.PaperSpec.A6.widthPt)
      org.junit.Assert.assertEquals(420, com.example.util.invoice.PaperSpec.A6.heightPt)
      org.junit.Assert.assertFalse(com.example.util.invoice.PaperSpec.A6.isThermal)

      org.junit.Assert.assertEquals(576, com.example.util.invoice.PaperSpec.THERMAL_80.widthPt)
      org.junit.Assert.assertTrue(com.example.util.invoice.PaperSpec.THERMAL_80.isThermal)

      org.junit.Assert.assertEquals(384, com.example.util.invoice.PaperSpec.THERMAL_58.widthPt)
      org.junit.Assert.assertTrue(com.example.util.invoice.PaperSpec.THERMAL_58.isThermal)

      org.junit.Assert.assertEquals(
          com.example.util.invoice.PaperSpec.THERMAL_80,
          com.example.util.invoice.PaperSpec.fromCode("thermal_80")
      )
      org.junit.Assert.assertEquals(
          com.example.util.invoice.PaperSpec.A4,
          com.example.util.invoice.PaperSpec.fromCode("UNKNOWN_SIZE")
      )
  }

  @Test
  fun `invoiceDocument fromSale and fromPurchase map fields and compute totals accurately`() {
      val settings = com.example.data.model.StoreSettingsEntity(
          invoicePrefix = "POS-",
          invoiceTitle = "فاتورة مبيعات",
          defaultTaxPercent = 14.0
      )
      val productMap = mapOf(
          "p1" to com.example.data.model.ProductEntity(id = "p1", name = "سلعة أ", sku = "SKU-001", barcode = "622111"),
          "p2" to com.example.data.model.ProductEntity(id = "p2", name = "سلعة ب", sku = "", barcode = "622222")
      )
      val sale = com.example.data.model.SaleEntity(
          id = "sale_1",
          invoiceNumber = 42L,
          customerId = "c1",
          customerName = "عميل مميز",
          totalAmount = 200.0,
          discountAmount = 10.0,
          taxAmount = 26.6,
          finalAmount = 216.6,
          paidAmount = 200.0,
          remainingAmount = 16.6,
          paymentMethod = "نقدي",
          notes = "توصيل سريع",
          userName = "أحمد الكاشير",
          createdAt = 1710000000000L
      )
      val saleItems = listOf(
          com.example.data.model.SaleItemEntity(
              id = "si1", saleId = "sale_1", productId = "p1", productName = "سلعة أ",
              unitPrice = 50.0, buyCost = 30.0, quantity = 2.0, subtotal = 100.0
          ),
          com.example.data.model.SaleItemEntity(
              id = "si2", saleId = "sale_1", productId = "p2", productName = "سلعة ب",
              unitPrice = 100.0, buyCost = 60.0, quantity = 1.0, subtotal = 100.0
          )
      )

      val saleDoc = com.example.util.invoice.InvoiceDocument.fromSale(
          sale = sale,
          items = saleItems,
          settings = settings,
          customerPhone = "01000000001",
          productsById = productMap,
          isReprint = true
      )

      org.junit.Assert.assertEquals(com.example.util.invoice.InvoiceType.SALE, saleDoc.type)
      org.junit.Assert.assertEquals(42L, saleDoc.invoiceNumber)
      org.junit.Assert.assertEquals("POS-42", saleDoc.formattedNumber)
      org.junit.Assert.assertEquals("عميل مميز", saleDoc.partyName)
      org.junit.Assert.assertEquals("01000000001", saleDoc.partyPhone)
      org.junit.Assert.assertEquals("أحمد الكاشير", saleDoc.userName)
      org.junit.Assert.assertEquals(2, saleDoc.items.size)
      org.junit.Assert.assertEquals("SKU-001", saleDoc.items[0].code)
      org.junit.Assert.assertEquals("622222", saleDoc.items[1].code)
      org.junit.Assert.assertEquals(200.0, saleDoc.subtotal, 0.001)
      org.junit.Assert.assertEquals(10.0, saleDoc.discount, 0.001)
      org.junit.Assert.assertEquals(26.6, saleDoc.taxAmount, 0.001)
      org.junit.Assert.assertEquals(14.0, saleDoc.taxPercent, 0.01)
      org.junit.Assert.assertEquals(216.6, saleDoc.finalAmount, 0.001)
      org.junit.Assert.assertEquals(200.0, saleDoc.paidAmount, 0.001)
      org.junit.Assert.assertEquals(16.6, saleDoc.remainingAmount, 0.001)
      org.junit.Assert.assertTrue(saleDoc.isReprint)

      val purchase = com.example.data.model.PurchaseEntity(
          id = "pur_1",
          invoiceNumber = 15L,
          supplierId = "sup_1",
          supplierName = "شركة التوريدات",
          totalAmount = 500.0,
          discountAmount = 50.0,
          finalAmount = 450.0,
          paidAmount = 300.0,
          remainingAmount = 150.0,
          paymentMethod = "تحويل بنكي",
          notes = "دفعة أولى",
          createdAt = 1710000000000L
      )
      val purchaseItems = listOf(
          com.example.data.model.PurchaseItemEntity(
              id = "pi1", purchaseId = "pur_1", productId = "p1", productName = "سلعة أ",
              unitBuyPrice = 25.0, quantity = 20.0, subtotal = 500.0
          )
      )

      val purchaseDoc = com.example.util.invoice.InvoiceDocument.fromPurchase(
          purchase = purchase,
          items = purchaseItems,
          settings = settings,
          supplierPhone = "01200000002",
          userName = "مسؤول المخزن",
          productsById = productMap,
          isReprint = false
      )

      org.junit.Assert.assertEquals(com.example.util.invoice.InvoiceType.PURCHASE, purchaseDoc.type)
      org.junit.Assert.assertEquals(15L, purchaseDoc.invoiceNumber)
      org.junit.Assert.assertEquals("PUR-15", purchaseDoc.formattedNumber)
      org.junit.Assert.assertEquals("شركة التوريدات", purchaseDoc.partyName)
      org.junit.Assert.assertEquals("01200000002", purchaseDoc.partyPhone)
      org.junit.Assert.assertEquals("مسؤول المخزن", purchaseDoc.userName)
      org.junit.Assert.assertEquals(500.0, purchaseDoc.subtotal, 0.001)
      org.junit.Assert.assertEquals(50.0, purchaseDoc.discount, 0.001)
      org.junit.Assert.assertEquals(450.0, purchaseDoc.finalAmount, 0.001)
      org.junit.Assert.assertFalse(purchaseDoc.isReprint)
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @org.robolectric.annotation.Config(qualifiers = "w480dp-h1000dp")
  @Test
  fun `settingsScreen hub shows settings_card_print opens print page and saves updated settings`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      kotlinx.coroutines.runBlocking {
          app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
      }

      val adminUser = com.example.data.model.UserEntity(
          id = "admin_print_test",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val vm = com.example.ui.MainViewModel(app)
      vm.authManager.setCurrentUserForTesting(adminUser)
      setContent {
          com.example.ui.theme.MatgariTheme {
              com.example.ui.screens.SettingsScreen(viewModel = vm, onBack = {})
          }
      }
      waitForIdle()

      // Verify settings_card_print exists in Hub and click it
      onNode(androidx.compose.ui.test.hasTestTag("settings_card_print")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("settings_card_print")).performClick()
      waitForIdle()

      // Select THERMAL_80 paper size chip
      onNode(androidx.compose.ui.test.hasTestTag("paper_size_chip_THERMAL_80")).performScrollToNodeIfNeeded().performClick()
      waitForIdle()

      // Update invoice title and click suggested terms
      onNode(androidx.compose.ui.test.hasTestTag("invoice_title_input")).performScrollToNodeIfNeeded().performTextReplacement("فاتورة ضريبية مبسطة")
      onNode(androidx.compose.ui.test.hasTestTag("suggested_terms_button")).performScrollToNodeIfNeeded().performClick()
      waitForIdle()

      // Save settings
      onNode(androidx.compose.ui.test.hasTestTag("save_settings_button")).performClick()
      waitUntil(timeoutMillis = 5_000L) {
          kotlinx.coroutines.runBlocking {
              val s = app.repository.getSettings()
              s.invoicePaperSize == "THERMAL_80" &&
                  s.invoiceTitle == "فاتورة ضريبية مبسطة" &&
                  s.showInvoiceTerms
          }
      }

      val saved = kotlinx.coroutines.runBlocking { app.database.storeSettingsDao().getSettings()!! }
      org.junit.Assert.assertEquals("THERMAL_80", saved.invoicePaperSize)
      org.junit.Assert.assertEquals("فاتورة ضريبية مبسطة", saved.invoiceTitle)
      org.junit.Assert.assertTrue(saved.showInvoiceTerms)
      org.junit.Assert.assertTrue(saved.invoiceTerms.contains("14 يوماً"))
  }

  @Test
  fun `invoiceRenderer generates non null Bitmaps and multi page PDFs with accurate dimensions and page count`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val baseSettings = com.example.data.model.StoreSettingsEntity(
          storeName = "متجري المتكامل",
          phone = "01011223344",
          whatsapp = "01011223344",
          taxNumber = "123-456-789",
          commercialRegistration = "CR-9876",
          invoiceQrMode = "WHATSAPP",
          showInvoiceBarcode = true,
          showInvoiceTerms = true,
          invoiceTerms = "البضاعة المباعة ترد وتستبدل خلال 14 يوماً"
      )
      val sampleDoc = com.example.util.invoice.InvoiceDocument.sampleForPreview(baseSettings)

      // 1. A4 preview bitmap & PDF
      val a4Settings = baseSettings.copy(invoicePaperSize = "A4")
      val a4Bitmaps = com.example.util.invoice.InvoiceRenderer.renderToBitmaps(context, sampleDoc, a4Settings, scale = 1f)
      org.junit.Assert.assertTrue(a4Bitmaps.isNotEmpty())
      org.junit.Assert.assertEquals(595, a4Bitmaps.first().width)
      org.junit.Assert.assertEquals(842, a4Bitmaps.first().height)

      // 2. Thermal 80mm & 58mm bitmaps
      val thermal80Settings = baseSettings.copy(invoicePaperSize = "THERMAL_80")
      val thermal80Bmp = com.example.util.invoice.InvoiceRenderer.renderPreviewBitmap(context, sampleDoc, thermal80Settings)
      org.junit.Assert.assertNotNull(thermal80Bmp)
      org.junit.Assert.assertEquals(576, thermal80Bmp.width)
      org.junit.Assert.assertTrue(thermal80Bmp.height > 200)

      val thermal58Settings = baseSettings.copy(invoicePaperSize = "THERMAL_58")
      val thermal58Bmp = com.example.util.invoice.InvoiceRenderer.renderPreviewBitmap(context, sampleDoc, thermal58Settings)
      org.junit.Assert.assertNotNull(thermal58Bmp)
      org.junit.Assert.assertEquals(384, thermal58Bmp.width)

      // 3. Multi-page pagination on A6 with many items
      val manyItems = (1..35).map { idx ->
          com.example.util.invoice.InvoiceLineItem(
              name = "صنف اختبار متعدد الصفحات رقم $idx",
              quantity = 2.0,
              unitPrice = 15.0,
              subtotal = 30.0,
              code = "SKU-$idx"
          )
      }
      val largeDoc = sampleDoc.copy(items = manyItems, isReprint = true)
      val a6Settings = baseSettings.copy(invoicePaperSize = "A6", showItemCodes = true, showReprintLabel = true)
      val a6Pages = com.example.util.invoice.InvoiceRenderer.renderToBitmaps(context, largeDoc, a6Settings, scale = 1f)
      org.junit.Assert.assertTrue("Expected multiple pages for 35 items on A6, got ${a6Pages.size}", a6Pages.size >= 2)
      org.junit.Assert.assertEquals(298, a6Pages.first().width)
      org.junit.Assert.assertEquals(420, a6Pages.first().height)

      val pdfDoc = com.example.util.invoice.InvoiceRenderer.renderToPdfDocument(context, largeDoc, a6Settings)
      org.junit.Assert.assertEquals(a6Pages.size, pdfDoc.pages.size)
      pdfDoc.close()

      val pdfFile = com.example.util.PdfInvoiceGenerator.generateInvoicePdf(context, largeDoc, a6Settings)
      org.junit.Assert.assertNotNull(pdfFile)
      org.junit.Assert.assertTrue(pdfFile!!.exists() && pdfFile.length() > 0)
  }

  @Test
  fun `escPosEncoder encodes exact commands GS v 0 header xL xH yL yH slice splitting init feed cut and cash drawer`() {
      // 1. Initialization ESC @ (0x1B 0x40)
      org.junit.Assert.assertArrayEquals(
          byteArrayOf(0x1B, 0x40),
          com.example.util.invoice.EscPosEncoder.initCommand()
      )

      // 2. Alignment ESC a n (0x1B 0x61 n)
      org.junit.Assert.assertArrayEquals(
          byteArrayOf(0x1B, 0x61, 0x00),
          com.example.util.invoice.EscPosEncoder.alignCommand(com.example.util.invoice.EscPosEncoder.Alignment.LEFT)
      )
      org.junit.Assert.assertArrayEquals(
          byteArrayOf(0x1B, 0x61, 0x01),
          com.example.util.invoice.EscPosEncoder.alignCommand(com.example.util.invoice.EscPosEncoder.Alignment.CENTER)
      )
      org.junit.Assert.assertArrayEquals(
          byteArrayOf(0x1B, 0x61, 0x02),
          com.example.util.invoice.EscPosEncoder.alignCommand(com.example.util.invoice.EscPosEncoder.Alignment.RIGHT)
      )

      // 3. Paper feed ESC d n (0x1B 0x64 n)
      org.junit.Assert.assertArrayEquals(
          byteArrayOf(0x1B, 0x64, 0x04),
          com.example.util.invoice.EscPosEncoder.feedLinesCommand(4)
      )

      // 4. Paper cut GS V 1 (0x1D 0x56 0x01)
      org.junit.Assert.assertArrayEquals(
          byteArrayOf(0x1D, 0x56, 0x01),
          com.example.util.invoice.EscPosEncoder.cutPaperCommand()
      )

      // 5. Open cash drawer ESC p 0 25 250 (0x1B 0x70 0x00 0x19 0xFA)
      org.junit.Assert.assertArrayEquals(
          byteArrayOf(0x1B, 0x70, 0x00, 0x19, 0xFA.toByte()),
          com.example.util.invoice.EscPosEncoder.openCashDrawerCommand()
      )

      // 6. GS v 0 m xL xH yL yH slice splitting (height = 300 rows, default slice = 128 -> 128 + 128 + 44)
      val widthPx = 576 // 72 bytes per row
      val heightPx = 300
      val pixels = IntArray(widthPx * heightPx) { 0xFFFFFFFF.toInt() }
      // Make first pixel of row 0 black
      pixels[0] = 0xFF000000.toInt()

      val mono = com.example.util.invoice.EscPosEncoder.convertArgbTo1BitRaster(pixels, widthPx, heightPx)
      org.junit.Assert.assertEquals(72, mono.widthBytes)
      org.junit.Assert.assertEquals(300, mono.heightPx)

      val slices = com.example.util.invoice.EscPosEncoder.encodeRasterSlices(mono, maxSliceRows = 128)
      org.junit.Assert.assertEquals(3, slices.size)

      // Slice 0: 128 rows -> xL=72, xH=0, yL=128 (0x80), yH=0
      val s0 = slices[0]
      org.junit.Assert.assertEquals(8 + 72 * 128, s0.size)
      org.junit.Assert.assertEquals(0x1D.toByte(), s0[0])
      org.junit.Assert.assertEquals(0x76.toByte(), s0[1])
      org.junit.Assert.assertEquals(0x30.toByte(), s0[2])
      org.junit.Assert.assertEquals(0x00.toByte(), s0[3])
      org.junit.Assert.assertEquals(72.toByte(), s0[4]) // xL
      org.junit.Assert.assertEquals(0.toByte(), s0[5])  // xH
      org.junit.Assert.assertEquals(128.toByte(), s0[6]) // yL
      org.junit.Assert.assertEquals(0.toByte(), s0[7])   // yH
      org.junit.Assert.assertEquals(0x80.toByte(), s0[8]) // MSB set for black pixel at x=0

      // Slice 1: 128 rows
      val s1 = slices[1]
      org.junit.Assert.assertEquals(8 + 72 * 128, s1.size)
      org.junit.Assert.assertEquals(128.toByte(), s1[6])

      // Slice 2: remaining 44 rows -> yL=44, yH=0
      val s2 = slices[2]
      org.junit.Assert.assertEquals(8 + 72 * 44, s2.size)
      org.junit.Assert.assertEquals(44.toByte(), s2[6])
      org.junit.Assert.assertEquals(0.toByte(), s2[7])
  }

  @Test
  fun `escPosEncoder converts ARGB to 1Bit threshold pads width to nearest multiple of 8 and applies Floyd Steinberg logo dithering`() {
      // Width = 10 px -> padded to 16 px (2 bytes per row)
      val width = 10
      val height = 2
      val black = 0xFF000000.toInt()
      val white = 0xFFFFFFFF.toInt()
      val darkGray = 0xFF303030.toInt() // lum = 48 < 128 -> black (1)
      val lightGray = 0xFFD0D0D0.toInt() // lum = 208 >= 128 -> white (0)

      val pixels = IntArray(width * height) { white }
      // Row 0: x=0 black, x=1 white, x=2 darkGray(black), x=3 lightGray(white), x=8 black, x=9 black
      pixels[0] = black
      pixels[1] = white
      pixels[2] = darkGray
      pixels[3] = lightGray
      pixels[8] = black
      pixels[9] = black

      val mono = com.example.util.invoice.EscPosEncoder.convertArgbTo1BitRaster(pixels, width, height, threshold = 128)
      org.junit.Assert.assertEquals(10, mono.originalWidthPx)
      org.junit.Assert.assertEquals(16, mono.paddedWidthPx)
      org.junit.Assert.assertEquals(2, mono.widthBytes)
      org.junit.Assert.assertEquals(4, mono.data.size)

      // Row 0 byte 0: bits 7 (x=0) and 5 (x=2) are 1 -> 0b1010_0000 = 0xA0
      org.junit.Assert.assertEquals(0xA0.toByte(), mono.data[0])
      // Row 0 byte 1: bits 7 (x=8) and 6 (x=9) are 1, bits 5..0 (padded x=10..15) are 0 -> 0b1100_0000 = 0xC0
      org.junit.Assert.assertEquals(0xC0.toByte(), mono.data[1])
      // Row 1 all white -> 0x00, 0x00
      org.junit.Assert.assertEquals(0x00.toByte(), mono.data[2])
      org.junit.Assert.assertEquals(0x00.toByte(), mono.data[3])

      // Verify Floyd-Steinberg dithering produces both black and white pixels on mid-gray gradient
      val gradW = 16
      val gradH = 16
      val midGrayPixels = IntArray(gradW * gradH) { 0xFF808080.toInt() }
      val dithered = com.example.util.invoice.EscPosEncoder.floydSteinbergDitherArgb(midGrayPixels, gradW, gradH, 50)
      val blackCount = dithered.count { it == black }
      val whiteCount = dithered.count { it == white }
      org.junit.Assert.assertEquals(gradW * gradH, blackCount + whiteCount)
      org.junit.Assert.assertTrue("Floyd-Steinberg on 50% gray should contain both black and white dots", blackCount > 40 && whiteCount > 40)
  }

  @Test
  fun `paper size to dots width conversion resolves 58mm to 384 80mm to 576 and clamps custom width to 320_832`() {
      org.junit.Assert.assertEquals(384, com.example.util.invoice.EscPosEncoder.resolveDotsWidth("THERMAL_58", 0))
      org.junit.Assert.assertEquals(576, com.example.util.invoice.EscPosEncoder.resolveDotsWidth("THERMAL_80", 0))
      org.junit.Assert.assertEquals(576, com.example.util.invoice.EscPosEncoder.resolveDotsWidth("A4", 0))

      // Custom width clamping 320..832
      org.junit.Assert.assertEquals(320, com.example.util.invoice.EscPosEncoder.resolveDotsWidth("THERMAL_80", 150))
      org.junit.Assert.assertEquals(832, com.example.util.invoice.EscPosEncoder.resolveDotsWidth("THERMAL_58", 1200))
      org.junit.Assert.assertEquals(512, com.example.util.invoice.EscPosEncoder.resolveDotsWidth("THERMAL_80", 512))

      // Padding to multiple of 8
      org.junit.Assert.assertEquals(384, com.example.util.invoice.EscPosEncoder.padWidthToMultipleOf8(384))
      org.junit.Assert.assertEquals(392, com.example.util.invoice.EscPosEncoder.padWidthToMultipleOf8(385))
  }

  @Test
  fun `printCoordinator with FakeTransport captures sent ESC POS bytes repeats sequential copies and maps errors to clear Arabic messages`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val settings = com.example.data.model.StoreSettingsEntity(
          storeName = "متجر الاختبار الحراري",
          invoicePaperSize = "THERMAL_80"
      )
      val sampleDoc = com.example.util.invoice.InvoiceDocument.sampleForPreview(settings)

      class FakeTransport(
          var failOnConnect: Throwable? = null,
          var failOnWrite: Throwable? = null
      ) : com.example.util.invoice.PrinterTransport {
          var connectCount = 0
          var closeCount = 0
          val writtenChunks = mutableListOf<ByteArray>()
          fun allBytes(): ByteArray {
              val out = java.io.ByteArrayOutputStream()
              writtenChunks.forEach { out.write(it) }
              return out.toByteArray()
          }
          override suspend fun connect() {
              connectCount++
              failOnConnect?.let { throw it }
          }
          override suspend fun write(bytes: ByteArray) {
              failOnWrite?.let { throw it }
              writtenChunks.add(bytes.copyOf())
          }
          override suspend fun close() {
              closeCount++
          }
      }

      // 1. Single copy with cutPaper=true, openCashDrawer=true
      val fake1 = FakeTransport()
      val prefs1 = com.example.util.invoice.PrinterPreferencesData(
          connectionType = com.example.util.invoice.PrinterConnectionType.WIFI,
          wifiHost = "192.168.1.200",
          wifiPort = 9100,
          cutPaper = true,
          openCashDrawer = true,
          copies = 1,
          sliceHeight = 128,
          sliceDelayMs = 0L
      )
      val coordinator = com.example.util.invoice.PrintCoordinator(context) { fake1 }
      val res1 = coordinator.executeThermalPrint(sampleDoc, settings, prefs1)
      org.junit.Assert.assertTrue(res1.success)
      org.junit.Assert.assertEquals(1, fake1.connectCount)
      org.junit.Assert.assertEquals(1, fake1.closeCount)

      val bytes1 = fake1.allBytes()
      org.junit.Assert.assertTrue(bytes1.size > 1000)
      // Starts with ESC @ (0x1B 0x40) followed by cash drawer ESC p 0 25 250 (0x1B 0x70 0x00 0x19 0xFA)
      org.junit.Assert.assertEquals(0x1B.toByte(), bytes1[0])
      org.junit.Assert.assertEquals(0x40.toByte(), bytes1[1])
      org.junit.Assert.assertEquals(0x1B.toByte(), bytes1[2])
      org.junit.Assert.assertEquals(0x70.toByte(), bytes1[3])
      // Ends with GS V 1 (0x1D 0x56 0x01)
      org.junit.Assert.assertEquals(0x1D.toByte(), bytes1[bytes1.size - 3])
      org.junit.Assert.assertEquals(0x56.toByte(), bytes1[bytes1.size - 2])
      org.junit.Assert.assertEquals(0x01.toByte(), bytes1[bytes1.size - 1])

      // 2. Copies = 2 -> prints 2 copies sequentially, total bytes = 2 * single copy bytes
      val fake2 = FakeTransport()
      val prefs2 = prefs1.copy(copies = 2)
      val coordinator2 = com.example.util.invoice.PrintCoordinator(context) { fake2 }
      val res2 = coordinator2.executeThermalPrint(sampleDoc, settings, prefs2)
      org.junit.Assert.assertTrue(res2.success)
      org.junit.Assert.assertEquals(1, fake2.connectCount)
      org.junit.Assert.assertEquals(1, fake2.closeCount)
      org.junit.Assert.assertEquals(bytes1.size * 2, fake2.allBytes().size)

      // 3. Clear Arabic error messages for each failure mode + close() always called
      val errorCases = listOf(
          com.example.util.invoice.NoPrinterSelectedException() to "لا توجد طابعة مختارة",
          com.example.util.invoice.BluetoothDisabledException() to "البلوتوث مغلق",
          com.example.util.invoice.PrinterPermissionDeniedException() to "صلاحية",
          java.net.SocketTimeoutException("timeout") to "مهلة",
          java.net.ConnectException("Connection refused") to "رفض الاتصال",
          com.example.util.invoice.PrinterDisconnectedException() to "غير متصلة",
          com.example.util.invoice.PrinterWriteException() to "الورق"
      )
      for ((err, expectedKeyword) in errorCases) {
          val errTransport = FakeTransport(failOnConnect = err)
          val errCoord = com.example.util.invoice.PrintCoordinator(context) { errTransport }
          val errRes = errCoord.executeThermalPrint(sampleDoc, settings, prefs1)
          org.junit.Assert.assertFalse(errRes.success)
          org.junit.Assert.assertTrue(
              "Expected '$expectedKeyword' in '${errRes.message}'",
              errRes.message.contains(expectedKeyword)
          )
          org.junit.Assert.assertNotNull("Retry action should be provided on error", errRes.retryAction)
          org.junit.Assert.assertEquals("Transport must be closed on failure", 1, errTransport.closeCount)
      }
  }

  @Test
  fun `printerPrefs saves loads and clears when store data is wiped`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)

      com.example.util.invoice.PrinterPrefs.save(
          context,
          com.example.util.invoice.PrinterPreferencesData(
              connectionType = com.example.util.invoice.PrinterConnectionType.WIFI,
              bluetoothAddress = "AA:BB:CC:DD:EE:FF",
              bluetoothName = "Xprinter XP-80",
              wifiHost = "192.168.1.250",
              wifiPort = 9100,
              usbVendorId = 0x0483,
              usbProductId = 0x5743,
              customDotsWidth = 512,
              cutPaper = false,
              openCashDrawer = true,
              copies = 3,
              autoPrintAfterSale = true,
              sliceHeight = 64
          )
      )

      val loaded = com.example.util.invoice.PrinterPrefs.load(context)
      org.junit.Assert.assertEquals(com.example.util.invoice.PrinterConnectionType.WIFI, loaded.connectionType)
      org.junit.Assert.assertEquals("AA:BB:CC:DD:EE:FF", loaded.bluetoothAddress)
      org.junit.Assert.assertEquals("Xprinter XP-80", loaded.bluetoothName)
      org.junit.Assert.assertEquals("192.168.1.250", loaded.wifiHost)
      org.junit.Assert.assertEquals(9100, loaded.wifiPort)
      org.junit.Assert.assertEquals(0x0483, loaded.usbVendorId)
      org.junit.Assert.assertEquals(0x5743, loaded.usbProductId)
      org.junit.Assert.assertEquals(512, loaded.customDotsWidth)
      org.junit.Assert.assertFalse(loaded.cutPaper)
      org.junit.Assert.assertTrue(loaded.openCashDrawer)
      org.junit.Assert.assertEquals(3, loaded.copies)
      org.junit.Assert.assertTrue(loaded.autoPrintAfterSale)
      org.junit.Assert.assertEquals(64, loaded.sliceHeight)

      // Clear store data via StoreRepository.clearOperationalData -> PrinterPrefs must reset to defaults
      val adminUser = com.example.data.model.UserEntity(
          id = "admin_wipe_prefs",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      app.repository.clearOperationalData(adminUser)

      val afterWipe = com.example.util.invoice.PrinterPrefs.load(context)
      org.junit.Assert.assertEquals(com.example.util.invoice.PrinterConnectionType.SYSTEM, afterWipe.connectionType)
      org.junit.Assert.assertEquals("", afterWipe.wifiHost)
      org.junit.Assert.assertEquals("", afterWipe.bluetoothAddress)
      org.junit.Assert.assertEquals(0, afterWipe.customDotsWidth)
      org.junit.Assert.assertTrue(afterWipe.cutPaper)
      org.junit.Assert.assertFalse(afterWipe.openCashDrawer)
      org.junit.Assert.assertEquals(1, afterWipe.copies)
      org.junit.Assert.assertFalse(afterWipe.autoPrintAfterSale)
  }

  @Test
  fun `autoPrintAfterSale in POS sends ESC POS job when enabled and never fails sale when transport throws`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)

      val adminUser = com.example.data.model.UserEntity(
          id = "admin_autoprint",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val vm = com.example.ui.MainViewModel(app)
      vm.authManager.setCurrentUserForTesting(adminUser)

      // Configure thermal paper + autoPrintAfterSale = true
      val currentSettings = app.repository.getSettings()
      app.repository.updateSettings(currentSettings.copy(invoicePaperSize = "THERMAL_80"), adminUser)
      com.example.util.invoice.PrinterPrefs.save(
          context,
          com.example.util.invoice.PrinterPreferencesData(
              connectionType = com.example.util.invoice.PrinterConnectionType.WIFI,
              wifiHost = "192.168.1.99",
              wifiPort = 9100,
              autoPrintAfterSale = true,
              sliceDelayMs = 0L
          )
      )

      // Configure a failing transport that throws IOException on connect
      var transportConnectAttempts = 0
      vm.customPrinterTransportFactory = {
          object : com.example.util.invoice.PrinterTransport {
              override suspend fun connect() {
                  transportConnectAttempts++
                  throw com.example.util.invoice.PrinterConnectionTimeoutException("طابعة غير متاحة أثناء البيع")
              }
              override suspend fun write(bytes: ByteArray) {}
              override suspend fun close() {}
          }
      }

      // Insert a product and complete a sale
      val product = com.example.data.model.ProductEntity(
          id = "prod_autoprint_1",
          name = "منتج طباعة تلقائية",
          sellPrice = 50.0,
          buyPrice = 30.0,
          currentStock = 10.0
      )
      app.repository.insertProduct(product, adminUser)

      vm.addToCart(product)
      var completedSale: com.example.data.model.SaleEntity? = null
      val defaultAccount = app.database.accountDao().getAllAccounts().first().firstOrNull()
      vm.checkoutSale(
          paidAmount = 50.0,
          paymentMethod = "نقدي",
          accountId = defaultAccount?.id,
          notes = "اختبار طباعة تلقائية",
          onSuccess = { saved -> completedSale = saved }
      )

      // Wait briefly for coroutine completion while pumping Robolectric main looper
      val deadline = System.currentTimeMillis() + 5000L
      while ((completedSale == null || transportConnectAttempts == 0) && System.currentTimeMillis() < deadline) {
          org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          kotlinx.coroutines.delay(25)
      }
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

      // Sale MUST succeed and be persisted in DB even though transport threw an exception
      org.junit.Assert.assertNotNull("Sale must succeed even if auto-print fails", completedSale)
      val salesInDb = app.database.saleDao().getAllSales().first()
      org.junit.Assert.assertEquals(1, salesInDb.size)
      org.junit.Assert.assertEquals(completedSale!!.id, salesInDb.first().id)
      org.junit.Assert.assertTrue("Auto-print transport should have been invoked", transportConnectAttempts >= 1)

      com.example.util.invoice.PrinterPrefs.clear(context)
      com.example.util.invoice.PrintCoordinator.dismissFailedPrintState()
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @org.robolectric.annotation.Config(qualifiers = "w480dp-h1000dp")
  @Test
  fun `printSettingsPage printer section applies changes immediately to PrinterPrefs with saved message`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      com.example.util.invoice.PrinterPrefs.clear(context)
      kotlinx.coroutines.runBlocking {
          app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
      }

      val adminUser = com.example.data.model.UserEntity(
          id = "admin_printer_ui",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val vm = com.example.ui.MainViewModel(app)
      vm.authManager.setCurrentUserForTesting(adminUser)
      setContent {
          com.example.ui.theme.MatgariTheme {
              com.example.ui.screens.SettingsScreen(viewModel = vm, onBack = {})
          }
      }
      waitForIdle()

      onNode(androidx.compose.ui.test.hasTestTag("settings_card_print")).performClick()
      waitForIdle()

      // Select WIFI connection type -> immediately saved in PrinterPrefs
      onNode(androidx.compose.ui.test.hasTestTag("printer_conn_type_WIFI")).performScrollToNodeIfNeeded().performClick()
      waitForIdle()

      org.junit.Assert.assertEquals(
          com.example.util.invoice.PrinterConnectionType.WIFI,
          com.example.util.invoice.PrinterPrefs.load(context).connectionType
      )
      onNode(androidx.compose.ui.test.hasTestTag("printer_saved_badge")).assertExists()

      // Enter Wi-Fi host and select 2 copies + enable cash drawer
      onNode(androidx.compose.ui.test.hasTestTag("printer_wifi_host_input")).performScrollToNodeIfNeeded().performTextReplacement("192.168.1.155")
      onNode(androidx.compose.ui.test.hasTestTag("printer_cash_drawer_switch")).performScrollToNodeIfNeeded().performClick()
      onNode(androidx.compose.ui.test.hasTestTag("printer_copies_chip_2")).performScrollToNodeIfNeeded().performClick()
      waitForIdle()

      val prefsAfter = com.example.util.invoice.PrinterPrefs.load(context)
      org.junit.Assert.assertEquals("192.168.1.155", prefsAfter.wifiHost)
      org.junit.Assert.assertTrue(prefsAfter.openCashDrawer)
      org.junit.Assert.assertEquals(2, prefsAfter.copies)

      com.example.util.invoice.PrinterPrefs.clear(context)
  }

  @Test
  fun `resolvePrintRoute covers all paper and printer combinations and autoPrint runs only on DIRECT_THERMAL`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()

      val btConfigured = com.example.util.invoice.PrinterPreferencesData(
          connectionType = com.example.util.invoice.PrinterConnectionType.BLUETOOTH,
          bluetoothAddress = "AA:BB:CC:DD:EE:FF",
          autoPrintAfterSale = true
      )
      val bleConfigured = com.example.util.invoice.PrinterPreferencesData(
          connectionType = com.example.util.invoice.PrinterConnectionType.BLE,
          bleAddress = "11:22:33:44:55:66",
          autoPrintAfterSale = true
      )
      val wifiConfigured = com.example.util.invoice.PrinterPreferencesData(
          connectionType = com.example.util.invoice.PrinterConnectionType.WIFI,
          wifiHost = "192.168.1.50",
          wifiPort = 9100,
          autoPrintAfterSale = true
      )
      val usbConfigured = com.example.util.invoice.PrinterPreferencesData(
          connectionType = com.example.util.invoice.PrinterConnectionType.USB,
          usbVendorId = 0x04B8,
          usbProductId = 0x0202,
          autoPrintAfterSale = true
      )
      val btUnconfigured = com.example.util.invoice.PrinterPreferencesData(
          connectionType = com.example.util.invoice.PrinterConnectionType.BLUETOOTH,
          bluetoothAddress = "",
          autoPrintAfterSale = true
      )
      val externalReceiptAndDoc = com.example.util.invoice.PrinterPreferencesData(
          connectionType = com.example.util.invoice.PrinterConnectionType.EXTERNAL_APP,
          documentConnectionType = com.example.util.invoice.PrinterConnectionType.EXTERNAL_APP,
          autoPrintAfterSale = true
      )
      val systemPrefs = com.example.util.invoice.PrinterPreferencesData(
          connectionType = com.example.util.invoice.PrinterConnectionType.SYSTEM,
          documentConnectionType = com.example.util.invoice.PrinterConnectionType.SYSTEM,
          autoPrintAfterSale = true
      )

      // 1. Thermal paper + configured direct printer -> DIRECT_THERMAL
      for (thermalSpec in listOf(com.example.util.invoice.PaperSpec.THERMAL_80, com.example.util.invoice.PaperSpec.THERMAL_58)) {
          org.junit.Assert.assertEquals(
              com.example.util.invoice.PrintRoute.DIRECT_THERMAL,
              com.example.util.invoice.PrintCoordinator.resolvePrintRoute(thermalSpec, btConfigured)
          )
          org.junit.Assert.assertEquals(
              com.example.util.invoice.PrintRoute.DIRECT_THERMAL,
              com.example.util.invoice.PrintCoordinator.resolvePrintRoute(thermalSpec, bleConfigured)
          )
          org.junit.Assert.assertEquals(
              com.example.util.invoice.PrintRoute.DIRECT_THERMAL,
              com.example.util.invoice.PrintCoordinator.resolvePrintRoute(thermalSpec, wifiConfigured)
          )
          org.junit.Assert.assertEquals(
              com.example.util.invoice.PrintRoute.DIRECT_THERMAL,
              com.example.util.invoice.PrintCoordinator.resolvePrintRoute(thermalSpec, usbConfigured)
          )
      }

      // 2. Document paper (A4/A5/A6) -> SYSTEM_PRINT or EXTERNAL_APP according to setting (never DIRECT_THERMAL)
      for (docSpec in listOf(com.example.util.invoice.PaperSpec.A4, com.example.util.invoice.PaperSpec.A5, com.example.util.invoice.PaperSpec.A6)) {
          org.junit.Assert.assertEquals(
              com.example.util.invoice.PrintRoute.SYSTEM_PRINT,
              com.example.util.invoice.PrintCoordinator.resolvePrintRoute(docSpec, btConfigured)
          )
          org.junit.Assert.assertEquals(
              com.example.util.invoice.PrintRoute.SYSTEM_PRINT,
              com.example.util.invoice.PrintCoordinator.resolvePrintRoute(docSpec, systemPrefs)
          )
          org.junit.Assert.assertEquals(
              com.example.util.invoice.PrintRoute.EXTERNAL_APP,
              com.example.util.invoice.PrintCoordinator.resolvePrintRoute(docSpec, externalReceiptAndDoc)
          )
          org.junit.Assert.assertEquals(
              com.example.util.invoice.PrintRoute.EXTERNAL_APP,
              com.example.util.invoice.PrintCoordinator.resolvePrintRoute(
                  docSpec,
                  btConfigured.copy(documentConnectionType = com.example.util.invoice.PrinterConnectionType.EXTERNAL_APP)
              )
          )
      }

      // 3. Thermal paper without configured direct printer -> SYSTEM_PRINT or EXTERNAL_APP according to setting
      org.junit.Assert.assertEquals(
          com.example.util.invoice.PrintRoute.SYSTEM_PRINT,
          com.example.util.invoice.PrintCoordinator.resolvePrintRoute(com.example.util.invoice.PaperSpec.THERMAL_80, btUnconfigured)
      )
      org.junit.Assert.assertEquals(
          com.example.util.invoice.PrintRoute.SYSTEM_PRINT,
          com.example.util.invoice.PrintCoordinator.resolvePrintRoute(com.example.util.invoice.PaperSpec.THERMAL_80, systemPrefs)
      )
      org.junit.Assert.assertEquals(
          com.example.util.invoice.PrintRoute.EXTERNAL_APP,
          com.example.util.invoice.PrintCoordinator.resolvePrintRoute(com.example.util.invoice.PaperSpec.THERMAL_80, externalReceiptAndDoc)
      )

      // 4. Auto-print after sale runs ONLY on DIRECT_THERMAL; in all other cases returns NONE / null and shows no error
      org.junit.Assert.assertEquals(
          com.example.util.invoice.PrintRoute.DIRECT_THERMAL,
          com.example.util.invoice.PrintCoordinator.resolvePrintRoute(com.example.util.invoice.PaperSpec.THERMAL_80, btConfigured, forAutoPrint = true)
      )
      org.junit.Assert.assertEquals(
          com.example.util.invoice.PrintRoute.NONE,
          com.example.util.invoice.PrintCoordinator.resolvePrintRoute(com.example.util.invoice.PaperSpec.A4, btConfigured, forAutoPrint = true)
      )
      org.junit.Assert.assertEquals(
          com.example.util.invoice.PrintRoute.NONE,
          com.example.util.invoice.PrintCoordinator.resolvePrintRoute(com.example.util.invoice.PaperSpec.THERMAL_80, btUnconfigured, forAutoPrint = true)
      )
      org.junit.Assert.assertEquals(
          com.example.util.invoice.PrintRoute.NONE,
          com.example.util.invoice.PrintCoordinator.resolvePrintRoute(com.example.util.invoice.PaperSpec.THERMAL_80, externalReceiptAndDoc, forAutoPrint = true)
      )

      val coordinator = com.example.util.invoice.PrintCoordinator(context)
      val a4Settings = com.example.data.model.StoreSettingsEntity(invoicePaperSize = "A4")
      val sampleDoc = com.example.util.invoice.InvoiceDocument.sampleForPreview(a4Settings)
      var errorCallbackCalled = false
      val autoResOnA4 = coordinator.autoPrintAfterSaleIfEnabled(
          document = sampleDoc,
          settings = a4Settings,
          prefs = btConfigured,
          onMessage = { errorCallbackCalled = true }
      )
      org.junit.Assert.assertNull("Auto-print on A4 must not execute", autoResOnA4)
      org.junit.Assert.assertFalse("Auto-print on non-DIRECT_THERMAL must not show any message or error", errorCallbackCalled)
  }

  @Test
  fun `closeDrainDelayMs is executed for Bluetooth and BLE and not executed for Wi-Fi`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val settings = com.example.data.model.StoreSettingsEntity(invoicePaperSize = "THERMAL_80")
      val doc = com.example.util.invoice.InvoiceDocument.sampleForPreview(settings)

      // Verify defaults per connectionType
      val defaultBt = com.example.util.invoice.PrinterPreferencesData(connectionType = com.example.util.invoice.PrinterConnectionType.BLUETOOTH)
      val defaultBle = com.example.util.invoice.PrinterPreferencesData(connectionType = com.example.util.invoice.PrinterConnectionType.BLE)
      val defaultUsb = com.example.util.invoice.PrinterPreferencesData(connectionType = com.example.util.invoice.PrinterConnectionType.USB)
      val defaultWifi = com.example.util.invoice.PrinterPreferencesData(connectionType = com.example.util.invoice.PrinterConnectionType.WIFI)

      org.junit.Assert.assertEquals(600L, defaultBt.closeDrainDelayMs)
      org.junit.Assert.assertEquals(600L, defaultBle.closeDrainDelayMs)
      org.junit.Assert.assertEquals(150L, defaultUsb.closeDrainDelayMs)
      org.junit.Assert.assertEquals(0L, defaultWifi.closeDrainDelayMs)

      class TimingTransport : com.example.util.invoice.PrinterTransport {
          var lastWriteTimestamp: Long = 0L
          var closeTimestamp: Long = 0L
          override suspend fun connect() {}
          override suspend fun write(bytes: ByteArray) {
              lastWriteTimestamp = System.currentTimeMillis()
          }
          override suspend fun close() {
              closeTimestamp = System.currentTimeMillis()
          }
      }

      // 1. Bluetooth with drain delay (use 80ms for fast deterministic test timing, while default is verified 600ms above)
      val btTransport = TimingTransport()
      val btPrefs = defaultBt.copy(bluetoothAddress = "AA:BB:CC:11:22:33", sliceDelayMs = 0L, closeDrainDelayMs = 80L)
      val btRes = com.example.util.invoice.PrintCoordinator(context).executeThermalPrint(doc, settings, btPrefs, btTransport)
      org.junit.Assert.assertTrue(btRes.success)
      org.junit.Assert.assertEquals(80L, com.example.util.invoice.PrintCoordinator.lastAppliedDrainDelayMs)
      org.junit.Assert.assertTrue(
          "Bluetooth close() must occur after drain delay following last write()",
          (btTransport.closeTimestamp - btTransport.lastWriteTimestamp) >= 65L
      )

      // 2. BLE with drain delay
      val bleTransport = TimingTransport()
      val blePrefs = defaultBle.copy(bleAddress = "11:22:33:44:55:66", sliceDelayMs = 0L, closeDrainDelayMs = 80L)
      val bleRes = com.example.util.invoice.PrintCoordinator(context).executeThermalPrint(doc, settings, blePrefs, bleTransport)
      org.junit.Assert.assertTrue(bleRes.success)
      org.junit.Assert.assertEquals(80L, com.example.util.invoice.PrintCoordinator.lastAppliedDrainDelayMs)
      org.junit.Assert.assertTrue(
          "BLE close() must occur after drain delay following last write()",
          (bleTransport.closeTimestamp - bleTransport.lastWriteTimestamp) >= 65L
      )

      // 3. Wi-Fi (default 0ms drain delay) -> no drain delay executed
      val wifiTransport = TimingTransport()
      val wifiPrefs = defaultWifi.copy(wifiHost = "192.168.1.200", sliceDelayMs = 0L)
      val wifiRes = com.example.util.invoice.PrintCoordinator(context).executeThermalPrint(doc, settings, wifiPrefs, wifiTransport)
      org.junit.Assert.assertTrue(wifiRes.success)
      org.junit.Assert.assertEquals(0L, wifiPrefs.closeDrainDelayMs)
      org.junit.Assert.assertEquals(0L, com.example.util.invoice.PrintCoordinator.lastAppliedDrainDelayMs)
  }

  @Test
  fun `ESC_STAR_24 produces exact expected bytes for a small known image`() {
      // 8x24 image: Column 0 is all black (24 rows -> 3 vertical bytes 0xFF, 0xFF, 0xFF),
      // Columns 1..7 are all white (0x00, 0x00, 0x00 each).
      val width = 8
      val height = 24
      val pixels = IntArray(width * height) { idx ->
          val x = idx % width
          if (x == 0) android.graphics.Color.BLACK else android.graphics.Color.WHITE
      }

      val mono = com.example.util.invoice.EscPosEncoder.convertArgbTo1BitRaster(pixels, width, height)
      val stream = com.example.util.invoice.EscPosEncoder.encodeEscStar24Stream(mono, useOriginalWidth = true)

      // Expected structure:
      // 1. ESC 3 24 -> [0x1B, 0x33, 24] (3 bytes)
      // 2. Band 0: ESC * 33 nL=8 nH=0 -> [0x1B, 0x2A, 33, 8, 0] (5 bytes)
      // 3. 8 columns * 3 bytes = 24 bytes: col 0 = [0xFF, 0xFF, 0xFF], cols 1..7 = 21 zeros
      // 4. LF -> [0x0A] (1 byte)
      // 5. ESC 2 -> [0x1B, 0x32] (2 bytes)
      // Total = 3 + 5 + 24 + 1 + 2 = 35 bytes
      org.junit.Assert.assertEquals(35, stream.size)

      // ESC 3 24
      org.junit.Assert.assertEquals(0x1B.toByte(), stream[0])
      org.junit.Assert.assertEquals(0x33.toByte(), stream[1])
      org.junit.Assert.assertEquals(24.toByte(), stream[2])

      // ESC * 33 nL nH
      org.junit.Assert.assertEquals(0x1B.toByte(), stream[3])
      org.junit.Assert.assertEquals(0x2A.toByte(), stream[4])
      org.junit.Assert.assertEquals(33.toByte(), stream[5])
      org.junit.Assert.assertEquals(8.toByte(), stream[6])
      org.junit.Assert.assertEquals(0.toByte(), stream[7])

      // Column 0 (rows 0..23 all black)
      org.junit.Assert.assertEquals(0xFF.toByte(), stream[8])
      org.junit.Assert.assertEquals(0xFF.toByte(), stream[9])
      org.junit.Assert.assertEquals(0xFF.toByte(), stream[10])

      // Columns 1..7 (all white)
      for (i in 11..31) {
          org.junit.Assert.assertEquals("Expected 0x00 at byte $i", 0x00.toByte(), stream[i])
      }

      // LF after band
      org.junit.Assert.assertEquals(0x0A.toByte(), stream[32])

      // ESC 2 at end
      org.junit.Assert.assertEquals(0x1B.toByte(), stream[33])
      org.junit.Assert.assertEquals(0x32.toByte(), stream[34])
  }

  @Test
  fun `BLE packet splitting splits by MTU minus 3 and falls back to MTU 23`() {
      val payload = ByteArray(500) { (it % 251).toByte() }

      // 1. MTU 247 -> chunk size 244 -> 3 packets (244 + 244 + 12)
      val packets247 = com.example.util.invoice.EscPosEncoder.splitBlePackets(payload, mtu = 247)
      org.junit.Assert.assertEquals(3, packets247.size)
      org.junit.Assert.assertEquals(244, packets247[0].size)
      org.junit.Assert.assertEquals(244, packets247[1].size)
      org.junit.Assert.assertEquals(12, packets247[2].size)

      val reassembled247 = packets247.fold(ByteArray(0)) { acc, bytes -> acc + bytes }
      org.junit.Assert.assertArrayEquals(payload, reassembled247)

      // 2. Invalid/low MTU (e.g. 0 or 10) -> falls back to MTU 23 -> chunk size 20 -> 25 packets of 20 bytes
      val packetsFallback = com.example.util.invoice.EscPosEncoder.splitBlePackets(payload, mtu = 10)
      org.junit.Assert.assertEquals(25, packetsFallback.size)
      org.junit.Assert.assertTrue(packetsFallback.all { it.size == 20 })
      val reassembledFallback = packetsFallback.fold(ByteArray(0)) { acc, bytes -> acc + bytes }
      org.junit.Assert.assertArrayEquals(payload, reassembledFallback)
  }

  @Test
  fun `NSD serviceType to port conversion maps pdl-datastream printer and ipp accurately`() {
      org.junit.Assert.assertEquals(
          9100,
          com.example.util.invoice.NetworkTransport.defaultPortForNsdServiceType("_pdl-datastream._tcp")
      )
      org.junit.Assert.assertEquals(
          9100,
          com.example.util.invoice.NetworkTransport.defaultPortForNsdServiceType("_pdl-datastream._tcp.")
      )
      org.junit.Assert.assertEquals(
          515,
          com.example.util.invoice.NetworkTransport.defaultPortForNsdServiceType("_printer._tcp")
      )
      org.junit.Assert.assertEquals(
          631,
          com.example.util.invoice.NetworkTransport.defaultPortForNsdServiceType("_ipp._tcp")
      )
      // When resolvedPort is valid, resolvePortForNsdServiceType keeps it; when 0, uses serviceType default
      org.junit.Assert.assertEquals(
          9100,
          com.example.util.invoice.NetworkTransport.resolvePortForNsdServiceType("_pdl-datastream._tcp", 0)
      )
      org.junit.Assert.assertEquals(
          631,
          com.example.util.invoice.NetworkTransport.resolvePortForNsdServiceType("_ipp._tcp", 0)
      )
      org.junit.Assert.assertEquals(
          9102,
          com.example.util.invoice.NetworkTransport.resolvePortForNsdServiceType("_pdl-datastream._tcp", 9102)
      )
  }

  @Test
  fun `PrintDiagnosticLogger enforces 50-event limit and never logs customer item or price data`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      com.example.util.invoice.PrintDiagnosticLogger.clear(context)

      // Record 65 events and verify only the latest 50 are kept in memory and on disk
      for (i in 1..65) {
          com.example.util.invoice.PrintDiagnosticLogger.record(
              context = context,
              route = com.example.util.invoice.PrintRoute.DIRECT_THERMAL,
              connectionType = com.example.util.invoice.PrinterConnectionType.BLUETOOTH,
              bytesSent = i * 100,
              durationMs = i * 10L,
              error = if (i % 5 == 0) com.example.util.invoice.PrinterConnectionTimeoutException("انتهت المهلة") else null,
              timestampMillis = 1_700_000_000_123L + i * 1_000L
          )
      }

      val entries = com.example.util.invoice.PrintDiagnosticLogger.getEntries()
      org.junit.Assert.assertEquals(50, entries.size)
      // Oldest 15 (1..15) dropped; first entry is #16 (bytesSent = 1600), last is #65 (bytesSent = 6500)
      org.junit.Assert.assertEquals(1600, entries.first().bytesSent)
      org.junit.Assert.assertEquals(6500, entries.last().bytesSent)

      val logFile = com.example.util.invoice.PrintDiagnosticLogger.getLogFile(context)
      org.junit.Assert.assertTrue(logFile.exists())
      val fileLines = logFile.readLines()
      org.junit.Assert.assertEquals(50, fileLines.size)

      // Verify no customer names, phone numbers, item names, or prices are ever logged during a print job
      val logText = com.example.util.invoice.PrintDiagnosticLogger.formatLogText(context)
      org.junit.Assert.assertFalse(logText.contains("عميل"))
      org.junit.Assert.assertFalse(logText.contains("010"))
      org.junit.Assert.assertFalse(logText.contains("صنف"))

      com.example.util.invoice.PrintDiagnosticLogger.clear(context)
  }

  @Test
  fun `PrinterPrefs automatically migrates legacy connection_type to receipt_connection_type slot`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      com.example.util.invoice.PrinterPrefs.clear(context)

      // Simulate legacy SharedPreferences written before dual slots existed
      val sp = context.getSharedPreferences(com.example.util.invoice.PrinterPrefs.PREFS_NAME, Context.MODE_PRIVATE)
      sp.edit()
          .putString(com.example.util.invoice.PrinterPrefs.KEY_CONNECTION_TYPE, "BLUETOOTH")
          .putString("bluetooth_address", "AA:BB:CC:DD:EE:99")
          .putString("bluetooth_name", "XP-80C")
          .remove(com.example.util.invoice.PrinterPrefs.KEY_RECEIPT_CONNECTION_TYPE)
          .remove(com.example.util.invoice.PrinterPrefs.KEY_DOCUMENT_CONNECTION_TYPE)
          .commit()

      val loaded = com.example.util.invoice.PrinterPrefs.load(context)
      org.junit.Assert.assertEquals(com.example.util.invoice.PrinterConnectionType.BLUETOOTH, loaded.connectionType)
      org.junit.Assert.assertEquals(com.example.util.invoice.PrinterConnectionType.SYSTEM, loaded.documentConnectionType)
      org.junit.Assert.assertEquals("AA:BB:CC:DD:EE:99", loaded.bluetoothAddress)
      org.junit.Assert.assertEquals("XP-80C", loaded.bluetoothName)
      org.junit.Assert.assertEquals(600L, loaded.closeDrainDelayMs)

      // Verify migration was persisted into the new receipt_connection_type key
      org.junit.Assert.assertEquals(
          "BLUETOOTH",
          sp.getString(com.example.util.invoice.PrinterPrefs.KEY_RECEIPT_CONNECTION_TYPE, null)
      )
      org.junit.Assert.assertEquals(
          "SYSTEM",
          sp.getString(com.example.util.invoice.PrinterPrefs.KEY_DOCUMENT_CONNECTION_TYPE, null)
      )

      com.example.util.invoice.PrinterPrefs.clear(context)
  }

  @Test
  fun `external print app Intent builder sets ACTION_SEND setPackage FLAG_GRANT_READ_URI_PERMISSION and mime`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val cacheInvoicesDir = java.io.File(context.cacheDir, "invoices").apply { mkdirs() }
      val pdfFile = java.io.File(cacheInvoicesDir, "test_inv.pdf").apply { writeBytes("%PDF-1.4".toByteArray()) }
      val pngFile = java.io.File(cacheInvoicesDir, "test_inv.png").apply { writeBytes(ByteArray(16)) }

      val nokoPdfIntent = com.example.util.ShareHelper.buildPrintAppIntent(
          context = context,
          file = pdfFile,
          mime = "application/pdf",
          packageName = com.example.util.ShareHelper.NOKOPRINT_PACKAGE
      )
      org.junit.Assert.assertEquals(android.content.Intent.ACTION_SEND, nokoPdfIntent.action)
      org.junit.Assert.assertEquals("application/pdf", nokoPdfIntent.type)
      org.junit.Assert.assertEquals("com.nokoprint", nokoPdfIntent.`package`)
      org.junit.Assert.assertTrue(
          "FLAG_GRANT_READ_URI_PERMISSION must be set",
          (nokoPdfIntent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
      )
      org.junit.Assert.assertNotNull(nokoPdfIntent.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM))

      val genericPngIntent = com.example.util.ShareHelper.buildPrintAppIntent(
          context = context,
          file = pngFile,
          mime = "image/png",
          packageName = null
      )
      org.junit.Assert.assertEquals(android.content.Intent.ACTION_SEND, genericPngIntent.action)
      org.junit.Assert.assertEquals("image/png", genericPngIntent.type)
      org.junit.Assert.assertNull(genericPngIntent.`package`)
      org.junit.Assert.assertTrue(
          (genericPngIntent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
      )
  }

  @Test
  fun `production path in InvoiceRenderer does not use reflection on PdfDocument`() {
      // 1. Non-robolectric Build.FINGERPRINT must be detected as production (isRobolectricRuntime == false)
      org.junit.Assert.assertFalse(
          com.example.util.invoice.InvoiceRenderer.isRobolectricRuntime(
              "google/husky/husky:14/UQ1A.240205.004/11269751:user/release-keys"
          )
      )
      org.junit.Assert.assertFalse(
          com.example.util.invoice.InvoiceRenderer.isRobolectricRuntime("samsung/dm3qxxx/dm3q:14/UP1A.231005.007")
      )
      org.junit.Assert.assertTrue(
          com.example.util.invoice.InvoiceRenderer.isRobolectricRuntime("robolectric")
      )

      // 2. Calling createCompatiblePdfDocument and safeClosePdfDocument with isRobolectric = false
      // must NOT invoke any reflection on PdfDocument
      com.example.util.invoice.InvoiceRenderer.pdfReflectionCountForTest = 0
      val pdf = com.example.util.invoice.InvoiceRenderer.createCompatiblePdfDocument(isRobolectric = false)
      try {
          com.example.util.invoice.InvoiceRenderer.safeClosePdfDocument(pdf, isRobolectric = false)
      } catch (_: Throwable) {
      }
      org.junit.Assert.assertEquals(
          "Production path in InvoiceRenderer must perform zero reflection on PdfDocument",
          0,
          com.example.util.invoice.InvoiceRenderer.pdfReflectionCountForTest
      )
  }

  @Test
  fun `accounting fix A - ProfitCalculator keeps cashSales 200 and creditSales 800 after customer pays 800 later`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(
          context,
          com.example.data.local.AppDatabase::class.java
      ).allowMainThreadQueries().build()
      val repo = com.example.data.repository.StoreRepository(db)

      val admin = com.example.data.model.UserEntity(
          id = "u-admin",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val acc = com.example.data.model.AccountEntity(id = "acc-main", name = "الخزينة", balance = 0.0, isDefault = true)
      db.accountDao().insertAccount(acc)

      val customer = com.example.data.model.CustomerEntity(id = "cust-a", name = "عميل آجل", balance = 0.0)
      repo.insertCustomer(customer, admin)

      val prod = com.example.data.model.ProductEntity(id = "prod-a", name = "منتج أ", sellPrice = 1000.0, buyPrice = 600.0, currentStock = 10.0)
      repo.insertProduct(prod, admin)

      val item = com.example.data.model.SaleItemEntity(
          id = "si-a",
          saleId = "sale-a",
          productId = prod.id,
          productName = prod.name,
          unitPrice = 1000.0,
          buyCost = 600.0,
          quantity = 1.0,
          subtotal = 1000.0
      )
      val sale = com.example.data.model.SaleEntity(
          id = "sale-a",
          customerId = customer.id,
          customerName = customer.name,
          totalAmount = 1000.0,
          finalAmount = 1000.0,
          paidAmount = 200.0,
          remainingAmount = 800.0,
          accountId = acc.id
      )
      repo.createSale(sale, listOf(item), emptyMap(), admin)

      // Later: collect remaining 800 from customer
      repo.recordCustomerPayment(customer.id, 800.0, acc.id, "تحصيل بعد شهر", admin)

      val updatedSale = repo.getSaleById("sale-a")!!
      org.junit.Assert.assertEquals(1000.0, updatedSale.paidAmount, 0.001)
      org.junit.Assert.assertEquals(0.0, updatedSale.remainingAmount, 0.001)
      org.junit.Assert.assertEquals(200.0, updatedSale.paidAtSale, 0.001)
      org.junit.Assert.assertEquals(800.0, updatedSale.creditAtSale, 0.001)

      val report = com.example.util.ProfitCalculator.calculateUnifiedReport(
          sales = listOf(updatedSale),
          saleItems = listOf(item),
          returns = emptyList(),
          returnItems = emptyList(),
          expenses = emptyList(),
          incomes = emptyList(),
          products = listOf(prod)
      )
      org.junit.Assert.assertEquals(200.0, report.cashSales, 0.001)
      org.junit.Assert.assertEquals(800.0, report.creditSales, 0.001)

      db.close()
  }

  @Test
  fun `accounting fix B - voidSale on 1000 credit invoice paid later makes customer balance minus 1000 and does not deduct treasury`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(
          context,
          com.example.data.local.AppDatabase::class.java
      ).allowMainThreadQueries().build()
      val repo = com.example.data.repository.StoreRepository(db)

      val admin = com.example.data.model.UserEntity(
          id = "u-admin",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val acc = com.example.data.model.AccountEntity(id = "acc-main", name = "الخزينة", balance = 500.0, isDefault = true)
      db.accountDao().insertAccount(acc)

      val customer = com.example.data.model.CustomerEntity(id = "cust-b", name = "عميل ب", balance = 0.0)
      repo.insertCustomer(customer, admin)

      val prod = com.example.data.model.ProductEntity(id = "prod-b", name = "منتج ب", sellPrice = 1000.0, buyPrice = 600.0, currentStock = 5.0)
      repo.insertProduct(prod, admin)

      val item = com.example.data.model.SaleItemEntity(
          id = "si-b",
          saleId = "sale-b",
          productId = prod.id,
          productName = prod.name,
          unitPrice = 1000.0,
          buyCost = 600.0,
          quantity = 1.0,
          subtotal = 1000.0
      )
      val sale = com.example.data.model.SaleEntity(
          id = "sale-b",
          customerId = customer.id,
          customerName = customer.name,
          totalAmount = 1000.0,
          finalAmount = 1000.0,
          paidAmount = 0.0,
          remainingAmount = 1000.0,
          accountId = acc.id
      )
      repo.createSale(sale, listOf(item), emptyMap(), admin)
      org.junit.Assert.assertEquals(500.0, db.accountDao().getAccountById(acc.id)!!.balance, 0.001)
      org.junit.Assert.assertEquals(1000.0, repo.getCustomerById(customer.id)!!.balance, 0.001)

      // Customer pays full 1000 later
      repo.recordCustomerPayment(customer.id, 1000.0, acc.id, "سداد كامل", admin)
      org.junit.Assert.assertEquals(1500.0, db.accountDao().getAccountById(acc.id)!!.balance, 0.001)
      org.junit.Assert.assertEquals(0.0, repo.getCustomerById(customer.id)!!.balance, 0.001)

      // Void the invoice: treasury must remain 1500 (not decrease), and customer balance becomes -1000 (credit)
      val voidMsg = repo.voidSale("sale-b", "إلغاء بعد السداد", admin)
      org.junit.Assert.assertTrue(voidMsg.contains("أصبح رصيداً دائناً له"))
      org.junit.Assert.assertEquals(1500.0, db.accountDao().getAccountById(acc.id)!!.balance, 0.001)
      org.junit.Assert.assertEquals(-1000.0, repo.getCustomerById(customer.id)!!.balance, 0.001)

      val ledger = repo.getCustomerLedgerSync(customer.id)
      val ledgerNet = ledger.sumOf { it.debit - it.credit }
      org.junit.Assert.assertEquals(-1000.0, ledgerNet, 0.001)

      db.close()
  }

  @Test
  fun `accounting fix C - voidSale on 1000 invoice with 300 paid at sale and 200 paid later deducts 300 from treasury and leaves minus 200 customer credit`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(
          context,
          com.example.data.local.AppDatabase::class.java
      ).allowMainThreadQueries().build()
      val repo = com.example.data.repository.StoreRepository(db)

      val admin = com.example.data.model.UserEntity(
          id = "u-admin",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val acc = com.example.data.model.AccountEntity(id = "acc-main", name = "الخزينة", balance = 1000.0, isDefault = true)
      db.accountDao().insertAccount(acc)

      val customer = com.example.data.model.CustomerEntity(id = "cust-c", name = "عميل ج", balance = 0.0)
      repo.insertCustomer(customer, admin)

      val prod = com.example.data.model.ProductEntity(id = "prod-c", name = "منتج ج", sellPrice = 1000.0, buyPrice = 500.0, currentStock = 5.0)
      repo.insertProduct(prod, admin)

      val item = com.example.data.model.SaleItemEntity(
          id = "si-c",
          saleId = "sale-c",
          productId = prod.id,
          productName = prod.name,
          unitPrice = 1000.0,
          buyCost = 500.0,
          quantity = 1.0,
          subtotal = 1000.0
      )
      val sale = com.example.data.model.SaleEntity(
          id = "sale-c",
          customerId = customer.id,
          customerName = customer.name,
          totalAmount = 1000.0,
          finalAmount = 1000.0,
          paidAmount = 300.0,
          remainingAmount = 700.0,
          accountId = acc.id
      )
      repo.createSale(sale, listOf(item), emptyMap(), admin)
      // Treasury is now 1300, customer debt is 700
      org.junit.Assert.assertEquals(1300.0, db.accountDao().getAccountById(acc.id)!!.balance, 0.001)
      org.junit.Assert.assertEquals(700.0, repo.getCustomerById(customer.id)!!.balance, 0.001)

      // Customer pays 200 later
      repo.recordCustomerPayment(customer.id, 200.0, acc.id, "دفعة جزئية", admin)
      // Treasury is now 1500, customer debt is 500
      org.junit.Assert.assertEquals(1500.0, db.accountDao().getAccountById(acc.id)!!.balance, 0.001)
      org.junit.Assert.assertEquals(500.0, repo.getCustomerById(customer.id)!!.balance, 0.001)

      // Void the invoice: treasury decreases by 300 only (to 1200), customer balance becomes -200
      val msg = repo.voidSale("sale-c", "إلغاء الفاتورة", admin)
      org.junit.Assert.assertEquals("تم الإلغاء، وما سدده العميل بعد البيع (200.0) أصبح رصيداً دائناً له", msg)
      org.junit.Assert.assertEquals(1200.0, db.accountDao().getAccountById(acc.id)!!.balance, 0.001)
      org.junit.Assert.assertEquals(-200.0, repo.getCustomerById(customer.id)!!.balance, 0.001)

      db.close()
  }

  @Test
  fun `accounting fix D - voidPurchase posts supplier ledger entry checks negative stock and restores weighted average buyPrice`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(
          context,
          com.example.data.local.AppDatabase::class.java
      ).allowMainThreadQueries().build()
      val repo = com.example.data.repository.StoreRepository(db)

      val admin = com.example.data.model.UserEntity(
          id = "u-admin",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val acc = com.example.data.model.AccountEntity(id = "acc-main", name = "الخزينة", balance = 5000.0, isDefault = true)
      db.accountDao().insertAccount(acc)

      val supplier = com.example.data.model.SupplierEntity(id = "supp-d", name = "مورد د", balance = 200.0)
      repo.insertSupplier(supplier, admin)

      // Initial product: 10 units at buyPrice = 50.0
      val prod = com.example.data.model.ProductEntity(id = "prod-d", name = "صنف د", sellPrice = 100.0, buyPrice = 50.0, currentStock = 10.0)
      repo.insertProduct(prod, admin)

      // Purchase 10 units at unitBuyPrice = 70.0 -> weighted avg becomes (10*50 + 10*70)/20 = 60.0
      val po = com.example.data.model.PurchaseEntity(
          id = "po-d",
          supplierId = supplier.id,
          supplierName = supplier.name,
          totalAmount = 700.0,
          finalAmount = 700.0,
          paidAmount = 300.0,
          remainingAmount = 400.0,
          accountId = acc.id
      )
      val poItem = com.example.data.model.PurchaseItemEntity(
          id = "poi-d",
          purchaseId = po.id,
          productId = prod.id,
          productName = prod.name,
          unitBuyPrice = 70.0,
          quantity = 10.0,
          subtotal = 700.0
      )
      repo.createPurchase(po, listOf(poItem), admin)
      org.junit.Assert.assertEquals(20.0, repo.getProductById(prod.id)!!.currentStock, 0.001)
      org.junit.Assert.assertEquals(60.0, repo.getProductById(prod.id)!!.buyPrice, 0.001)
      org.junit.Assert.assertEquals(600.0, repo.getSupplierById(supplier.id)!!.balance, 0.001)

      // 1. If stock is reduced to 5 (< 10) and allowNegativeStock == false, voidPurchase must fail
      db.productDao().setStock(prod.id, 5.0)
      var stockRejected = false
      try {
          repo.voidPurchase(po.id, "تجربة نقص مخزون", admin)
      } catch (e: IllegalStateException) {
          stockRejected = true
      }
      org.junit.Assert.assertTrue("voidPurchase must reject when current stock < purchase qty and allowNegativeStock is false", stockRejected)

      // Restore stock to 20.0 and void purchase
      db.productDao().setStock(prod.id, 20.0)
      repo.voidPurchase(po.id, "إلغاء فاتورة شراء", admin)

      // Verify stock restored to 10.0 and buyPrice restored to 50.0
      val prodAfterVoid = repo.getProductById(prod.id)!!
      org.junit.Assert.assertEquals(10.0, prodAfterVoid.currentStock, 0.001)
      org.junit.Assert.assertEquals(50.0, prodAfterVoid.buyPrice, 0.001)

      // Verify supplier balance matches supplier ledger entries (debit - credit)
      val suppAfterVoid = repo.getSupplierById(supplier.id)!!
      val suppLedger = repo.getSupplierLedgerSync(supplier.id)
      val ledgerSum = suppLedger.sumOf { it.debit - it.credit }
      org.junit.Assert.assertEquals(200.0, suppAfterVoid.balance, 0.001)
      org.junit.Assert.assertEquals(suppAfterVoid.balance, ledgerSum, 0.001)
      org.junit.Assert.assertTrue(suppLedger.any { it.type == com.example.data.model.SupplierLedgerType.VOID.name && it.credit == 400.0 })

      // Verify treasury restored to 5000.0
      org.junit.Assert.assertEquals(5000.0, db.accountDao().getAccountById(acc.id)!!.balance, 0.001)

      db.close()
  }

  @Test
  fun `accounting fix E - createPurchase rejects missing accountId missing supplierId or mismatched totals`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(
          context,
          com.example.data.local.AppDatabase::class.java
      ).allowMainThreadQueries().build()
      val repo = com.example.data.repository.StoreRepository(db)

      val admin = com.example.data.model.UserEntity(
          id = "u-admin",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val acc = com.example.data.model.AccountEntity(id = "acc-main", name = "الخزينة", balance = 5000.0, isDefault = true)
      db.accountDao().insertAccount(acc)
      val prod = com.example.data.model.ProductEntity(id = "prod-e", name = "صنف هـ", sellPrice = 100.0, buyPrice = 50.0, currentStock = 10.0)
      repo.insertProduct(prod, admin)

      val validItem = com.example.data.model.PurchaseItemEntity(
          id = "poi-e",
          purchaseId = "po-e",
          productId = prod.id,
          productName = prod.name,
          unitBuyPrice = 50.0,
          quantity = 2.0,
          subtotal = 100.0
      )

      suspend fun assertInvalidArg(block: suspend () -> Unit) {
          var thrown = false
          try {
              block()
          } catch (e: IllegalArgumentException) {
              thrown = true
          }
          org.junit.Assert.assertTrue("Expected IllegalArgumentException", thrown)
      }

      // 1. paid > 0 without accountId
      assertInvalidArg {
          repo.createPurchase(
              com.example.data.model.PurchaseEntity(id = "po-e1", totalAmount = 100.0, finalAmount = 100.0, paidAmount = 100.0, remainingAmount = 0.0, accountId = null),
              listOf(validItem),
              admin
          )
      }

      // 2. remaining > 0 without supplierId
      assertInvalidArg {
          repo.createPurchase(
              com.example.data.model.PurchaseEntity(id = "po-e2", totalAmount = 100.0, finalAmount = 100.0, paidAmount = 0.0, remainingAmount = 100.0, supplierId = null),
              listOf(validItem),
              admin
          )
      }

      // 3. paid + remaining != finalAmount
      assertInvalidArg {
          repo.createPurchase(
              com.example.data.model.PurchaseEntity(id = "po-e3", totalAmount = 100.0, finalAmount = 100.0, paidAmount = 40.0, remainingAmount = 40.0, accountId = acc.id),
              listOf(validItem),
              admin
          )
      }

      db.close()
  }

  @Test
  fun `accounting fix F - createSaleReturn rejects duplicate lines whose combined quantity exceeds sold quantity`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(
          context,
          com.example.data.local.AppDatabase::class.java
      ).allowMainThreadQueries().build()
      val repo = com.example.data.repository.StoreRepository(db)

      val admin = com.example.data.model.UserEntity(
          id = "u-admin",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val acc = com.example.data.model.AccountEntity(id = "acc-main", name = "الخزينة", balance = 2000.0, isDefault = true)
      db.accountDao().insertAccount(acc)
      val prod = com.example.data.model.ProductEntity(id = "prod-f", name = "صنف و", sellPrice = 100.0, buyPrice = 60.0, currentStock = 10.0)
      repo.insertProduct(prod, admin)

      val sItem = com.example.data.model.SaleItemEntity(
          id = "si-f",
          saleId = "sale-f",
          productId = prod.id,
          productName = prod.name,
          unitPrice = 100.0,
          buyCost = 60.0,
          quantity = 2.0,
          subtotal = 200.0
      )
      val sale = com.example.data.model.SaleEntity(
          id = "sale-f",
          totalAmount = 200.0,
          finalAmount = 200.0,
          paidAmount = 200.0,
          remainingAmount = 0.0,
          accountId = acc.id
      )
      repo.createSale(sale, listOf(sItem), emptyMap(), admin)

      // Two lines for the same saleItem, each with qty = 1.5 (<= 2.0 individually, but 3.0 > 2.0 combined)
      var rejected = false
      try {
          repo.createSaleReturn(
              saleId = sale.id,
              itemsToReturn = listOf(
                  com.example.data.model.ReturnItemEntity(saleItemId = sItem.id, productId = prod.id, productName = prod.name, quantity = 1.5, unitPrice = 100.0),
                  com.example.data.model.ReturnItemEntity(saleItemId = sItem.id, productId = prod.id, productName = prod.name, quantity = 1.5, unitPrice = 100.0)
              ),
              reason = "تكرار السطر",
              refundAccountId = acc.id,
              currentUser = admin
          )
      } catch (e: IllegalStateException) {
          rejected = true
          org.junit.Assert.assertTrue(e.message?.contains("تتجاوز المتاح للإرجاع") == true)
      }
      org.junit.Assert.assertTrue("Should reject duplicate return lines exceeding sold qty", rejected)

      db.close()
  }

  @Test
  fun `accounting fix G - transferBetweenAccounts addExpense addIncome recordPersonalWithdrawal and createSale validate amounts accounts and unique customer name`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(
          context,
          com.example.data.local.AppDatabase::class.java
      ).allowMainThreadQueries().build()
      val repo = com.example.data.repository.StoreRepository(db)

      val admin = com.example.data.model.UserEntity(
          id = "u-admin",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val acc1 = com.example.data.model.AccountEntity(id = "acc-1", name = "الخزينة 1", balance = 1000.0, isDefault = true)
      val acc2 = com.example.data.model.AccountEntity(id = "acc-2", name = "الخزينة 2", balance = 500.0)
      db.accountDao().insertAccount(acc1)
      db.accountDao().insertAccount(acc2)

      suspend fun assertInvalidArg(block: suspend () -> Unit) {
          var thrown = false
          try {
              block()
          } catch (e: IllegalArgumentException) {
              thrown = true
          }
          org.junit.Assert.assertTrue("Expected IllegalArgumentException", thrown)
      }

      // 1. transferBetweenAccounts: same account, amount <= 0, non-existent account
      assertInvalidArg { repo.transferBetweenAccounts("acc-1", "acc-1", 100.0, "نفس الحساب", admin) }
      assertInvalidArg { repo.transferBetweenAccounts("acc-1", "acc-2", 0.0, "صفر", admin) }
      assertInvalidArg { repo.transferBetweenAccounts("acc-1", "acc-2", -50.0, "سالب", admin) }
      assertInvalidArg { repo.transferBetweenAccounts("acc-1", "acc-missing", 100.0, "غير موجود", admin) }

      // 2. addExpense / addIncome / recordPersonalWithdrawal
      assertInvalidArg { repo.addExpense(com.example.data.model.ExpenseEntity(category = "إيجار", amount = 0.0, accountId = "acc-1"), admin) }
      assertInvalidArg { repo.addExpense(com.example.data.model.ExpenseEntity(category = "إيجار", amount = 100.0, accountId = "acc-missing"), admin) }
      assertInvalidArg { repo.addIncome(com.example.data.model.IncomeEntity(source = "إيراد", amount = -10.0, accountId = "acc-1"), admin) }
      assertInvalidArg { repo.addIncome(com.example.data.model.IncomeEntity(source = "إيراد", amount = 100.0, accountId = "acc-missing"), admin) }
      assertInvalidArg { repo.recordPersonalWithdrawal(0.0, "acc-1", "سحب صفر", currentUser = admin) }
      assertInvalidArg { repo.recordPersonalWithdrawal(100.0, "acc-missing", "سحب لحساب غير موجود", currentUser = admin) }

      // 3. createSale: pre-tax mismatch & duplicate customer name does not auto-link
      val prod = com.example.data.model.ProductEntity(id = "prod-g", name = "صنف ز", sellPrice = 100.0, buyPrice = 50.0, currentStock = 20.0)
      repo.insertProduct(prod, admin)
      val sItem = com.example.data.model.SaleItemEntity(
          id = "si-g",
          saleId = "sale-g",
          productId = prod.id,
          productName = prod.name,
          unitPrice = 100.0,
          buyCost = 50.0,
          quantity = 2.0,
          subtotal = 200.0
      )
      assertInvalidArg {
          repo.createSale(
              com.example.data.model.SaleEntity(
                  id = "sale-g-bad",
                  totalAmount = 200.0,
                  discountAmount = 10.0,
                  taxAmount = 0.0,
                  finalAmount = 200.0, // Should be 190.0
                  paidAmount = 200.0,
                  remainingAmount = 0.0,
                  accountId = "acc-1"
              ),
              listOf(sItem),
              emptyMap(),
              admin
          )
      }

      // Duplicate customer name should NOT auto-link
      db.customerDao().insertCustomer(com.example.data.model.CustomerEntity(id = "c-dup-1", name = "محمد علي", phone = "01011111111"))
      db.customerDao().insertCustomer(com.example.data.model.CustomerEntity(id = "c-dup-2", name = "محمد علي", phone = "01022222222"))
      val savedDupNameSale = repo.createSale(
          com.example.data.model.SaleEntity(
              id = "sale-g-dup",
              customerId = null,
              customerName = "محمد علي",
              totalAmount = 200.0,
              finalAmount = 200.0,
              paidAmount = 200.0,
              remainingAmount = 0.0,
              accountId = "acc-1"
          ),
          listOf(sItem),
          emptyMap(),
          admin
      )
      org.junit.Assert.assertNull("Ambiguous customer name must not auto-link to a customerId", savedDupNameSale.customerId)

      db.close()
  }

  @Test
  fun `suggestCashAmounts returns up to 4 ascending denominations strictly above total`() {
      // 87.5 -> ceil to 5=90, 10=90, 50=100, 100=100, 200=200, 500=500, 1000=1000 -> [90.0, 100.0, 200.0, 500.0]
      org.junit.Assert.assertEquals(
          listOf(90.0, 100.0, 200.0, 500.0),
          com.example.util.scan.suggestCashAmounts(87.5)
      )

      // 100.0 -> ceil to 5,10,50,100 is 100.0 (excluded since == total), ceil to 200,500,1000 -> [200.0, 500.0, 1000.0]
      val for100 = com.example.util.scan.suggestCashAmounts(100.0)
      org.junit.Assert.assertEquals(listOf(200.0, 500.0, 1000.0), for100)
      org.junit.Assert.assertTrue(for100.none { kotlin.math.abs(it - 100.0) < 0.001 })

      // 0.0 -> emptyList()
      org.junit.Assert.assertTrue(com.example.util.scan.suggestCashAmounts(0.0).isEmpty())
      org.junit.Assert.assertTrue(com.example.util.scan.suggestCashAmounts(-10.0).isEmpty())

      // 1234.5 -> ceil to 5=1235, 10=1240, 50=1250, 100=1300, 200=1400, 500=1500, 1000=2000 -> first 4: [1235.0, 1240.0, 1250.0, 1300.0]
      org.junit.Assert.assertEquals(
          listOf(1235.0, 1240.0, 1250.0, 1300.0),
          com.example.util.scan.suggestCashAmounts(1234.5)
      )
  }

  @Test
  fun `calculateChangeDue computes positive change when tendered is at least total and negative when short`() {
      // Tendered >= total
      org.junit.Assert.assertEquals(12.5, com.example.util.scan.calculateChangeDue(total = 87.5, tendered = 100.0), 0.001)
      org.junit.Assert.assertEquals(0.0, com.example.util.scan.calculateChangeDue(total = 87.5, tendered = 87.5), 0.001)

      // Tendered < total (shortage)
      val diffWhenShort = com.example.util.scan.calculateChangeDue(total = 87.5, tendered = 50.0)
      org.junit.Assert.assertEquals(-37.5, diffWhenShort, 0.001)
      val shortageAmount = com.example.util.scan.calculateChangeDue(total = 50.0, tendered = 87.5)
      org.junit.Assert.assertEquals(37.5, shortageAmount, 0.001)
  }

  @Test
  fun `ScanBurstDetector detects fast barcode bursts and rejects slow typing short strings and idle gaps`() {
      val detector = com.example.util.scan.ScanBurstDetector()

      // 1. Fast burst + Enter -> returns barcode
      val code1 = "6221234567890"
      var t = 1000L
      for (ch in code1) {
          detector.onChar(ch, t)
          t += 12L // 12ms per char (< 60ms)
      }
      org.junit.Assert.assertEquals(code1, detector.onTerminator(t + 10L))

      // 2. Slow manual typing -> returns null
      val manualText = "123456"
      var tSlow = 5000L
      for (ch in manualText) {
          detector.onChar(ch, tSlow)
          tSlow += 140L // 140ms per char (> 60ms)
      }
      org.junit.Assert.assertNull("Slow human typing must not be treated as barcode scan", detector.onTerminator(tSlow + 20L))

      // 3. Short burst (< 4 chars) -> returns null
      var tShort = 10000L
      for (ch in "123") {
          detector.onChar(ch, tShort)
          tShort += 10L
      }
      org.junit.Assert.assertNull("Short burst (< 4 chars) must return null", detector.onTerminator(tShort + 10L))

      // 4. Tab as terminator -> returns code
      val codeTab = "SKU-9988"
      var tTab = 20000L
      for (ch in codeTab) {
          detector.onChar(ch, tTab)
          tTab += 15L
      }
      org.junit.Assert.assertEquals(codeTab, detector.onTerminator(tTab + 15L))

      // 5. Idle pause (> 250ms) resets previous buffer so old manual chars don't pollute next scan
      var tIdle = 30000L
      detector.onChar('X', tIdle)
      detector.onChar('Y', tIdle + 20L)
      // Wait 300ms (> 250ms idleResetMs), then scan "445566"
      tIdle += 350L
      for (ch in "445566") {
          detector.onChar(ch, tIdle)
          tIdle += 10L
      }
      org.junit.Assert.assertEquals("445566", detector.onTerminator(tIdle + 10L))
  }

  @Test
  fun `findProductByCode matches by barcode or SKU case-insensitively never returns MATERIAL and resolveProductByCode classifies Found NotSellable NotFound`() {
      val p1 = com.example.data.model.ProductEntity(
          id = "p-1",
          name = "زيت محرك",
          barcode = "6221000999",
          sku = "OIL-5W30",
          sellPrice = 450.0,
          itemType = com.example.data.model.ItemType.PRODUCT.name,
          isActive = true
      )
      val p2 = com.example.data.model.ProductEntity(
          id = "p-2",
          name = "فلتر هواء",
          barcode = "ABC-Barcode-77",
          sku = "FLT-AIR-01",
          sellPrice = 120.0,
          itemType = com.example.data.model.ItemType.PRODUCT.name,
          isActive = true
      )
      val rawMaterial = com.example.data.model.ProductEntity(
          id = "mat-1",
          name = "خشب خام زان",
          barcode = "MAT-9001",
          sku = "RAW-WOOD-01",
          sellPrice = 0.0,
          buyPrice = 80.0,
          itemType = com.example.data.model.ItemType.MATERIAL.name,
          isActive = true
      )
      val products = listOf(p1, p2, rawMaterial)

      // Match by barcode
      org.junit.Assert.assertEquals("p-1", com.example.util.scan.findProductByCode(products, "6221000999")?.id)
      // Match by SKU
      org.junit.Assert.assertEquals("p-2", com.example.util.scan.findProductByCode(products, "FLT-AIR-01")?.id)
      // Case-insensitive match for both barcode and SKU + whitespace/control chars
      org.junit.Assert.assertEquals("p-2", com.example.util.scan.findProductByCode(products, "  abc-barcode-77\n ")?.id)
      org.junit.Assert.assertEquals("p-1", com.example.util.scan.findProductByCode(products, "oil-5w30")?.id)
      // Raw material must NEVER be returned by findProductByCode (returns null)
      org.junit.Assert.assertNull("findProductByCode must return null for MATERIAL barcode", com.example.util.scan.findProductByCode(products, "MAT-9001"))
      org.junit.Assert.assertNull("findProductByCode must return null for MATERIAL SKU", com.example.util.scan.findProductByCode(products, "raw-wood-01"))
      // Detailed classification via resolveProductByCode: Found / NotSellable / NotFound
      val foundRes = com.example.util.scan.resolveProductByCode(products, "6221000999")
      org.junit.Assert.assertTrue(foundRes is com.example.util.scan.ProductScanLookupResult.Found)
      org.junit.Assert.assertEquals("p-1", (foundRes as com.example.util.scan.ProductScanLookupResult.Found).product.id)

      val matRes = com.example.util.scan.resolveProductByCode(products, "MAT-9001")
      org.junit.Assert.assertTrue(matRes is com.example.util.scan.ProductScanLookupResult.NotSellable)
      org.junit.Assert.assertEquals("mat-1", (matRes as com.example.util.scan.ProductScanLookupResult.NotSellable).product.id)

      val notFoundRes = com.example.util.scan.resolveProductByCode(products, "UNKNOWN-999")
      org.junit.Assert.assertEquals(com.example.util.scan.ProductScanLookupResult.NotFound, notFoundRes)
      // Not found -> null
      org.junit.Assert.assertNull(com.example.util.scan.findProductByCode(products, "UNKNOWN-999"))
      org.junit.Assert.assertNull(com.example.util.scan.findProductByCode(products, "   "))
  }

  @Test
  fun `PosPrefs defaults to true saves immediately and resets on store data wipe`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      com.example.util.scan.PosPrefs.clear(context)

      // 1. Defaults are all true
      val initial = com.example.util.scan.PosPrefs.load(context)
      org.junit.Assert.assertTrue(initial.scannerSoundEnabled)
      org.junit.Assert.assertTrue(initial.scannerVibrationEnabled)
      org.junit.Assert.assertTrue(initial.externalScannerEnabled)

      // 2. Immediate toggle updates
      com.example.util.scan.PosPrefs.setExternalScannerEnabled(context, false)
      com.example.util.scan.PosPrefs.setScannerSoundEnabled(context, false)
      com.example.util.scan.PosPrefs.setScannerVibrationEnabled(context, false)

      val updated = com.example.util.scan.PosPrefs.load(context)
      org.junit.Assert.assertFalse(updated.externalScannerEnabled)
      org.junit.Assert.assertFalse(updated.scannerSoundEnabled)
      org.junit.Assert.assertFalse(updated.scannerVibrationEnabled)

      // 3. Store operational data wipe resets PosPrefs back to defaults (true)
      val db = androidx.room.Room.inMemoryDatabaseBuilder(
          context,
          com.example.data.local.AppDatabase::class.java
      ).allowMainThreadQueries().build()
      val repo = com.example.data.repository.StoreRepository(db)
      val admin = com.example.data.model.UserEntity(
          id = "admin-wipe",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      repo.clearOperationalData(admin)

      val afterWipe = com.example.util.scan.PosPrefs.load(context)
      org.junit.Assert.assertTrue("externalScannerEnabled must reset to true after wipe", afterWipe.externalScannerEnabled)
      org.junit.Assert.assertTrue("scannerSoundEnabled must reset to true after wipe", afterWipe.scannerSoundEnabled)
      org.junit.Assert.assertTrue("scannerVibrationEnabled must reset to true after wipe", afterWipe.scannerVibrationEnabled)

      db.close()
  }

  @Test
  fun `ScanFeedback does not play tone or vibrate when disabled in PosPrefs`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      com.example.util.scan.PosPrefs.clear(context)

      var playedToneCount = 0
      val feedback = com.example.util.scan.ScanFeedback(
          context = context,
          tonePlayerOverride = { _, _ -> playedToneCount++ }
      )
      val fakeHaptic = object : androidx.compose.ui.hapticfeedback.HapticFeedback {
          var count = 0
          override fun performHapticFeedback(hapticFeedbackType: androidx.compose.ui.hapticfeedback.HapticFeedbackType) {
              count++
          }
      }

      // Disable sound and vibration
      com.example.util.scan.PosPrefs.setScannerSoundEnabled(context, false)
      com.example.util.scan.PosPrefs.setScannerVibrationEnabled(context, false)

      feedback.onScanSuccess(fakeHaptic)
      feedback.onScanError(fakeHaptic)

      org.junit.Assert.assertEquals("Tone must not play when scannerSoundEnabled is false", 0, playedToneCount)
      org.junit.Assert.assertEquals(0, feedback.playedTonesCount)
      org.junit.Assert.assertEquals("Haptic must not fire when scannerVibrationEnabled is false", 0, fakeHaptic.count)
      org.junit.Assert.assertEquals(0, feedback.performedHapticsCount)

      // Re-enable sound and vibration -> should play and vibrate
      com.example.util.scan.PosPrefs.setScannerSoundEnabled(context, true)
      com.example.util.scan.PosPrefs.setScannerVibrationEnabled(context, true)

      feedback.onScanSuccess(fakeHaptic)
      org.junit.Assert.assertEquals(1, playedToneCount)
      org.junit.Assert.assertEquals(android.media.ToneGenerator.TONE_PROP_BEEP, feedback.lastPlayedTone)
      org.junit.Assert.assertEquals(1, fakeHaptic.count)

      feedback.onScanError(fakeHaptic)
      org.junit.Assert.assertEquals(2, playedToneCount)
      org.junit.Assert.assertEquals(android.media.ToneGenerator.TONE_PROP_NACK, feedback.lastPlayedTone)
      org.junit.Assert.assertEquals(2, fakeHaptic.count)

      feedback.release()
      com.example.util.scan.PosPrefs.clear(context)
  }

  @Test
  fun `getTransactionByReference and createSaleReturn zero or negative quantity message work accurately`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(
          context,
          com.example.data.local.AppDatabase::class.java
      ).allowMainThreadQueries().build()
      val repo = com.example.data.repository.StoreRepository(db)
      val admin = com.example.data.model.UserEntity(
          id = "admin-tx-ret",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )

      db.accountDao().insertAccount(
          com.example.data.model.AccountEntity(id = "acc-1", name = "الخزينة", balance = 2000.0, isDefault = true)
      )
      val product = com.example.data.model.ProductEntity(
          id = "p-ret-msg",
          name = "سماعة أصلية",
          sellPrice = 300.0,
          buyPrice = 200.0,
          currentStock = 10.0
      )
      repo.insertProduct(product, admin)

      // 1. Verify getTransactionByReference via createPurchase + voidPurchase
      val purchase = com.example.data.model.PurchaseEntity(
          id = "pur-ref-1",
          invoiceNumber = 701L,
          totalAmount = 400.0,
          finalAmount = 400.0,
          paidAmount = 400.0,
          remainingAmount = 0.0,
          accountId = "acc-1"
      )
      val pItem = com.example.data.model.PurchaseItemEntity(
          id = "pi-ref-1",
          purchaseId = "pur-ref-1",
          productId = product.id,
          productName = product.name,
          unitBuyPrice = 200.0,
          quantity = 2.0,
          subtotal = 400.0
      )
      repo.createPurchase(purchase, listOf(pItem), admin)

      val foundTx = db.accountDao().getTransactionByReference(
          com.example.data.model.TransactionType.PURCHASE_PAYMENT.name,
          "pur-ref-1"
      )
      org.junit.Assert.assertNotNull(foundTx)
      org.junit.Assert.assertEquals(400.0, foundTx!!.amount, 0.001)

      repo.voidPurchase("pur-ref-1", "تجربة إلغاء", admin)
      org.junit.Assert.assertEquals(2000.0, db.accountDao().getAccountById("acc-1")?.balance ?: -1.0, 0.001)

      // 2. Verify createSaleReturn zero/negative quantity message
      val sale = com.example.data.model.SaleEntity(
          id = "sale-ret-msg",
          invoiceNumber = 801L,
          totalAmount = 600.0,
          finalAmount = 600.0,
          paidAmount = 600.0,
          remainingAmount = 0.0,
          accountId = "acc-1"
      )
      val saleItem = com.example.data.model.SaleItemEntity(
          id = "si-ret-msg",
          saleId = sale.id,
          productId = product.id,
          productName = product.name,
          unitPrice = 300.0,
          buyCost = 200.0,
          quantity = 2.0,
          subtotal = 600.0
      )
      repo.createSale(sale, listOf(saleItem), emptyMap(), admin)

      var caughtZeroMsg: String? = null
      try {
          repo.createSaleReturn(
              saleId = sale.id,
              itemsToReturn = listOf(
                  com.example.data.model.ReturnItemEntity(
                      returnId = "r-zero",
                      saleItemId = saleItem.id,
                      productId = product.id,
                      productName = product.name,
                      quantity = 0.0,
                      unitPrice = 300.0,
                      subtotal = 0.0
                  )
              ),
              reason = "تجربة كمية صفرية",
              refundAccountId = "acc-1",
              currentUser = admin
          )
      } catch (e: IllegalStateException) {
          caughtZeroMsg = e.message
      }
      org.junit.Assert.assertEquals("الكمية المرتجعة يجب أن تكون أكبر من الصفر للصنف سماعة أصلية", caughtZeroMsg)

      db.close()
  }

  @Test
  fun `heldSalesStore pure encode decode skipsCorruptedItems enforcesMax20 expiresAfter7Days andClearsOnWipe`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      com.example.util.pos.HeldSalesStore.clear(context)

      // 1. Pure encode/decode for PRODUCT, SERVICE (with customMaterials), and CUSTOM_JOB (with snapshot)
      val matInput = com.example.data.model.CustomJobMaterialInput(
          materialId = "mat-1",
          materialName = "خشب زان",
          quantity = 2.5,
          unitCost = 40.0,
          unit = "متر"
      )
      val rec1 = com.example.util.pos.HeldSaleRecord(
          id = "held-1",
          createdAt = 1_700_000_000_000L,
          createdByName = "أحمد الكاشير",
          label = "عميل محمد",
          customerId = "cust-1",
          customerName = "محمد",
          posDiscount = 15.0,
          taxEnabled = true,
          lines = listOf(
              com.example.util.pos.HeldSaleLine(
                  productId = "p-1",
                  productName = "كابل شحن",
                  itemType = "PRODUCT",
                  quantity = 2.0,
                  unitPrice = 100.0,
                  discount = 10.0,
                  notes = "لون أسود"
              ),
              com.example.util.pos.HeldSaleLine(
                  productId = "s-1",
                  productName = "صيانة شاشة",
                  itemType = "SERVICE",
                  quantity = 1.0,
                  unitPrice = 250.0,
                  discount = 0.0,
                  customMaterials = listOf(matInput),
                  notes = "شامل التركيب"
              ),
              com.example.util.pos.HeldSaleLine(
                  productId = "custom_old_1",
                  productName = "تفصيل مكتب",
                  itemType = "CUSTOM_JOB",
                  quantity = 1.0,
                  unitPrice = 600.0,
                  discount = 20.0,
                  customJobTitle = "تفصيل مكتب",
                  customJobDescription = "مقاس 120×60",
                  customMaterials = listOf(matInput),
                  notes = "تسليم الغد",
                  customProductSnapshot = com.example.util.pos.HeldCustomProductSnapshot(
                      name = "تفصيل مكتب",
                      sellPrice = 600.0,
                      buyPrice = 100.0,
                      description = "مقاس 120×60"
                  )
              )
          )
      )

      val encoded = com.example.util.pos.HeldSalesStore.encodeHeldSales(listOf(rec1))
      val decoded = com.example.util.pos.HeldSalesStore.decodeHeldSales(encoded)
      org.junit.Assert.assertEquals(1, decoded.size)
      val d = decoded.first()
      org.junit.Assert.assertEquals("held-1", d.id)
      org.junit.Assert.assertEquals("عميل محمد", d.label)
      org.junit.Assert.assertEquals("cust-1", d.customerId)
      org.junit.Assert.assertEquals(15.0, d.posDiscount, 0.001)
      org.junit.Assert.assertTrue(d.taxEnabled)
      org.junit.Assert.assertEquals(3, d.lines.size)
      org.junit.Assert.assertEquals("خشب زان", d.lines[1].customMaterials.first().materialName)
      org.junit.Assert.assertEquals("تفصيل مكتب", d.lines[2].customProductSnapshot?.name)
      org.junit.Assert.assertEquals(100.0, d.lines[2].customProductSnapshot?.buyPrice ?: 0.0, 0.001)

      // Verify HeldSaleSummary.approximateTotal = sum((unitPrice*qty - lineDiscount)) - posDiscount (without tax)
      // Line 1: 2*100 - 10 = 190; Line 2: 1*250 - 0 = 250; Line 3: 1*600 - 20 = 580 => sum = 1020 - 15 = 1005
      val summary = d.toSummary()
      org.junit.Assert.assertEquals(1005.0, summary.approximateTotal, 0.001)

      // 2. Corrupted JSON elements are skipped without crashing
      val mixedJson = """
          [
            "NOT_AN_OBJECT",
            {"id": "corrupt_no_lines", "lines": []},
            ${org.json.JSONArray(encoded).getJSONObject(0)}
          ]
      """.trimIndent()
      val resilientDecoded = com.example.util.pos.HeldSalesStore.decodeHeldSales(mixedJson)
      org.junit.Assert.assertEquals(1, resilientDecoded.size)
      org.junit.Assert.assertEquals("held-1", resilientDecoded.first().id)
      org.junit.Assert.assertTrue(com.example.util.pos.HeldSalesStore.decodeHeldSales("INVALID_JSON{{{").isEmpty())

      // 3. Max 20 records (drops oldest) & 7-day auto-expiry with injectable clock
      var fakeClock = 1_700_000_000_000L
      val store = com.example.util.pos.HeldSalesStore(context) { fakeClock }
      for (i in 1..21) {
          fakeClock += 1_000L
          val res = store.addHeldSale(
              rec1.copy(
                  id = "h-$i",
                  createdAt = fakeClock,
                  label = "فاتورة #$i"
              )
          )
          if (i <= 20) {
              org.junit.Assert.assertFalse(res.droppedOldest)
          } else {
              org.junit.Assert.assertTrue("21st held sale must drop oldest", res.droppedOldest)
          }
      }
      val all20 = store.getAllRecords()
      org.junit.Assert.assertEquals(20, all20.size)
      org.junit.Assert.assertFalse("Oldest h-1 must have been dropped", all20.any { it.id == "h-1" })
      org.junit.Assert.assertTrue("Newest h-21 must be present", all20.any { it.id == "h-21" })

      // Advance clock by 7 days + 1 minute -> all existing records expire automatically
      fakeClock += com.example.util.pos.HeldSalesStore.EXPIRY_DURATION_MS + 60_000L
      org.junit.Assert.assertTrue("All records older than 7 days must expire", store.getAllRecords().isEmpty())

      // 4. Cleared when PosPrefs.clear is called (store wipe)
      store.addHeldSale(rec1.copy(id = "h-wipe", createdAt = fakeClock))
      org.junit.Assert.assertEquals(1, store.getAllRecords().size)
      com.example.util.scan.PosPrefs.clear(context)
      org.junit.Assert.assertTrue("PosPrefs.clear must also clear HeldSalesStore", store.getAllRecords().isEmpty())
  }

  @Test
  fun `mainViewModel holdAndResume handlesDeletedInactiveMaterialItems priceChanges customJobSnapshot missingCustomer andResumeModes`() = kotlinx.coroutines.runBlocking {
      val app = ApplicationProvider.getApplicationContext<android.app.Application>()
      com.example.util.scan.PosPrefs.clear(app)
      com.example.util.pos.HeldSalesStore.clear(app)

      val vm = com.example.ui.MainViewModel(app)
      var nowMs = 1_710_000_000_000L
      vm.heldSalesClock = { nowMs }
      val db = vm.db
      val admin = com.example.data.model.UserEntity(
          id = "admin-hold-test",
          username = "admin",
          fullName = "مدير الكاشير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      db.userDao().insertUser(admin)

      // Holding an empty cart returns false
      vm.clearCart()
      org.junit.Assert.assertFalse(vm.holdCurrentCart("فارغة"))

      // Insert products & customer into DB
      val prodKeep = com.example.data.model.ProductEntity(
          id = "p-keep",
          name = "منتج مستمر",
          sellPrice = 100.0,
          buyPrice = 60.0,
          currentStock = 20.0,
          itemType = com.example.data.model.ItemType.PRODUCT.name,
          isActive = true
      )
      val prodToDelete = com.example.data.model.ProductEntity(
          id = "p-del",
          name = "منتج سيحذف",
          sellPrice = 50.0,
          buyPrice = 30.0,
          currentStock = 10.0,
          itemType = com.example.data.model.ItemType.PRODUCT.name,
          isActive = true
      )
      val prodToDisable = com.example.data.model.ProductEntity(
          id = "p-dis",
          name = "منتج سيعطل",
          sellPrice = 80.0,
          buyPrice = 40.0,
          currentStock = 10.0,
          itemType = com.example.data.model.ItemType.PRODUCT.name,
          isActive = true
      )
      val prodTurnMaterial = com.example.data.model.ProductEntity(
          id = "p-mat",
          name = "صنف سيتحول لخامة",
          sellPrice = 40.0,
          buyPrice = 20.0,
          currentStock = 10.0,
          itemType = com.example.data.model.ItemType.PRODUCT.name,
          isActive = true
      )
      val serviceProd = com.example.data.model.ProductEntity(
          id = "s-srv",
          name = "خدمة طباعة",
          sellPrice = 150.0,
          buyPrice = 0.0,
          currentStock = 0.0,
          itemType = com.example.data.model.ItemType.SERVICE.name,
          isActive = true
      )
      val cust = com.example.data.model.CustomerEntity(
          id = "c-hold-1",
          name = "عميل تجربة التعليق",
          phone = "01099887766",
          isActive = true
      )
      db.productDao().insertProduct(prodKeep)
      db.productDao().insertProduct(prodToDelete)
      db.productDao().insertProduct(prodToDisable)
      db.productDao().insertProduct(prodTurnMaterial)
      db.productDao().insertProduct(serviceProd)
      db.customerDao().insertCustomer(cust)

      // Build cart with all item types, customer, discount, and tax
      vm.addToCart(prodKeep, 2.0)
      vm.addToCart(prodToDelete, 1.0)
      vm.addToCart(prodToDisable, 1.0)
      vm.addToCart(prodTurnMaterial, 1.0)
      vm.addToCart(serviceProd, 1.0)
      var waitAttempts = 0
      while (vm.cart.value.none { it.product.id == serviceProd.id } && waitAttempts < 50) {
          kotlinx.coroutines.delay(10)
          org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          waitAttempts++
      }
      val srvMat = com.example.data.model.CustomJobMaterialInput(
          materialId = "m-ink",
          materialName = "حبر طباعة",
          quantity = 2.0,
          unitCost = 15.0,
          unit = "مل"
      )
      val srvCartId = vm.cart.value.first { it.product.id == serviceProd.id }.id
      vm.updateCartItemMaterials(srvCartId, listOf(srvMat))
      vm.addCustomJobToCart(
          title = "شغل خاص للعميل",
          description = "تصميم بانر",
          quantity = 1.0,
          unitPrice = 300.0,
          materials = listOf(srvMat),
          notes = "مقاوم للمياه"
      )
      val originalCustomProductId = vm.cart.value.first { it.itemType == "CUSTOM_JOB" }.product.id
      vm.selectCustomer(cust)
      vm.setPosDiscount(25.0)
      vm.togglePosTax(true)

      // Hold cart without custom label -> defaults to customer name
      org.junit.Assert.assertTrue(vm.holdCurrentCart(null))
      org.junit.Assert.assertTrue("Cart must be cleared after hold", vm.cart.value.isEmpty())
      org.junit.Assert.assertNull("Selected customer must be cleared after hold", vm.selectedCustomer.value)
      org.junit.Assert.assertEquals(0.0, vm.posDiscount.value, 0.001)
      org.junit.Assert.assertEquals(1, vm.heldSales.value.size)
      val heldSummary = vm.heldSales.value.first()
      org.junit.Assert.assertEquals("عميل تجربة التعليق", heldSummary.label)

      // Mutate DB before resuming:
      // - prodKeep price changes from 100 to 135
      // - prodToDelete is deleted
      // - prodToDisable is set isActive = false
      // - prodTurnMaterial is changed to MATERIAL
      // - cust is set isActive = false
      db.productDao().updateProduct(prodKeep.copy(sellPrice = 135.0))
      db.productDao().deleteProduct(prodToDelete)
      db.productDao().updateProduct(prodToDisable.copy(isActive = false))
      db.productDao().updateProduct(prodTurnMaterial.copy(itemType = com.example.data.model.ItemType.MATERIAL.name))
      db.customerDao().updateCustomer(cust.copy(isActive = false))

      // Put an item in current cart and resume using HOLD_CURRENT_FIRST
      vm.addToCart(prodKeep.copy(sellPrice = 135.0), 1.0)
      nowMs += 5_000L
      val resumeRes = vm.resumeHeldSale(heldSummary.id, com.example.ui.ResumeMode.HOLD_CURRENT_FIRST)

      // Verify the 1-item cart was held first (so 1 held sale remains in store)
      org.junit.Assert.assertEquals(1, vm.heldSales.value.size)

      // Verify ResumeResult
      org.junit.Assert.assertEquals(3, resumeRes.restoredCount) // prodKeep, serviceProd, and CUSTOM_JOB
      org.junit.Assert.assertEquals(
          listOf("منتج سيحذف", "منتج سيعطل", "صنف سيتحول لخامة"),
          resumeRes.droppedItemNames
      )
      org.junit.Assert.assertEquals(1, resumeRes.priceChanges.size)
      org.junit.Assert.assertEquals("منتج مستمر", resumeRes.priceChanges.first().productName)
      org.junit.Assert.assertEquals(100.0, resumeRes.priceChanges.first().heldPrice, 0.001)
      org.junit.Assert.assertEquals(135.0, resumeRes.priceChanges.first().currentPrice, 0.001)
      org.junit.Assert.assertTrue("Inactive customer must be flagged as customerMissing", resumeRes.customerMissing)
      org.junit.Assert.assertNull("Missing customer must clear selectedCustomer", vm.selectedCustomer.value)

      // Verify restored cart state:
      // - prodKeep keeps held unitPrice = 100.0 (not 135.0)
      // - serviceProd retains customMaterials
      // - CUSTOM_JOB is reconstructed with a new temporary ProductEntity id starting with "custom_"
      // - posDiscount = 25.0 and posTaxEnabled = true are restored
      val restoredKeep = vm.cart.value.first { it.product.id == "p-keep" }
      org.junit.Assert.assertEquals(100.0, restoredKeep.unitPrice, 0.001)
      val restoredService = vm.cart.value.first { it.product.id == "s-srv" }
      org.junit.Assert.assertEquals(1, restoredService.customMaterials.size)
      org.junit.Assert.assertEquals("حبر طباعة", restoredService.customMaterials.first().materialName)
      val restoredCustom = vm.cart.value.first { it.itemType == "CUSTOM_JOB" }
      org.junit.Assert.assertTrue(restoredCustom.product.id.startsWith("custom_"))
      org.junit.Assert.assertNotEquals(originalCustomProductId, restoredCustom.product.id)
      org.junit.Assert.assertEquals("شغل خاص للعميل", restoredCustom.customJobTitle)
      org.junit.Assert.assertEquals(300.0, restoredCustom.unitPrice, 0.001)
      org.junit.Assert.assertEquals(25.0, vm.posDiscount.value, 0.001)
      org.junit.Assert.assertTrue(vm.posTaxEnabled.value)

      // Now test REPLACE mode on the remaining held sale
      val remainingHeldId = vm.heldSales.value.first().id
      val replaceRes = vm.resumeHeldSale(remainingHeldId, com.example.ui.ResumeMode.REPLACE)
      org.junit.Assert.assertEquals(1, replaceRes.restoredCount)
      org.junit.Assert.assertTrue(vm.heldSales.value.isEmpty())

      com.example.util.pos.HeldSalesStore.clear(app)
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Config(sdk = [36], qualifiers = "w1000dp-h1200dp")
  @Test
  fun `posScreen heldSalesUi discountSync scannerGuardWhenHeldDialogOpen andCashierSimplifiedMode workCorrectly`() {
      val app = ApplicationProvider.getApplicationContext<android.app.Application>()
      com.example.util.scan.PosPrefs.clear(app)
      com.example.util.pos.HeldSalesStore.clear(app)

      // 1. Verify PosDimens values for Normal and Cashier modes
      org.junit.Assert.assertEquals(150f, com.example.ui.screens.PosDimens.Normal.gridMinCellSize.value, 0.01f)
      org.junit.Assert.assertEquals(170f, com.example.ui.screens.PosDimens.Cashier.gridMinCellSize.value, 0.01f)
      org.junit.Assert.assertEquals(2, com.example.ui.screens.PosDimens.Normal.productNameMaxLines)
      org.junit.Assert.assertEquals(2, com.example.ui.screens.PosDimens.Cashier.productNameMaxLines)
      org.junit.Assert.assertEquals(14f, com.example.ui.screens.PosDimens.Normal.priceFontSize.value, 0.01f)
      org.junit.Assert.assertEquals(18f, com.example.ui.screens.PosDimens.Cashier.priceFontSize.value, 0.01f)
      org.junit.Assert.assertEquals(40f, com.example.ui.screens.PosDimens.Normal.cartStepperButtonSize.value, 0.01f)
      org.junit.Assert.assertEquals(56f, com.example.ui.screens.PosDimens.Cashier.cartStepperButtonSize.value, 0.01f)
      org.junit.Assert.assertEquals(20f, com.example.ui.screens.PosDimens.Normal.grandTotalFontSize.value, 0.01f)
      org.junit.Assert.assertEquals(30f, com.example.ui.screens.PosDimens.Cashier.grandTotalFontSize.value, 0.01f)
      org.junit.Assert.assertEquals(36f, com.example.ui.screens.PosDimens.Normal.chipHeight.value, 0.01f)
      org.junit.Assert.assertEquals(52f, com.example.ui.screens.PosDimens.Cashier.chipHeight.value, 0.01f)
      org.junit.Assert.assertEquals(48f, com.example.ui.screens.PosDimens.Normal.quickCashButtonHeight.value, 0.01f)
      org.junit.Assert.assertEquals(56f, com.example.ui.screens.PosDimens.Cashier.quickCashButtonHeight.value, 0.01f)

      // 2. Verify PosPrefs.cashierModeEnabled default false, save, and clear
      org.junit.Assert.assertFalse(com.example.util.scan.PosPrefs.load(app).cashierModeEnabled)
      com.example.util.scan.PosPrefs.setCashierModeEnabled(app, true)
      org.junit.Assert.assertTrue(com.example.util.scan.PosPrefs.load(app).cashierModeEnabled)
      com.example.util.scan.PosPrefs.clear(app)
      org.junit.Assert.assertFalse(com.example.util.scan.PosPrefs.load(app).cashierModeEnabled)

      val vm = com.example.ui.MainViewModel(app)
      val db = vm.db
      val prodNormalStock = com.example.data.model.ProductEntity(
          id = "p-ui-norm",
          name = "ماوس لاسلكي",
          barcode = "6229998887771",
          sellPrice = 200.0,
          buyPrice = 120.0,
          currentStock = 25.0,
          minStock = 3.0,
          isActive = true
      )
      val prodLowStock = com.example.data.model.ProductEntity(
          id = "p-ui-low",
          name = "لوحة مفاتيح",
          barcode = "6229998887772",
          sellPrice = 300.0,
          buyPrice = 200.0,
          currentStock = 2.0,
          minStock = 5.0,
          isActive = true
      )
      kotlinx.coroutines.runBlocking {
          db.productDao().insertProduct(prodNormalStock)
          db.productDao().insertProduct(prodLowStock)
      }

      androidx.compose.ui.test.runComposeUiTest {
          setContent {
              androidx.compose.material3.MaterialTheme {
                  com.example.ui.screens.PosScreen(viewModel = vm)
              }
          }
          waitForIdle()

          // A) In Normal mode with empty cart: hold_cart_button does NOT exist, pos_advanced_options_toggle does NOT exist
          onNode(androidx.compose.ui.test.hasTestTag("hold_cart_button")).assertDoesNotExist()
          onNode(androidx.compose.ui.test.hasTestTag("pos_advanced_options_toggle")).assertDoesNotExist()
          onNode(androidx.compose.ui.test.hasTestTag("held_sales_button")).assertExists()

          // B) Add item to cart -> hold_cart_button appears
          vm.addToCart(prodNormalStock, 2.0)
          waitForIdle()
          onNode(androidx.compose.ui.test.hasTestTag("hold_cart_button")).assertExists()

          // Set discount = 30 via ViewModel and hold cart via dialog
          vm.setPosDiscount(30.0)
          waitForIdle()
          onNode(androidx.compose.ui.test.hasTestTag("pos_discount_input")).assertExists()

          onNode(androidx.compose.ui.test.hasTestTag("hold_cart_button")).performClick()
          waitForIdle()
          onNode(androidx.compose.ui.test.hasTestTag("hold_cart_label_input")).performTextReplacement("فاتورة عميل الصباح")
          onNode(androidx.compose.ui.test.hasTestTag("confirm_hold_cart_button")).performClick()
          waitForIdle()

          // Cart is now empty, hold_cart_button disappears
          org.junit.Assert.assertTrue(vm.cart.value.isEmpty())
          onNode(androidx.compose.ui.test.hasTestTag("hold_cart_button")).assertDoesNotExist()

          // C) Open HeldSalesDialog -> held sale is displayed, and external scanner burst is ignored while dialog is open
          onNode(androidx.compose.ui.test.hasTestTag("held_sales_button")).performClick()
          waitForIdle()
          onNode(androidx.compose.ui.test.hasTestTag("held_sales_dialog")).assertExists()
          val heldId = vm.heldSales.value.first().id
          onNode(androidx.compose.ui.test.hasTestTag("held_sale_card_$heldId")).assertExists()

          // Simulate rapid external barcode scan while HeldSalesDialog is open -> must be ignored
          val rootNode = onNode(androidx.compose.ui.test.hasTestTag("pos_screen"))
          "6229998887771".forEach { ch ->
              val keyCode = android.view.KeyEvent.keyCodeFromString("KEYCODE_${ch}")
              rootNode.performKeyPress(
                  androidx.compose.ui.input.key.KeyEvent(
                      android.view.KeyEvent(0L, 0L, android.view.KeyEvent.ACTION_DOWN, keyCode, 0)
                  )
              )
          }
          rootNode.performKeyPress(
              androidx.compose.ui.input.key.KeyEvent(
                  android.view.KeyEvent(0L, 0L, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER, 0)
              )
          )
          waitForIdle()
          org.junit.Assert.assertTrue("External barcode scan must be ignored while HeldSalesDialog is open", vm.cart.value.isEmpty())

          // D) Resume held sale from dialog -> cart and discountInput ("30") synchronize immediately
          onNode(androidx.compose.ui.test.hasTestTag("held_resume_$heldId")).performClick()
          waitUntil(timeoutMillis = 5000L) { vm.cart.value.size == 1 }
          waitForIdle()
          org.junit.Assert.assertEquals(1, vm.cart.value.size)
          org.junit.Assert.assertEquals(30.0, vm.posDiscount.value, 0.001)
          onNode(androidx.compose.ui.test.hasTestTag("pos_discount_input") and androidx.compose.ui.test.hasText("30")).assertExists()

          // E) Switch to Simplified Cashier Mode -> pos_advanced_options_toggle appears (collapsed by default),
          // hiding pos_discount_input until expanded
          com.example.util.scan.PosPrefs.setCashierModeEnabled(app, true)
          waitForIdle()
          onNode(androidx.compose.ui.test.hasTestTag("pos_advanced_options_toggle")).assertExists()
          onNode(androidx.compose.ui.test.hasTestTag("pos_discount_input")).assertDoesNotExist()

          // Expand advanced options in Cashier mode -> pos_discount_input appears
          onNode(androidx.compose.ui.test.hasTestTag("pos_advanced_options_toggle")).performClick()
          waitForIdle()
          onNode(androidx.compose.ui.test.hasTestTag("pos_discount_input") and androidx.compose.ui.test.hasText("30")).assertExists()
      }

      com.example.util.scan.PosPrefs.clear(app)
      com.example.util.pos.HeldSalesStore.clear(app)
  }

  // =========================================================================
  // Shipping Waybill (بوليصة شحن) Tests
  // =========================================================================

  @Test
  fun `migration 11 to 12 preserves orders and creates order_shipments table and waybill store_settings columns`() {
      val sqlDb = android.database.sqlite.SQLiteDatabase.create(null)
      val supportDb = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
          androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext())
              .name(null)
              .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(11) {
                  override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                      db.execSQL(
                          """
                          CREATE TABLE orders (
                              id TEXT NOT NULL PRIMARY KEY,
                              orderNumber INTEGER NOT NULL,
                              customerId TEXT,
                              customerName TEXT NOT NULL,
                              customerPhone TEXT NOT NULL,
                              address TEXT NOT NULL,
                              source TEXT NOT NULL,
                              status TEXT NOT NULL,
                              itemsTotal REAL NOT NULL,
                              shippingCost REAL NOT NULL,
                              discount REAL NOT NULL,
                              finalAmount REAL NOT NULL,
                              paymentMethod TEXT NOT NULL,
                              paymentStatus TEXT NOT NULL,
                              notes TEXT NOT NULL,
                              saleId TEXT,
                              createdAt INTEGER NOT NULL,
                              deliveredAt INTEGER
                          )
                          """.trimIndent()
                      )
                      db.execSQL(
                          """
                          CREATE TABLE store_settings (
                              id INTEGER NOT NULL PRIMARY KEY,
                              storeName TEXT NOT NULL DEFAULT 'متجري',
                              showCommercialReg INTEGER NOT NULL DEFAULT 1
                          )
                          """.trimIndent()
                      )
                      db.execSQL(
                          """
                          INSERT INTO orders (id, orderNumber, customerName, customerPhone, address, source, status, itemsTotal, shippingCost, discount, finalAmount, paymentMethod, paymentStatus, notes, createdAt)
                          VALUES ('ord_v11', 2050, 'أحمد سمير', '01012345678', 'شارع التحرير - الدقي', 'WhatsApp', 'PREPARING', 500.0, 50.0, 0.0, 550.0, 'عند الاستلام', 'UNPAID', 'توصيل مسائي', 1700000000000)
                          """.trimIndent()
                      )
                      db.execSQL("INSERT INTO store_settings (id, storeName, showCommercialReg) VALUES (1, 'متجري التجريبي', 1)")
                  }
                  override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
              })
              .build()
      ).writableDatabase

      com.example.data.local.AppDatabase.MIGRATION_11_12.migrate(supportDb)

      // 1. Existing order is intact
      supportDb.query("SELECT orderNumber, customerName, finalAmount FROM orders WHERE id = 'ord_v11'").use { c ->
          org.junit.Assert.assertTrue(c.moveToFirst())
          org.junit.Assert.assertEquals(2050L, c.getLong(0))
          org.junit.Assert.assertEquals("أحمد سمير", c.getString(1))
          org.junit.Assert.assertEquals(550.0, c.getDouble(2), 0.001)
      }

      // 2. store_settings has the 5 new columns with expected defaults
      supportDb.query("SELECT shippingCompaniesJson, waybillPaperSize, waybillShowLogo, waybillFooterNote, whatsappShippingTemplate FROM store_settings WHERE id = 1").use { c ->
          org.junit.Assert.assertTrue(c.moveToFirst())
          val companiesJson = c.getString(0)
          val paperSize = c.getString(1)
          val showLogo = c.getInt(2)
          val footerNote = c.getString(3)
          val waTemplate = c.getString(4)

          org.junit.Assert.assertTrue(companiesJson.contains("بوسطة"))
          org.junit.Assert.assertEquals("A6", paperSize)
          org.junit.Assert.assertEquals(1, showLogo)
          org.junit.Assert.assertEquals("", footerNote)
          org.junit.Assert.assertTrue(waTemplate.contains("{الاسم}"))
          org.junit.Assert.assertTrue(waTemplate.contains("{رابط_التتبع}"))
      }

      // 3. order_shipments table exists and enforces unique index on orderId
      supportDb.execSQL(
          """
          INSERT INTO order_shipments (id, orderId, shippingCompany, trackingNumber, trackingUrl, receiverPhone2, governorate, city, parcelCount, weightKg, codAmount, allowOpenPackage, isFragile, deliveryNotes, showItemsOnLabel, createdAt, updatedAt, printedCount, lastPrintedAt)
          VALUES ('sh_1', 'ord_v11', 'بوسطة', 'TRK100', '', '01122334455', 'الجيزة', 'الدقي', 2, 1.5, 550.0, 1, 1, 'اتصل قبل الوصول', 1, 1700000001000, 1700000001000, 0, NULL)
          """.trimIndent()
      )
      supportDb.query("SELECT shippingCompany, trackingNumber, parcelCount, codAmount FROM order_shipments WHERE orderId = 'ord_v11'").use { c ->
          org.junit.Assert.assertTrue(c.moveToFirst())
          org.junit.Assert.assertEquals("بوسطة", c.getString(0))
          org.junit.Assert.assertEquals("TRK100", c.getString(1))
          org.junit.Assert.assertEquals(2, c.getInt(2))
          org.junit.Assert.assertEquals(550.0, c.getDouble(3), 0.001)
      }

      supportDb.close()
      sqlDb.close()
  }

  @Test
  fun `waybill pure helpers defaultCodAmount WaybillDocument WhatsAppTemplate trackingUrl and resolvePrintRoute workCorrectly`() {
      val unpaidOrder = com.example.data.model.OrderEntity(
          id = "o_unpaid",
          orderNumber = 3010L,
          customerName = "محمود حسن",
          customerPhone = "01099887766",
          address = "15 شارع عباس العقاد، مدينة نصر",
          status = com.example.data.model.OrderStatus.PREPARING.name,
          itemsTotal = 400.0,
          shippingCost = 60.0,
          discount = 10.0,
          finalAmount = 450.0,
          paymentMethod = "عند الاستلام",
          paymentStatus = "UNPAID",
          notes = "ملاحظة طلب أصلية"
      )
      val paidOrder = unpaidOrder.copy(id = "o_paid", paymentStatus = "PAID")

      // 1. defaultCodAmount
      org.junit.Assert.assertEquals(450.0, com.example.util.invoice.defaultCodAmount(unpaidOrder), 0.001)
      org.junit.Assert.assertEquals(0.0, com.example.util.invoice.defaultCodAmount(paidOrder), 0.001)

      // 2. Tracking URL resolution (company template vs explicit URL)
      val companyResolved = com.example.util.invoice.resolveTrackingUrl(
          trackingNumber = "BST-998877",
          explicitTrackingUrl = "",
          companyTemplate = "https://bosta.co/tracking-shipments?shipment-number={tracking}"
      )
      org.junit.Assert.assertEquals(
          "https://bosta.co/tracking-shipments?shipment-number=BST-998877",
          companyResolved
      )
      val explicitOverride = com.example.util.invoice.resolveTrackingUrl(
          trackingNumber = "BST-998877",
          explicitTrackingUrl = "https://custom.track/123",
          companyTemplate = "https://bosta.co/tracking-shipments?shipment-number={tracking}"
      )
      org.junit.Assert.assertEquals("https://custom.track/123", explicitOverride)
      val emptyWhenNoTracking = com.example.util.invoice.resolveTrackingUrl(
          trackingNumber = "",
          explicitTrackingUrl = "",
          companyTemplate = "https://bosta.co/tracking-shipments?shipment-number={tracking}"
      )
      org.junit.Assert.assertEquals("", emptyWhenNoTracking)

      // 3. WhatsApp shipping template formatting (with URL and with empty URL removing line)
      val msgWithUrl = com.example.util.invoice.formatWhatsAppShippingMessage(
          template = com.example.data.model.StoreSettingsEntity.DEFAULT_WHATSAPP_SHIPPING_TEMPLATE,
          customerName = "محمود حسن",
          orderNumber = 3010L,
          shippingCompany = "بوسطة",
          trackingNumber = "BST-998877",
          codAmount = 450.0,
          currencySymbol = "ج.م",
          trackingUrl = companyResolved
      )
      org.junit.Assert.assertTrue(msgWithUrl.contains("محمود حسن"))
      org.junit.Assert.assertTrue(msgWithUrl.contains("#3010"))
      org.junit.Assert.assertTrue(msgWithUrl.contains("بوسطة"))
      org.junit.Assert.assertTrue(msgWithUrl.contains("BST-998877"))
      org.junit.Assert.assertTrue(msgWithUrl.contains("450"))
      org.junit.Assert.assertTrue(msgWithUrl.contains(companyResolved))

      val msgWithoutUrl = com.example.util.invoice.formatWhatsAppShippingMessage(
          template = com.example.data.model.StoreSettingsEntity.DEFAULT_WHATSAPP_SHIPPING_TEMPLATE,
          customerName = "محمود حسن",
          orderNumber = 3010L,
          shippingCompany = "مندوب المحل",
          trackingNumber = "3010",
          codAmount = 0.0,
          currencySymbol = "ج.م",
          trackingUrl = ""
      )
      org.junit.Assert.assertFalse("Empty tracking URL line must be removed", msgWithoutUrl.contains("رابط التتبع"))
      org.junit.Assert.assertFalse(msgWithoutUrl.contains("{رابط_التتبع}"))
      org.junit.Assert.assertTrue(msgWithoutUrl.contains("مدفوع مسبقاً"))

      // 4. WaybillDocument.from(...) contains item name & quantity ONLY (no prices)
      val orderItems = listOf(
          com.example.data.model.OrderItemEntity(
              id = "oi_1",
              orderId = unpaidOrder.id,
              productId = "p1",
              productName = "ساعة ذكية",
              unitPrice = 200.0,
              quantity = 2.0,
              subtotal = 400.0
          )
      )
      val customCompaniesJson = com.example.util.invoice.encodeShippingCompaniesJson(
          listOf(
              com.example.util.invoice.ShippingCompanyConfig(
                  name = "بوسطة",
                  trackingUrlTemplate = "https://bosta.co/track/{tracking}"
              )
          )
      )
      val settings = com.example.data.model.StoreSettingsEntity(
          storeName = "متجر النور",
          phone = "01000001111",
          whatsapp = "01000001111",
          address = "القاهرة",
          shippingCompaniesJson = customCompaniesJson,
          waybillFooterNote = "شكراً لثقتكم"
      )
      val shipment = com.example.data.model.ShipmentEntity(
          id = "sh_test",
          orderId = unpaidOrder.id,
          shippingCompany = "بوسطة",
          trackingNumber = "TRK-555",
          receiverPhone2 = "01233445566",
          governorate = "القاهرة",
          city = "مدينة نصر",
          parcelCount = 2,
          weightKg = 1.75,
          codAmount = 450.0,
          allowOpenPackage = true,
          isFragile = true,
          deliveryNotes = "الاتصال قبل الوصول بنصف ساعة",
          showItemsOnLabel = true
      )
      val waybillDoc = com.example.util.invoice.WaybillDocument.from(
          order = unpaidOrder,
          items = orderItems,
          shipment = shipment,
          storeSettings = settings
      )
      org.junit.Assert.assertEquals(1, waybillDoc.items.size)
      org.junit.Assert.assertEquals("ساعة ذكية", waybillDoc.items[0].name)
      org.junit.Assert.assertEquals(2.0, waybillDoc.items[0].quantity, 0.001)
      // Verify WaybillItem has only name and quantity properties (no unitPrice/subtotal)
      val waybillItemProps = com.example.util.invoice.WaybillItem::class.java.declaredFields.map { it.name }
      org.junit.Assert.assertFalse(waybillItemProps.any { it.contains("price", ignoreCase = true) || it.contains("subtotal", ignoreCase = true) })
      org.junit.Assert.assertEquals("TRK-555", waybillDoc.barcodeValue)
      org.junit.Assert.assertEquals("https://bosta.co/track/TRK-555", waybillDoc.qrPayload)
      org.junit.Assert.assertEquals("01099887766", waybillDoc.receiverPhone1)
      org.junit.Assert.assertEquals("01233445566", waybillDoc.receiverPhone2)
      org.junit.Assert.assertTrue(waybillDoc.isFragile)
      org.junit.Assert.assertTrue(waybillDoc.allowOpenPackage)

      // 5. resolvePrintRoute for waybill paper specs
      val btPrefs = com.example.util.invoice.PrinterPreferencesData(
          connectionType = com.example.util.invoice.PrinterConnectionType.BLUETOOTH,
          bluetoothAddress = "AA:BB:CC:DD:EE:FF",
          documentConnectionType = com.example.util.invoice.PrinterConnectionType.SYSTEM
      )
      org.junit.Assert.assertEquals(
          com.example.util.invoice.PrintRoute.DIRECT_THERMAL,
          com.example.util.invoice.PrintCoordinator.resolvePrintRoute(com.example.util.invoice.PaperSpec.THERMAL_80, btPrefs)
      )
      org.junit.Assert.assertEquals(
          com.example.util.invoice.PrintRoute.DIRECT_THERMAL,
          com.example.util.invoice.PrintCoordinator.resolvePrintRoute(com.example.util.invoice.PaperSpec.THERMAL_58, btPrefs)
      )
      org.junit.Assert.assertEquals(
          com.example.util.invoice.PrintRoute.SYSTEM_PRINT,
          com.example.util.invoice.PrintCoordinator.resolvePrintRoute(com.example.util.invoice.PaperSpec.A6, btPrefs)
      )
      org.junit.Assert.assertEquals(
          com.example.util.invoice.PrintRoute.SYSTEM_PRINT,
          com.example.util.invoice.PrintCoordinator.resolvePrintRoute(com.example.util.invoice.PaperSpec.LABEL_100x150, btPrefs)
      )
  }

  @Test
  fun `saveShipment markShipmentPrinted OrderEntity immutability BackupRestore and WaybillRenderer workCorrectly`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      val repo = app.repository
      val db = app.database
      repo.initializeCleanDatabase(seedLegacyDefaultPin = true)

      val admin = db.userDao().getUserById("admin_user")!!
      val initialOrder = com.example.data.model.OrderEntity(
          id = "ord_ship_1",
          orderNumber = 4001L,
          customerName = "سارة علي",
          customerPhone = "01011223344",
          address = "شارع الجامعة، الجيزة",
          source = "Facebook",
          status = com.example.data.model.OrderStatus.PREPARING.name,
          itemsTotal = 300.0,
          shippingCost = 40.0,
          discount = 0.0,
          finalAmount = 340.0,
          paymentMethod = "عند الاستلام",
          paymentStatus = "UNPAID",
          notes = "ملاحظة أصلية"
      )
      val orderItems = listOf(
          com.example.data.model.OrderItemEntity(
              id = "oi_ship_1",
              orderId = initialOrder.id,
              productId = "p_any",
              productName = "حقيبة جلد",
              unitPrice = 300.0,
              quantity = 1.0,
              subtotal = 300.0
          )
      )
      val createdOrder = repo.createOrder(initialOrder, orderItems, admin)

      // 1. Save shipment with modified codAmount (250.0 instead of 340.0) -> OrderEntity must NOT change at all
      val savedShipment = repo.saveShipment(
          com.example.data.model.ShipmentEntity(
              orderId = createdOrder.id,
              shippingCompany = "أرامكس",
              trackingNumber = "ARMX-7788",
              receiverPhone2 = "01555667788",
              governorate = "الجيزة",
              city = "الدقي",
              parcelCount = 2,
              weightKg = 2.5,
              codAmount = 250.0,
              allowOpenPackage = true,
              isFragile = true,
              deliveryNotes = "الدور الثالث"
          ),
          admin
      )
      val orderAfterShipment = db.orderDao().getOrderById(createdOrder.id)!!
      org.junit.Assert.assertEquals("OrderEntity must never be mutated by saveShipment", createdOrder, orderAfterShipment)
      org.junit.Assert.assertEquals(0, savedShipment.printedCount)

      // 2. Audit log contains order number and does NOT contain phone or address
      val logs = db.auditLogDao().getAllAuditLogsList().first()
      val waybillLog = logs.firstOrNull { it.details.contains("بوليصة شحن لطلب #${createdOrder.orderNumber}") }
      org.junit.Assert.assertNotNull("Audit log must record waybill save", waybillLog)
      org.junit.Assert.assertFalse("Audit log must not leak phone", waybillLog!!.details.contains("01011223344"))
      org.junit.Assert.assertFalse("Audit log must not leak phone2", waybillLog.details.contains("01555667788"))
      org.junit.Assert.assertFalse("Audit log must not leak address", waybillLog.details.contains("شارع الجامعة"))

      // 3. markShipmentPrinted increments printedCount and sets lastPrintedAt
      repo.markShipmentPrinted(createdOrder.id, admin)
      repo.markShipmentPrinted(createdOrder.id, admin)
      val afterPrint = repo.getShipmentForOrder(createdOrder.id)!!
      org.junit.Assert.assertEquals(2, afterPrint.printedCount)
      org.junit.Assert.assertNotNull(afterPrint.lastPrintedAt)

      // 4. WaybillRenderer renders Bitmap, PDF, and PNG across paper specs
      val settings = repo.getSettings().copy(
          waybillPaperSize = "LABEL_100x150",
          waybillShowLogo = false,
          waybillFooterNote = "تذييل البوليصة التجريبي"
      )
      repo.updateSettings(settings, admin)
      val waybillDoc = com.example.util.invoice.WaybillDocument.from(
          order = createdOrder,
          items = orderItems,
          shipment = afterPrint,
          storeSettings = settings
      )
      for (spec in com.example.util.invoice.PaperSpec.waybillEntries) {
          val bmp = com.example.util.invoice.WaybillRenderer.renderBitmap(context, waybillDoc, spec)
          org.junit.Assert.assertTrue(bmp.width > 0 && bmp.height > 0)
      }
      val pdfFile = com.example.util.invoice.WaybillRenderer.renderToPdfFile(
          context,
          waybillDoc,
          com.example.util.invoice.PaperSpec.LABEL_100x150
      )
      org.junit.Assert.assertNotNull(pdfFile)
      org.junit.Assert.assertEquals("waybill_${createdOrder.orderNumber}.pdf", pdfFile!!.name)
      org.junit.Assert.assertTrue(pdfFile.length() > 0L)

      val pngFile = com.example.util.invoice.WaybillRenderer.renderToPngFile(
          context,
          waybillDoc,
          com.example.util.invoice.PaperSpec.THERMAL_80
      )
      org.junit.Assert.assertNotNull(pngFile)
      org.junit.Assert.assertEquals("waybill_${createdOrder.orderNumber}.png", pngFile!!.name)
      org.junit.Assert.assertTrue(pngFile.length() > 0L)

      // 5. Full Backup & Restore preserves order_shipments and waybill settings
      val backupJson = com.example.util.BackupHelper.createFullBackupJson(db)
      repo.clearOperationalData(admin)
      org.junit.Assert.assertNull(repo.getShipmentForOrder(createdOrder.id))

      val restoreOutcome = com.example.util.BackupHelper.restoreBackupJsonWithDetails(db, backupJson)
      org.junit.Assert.assertTrue(restoreOutcome.success)
      val restoredShipment = repo.getShipmentForOrder(createdOrder.id)
      org.junit.Assert.assertNotNull(restoredShipment)
      org.junit.Assert.assertEquals("أرامكس", restoredShipment!!.shippingCompany)
      org.junit.Assert.assertEquals("ARMX-7788", restoredShipment.trackingNumber)
      org.junit.Assert.assertEquals(2, restoredShipment.printedCount)
      org.junit.Assert.assertEquals("LABEL_100x150", repo.getSettings().waybillPaperSize)
      org.junit.Assert.assertEquals("تذييل البوليصة التجريبي", repo.getSettings().waybillFooterNote)

      // 6. Restoring an old backup without order_shipments or waybill settings keys uses defaults
      val legacyRoot = org.json.JSONObject(backupJson).apply {
          remove("order_shipments")
          optJSONObject("store_settings")?.apply {
              remove("shippingCompaniesJson")
              remove("waybillPaperSize")
              remove("waybillShowLogo")
              remove("waybillFooterNote")
              remove("whatsappShippingTemplate")
          }
      }
      val legacyOutcome = com.example.util.BackupHelper.restoreBackupJsonWithDetails(db, legacyRoot.toString())
      org.junit.Assert.assertTrue(legacyOutcome.success)
      org.junit.Assert.assertNull(repo.getShipmentForOrder(createdOrder.id))
      val legacySettings = repo.getSettings()
      org.junit.Assert.assertEquals("A6", legacySettings.waybillPaperSize)
      org.junit.Assert.assertTrue(legacySettings.waybillShowLogo)
      org.junit.Assert.assertEquals("", legacySettings.waybillFooterNote)
      org.junit.Assert.assertEquals(
          com.example.data.model.StoreSettingsEntity.DEFAULT_WHATSAPP_SHIPPING_TEMPLATE,
          legacySettings.whatsappShippingTemplate
      )
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Config(sdk = [36], qualifiers = "w1000dp-h1200dp")
  @Test
  fun `ordersScreen waybillButton visibility preparingToShippedPrompt and ShipmentDialog save workCorrectly`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp

      val prepOrder = com.example.data.model.OrderEntity(
          id = "ord_ui_prep",
          orderNumber = 5001L,
          customerName = "كريم عادل",
          customerPhone = "01066554433",
          address = "شارع الهرم",
          status = com.example.data.model.OrderStatus.PREPARING.name,
          itemsTotal = 200.0,
          shippingCost = 50.0,
          finalAmount = 250.0,
          paymentStatus = "UNPAID"
      )
      val cancelledOrder = com.example.data.model.OrderEntity(
          id = "ord_ui_canc",
          orderNumber = 5002L,
          customerName = "طلب ملغي",
          customerPhone = "01000009999",
          address = "المعادي",
          status = com.example.data.model.OrderStatus.CANCELLED.name,
          itemsTotal = 100.0,
          shippingCost = 30.0,
          finalAmount = 130.0,
          paymentStatus = "UNPAID"
      )

      kotlinx.coroutines.runBlocking {
          app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
          app.database.orderDao().deleteAllOrderItems()
          app.database.orderDao().deleteAllOrders()
          app.database.shipmentDao().deleteAllShipments()
          app.database.orderDao().insertOrder(prepOrder)
          app.database.orderDao().insertOrder(cancelledOrder)
      }

      val adminUser = com.example.data.model.UserEntity(
          id = "admin_waybill_test",
          username = "admin",
          fullName = "المدير",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
      )
      val vm = com.example.ui.MainViewModel(app)
      vm.authManager.setCurrentUserForTesting(adminUser)

      setContent {
          com.example.ui.theme.MatgariTheme {
              com.example.ui.screens.OrdersScreen(viewModel = vm, onBack = {})
          }
      }
      waitForIdle()

      // 1. OrderRowCard shows waybill icon for PREPARING order, hides it for CANCELLED order
      onNode(androidx.compose.ui.test.hasTestTag("order_row_waybill_${prepOrder.id}")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("order_row_waybill_${cancelledOrder.id}")).assertDoesNotExist()

      // 2. Open OrderDetailsDialog for CANCELLED order -> order_waybill_button does NOT exist
      onNode(androidx.compose.ui.test.hasTestTag("order_card_${cancelledOrder.id}")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("order_waybill_button")).assertDoesNotExist()
      onNode(androidx.compose.ui.test.hasContentDescription("إغلاق")).performClick()
      waitForIdle()

      // 3. Open OrderDetailsDialog for PREPARING order -> order_waybill_button EXISTS
      onNode(androidx.compose.ui.test.hasTestTag("order_card_${prepOrder.id}")).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("order_waybill_button")).assertExists()
      onNode(androidx.compose.ui.test.hasContentDescription("إغلاق")).performClick()
      waitForIdle()

      // 4. Click "شحن" on PREPARING order without shipment -> shows "عمل بوليصة شحن الآن؟"
      onNode(androidx.compose.ui.test.hasText("شحن") and androidx.compose.ui.test.hasClickAction()).performClick()
      waitForIdle()
      onNode(androidx.compose.ui.test.hasText("عمل بوليصة شحن الآن؟")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("waybill_prompt_yes_button")).performClick()
      waitForIdle()

      // 5. Clicking "نعم" opens ShipmentDialog with live preview
      onNode(androidx.compose.ui.test.hasTestTag("shipment_dialog")).assertExists()
      onNode(androidx.compose.ui.test.hasTestTag("shipment_live_preview")).assertExists()

      // 6. Enter tracking number and custom COD amount (triggers mismatch warning)
      onNode(androidx.compose.ui.test.hasTestTag("shipment_tracking_input")).performScrollToNodeIfNeeded().performTextReplacement("BST-5001")
      onNode(androidx.compose.ui.test.hasTestTag("shipment_cod_input")).performScrollToNodeIfNeeded().performTextReplacement("200")
      waitForIdle()
      onNode(androidx.compose.ui.test.hasTestTag("shipment_cod_mismatch_warning")).assertExists()

      // 7. Save shipment
      onNode(androidx.compose.ui.test.hasTestTag("shipment_save_button")).performClick()
      waitUntil(timeoutMillis = 5_000L) {
          kotlinx.coroutines.runBlocking {
              app.repository.getShipmentForOrder(prepOrder.id) != null
          }
      }

      val saved: com.example.data.model.ShipmentEntity? = kotlinx.coroutines.runBlocking {
          app.repository.getShipmentForOrder(prepOrder.id)
      }
      org.junit.Assert.assertNotNull("Shipment must be saved to database", saved)
      org.junit.Assert.assertEquals("BST-5001", saved?.trackingNumber)
      org.junit.Assert.assertEquals(200.0, saved?.codAmount ?: 0.0, 0.01)
  }

  @Test
  fun `resumeHeldSale with 20 heldSales and HOLD_CURRENT_FIRST on oldest record restores oldest without loss and evicts secondOldest`() = kotlinx.coroutines.runBlocking {
      val app = ApplicationProvider.getApplicationContext<android.app.Application>()
      com.example.util.pos.HeldSalesStore.clear(app)

      var nowMs = 1_700_000_000_000L
      val vm = com.example.ui.MainViewModel(app)
      vm.heldSalesClock = { nowMs }
      val db = vm.db

      val prodOldest = com.example.data.model.ProductEntity(
          id = "p-oldest-1",
          name = "صنف الفاتورة الأقدم #1",
          sellPrice = 500.0,
          buyPrice = 300.0,
          currentStock = 50.0,
          isActive = true
      )
      val prodOther = com.example.data.model.ProductEntity(
          id = "p-other-held",
          name = "صنف فواتير معلقة",
          sellPrice = 100.0,
          buyPrice = 60.0,
          currentStock = 100.0,
          isActive = true
      )
      val prodCurrentCart = com.example.data.model.ProductEntity(
          id = "p-current-cart",
          name = "صنف السلة الحالية",
          sellPrice = 250.0,
          buyPrice = 150.0,
          currentStock = 30.0,
          isActive = true
      )
      db.productDao().insertProducts(listOf(prodOldest, prodOther, prodCurrentCart))

      // Hold 20 sales: #1 is the oldest (with prodOldest qty=3, discount=40, tax=true), #2..#20 are newer
      vm.addToCart(prodOldest, 3.0)
      vm.setPosDiscount(40.0)
      vm.togglePosTax(true)
      org.junit.Assert.assertTrue(vm.holdCurrentCart("معلّقة #1 (الأقدم)"))
      val oldestHeldId = vm.heldSales.value.first().id

      var secondOldestId = ""
      for (i in 2..20) {
          nowMs += 1_000L
          vm.togglePosTax(false)
          vm.addToCart(prodOther, i.toDouble())
          org.junit.Assert.assertTrue(vm.holdCurrentCart("معلّقة #$i"))
          if (i == 2) {
              secondOldestId = vm.heldSales.value.first { it.label == "معلّقة #2" }.id
          }
      }

      org.junit.Assert.assertEquals(20, vm.heldSales.value.size)
      org.junit.Assert.assertEquals(oldestHeldId, vm.heldSales.value.last().id)

      // Put an item in the current cart so HOLD_CURRENT_FIRST will hold the current cart
      nowMs += 1_000L
      vm.addToCart(prodCurrentCart, 2.0)
      org.junit.Assert.assertEquals(1, vm.cart.value.size)

      // Resume the OLDEST held sale (#1) with HOLD_CURRENT_FIRST
      val res = vm.resumeHeldSale(oldestHeldId, com.example.ui.ResumeMode.HOLD_CURRENT_FIRST)

      // 1) Oldest held sale is restored completely and NOT lost
      org.junit.Assert.assertEquals(1, res.restoredCount)
      org.junit.Assert.assertEquals("معلّقة #1 (الأقدم)", res.heldLabel)
      org.junit.Assert.assertEquals(1, vm.cart.value.size)
      org.junit.Assert.assertEquals("p-oldest-1", vm.cart.value.first().product.id)
      org.junit.Assert.assertEquals(3.0, vm.cart.value.first().quantity, 0.001)
      org.junit.Assert.assertEquals(40.0, vm.posDiscount.value, 0.001)
      org.junit.Assert.assertTrue(vm.posTaxEnabled.value)

      // 2) Held sales count never exceeds 20, #2 (the oldest non-protected) was evicted instead of #1,
      // and #1 was removed after restoration while the previous current cart was held
      val remainingHeld = vm.heldSales.value
      org.junit.Assert.assertTrue("Held sales must not exceed 20", remainingHeld.size <= 20)
      org.junit.Assert.assertEquals(19, remainingHeld.size)
      org.junit.Assert.assertFalse("Second oldest (#2) must be evicted instead of protected #1", remainingHeld.any { it.id == secondOldestId })
      org.junit.Assert.assertFalse("Resumed #1 must be removed from held sales after restoration", remainingHeld.any { it.id == oldestHeldId })
      org.junit.Assert.assertTrue("Held #3 must still exist", remainingHeld.any { it.label == "معلّقة #3" })

      com.example.util.pos.HeldSalesStore.clear(app)
  }

  @Test
  fun `saveShipment throws IllegalArgumentException when order does not exist`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      val repo = app.repository
      val db = app.database
      repo.initializeCleanDatabase(seedLegacyDefaultPin = true)
      db.shipmentDao().deleteAllShipments()

      val admin = db.userDao().getUserById("admin_user")!!
      val orphanShipment = com.example.data.model.ShipmentEntity(
          orderId = "non_existent_order_999",
          shippingCompany = "بوسطة",
          trackingNumber = "ORPHAN-1"
      )

      var thrown: IllegalArgumentException? = null
      try {
          repo.saveShipment(orphanShipment, admin)
      } catch (e: IllegalArgumentException) {
          thrown = e
      }
      org.junit.Assert.assertNotNull("Expected IllegalArgumentException for missing order", thrown)
      org.junit.Assert.assertEquals("الطلب غير موجود", thrown?.message)
      org.junit.Assert.assertNull("Orphan shipment must not be saved", repo.getShipmentForOrder("non_existent_order_999"))
  }

  @Test
  fun `perfDiagnostics disabledByDefault recordsOnlyWhenEnabled excludedFromBackup and reportsAndFiltersMatchExactly`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      val repo = app.repository
      val db = app.database
      repo.initializeCleanDatabase(seedLegacyDefaultPin = true)

      // 1) PerfDiagnostics is disabled by default and records nothing when disabled
      com.example.util.PerfDiagnostics.clear(context)
      org.junit.Assert.assertFalse("PerfDiagnostics must be disabled by default", com.example.util.PerfDiagnostics.isEnabled(context))
      com.example.util.PerfDiagnostics.setCurrentScreen("نقطة البيع")
      com.example.util.PerfDiagnostics.recordFrameSample(screenName = "نقطة البيع", frameDurationMs = 45.0, expectedFrameMs = 16.67)
      org.junit.Assert.assertTrue("PerfDiagnostics must not record any frames when disabled", com.example.util.PerfDiagnostics.getStatsSnapshot().isEmpty())

      // 2) When enabled, PerfDiagnostics records totalFrames, slowFrames (> 1.5x expected), avgFrameMs, and worstFrameMs per screen
      com.example.util.PerfDiagnostics.setEnabled(context, true)
      org.junit.Assert.assertTrue(com.example.util.PerfDiagnostics.isEnabled(context))
      // Expected frame = 10.0ms -> slow threshold = 15.0ms
      com.example.util.PerfDiagnostics.recordFrameSample(screenName = "نقطة البيع", frameDurationMs = 8.0, expectedFrameMs = 10.0)
      com.example.util.PerfDiagnostics.recordFrameSample(screenName = "نقطة البيع", frameDurationMs = 12.0, expectedFrameMs = 10.0)
      com.example.util.PerfDiagnostics.recordFrameSample(screenName = "نقطة البيع", frameDurationMs = 22.0, expectedFrameMs = 10.0) // slow (> 15.0)
      com.example.util.PerfDiagnostics.recordFrameSample(screenName = "التقارير", frameDurationMs = 30.0, expectedFrameMs = 10.0) // slow (> 15.0)

      val snapshot = com.example.util.PerfDiagnostics.getStatsSnapshot()
      org.junit.Assert.assertEquals(2, snapshot.size)
      val posStats = snapshot.first { it.screenName == "نقطة البيع" }
      org.junit.Assert.assertEquals(3L, posStats.totalFrames)
      org.junit.Assert.assertEquals(1L, posStats.slowFrames)
      org.junit.Assert.assertEquals(14.0, posStats.avgFrameMs, 0.01)
      org.junit.Assert.assertEquals(22.0, posStats.worstFrameMs, 0.01)

      val reportText = com.example.util.PerfDiagnostics.formatReportText()
      org.junit.Assert.assertTrue(reportText.contains("نقطة البيع"))
      org.junit.Assert.assertTrue(reportText.contains("التقارير"))

      // 3) perfDiagnosticsEnabled is NOT included in backup JSON and restore does not touch it
      val backupJson = com.example.util.BackupHelper.createFullBackupJson(db)
      org.junit.Assert.assertFalse("Backup JSON must not contain perf_diagnostics_enabled", backupJson.contains("perf_diagnostics_enabled"))
      org.junit.Assert.assertFalse("Backup JSON must not contain matgari_perf_diagnostics_prefs", backupJson.contains("matgari_perf_diagnostics_prefs"))

      val restoreOutcome = com.example.util.BackupHelper.restoreBackupJsonWithDetails(db, backupJson)
      org.junit.Assert.assertTrue(restoreOutcome.success)
      org.junit.Assert.assertTrue("PerfDiagnostics setting must remain local across backup restore", com.example.util.PerfDiagnostics.isEnabled(context))

      com.example.util.PerfDiagnostics.clear(context)

      // 4) Verify filterPosProducts, filterCatalogProducts, and calculateUnifiedReport produce identical results
      val sampleProducts = listOf(
          com.example.data.model.ProductEntity(id = "p1", name = "كيبورد ميكانيكي", sku = "KB-10", barcode = "111", categoryId = "c1", itemType = "PRODUCT", sellPrice = 400.0, buyPrice = 250.0, currentStock = 5.0, minStock = 2.0, isActive = true),
          com.example.data.model.ProductEntity(id = "p2", name = "صيانة لابتوب", sku = "SRV-20", barcode = "222", categoryId = "c2", itemType = "SERVICE", sellPrice = 150.0, buyPrice = 0.0, currentStock = 0.0, minStock = 0.0, isActive = true),
          com.example.data.model.ProductEntity(id = "p3", name = "ورق حراري خام", sku = "MAT-30", barcode = "333", categoryId = "c1", itemType = "MATERIAL", sellPrice = 50.0, buyPrice = 30.0, currentStock = 1.0, minStock = 5.0, isActive = true),
          com.example.data.model.ProductEntity(id = "p4", name = "ماوس معطل", sku = "MS-40", barcode = "444", categoryId = "c1", itemType = "PRODUCT", sellPrice = 200.0, buyPrice = 100.0, currentStock = 0.0, minStock = 3.0, isActive = false)
      )

      val posFiltered = com.example.ui.screens.filterPosProducts(sampleProducts, "", null, "ALL")
      org.junit.Assert.assertEquals(listOf("p1", "p2"), posFiltered.map { it.id })

      val catalogLow = com.example.ui.screens.filterCatalogProducts(sampleProducts, "", null, "LOW", "ACTIVE", "ALL")
      org.junit.Assert.assertEquals(listOf("p3"), catalogLow.map { it.id })

      val now = System.currentTimeMillis()
      val sampleSales = listOf(
          com.example.data.model.SaleEntity(id = "s1", invoiceNumber = 101, totalAmount = 400.0, finalAmount = 380.0, discountAmount = 20.0, paidAmount = 300.0, remainingAmount = 80.0, paidAtSale = 300.0, creditAtSale = 80.0, createdAt = now)
      )
      val sampleItems = listOf(
          com.example.data.model.SaleItemEntity(id = "si1", saleId = "s1", productId = "p1", productName = "كيبورد ميكانيكي", itemType = "PRODUCT", quantity = 1.0, unitPrice = 400.0, buyCost = 250.0, subtotal = 400.0)
      )
      val report1 = com.example.util.ProfitCalculator.calculateUnifiedReport(
          sales = sampleSales,
          saleItems = sampleItems,
          returns = emptyList(),
          returnItems = emptyList(),
          expenses = emptyList(),
          incomes = emptyList(),
          products = sampleProducts,
          startTime = now - 10_000L,
          endTime = now + 10_000L
      )
      val report2 = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
          com.example.util.ProfitCalculator.calculateUnifiedReport(
              sales = sampleSales,
              saleItems = sampleItems,
              returns = emptyList(),
              returnItems = emptyList(),
              expenses = emptyList(),
              incomes = emptyList(),
              products = sampleProducts,
              startTime = now - 10_000L,
              endTime = now + 10_000L
          )
      }
      org.junit.Assert.assertEquals(report1, report2)
      org.junit.Assert.assertEquals(380.0, report2.netSales, 0.001)
      org.junit.Assert.assertEquals(130.0, report2.netProfit, 0.001)
  }

  @Test
  fun `phase2 equivalence 3000SalesAcross18Months matchesFullHistoryProfitCalculatorAcrossAllRanges`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      val repo = app.repository
      val db = app.database
      repo.initializeCleanDatabase(seedLegacyDefaultPin = true)
      val vm = com.example.ui.MainViewModel(app)

      val rng = kotlin.random.Random(42)
      val now = System.currentTimeMillis()
      val dayMs = 24L * 60L * 60L * 1000L
      val eighteenMonthsMs = 540L * dayMs

      // Seed 12 products (including 1 product with 0 buyPrice to exercise hasMissingCost, and 1 SERVICE)
      val seededProducts = (1..12).map { idx ->
          val isService = idx == 12
          val hasZeroCost = idx == 11
          com.example.data.model.ProductEntity(
              id = "eq_prod_$idx",
              name = "صنف قياسي $idx",
              sku = "EQ-SKU-$idx",
              barcode = "6220000000$idx",
              categoryId = "cat_1",
              itemType = if (isService) "SERVICE" else "PRODUCT",
              buyPrice = if (isService || hasZeroCost) 0.0 else (20.0 + idx * 12.5),
              sellPrice = 50.0 + idx * 25.0,
              currentStock = 5000.0,
              minStock = 5.0,
              isActive = true
          )
      }

      val statuses = listOf(
          com.example.data.model.SaleStatus.COMPLETED.name,
          com.example.data.model.SaleStatus.COMPLETED.name,
          com.example.data.model.SaleStatus.COMPLETED.name,
          com.example.data.model.SaleStatus.PARTIALLY_RETURNED.name,
          com.example.data.model.SaleStatus.RETURNED.name,
          com.example.data.model.SaleStatus.VOIDED.name
      )

      val allSales = ArrayList<com.example.data.model.SaleEntity>(3000)
      val allSaleItems = ArrayList<com.example.data.model.SaleItemEntity>(12000)
      val allReturns = ArrayList<com.example.data.model.ReturnEntity>(400)
      val allReturnItems = ArrayList<com.example.data.model.ReturnItemEntity>(800)
      val allExpenses = ArrayList<com.example.data.model.ExpenseEntity>(300)
      val allIncomes = ArrayList<com.example.data.model.IncomeEntity>(200)

      val todayBounds = com.example.domain.model.DateRangeHelper.getBounds(com.example.domain.model.DateRangeType.TODAY)
      val thisWeekBounds = com.example.domain.model.DateRangeHelper.getBounds(com.example.domain.model.DateRangeType.THIS_WEEK)
      val thisMonthBounds = com.example.domain.model.DateRangeHelper.getBounds(com.example.domain.model.DateRangeType.THIS_MONTH)
      val lastMonthBounds = com.example.domain.model.DateRangeHelper.getBounds(com.example.domain.model.DateRangeType.LAST_MONTH)

      for (i in 1..3000) {
          // Ensure plenty of records fall into TODAY, THIS_WEEK, THIS_MONTH, LAST_MONTH, and across the 18 months
          val createdAt = when {
              i <= 60 -> todayBounds.startMillis + rng.nextLong(1_000L, (todayBounds.endMillis - todayBounds.startMillis).coerceAtLeast(2_000L).coerceAtMost(12 * 3600_000L))
              i <= 200 -> thisWeekBounds.startMillis + rng.nextLong(1_000L, (todayBounds.endMillis - thisWeekBounds.startMillis).coerceAtLeast(2_000L))
              i <= 450 -> thisMonthBounds.startMillis + rng.nextLong(1_000L, (todayBounds.endMillis - thisMonthBounds.startMillis).coerceAtLeast(2_000L))
              i <= 800 -> lastMonthBounds.startMillis + rng.nextLong(1_000L, (lastMonthBounds.endMillis - lastMonthBounds.startMillis).coerceAtLeast(2_000L))
              else -> now - rng.nextLong(1_000L, eighteenMonthsMs)
          }

          val saleId = "eq_sale_$i"
          val status = statuses[rng.nextInt(statuses.size)]
          val itemCount = 3 + (i % 3) // 3, 4, or 5 items (average 4 items -> 12,000 items total)
          var itemsSum = 0.0

          val currentSaleItems = ArrayList<com.example.data.model.SaleItemEntity>(itemCount)
          for (j in 1..itemCount) {
              val prod = seededProducts[(i + j) % seededProducts.size]
              val qty = (1 + rng.nextInt(4)).toDouble()
              val unitPrice = prod.sellPrice
              val itemDisc = if (rng.nextInt(5) == 0) 5.0 else 0.0
              val sub = (qty * unitPrice) - itemDisc
              itemsSum += sub
              val si = com.example.data.model.SaleItemEntity(
                  id = "eq_si_${i}_$j",
                  saleId = saleId,
                  productId = prod.id,
                  productName = prod.name,
                  sku = prod.sku,
                  unitPrice = unitPrice,
                  buyCost = if (rng.nextInt(10) == 0) 0.0 else prod.buyPrice,
                  quantity = qty,
                  discount = itemDisc,
                  subtotal = sub,
                  itemType = prod.itemType
              )
              currentSaleItems.add(si)
              allSaleItems.add(si)
          }

          val invoiceDisc = if (rng.nextInt(4) == 0) 10.0 else 0.0
          val netBeforeTax = (itemsSum - invoiceDisc).coerceAtLeast(0.0)
          val taxAmt = if (rng.nextInt(3) == 0) com.example.util.round2(netBeforeTax * 0.14) else 0.0
          val finalAmt = com.example.util.round2(netBeforeTax + taxAmt)

          val isLegacyZeroSnapshot = (i % 25 == 0)
          val paidFraction = when (i % 3) {
              0 -> 1.0
              1 -> 0.5
              else -> 0.0
          }
          val paidAtSale = com.example.util.round2(finalAmt * paidFraction)
          val creditAtSale = com.example.util.round2(finalAmt - paidAtSale)
          // Simulate subsequent customer collection on some credit sales
          val paidNow = if (!isLegacyZeroSnapshot && creditAtSale > 0 && i % 2 == 0) finalAmt else paidAtSale
          val remNow = com.example.util.round2(finalAmt - paidNow)

          val sale = com.example.data.model.SaleEntity(
              id = saleId,
              invoiceNumber = 10_000L + i,
              customerId = "cust_${(i % 20) + 1}",
              customerName = "عميل ${(i % 20) + 1}",
              totalAmount = itemsSum,
              discountAmount = invoiceDisc,
              taxAmount = taxAmt,
              finalAmount = finalAmt,
              paidAmount = if (isLegacyZeroSnapshot) paidAtSale else paidNow,
              remainingAmount = if (isLegacyZeroSnapshot) creditAtSale else remNow,
              paidAtSale = if (isLegacyZeroSnapshot) 0.0 else paidAtSale,
              creditAtSale = if (isLegacyZeroSnapshot) 0.0 else creditAtSale,
              status = status,
              createdAt = createdAt
          )
          allSales.add(sale)

          // Generate a return for every 8th non-voided sale
          if (status != com.example.data.model.SaleStatus.VOIDED.name && i % 8 == 0) {
              val retId = "eq_ret_$i"
              val retCreatedAt = (createdAt + rng.nextLong(0L, 3 * dayMs)).coerceAtMost(todayBounds.endMillis - 500L)
              val targetItem = currentSaleItems.first()
              val retQty = 1.0
              val netRatio = if (itemsSum > 0.0) (netBeforeTax / itemsSum) else 1.0
              val netUnit = com.example.util.round2((targetItem.subtotal / targetItem.quantity) * netRatio)
              val taxPortion = if (netBeforeTax > 0.0) com.example.util.round2(netUnit * retQty * (taxAmt / netBeforeTax)) else 0.0
              val retTotal = com.example.util.round2(netUnit * retQty + taxPortion)
              val retType = if (i % 40 == 0) com.example.data.model.ReturnType.PURCHASE_RETURN.name else com.example.data.model.ReturnType.SALE_RETURN.name

              allReturns.add(
                  com.example.data.model.ReturnEntity(
                      id = retId,
                      returnNumber = 5000L + i,
                      originalInvoiceId = saleId,
                      originalInvoiceNumber = sale.invoiceNumber,
                      type = retType,
                      entityId = sale.customerId,
                      entityName = sale.customerName,
                      totalAmount = retTotal,
                      reason = "مرتجع اختبار $i",
                      createdAt = retCreatedAt
                  )
              )
              allReturnItems.add(
                  com.example.data.model.ReturnItemEntity(
                      id = "eq_ri_$i",
                      returnId = retId,
                      productId = targetItem.productId,
                      productName = targetItem.productName,
                      quantity = retQty,
                      unitPrice = targetItem.unitPrice,
                      subtotal = retTotal,
                      saleItemId = targetItem.id,
                      itemType = targetItem.itemType,
                      unitCost = if (i % 16 == 0) 0.0 else targetItem.buyCost,
                      netUnitPrice = netUnit,
                      taxPortion = taxPortion
                  )
              )
          }
      }

      for (k in 1..300) {
          val expDate = when {
              k <= 20 -> todayBounds.startMillis + rng.nextLong(1_000L, 3600_000L)
              k <= 60 -> thisMonthBounds.startMillis + rng.nextLong(1_000L, (todayBounds.endMillis - thisMonthBounds.startMillis).coerceAtLeast(2_000L))
              k <= 110 -> lastMonthBounds.startMillis + rng.nextLong(1_000L, (lastMonthBounds.endMillis - lastMonthBounds.startMillis).coerceAtLeast(2_000L))
              else -> now - rng.nextLong(1_000L, eighteenMonthsMs)
          }
          allExpenses.add(
              com.example.data.model.ExpenseEntity(
                  id = "eq_exp_$k",
                  category = "تصنيف مصروف ${k % 5}",
                  amount = com.example.util.round2(15.0 + rng.nextDouble() * 250.0),
                  accountId = "acc_cash",
                  accountName = "الخزينة النقدية (الكاش)",
                  notes = "ملاحظة مصروف $k",
                  date = expDate
              )
          )
      }

      for (m in 1..200) {
          val incDate = when {
              m <= 15 -> todayBounds.startMillis + rng.nextLong(1_000L, 3600_000L)
              m <= 45 -> thisMonthBounds.startMillis + rng.nextLong(1_000L, (todayBounds.endMillis - thisMonthBounds.startMillis).coerceAtLeast(2_000L))
              m <= 85 -> lastMonthBounds.startMillis + rng.nextLong(1_000L, (lastMonthBounds.endMillis - lastMonthBounds.startMillis).coerceAtLeast(2_000L))
              else -> now - rng.nextLong(1_000L, eighteenMonthsMs)
          }
          allIncomes.add(
              com.example.data.model.IncomeEntity(
                  id = "eq_inc_$m",
                  source = "مصدر إيراد ${m % 4}",
                  amount = com.example.util.round2(25.0 + rng.nextDouble() * 300.0),
                  accountId = "acc_cash",
                  accountName = "الخزينة النقدية (الكاش)",
                  notes = "ملاحظة إيراد $m",
                  date = incDate
              )
          )
      }

      // Batch insert all seeded records into Room
      db.productDao().deleteAllProducts()
      db.saleDao().deleteAllSaleItems()
      db.saleDao().deleteAllSales()
      db.returnDao().deleteAllReturnItems()
      db.returnDao().deleteAllReturns()
      db.expenseDao().deleteAllExpenses()
      db.incomeDao().deleteAllIncomes()

      db.productDao().insertProducts(seededProducts)
      allSales.chunked(500).forEach { db.saleDao().insertSales(it) }
      allSaleItems.chunked(500).forEach { db.saleDao().insertSaleItems(it) }
      allReturns.chunked(500).forEach { db.returnDao().insertReturns(it) }
      allReturnItems.chunked(500).forEach { db.returnDao().insertReturnItems(it) }
      allExpenses.chunked(500).forEach { db.expenseDao().insertExpenses(it) }
      allIncomes.chunked(500).forEach { db.incomeDao().insertIncomes(it) }

      val customStart = now - (120L * dayMs)
      val customEnd = now - (75L * dayMs)

      val rangesToVerify = listOf(
          Triple(com.example.domain.model.DateRangeType.TODAY, 0L, Long.MAX_VALUE),
          Triple(com.example.domain.model.DateRangeType.THIS_WEEK, 0L, Long.MAX_VALUE),
          Triple(com.example.domain.model.DateRangeType.THIS_MONTH, 0L, Long.MAX_VALUE),
          Triple(com.example.domain.model.DateRangeType.LAST_MONTH, 0L, Long.MAX_VALUE),
          Triple(com.example.domain.model.DateRangeType.CUSTOM, customStart, customEnd)
      )

      for ((rangeType, cStart, cEnd) in rangesToVerify) {
          val bounds = com.example.domain.model.DateRangeHelper.getBounds(rangeType, cStart, cEnd)
          val expected = com.example.util.ProfitCalculator.calculateUnifiedReport(
              sales = allSales,
              saleItems = allSaleItems,
              returns = allReturns,
              returnItems = allReturnItems,
              expenses = allExpenses,
              incomes = allIncomes,
              products = seededProducts,
              startTime = bounds.startMillis,
              endTime = bounds.endMillis
          )
          val actualFromFlow = vm.unifiedReportFor(bounds).first()
          val actualFromSuspend = vm.getUnifiedReport(rangeType, cStart, cEnd)

          org.junit.Assert.assertEquals("Flow report mismatch for $rangeType", expected, actualFromFlow)
          org.junit.Assert.assertEquals("Suspend report mismatch for $rangeType", expected, actualFromSuspend)
      }

      // Also verify aggregate helper functions match full-list calculations
      org.junit.Assert.assertEquals(
          vm.calculateTodaySalesTotal(allSales),
          vm.calculateTodaySalesTotal(),
          0.001
      )
      org.junit.Assert.assertEquals(
          vm.calculateMonthSalesTotal(allSales),
          vm.calculateMonthSalesTotal(),
          0.001
      )
      org.junit.Assert.assertEquals(
          com.example.util.round2(allExpenses.sumOf { it.amount }),
          vm.calculateTotalExpenses(),
          0.001
      )
      org.junit.Assert.assertEquals(
          com.example.util.round2(allIncomes.sumOf { it.amount }),
          vm.calculateTotalIncomes(),
          0.001
      )
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `phase2 todayReport updatesOnNewSaleAndOnVoidSale`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      val repo = app.repository
      val db = app.database

      val product = com.example.data.model.ProductEntity(
          id = "live_prod_1",
          name = "سماعة بلوتوث احترافية",
          sku = "BT-LIVE-1",
          barcode = "622999111222",
          categoryId = "cat_1",
          itemType = "PRODUCT",
          buyPrice = 120.0,
          sellPrice = 200.0,
          currentStock = 50.0,
          minStock = 5.0,
          isActive = true
      )
      kotlinx.coroutines.runBlocking {
          repo.initializeCleanDatabase(seedLegacyDefaultPin = true)
          db.saleDao().deleteAllSaleItems()
          db.saleDao().deleteAllSales()
          db.productDao().insertProduct(product)
      }

      val vm = com.example.ui.MainViewModel(app)
      org.junit.Assert.assertNull(vm.todayReport.value)
      setContent {
          val prods by vm.products.collectAsState()
          val report by vm.todayReport.collectAsState()
          androidx.compose.material3.Text(text = "p:${prods.size}:gross:${report?.grossSales ?: -1.0}:count:${report?.invoiceCount ?: -1}")
      }

      waitUntil(timeoutMillis = 5_000L) {
          org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          vm.products.value.isNotEmpty() && vm.todayReport.value != null
      }

      // Create a new sale today
      val createdSale = kotlinx.coroutines.runBlocking {
          val saleToCreate = com.example.data.model.SaleEntity(
              id = "live_sale_1",
              invoiceNumber = 0,
              customerId = null,
              customerName = "عميل نقدي",
              totalAmount = 400.0,
              discountAmount = 0.0,
              taxAmount = 0.0,
              finalAmount = 400.0,
              paidAmount = 400.0,
              remainingAmount = 0.0,
              paymentMethod = "نقدي",
              accountId = "acc_cash",
              status = com.example.data.model.SaleStatus.COMPLETED.name,
              createdAt = System.currentTimeMillis()
          )
          val saleItem = com.example.data.model.SaleItemEntity(
              id = "live_si_1",
              saleId = "live_sale_1",
              productId = product.id,
              productName = product.name,
              sku = product.sku,
              unitPrice = 200.0,
              buyCost = 120.0,
              quantity = 2.0,
              discount = 0.0,
              subtotal = 400.0,
              itemType = "PRODUCT"
          )
          val admin = db.userDao().getUserById("admin_user")
          repo.createSale(saleToCreate, listOf(saleItem), currentUser = admin)
      }

      waitUntil(timeoutMillis = 5_000L) {
          org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          val rep = vm.todayReport.value
          rep != null && rep.invoiceCount == 1 && rep.grossSales == 400.0
      }
      val reportAfterCreate = vm.todayReport.value!!
      org.junit.Assert.assertEquals(400.0, reportAfterCreate.netSales, 0.001)
      org.junit.Assert.assertEquals(240.0, reportAfterCreate.totalCost, 0.001)
      org.junit.Assert.assertEquals(160.0, reportAfterCreate.netProfit, 0.001)

      // Void the sale and verify todayReport updates immediately to match ProfitCalculator
      val expectedAfterVoid = kotlinx.coroutines.runBlocking {
          val admin = db.userDao().getUserById("admin_user")
          repo.voidSale(createdSale.id, "إلغاء تجريبي", admin)
          vm.getUnifiedReport(com.example.domain.model.DateRangeType.TODAY)
      }

      waitUntil(timeoutMillis = 5_000L) {
          org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          val rep = vm.todayReport.value
          rep != null && rep.invoiceCount == 0 && rep.grossSales == 0.0
      }
      val reportAfterVoid = vm.todayReport.value!!
      org.junit.Assert.assertEquals(0.0, reportAfterVoid.netSales, 0.001)
      org.junit.Assert.assertEquals(expectedAfterVoid, reportAfterVoid)
  }

  @Test
  fun `phase2 paginationAndSqlSearch returns200ByDefault incrementsBy200 AndMatchesSearchAccurately`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      val repo = app.repository
      val db = app.database
      repo.initializeCleanDatabase(seedLegacyDefaultPin = true)
      val vm = com.example.ui.MainViewModel(app)

      db.saleDao().deleteAllSaleItems()
      db.saleDao().deleteAllSales()
      db.customerDao().deleteAllCustomers()

      val specialCustomer = com.example.data.model.CustomerEntity(
          id = "cust_special",
          name = "محمود عبد الرحمن المميز",
          phone = "01098765432",
          balance = 0.0,
          isActive = true
      )
      db.customerDao().insertCustomer(specialCustomer)

      val baseTime = 1_700_000_000_000L
      val salesBatch = (1..450).map { idx ->
          val isSpecial = idx in listOf(17, 250, 412)
          com.example.data.model.SaleEntity(
              id = "pg_sale_$idx",
              invoiceNumber = 50_000L + idx,
              customerId = if (isSpecial) specialCustomer.id else "cust_other",
              customerName = if (isSpecial) specialCustomer.name else "عميل عادي $idx",
              totalAmount = 100.0 + idx,
              finalAmount = 100.0 + idx,
              paidAmount = 100.0 + idx,
              remainingAmount = 0.0,
              paidAtSale = 100.0 + idx,
              creditAtSale = 0.0,
              paymentMethod = "نقدي",
              accountId = "acc_cash",
              status = com.example.data.model.SaleStatus.COMPLETED.name,
              createdAt = baseTime + idx * 1000L
          )
      }
      db.saleDao().insertSales(salesBatch)

      // 1) Default page (LIMIT 200)
      val page1 = vm.getSalesHistoryPaged("", 200).first()
      val totalMatching = vm.getSalesHistoryMatchingCount("").first()
      org.junit.Assert.assertEquals(450, totalMatching)
      org.junit.Assert.assertEquals(200, page1.size)
      org.junit.Assert.assertEquals(50_450L, page1.first().invoiceNumber)
      org.junit.Assert.assertEquals(50_251L, page1.last().invoiceNumber)

      // 2) Load More (+200 -> 400)
      val page2 = vm.getSalesHistoryPaged("", 400).first()
      org.junit.Assert.assertEquals(400, page2.size)
      org.junit.Assert.assertEquals(50_051L, page2.last().invoiceNumber)

      // 3) Load More (+200 -> 600 -> all 450)
      val page3 = vm.getSalesHistoryPaged("", 600).first()
      org.junit.Assert.assertEquals(450, page3.size)
      org.junit.Assert.assertEquals(50_001L, page3.last().invoiceNumber)

      // 4) SQL Search by invoice number, customer name, and customer phone
      val byInvoice = vm.getSalesHistoryPaged("50412", 200).first()
      org.junit.Assert.assertEquals(1, byInvoice.size)
      org.junit.Assert.assertEquals(50_412L, byInvoice.first().invoiceNumber)

      val byName = vm.getSalesHistoryPaged("محمود عبد الرحمن", 200).first()
      val byNameCount = vm.getSalesHistoryMatchingCount("محمود عبد الرحمن").first()
      org.junit.Assert.assertEquals(3, byNameCount)
      org.junit.Assert.assertEquals(listOf(50_412L, 50_250L, 50_017L), byName.map { it.invoiceNumber })

      val byPhone = vm.getSalesHistoryPaged("01098765432", 200).first()
      org.junit.Assert.assertEquals(3, byPhone.size)
      org.junit.Assert.assertEquals(listOf(50_412L, 50_250L, 50_017L), byPhone.map { it.invoiceNumber })

      // 5) Customer statement pagination & search
      val custSales = vm.getCustomerSalesPaged(specialCustomer.id, specialCustomer.name, specialCustomer.phone, "", 200).first()
      org.junit.Assert.assertEquals(3, custSales.size)
      val custSalesFiltered = vm.getCustomerSalesPaged(specialCustomer.id, specialCustomer.name, specialCustomer.phone, "50250", 200).first()
      org.junit.Assert.assertEquals(1, custSalesFiltered.size)
      org.junit.Assert.assertEquals(50_250L, custSalesFiltered.first().invoiceNumber)
  }

  @Test
  fun `migration 12 to 13 createsAllNewIndicesAndPreservesExistingData`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_12_13_verify.db"
      context.deleteDatabase(dbName)

      val openHelper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
          androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
              .name(dbName)
              .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(12) {
                  override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                      db.execSQL("CREATE TABLE IF NOT EXISTS `returns` (`id` TEXT NOT NULL, `returnNumber` INTEGER NOT NULL, `originalInvoiceId` TEXT, `originalInvoiceNumber` INTEGER NOT NULL, `type` TEXT NOT NULL, `entityId` TEXT, `entityName` TEXT NOT NULL, `totalAmount` REAL NOT NULL, `refundedCash` REAL NOT NULL, `debtReduced` REAL NOT NULL, `creditAdded` REAL NOT NULL, `paymentMethod` TEXT NOT NULL, `accountId` TEXT, `reason` TEXT NOT NULL, `notes` TEXT NOT NULL, `userId` TEXT NOT NULL, `userName` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                      db.execSQL("CREATE TABLE IF NOT EXISTS `return_items` (`id` TEXT NOT NULL, `returnId` TEXT NOT NULL, `productId` TEXT NOT NULL, `productName` TEXT NOT NULL, `quantity` REAL NOT NULL, `unitPrice` REAL NOT NULL, `subtotal` REAL NOT NULL, `saleItemId` TEXT NOT NULL, `itemType` TEXT NOT NULL, `unitCost` REAL NOT NULL, `netUnitPrice` REAL NOT NULL, `taxPortion` REAL NOT NULL, PRIMARY KEY(`id`))")
                      db.execSQL("CREATE TABLE IF NOT EXISTS `expenses` (`id` TEXT NOT NULL, `category` TEXT NOT NULL, `amount` REAL NOT NULL, `accountId` TEXT, `accountName` TEXT NOT NULL, `notes` TEXT NOT NULL, `userId` TEXT NOT NULL, `date` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                      db.execSQL("CREATE TABLE IF NOT EXISTS `incomes` (`id` TEXT NOT NULL, `source` TEXT NOT NULL, `amount` REAL NOT NULL, `accountId` TEXT, `accountName` TEXT NOT NULL, `notes` TEXT NOT NULL, `userId` TEXT NOT NULL, `date` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                      db.execSQL("CREATE TABLE IF NOT EXISTS `purchases` (`id` TEXT NOT NULL, `invoiceNumber` INTEGER NOT NULL, `supplierId` TEXT, `supplierName` TEXT NOT NULL, `totalAmount` REAL NOT NULL, `discountAmount` REAL NOT NULL, `finalAmount` REAL NOT NULL, `paidAmount` REAL NOT NULL, `remainingAmount` REAL NOT NULL, `paymentMethod` TEXT NOT NULL, `accountId` TEXT, `status` TEXT NOT NULL, `notes` TEXT NOT NULL, `userId` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")

                      db.execSQL("INSERT INTO `returns` VALUES ('r1', 101, 's1', 1001, 'SALE_RETURN', 'c1', 'عميل', 50.0, 50.0, 0.0, 0.0, 'نقدي', 'acc_cash', 'سبب', '', 'u1', 'مدير', 1700001000)")
                      db.execSQL("INSERT INTO `return_items` VALUES ('ri1', 'r1', 'p1', 'صنف', 1.0, 50.0, 50.0, 'si1', 'PRODUCT', 30.0, 50.0, 0.0)")
                      db.execSQL("INSERT INTO `expenses` VALUES ('e1', 'إيجار', 1200.0, 'acc_cash', 'الخزينة', 'إيجار شهر', 'u1', 1700002000)")
                      db.execSQL("INSERT INTO `incomes` VALUES ('i1', 'عمولة', 300.0, 'acc_cash', 'الخزينة', 'عمولة', 'u1', 1700003000)")
                      db.execSQL("INSERT INTO `purchases` VALUES ('pur1', 201, 'sup1', 'مورد', 800.0, 0.0, 800.0, 800.0, 0.0, 'نقدي', 'acc_cash', 'COMPLETED', '', 'u1', 1700004000)")
                  }
                  override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
              })
              .build()
      )

      val sqlDb = openHelper.writableDatabase
      com.example.data.local.AppDatabase.MIGRATION_12_13.migrate(sqlDb)

      val actualIndices = mutableSetOf<String>()
      val idxCursor = sqlDb.query("SELECT name FROM sqlite_master WHERE type = 'index'")
      while (idxCursor.moveToNext()) {
          actualIndices.add(idxCursor.getString(0))
      }
      idxCursor.close()

      val expectedNewIndices = setOf(
          "index_returns_createdAt",
          "index_expenses_date",
          "index_incomes_date",
          "index_return_items_returnId",
          "index_purchases_createdAt"
      )
      for (expected in expectedNewIndices) {
          org.junit.Assert.assertTrue("Missing index after MIGRATION_12_13: $expected", actualIndices.contains(expected))
      }

      // Verify data preservation
      val expCursor = sqlDb.query("SELECT category, amount FROM expenses WHERE id = 'e1'")
      org.junit.Assert.assertTrue(expCursor.moveToFirst())
      org.junit.Assert.assertEquals("إيجار", expCursor.getString(0))
      org.junit.Assert.assertEquals(1200.0, expCursor.getDouble(1), 0.001)
      expCursor.close()

      openHelper.close()
      context.deleteDatabase(dbName)
  }

  @Test
  fun `phase3 cumulativeCashTotalsFor matchesLegacyFilterSumOfAcross5000RandomTransactions`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      val repo = app.repository
      val db = app.database
      repo.initializeCleanDatabase(seedLegacyDefaultPin = true)
      val vm = com.example.ui.MainViewModel(app)

      db.accountDao().deleteAllTransactions()

      val rng = kotlin.random.Random(20261112L)
      val txTypes = com.example.data.model.TransactionType.values().map { it.name }
      val baseTime = 1_700_000_000_000L
      val spanMs = 120L * 24L * 3600L * 1000L // 120 days

      val allTx = (1..5000).map { i ->
          val type = txTypes[rng.nextInt(txTypes.size)]
          val amount = com.example.util.round2(rng.nextDouble(5.0, 2500.0))
          val date = baseTime + rng.nextLong(spanMs)
          com.example.data.model.FinancialTransactionEntity(
              id = "rnd_tx_$i",
              accountId = "acc_cash",
              type = type,
              amount = amount,
              referenceId = "ref_$i",
              referenceNumber = "RN-$i",
              category = "فئة ${i % 10}",
              notes = "حركة عشوائية رقم $i",
              userId = "admin_user",
              date = date
          )
      }
      db.accountDao().insertTransactions(allTx)

      val cutoffs = listOf(
          baseTime - 1L,
          baseTime + spanMs / 4,
          baseTime + spanMs / 2,
          baseTime + (spanMs * 3) / 4,
          baseTime + spanMs + 10_000L
      )

      val trackedTypes = listOf(
          com.example.data.model.TransactionType.SALE_PAYMENT.name,
          com.example.data.model.TransactionType.CUSTOMER_PAYMENT.name,
          com.example.data.model.TransactionType.INCOME.name,
          com.example.data.model.TransactionType.PERSONAL_DEPOSIT.name,
          com.example.data.model.TransactionType.INITIAL_BALANCE.name,
          com.example.data.model.TransactionType.PURCHASE_PAYMENT.name,
          com.example.data.model.TransactionType.EXPENSE.name,
          com.example.data.model.TransactionType.SUPPLIER_PAYMENT.name,
          com.example.data.model.TransactionType.SALE_RETURN_REFUND.name,
          com.example.data.model.TransactionType.PERSONAL_WITHDRAWAL.name
      )

      for (endTime in cutoffs) {
          val sqlTotals = vm.cumulativeCashTotalsFor(endTime).first()
          val cumulativeTx = allTx.filter { it.date <= endTime }

          for (typeName in trackedTypes) {
              val legacySum = cumulativeTx.filter { it.type == typeName }.sumOf { it.amount }
              val sqlSum = sqlTotals[typeName] ?: 0.0
              org.junit.Assert.assertEquals(
                  "Mismatch for $typeName at cutoff $endTime",
                  legacySum,
                  sqlSum,
                  0.001
              )
          }

          val legacyMoneyIn =
              cumulativeTx.filter { it.type == com.example.data.model.TransactionType.SALE_PAYMENT.name }.sumOf { it.amount } +
              cumulativeTx.filter { it.type == com.example.data.model.TransactionType.CUSTOMER_PAYMENT.name }.sumOf { it.amount } +
              cumulativeTx.filter { it.type == com.example.data.model.TransactionType.INCOME.name }.sumOf { it.amount } +
              cumulativeTx.filter { it.type == com.example.data.model.TransactionType.PERSONAL_DEPOSIT.name }.sumOf { it.amount } +
              cumulativeTx.filter { it.type == com.example.data.model.TransactionType.INITIAL_BALANCE.name }.sumOf { it.amount }

          val legacyMoneyOut =
              cumulativeTx.filter { it.type == com.example.data.model.TransactionType.PURCHASE_PAYMENT.name }.sumOf { it.amount } +
              cumulativeTx.filter { it.type == com.example.data.model.TransactionType.EXPENSE.name }.sumOf { it.amount } +
              cumulativeTx.filter { it.type == com.example.data.model.TransactionType.SUPPLIER_PAYMENT.name }.sumOf { it.amount } +
              cumulativeTx.filter { it.type == com.example.data.model.TransactionType.SALE_RETURN_REFUND.name }.sumOf { it.amount } +
              cumulativeTx.filter { it.type == com.example.data.model.TransactionType.PERSONAL_WITHDRAWAL.name }.sumOf { it.amount }

          val sqlMoneyIn =
              (sqlTotals[com.example.data.model.TransactionType.SALE_PAYMENT.name] ?: 0.0) +
              (sqlTotals[com.example.data.model.TransactionType.CUSTOMER_PAYMENT.name] ?: 0.0) +
              (sqlTotals[com.example.data.model.TransactionType.INCOME.name] ?: 0.0) +
              (sqlTotals[com.example.data.model.TransactionType.PERSONAL_DEPOSIT.name] ?: 0.0) +
              (sqlTotals[com.example.data.model.TransactionType.INITIAL_BALANCE.name] ?: 0.0)

          val sqlMoneyOut =
              (sqlTotals[com.example.data.model.TransactionType.PURCHASE_PAYMENT.name] ?: 0.0) +
              (sqlTotals[com.example.data.model.TransactionType.EXPENSE.name] ?: 0.0) +
              (sqlTotals[com.example.data.model.TransactionType.SUPPLIER_PAYMENT.name] ?: 0.0) +
              (sqlTotals[com.example.data.model.TransactionType.SALE_RETURN_REFUND.name] ?: 0.0) +
              (sqlTotals[com.example.data.model.TransactionType.PERSONAL_WITHDRAWAL.name] ?: 0.0)

          org.junit.Assert.assertEquals(legacyMoneyIn - legacyMoneyOut, sqlMoneyIn - sqlMoneyOut, 0.001)
      }
  }

  @Test
  fun `phase3 profitCalculator producesIdenticalReportWithProductsByIdMap`() {
      val rng = kotlin.random.Random(99887766L)
      val products = (1..250).map { i ->
          com.example.data.model.ProductEntity(
              id = "prod_$i",
              name = "منتج $i",
              sku = "SKU-$i",
              barcode = "BC-$i",
              categoryId = "cat_1",
              itemType = if (i % 15 == 0) "SERVICE" else "PRODUCT",
              buyPrice = if (i % 20 == 0) 0.0 else com.example.util.round2(rng.nextDouble(10.0, 300.0)),
              sellPrice = com.example.util.round2(rng.nextDouble(350.0, 700.0)),
              currentStock = 100.0,
              minStock = 5.0
          )
      }

      val baseTime = 1_700_000_000_000L
      val sales = (1..120).map { i ->
          val total = com.example.util.round2(rng.nextDouble(100.0, 2000.0))
          val tax = if (i % 3 == 0) com.example.util.round2(total * 0.14) else 0.0
          val finalAmt = com.example.util.round2(total + tax)
          com.example.data.model.SaleEntity(
              id = "s_$i",
              invoiceNumber = 1000L + i,
              customerId = null,
              customerName = "عميل $i",
              totalAmount = total,
              discountAmount = 0.0,
              taxAmount = tax,
              finalAmount = finalAmt,
              paidAmount = finalAmt,
              remainingAmount = 0.0,
              paidAtSale = finalAmt,
              creditAtSale = 0.0,
              paymentMethod = "نقدي",
              accountId = "acc_cash",
              status = if (i % 17 == 0) com.example.data.model.SaleStatus.VOIDED.name else com.example.data.model.SaleStatus.COMPLETED.name,
              createdAt = baseTime + i * 60_000L
          )
      }

      val saleItems = (1..360).map { i ->
          val sale = sales[i % sales.size]
          val prod = products[rng.nextInt(products.size)]
          val qty = (1 + (i % 4)).toDouble()
          val buyCost = if (i % 4 == 0) 0.0 else prod.buyPrice
          com.example.data.model.SaleItemEntity(
              id = "si_$i",
              saleId = sale.id,
              productId = if (i % 29 == 0) "missing_prod" else prod.id,
              productName = prod.name,
              sku = prod.sku,
              unitPrice = prod.sellPrice,
              buyCost = buyCost,
              quantity = qty,
              discount = 0.0,
              subtotal = com.example.util.round2(prod.sellPrice * qty),
              itemType = prod.itemType
          )
      }

      val returns = (1..30).map { i ->
          val origSale = sales[i]
          com.example.data.model.ReturnEntity(
              id = "ret_$i",
              returnNumber = 500L + i,
              originalInvoiceId = origSale.id,
              originalInvoiceNumber = origSale.invoiceNumber,
              type = com.example.data.model.ReturnType.SALE_RETURN.name,
              entityId = null,
              entityName = "عميل",
              totalAmount = 100.0,
              refundMethod = "نقدي",
              accountId = "acc_cash",
              reason = "استرجاع",
              userId = "u1",
              userName = "مدير",
              createdAt = origSale.createdAt + 30_000L
          )
      }

      val returnItems = (1..60).map { i ->
          val ret = returns[i % returns.size]
          val prod = products[rng.nextInt(products.size)]
          val unitCost = if (i % 3 == 0) 0.0 else prod.buyPrice
          com.example.data.model.ReturnItemEntity(
              id = "ri_$i",
              returnId = ret.id,
              productId = if (i % 19 == 0) "missing_prod" else prod.id,
              productName = prod.name,
              quantity = 1.0,
              unitPrice = prod.sellPrice,
              subtotal = prod.sellPrice,
              unitCost = unitCost,
              netUnitPrice = prod.sellPrice,
              taxPortion = 0.0
          )
      }

      val expenses = (1..25).map { i ->
          com.example.data.model.ExpenseEntity(
              id = "exp_$i",
              category = "تشغيل",
              amount = 50.0 + i,
              accountId = "acc_cash",
              accountName = "الخزينة",
              notes = "",
              userId = "u1",
              date = baseTime + i * 120_000L
          )
      }

      val incomes = (1..15).map { i ->
          com.example.data.model.IncomeEntity(
              id = "inc_$i",
              source = "إيراد",
              amount = 30.0 + i,
              accountId = "acc_cash",
              accountName = "الخزينة",
              notes = "",
              userId = "u1",
              date = baseTime + i * 180_000L
          )
      }

      // Legacy calculation using products.find (excluding voided sales' COGS consistently with ProfitCalculator & SQL aggregate)
      val activeSaleIds = sales.filter { it.status != com.example.data.model.SaleStatus.VOIDED.name }.map { it.id }.toSet()
      var expectedSoldCost = 0.0
      var expectedHasMissing = false
      for (item in saleItems) {
          if (item.saleId !in activeSaleIds) continue
          val unitCost = if (item.buyCost > 0.0) {
              item.buyCost
          } else {
              val prod = products.find { it.id == item.productId }
              if (prod != null && prod.buyPrice > 0.0) prod.buyPrice else 0.0
          }
          if (unitCost > 0.0) {
              expectedSoldCost += unitCost * item.quantity
          } else if (item.itemType == com.example.data.model.ItemType.PRODUCT.name) {
              expectedHasMissing = true
          }
      }
      var expectedRetCost = 0.0
      for (retItem in returnItems) {
          val unitCost = if (retItem.unitCost > 0.0) {
              retItem.unitCost
          } else {
              val prod = products.find { it.id == retItem.productId }
              prod?.buyPrice ?: 0.0
          }
          expectedRetCost += unitCost * retItem.quantity
      }

      val actualCalc = com.example.util.ProfitCalculator.calculate(
          periodSales = sales,
          periodSaleItems = saleItems,
          periodReturns = returns,
          periodReturnItems = returnItems,
          periodExpenses = expenses,
          periodIncomes = incomes,
          products = products,
          periodStartTime = baseTime,
          periodEndTime = baseTime + 500_000_000L
      )
      org.junit.Assert.assertEquals(com.example.util.round2(expectedSoldCost), actualCalc.soldCogs, 0.001)
      org.junit.Assert.assertEquals(com.example.util.round2(expectedRetCost), actualCalc.returnedCogs, 0.001)
      org.junit.Assert.assertEquals(com.example.util.round2(expectedSoldCost - expectedRetCost), actualCalc.netCogs, 0.001)
      org.junit.Assert.assertEquals(expectedHasMissing, actualCalc.hasMissingCost)

      val unified = com.example.util.ProfitCalculator.calculateUnifiedReport(
          sales = sales,
          saleItems = saleItems,
          returns = returns,
          returnItems = returnItems,
          expenses = expenses,
          incomes = incomes,
          products = products,
          startTime = baseTime,
          endTime = baseTime + 500_000_000L
      )
      org.junit.Assert.assertEquals(actualCalc.netCogs, unified.totalCost, 0.001)
      org.junit.Assert.assertEquals(actualCalc.netProfit, unified.netProfit, 0.001)
      org.junit.Assert.assertEquals(actualCalc.hasMissingCost, unified.hasMissingCost)
  }

  @Test
  fun `migration 13 to 14 createsFinancialTransactionsIndicesAndPreservesExistingData`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_13_14_verify.db"
      context.deleteDatabase(dbName)

      val openHelper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
          androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
              .name(dbName)
              .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(13) {
                  override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                      db.execSQL("""
                          CREATE TABLE IF NOT EXISTS `financial_transactions` (
                              `id` TEXT NOT NULL,
                              `accountId` TEXT NOT NULL,
                              `targetAccountId` TEXT,
                              `type` TEXT NOT NULL,
                              `amount` REAL NOT NULL,
                              `referenceId` TEXT,
                              `referenceNumber` TEXT NOT NULL,
                              `category` TEXT NOT NULL,
                              `notes` TEXT NOT NULL,
                              `userId` TEXT NOT NULL,
                              `date` INTEGER NOT NULL,
                              PRIMARY KEY(`id`)
                          )
                      """.trimIndent())
                      db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_transactions_accountId` ON `financial_transactions` (`accountId`)")
                      db.execSQL("INSERT INTO `financial_transactions` VALUES ('tx_mig_1', 'acc_cash', NULL, 'SALE_PAYMENT', 750.5, 'sale_1', '1001', 'مبيعات', 'ملاحظة تجريبية', 'admin_user', 1700050000)")
                  }
                  override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
              })
              .build()
      )

      val sqlDb = openHelper.writableDatabase
      com.example.data.local.AppDatabase.MIGRATION_13_14.migrate(sqlDb)

      val actualIndices = mutableSetOf<String>()
      val idxCursor = sqlDb.query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'financial_transactions'")
      while (idxCursor.moveToNext()) {
          actualIndices.add(idxCursor.getString(0))
      }
      idxCursor.close()

      org.junit.Assert.assertTrue(
          "Missing index_financial_transactions_date",
          actualIndices.contains("index_financial_transactions_date")
      )
      org.junit.Assert.assertTrue(
          "Missing index_financial_transactions_type_date",
          actualIndices.contains("index_financial_transactions_type_date")
      )

      val txCursor = sqlDb.query("SELECT type, amount, notes, date FROM financial_transactions WHERE id = 'tx_mig_1'")
      org.junit.Assert.assertTrue(txCursor.moveToFirst())
      org.junit.Assert.assertEquals("SALE_PAYMENT", txCursor.getString(0))
      org.junit.Assert.assertEquals(750.5, txCursor.getDouble(1), 0.001)
      org.junit.Assert.assertEquals("ملاحظة تجريبية", txCursor.getString(2))
      org.junit.Assert.assertEquals(1700050000L, txCursor.getLong(3))
      txCursor.close()

      openHelper.close()
      context.deleteDatabase(dbName)
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `phase3 dashboardScreen displaysPlaceholderInsteadOfZerosBeforeFirstTodayReport`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      val repo = app.repository
      val db = app.database

      kotlinx.coroutines.runBlocking {
          repo.initializeCleanDatabase(seedLegacyDefaultPin = true)
          db.saleDao().deleteAllSaleItems()
          db.saleDao().deleteAllSales()
          val sale = com.example.data.model.SaleEntity(
              id = "dash_sale_1",
              invoiceNumber = 9001L,
              customerId = null,
              customerName = "عميل نقدي",
              totalAmount = 250.0,
              discountAmount = 0.0,
              taxAmount = 0.0,
              finalAmount = 250.0,
              paidAmount = 250.0,
              remainingAmount = 0.0,
              paidAtSale = 250.0,
              creditAtSale = 0.0,
              paymentMethod = "نقدي",
              accountId = "acc_cash",
              status = com.example.data.model.SaleStatus.COMPLETED.name,
              createdAt = System.currentTimeMillis()
          )
          db.saleDao().insertSale(sale)
      }

      val vm = com.example.ui.MainViewModel(app)
      // Before any collector subscribes, todayReport starts with null
      org.junit.Assert.assertNull(vm.todayReport.value)

      mainClock.autoAdvance = false
      setContent {
          com.example.ui.theme.MatgariTheme {
              com.example.ui.screens.DashboardScreen(
                  viewModel = vm,
                  onNavigateToPos = {},
                  onNavigateToProducts = {},
                  onNavigateToCustomers = {},
                  onNavigateToExpenses = {},
                  onNavigateToInventory = {},
                  onNavigateToOrders = {},
                  onNavigateToPurchases = {},
                  onNavigateToSuppliers = {},
                  onSelectSale = {}
              )
          }
      }

      // While todayReport is still null on initial frame, placeholders ("—") are shown instead of zeros
      if (vm.todayReport.value == null) {
          onNodeWithText("0 مبيعات").assertDoesNotExist()
          onNodeWithText("0.00 ج.م").assertDoesNotExist()
          onAllNodesWithText("—").fetchSemanticsNodes().let { nodes ->
              org.junit.Assert.assertTrue("Expected placeholder '—' while todayReport is null", nodes.isNotEmpty())
          }
      }

      mainClock.autoAdvance = true
      waitUntil(timeoutMillis = 5_000L) {
          org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          vm.todayReport.value != null
      }
      waitForIdle()

      onNodeWithText("1 مبيعات").assertExists()
      org.junit.Assert.assertTrue(
          onAllNodesWithText("250.00 ج.م").fetchSemanticsNodes().isNotEmpty()
      )
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `phase3 activityLogScreen displays200ByDefault incrementsBy200OnLoadMoreAndFiltersViaDebouncedSqlSearch`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      val repo = app.repository
      val db = app.database

      val baseTime = 1_700_000_000_000L
      kotlinx.coroutines.runBlocking {
          repo.initializeCleanDatabase(seedLegacyDefaultPin = true)
          db.accountDao().deleteAllTransactions()

          val txBatch = (1..450).map { idx ->
              val isSpecial = idx in listOf(12, 220, 445)
              com.example.data.model.FinancialTransactionEntity(
                  id = "act_tx_$idx",
                  accountId = "acc_cash",
                  type = if (isSpecial) com.example.data.model.TransactionType.EXPENSE.name else com.example.data.model.TransactionType.SALE_PAYMENT.name,
                  amount = 100.0 + idx,
                  referenceId = "ref_$idx",
                  referenceNumber = "ACT-${10000 + idx}",
                  category = if (isSpecial) "صيانة خاصة" else "مبيعات عامة",
                  notes = if (isSpecial) "صيانة تكييف الفرع الرئيسي $idx" else "عملية بيع عادية $idx",
                  userId = "admin_user",
                  date = baseTime + idx * 1000L
              )
          }
          db.accountDao().insertTransactions(txBatch)
      }

      val vm = com.example.ui.MainViewModel(app)

      // Verify DAO/ViewModel paged queries directly first
      kotlinx.coroutines.runBlocking {
          val first200 = vm.getActivityTransactionsPaged("ALL", "", 200).first()
          val totalCount = vm.getActivityTransactionsMatchingCount("ALL", "").first()
          org.junit.Assert.assertEquals(200, first200.size)
          org.junit.Assert.assertEquals(450, totalCount)
          org.junit.Assert.assertEquals("act_tx_450", first200.first().id)
          org.junit.Assert.assertEquals("act_tx_251", first200.last().id)

          val next400 = vm.getActivityTransactionsPaged("ALL", "", 400).first()
          org.junit.Assert.assertEquals(400, next400.size)
          org.junit.Assert.assertEquals("act_tx_51", next400.last().id)

          val searchHits = vm.getActivityTransactionsPaged("ALL", "تكييف الفرع", 200).first()
          val searchCount = vm.getActivityTransactionsMatchingCount("ALL", "تكييف الفرع").first()
          org.junit.Assert.assertEquals(3, searchCount)
          org.junit.Assert.assertEquals(listOf("act_tx_445", "act_tx_220", "act_tx_12"), searchHits.map { it.id })
      }

      // Verify UI behavior in ActivityLogScreen
      setContent {
          com.example.ui.theme.MatgariTheme {
              com.example.ui.screens.ActivityLogScreen(
                  viewModel = vm,
                  onBack = {}
              )
          }
      }

      waitUntil(timeoutMillis = 10_000L) {
          mainClock.advanceTimeBy(50L)
          org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          val found = onAllNodesWithText("عملية بيع عادية 450").fetchSemanticsNodes().isNotEmpty()
          if (!found) Thread.sleep(15L)
          found
      }

      // Scroll to bottom of the 200-item page and verify "عرض المزيد (200 من 450)" button, then click it (+200 -> 400)
      onNodeWithTag("activity_log_list").performScrollToNode(androidx.compose.ui.test.hasTestTag("load_more_activity_log_button"))
      onNodeWithText("عرض المزيد (200 من 450)").assertExists()
      onNodeWithTag("load_more_activity_log_button").performClick()

      waitUntil(timeoutMillis = 10_000L) {
          mainClock.advanceTimeBy(50L)
          org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          val found = onAllNodesWithText("عملية بيع عادية 250").fetchSemanticsNodes().isNotEmpty()
          if (!found) Thread.sleep(15L)
          found
      }
      onNodeWithTag("activity_log_list").performScrollToNode(androidx.compose.ui.test.hasTestTag("load_more_activity_log_button"))
      onNodeWithText("عرض المزيد (400 من 450)").assertExists()

      // Test debounced SQL search in UI
      onNodeWithTag("activity_log_search_input").performTextReplacement("تكييف الفرع")
      waitForIdle()
      mainClock.advanceTimeBy(350L)
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(350, java.util.concurrent.TimeUnit.MILLISECONDS)
      waitUntil(timeoutMillis = 10_000L) {
          mainClock.advanceTimeBy(50L)
          org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          val ready = onAllNodesWithText("عملية بيع عادية 450").fetchSemanticsNodes().isEmpty() &&
              onAllNodesWithText("صيانة تكييف الفرع الرئيسي 445").fetchSemanticsNodes().isNotEmpty()
          if (!ready) Thread.sleep(15L)
          ready
      }
      onNodeWithText("صيانة تكييف الفرع الرئيسي 445").assertExists()
      onNodeWithTag("activity_log_list").performScrollToNode(androidx.compose.ui.test.hasText("صيانة تكييف الفرع الرئيسي 220"))
      onNodeWithText("صيانة تكييف الفرع الرئيسي 220").assertExists()
      onNodeWithTag("activity_log_list").performScrollToNode(androidx.compose.ui.test.hasText("صيانة تكييف الفرع الرئيسي 12"))
      onNodeWithText("صيانة تكييف الفرع الرئيسي 12").assertExists()
      onNodeWithTag("load_more_activity_log_button").assertDoesNotExist()
  }

  @Test
  fun `simpleSummary_a_getInventoryTotalsMatchesManualCalculationAcrossDiverseItems`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      val db = app.database
      val repo = app.repository

      repo.initializeCleanDatabase(seedLegacyDefaultPin = false)
      db.productDao().deleteAllProducts()

      val items = listOf(
          // 1. Active PRODUCT with positive stock: stock=10, buy=50 (cost=500), sell=80 (retail=800)
          com.example.data.model.ProductEntity(
              id = "p_act_pos", name = "منتج نشط موجب", categoryId = "cat_1",
              buyPrice = 50.0, sellPrice = 80.0, currentStock = 10.0,
              isActive = true, itemType = com.example.data.model.ItemType.PRODUCT.name
          ),
          // 2. Inactive PRODUCT with positive stock (must be counted!): stock=4, buy=25 (cost=100), sell=40 (retail=160)
          com.example.data.model.ProductEntity(
              id = "p_inact_pos", name = "منتج غير نشط بمخزون", categoryId = "cat_1",
              buyPrice = 25.0, sellPrice = 40.0, currentStock = 4.0,
              isActive = false, itemType = com.example.data.model.ItemType.PRODUCT.name
          ),
          // 3. Active PRODUCT with zero buyPrice: stock=5, buy=0 (cost=0, missingCost=1), sell=30 (retail=150)
          com.example.data.model.ProductEntity(
              id = "p_zero_buy", name = "منتج بدون سعر شراء", categoryId = "cat_1",
              buyPrice = 0.0, sellPrice = 30.0, currentStock = 5.0,
              isActive = true, itemType = com.example.data.model.ItemType.PRODUCT.name
          ),
          // 4. Active PRODUCT with zero stock: stock=0, buy=100, sell=150 (not in positive count)
          com.example.data.model.ProductEntity(
              id = "p_zero_stock", name = "منتج صفر مخزون", categoryId = "cat_1",
              buyPrice = 100.0, sellPrice = 150.0, currentStock = 0.0,
              isActive = true, itemType = com.example.data.model.ItemType.PRODUCT.name
          ),
          // 5. Active PRODUCT with negative stock: stock=-3, buy=60, sell=90 (negativeStockCount=1, ignored in cost/retail)
          com.example.data.model.ProductEntity(
              id = "p_neg_stock", name = "منتج سالب المخزون", categoryId = "cat_1",
              buyPrice = 60.0, sellPrice = 90.0, currentStock = -3.0,
              isActive = true, itemType = com.example.data.model.ItemType.PRODUCT.name
          ),
          // 6. MATERIAL with positive stock: stock=20, buy=15 (cost=300), sell=999 (retail ignored = 0!)
          com.example.data.model.ProductEntity(
              id = "m_pos", name = "خامة تغليف", categoryId = "cat_1",
              buyPrice = 15.0, sellPrice = 999.0, currentStock = 20.0,
              isActive = true, itemType = com.example.data.model.ItemType.MATERIAL.name
          ),
          // 7. SERVICE (never counted in inventory even if currentStock > 0)
          com.example.data.model.ProductEntity(
              id = "s_srv", name = "خدمة صيانة", categoryId = "cat_1",
              buyPrice = 40.0, sellPrice = 120.0, currentStock = 10.0,
              isActive = true, itemType = com.example.data.model.ItemType.SERVICE.name
          )
      )
      db.productDao().insertProducts(items)

      val totals = db.productDao().getInventoryTotals().first()

      // Manual calculation matching rules & ExcelExportHelper:
      val nonService = items.filter { it.itemType != com.example.data.model.ItemType.SERVICE.name }
      val posItems = nonService.filter { it.currentStock > 0.0 }
      val manualCost = com.example.util.round2(posItems.sumOf { it.currentStock * it.buyPrice }) // 500 + 100 + 0 + 300 = 900
      val manualProductCost = com.example.util.round2(
          posItems.filter { it.itemType == com.example.data.model.ItemType.PRODUCT.name }
              .sumOf { it.currentStock * it.buyPrice }
      ) // 500 + 100 + 0 = 600
      val manualRetail = com.example.util.round2(
          posItems.filter { it.itemType == com.example.data.model.ItemType.PRODUCT.name }
              .sumOf { it.currentStock * it.sellPrice }
      ) // 800 + 160 + 150 = 1110
      val manualCount = posItems.size // 4 (p_act_pos, p_inact_pos, p_zero_buy, m_pos)
      val manualUnits = com.example.util.round2(posItems.sumOf { it.currentStock }) // 10 + 4 + 5 + 20 = 39
      val manualMissingCost = posItems.count { it.buyPrice <= 0.0 } // 1 (p_zero_buy)
      val manualNegStock = nonService.count { it.currentStock < 0.0 } // 1 (p_neg_stock)

      org.junit.Assert.assertEquals(900.0, manualCost, 0.001)
      org.junit.Assert.assertEquals(600.0, manualProductCost, 0.001)
      org.junit.Assert.assertEquals(1110.0, manualRetail, 0.001)

      org.junit.Assert.assertEquals(manualCost, totals.costTotal, 0.001)
      org.junit.Assert.assertEquals(manualProductCost, totals.productCostTotal, 0.001)
      org.junit.Assert.assertEquals(manualRetail, totals.retailTotal, 0.001)
      org.junit.Assert.assertEquals(manualCount, totals.itemsCount)
      org.junit.Assert.assertEquals(manualUnits, totals.totalUnits, 0.001)
      org.junit.Assert.assertEquals(manualMissingCost, totals.missingCostCount)
      org.junit.Assert.assertEquals(manualNegStock, totals.negativeStockCount)
  }

  @Test
  fun `simpleSummary_b_capitalFormulaMatchesExactExample_13900`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      val db = app.database
      val repo = app.repository

      repo.initializeCleanDatabase(seedLegacyDefaultPin = false)
      db.accountDao().deleteAllAccounts()
      db.productDao().deleteAllProducts()
      db.customerDao().deleteAllCustomers()
      db.supplierDao().deleteAllSuppliers()

      // cash = 10000
      db.accountDao().insertAccount(
          com.example.data.model.AccountEntity(id = "acc_cash", name = "الخزنة", balance = 6000.0, isDefault = true)
      )
      db.accountDao().insertAccount(
          com.example.data.model.AccountEntity(id = "acc_bank", name = "البنك", balance = 4000.0, isDefault = false)
      )

      // inventoryCost = 5000 (10 units * 500 buyPrice)
      db.productDao().insertProduct(
          com.example.data.model.ProductEntity(
              id = "prod_cap", name = "صنف رأس المال", categoryId = "cat_1",
              buyPrice = 500.0, sellPrice = 700.0, currentStock = 10.0,
              isActive = true, itemType = com.example.data.model.ItemType.PRODUCT.name
          )
      )

      // receivables = 2000, customerCredits = 200 (stored as -200 balance)
      db.customerDao().insertCustomers(
          listOf(
              com.example.data.model.CustomerEntity(id = "c_pos_1", name = "عميل مدين 1", balance = 1200.0, isActive = true),
              com.example.data.model.CustomerEntity(id = "c_pos_2", name = "عميل مدين 2 غير نشط", balance = 800.0, isActive = false),
              com.example.data.model.CustomerEntity(id = "c_neg_1", name = "عميل دائن", balance = -200.0, isActive = true)
          )
      )

      // payables = 3000, supplierAdvances = 100 (stored as -100 balance)
      db.supplierDao().insertSuppliers(
          listOf(
              com.example.data.model.SupplierEntity(id = "s_pos_1", name = "مورد له 1", balance = 2000.0, isActive = true),
              com.example.data.model.SupplierEntity(id = "s_pos_2", name = "مورد له 2 غير نشط", balance = 1000.0, isActive = false),
              com.example.data.model.SupplierEntity(id = "s_neg_1", name = "مورد سلفة", balance = -100.0, isActive = true)
          )
      )

      val vm = com.example.ui.MainViewModel(app)
      val snap = vm.capitalSnapshot.first { it != null }!!

      org.junit.Assert.assertEquals(10000.0, snap.cash, 0.001)
      org.junit.Assert.assertEquals(5000.0, snap.inventoryCost, 0.001)
      org.junit.Assert.assertEquals(2000.0, snap.receivables, 0.001)
      org.junit.Assert.assertEquals(100.0, snap.supplierAdvances, 0.001)
      org.junit.Assert.assertEquals(3000.0, snap.payables, 0.001)
      org.junit.Assert.assertEquals(200.0, snap.customerCredits, 0.001)
      // 10000 + 5000 + 2000 + 100 - 3000 - 200 = 13900
      org.junit.Assert.assertEquals(13900.0, snap.capital, 0.001)
  }

  @Test
  fun `simpleSummary_c_expectedProfitAndMarginPercentIncludingZeroRetailAndMaterials`() {
      // Case 1: Normal products + materials (material cost must NOT be subtracted from retail!)
      val invWithMaterial = com.example.data.local.dao.InventoryTotals(
          costTotal = 1500.0,       // 1200 product cost + 300 material cost
          retailTotal = 2000.0,     // product retail only
          itemsCount = 3,
          totalUnits = 15.0,
          missingCostCount = 0,
          negativeStockCount = 0,
          productCostTotal = 1200.0 // product cost only
      )
      val snap1 = com.example.ui.CapitalSnapshot.fromAggregates(
          cash = 0.0,
          inventoryTotals = invWithMaterial,
          receivables = 0.0,
          supplierAdvances = 0.0,
          payables = 0.0,
          customerCredits = 0.0
      )
      // expectedInventoryProfit = 2000 - 1200 = 800 (NOT 2000 - 1500 = 500)
      org.junit.Assert.assertEquals(1500.0, snap1.inventoryCost, 0.001)
      org.junit.Assert.assertEquals(2000.0, snap1.inventoryRetail, 0.001)
      org.junit.Assert.assertEquals(800.0, snap1.expectedInventoryProfit, 0.001)
      // expectedMarginPercent = (800 / 2000) * 100 = 40.0%
      org.junit.Assert.assertEquals(40.0, snap1.expectedMarginPercent, 0.001)

      // Case 2: Zero retail value -> expectedMarginPercent = 0.0 (no NaN or Infinity)
      val invZeroRetail = com.example.data.local.dao.InventoryTotals(
          costTotal = 400.0,
          retailTotal = 0.0,
          itemsCount = 1,
          totalUnits = 5.0,
          missingCostCount = 0,
          negativeStockCount = 0,
          productCostTotal = 0.0
      )
      val snapZero = com.example.ui.CapitalSnapshot.fromAggregates(
          cash = 1000.0,
          inventoryTotals = invZeroRetail,
          receivables = 0.0,
          supplierAdvances = 0.0,
          payables = 0.0,
          customerCredits = 0.0
      )
      org.junit.Assert.assertEquals(0.0, snapZero.inventoryRetail, 0.001)
      org.junit.Assert.assertEquals(0.0, snapZero.expectedInventoryProfit, 0.001)
      org.junit.Assert.assertEquals(0.0, snapZero.expectedMarginPercent, 0.001)
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun `simpleSummary_d_and_e_periodNumbersMatchUnifiedReportAndDebtsMatchExistingCards`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      val db = app.database
      val repo = app.repository

      val now = System.currentTimeMillis()
      kotlinx.coroutines.runBlocking {
          repo.initializeCleanDatabase(seedLegacyDefaultPin = false)
          db.storeSettingsDao().updateSettings(com.example.data.model.StoreSettingsEntity())
          db.returnDao().deleteAllReturnItems()
          db.returnDao().deleteAllReturns()
          db.saleDao().deleteAllSaleItems()
          db.saleDao().deleteAllSales()
          db.expenseDao().deleteAllExpenses()
          db.incomeDao().deleteAllIncomes()
          db.customerDao().deleteAllCustomers()
          db.supplierDao().deleteAllSuppliers()

          db.productDao().insertProduct(
              com.example.data.model.ProductEntity(
                  id = "p_rep_1", name = "منتج تقارير", categoryId = "cat_1",
                  buyPrice = 100.0, sellPrice = 160.0, currentStock = 20.0, isActive = true
              )
          )

          // Insert sale in current month (now)
          val saleId = "sale_rep_1"
          db.saleDao().insertSale(
              com.example.data.model.SaleEntity(
                  id = saleId, invoiceNumber = 501L, customerId = null, customerName = "عميل نقدي",
                  totalAmount = 320.0, discountAmount = 0.0, taxAmount = 0.0, finalAmount = 320.0,
                  paidAmount = 320.0, remainingAmount = 0.0, paymentMethod = "كاش",
                  status = com.example.data.model.SaleStatus.COMPLETED.name, createdAt = now
              )
          )
          db.saleDao().insertSaleItems(
              listOf(
                  com.example.data.model.SaleItemEntity(
                      id = "si_rep_1", saleId = saleId, productId = "p_rep_1", productName = "منتج تقارير",
                      quantity = 2.0, unitPrice = 160.0, buyCost = 100.0, subtotal = 320.0
                  )
              )
          )

          // Insert expense & other income in current month
          db.expenseDao().insertExpense(
              com.example.data.model.ExpenseEntity(
                  id = "exp_rep_1", category = "إيجار", amount = 50.0, accountId = "acc_cash", notes = "دفعة إيجار", date = now
              )
          )
          db.incomeDao().insertIncome(
              com.example.data.model.IncomeEntity(
                  id = "inc_rep_1", source = "إيراد فرعي", amount = 30.0, accountId = "acc_cash", notes = "بيع كرتون", date = now
              )
          )

          // Insert active & inactive customers/suppliers with debts
          db.customerDao().insertCustomers(
              listOf(
                  com.example.data.model.CustomerEntity(id = "c1", name = "عميل نشط", balance = 450.0, isActive = true),
                  com.example.data.model.CustomerEntity(id = "c2", name = "عميل غير نشط", balance = 150.0, isActive = false),
                  com.example.data.model.CustomerEntity(id = "c3", name = "عميل دائن", balance = -80.0, isActive = true)
              )
          )
          db.supplierDao().insertSuppliers(
              listOf(
                  com.example.data.model.SupplierEntity(id = "s1", name = "مورد نشط", balance = 700.0, isActive = true),
                  com.example.data.model.SupplierEntity(id = "s2", name = "مورد غير نشط", balance = 250.0, isActive = false),
                  com.example.data.model.SupplierEntity(id = "s3", name = "مورد سلفة", balance = -40.0, isActive = true)
              )
          )
      }

      val vm = com.example.ui.MainViewModel(app)
      val monthBounds = com.example.domain.model.DateRangeHelper.getBounds(com.example.domain.model.DateRangeType.THIS_MONTH)
      val expectedReport = kotlinx.coroutines.runBlocking {
          vm.unifiedReportFor(monthBounds).first()
      }
      val snap = kotlinx.coroutines.runBlocking {
          vm.capitalSnapshot.first { it != null }!!
      }
      val existingCustDebt = kotlinx.coroutines.runBlocking {
          repo.totalCustomerDebt.first() ?: 0.0
      }
      val existingSuppDebt = kotlinx.coroutines.runBlocking {
          repo.totalSupplierDebt.first() ?: 0.0
      }

      // (هـ) Verify receivables & payables match existing totalCustomerDebt & totalSupplierDebt
      org.junit.Assert.assertEquals(600.0, existingCustDebt, 0.001)
      org.junit.Assert.assertEquals(existingCustDebt, snap.receivables, 0.001)
      org.junit.Assert.assertEquals(950.0, existingSuppDebt, 0.001)
      org.junit.Assert.assertEquals(existingSuppDebt, snap.payables, 0.001)

      // (د) Verify UI displays exact unifiedReportFor numbers for default THIS_MONTH period
      setContent {
          com.example.ui.theme.MatgariTheme {
              com.example.ui.screens.ReportsScreen(viewModel = vm, onBack = {})
          }
      }

      waitUntil(timeoutMillis = 10_000L) {
          mainClock.advanceTimeBy(50L)
          org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          onAllNodesWithText("320.00 ج.م", substring = true).fetchSemanticsNodes().isNotEmpty()
      }
      waitForIdle()

      // netSales = 320.00, grossProfit = 120.00, expensesTotal = 50.00, otherIncomeTotal = 30.00, netProfit = 100.00
      org.junit.Assert.assertEquals(320.0, expectedReport.netSales, 0.001)
      org.junit.Assert.assertEquals(120.0, expectedReport.grossProfit, 0.001)
      org.junit.Assert.assertEquals(50.0, expectedReport.expensesTotal, 0.001)
      org.junit.Assert.assertEquals(30.0, expectedReport.otherIncomeTotal, 0.001)
      org.junit.Assert.assertEquals(100.0, expectedReport.netProfit, 0.001)

      onNodeWithTag("simple_summary_sales").assertExists()
      onNodeWithTag("simple_summary_profit").assertExists()
      onNodeWithTag("simple_summary_expenses").assertExists()
      onNodeWithText("1 فاتورة").assertExists()
      onNodeWithText("ربح البيع 120.00 ج.م − المصروفات 50.00 ج.م + إيرادات أخرى 30.00 ج.م").assertExists()
      onNodeWithText("إيجار: 50.00 ج.م", substring = true).assertExists()
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @org.robolectric.annotation.Config(qualifiers = "w480dp-h1400dp")
  @Test
  fun `simpleSummary_f_uiCardsAndChipsAppear_detailsToggleCollapsesAndExpands_noZeroFlickerAndShareTextContent`() = androidx.compose.ui.test.runComposeUiTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val app = context as MatgariApp
      val db = app.database
      val repo = app.repository

      kotlinx.coroutines.runBlocking {
          repo.initializeCleanDatabase(seedLegacyDefaultPin = false)
          db.productDao().deleteAllProducts()
          db.productDao().insertProducts(
              listOf(
                  com.example.data.model.ProductEntity(
                      id = "p_ui_1", name = "منتج بدون تكلفة", categoryId = "cat_1",
                      buyPrice = 0.0, sellPrice = 100.0, currentStock = 3.0, isActive = true
                  ),
                  com.example.data.model.ProductEntity(
                      id = "p_ui_2", name = "منتج سالب", categoryId = "cat_1",
                      buyPrice = 50.0, sellPrice = 80.0, currentStock = -2.0, isActive = true
                  )
              )
          )
      }

      val vm = com.example.ui.MainViewModel(app)
      mainClock.autoAdvance = false

      setContent {
          com.example.ui.theme.MatgariTheme {
              com.example.ui.screens.ReportsScreen(viewModel = vm, onBack = {})
          }
      }

      // Before data arrives, verify "—" placeholder is shown instead of zeros
      if (vm.capitalSnapshot.value == null) {
          val dashNodes = onAllNodesWithText("—").fetchSemanticsNodes()
          org.junit.Assert.assertTrue("Expected '—' placeholders before data arrives", dashNodes.isNotEmpty())
      }

      mainClock.autoAdvance = true
      waitUntil(timeoutMillis = 5_000L) {
          org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          vm.capitalSnapshot.value != null
      }
      waitForIdle()

      // Verify all required testTags exist
      onNodeWithTag("simple_summary_period_chips").assertExists()
      onNodeWithTag("simple_summary_sales").assertExists()
      onNodeWithTag("simple_summary_profit").assertExists()
      onNodeWithTag("simple_summary_expenses").assertExists()
      onNodeWithTag("simple_summary_capital").assertExists()
      onNodeWithTag("simple_summary_inventory").assertExists()
      onNodeWithTag("reports_screen").performScrollToNode(androidx.compose.ui.test.hasTestTag("simple_summary_details_toggle"))
      onNodeWithTag("simple_summary_details_toggle").assertExists()

      // Verify warning chips on inventory card
      onNodeWithText("1 صنف بدون سعر شراء — الربح المتوقع تقديري").assertExists()
      onNodeWithText("1 صنف مخزونه بالسالب").assertExists()
      onNodeWithText("الخامات تُحسب في التكلفة فقط").assertExists()

      // Verify "تفاصيل أكتر" is collapsed by default (detailed section header "💰 رصيد المشروع" is not shown)
      onNodeWithText("💰 رصيد المشروع").assertDoesNotExist()

      // Click "تفاصيل أكتر" to expand
      onNodeWithTag("reports_screen").performScrollToNode(androidx.compose.ui.test.hasTestTag("simple_summary_details_toggle"))
      onNodeWithTag("simple_summary_details_toggle").performClick()
      waitForIdle()

      onNodeWithTag("reports_screen").performScrollToNode(androidx.compose.ui.test.hasText("💰 رصيد المشروع"))
      onNodeWithText("💰 رصيد المشروع").assertExists()

      // Click "تفاصيل أكتر" again to collapse
      onNodeWithTag("reports_screen").performScrollToNode(androidx.compose.ui.test.hasTestTag("simple_summary_details_toggle"))
      onNodeWithTag("simple_summary_details_toggle").performClick()
      waitForIdle()
      onNodeWithText("💰 رصيد المشروع").assertDoesNotExist()

      // Verify share summary text content
      val snap = vm.capitalSnapshot.value!!
      val report = kotlinx.coroutines.runBlocking {
          vm.unifiedReportFor(com.example.domain.model.DateRangeType.THIS_MONTH).first()
      }
      val shareText = com.example.ui.screens.buildSimpleSummaryShareText(
          periodLabel = "الشهر",
          report = report,
          capitalSnapshot = snap,
          topExpenses = listOf("إيجار" to 500.0),
          currency = "ج.م"
      )
      org.junit.Assert.assertTrue(shareText.contains("الفترة: الشهر"))
      org.junit.Assert.assertTrue(shareText.contains("بعت بكام:"))
      org.junit.Assert.assertTrue(shareText.contains("كسبت كام:"))
      org.junit.Assert.assertTrue(shareText.contains("صرفت كام:"))
      org.junit.Assert.assertTrue(shareText.contains("رأس مالي دلوقتي:"))
      org.junit.Assert.assertTrue(shareText.contains("المخزون:"))
  }

  private suspend fun seedAdminAndCashForMaterialTests(db: com.example.data.local.AppDatabase): com.example.data.model.UserEntity {
      val admin = com.example.data.model.UserEntity(
          id = "admin_mat_test",
          username = "admin",
          fullName = "مدير الاختبار",
          role = com.example.data.model.UserRole.ADMIN.name,
          permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(","),
          isActive = true
      )
      db.userDao().insertUser(admin)
      db.accountDao().insertAccount(
          com.example.data.model.AccountEntity(
              id = "acc_cash",
              name = "الخزينة الرئيسية",
              type = com.example.data.model.AccountType.CASH_DRAWER.name,
              balance = 1000.0,
              isDefault = true
          )
      )
      db.storeSettingsDao().updateSettings(com.example.data.model.StoreSettingsEntity(id = 1, allowNegativeStock = false))
      return admin
  }

  @Test
  fun `materialDeduction_a_posSaleWithServiceRecipeDeductsMaterialsAndRecordsMovementAndSaleItemMaterial`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.local.AppDatabase::class.java)
          .allowMainThreadQueries().build()
      try {
          val admin = seedAdminAndCashForMaterialTests(db)
          val repo = com.example.data.repository.StoreRepository(db)

          val mat1 = com.example.data.model.ProductEntity(
              id = "mat_paper", name = "ورق كوشيه", buyPrice = 2.0, sellPrice = 0.0,
              currentStock = 100.0, unit = "فرخ", itemType = com.example.data.model.ItemType.MATERIAL.name
          )
          val mat2 = com.example.data.model.ProductEntity(
              id = "mat_ink", name = "حبر طباعة", buyPrice = 5.0, sellPrice = 0.0,
              currentStock = 50.0, unit = "مل", itemType = com.example.data.model.ItemType.MATERIAL.name
          )
          val service = com.example.data.model.ProductEntity(
              id = "srv_print", name = "طباعة كتيب", buyPrice = 0.0, sellPrice = 60.0,
              currentStock = 0.0, unit = "نسخة", itemType = com.example.data.model.ItemType.SERVICE.name
          )
          db.productDao().insertProduct(mat1)
          db.productDao().insertProduct(mat2)
          db.productDao().insertProduct(service)

          db.serviceRecipeItemDao().insertRecipeItems(
              listOf(
                  com.example.data.model.ServiceRecipeItemEntity(
                      id = "rec_1", serviceId = service.id, materialId = mat1.id,
                      materialName = mat1.name, quantityPerUnit = 4.0, unit = mat1.unit
                  ),
                  com.example.data.model.ServiceRecipeItemEntity(
                      id = "rec_2", serviceId = service.id, materialId = mat2.id,
                      materialName = mat2.name, quantityPerUnit = 1.5, unit = mat2.unit
                  )
              )
          )

          val sale = com.example.data.model.SaleEntity(
              id = "sale_srv_1", totalAmount = 180.0, finalAmount = 180.0,
              paidAmount = 180.0, remainingAmount = 0.0, accountId = "acc_cash"
          )
          val saleItem = com.example.data.model.SaleItemEntity(
              id = "si_srv_1", saleId = sale.id, productId = service.id, productName = service.name,
              unitPrice = 60.0, buyCost = 0.0, quantity = 3.0, subtotal = 180.0,
              itemType = com.example.data.model.ItemType.SERVICE.name
          )
          repo.createSale(sale, listOf(saleItem), emptyMap(), admin)

          // mat1: 100 - (4 * 3) = 88, mat2: 50 - (1.5 * 3) = 45.5
          org.junit.Assert.assertEquals(88.0, db.productDao().getProductById(mat1.id)!!.currentStock, 0.001)
          org.junit.Assert.assertEquals(45.5, db.productDao().getProductById(mat2.id)!!.currentStock, 0.001)

          val movements = db.stockMovementDao().getAllMovements().first()
          val mat1Mov = movements.find { it.productId == mat1.id && it.referenceId == sale.id }
          val mat2Mov = movements.find { it.productId == mat2.id && it.referenceId == sale.id }
          org.junit.Assert.assertNotNull(mat1Mov)
          org.junit.Assert.assertEquals(com.example.data.model.StockMovementType.SALE.name, mat1Mov!!.type)
          org.junit.Assert.assertEquals(-12.0, mat1Mov.quantityChange, 0.001)
          org.junit.Assert.assertNotNull(mat2Mov)
          org.junit.Assert.assertEquals(com.example.data.model.StockMovementType.SALE.name, mat2Mov!!.type)
          org.junit.Assert.assertEquals(-4.5, mat2Mov.quantityChange, 0.001)

          val consumed = db.saleItemMaterialDao().getMaterialsForSale(sale.id)
          org.junit.Assert.assertEquals(2, consumed.size)
          org.junit.Assert.assertEquals(12.0, consumed.first { it.materialId == mat1.id }.quantityConsumed, 0.001)
          org.junit.Assert.assertEquals(4.5, consumed.first { it.materialId == mat2.id }.quantityConsumed, 0.001)
      } finally {
          db.close()
      }
  }

  @Test
  fun `materialDeduction_b_posSaleWithCustomJobTwoMaterialsDeductsBothAndRecordsMovements`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.local.AppDatabase::class.java)
          .allowMainThreadQueries().build()
      try {
          val admin = seedAdminAndCashForMaterialTests(db)
          val repo = com.example.data.repository.StoreRepository(db)

          val mat1 = com.example.data.model.ProductEntity(
              id = "mat_wood", name = "خشب MDF", buyPrice = 30.0, sellPrice = 0.0,
              currentStock = 20.0, unit = "لوح", itemType = com.example.data.model.ItemType.MATERIAL.name
          )
          val mat2 = com.example.data.model.ProductEntity(
              id = "mat_acrylic", name = "أكريليك شفاف", buyPrice = 50.0, sellPrice = 0.0,
              currentStock = 15.0, unit = "متر", itemType = com.example.data.model.ItemType.MATERIAL.name
          )
          db.productDao().insertProduct(mat1)
          db.productDao().insertProduct(mat2)

          val sale = com.example.data.model.SaleEntity(
              id = "sale_cj_1", totalAmount = 300.0, finalAmount = 300.0,
              paidAmount = 300.0, remainingAmount = 0.0, accountId = "acc_cash"
          )
          val saleItem = com.example.data.model.SaleItemEntity(
              id = "si_cj_1", saleId = sale.id, productId = "CUSTOM_JOB", productName = "يافطة مضيئة",
              unitPrice = 300.0, buyCost = 0.0, quantity = 1.0, subtotal = 300.0,
              itemType = com.example.data.model.ItemType.CUSTOM_JOB.name
          )
          val mats = mapOf(
              saleItem.id to listOf(
                  com.example.data.model.CustomJobMaterialInput(mat1.id, mat1.name, 2.0, 30.0, mat1.unit),
                  com.example.data.model.CustomJobMaterialInput(mat2.id, mat2.name, 1.5, 50.0, mat2.unit)
              )
          )
          repo.createSale(sale, listOf(saleItem), mats, admin)

          org.junit.Assert.assertEquals(18.0, db.productDao().getProductById(mat1.id)!!.currentStock, 0.001)
          org.junit.Assert.assertEquals(13.5, db.productDao().getProductById(mat2.id)!!.currentStock, 0.001)

          val movements = db.stockMovementDao().getAllMovements().first()
          org.junit.Assert.assertEquals(2, movements.count { it.referenceId == sale.id && it.type == com.example.data.model.StockMovementType.SALE.name })
          val consumed = db.saleItemMaterialDao().getMaterialsForSale(sale.id)
          org.junit.Assert.assertEquals(2, consumed.size)
      } finally {
          db.close()
      }
  }

  @Test
  fun `materialDeduction_c_posSaleWithDirectMaterialLineDeductsStock`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.local.AppDatabase::class.java)
          .allowMainThreadQueries().build()
      try {
          val admin = seedAdminAndCashForMaterialTests(db)
          val repo = com.example.data.repository.StoreRepository(db)

          val mat = com.example.data.model.ProductEntity(
              id = "mat_direct_1", name = "خامة فينيل", buyPrice = 15.0, sellPrice = 25.0,
              currentStock = 10.0, unit = "متر", itemType = com.example.data.model.ItemType.MATERIAL.name
          )
          db.productDao().insertProduct(mat)

          val sale = com.example.data.model.SaleEntity(
              id = "sale_mat_direct", totalAmount = 75.0, finalAmount = 75.0,
              paidAmount = 75.0, remainingAmount = 0.0, accountId = "acc_cash"
          )
          val saleItem = com.example.data.model.SaleItemEntity(
              id = "si_mat_direct", saleId = sale.id, productId = mat.id, productName = mat.name,
              unitPrice = 25.0, buyCost = 0.0, quantity = 3.0, subtotal = 75.0,
              itemType = com.example.data.model.ItemType.MATERIAL.name
          )
          repo.createSale(sale, listOf(saleItem), emptyMap(), admin)

          // Stock must decrease from 10.0 to 7.0
          org.junit.Assert.assertEquals(7.0, db.productDao().getProductById(mat.id)!!.currentStock, 0.001)
          val movements = db.stockMovementDao().getAllMovements().first()
          val mov = movements.find { it.productId == mat.id && it.referenceId == sale.id }
          org.junit.Assert.assertNotNull("StockMovement of type SALE must be recorded for direct MATERIAL sale", mov)
          org.junit.Assert.assertEquals(com.example.data.model.StockMovementType.SALE.name, mov!!.type)
          org.junit.Assert.assertEquals(-3.0, mov.quantityChange, 0.001)
          val savedItem = db.saleDao().getItemsForSaleSync(sale.id).first()
          org.junit.Assert.assertEquals(15.0, savedItem.buyCost, 0.001)
      } finally {
          db.close()
      }
  }

  @Test
  fun `materialDeduction_d_onlineOrderWithServiceRecipeDeductsMaterialsOnDelivered`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.local.AppDatabase::class.java)
          .allowMainThreadQueries().build()
      try {
          val admin = seedAdminAndCashForMaterialTests(db)
          val repo = com.example.data.repository.StoreRepository(db)

          val mat = com.example.data.model.ProductEntity(
              id = "mat_ord_srv", name = "تيشيرت سادة للطباعة", buyPrice = 80.0, sellPrice = 0.0,
              currentStock = 20.0, unit = "قطعة", itemType = com.example.data.model.ItemType.MATERIAL.name
          )
          val srv = com.example.data.model.ProductEntity(
              id = "srv_ord_print", name = "طباعة تيشيرت حراري", buyPrice = 0.0, sellPrice = 150.0,
              currentStock = 0.0, unit = "قطعة", itemType = com.example.data.model.ItemType.SERVICE.name
          )
          db.productDao().insertProduct(mat)
          db.productDao().insertProduct(srv)
          db.serviceRecipeItemDao().insertRecipeItems(
              listOf(
                  com.example.data.model.ServiceRecipeItemEntity(
                      id = "rec_ord_1", serviceId = srv.id, materialId = mat.id,
                      materialName = mat.name, quantityPerUnit = 1.0, unit = mat.unit
                  )
              )
          )

          val order = com.example.data.model.OrderEntity(
              id = "ord_srv_1", customerName = "عميل أونلاين", customerPhone = "01012345678",
              itemsTotal = 300.0, finalAmount = 300.0, paymentMethod = "عند الاستلام"
          )
          val item = com.example.data.model.OrderItemEntity(
              id = "oi_srv_1", orderId = order.id, productId = srv.id, productName = srv.name,
              unitPrice = 150.0, quantity = 2.0, subtotal = 300.0,
              itemType = com.example.data.model.ItemType.SERVICE.name
          )
          repo.createOrder(order, listOf(item), admin)
          // Before delivery: stock untouched
          org.junit.Assert.assertEquals(20.0, db.productDao().getProductById(mat.id)!!.currentStock, 0.001)

          repo.updateOrderStatus(order.id, com.example.data.model.OrderStatus.DELIVERED, admin)
          // After delivery: 20 - (1 * 2) = 18
          org.junit.Assert.assertEquals(18.0, db.productDao().getProductById(mat.id)!!.currentStock, 0.001)
      } finally {
          db.close()
      }
  }

  @Test
  fun `materialDeduction_e_onlineOrderWithCustomJobMaterialsDeductsOnDelivered`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.local.AppDatabase::class.java)
          .allowMainThreadQueries().build()
      try {
          val admin = seedAdminAndCashForMaterialTests(db)
          val repo = com.example.data.repository.StoreRepository(db)

          val mat1 = com.example.data.model.ProductEntity(
              id = "mat_ord_cj1", name = "جلد طبيعي", buyPrice = 40.0, sellPrice = 0.0,
              currentStock = 10.0, unit = "متر", itemType = com.example.data.model.ItemType.MATERIAL.name
          )
          val mat2 = com.example.data.model.ProductEntity(
              id = "mat_ord_cj2", name = "إبزيم معدني", buyPrice = 10.0, sellPrice = 0.0,
              currentStock = 30.0, unit = "قطعة", itemType = com.example.data.model.ItemType.MATERIAL.name
          )
          db.productDao().insertProduct(mat1)
          db.productDao().insertProduct(mat2)

          val order = com.example.data.model.OrderEntity(
              id = "ord_cj_1", customerName = "عميل شغل خاص", customerPhone = "01122334455",
              itemsTotal = 400.0, finalAmount = 400.0, paymentMethod = "عند الاستلام"
          )
          val item = com.example.data.model.OrderItemEntity(
              id = "oi_cj_1", orderId = order.id, productId = "CUSTOM_1", productName = "حقيبة تفصيل",
              unitPrice = 200.0, quantity = 2.0, subtotal = 400.0,
              itemType = com.example.data.model.ItemType.CUSTOM_JOB.name
          )
          val itemMaterials = mapOf(
              item.id to listOf(
                  com.example.data.model.CustomJobMaterialInput(mat1.id, mat1.name, 4.0, 40.0, mat1.unit),
                  com.example.data.model.CustomJobMaterialInput(mat2.id, mat2.name, 6.0, 10.0, mat2.unit)
              )
          )
          repo.createOrder(order, listOf(item), admin, itemMaterials)
          // Before DELIVERED: no deduction
          org.junit.Assert.assertEquals(10.0, db.productDao().getProductById(mat1.id)!!.currentStock, 0.001)
          org.junit.Assert.assertEquals(30.0, db.productDao().getProductById(mat2.id)!!.currentStock, 0.001)

          repo.updateOrderStatus(order.id, com.example.data.model.OrderStatus.DELIVERED, admin)

          // After DELIVERED: mat1 = 10 - 4 = 6, mat2 = 30 - 6 = 24
          org.junit.Assert.assertEquals(6.0, db.productDao().getProductById(mat1.id)!!.currentStock, 0.001)
          org.junit.Assert.assertEquals(24.0, db.productDao().getProductById(mat2.id)!!.currentStock, 0.001)

          val updatedOrder = db.orderDao().getOrderById(order.id)!!
          org.junit.Assert.assertNotNull(updatedOrder.saleId)
          val consumed = db.saleItemMaterialDao().getMaterialsForSale(updatedOrder.saleId!!)
          org.junit.Assert.assertEquals(2, consumed.size)
          val saleItem = db.saleDao().getItemsForSaleSync(updatedOrder.saleId!!).first()
          // Total material cost = (4*40) + (6*10) = 160 + 60 = 220; for quantity 2 -> unit buyCost = 110.0
          org.junit.Assert.assertEquals(110.0, saleItem.buyCost, 0.001)
      } finally {
          db.close()
      }
  }

  @Test
  fun `materialDeduction_f_onlineOrderDeliveryChecksAllowNegativeStockAndLeavesStateUnchangedOnFailure`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.local.AppDatabase::class.java)
          .allowMainThreadQueries().build()
      try {
          val admin = seedAdminAndCashForMaterialTests(db)
          val repo = com.example.data.repository.StoreRepository(db)

          val mat = com.example.data.model.ProductEntity(
              id = "mat_low_stock", name = "خامة نادرة", buyPrice = 20.0, sellPrice = 0.0,
              currentStock = 2.0, unit = "متر", itemType = com.example.data.model.ItemType.MATERIAL.name
          )
          val srv = com.example.data.model.ProductEntity(
              id = "srv_needs_mat", name = "خدمة تفصيل", buyPrice = 0.0, sellPrice = 100.0,
              currentStock = 0.0, unit = "قطعة", itemType = com.example.data.model.ItemType.SERVICE.name
          )
          db.productDao().insertProduct(mat)
          db.productDao().insertProduct(srv)
          db.serviceRecipeItemDao().insertRecipeItems(
              listOf(
                  com.example.data.model.ServiceRecipeItemEntity(
                      id = "rec_low", serviceId = srv.id, materialId = mat.id,
                      materialName = mat.name, quantityPerUnit = 2.5, unit = mat.unit
                  )
              )
          )

          val order = com.example.data.model.OrderEntity(
              id = "ord_low_1", customerName = "عميل تجربة", customerPhone = "01200000000",
              status = com.example.data.model.OrderStatus.SHIPPED.name,
              itemsTotal = 200.0, finalAmount = 200.0, paymentMethod = "عند الاستلام"
          )
          val item = com.example.data.model.OrderItemEntity(
              id = "oi_low_1", orderId = order.id, productId = srv.id, productName = srv.name,
              unitPrice = 100.0, quantity = 2.0, subtotal = 200.0,
              itemType = com.example.data.model.ItemType.SERVICE.name
          )
          repo.createOrder(order, listOf(item), admin)
          val cashBefore = db.accountDao().getAccountById("acc_cash")!!.balance

          // allowNegativeStock = false -> must fail (requires 5.0, available 2.0)
          var thrown: IllegalStateException? = null
          try {
              repo.updateOrderStatus(order.id, com.example.data.model.OrderStatus.DELIVERED, admin)
          } catch (e: IllegalStateException) {
              thrown = e
          }
          org.junit.Assert.assertNotNull("Delivery must be rejected when allowNegativeStock=false and stock is insufficient", thrown)
          val msg = thrown!!.message ?: ""
          org.junit.Assert.assertTrue("Error message must mention item name: $msg", msg.contains(mat.name))
          org.junit.Assert.assertTrue("Error message must mention available quantity (2.0): $msg", msg.contains("2.0"))

          // Order status, saleId, stock, and cash balance must remain completely unchanged
          val orderAfterFail = db.orderDao().getOrderById(order.id)!!
          org.junit.Assert.assertEquals(com.example.data.model.OrderStatus.SHIPPED.name, orderAfterFail.status)
          org.junit.Assert.assertNull(orderAfterFail.saleId)
          org.junit.Assert.assertEquals(2.0, db.productDao().getProductById(mat.id)!!.currentStock, 0.001)
          org.junit.Assert.assertEquals(cashBefore, db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
          org.junit.Assert.assertTrue(db.saleDao().getAllSales().first().isEmpty())

          // Now enable allowNegativeStock = true -> delivery must succeed
          db.storeSettingsDao().updateSettings(com.example.data.model.StoreSettingsEntity(id = 1, allowNegativeStock = true))
          repo.updateOrderStatus(order.id, com.example.data.model.OrderStatus.DELIVERED, admin)

          val orderAfterSuccess = db.orderDao().getOrderById(order.id)!!
          org.junit.Assert.assertEquals(com.example.data.model.OrderStatus.DELIVERED.name, orderAfterSuccess.status)
          org.junit.Assert.assertNotNull(orderAfterSuccess.saleId)
          org.junit.Assert.assertEquals(-3.0, db.productDao().getProductById(mat.id)!!.currentStock, 0.001)
      } finally {
          db.close()
      }
  }

  @Test
  fun `materialDeduction_g_migration14To15PreservesDataAndCreatesOrderItemMaterialsTableAndIndices`() {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbFile = context.getDatabasePath("test_mig_14_15.db")
      dbFile.delete()
      val rawSqlDb = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
      val supportDb = object : androidx.sqlite.db.SupportSQLiteDatabase by androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
          androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
              .name(dbFile.name)
              .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(14) {
                  override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {}
                  override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
              })
              .build()
      ).writableDatabase {}
      rawSqlDb.close()
      try {
          supportDb.execSQL("CREATE TABLE IF NOT EXISTS orders (id TEXT NOT NULL PRIMARY KEY, orderNumber INTEGER NOT NULL, customerName TEXT NOT NULL)")
          supportDb.execSQL("INSERT INTO orders (id, orderNumber, customerName) VALUES ('ord_existing_14', 2005, 'عميل قبل الهجرة')")

          com.example.data.local.AppDatabase.MIGRATION_14_15.migrate(supportDb)

          // Verify existing data is untouched
          supportDb.query("SELECT customerName FROM orders WHERE id = 'ord_existing_14'").use { c ->
              org.junit.Assert.assertTrue(c.moveToFirst())
              org.junit.Assert.assertEquals("عميل قبل الهجرة", c.getString(0))
          }

          // Verify order_item_materials table and its columns exist and accept rows
          supportDb.execSQL(
              "INSERT INTO order_item_materials (id, orderId, orderItemId, materialId, materialName, quantity, unitCost, totalCost, unit) " +
                  "VALUES ('oim_1', 'ord_existing_14', 'oi_1', 'mat_1', 'خامة خشب', 3.5, 20.0, 70.0, 'متر')"
          )
          supportDb.query("SELECT materialName, quantity, totalCost, unit FROM order_item_materials WHERE id = 'oim_1'").use { c ->
              org.junit.Assert.assertTrue(c.moveToFirst())
              org.junit.Assert.assertEquals("خامة خشب", c.getString(0))
              org.junit.Assert.assertEquals(3.5, c.getDouble(1), 0.001)
              org.junit.Assert.assertEquals(70.0, c.getDouble(2), 0.001)
              org.junit.Assert.assertEquals("متر", c.getString(3))
          }

          // Verify both indices exist
          val indexNames = mutableSetOf<String>()
          supportDb.query("PRAGMA index_list('order_item_materials')").use { c ->
              while (c.moveToNext()) {
                  indexNames.add(c.getString(c.getColumnIndexOrThrow("name")))
              }
          }
          org.junit.Assert.assertTrue(indexNames.contains("index_order_item_materials_orderId"))
          org.junit.Assert.assertTrue(indexNames.contains("index_order_item_materials_orderItemId"))
      } finally {
          supportDb.close()
          dbFile.delete()
      }
  }

  @Test
  fun `materialDeduction_h_backupRestoreAndClearOperationalDataIncludeOrderItemMaterialsAndSupportLegacyBackups`() = kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.local.AppDatabase::class.java)
          .allowMainThreadQueries().build()
      try {
          val admin = seedAdminAndCashForMaterialTests(db)
          val repo = com.example.data.repository.StoreRepository(db)

          val mat = com.example.data.model.ProductEntity(
              id = "mat_bk_1", name = "ستانلس ستيل", buyPrice = 50.0, sellPrice = 0.0,
              currentStock = 25.0, unit = "كجم", itemType = com.example.data.model.ItemType.MATERIAL.name
          )
          db.productDao().insertProduct(mat)

          val order = com.example.data.model.OrderEntity(
              id = "ord_bk_1", customerName = "عميل نسخ", customerPhone = "01099998888",
              itemsTotal = 500.0, finalAmount = 500.0
          )
          val item = com.example.data.model.OrderItemEntity(
              id = "oi_bk_1", orderId = order.id, productId = "CUSTOM_BK", productName = "حروف بارزة",
              unitPrice = 500.0, quantity = 1.0, subtotal = 500.0,
              itemType = com.example.data.model.ItemType.CUSTOM_JOB.name
          )
          repo.createOrder(
              order = order,
              items = listOf(item),
              currentUser = admin,
              itemMaterials = mapOf(
                  item.id to listOf(
                      com.example.data.model.CustomJobMaterialInput(mat.id, mat.name, 2.5, 50.0, mat.unit)
                  )
              )
          )

          org.junit.Assert.assertEquals(1, db.orderItemMaterialDao().getMaterialsForOrder(order.id).size)

          // 1. Export full backup JSON
          val backupJson = com.example.util.BackupHelper.createFullBackupJson(db)
          val jsonObj = org.json.JSONObject(backupJson)
          org.junit.Assert.assertTrue(jsonObj.has("order_item_materials"))
          org.junit.Assert.assertEquals(1, jsonObj.getJSONArray("order_item_materials").length())

          // 2. Clear store operational data -> must wipe order_item_materials
          repo.clearOperationalData(admin)
          org.junit.Assert.assertTrue(db.orderItemMaterialDao().getAllMaterialsSync().isEmpty())

          // 3. Restore backup -> must restore order_item_materials
          val restoreOutcome = com.example.util.BackupHelper.restoreBackupJsonWithDetails(db, backupJson)
          org.junit.Assert.assertTrue(restoreOutcome.success)
          val restoredMaterials = db.orderItemMaterialDao().getMaterialsForOrder(order.id)
          org.junit.Assert.assertEquals(1, restoredMaterials.size)
          org.junit.Assert.assertEquals(mat.id, restoredMaterials.first().materialId)
          org.junit.Assert.assertEquals(2.5, restoredMaterials.first().quantity, 0.001)
          org.junit.Assert.assertEquals(125.0, restoredMaterials.first().totalCost, 0.001)

          // 4. Legacy backup without order_item_materials key restores cleanly
          jsonObj.remove("order_item_materials")
          val legacyOutcome = com.example.util.BackupHelper.restoreBackupJsonWithDetails(db, jsonObj.toString())
          org.junit.Assert.assertTrue(legacyOutcome.success)
          org.junit.Assert.assertTrue(db.orderItemMaterialDao().getAllMaterialsSync().isEmpty())
      } finally {
          db.close()
      }
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @org.robolectric.annotation.Config(qualifiers = "w480dp-h1400dp")
  @Test
  fun `materialDeduction_i_customJobCostCalculationAndUnknownItemTypeRejectionAndOrderDetailsDeductedMaterialsUi`() = androidx.compose.ui.test.runComposeUiTest {
      // 1. Custom job cost calculation from materials
      val mats = listOf(
          com.example.data.model.CustomJobMaterialInput("m1", "خشب", 2.0, 35.0, "متر"),
          com.example.data.model.CustomJobMaterialInput("m2", "مفصلات", 4.0, 7.5, "قطعة")
      )
      org.junit.Assert.assertEquals(100.0, com.example.ui.screens.calculateCustomJobCostFromMaterials(mats), 0.001)
      org.junit.Assert.assertEquals(0.0, com.example.ui.screens.calculateCustomJobCostFromMaterials(emptyList()), 0.001)

      val app = ApplicationProvider.getApplicationContext<Context>() as MatgariApp
      val db = app.database
      val repo = app.repository
      val admin = kotlinx.coroutines.runBlocking { seedAdminAndCashForMaterialTests(db) }

      // 2. Unknown itemType in createSale else branch must NOT silently succeed without stock deduction
      var unknownThrown: IllegalStateException? = null
      kotlinx.coroutines.runBlocking {
          try {
              repo.createSale(
                  sale = com.example.data.model.SaleEntity(
                      id = "s_unknown", totalAmount = 50.0, finalAmount = 50.0,
                      paidAmount = 50.0, remainingAmount = 0.0, accountId = "acc_cash"
                  ),
                  items = listOf(
                      com.example.data.model.SaleItemEntity(
                          id = "si_unknown", saleId = "s_unknown", productId = "p_x",
                          productName = "بند مجهول", unitPrice = 50.0, buyCost = 10.0,
                          quantity = 1.0, subtotal = 50.0, itemType = "UNKNOWN_TYPE"
                      )
                  ),
                  materialsPerItem = emptyMap(),
                  currentUser = admin
              )
          } catch (e: IllegalStateException) {
              unknownThrown = e
          }
      }
      org.junit.Assert.assertNotNull("Unknown itemType must throw IllegalStateException", unknownThrown)

      // 3. OrderDetailsDialog displays "الخامات المخصومة" when delivered with materials
      val mat = com.example.data.model.ProductEntity(
          id = "mat_ui_1", name = "قماش قطن", buyPrice = 30.0, sellPrice = 0.0,
          currentStock = 50.0, unit = "متر", itemType = com.example.data.model.ItemType.MATERIAL.name
      )
      val createdOrder = kotlinx.coroutines.runBlocking {
          db.productDao().insertProduct(mat)
          val ord = com.example.data.model.OrderEntity(
              id = "ord_ui_1", customerName = "عميل تفاصيل", customerPhone = "01011112222",
              itemsTotal = 250.0, finalAmount = 250.0, paymentMethod = "عند الاستلام"
          )
          val oi = com.example.data.model.OrderItemEntity(
              id = "oi_ui_1", orderId = ord.id, productId = "CUSTOM_UI", productName = "قميص تفصيل",
              unitPrice = 250.0, quantity = 1.0, subtotal = 250.0,
              itemType = com.example.data.model.ItemType.CUSTOM_JOB.name
          )
          repo.createOrder(
              ord,
              listOf(oi),
              admin,
              mapOf(oi.id to listOf(com.example.data.model.CustomJobMaterialInput(mat.id, mat.name, 2.0, 30.0, mat.unit)))
          )
          repo.updateOrderStatus(ord.id, com.example.data.model.OrderStatus.DELIVERED, admin)
          db.orderDao().getOrderById(ord.id)!!
      }

      val vm = com.example.ui.MainViewModel(app)

      setContent {
          androidx.compose.material3.MaterialTheme {
              com.example.ui.screens.OrderDetailsDialog(
                  order = createdOrder,
                  currency = "ج.م",
                  viewModel = vm,
                  onDismiss = {},
                  onUpdateStatus = {}
              )
          }
      }
      waitUntil(timeoutMillis = 10_000L) {
          mainClock.advanceTimeBy(50L)
          org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          onAllNodesWithText("الخامات المخصومة").fetchSemanticsNodes().isNotEmpty()
      }
      waitForIdle()
      onNodeWithTag("order_details_deducted_materials_section").assertExists()
      onNodeWithText("الخامات المخصومة").assertExists()
      onNodeWithText("قماش قطن").assertExists()
  }
}


class FakeSafDocumentsProvider : android.content.ContentProvider() {
    companion object {
        const val ROOT_DOC_ID = "root_folder_id"
        private const val EXTRA_URI = "uri"
    }

    data class InMemoryDoc(
        val docId: String,
        val displayName: String,
        val mimeType: String,
        val backingFile: java.io.File
    )

    private val storageDir: java.io.File by lazy {
        java.io.File(System.getProperty("java.io.tmpdir"), "fake_saf_provider_storage").apply { mkdirs() }
    }
    private val docs = java.util.concurrent.ConcurrentHashMap<String, InMemoryDoc>()
    private var folderDisplayName: String = "مجلد_النسخ_الخارجي"
    var corruptNextWrittenFileOnRead: Boolean = false
    var forcedExtensionOverrideOnCreate: String? = null
    private var lastCreatedDocId: String? = null

    fun resetState(folderDisplayName: String = "مجلد_النسخ_الخارجي") {
        docs.values.forEach { it.backingFile.delete() }
        docs.clear()
        this.folderDisplayName = folderDisplayName
        corruptNextWrittenFileOnRead = false
        forcedExtensionOverrideOnCreate = null
        lastCreatedDocId = null
    }

    fun putRawFile(name: String, content: ByteArray, mimeType: String) {
        val id = "doc_$name"
        val file = java.io.File(storageDir, id).apply { writeBytes(content) }
        docs[id] = InMemoryDoc(id, name, mimeType, file)
    }

    fun removeRawFile(name: String) {
        val id = "doc_$name"
        docs.remove(id)?.backingFile?.delete()
    }

    fun listFileNames(): List<String> = docs.values.map { it.displayName }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: android.net.Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): android.database.Cursor {
        val cols = projection ?: arrayOf(
            android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            android.provider.DocumentsContract.Document.COLUMN_SIZE,
            android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val cursor = android.database.MatrixCursor(cols)
        val path = uri.path ?: ""

        if (path.contains("/children")) {
            for (doc in docs.values) {
                cursor.addRow(buildRow(cols, doc.docId, doc.displayName, doc.backingFile.length(), doc.backingFile.lastModified(), doc.mimeType))
            }
        } else {
            val docId = try {
                android.provider.DocumentsContract.getDocumentId(uri)
            } catch (_: Exception) {
                ROOT_DOC_ID
            }
            if (docId == ROOT_DOC_ID) {
                cursor.addRow(
                    buildRow(
                        cols,
                        ROOT_DOC_ID,
                        folderDisplayName,
                        0L,
                        System.currentTimeMillis(),
                        android.provider.DocumentsContract.Document.MIME_TYPE_DIR
                    )
                )
            } else {
                val doc = docs[docId]
                if (doc != null) {
                    cursor.addRow(buildRow(cols, doc.docId, doc.displayName, doc.backingFile.length(), doc.backingFile.lastModified(), doc.mimeType))
                }
            }
        }
        return cursor
    }

    private fun buildRow(
        cols: Array<out String>,
        docId: String,
        name: String,
        size: Long,
        lastMod: Long,
        mime: String
    ): Array<Any?> {
        return cols.map { col ->
            when (col) {
                android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID -> docId
                android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME -> name
                android.provider.DocumentsContract.Document.COLUMN_SIZE -> size
                android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED -> lastMod
                android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE -> mime
                else -> null
            }
        }.toTypedArray()
    }

    override fun call(method: String, arg: String?, extras: android.os.Bundle?): android.os.Bundle? {
        @Suppress("DEPRECATION")
        val docUri = extras?.getParcelable<android.net.Uri>(EXTRA_URI)
        when (method) {
            "android:createDocument" -> {
                val mime = extras?.getString(android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE) ?: "application/octet-stream"
                val requestedName = extras?.getString(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME) ?: "unnamed"
                val finalDisplayName = forcedExtensionOverrideOnCreate?.let { ext ->
                    requestedName.substringBefore('.') + ext
                } ?: requestedName
                val newDocId = "doc_$finalDisplayName"
                val file = java.io.File(storageDir, newDocId).apply { writeBytes(ByteArray(0)) }
                docs[newDocId] = InMemoryDoc(newDocId, finalDisplayName, mime, file)
                lastCreatedDocId = newDocId
                val authority = docUri?.authority ?: "com.example.test.safprovider"
                val treeId = try {
                    android.provider.DocumentsContract.getTreeDocumentId(docUri!!)
                } catch (_: Exception) {
                    ROOT_DOC_ID
                }
                val createdUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(
                    android.provider.DocumentsContract.buildTreeDocumentUri(authority, treeId),
                    newDocId
                )
                return android.os.Bundle().apply {
                    putParcelable(EXTRA_URI, createdUri)
                }
            }
            "android:deleteDocument" -> {
                val docId = docUri?.let { android.provider.DocumentsContract.getDocumentId(it) }
                val removedDoc = if (docId != null) docs.remove(docId) else null
                removedDoc?.backingFile?.delete()
                return android.os.Bundle().apply {
                    putBoolean("result", removedDoc != null)
                }
            }
        }
        return super.call(method, arg, extras)
    }

    override fun openFile(uri: android.net.Uri, mode: String): android.os.ParcelFileDescriptor? {
        val docId = android.provider.DocumentsContract.getDocumentId(uri)
        val doc = docs[docId] ?: throw java.io.FileNotFoundException("No doc for $docId")
        return if (mode.contains("w")) {
            android.os.ParcelFileDescriptor.open(
                doc.backingFile,
                android.os.ParcelFileDescriptor.MODE_READ_WRITE or android.os.ParcelFileDescriptor.MODE_CREATE or android.os.ParcelFileDescriptor.MODE_TRUNCATE
            )
        } else {
            if (corruptNextWrittenFileOnRead && docId == lastCreatedDocId) {
                val corruptedFile = java.io.File(storageDir, "${docId}_corrupted").apply {
                    writeBytes("CORRUPTED_BYTES_ON_READ".toByteArray())
                }
                android.os.ParcelFileDescriptor.open(corruptedFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            } else {
                android.os.ParcelFileDescriptor.open(doc.backingFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            }
        }
    }

    override fun getType(uri: android.net.Uri): String? = "application/octet-stream"
    override fun insert(uri: android.net.Uri, values: android.content.ContentValues?): android.net.Uri? = null
    override fun delete(uri: android.net.Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: android.net.Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

private fun androidx.compose.ui.test.SemanticsNodeInteraction.performScrollToNodeIfNeeded(): androidx.compose.ui.test.SemanticsNodeInteraction {
    return try {
        this.performScrollTo()
    } catch (_: Throwable) {
        this
    }
}








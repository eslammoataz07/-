package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.screens.ConflictActionTarget
import com.example.ui.screens.presentSyncConflict
import com.example.util.SecurityUtils
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * اختبار SALE_OVER_RETURN_CONFLICT عند تسجيل مرتجعين offline على جهازين لنفس بند فاتورة البيع:
 * - يتجاوز مجموع المرتجع الكمية المباعة -> يُسجَّل تنبيه بالفاتورتين والمبلغ الزائد دون حذف تلقائي.
 * - لا يُسجَّل تنبيه عندما يساوي مجموع المرتجع الكمية المباعة بالضبط.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SaleOverReturnConflictSyncTest {

    private lateinit var app: MatgariApp
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_sale_over_return"
    private val syncPassword = "Matgari#SaleOverRet!2026"
    private val token = "drive_access_token_valid"
    private var nowMs = 1_760_400_000_000L

    private data class DeviceNode(
        val id: String,
        val name: String,
        var index: Int,
        var registeredAt: Long,
        val db: AppDatabase,
        val repo: StoreRepository,
        val keyStore: SyncKeyStore,
        val engine: SyncEngine
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
    }

    private fun createNode(id: String, name: String): DeviceNode {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(db)
        val ksPrefsName = "ks_over_ret_${id}_${UUID.randomUUID()}"
        app.getSharedPreferences(ksPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val ks = SyncKeyStore(app, ksPrefsName)
        var currentIndex = 0
        var currentRegAt = 0L
        var nodeRef: DeviceNode? = null
        val repo = StoreRepository(db = db, deviceIndexProvider = { currentIndex })
        val engine = SyncEngine(
            db = db,
            transport = transport,
            keyStore = ks,
            deviceIdProvider = { id },
            deviceNameProvider = { name },
            deviceIndexProvider = { currentIndex },
            onDeviceIndexAssigned = { assigned ->
                currentIndex = assigned
                nodeRef?.index = assigned
            },
            registeredAtProvider = { currentRegAt },
            onRegisteredAtAssigned = { reg ->
                currentRegAt = reg
                nodeRef?.registeredAt = reg
            },
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )
        runBlocking { db.syncDao().setDeviceId(id) }
        return DeviceNode(id, name, currentIndex, currentRegAt, db, repo, ks, engine).also {
            nodeRef = it
        }
    }

    private suspend fun createAdminUser(db: AppDatabase, id: String = "user_admin"): UserEntity {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7531", salt)
        val admin = UserEntity(
            id = id,
            username = "owner",
            fullName = "صاحب المتجر",
            role = UserRole.ADMIN.name,
            pinCode = "",
            pinHash = hash,
            pinSalt = salt,
            mustChangePin = false,
            isActive = true,
            permissions = Permissions.getAllPermissions().joinToString(",")
        )
        db.userDao().insertUser(admin)
        return admin
    }

    private suspend fun setupTwoSyncedPeers(): Triple<DeviceNode, DeviceNode, UserEntity> {
        val devA = createNode("dev_ret_A", "جهاز A")
        val devB = createNode("dev_ret_B", "جهاز B")
        val admin = createAdminUser(devA.db)

        devA.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر المرتجعات"))
        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "عام"))
        devA.db.accountDao().insertAccount(
            AccountEntity(id = "acc_cash", name = "الخزينة الرئيسية", type = AccountType.CASH_DRAWER.name, balance = 5_000.0, isDefault = true)
        )
        devA.db.customerDao().insertCustomer(
            CustomerEntity(id = "cust_1", name = "عميل اختبار", phone = "01011112222", balance = 0.0, creditLimit = 5_000.0)
        )
        devA.db.productDao().insertProduct(
            ProductEntity(
                id = "prod_1",
                name = "تيشيرت قطن",
                categoryId = "cat_1",
                buyPrice = 15.0,
                sellPrice = 25.0,
                currentStock = 30.0
            )
        )

        devA.engine.createNewStore(token, storeId, "متجر المرتجعات", syncPassword, admin).getOrThrow()
        nowMs += 1_000L
        assertTrue(devB.engine.connectToExistingStore(token, syncPassword).getOrThrow() is ConnectToStoreResult.Connected)
        return Triple(devA, devB, admin)
    }

    @Test
    fun offlineOverReturnOnSameSaleLine_recordsConflictWithBothReturnNumbersAndExcessAmountWithoutDeletion() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()

        nowMs += 1_000L
        val saleItemId = "si_over_1"
        val sale = devA.repo.createSale(
            sale = SaleEntity(
                id = "sale_over_ret_1",
                customerId = "cust_1",
                customerName = "عميل اختبار",
                totalAmount = 250.0,
                finalAmount = 250.0,
                paidAmount = 250.0,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = "acc_cash",
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = saleItemId,
                    saleId = "sale_over_ret_1",
                    productId = "prod_1",
                    productName = "تيشيرت قطن",
                    unitPrice = 25.0,
                    buyCost = 15.0,
                    quantity = 10.0,
                    subtotal = 250.0
                )
            ),
            currentUser = admin
        )

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        // Device A offline: return 6 (6 * 25 = 150)
        nowMs += 1_000L
        devA.repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    productId = "prod_1",
                    productName = "تيشيرت قطن",
                    quantity = 6.0,
                    unitPrice = 25.0,
                    subtotal = 150.0,
                    saleItemId = saleItemId
                )
            ),
            reason = "مرتجع جهاز A",
            refundAccountId = "acc_cash",
            currentUser = admin
        )

        // Device B offline: return 6 (combined 12 > 10, excess qty 2, excess amount = 50.00)
        nowMs += 1_000L
        devB.repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    productId = "prod_1",
                    productName = "تيشيرت قطن",
                    quantity = 6.0,
                    unitPrice = 25.0,
                    subtotal = 150.0,
                    saleItemId = saleItemId
                )
            ),
            reason = "مرتجع جهاز B",
            refundAccountId = "acc_cash",
            currentUser = admin
        )

        // Sync both ways
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        val expectedConflictId = "${SyncConflictEntity.TYPE_SALE_OVER_RETURN_CONFLICT}:$saleItemId"

        for (node in listOf(devA, devB)) {
            val returns = node.db.returnDao().getReturnsForInvoice(sale.id)
            assertEquals("Both returns must remain preserved without auto-deletion on ${node.name}", 2, returns.size)
            assertEquals("Return numbers must be unique on ${node.name}", 2, returns.map { it.returnNumber }.toSet().size)

            val conflict = node.db.syncDao().getConflictById(expectedConflictId)
            assertNotNull("Expected SALE_OVER_RETURN_CONFLICT on ${node.name}", conflict)
            assertEquals(SyncConflictEntity.TYPE_SALE_OVER_RETURN_CONFLICT, conflict!!.type)
            assertFalse(conflict.resolved)
            assertTrue("Expected sale invoice number in title: ${conflict.titleAr}", conflict.titleAr.contains("#${sale.invoiceNumber}"))
            assertTrue("Expected sale invoice number in details: ${conflict.detailsAr}", conflict.detailsAr.contains("#${sale.invoiceNumber}"))

            for (ret in returns) {
                assertTrue(
                    "Expected return invoice #${ret.returnNumber} in details: ${conflict.detailsAr}",
                    conflict.detailsAr.contains("#${ret.returnNumber}")
                )
            }
            assertTrue(
                "Expected excess amount 50.00 in details: ${conflict.detailsAr}",
                conflict.detailsAr.contains("50.00")
            )
            assertTrue(
                "Expected no-deletion notice in details: ${conflict.detailsAr}",
                conflict.detailsAr.contains("دون حذف")
            )

            val pres = presentSyncConflict(conflict)
            assertTrue(pres.isCritical)
            assertEquals(ConflictActionTarget.SALES, pres.actionTarget)
        }
    }

    @Test
    fun offlineExactFullReturnAcrossTwoDevices_doesNotTriggerOverReturnConflict() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()

        nowMs += 1_000L
        val saleItemId = "si_exact_1"
        val sale = devA.repo.createSale(
            sale = SaleEntity(
                id = "sale_exact_ret_1",
                customerId = "cust_1",
                customerName = "عميل اختبار",
                totalAmount = 250.0,
                finalAmount = 250.0,
                paidAmount = 250.0,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = "acc_cash",
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = saleItemId,
                    saleId = "sale_exact_ret_1",
                    productId = "prod_1",
                    productName = "تيشيرت قطن",
                    unitPrice = 25.0,
                    buyCost = 15.0,
                    quantity = 10.0,
                    subtotal = 250.0
                )
            ),
            currentUser = admin
        )

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        // Device A returns 4, Device B returns 6 -> total 10 == 10 (exact full return)
        nowMs += 1_000L
        devA.repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(
                ReturnItemEntity(productId = "prod_1", productName = "تيشيرت قطن", quantity = 4.0, unitPrice = 25.0, subtotal = 100.0, saleItemId = saleItemId)
            ),
            reason = "مرتجع جزئي A",
            refundAccountId = "acc_cash",
            currentUser = admin
        )
        nowMs += 1_000L
        devB.repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(
                ReturnItemEntity(productId = "prod_1", productName = "تيشيرت قطن", quantity = 6.0, unitPrice = 25.0, subtotal = 150.0, saleItemId = saleItemId)
            ),
            reason = "مرتجع جزئي B",
            refundAccountId = "acc_cash",
            currentUser = admin
        )

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        for (node in listOf(devA, devB)) {
            assertEquals(SaleStatus.RETURNED.name, node.db.saleDao().getSaleById(sale.id)!!.status)
            assertTrue(
                "Expected NO SALE_OVER_RETURN_CONFLICT on ${node.name}",
                node.db.syncDao().getAllConflicts().none { it.type == SyncConflictEntity.TYPE_SALE_OVER_RETURN_CONFLICT }
            )
        }
    }
}

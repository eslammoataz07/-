package com.example

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.FullSyncCodec
import com.example.cloud.SyncLocalApplier
import com.example.cloud.SyncLogLine
import com.example.cloud.SyncTableRegistry
import com.example.core.security.AuthManager
import com.example.data.local.AppDatabase
import com.example.data.local.SyncTriggers
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.SecurityUtils
import com.example.util.UnitPolicy
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FiveTargetedFixesTest {

    private lateinit var app: MatgariApp
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        SyncTriggers.installAll(db.openHelper.writableDatabase, forceReinstall = true)
        repo = StoreRepository(db)
        admin = UserEntity(
            id = "admin_fix",
            username = "admin_fix",
            fullName = "مدير الاختبار",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true,
            mustChangePin = false
        )
        runBlocking {
            db.userDao().insertUser(admin)
            db.storeSettingsDao().updateSettings(
                StoreSettingsEntity(id = 1, storeName = "متجري", activeUserId = admin.id)
            )
            db.accountDao().insertAccount(
                AccountEntity(
                    id = "acc_cash",
                    name = "الخزينة",
                    type = AccountType.CASH_DRAWER.name,
                    balance = 0.0,
                    isDefault = true
                )
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    // ------------------------------------------------------------------
    // 1) AuthManager: Arabic/Persian digits + trim + reject mustChangePin
    // ------------------------------------------------------------------
    @Test
    fun item1_authManager_normalizesArabicDigits_andRejectsMustChangePinAdmin() = runBlocking {
        val auth = AuthManager.createForTesting(
            context = app,
            db = db,
            prefsSuffix = "five_fixes_${UUID.randomUUID()}"
        )
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7391", salt)
        val eligibleAdmin = admin.copy(pinSalt = salt, pinHash = hash, mustChangePin = false)
        db.userDao().updateUser(eligibleAdmin)

        // verifyAdminPin accepts Arabic-Indic & Persian digits with surrounding spaces
        val arabicVerify = auth.verifyAdminPin("  ٧٣٩١  ", "عملية اختبار")
        assertTrue("verifyAdminPin should accept Arabic digits with spaces", arabicVerify.isSuccess)
        assertEquals(eligibleAdmin.id, arabicVerify.getOrThrow().id)

        val persianVerify = auth.verifyAdminPin(" ۷۳۹۱ ", "عملية اختبار")
        assertTrue("verifyAdminPin should accept Persian digits with spaces", persianVerify.isSuccess)

        // reauthenticateWithPin accepts Arabic digits with whitespace
        auth.setCurrentUserForTesting(eligibleAdmin)
        val reauthRes = auth.reauthenticateWithPin("  ٧٣٩١\t", "الإعدادات")
        assertTrue("reauthenticateWithPin should accept Arabic digits with spaces", reauthRes.isSuccess)

        // setPatternForUser (verifyPinForPatternChange) accepts Arabic digits for target user
        val patternSalt = SecurityUtils.generateSalt()
        val patternHash = SecurityUtils.hashPin("4826", patternSalt)
        val cashier = UserEntity(
            id = "cashier_1",
            username = "cashier_1",
            fullName = "كاشير",
            role = UserRole.SALES.name,
            permissions = Permissions.POS_SELL,
            pinSalt = patternSalt,
            pinHash = patternHash,
            isActive = true,
            mustChangePin = false
        )
        db.userDao().insertUser(cashier)
        val patternRes = auth.setPatternForUser(
            targetUserId = cashier.id,
            currentPin = " ٤٨٢٦ ",
            pattern = listOf(0, 1, 2, 5, 8),
            confirmPattern = listOf(0, 1, 2, 5, 8)
        )
        assertTrue("setPatternForUser should normalize Arabic digits: ${patternRes.exceptionOrNull()}", patternRes.isSuccess)

        // Reject delegation from an admin whose mustChangePin = true (both solo & alongside eligible admin)
        val tempSalt = SecurityUtils.generateSalt()
        val tempHash = SecurityUtils.hashPin("5588", tempSalt)
        val tempAdmin = UserEntity(
            id = "temp_admin",
            username = "temp_admin",
            fullName = "مدير مؤقت",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            pinSalt = tempSalt,
            pinHash = tempHash,
            isActive = true,
            mustChangePin = true
        )
        db.userDao().updateUser(eligibleAdmin.copy(isActive = false))
        db.userDao().insertUser(tempAdmin)

        val soloTempRes = auth.verifyAdminPin("5588", "مسح بيانات")
        assertTrue("verifyAdminPin must reject admin with mustChangePin=true", soloTempRes.isFailure)

        val tempRemovePatternRes = auth.removePatternForUser(cashier.id, "5588")
        assertTrue("verifyPinForPatternChange must reject admin fallback with mustChangePin=true", tempRemovePatternRes.isFailure)

        // Also rejected when another eligible admin exists
        db.userDao().updateUser(eligibleAdmin.copy(isActive = true))
        val mixedTempRes = auth.verifyAdminPin("٥٥٨٨", "مسح بيانات")
        assertTrue("verifyAdminPin must reject temp admin PIN even when another admin is eligible", mixedTempRes.isFailure)
    }

    // ------------------------------------------------------------------
    // 2) clearOperationalDataInternal: local wipe must not propagate to
    //    Drive/LAN unless explicitly requested; clears pending sync state
    // ------------------------------------------------------------------
    @Test
    fun item2_clearOperationalData_doesNotPropagateLocally_andPropagatesOnlyExplicitly() = runBlocking {
        db.syncDao().setDeviceId("dev_local_1")
        db.productDao().insertProduct(
            ProductEntity(id = "prod_w1", name = "صنف 1", buyPrice = 10.0, sellPrice = 20.0, currentStock = 5.0)
        )
        db.customerDao().insertCustomer(CustomerEntity(id = "cust_w1", name = "عميل 1", balance = 50.0))
        db.syncDao().insertEventIgnore(
            SyncEventEntity(id = "evt_w1", eventType = SyncEventEntity.TYPE_ORDER_STATUS, targetId = "ord_1", hlc = "1:0:dev_local_1", deviceId = "dev_local_1")
        )
        db.syncDao().insertConflictIgnore(
            SyncConflictEntity(id = "cnf_w1", type = SyncConflictEntity.TYPE_UNIQUE_NUMBER_CONFLICT, entityType = "sales", entityId = "s1", titleAr = "تعارض", detailsAr = "تفاصيل")
        )
        db.lanSyncDao().insertLogIgnore(
            LanSyncLogEntity(eventKey = "ek_1", originDeviceId = "dev_local_1", originSeq = 1L, lineJson = "{}")
        )
        db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 7L)
        db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_OUTBOX_UPLOADED_SEQ, 4L)

        // Default local wipe must NOT emit DELETE tombstones or outbox rows, and must clean pending sync state
        repo.clearOperationalData(admin)

        assertNull(db.productDao().getProductById("prod_w1"))
        assertNull(db.customerDao().getCustomerById("cust_w1"))
        assertEquals(0, db.syncDao().countPendingOutbox())
        assertEquals(0, db.syncDao().getAllTombstones().size)
        assertEquals(0, db.syncDao().getAllEvents().size)
        assertEquals(0, db.syncDao().getUnresolvedConflicts().size)
        assertEquals(0, db.lanSyncDao().countAllLogEntries())
        assertEquals(7L, db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ))
        assertEquals(0L, db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_OUTBOX_UPLOADED_SEQ))
        assertEquals("0", db.syncDao().getStateValue(SyncStateEntity.KEY_APPLYING_REMOTE))

        // Triggers must remain active after local wipe
        db.productDao().insertProduct(
            ProductEntity(id = "prod_after", name = "صنف بعد المسح", buyPrice = 5.0, sellPrice = 10.0, currentStock = 2.0)
        )
        assertTrue(
            "Triggers must stay enabled after local wipe",
            db.syncDao().getPendingOutboxBatch(50).any { it.tableName == SyncTableRegistry.TABLE_PRODUCTS && it.entityId == "prod_after" }
        )

        // Explicit propagateToOtherDevices = true MUST record DELETE tombstones & outbox entries
        repo.clearOperationalData(admin, propagateToOtherDevices = true)
        assertTrue(
            "Explicit propagated wipe must record DELETE tombstone for prod_after",
            db.syncDao().getTombstone(SyncTableRegistry.TABLE_PRODUCTS, "prod_after") != null
        )
        assertTrue(
            "Explicit propagated wipe must enqueue DELETE in sync_outbox",
            db.syncDao().getPendingOutboxBatch(100).any {
                it.tableName == SyncTableRegistry.TABLE_PRODUCTS && it.entityId == "prod_after" && it.opType == "DELETE"
            }
        )
    }

    // ------------------------------------------------------------------
    // 3) UnitPolicy numeric parsing used by Accounts, Expenses/Income,
    //    and Products screens: normalize Arabic digits, never coerce bad text to 0
    // ------------------------------------------------------------------
    @Test
    fun item3_numericAmountParsing_normalizesArabicDigits_andRejectsInvalidInput() {
        assertEquals(125.5, UnitPolicy.parseNonNegativeAmountOrNull("١٢٥٫٥٠")!!, 0.0001)
        assertEquals(750.25, UnitPolicy.parseNonNegativeAmountOrNull(" ۷۵۰،٢٥ ")!!, 0.0001)
        assertEquals(0.0, UnitPolicy.parseNonNegativeAmountOrNull("٠")!!, 0.0001)
        assertEquals(0.5, UnitPolicy.parseNonNegativeAmountOrNull(".٥")!!, 0.0001)

        // Invalid inputs must return null rather than silently turning into 0.0
        listOf("", "   ", "abc", "12..5", "-5", "10d", "NaN", "Infinity", "١٢abc").forEach { bad ->
            assertNull("Expected null for invalid amount '$bad'", UnitPolicy.parseNonNegativeAmountOrNull(bad))
        }
        assertEquals("125.5", UnitPolicy.normalizeDecimalInput("١٢٥٫٥"))
    }

    // ------------------------------------------------------------------
    // 4) SyncLocalApplier direct single-row by-id DAO lookups
    // ------------------------------------------------------------------
    @Test
    fun item4_directByIdDaoQueries_returnMatchingRowInSyncLocalApplier() = runBlocking {
        val saleItem = SaleItemEntity(id = "si_1", saleId = "s1", productId = "p1", productName = "صنف", quantity = 1.0, unitPrice = 10.0, buyCost = 5.0, subtotal = 10.0)
        val saleMat = SaleItemMaterialEntity(id = "sm_1", saleId = "s1", saleItemId = "si_1", materialId = "m1", materialName = "خامة", quantityConsumed = 2.0, unit = "جم", unitCost = 1.0, totalCost = 2.0)
        val purItem = PurchaseItemEntity(id = "pi_1", purchaseId = "po1", productId = "p1", productName = "صنف", quantity = 3.0, unitBuyPrice = 5.0, subtotal = 15.0)
        val retItem = ReturnItemEntity(id = "ri_1", returnId = "r1", saleItemId = "si_1", productId = "p1", productName = "صنف", quantity = 1.0, unitPrice = 10.0, subtotal = 10.0)
        val ordItem = OrderItemEntity(id = "oi_1", orderId = "o1", productId = "p1", productName = "صنف", quantity = 2.0, unitPrice = 10.0, subtotal = 20.0)
        val ordMat = OrderItemMaterialEntity(id = "om_1", orderId = "o1", orderItemId = "oi_1", materialId = "m1", materialName = "خامة", quantity = 1.5, unit = "متر", unitCost = 2.0, totalCost = 3.0)
        val recipeItem = ServiceRecipeItemEntity(id = "rc_1", serviceId = "svc1", materialId = "m1", materialName = "خامة", quantityPerUnit = 1.0, unit = "قطعة")
        val countEntity = InventoryCountEntity(id = "cnt_1", title = "جرد 1", status = "APPROVED", date = 1000L)
        val countItem = InventoryCountItemEntity(id = "ci_1", countId = "cnt_1", productId = "p1", productName = "صنف", systemQty = 5.0, actualQty = 4.0, varianceQty = -1.0, unitCost = 5.0)

        db.saleDao().insertSaleItems(listOf(saleItem))
        db.saleItemMaterialDao().insertMaterials(listOf(saleMat))
        db.purchaseDao().insertPurchaseItems(listOf(purItem))
        db.returnDao().insertReturnItems(listOf(retItem))
        db.orderDao().insertOrderItems(listOf(ordItem))
        db.orderItemMaterialDao().insertMaterial(ordMat)
        db.serviceRecipeItemDao().insertRecipeItems(listOf(recipeItem))
        db.inventoryCountDao().insertCount(countEntity)
        db.inventoryCountDao().insertCountItems(listOf(countItem))

        assertEquals(saleItem.id, db.saleDao().getSaleItemById("si_1")?.id)
        assertEquals(saleMat.id, db.saleItemMaterialDao().getMaterialById("sm_1")?.id)
        assertEquals(purItem.id, db.purchaseDao().getPurchaseItemById("pi_1")?.id)
        assertEquals(retItem.id, db.returnDao().getReturnItemById("ri_1")?.id)
        assertEquals(ordItem.id, db.orderDao().getOrderItemById("oi_1")?.id)
        assertEquals(ordMat.id, db.orderItemMaterialDao().getMaterialById("om_1")?.id)
        assertEquals(recipeItem.id, db.serviceRecipeItemDao().getRecipeItemById("rc_1")?.id)
        assertEquals(countEntity.id, db.inventoryCountDao().getCountById("cnt_1")?.id)
        assertEquals(countItem.id, db.inventoryCountDao().getCountItemById("ci_1")?.id)
        assertNull(db.purchaseDao().getPurchaseItemById("missing"))
        assertNull(db.returnDao().getReturnItemById("missing"))
        assertNull(db.orderDao().getOrderItemById("missing"))
        assertNull(db.inventoryCountDao().getCountItemById("missing"))

        // Verify SyncLocalApplier.readRowForUpload reads all of them cleanly via direct id lookup
        val applier = SyncLocalApplier(db)
        assertNotNull(applier.readRowForUpload(SyncTableRegistry.TABLE_SERVICE_RECIPE_ITEMS, "rc_1"))
        assertNotNull(applier.readRowForUpload(SyncTableRegistry.TABLE_SALE_ITEMS, "si_1"))
        assertNotNull(applier.readRowForUpload(SyncTableRegistry.TABLE_SALE_ITEM_MATERIALS, "sm_1"))
        assertNotNull(applier.readRowForUpload(SyncTableRegistry.TABLE_PURCHASE_ITEMS, "pi_1"))
        assertNotNull(applier.readRowForUpload(SyncTableRegistry.TABLE_RETURN_ITEMS, "ri_1"))
        assertNotNull(applier.readRowForUpload(SyncTableRegistry.TABLE_ORDER_ITEMS, "oi_1"))
        assertNotNull(applier.readRowForUpload(SyncTableRegistry.TABLE_ORDER_ITEM_MATERIALS, "om_1"))
        assertNotNull(applier.readRowForUpload(SyncTableRegistry.TABLE_INVENTORY_COUNTS, "cnt_1"))
        assertNotNull(applier.readRowForUpload(SyncTableRegistry.TABLE_INVENTORY_COUNT_ITEMS, "ci_1"))
    }

    // ------------------------------------------------------------------
    // 5) Inventory counts: DRAFT or older copy must never overwrite APPROVED
    // ------------------------------------------------------------------
    @Test
    fun item5_inventoryCountSync_neverLetsDraftOrOlderOverwriteApproved() = runBlocking {
        val applier = SyncLocalApplier(db)
        val approved = InventoryCountEntity(
            id = "cnt_session_1",
            title = "جرد معتمد",
            totalSystemQty = 10.0,
            totalActualQty = 8.0,
            totalVarianceQty = -2.0,
            status = "APPROVED",
            notes = "النسخة المعتمدة",
            date = 2000L
        )
        db.inventoryCountDao().insertCount(approved)

        // Incoming DRAFT with a NEWER timestamp must be rejected
        val newerDraft = approved.copy(
            title = "مسودة قديمة متأخرة",
            status = "DRAFT",
            notes = "لا يجب أن تكتب فوق المعتمد",
            date = 9000L
        )
        val draftRes = applier.applyLinesChunked(
            listOf(
                SyncLogLine(
                    table = SyncTableRegistry.TABLE_INVENTORY_COUNTS,
                    id = approved.id,
                    op = "UPSERT",
                    hlc = "9000:0:dev2",
                    deviceId = "dev2",
                    updatedAt = 9000L,
                    payload = FullSyncCodec.encodeInventoryCount(newerDraft)
                )
            ),
            isSnapshot = false
        )
        assertEquals(0, draftRes.appliedCount)
        assertEquals("APPROVED", db.inventoryCountDao().getCountById(approved.id)?.status)
        assertEquals("جرد معتمد", db.inventoryCountDao().getCountById(approved.id)?.title)

        // Incoming older APPROVED must be rejected
        val olderApproved = approved.copy(
            title = "جرد معتمد أقدم",
            status = "APPROVED",
            date = 1000L
        )
        val olderRes = applier.applyLinesChunked(
            listOf(
                SyncLogLine(
                    table = SyncTableRegistry.TABLE_INVENTORY_COUNTS,
                    id = approved.id,
                    op = "UPSERT",
                    hlc = "1000:0:dev2",
                    deviceId = "dev2",
                    updatedAt = 1000L,
                    payload = FullSyncCodec.encodeInventoryCount(olderApproved)
                )
            ),
            isSnapshot = false
        )
        assertEquals(0, olderRes.appliedCount)
        assertEquals(2000L, db.inventoryCountDao().getCountById(approved.id)?.date)
        assertEquals("جرد معتمد", db.inventoryCountDao().getCountById(approved.id)?.title)

        // Upgrading DRAFT -> APPROVED must be allowed even if APPROVED date is older
        val draftId = "cnt_session_2"
        db.inventoryCountDao().insertCount(
            InventoryCountEntity(id = draftId, title = "مسودة", status = "DRAFT", date = 5000L)
        )
        val upgradeApproved = InventoryCountEntity(id = draftId, title = "تم الاعتماد", status = "APPROVED", date = 3000L)
        val upgradeRes = applier.applyLinesChunked(
            listOf(
                SyncLogLine(
                    table = SyncTableRegistry.TABLE_INVENTORY_COUNTS,
                    id = draftId,
                    op = "UPSERT",
                    hlc = "3000:0:dev2",
                    deviceId = "dev2",
                    updatedAt = 3000L,
                    payload = FullSyncCodec.encodeInventoryCount(upgradeApproved)
                )
            ),
            isSnapshot = false
        )
        assertEquals(1, upgradeRes.appliedCount)
        assertEquals("APPROVED", db.inventoryCountDao().getCountById(draftId)?.status)
        assertEquals("تم الاعتماد", db.inventoryCountDao().getCountById(draftId)?.title)
    }
}

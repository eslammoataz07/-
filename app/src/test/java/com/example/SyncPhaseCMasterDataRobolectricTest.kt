package com.example

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.runComposeUiTest
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.ui.MainViewModel
import com.example.ui.screens.CloudSyncSettingsPage
import com.example.util.EntityJsonCodec
import com.example.util.SecurityUtils
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SyncPhaseCMasterDataRobolectricTest {

    private lateinit var app: MatgariApp
    private lateinit var dbA: AppDatabase
    private lateinit var dbB: AppDatabase
    private lateinit var cloudStore: InMemoryCloudStore
    private lateinit var logA: SyncLogStore
    private lateinit var logB: SyncLogStore

    private val storeId = "uid_phase_c_store"
    private val deviceIdA = "dev_primary_A"
    private val deviceIdB = "dev_secondary_B"

    private var serverTimeMs: Long = 0L

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.cloudSyncPrefs.clear()
        serverTimeMs = System.currentTimeMillis()

        dbA = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        dbB = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()

        cloudStore = InMemoryCloudStore(serverClock = { serverTimeMs })
        logA = SyncLogStore(prefs = null, clock = { System.currentTimeMillis() })
        logB = SyncLogStore(prefs = null, clock = { System.currentTimeMillis() })
    }

    @After
    fun tearDown() {
        dbA.close()
        dbB.close()
        app.cloudSyncPrefs.clear()
        app.cloudSyncManager.backend = FirebaseCloudBackend(app, GoogleIdentityProvider(app))
    }

    private fun createEngine(
        db: AppDatabase,
        deviceId: String,
        logStore: SyncLogStore,
        clock: () -> Long = { System.currentTimeMillis() },
        currentUserIdProvider: () -> String? = { null },
        onCurrentUserInvalidated: (suspend (String) -> Unit)? = null
    ): SyncEngine = SyncEngine(
        db = db,
        cloudStore = cloudStore,
        deviceIdProvider = { deviceId },
        logStore = logStore,
        clock = clock,
        currentUserIdProvider = currentUserIdProvider,
        onCurrentUserInvalidated = onCurrentUserInvalidated
    )

    private suspend fun seedAllNineMasterTablesOnPrimary(db: AppDatabase) {
        db.syncDao().setDeviceId(deviceIdA)
        val salt = SecurityUtils.generateSalt()
        val pinHash = SecurityUtils.hashPin("5678", salt)

        db.categoryDao().insertCategory(
            CategoryEntity(id = "cat_1", name = "إلكترونيات", description = "أجهزة")
        )
        db.supplierDao().insertSupplier(
            SupplierEntity(
                id = "sup_1",
                name = "مورد النور",
                phone = "01001112222",
                balance = 750.0 // مستبعد من المزامنة
            )
        )
        db.productDao().insertProduct(
            ProductEntity(
                id = "prod_1",
                name = "شاحن سريع",
                sku = "CHG-01",
                barcode = "622100001",
                categoryId = "cat_1",
                supplierId = "sup_1",
                buyPrice = 100.0,
                sellPrice = 150.0,
                currentStock = 35.0, // مستبعد من المزامنة
                imageUri = "content://local/charger.jpg" // مستبعد من المزامنة
            )
        )
        db.productDao().insertProduct(
            ProductEntity(
                id = "svc_1",
                name = "خدمة تركيب",
                itemType = ItemType.SERVICE.name,
                sellPrice = 80.0
            )
        )
        db.productDao().insertProduct(
            ProductEntity(
                id = "mat_1",
                name = "كابل خام",
                itemType = ItemType.MATERIAL.name,
                buyPrice = 20.0,
                currentStock = 12.0
            )
        )
        db.serviceRecipeItemDao().upsertRecipeItem(
            ServiceRecipeItemEntity(
                id = "rec_1",
                serviceId = "svc_1",
                materialId = "mat_1",
                materialName = "كابل خام",
                quantityPerUnit = 2.0,
                unit = "متر"
            )
        )
        db.customerDao().insertCustomer(
            CustomerEntity(
                id = "cust_1",
                name = "عميل تجريبي",
                phone = "01112223333",
                balance = 420.0 // مستبعد من المزامنة
            )
        )
        db.accountDao().insertAccount(
            AccountEntity(
                id = "acc_cash",
                name = "الخزينة الرئيسية",
                type = "CASH",
                balance = 9500.0, // مستبعد من المزامنة
                isDefault = true
            )
        )
        db.userDao().insertUser(
            UserEntity(
                id = "usr_admin",
                username = "admin",
                fullName = "مدير المتجر",
                role = UserRole.ADMIN.name,
                pinHash = pinHash,
                pinSalt = salt,
                mustChangePin = false,
                isActive = true,
                permissions = Permissions.getAllPermissions().joinToString(",")
            )
        )
        db.storeSettingsDao().upsertSettings(
            StoreSettingsEntity(
                id = 1,
                storeName = "متجر النخبة",
                currencySymbol = "ج.م",
                activeUserId = "usr_admin" // محلي للجهاز - مستبعد
            )
        )
        db.noteDao().insertNote(
            NoteEntity(
                id = "note_1",
                title = "ملاحظة افتتاح",
                content = "مراجعة الأسعار",
                ownerUserId = "usr_admin",
                ownerName = "مدير المتجر",
                isShared = true
            )
        )
    }

    /**
     * 1) الرفع الأولي من الجهاز الأساسي -> الانضمام من الثانوي:
     *    تطابق تام للجداول الأساسية الـ9، المخزون والأرصدة على الثانوي = 0،
     *    مسح البيانات التشغيلية المحلية على الثانوي مع نسخة احتياطية تلقائية،
     *    ثبات deviceId، وتصفير البصمة والنمط + تسجيل الخروج.
     */
    @Test
    fun scenario01_primaryBootstrap_secondaryJoin_matchesAll9Tables_zeroBalancesAndStock_wipesOpsAndResetsAuth() = runBlocking {
        seedAllNineMasterTablesOnPrimary(dbA)

        // بيانات محلية سابقة على الجهاز الثانوي (تشغيلية + أساسية) يجب أن تُنسخ احتياطياً ثم تُمسح
        dbB.syncDao().setDeviceId(deviceIdB)
        dbB.productDao().insertProduct(
            ProductEntity(id = "old_local_prod", name = "منتج محلي قديم", currentStock = 99.0)
        )
        dbB.saleDao().insertSale(
            SaleEntity(id = "old_sale_1", invoiceNumber = 1, finalAmount = 500.0)
        )
        val originalDeviceId = DeviceIdentity(app).deviceId

        val engineA = createEngine(dbA, deviceIdA, logA)
        val bootRes = engineA.bootstrapPrimaryStore(storeId)
        assertTrue("Bootstrap failed: ${bootRes.exceptionOrNull()}", bootRes.isSuccess)
        assertTrue(storeId in cloudStore.bootstrapCompletedStores)

        var authResetCalled = false
        val engineB = createEngine(dbB, deviceIdB, logB)
        val joinRes = engineB.joinSecondaryAndPullAll(
            storeId = storeId,
            appContext = app,
            onJoinCompletedResetAuth = {
                app.biometricSettings.resetAllBiometrics()
                app.biometricSettings.clearAllPatterns()
                authResetCalled = true
            }
        )
        assertTrue("Secondary join failed: ${joinRes.exceptionOrNull()}", joinRes.isSuccess)
        val joinOutcome = joinRes.getOrThrow()
        assertTrue(joinOutcome.completed)
        assertTrue("يجب استدعاء تصفير المصادقة وتسجيل الخروج بعد الانضمام", authResetCalled)
        assertNotNull("يجب إنشاء نسخة احتياطية محلية قبل المسح", joinOutcome.backupPath)
        assertTrue(File(joinOutcome.backupPath!!).exists())

        // ثبات deviceId بعد الانضمام
        assertEquals(originalDeviceId, DeviceIdentity(app).deviceId)

        // البيانات التشغيلية القديمة على الثانوي مُسحت
        assertTrue(dbB.saleDao().getAllSales().first().isEmpty())
        assertNull(dbB.productDao().getProductById("old_local_prod"))

        // تطابق كل الجداول الـ9 الأساسية
        assertEquals(1, dbB.categoryDao().getAllCategoriesList().size)
        assertEquals("إلكترونيات", dbB.categoryDao().getCategoryById("cat_1")?.name)

        val supB = dbB.supplierDao().getSupplierById("sup_1")!!
        assertEquals("مورد النور", supB.name)
        assertEquals(0.0, supB.balance, 0.0001)

        val prodB = dbB.productDao().getProductById("prod_1")!!
        assertEquals("شاحن سريع", prodB.name)
        assertEquals(150.0, prodB.sellPrice, 0.0001)
        assertEquals(0.0, prodB.currentStock, 0.0001)
        assertNull(prodB.imageUri)

        assertEquals(1, dbB.serviceRecipeItemDao().getAllRecipeItemsList().size)
        assertEquals(2.0, dbB.serviceRecipeItemDao().getAllRecipeItemsList().first().quantityPerUnit, 0.0001)

        val custB = dbB.customerDao().getCustomerById("cust_1")!!
        assertEquals("عميل تجريبي", custB.name)
        assertEquals(0.0, custB.balance, 0.0001)

        val accB = dbB.accountDao().getAccountById("acc_cash")!!
        assertEquals("الخزينة الرئيسية", accB.name)
        assertEquals(0.0, accB.balance, 0.0001)

        val userB = dbB.userDao().getUserById("usr_admin")!!
        assertEquals("admin", userB.username)
        assertEquals(UserRole.ADMIN.name, userB.role)
        assertTrue("t_users must never upload pinHash to cloud", userB.pinHash.isBlank())
        assertTrue("t_users must never upload pinSalt to cloud", userB.pinSalt.isBlank())
        assertTrue("New cloud user on secondary device must require PIN setup (mustChangePin=true)", userB.mustChangePin)

        val settingsB = dbB.storeSettingsDao().getSettings()!!
        assertEquals("متجر النخبة", settingsB.storeName)
        assertNull(settingsB.activeUserId)

        val noteB = dbB.noteDao().getAllNotesSync().firstOrNull { it.id == "note_1" }
        assertNotNull(noteB)
        assertEquals("ملاحظة افتتاح", noteB!!.title)
    }

    /**
     * 2) إضافة/تعديل صنف على A ثم سحبه على B:
     *    B يستلم الاسم والسعر الجديدين مع الحفاظ على currentStock و imageUri المحليين على B.
     */
    @Test
    fun scenario02_editProductOnA_pullOnB_preservesLocalStockAndImageUriOnB() = runBlocking {
        seedAllNineMasterTablesOnPrimary(dbA)
        val engineA = createEngine(dbA, deviceIdA, logA)
        val engineB = createEngine(dbB, deviceIdB, logB)

        engineA.bootstrapPrimaryStore(storeId).getOrThrow()
        engineB.joinSecondaryAndPullAll(storeId, app).getOrThrow()

        // ضبط مخزون محلي وصورة محلية على الجهاز B
        val localB = dbB.productDao().getProductById("prod_1")!!
        dbB.syncDao().setApplyingRemote(true)
        try {
            dbB.productDao().updateProduct(
                localB.copy(currentStock = 42.0, imageUri = "content://deviceB/local_photo.png")
            )
        } finally {
            dbB.syncDao().setApplyingRemote(false)
        }

        // تعديل الاسم والسعر على A مع إتاحة وقت متقدم قليلاً لضمان تخطي مؤشر الدفع
        Thread.sleep(15)
        val prodA = dbA.productDao().getProductById("prod_1")!!
        dbA.productDao().updateProduct(prodA.copy(name = "شاحن فائق السرعة", sellPrice = 225.0))
        serverTimeMs += 6_000L

        val pushA = engineA.syncOnce(storeId, isPrimary = true, manual = true).getOrThrow()
        assertTrue(pushA.pushedCount >= 1)

        val pullB = engineB.syncOnce(storeId, isPrimary = false, manual = true).getOrThrow()
        assertTrue(pullB.pulledCount >= 1)

        val updatedB = dbB.productDao().getProductById("prod_1")!!
        assertEquals("شاحن فائق السرعة", updatedB.name)
        assertEquals(225.0, updatedB.sellPrice, 0.0001)
        assertEquals("يجب الحفاظ على currentStock المحلي على B", 42.0, updatedB.currentStock, 0.0001)
        assertEquals("يجب الحفاظ على imageUri المحلي على B", "content://deviceB/local_photo.png", updatedB.imageUri)
    }

    /**
     * 3) تعارض LWW:
     *    تعديل نفس الصنف على A و B بدون اتصال -> الأحدث (updatedAt الأكبر) يفوز على الجهازين؛
     *    وعند تساوي updatedAt بالملّي ثانية يُكسر التعادل حتمياً بـ deviceId فيتطابق الجهازان.
     */
    @Test
    fun scenario03_lwwConflict_laterTimestampWins_andTieBreaksDeterministicallyByDeviceId() = runBlocking {
        seedAllNineMasterTablesOnPrimary(dbA)
        val engineA = createEngine(dbA, deviceIdA, logA)
        val engineB = createEngine(dbB, deviceIdB, logB)

        engineA.bootstrapPrimaryStore(storeId).getOrThrow()
        engineB.joinSecondaryAndPullAll(storeId, app).getOrThrow()

        // الجزء 1: تعديل غير متزامن حيث B أحدث من A بـ 10 ثوانٍ
        val baseTs = System.currentTimeMillis() + 10_000L
        dbA.syncDao().setApplyingRemote(true)
        dbB.syncDao().setApplyingRemote(true)
        try {
            dbA.productDao().updateProduct(
                dbA.productDao().getProductById("prod_1")!!.copy(
                    name = "تعديل A الأقدم",
                    updatedAt = baseTs,
                    deviceId = deviceIdA
                )
            )
            dbB.productDao().updateProduct(
                dbB.productDao().getProductById("prod_1")!!.copy(
                    name = "تعديل B الأحدث",
                    updatedAt = baseTs + 10_000L,
                    deviceId = deviceIdB
                )
            )
        } finally {
            dbA.syncDao().setApplyingRemote(false)
            dbB.syncDao().setApplyingRemote(false)
        }

        serverTimeMs += 6_000L
        engineA.syncOnce(storeId, isPrimary = true, manual = true).getOrThrow()
        serverTimeMs += 6_000L
        engineB.syncOnce(storeId, isPrimary = false, manual = true).getOrThrow()
        serverTimeMs += 6_000L
        engineA.syncOnce(storeId, isPrimary = true, manual = true).getOrThrow()

        assertEquals("تعديل B الأحدث", dbA.productDao().getProductById("prod_1")!!.name)
        assertEquals("تعديل B الأحدث", dbB.productDao().getProductById("prod_1")!!.name)

        // الجزء 2: تعادل تام في updatedAt -> كسر التعادل بـ deviceId (dev_secondary_B > dev_primary_A)
        val tieTs = baseTs + 30_000L
        dbA.syncDao().setApplyingRemote(true)
        dbB.syncDao().setApplyingRemote(true)
        try {
            dbA.productDao().updateProduct(
                dbA.productDao().getProductById("prod_1")!!.copy(
                    name = "اسم جهاز A المتعادل",
                    updatedAt = tieTs,
                    deviceId = deviceIdA
                )
            )
            dbB.productDao().updateProduct(
                dbB.productDao().getProductById("prod_1")!!.copy(
                    name = "اسم جهاز B المتعادل",
                    updatedAt = tieTs,
                    deviceId = deviceIdB
                )
            )
        } finally {
            dbA.syncDao().setApplyingRemote(false)
            dbB.syncDao().setApplyingRemote(false)
        }

        serverTimeMs += 6_000L
        engineA.syncOnce(storeId, isPrimary = true, manual = true).getOrThrow()
        serverTimeMs += 6_000L
        engineB.syncOnce(storeId, isPrimary = false, manual = true).getOrThrow()
        serverTimeMs += 6_000L
        engineA.syncOnce(storeId, isPrimary = true, manual = true).getOrThrow()

        val finalA = dbA.productDao().getProductById("prod_1")!!.name
        val finalB = dbB.productDao().getProductById("prod_1")!!.name
        assertEquals("يجب تطابق القيمة على الجهازين عند تعادل الطابع الزمني", finalA, finalB)
        assertEquals("اسم جهاز B المتعادل", finalA) // "dev_secondary_B" > "dev_primary_A"
    }

    /**
     * 4) الحذف الآمن (Soft Delete) وحماية المفاتيح الأجنبية:
     *    - حذف صنف غير مستخدم على A -> يُحذف على B.
     *    - حذف صنف مرتبط بفاتورة محلية (sale_items) على B -> يبقى الصنف على B ويُسجّل «تعذر الحذف» بدون استثناء.
     */
    @Test
    fun scenario04_softDelete_unreferencedDeletesOnB_andReferencedIsProtectedAndLogged() = runBlocking {
        seedAllNineMasterTablesOnPrimary(dbA)
        dbA.productDao().insertProduct(
            ProductEntity(id = "prod_free", name = "صنف قابل للحذف", sellPrice = 25.0)
        )
        val engineA = createEngine(dbA, deviceIdA, logA)
        val engineB = createEngine(dbB, deviceIdB, logB)

        engineA.bootstrapPrimaryStore(storeId).getOrThrow()
        engineB.joinSecondaryAndPullAll(storeId, app).getOrThrow()

        // ربط prod_1 بفاتورة محلية على B
        dbB.saleDao().insertSale(SaleEntity(id = "sale_b_1", invoiceNumber = 10, finalAmount = 150.0))
        dbB.saleDao().insertSaleItems(
            listOf(
                SaleItemEntity(
                    id = "si_b_1",
                    saleId = "sale_b_1",
                    productId = "prod_1",
                    productName = "شاحن سريع",
                    unitPrice = 150.0,
                    buyCost = 100.0,
                    quantity = 1.0,
                    subtotal = 150.0
                )
            )
        )

        // حذف الصنفين على A (ينشئ tombstones عبر SQLite trigger)
        Thread.sleep(15)
        dbA.productDao().deleteProductById("prod_free")
        dbA.productDao().deleteProductById("prod_1")

        serverTimeMs += 6_000L
        val pushRes = engineA.syncOnce(storeId, isPrimary = true, manual = true).getOrThrow()
        assertTrue(pushRes.pushedCount >= 2)

        val pullRes = engineB.syncOnce(storeId, isPrimary = false, manual = true).getOrThrow()
        assertEquals(1, pullRes.deletedCount)
        assertEquals(1, pullRes.fkBlockedDeletes)

        // الصنف غير المرتبط حُذف من B، والصنف المرتبط بفاتورة بقي سليماً
        assertNull(dbB.productDao().getProductById("prod_free"))
        assertNotNull(dbB.productDao().getProductById("prod_1"))

        val logsB = logB.getEntries()
        assertTrue(
            "يجب تسجيل «تعذر الحذف» في سجل المزامنة على B",
            logsB.any { it.result.contains("تعذر الحذف") }
        )
    }

    /**
     * 5) منع الدوران اللانهائي:
     *    مزامنتان متتاليتان بلا تعديل -> صفر دفع وصفر قراءة من السحابة في المزامنة الثانية.
     */
    @Test
    fun scenario05_loopPrevention_secondConsecutiveSyncPushesZeroAndReadsZeroDocs() = runBlocking {
        seedAllNineMasterTablesOnPrimary(dbA)
        val engineA = createEngine(dbA, deviceIdA, logA)
        val engineB = createEngine(dbB, deviceIdB, logB)

        engineA.bootstrapPrimaryStore(storeId).getOrThrow()
        engineB.joinSecondaryAndPullAll(storeId, app).getOrThrow()

        // مزامنة أولى على B
        val firstRun = engineB.syncOnce(storeId, isPrimary = false, manual = true).getOrThrow()
        assertEquals(0, firstRun.pushedCount)

        // تصفير عدّادات السحابة قبل المزامنة الثانية المتتالية فوراً (أقل من 5 ثوانٍ -> بلا إعادة قراءة تداخلية)
        cloudStore.resetCounters()
        val secondRun = engineB.syncOnce(storeId, isPrimary = false, manual = true).getOrThrow()
        assertEquals(0, secondRun.pushedCount)
        assertEquals(0, secondRun.pulledCount)
        assertEquals(0, secondRun.totalReadDocs)
        assertEquals("يجب أن تكون قراءات السحابة في المزامنة الثانية صفراً", 0, cloudStore.totalReadDocs.get())
        assertEquals("يجب ألا يُدفع أي مستند في المزامنة الثانية", 0, cloudStore.totalWrittenDocs.get())
    }

    /**
     * 6) نافذة التداخل (5 ثوانٍ):
     *    مستند متأخر وصل بطابع serverUpdatedAt داخل (pullCursor - 5000, pullCursor]
     *    يُلتقط في دورة السحب التداخلية دون ضياع أو تكرار.
     */
    @Test
    fun scenario06_overlapWindow_catchesDelayedCommitWithin5SecondsWithoutDuplication() = runBlocking {
        seedAllNineMasterTablesOnPrimary(dbA)
        val engineA = createEngine(dbA, deviceIdA, logA)
        val engineB = createEngine(dbB, deviceIdB, logB)

        engineA.bootstrapPrimaryStore(storeId).getOrThrow()
        engineB.joinSecondaryAndPullAll(storeId, app).getOrThrow()

        val currentCursor = dbB.syncDao().getStateLong(
            SyncTableRegistry.pullCursorKey(SyncTableRegistry.TABLE_CATEGORIES)
        )
        assertTrue(currentCursor > 0L)

        // إدراج مستند متأخر في السحابة بطابع أقدم من المؤشر بـ 2000ms (داخل نافذة الـ 5 ثوانٍ)
        val delayedCategory = CategoryEntity(
            id = "cat_delayed",
            name = "تصنيف متأخر في الالتزام",
            updatedAt = System.currentTimeMillis() + 5_000L,
            deviceId = deviceIdA
        )
        val delayedPayload = EntityJsonCodec.encodeCategory(delayedCategory).toString()
        cloudStore.putRawDocWithExplicitServerTimestamp(
            storeId = storeId,
            collectionName = "t_categories",
            doc = SyncRemoteDoc(
                id = "cat_delayed",
                payload = delayedPayload,
                updatedAt = delayedCategory.updatedAt,
                deviceId = deviceIdA,
                deleted = false,
                serverUpdatedAt = (currentCursor - 2_000L).coerceAtLeast(1L)
            )
        )

        // التقدم 6 ثوانٍ في ساعة الخادم لتفعيل نافذة التداخل 5 ثوانٍ
        serverTimeMs += 6_000L
        val res = engineB.syncOnce(storeId, isPrimary = false, manual = true).getOrThrow()
        assertTrue(res.pulledCount >= 1)

        val pulledCat = dbB.categoryDao().getCategoryById("cat_delayed")
        assertNotNull("يجب التقاط المستند المتأخر ضمن نافذة التداخل", pulledCat)
        assertEquals("تصنيف متأخر في الالتزام", pulledCat!!.name)
        assertEquals(2, dbB.categoryDao().getAllCategoriesList().size) // لا تكرار
    }

    /**
     * 7) المستخدمون (الأساسي فقط) + إبطال جلسة المستخدم الحالي:
     *    - أي تعديل محلي لجدول users على الجهاز الثانوي لا يُرفع للسحابة.
     *    - تعطيل المستخدم الحالي أو تغيير صلاحياته/PIN من الأساسي -> يُسحب للثانوي ويستدعي onCurrentUserInvalidated.
     */
    @Test
    fun scenario07_usersPrimaryOnlyPush_andDeactivationOrPinChangeInvalidatesSecondarySession() = runBlocking {
        seedAllNineMasterTablesOnPrimary(dbA)
        val salt = SecurityUtils.generateSalt()
        val cashierPinHash = SecurityUtils.hashPin("4321", salt)
        dbA.userDao().insertUser(
            UserEntity(
                id = "usr_cashier",
                username = "cashier1",
                fullName = "كاشير أول",
                role = UserRole.SALES.name,
                pinHash = cashierPinHash,
                pinSalt = salt,
                mustChangePin = false,
                isActive = true,
                permissions = Permissions.POS_SELL
            )
        )

        val engineA = createEngine(dbA, deviceIdA, logA)
        var invalidatedReason: String? = null
        val engineB = createEngine(
            db = dbB,
            deviceId = deviceIdB,
            logStore = logB,
            currentUserIdProvider = { "usr_cashier" },
            onCurrentUserInvalidated = { reason ->
                invalidatedReason = reason
                app.biometricSettings.resetAllBiometrics()
                app.biometricSettings.clearAllPatterns()
            }
        )

        engineA.bootstrapPrimaryStore(storeId).getOrThrow()
        engineB.joinSecondaryAndPullAll(storeId, app).getOrThrow()

        // محاولة تعديل مستخدم محلياً على الجهاز الثانوي -> يجب ألا يُرفع أبداً للسحابة
        Thread.sleep(15)
        val cashierOnB = dbB.userDao().getUserById("usr_cashier")!!
        dbB.userDao().updateUser(cashierOnB.copy(fullName = "محاولة تعديل من ثانوي"))

        cloudStore.resetCounters()
        serverTimeMs += 6_000L
        val secPush = engineB.syncOnce(storeId, isPrimary = false, manual = true).getOrThrow()
        assertEquals("الجهاز الثانوي ممنوع من رفع جدول users", 0, secPush.perTablePushed[SyncTableRegistry.TABLE_USERS] ?: 0)
        val cloudUserPayload = cloudStore.getAllDocs(storeId, "t_users").first { it.id == "usr_cashier" }.payload
        assertFalse(cloudUserPayload.contains("محاولة تعديل من ثانوي"))

        // تعطيل الكاشير من الجهاز الأساسي ورفعه -> يسحبه الثانوي ويُبطل جلسة الكاشير فوراً
        Thread.sleep(15)
        val cashierOnA = dbA.userDao().getUserById("usr_cashier")!!
        dbA.userDao().updateUser(cashierOnA.copy(isActive = false))
        serverTimeMs += 6_000L
        engineA.syncOnce(storeId, isPrimary = true, manual = true).getOrThrow()

        serverTimeMs += 6_000L
        val pullB = engineB.syncOnce(storeId, isPrimary = false, manual = true).getOrThrow()
        assertNotNull("يجب إبطال جلسة المستخدم المعطّل فوراً", invalidatedReason)
        assertNotNull(pullB.userSessionInvalidatedReason)
        assertFalse(dbB.userDao().getUserById("usr_cashier")!!.isActive)
    }

    /**
     * 8) عدم رفع البيانات المستبعدة:
     *    الفواتير والمشتريات والقيود وحركات المخزون، وكذلك أعمدة currentStock و balance و imageUri و activeUserId و failedAttempts
     *    لا تُرفع أبداً إلى CloudStore.
     */
    @Test
    fun scenario08_excludedTablesAndColumns_neverUploadedToCloudStore() = runBlocking {
        seedAllNineMasterTablesOnPrimary(dbA)

        // إضافة فواتير ومشتريات وحركات مالية ومخزنية على الجهاز الأساسي
        dbA.saleDao().insertSale(SaleEntity(id = "sale_excl_1", invoiceNumber = 1, finalAmount = 300.0))
        dbA.purchaseDao().insertPurchase(PurchaseEntity(id = "purch_excl_1", invoiceNumber = 1, finalAmount = 1200.0))

        val engineA = createEngine(dbA, deviceIdA, logA)
        engineA.bootstrapPrimaryStore(storeId).getOrThrow()

        val collections = cloudStore.getCollectionNames(storeId)
        assertTrue(
            "يجب أن تقتصر المجموعات السحابية على الجداول الأساسية الـ9 فقط: $collections",
            collections.all { it in SyncTableRegistry.ALLOWED_COLLECTIONS }
        )
        assertFalse(collections.any { it.contains("sale") || it.contains("purchase") || it.contains("ledger") })

        // فحص عدم وجود أي عمود مستبعد في payload
        val prodJson = JSONObject(cloudStore.getAllDocs(storeId, "t_products").first { it.id == "prod_1" }.payload)
        assertFalse(prodJson.has("currentStock"))
        assertFalse(prodJson.has("imageUri"))

        val custJson = JSONObject(cloudStore.getAllDocs(storeId, "t_customers").first { it.id == "cust_1" }.payload)
        assertFalse(custJson.has("balance"))

        val supJson = JSONObject(cloudStore.getAllDocs(storeId, "t_suppliers").first { it.id == "sup_1" }.payload)
        assertFalse(supJson.has("balance"))

        val accJson = JSONObject(cloudStore.getAllDocs(storeId, "t_accounts").first { it.id == "acc_cash" }.payload)
        assertFalse(accJson.has("balance"))

        val userJson = JSONObject(cloudStore.getAllDocs(storeId, "t_users").first { it.id == "usr_admin" }.payload)
        assertFalse(userJson.has("failedAttempts"))
        assertFalse(userJson.has("lockedUntil"))
        assertFalse(userJson.has("lastLoginAt"))

        val settingsJson = JSONObject(cloudStore.getAllDocs(storeId, "t_store_settings").first().payload)
        assertFalse(settingsJson.has("activeUserId"))
    }

    /**
     * 9) انقطاع الشبكة في منتصف انضمام الجهاز الثانوي وإمكانية الاستئناف:
     *    ينقطع السحب عند t_products -> يفشل بأمان مع حفظ التقدم -> إعادة المحاولة تستأنف بدون إعادة مسح وتكمل الجداول الـ9.
     */
    @Test
    fun scenario09_midJoinNetworkDrop_resumesCleanlyWithoutRewiping() = runBlocking {
        seedAllNineMasterTablesOnPrimary(dbA)
        val engineA = createEngine(dbA, deviceIdA, logA)
        val engineB = createEngine(dbB, deviceIdB, logB)

        engineA.bootstrapPrimaryStore(storeId).getOrThrow()

        // محاكاة انقطاع شبكة عند سحب جدول الأصناف (الجدول رقم 3 بعد التصنيفات والموردين)
        cloudStore.failPullOnCollection = "t_products"
        cloudStore.failPullRemainingCount = 1

        val firstAttempt = engineB.joinSecondaryAndPullAll(storeId, app)
        assertTrue("المحاولة الأولى يجب أن تفشل بسبب الانقطاع المحاكى", firstAttempt.isFailure)
        assertTrue("يجب تسجيل وجود انضمام قابل للاستئناف", engineB.hasPendingResumableJoin())
        // التصنيفات والموردون تم سحبهما وحفظهما بالفعل
        assertEquals(1, dbB.categoryDao().getAllCategoriesList().size)
        assertEquals(1, dbB.supplierDao().getAllSuppliersList().size)
        assertTrue(dbB.productDao().getAllProductsList().isEmpty())

        // إعادة المحاولة بعد عودة الشبكة -> تستأنف من t_products ولا تعيد المسح
        val resumedAttempt = engineB.joinSecondaryAndPullAll(storeId, app)
        assertTrue("استئناف الانضمام يجب أن ينجح: ${resumedAttempt.exceptionOrNull()}", resumedAttempt.isSuccess)
        val resumedOutcome = resumedAttempt.getOrThrow()
        assertTrue(resumedOutcome.completed)
        assertNull("الاستئناف لا يجب أن يعيد المسح أو النسخة الاحتياطية الأولية", resumedOutcome.backupPath)
        assertFalse(engineB.hasPendingResumableJoin())

        // كل الجداول الـ9 مكتملة الآن على B
        assertEquals(1, dbB.categoryDao().getAllCategoriesList().size)
        assertEquals(1, dbB.supplierDao().getAllSuppliersList().size)
        assertEquals(3, dbB.productDao().getAllProductsList().size)
        assertEquals(1, dbB.serviceRecipeItemDao().getAllRecipeItemsList().size)
        assertEquals(1, dbB.customerDao().getAllCustomersList().size)
        assertEquals(1, dbB.accountDao().getAllAccountsList().size)
        assertEquals(1, dbB.userDao().getAllUsersList().size)
        assertNotNull(dbB.storeSettingsDao().getSettings())
        assertEquals(1, dbB.noteDao().getAllNotesSync().size)
    }

    /**
     * 10) فحص انحراف ساعة الجهاز (> دقيقتين):
     *     يصدر التحذير المطلوب بالنص الدقيق مع استمرار المزامنة بنجاح دون إلغائها.
     */
    @Test
    fun scenario10_clockSkewExceeds2Minutes_emitsWarningAndContinuesSync() = runBlocking {
        seedAllNineMasterTablesOnPrimary(dbA)
        val engineA = createEngine(dbA, deviceIdA, logA)
        engineA.bootstrapPrimaryStore(storeId).getOrThrow()

        // ساعة الخادم متقدمة بـ 5 دقائق عن ساعة الجهاز
        val deviceClockMs = System.currentTimeMillis()
        serverTimeMs = deviceClockMs + 5L * 60_000L
        val skewedEngineA = createEngine(
            db = dbA,
            deviceId = deviceIdA,
            logStore = logA,
            clock = { deviceClockMs }
        )

        val res = skewedEngineA.syncOnce(storeId, isPrimary = true, manual = true)
        assertTrue("المزامنة يجب أن تكتمل رغم انحراف الساعة", res.isSuccess)
        assertEquals(
            SyncEngine.CLOCK_SKEW_WARNING_AR,
            res.getOrThrow().clockSkewWarningAr
        )
        assertTrue(logA.getEntries().any { it.result == SyncEngine.CLOCK_SKEW_WARNING_AR })
    }

    /**
     * 11) اختبار واجهة «الحساب والمزامنة» (المرحلة ج):
     *     - شريط التحذير التجريبي الثابت + مربع الإقرار الإلزامي يتحكم بتفعيل زر «رفع بيانات المتجر الأساسية».
     *     - بطاقة «البيانات المشمولة بالمزامنة» تعرض كل الجداول الـ9.
     *     - نافذة «سجل المزامنة» تعرض الأحداث مع أزرار النسخ والمشاركة.
     */
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun scenario11_ui_experimentalBanner_consentGatesBootstrap_includedTables_andSyncLogDialog() = runComposeUiTest {
        val fakeIdentity = FakeIdentityProvider(configured = true)
        fakeIdentity.setIdentityForTest(CloudIdentity("uid_ui_phase_c", "phasec@gmail.com"))
        val fakeBackend = FakeCloudBackend(identityProvider = fakeIdentity)
        val testCloudStore = InMemoryCloudStore(fakeBackend = fakeBackend)
        app.cloudSyncManager.backend = fakeBackend
        app.cloudSyncManager.syncEngine = SyncEngine(
            db = app.database,
            cloudStore = testCloudStore,
            deviceIdProvider = { app.deviceIdentity.deviceId },
            logStore = app.syncLogStore
        )
        app.syncLogStore.clear()
        app.syncLogStore.append("products", "push", "تم رفع 2 سجل")

        runBlocking {
            app.cloudSyncManager.setExperimentalConsentAccepted(false)
            app.cloudSyncManager.refresh()
            app.cloudSyncManager.createStoreAsPrimary("متجر تجريبي").getOrThrow()
            app.cloudSyncManager.refreshLocalSyncStats()
        }

        val vm = MainViewModel(app)

        setContent {
            CloudSyncSettingsPage(
                viewModel = vm,
                currentStoreName = "متجر تجريبي",
                onBack = {}
            )
        }
        waitForIdle()

        // شريط التحذير التجريبي ومربع الإقرار
        onNodeWithTag("cloud_experimental_banner").assertIsDisplayed()
        onNodeWithText("المزامنة تجريبية: الأصناف والعملاء والإعدادات فقط", substring = true).assertIsDisplayed()

        // زر الرفع الأولي معطّل قبل قبول الإقرار التجريبي
        onNodeWithTag("cloud_sync_settings_page")
            .performScrollToNode(hasTestTag("cloud_bootstrap_button"))
        onNodeWithTag("cloud_bootstrap_button").assertIsNotEnabled()

        // تفعيل مربع الإقرار -> يصبح زر الرفع الأولي مفعّلاً
        onNodeWithTag("cloud_sync_settings_page")
            .performScrollToNode(hasTestTag("cloud_experimental_banner"))
        onNodeWithTag("cloud_experimental_consent_checkbox").performClick()
        waitForIdle()

        onNodeWithTag("cloud_sync_settings_page")
            .performScrollToNode(hasTestTag("cloud_bootstrap_button"))
        onNodeWithTag("cloud_bootstrap_button").assertIsEnabled()

        // بطاقة البيانات المشمولة بالمزامنة تعرض الجداول الأساسية الـ9
        onNodeWithTag("cloud_sync_settings_page")
            .performScrollToNode(hasTestTag("cloud_included_tables_card"))
        onNodeWithTag("cloud_included_tables_card").assertIsDisplayed()
        onNodeWithTag("cloud_table_stat_products").assertExists()
        onNodeWithTag("cloud_table_stat_customers").assertExists()
        onNodeWithTag("cloud_table_stat_store_settings").assertExists()

        // فتح نافذة سجل المزامنة والتحقق من وجود أزرار النسخ والمشاركة
        onNodeWithTag("cloud_sync_settings_page")
            .performScrollToNode(hasTestTag("cloud_sync_log_button"))
        onNodeWithTag("cloud_sync_log_button").performClick()
        waitForIdle()

        onNodeWithTag("cloud_sync_log_dialog").assertIsDisplayed()
        onNodeWithTag("cloud_sync_log_copy_button").assertIsDisplayed()
        onNodeWithTag("cloud_sync_log_share_button").assertIsDisplayed()
        onNodeWithText("تم رفع 2 سجل", substring = true).assertIsDisplayed()
    }
}

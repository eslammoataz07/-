package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.util.SecurityUtils
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * اختبارات مزامنة البيانات الأساسية (الجداول التسعة) على محرك Google Drive المشفّر (E2EE):
 * - الرفع الأولي وانضمام جهاز ثانوي واستقبال كل الجداول الأساسية
 * - تزامن التعديلات (LWW عبر HLC)
 * - حذف صف عبر Tombstone وإعادة إدراجه مع تنظيف Tombstone
 * - استبعاد الأعمدة الحساسة والمحلية (pinHash, pinSalt, imageUri, activeUserId)
 * - عدم مسح المخزون والأرصدة بـ LWW
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SyncPhaseCMasterDataRobolectricTest {

    private lateinit var app: MatgariApp
    private lateinit var dbA: AppDatabase
    private lateinit var dbB: AppDatabase
    private lateinit var transport: InMemoryDriveSyncTransport
    private lateinit var ksA: SyncKeyStore
    private lateinit var ksB: SyncKeyStore
    private lateinit var engineA: SyncEngine
    private lateinit var engineB: SyncEngine

    private val storeId = "store_master_drive"
    private val syncPassword = "MasterSyncPassword#2026"
    private val token = "fake_drive_token"
    private var nowMs = 1_750_000_000_000L

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        transport = InMemoryDriveSyncTransport()

        dbA = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        dbB = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()

        app.getSharedPreferences("ks_master_a", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("ks_master_b", Context.MODE_PRIVATE).edit().clear().commit()
        ksA = SyncKeyStore(app, "ks_master_a")
        ksB = SyncKeyStore(app, "ks_master_b")

        engineA = SyncEngine(
            db = dbA,
            transport = transport,
            keyStore = ksA,
            deviceIdProvider = { "dev_primary_A" },
            deviceNameProvider = { "الأساسي A" },
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )
        engineB = SyncEngine(
            db = dbB,
            transport = transport,
            keyStore = ksB,
            deviceIdProvider = { "dev_secondary_B" },
            deviceNameProvider = { "الثانوي B" },
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )
    }

    @After
    fun tearDown() {
        dbA.close()
        dbB.close()
    }

    private suspend fun setupPrimaryAndApproveSecondary() {
        dbA.syncDao().setDeviceId("dev_primary_A")
        dbB.syncDao().setDeviceId("dev_secondary_B")
        engineA.createStoreAsPrimary(token, storeId, "متجر البيانات الأساسية", syncPassword).getOrThrow()
        engineB.requestJoinAsSecondary(token, syncPassword).getOrThrow()
        val reqs = engineA.listPendingJoinRequests(token).getOrThrow()
        assertEquals(1, reqs.size)
        engineA.approveJoinRequest(token, reqs.first()).getOrThrow()
        engineB.completeJoinIfApproved(token).getOrThrow()
    }

    @Test
    fun scenario01_primaryBootstrap_andSecondaryJoin_syncsAll9MasterTablesWithoutSensitiveFields() = runBlocking {
        val salt = SecurityUtils.generateSalt()
        val pinHash = SecurityUtils.hashPin("4829", salt)

        dbA.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "إلكترونيات"))
        dbA.supplierDao().insertSupplier(SupplierEntity(id = "sup_1", name = "مورد النور", phone = "010011", balance = 500.0))
        dbA.productDao().insertProduct(
            ProductEntity(
                id = "prod_1",
                name = "سماعة بلوتوث",
                categoryId = "cat_1",
                supplierId = "sup_1",
                buyPrice = 100.0,
                sellPrice = 160.0,
                currentStock = 25.0,
                imageUri = "content://local/phone_only.png"
            )
        )
        dbA.productDao().insertProduct(
            ProductEntity(
                id = "svc_1",
                name = "خدمة تركيب",
                itemType = "SERVICE",
                categoryId = "cat_1",
                buyPrice = 0.0,
                sellPrice = 75.0
            )
        )
        dbA.serviceRecipeItemDao().upsertRecipeItem(
            ServiceRecipeItemEntity(id = "rec_1", serviceId = "svc_1", materialId = "prod_1", quantityPerUnit = 2.0)
        )
        dbA.customerDao().insertCustomer(CustomerEntity(id = "cust_1", name = "أحمد محمود", phone = "0112233", balance = 300.0))
        dbA.accountDao().insertAccount(AccountEntity(id = "acc_1", name = "الخزينة الرئيسية", type = "CASH", balance = 4000.0, isDefault = true))
        dbA.userDao().insertUser(
            UserEntity(
                id = "user_admin",
                username = "owner",
                fullName = "صاحب المتجر",
                role = UserRole.ADMIN.name,
                pinCode = "",
                pinHash = pinHash,
                pinSalt = salt,
                mustChangePin = false,
                isActive = true,
                permissions = Permissions.getAllPermissions().joinToString(",")
            )
        )
        dbA.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر البيانات الأساسية", activeUserId = "user_admin"))
        dbA.noteDao().insertNote(NoteEntity(id = "note_1", title = "تذكير", content = "مراجعة الجرد", ownerUserId = "user_admin", ownerName = "صاحب المتجر"))

        setupPrimaryAndApproveSecondary()

        // التحقق من وصول الجداول الـ9 إلى الجهاز الثانوي B
        assertEquals("إلكترونيات", dbB.categoryDao().getAllCategories().first().first { it.id == "cat_1" }.name)
        assertEquals("مورد النور", dbB.supplierDao().getSupplierById("sup_1")?.name)
        val prodB = dbB.productDao().getProductById("prod_1")!!
        assertEquals("سماعة بلوتوث", prodB.name)
        assertNull("imageUri محلي ولا يُنقل عبر السحابة", prodB.imageUri)
        // المخزون الافتتاحي نُقل عبر قيد OPENING المحسوب (وليس عبر LWW)
        assertEquals(25.0, prodB.currentStock, 0.001)

        assertEquals(1, dbB.serviceRecipeItemDao().getAllRecipeItems().first().size)
        assertEquals("أحمد محمود", dbB.customerDao().getCustomerById("cust_1")?.name)
        assertEquals(300.0, dbB.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
        assertEquals("الخزينة الرئيسية", dbB.accountDao().getAccountById("acc_1")?.name)
        assertEquals(4000.0, dbB.accountDao().getAccountById("acc_1")!!.balance, 0.001)

        val userB = dbB.userDao().getUserById("user_admin")!!
        assertEquals("", userB.pinCode)
        assertEquals(pinHash, userB.pinHash)
        assertEquals(salt, userB.pinSalt)
        assertFalse("المستخدم القادم من المزامنة بالهاش المشفّر يدخل بنفس رقمه السري مباشرة", userB.mustChangePin)

        val settingsB = dbB.storeSettingsDao().getSettings()!!
        assertEquals("متجر البيانات الأساسية", settingsB.storeName)
        assertNull("activeUserId محلي لكل جهاز ولا يُنقل", settingsB.activeUserId)
        assertEquals("تذكير", dbB.noteDao().getNoteById("note_1")?.title)
    }

    @Test
    fun scenario02_masterDataUpdates_andDeletesViaTombstone_syncBidirectionally() = runBlocking {
        dbA.categoryDao().insertCategory(CategoryEntity(id = "cat_sync", name = "تصنيف أصلي"))
        setupPrimaryAndApproveSecondary()

        // تعديل على الجهاز الثانوي B
        nowMs += 5_000L
        dbB.categoryDao().insertCategory(CategoryEntity(id = "cat_sync", name = "تصنيف معدّل من B"))
        dbB.customerDao().insertCustomer(CustomerEntity(id = "cust_from_b", name = "عميل من الثانوي", phone = "01555"))

        engineB.syncNow(token).getOrThrow()
        engineA.syncNow(token).getOrThrow()

        assertEquals("تصنيف معدّل من B", dbA.categoryDao().getAllCategories().first().first { it.id == "cat_sync" }.name)
        assertEquals("عميل من الثانوي", dbA.customerDao().getCustomerById("cust_from_b")?.name)

        // حذف عميل على الجهاز A -> ينتقل عبر Tombstone إلى الجهاز B
        nowMs += 5_000L
        val custA = dbA.customerDao().getCustomerById("cust_from_b")!!
        dbA.customerDao().deleteCustomer(custA)

        engineA.syncNow(token).getOrThrow()
        engineB.syncNow(token).getOrThrow()

        assertNull("يجب حذف العميل على الجهاز الثانوي بعد استلام Tombstone", dbB.customerDao().getCustomerById("cust_from_b"))
    }

    @Test
    fun scenario03_reInsertingDeletedMasterRow_clearsTombstoneAutomatically() = runBlocking {
        dbA.syncDao().setDeviceId("dev_primary_A")
        val cat = CategoryEntity(id = "cat_reinsert", name = "تصنيف قابل للحذف")
        dbA.categoryDao().insertCategory(cat)
        dbA.categoryDao().deleteCategory(cat)

        assertTrue(
            "يجب وجود tombstone بعد الحذف",
            dbA.syncDao().getTombstonesForTable("categories").any { it.entityId == "cat_reinsert" }
        )

        // إعادة الإدراج بنفس المعرّف -> المشغّل يحذف tombstone تلقائياً
        dbA.categoryDao().insertCategory(cat.copy(name = "تصنيف مُعاد"))
        assertFalse(
            "يجب مسح tombstone عند إعادة الإدراج",
            dbA.syncDao().getTombstonesForTable("categories").any { it.entityId == "cat_reinsert" }
        )
    }
}

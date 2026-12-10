package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.CategoryEntity
import com.example.util.AutoBackupInterval
import com.example.util.AutoBackupManager
import com.example.util.BackupHelper
import com.example.util.BackupRecordSummary
import com.example.util.LocalDirDestination
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/**
 * Tests for Band (د) / Item 5 — Data Protection with Sync ("Backup is NOT Sync"):
 * 1. Mandatory verified safety backup before USE_CLOUD / UPLOAD_LOCAL overwrite, aborting cleanly on backup failure.
 * 2. Mandatory verified safety backup before pulling a large remote delete batch (>= LARGE_DELETE_BATCH_THRESHOLD = 10),
 *    aborting cleanly without applying any deletes or advancing appliedSeq if backup fails.
 * 3. Stale-backup warning banner condition when sync is active (7-day / 2x interval threshold, dismissible, auto-clears after backup).
 * 4. Arabic error translation for SAFETY_BACKUP_FAILED.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SyncDataProtectionTest {

    private lateinit var app: MatgariApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(AutoBackupManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(CloudSyncPrefs.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun overwriteWithUseCloud_abortsIfSafetyBackupFails_andSucceedsWithVerifiedBackup() = runBlocking {
        val dbA = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        val dbB = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        val transport = InMemoryDriveSyncTransport()
        app.getSharedPreferences("ks_prot_a1", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("ks_prot_b1", Context.MODE_PRIVATE).edit().clear().commit()
        val ksA = SyncKeyStore(app, "ks_prot_a1")
        val ksB = SyncKeyStore(app, "ks_prot_b1")
        val engineA = SyncEngine(dbA, transport, ksA, { "dev_A" }, { "جهاز A" })
        val engineB = SyncEngine(dbB, transport, ksB, { "dev_B" }, { "جهاز B" })

        val safetyFile = File(app.cacheDir, "test_safety_overwrite_${System.currentTimeMillis()}.json")
        try {
            // Seed Device A -> upload to cloud
            dbA.categoryDao().insertCategory(CategoryEntity(id = "cat_cloud", name = "تصنيف السحابة"))
            val createRes = engineA.createNewStore("tok", "store_1", "متجري", "StrongPass#2026")
            assertTrue(createRes.isSuccess)

            // Seed Device B with distinct local data
            dbB.categoryDao().insertCategory(CategoryEntity(id = "cat_local", name = "تصنيف محلي مهم"))

            // 1) Failing safety backup (returns null) -> MUST abort before touching local DB or KeyStore!
            val failNullRes = engineB.connectToExistingStore(
                accessToken = "tok",
                syncPassword = "StrongPass#2026",
                initialChoice = InitialSyncChoice.USE_CLOUD,
                createSafetyBackup = { null }
            )
            assertTrue("Overwrite must abort when safety backup returns null", failNullRes.isFailure)
            assertTrue(failNullRes.exceptionOrNull() is SafetyBackupFailedException)
            assertNotNull("Local data must remain intact after aborted overwrite", dbB.categoryDao().getCategoryById("cat_local"))
            assertNull("Cloud data must NOT be applied when safety backup fails", dbB.categoryDao().getCategoryById("cat_cloud"))
            assertFalse("KeyStore must NOT be persisted when safety backup fails", ksB.hasStoredKey())

            // 2) Failing safety backup (throws IOException) -> MUST abort cleanly too!
            val failThrowRes = engineB.connectToExistingStore(
                accessToken = "tok",
                syncPassword = "StrongPass#2026",
                initialChoice = InitialSyncChoice.USE_CLOUD,
                createSafetyBackup = { throw IOException("Disk full") }
            )
            assertTrue(failThrowRes.isFailure)
            assertTrue(failThrowRes.exceptionOrNull() is SafetyBackupFailedException)
            assertNotNull(dbB.categoryDao().getCategoryById("cat_local"))

            // 3) Succeeding verified safety backup -> creates backup BEFORE applying cloud data
            val okRes = engineB.connectToExistingStore(
                accessToken = "tok",
                syncPassword = "StrongPass#2026",
                initialChoice = InitialSyncChoice.USE_CLOUD,
                createSafetyBackup = {
                    val json = BackupHelper.createBackupPayload(dbB)
                    safetyFile.writeText(json, Charsets.UTF_8)
                    val summary = BackupRecordSummary.fromJson(safetyFile.readText(Charsets.UTF_8))
                    assertTrue(summary.categoriesCount >= 1)
                    safetyFile.absolutePath
                }
            )
            assertTrue("Overwrite should succeed after verified safety backup", okRes.isSuccess)
            val connected = okRes.getOrThrow() as ConnectToStoreResult.Connected
            assertEquals(safetyFile.absolutePath, connected.safetyBackupPath)
            assertTrue("Safety backup file must exist", safetyFile.exists())
            assertTrue(
                "Safety backup must preserve pre-overwrite local category",
                safetyFile.readText(Charsets.UTF_8).contains("cat_local")
            )
            assertNotNull("Cloud category must now be present locally", dbB.categoryDao().getCategoryById("cat_cloud"))
        } finally {
            safetyFile.delete()
            dbA.close()
            dbB.close()
        }
    }

    @Test
    fun largeRemoteDeleteBatch_createsSafetyBackupBeforeApplying_andAbortsEntirePullIfBackupFails() = runBlocking {
        val dbA = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        val dbB = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        val transport = InMemoryDriveSyncTransport()
        app.getSharedPreferences("ks_prot_a2", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("ks_prot_b2", Context.MODE_PRIVATE).edit().clear().commit()
        val ksA = SyncKeyStore(app, "ks_prot_a2")
        val ksB = SyncKeyStore(app, "ks_prot_b2")
        val engineA = SyncEngine(dbA, transport, ksA, { "dev_A" }, { "جهاز A" })
        val engineB = SyncEngine(dbB, transport, ksB, { "dev_B" }, { "جهاز B" })

        val safetyFile = File(app.cacheDir, "test_safety_large_delete_${System.currentTimeMillis()}.json")
        try {
            // Seed 12 categories on Device A and link Device B so both hold all 12
            val totalCats = SyncEngine.LARGE_DELETE_BATCH_THRESHOLD + 2
            for (i in 0 until totalCats) {
                dbA.categoryDao().insertCategory(CategoryEntity(id = "cat_$i", name = "تصنيف $i"))
            }
            assertTrue(engineA.createNewStore("tok", "store_del", "متجري", "StrongPass#2026").isSuccess)
            assertTrue(engineB.connectToExistingStore("tok", "StrongPass#2026").isSuccess)
            assertEquals(totalCats, dbB.categoryDao().getAllCategories().first().size)

            // Device A deletes LARGE_DELETE_BATCH_THRESHOLD (10) categories and pushes
            for (i in 0 until SyncEngine.LARGE_DELETE_BATCH_THRESHOLD) {
                val cat = dbA.categoryDao().getCategoryById("cat_$i")!!
                dbA.categoryDao().deleteCategory(cat)
            }
            val pushRes = engineA.syncNow("tok")
            assertTrue(pushRes.isSuccess)
            assertTrue(pushRes.getOrThrow().pushedRecords >= SyncEngine.LARGE_DELETE_BATCH_THRESHOLD)

            // 1) Device B pulls with a FAILING safety backup creator -> MUST abort before ANY delete is applied!
            var backupInvocations = 0
            val abortedPull = engineB.syncNow(
                accessToken = "tok",
                createSafetyBackup = {
                    backupInvocations++
                    null
                }
            )
            assertTrue("Large delete pull must abort if safety backup fails", abortedPull.isFailure)
            assertTrue(abortedPull.exceptionOrNull() is SafetyBackupFailedException)
            assertEquals(1, backupInvocations)
            assertEquals(
                "ZERO deletes may be applied locally when safety backup fails",
                totalCats,
                dbB.categoryDao().getAllCategoriesList().size
            )

            // 2) Device B retries pull with a VERIFIED safety backup creator -> saves pre-delete snapshot FIRST, then applies deletes
            var countInsideBackup = -1
            val okPull = engineB.syncNow(
                accessToken = "tok",
                createSafetyBackup = {
                    countInsideBackup = dbB.categoryDao().getAllCategoriesList().size
                    val json = BackupHelper.createBackupPayload(dbB)
                    safetyFile.writeText(json, Charsets.UTF_8)
                    safetyFile.absolutePath
                }
            )
            assertTrue("Large delete pull should succeed once verified safety backup succeeds", okPull.isSuccess)
            assertEquals(
                "Safety backup MUST run BEFORE remote deletes are applied",
                totalCats,
                countInsideBackup
            )
            val report = okPull.getOrThrow()
            assertEquals(safetyFile.absolutePath, report.safetyBackupPath)
            assertTrue(safetyFile.exists())
            assertTrue(safetyFile.readText(Charsets.UTF_8).contains("cat_0"))
            assertEquals(
                "Remaining categories after applying 10 remote deletes must be 2",
                2,
                dbB.categoryDao().getAllCategoriesList().size
            )
        } finally {
            safetyFile.delete()
            dbA.close()
            dbB.close()
        }
    }

    @Test
    fun staleBackupWarningBanner_activatesWhenSyncActive_dismissesForPeriod_andClearsAfterSuccessfulBackup() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val tempDir = File(app.cacheDir, "test_auto_backup_${System.currentTimeMillis()}").apply { mkdirs() }
        var nowMs = 1_760_000_000_000L
        val autoBackup = AutoBackupManager(
            context = app,
            db = db,
            clock = { nowMs },
            customDestinationProvider = { LocalDirDestination(tempDir) }
        )
        try {
            // 1. Sync OFF -> warning banner is NEVER shown
            assertFalse(autoBackup.isBackupStaleForSync(isSyncActive = false))
            assertNull(autoBackup.getSyncStaleBackupWarningText(isSyncActive = false))

            // 2. Sync ON & never backed up -> warning banner IS shown
            assertTrue(autoBackup.isBackupStaleForSync(isSyncActive = true))
            assertNotNull(autoBackup.getSyncStaleBackupWarningText(isSyncActive = true))

            // 3. Dismissed by user -> hidden during current 7-day period, then re-appears after 7 days
            val dismissedAt = nowMs
            assertFalse(autoBackup.isBackupStaleForSync(isSyncActive = true, dismissedAtMillis = dismissedAt))
            nowMs += AutoBackupManager.SYNC_STALE_BACKUP_MIN_MILLIS + 1_000L
            assertTrue(autoBackup.isBackupStaleForSync(isSyncActive = true, dismissedAtMillis = dismissedAt))

            // 4. Successful local backup completes -> banner disappears IMMEDIATELY!
            db.categoryDao().insertCategory(CategoryEntity(id = "cat_bkp", name = "تصنيف للنسخ"))
            val runRes = autoBackup.runAutoBackupNow()
            assertTrue("Local auto-backup must succeed: ${runRes.message}", runRes.success)
            assertFalse(
                "Stale backup warning MUST disappear immediately after successful local backup",
                autoBackup.isBackupStaleForSync(isSyncActive = true)
            )
            assertNull(autoBackup.getSyncStaleBackupWarningText(isSyncActive = true))

            // 5. Advance 6 days (< 7 days) -> still fresh
            nowMs += 6L * 24L * 60L * 60L * 1000L
            assertFalse(autoBackup.isBackupStaleForSync(isSyncActive = true))

            // 6. Advance to 7+ days with DAY_1 interval -> stale again
            nowMs += 2L * 24L * 60L * 60L * 1000L
            assertTrue(autoBackup.isBackupStaleForSync(isSyncActive = true))

            // 7. If interval is WEEK_1 (2 * interval = 14 days), 8 days is NOT stale yet, 15 days IS stale
            autoBackup.setInterval(AutoBackupInterval.WEEK_1)
            assertFalse(autoBackup.isBackupStaleForSync(isSyncActive = true))
            nowMs += 7L * 24L * 60L * 60L * 1000L
            assertTrue(autoBackup.isBackupStaleForSync(isSyncActive = true))
        } finally {
            db.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun safetyBackupFailedError_translatesToClearArabicMessage() {
        val translated = translateAuthThrowable(SafetyBackupFailedException("SAFETY_BACKUP_FAILED"))
        assertEquals("SAFETY_BACKUP_FAILED", translated.code)
        assertTrue(translated.messageAr.contains("نسخة أمان"))
        assertTrue(translated.messageAr.contains("إلغاء"))
    }
}

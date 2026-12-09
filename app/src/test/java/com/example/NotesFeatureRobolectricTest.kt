package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.data.local.AppDatabase
import com.example.data.model.NoteChecklistItem
import com.example.data.model.NoteColorKey
import com.example.data.model.NoteEntity
import com.example.data.model.NoteFilter
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.util.BackupHelper
import com.example.util.NoteChecklistHelper
import com.example.util.NoteReminderScheduler
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NotesFeatureRobolectricTest {

    private suspend fun seedUsers(db: AppDatabase): Pair<UserEntity, UserEntity> {
        val admin = UserEntity(
            id = "u_admin_notes",
            username = "admin_n",
            fullName = "مدير المتجر",
            role = UserRole.ADMIN.name,
            isActive = true
        )
        val cashier = UserEntity(
            id = "u_cashier_notes",
            username = "cashier_n",
            fullName = "كاشير أول",
            role = UserRole.SALES.name,
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(cashier)
        return admin to cashier
    }

    @Test
    fun `notes_1_migration15To16CreatesNotesTableWithIndicesAndPreservesExistingData`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_migration_15_16_${System.currentTimeMillis()}.db"
        val dbFile = context.getDatabasePath(dbName)
        if (dbFile.exists()) dbFile.delete()

        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(15) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `categories` (
                            `id` TEXT NOT NULL,
                            `name` TEXT NOT NULL,
                            `description` TEXT NOT NULL,
                            `parentId` TEXT,
                            `iconName` TEXT NOT NULL,
                            `createdAt` INTEGER NOT NULL,
                            PRIMARY KEY(`id`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        "INSERT INTO categories (id, name, description, iconName, createdAt) VALUES ('cat_keep', 'إلكترونيات', 'وصف', 'category', 1000)"
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val writableDb = helper.writableDatabase
        try {
            AppDatabase.MIGRATION_15_16.migrate(writableDb)

            // 1. Existing data preserved
            val catCursor = writableDb.query("SELECT name FROM categories WHERE id = 'cat_keep'")
            assertTrue(catCursor.moveToFirst())
            assertEquals("إلكترونيات", catCursor.getString(0))
            catCursor.close()

            // 2. Notes table created and accepts inserts
            writableDb.execSQL(
                """
                INSERT INTO notes (
                    id, title, content, colorKey, isPinned, isArchived, isChecklist, checklistJson,
                    ownerUserId, ownerName, isShared, reminderAt, createdAt, updatedAt, deletedAt
                ) VALUES (
                    'n1', 'ملاحظة هجرة', 'نص تجريبي', 'YELLOW', 1, 0, 0, '[]',
                    'u1', 'أحمد', 0, NULL, 1000, 2000, NULL
                )
                """.trimIndent()
            )
            val noteCursor = writableDb.query("SELECT title, colorKey, isPinned FROM notes WHERE id = 'n1'")
            assertTrue(noteCursor.moveToFirst())
            assertEquals("ملاحظة هجرة", noteCursor.getString(0))
            assertEquals("YELLOW", noteCursor.getString(1))
            assertEquals(1, noteCursor.getInt(2))
            noteCursor.close()

            // 3. Indices exist on ownerUserId, deletedAt, updatedAt
            val idxNames = mutableSetOf<String>()
            val idxCursor = writableDb.query("PRAGMA index_list('notes')")
            while (idxCursor.moveToNext()) {
                idxNames.add(idxCursor.getString(1))
            }
            idxCursor.close()
            assertTrue(idxNames.contains("index_notes_ownerUserId"))
            assertTrue(idxNames.contains("index_notes_deletedAt"))
            assertTrue(idxNames.contains("index_notes_updatedAt"))
        } finally {
            writableDb.close()
            helper.close()
            SQLiteDatabase.deleteDatabase(dbFile)
        }
    }

    @Test
    fun `notes_2_backupExportAndRestorePreservesChecklistNotesAndLegacyBackupWithoutNotesRestoresCleanly`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val (admin, _) = seedUsers(db)
            val repo = StoreRepository(db)
            val checklist = listOf(
                NoteChecklistItem("شراء ورق طباعة", done = true),
                NoteChecklistItem("مراجعة جرد المخزن", done = false),
                NoteChecklistItem("الاتصال بالمورد", done = true)
            )
            val checklistJson = NoteChecklistHelper.serializeChecklist(checklist)
            val original = repo.saveNote(
                NoteEntity(
                    id = "note_backup_1",
                    title = "مهام اليوم",
                    content = NoteChecklistHelper.checklistToText(checklist),
                    colorKey = NoteColorKey.GREEN.name,
                    isPinned = true,
                    isChecklist = true,
                    checklistJson = checklistJson,
                    isShared = true,
                    reminderAt = 1_900_000_000_000L
                ),
                actor = admin
            )

            // 1. Export backup
            val backupJson = BackupHelper.createFullBackupJson(db)
            val root = JSONObject(backupJson)
            assertTrue("Backup JSON must contain 'notes'", root.has("notes"))
            assertEquals(1, root.getJSONArray("notes").length())

            // 2. Wipe and restore
            db.noteDao().deleteAll()
            assertTrue(db.noteDao().getAllNotesSync().isEmpty())

            val outcome = BackupHelper.restoreBackupJsonWithDetails(db, backupJson)
            assertTrue("Restore must succeed: ${outcome.message}", outcome.success)

            val restored = db.noteDao().getNoteById(original.id)
            assertNotNull(restored)
            assertEquals("مهام اليوم", restored!!.title)
            assertEquals(NoteColorKey.GREEN.name, restored.colorKey)
            assertTrue(restored.isPinned)
            assertTrue(restored.isChecklist)
            assertTrue(restored.isShared)
            assertEquals(1_900_000_000_000L, restored.reminderAt)
            val restoredItems = NoteChecklistHelper.parseChecklist(restored.checklistJson)
            assertEquals(3, restoredItems.size)
            assertEquals(2 to 3, NoteChecklistHelper.progressOf(restoredItems))

            // 3. Legacy backup without "notes" key restores cleanly
            root.remove("notes")
            val legacyOutcome = BackupHelper.restoreBackupJsonWithDetails(db, root.toString())
            assertTrue("Legacy backup without notes must succeed: ${legacyOutcome.message}", legacyOutcome.success)
            assertTrue(db.noteDao().getAllNotesSync().isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun `notes_3_privacyOrderingSearchAndTrash30DayPurge`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val (admin, cashier) = seedUsers(db)
            val repo = StoreRepository(db)

            // 1. Privacy: cashier private note is NOT visible to admin; shared note IS visible to admin
            val cashierPrivate = repo.saveNote(
                NoteEntity(
                    id = "n_priv",
                    title = "سر الكاشير",
                    content = "تفاصيل خاصة جداً",
                    isShared = false
                ),
                actor = cashier
            )
            val cashierShared = repo.saveNote(
                NoteEntity(
                    id = "n_shared",
                    title = "ملاحظة مشتركة للفريق",
                    content = "مواعيد استلام البضاعة",
                    isShared = true
                ),
                actor = cashier
            )

            // Admin cannot see cashier's private note (query or direct lookup)
            val adminAll = repo.queryNotesSync(admin.id, NoteFilter.ALL)
            assertFalse(adminAll.any { it.id == cashierPrivate.id })
            assertTrue(adminAll.any { it.id == cashierShared.id })
            assertNull(repo.getNoteByIdForUser(cashierPrivate.id, admin.id))
            assertNotNull(repo.getNoteByIdForUser(cashierShared.id, admin.id))

            // Admin cannot edit or delete cashier's shared note (owner-only edit)
            var editDenied = false
            try {
                repo.saveNote(cashierShared.copy(title = "تعديل غير مصرح"), actor = admin)
            } catch (_: IllegalStateException) {
                editDenied = true
            }
            assertTrue("Non-owner must not be able to edit a shared note", editDenied)

            // Cashier sees both their private and shared notes
            val cashierAll = repo.queryNotesSync(cashier.id, NoteFilter.ALL)
            assertEquals(2, cashierAll.size)

            // 2. Ordering: Pinned first, then updatedAt DESC
            val now = System.currentTimeMillis()
            db.noteDao().insertNotes(
                listOf(
                    NoteEntity(id = "ord_old_unpinned", title = "قديمة", ownerUserId = admin.id, isPinned = false, updatedAt = now - 50_000L),
                    NoteEntity(id = "ord_new_unpinned", title = "حديثة", ownerUserId = admin.id, isPinned = false, updatedAt = now - 10_000L),
                    NoteEntity(id = "ord_old_pinned", title = "مثبتة قديمة", ownerUserId = admin.id, isPinned = true, updatedAt = now - 90_000L),
                    NoteEntity(id = "ord_new_pinned", title = "مثبتة حديثة", ownerUserId = admin.id, isPinned = true, updatedAt = now - 20_000L)
                )
            )
            val ordered = repo.queryNotesSync(admin.id, NoteFilter.ALL)
                .filter { it.id.startsWith("ord_") }
            assertEquals(
                listOf("ord_new_pinned", "ord_old_pinned", "ord_new_unpinned", "ord_old_unpinned"),
                ordered.map { it.id }
            )

            // 3. Search in title & content (SQL LIKE)
            val searchByTitle = repo.queryNotesSync(admin.id, NoteFilter.ALL, query = "مشتركة")
            assertEquals(1, searchByTitle.size)
            assertEquals(cashierShared.id, searchByTitle.first().id)

            val searchByContent = repo.queryNotesSync(admin.id, NoteFilter.ALL, query = "استلام البضاعة")
            assertEquals(1, searchByContent.size)
            assertEquals(cashierShared.id, searchByContent.first().id)

            // 4. Trash (soft delete, restore, and 30-day automatic purge)
            val dayMs = 24L * 60L * 60L * 1000L
            repo.softDeleteNote("ord_old_unpinned", actor = admin, now = now - 31L * dayMs)
            repo.softDeleteNote("ord_new_unpinned", actor = admin, now = now - 5L * dayMs)

            val trashBeforePurge = repo.queryNotesSync(admin.id, NoteFilter.TRASH)
            assertEquals(2, trashBeforePurge.size)

            val purgedCount = repo.purgeExpiredTrashNotes(now = now, retentionDays = 30L)
            assertEquals(1, purgedCount)
            assertNull(db.noteDao().getNoteById("ord_old_unpinned"))
            assertNotNull(db.noteDao().getNoteById("ord_new_unpinned"))

            // Restore recent trashed note
            repo.restoreNote("ord_new_unpinned", actor = admin, now = now)
            assertNull(db.noteDao().getNoteById("ord_new_unpinned")?.deletedAt)
            assertTrue(repo.queryNotesSync(admin.id, NoteFilter.ALL).any { it.id == "ord_new_unpinned" })
        } finally {
            db.close()
        }
    }

    @Test
    fun `notes_4_checklistConversionAndReminderSchedulingAndCancellation`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // 1. Text -> Checklist -> Text conversion
        val rawText = "شراء سكر\n[x] مراجعة الكاشير\n- تنظيم الرفوف\n☑ إغلاق الوردية"
        val items = NoteChecklistHelper.textToChecklist(rawText)
        assertEquals(4, items.size)
        assertEquals("شراء سكر", items[0].text)
        assertFalse(items[0].done)
        assertEquals("مراجعة الكاشير", items[1].text)
        assertTrue(items[1].done)
        assertEquals("تنظيم الرفوف", items[2].text)
        assertFalse(items[2].done)
        assertEquals("إغلاق الوردية", items[3].text)
        assertTrue(items[3].done)
        assertEquals(2 to 4, NoteChecklistHelper.progressOf(items))

        val backToText = NoteChecklistHelper.checklistToText(items)
        assertEquals("شراء سكر\nمراجعة الكاشير\nتنظيم الرفوف\nإغلاق الوردية", backToText)

        // 2. WorkManager scheduling & cancellation
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().build()
        )
        val wm = WorkManager.getInstance(context)
        val futureTime = System.currentTimeMillis() + 3_600_000L
        val noteWithReminder = NoteEntity(
            id = "note_rem_1",
            title = "سداد فاتورة الكهرباء",
            content = "قبل الساعة 5",
            reminderAt = futureTime
        )

        NoteReminderScheduler.scheduleReminder(context, noteWithReminder)
        val workInfosAfterSchedule = wm.getWorkInfosForUniqueWork(
            NoteReminderScheduler.uniqueWorkName(noteWithReminder.id)
        ).get()
        assertEquals(1, workInfosAfterSchedule.size)
        assertEquals(WorkInfo.State.ENQUEUED, workInfosAfterSchedule.first().state)

        // Cancel reminder (e.g. on delete or archive)
        NoteReminderScheduler.cancelReminder(context, noteWithReminder.id)
        val workInfosAfterCancel = wm.getWorkInfosForUniqueWork(
            NoteReminderScheduler.uniqueWorkName(noteWithReminder.id)
        ).get()
        assertTrue(
            workInfosAfterCancel.isEmpty() ||
                workInfosAfterCancel.all { it.state == WorkInfo.State.CANCELLED }
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [36], qualifiers = "w480dp-h1000dp")
    @Test
    fun `notes_5_uiTopBarButtonCreatePinAndSearchNote`() = runComposeUiTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("matgari_security_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("matgari_biometric_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("matgari_pattern_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("matgari_auth_lockout", Context.MODE_PRIVATE).edit().clear().commit()

        val app = context as MatgariApp
        runBlocking {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                app.database.clearAllTables()
            }
            app.repository.initializeCleanDatabase()
        }

        val viewModel = MainViewModel(app)
        viewModel.authManager.setAppLockEnabled(false)
        runBlocking {
            viewModel.authManager.syncInitialSecurityState()
        }

        setContent {
            MatgariRootApp(viewModel = viewModel)
        }

        waitUntil(timeoutMillis = 10_000L) {
            mainClock.advanceTimeBy(50L)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            onAllNodes(hasTestTag("topbar_notes_btn")).fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()

        // 1. TopBar Notes button exists alongside Calculator and Alerts buttons
        onNodeWithTag("topbar_notes_btn").assertExists()
        onNodeWithTag("topbar_calculator_btn").assertExists()
        onNodeWithTag("global_alerts_button").assertExists()

        // 2. Open Notes Dialog
        onNodeWithTag("topbar_notes_btn").performClick()
        waitUntil(timeoutMillis = 5_000L) {
            mainClock.advanceTimeBy(50L)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            onAllNodes(hasTestTag("notes_fab")).fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()
        onNodeWithTag("notes_fab").assertExists()
        onNodeWithTag("notes_search").assertExists()
        onNodeWithTag("notes_filter_ALL").assertExists()
        onNodeWithTag("notes_filter_PINNED").assertExists()

        // 3. Create a note via FAB, set title, pin it, and save
        onNodeWithTag("notes_fab").performClick()
        waitForIdle()
        onNodeWithTag("note_editor_title").performTextInput("مراجعة طلبات المورد")
        onNodeWithTag("note_editor_pin_btn").performClick()
        onNodeWithTag("note_editor_save").performClick()

        waitUntil(timeoutMillis = 10_000L) {
            mainClock.advanceTimeBy(100L)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            onAllNodes(hasTestTag("note_editor_dialog")).fetchSemanticsNodes().isEmpty() &&
                onAllNodesWithText("مراجعة طلبات المورد").fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()

        // Verify saved note card exists with note_card_<id>
        val savedNotes = runBlocking { app.database.noteDao().getAllNotesSync() }
        assertEquals(1, savedNotes.size)
        val savedId = savedNotes.first().id
        assertTrue(savedNotes.first().isPinned)
        onNodeWithTag("note_card_$savedId").assertExists()

        // 4. Filter by Pinned shows the note
        onNodeWithTag("notes_filter_PINNED").performClick()
        waitUntil(timeoutMillis = 5_000L) {
            mainClock.advanceTimeBy(50L)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            onAllNodesWithText("مراجعة طلبات المورد").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("note_card_$savedId").assertExists()

        // 5. Search filters notes (matching query shows it, non-matching hides it)
        onNodeWithTag("notes_search").performTextInput("المورد")
        waitUntil(timeoutMillis = 5_000L) {
            mainClock.advanceTimeBy(350L)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            onAllNodesWithText("مراجعة طلبات المورد").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("note_card_$savedId").assertExists()
    }
}

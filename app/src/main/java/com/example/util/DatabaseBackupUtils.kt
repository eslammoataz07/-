package com.example.util

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SimpleSQLiteQuery
import com.example.data.local.AppDatabase
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DatabaseBackupUtils {
    const val DB_NAME = "matgari_store_database.db"

    /**
     * Executes a full WAL checkpoint to ensure all committed data in the -wal file
     * is merged into the primary .db file before copying.
     */
    fun checkpointDatabase(context: Context, database: AppDatabase? = null, customDbName: String? = null): Boolean {
        return try {
            val dbName = customDbName ?: DB_NAME
            val targetDb = database ?: AppDatabase.getNullableInstance()
            if (targetDb != null && targetDb.isOpen) {
                targetDb.query(SimpleSQLiteQuery("PRAGMA wal_checkpoint(FULL)")).use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getInt(0) == 0
                    } else true
                }
            } else {
                val dbFile = context.getDatabasePath(dbName)
                if (dbFile.exists() && dbFile.length() > 0L) {
                    val sDb = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE)
                    sDb.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { cursor ->
                        cursor.moveToFirst()
                    }
                    sDb.close()
                }
                true
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /**
     * Creates a verified backup of the database file.
     * 1. Forces a FULL WAL checkpoint to flush all pending transactions to the main database file.
     * 2. Copies the main .db file as well as any existing -wal and -shm files.
     * 3. Validates the copied database using PRAGMA integrity_check to ensure zero corruption.
     * 4. Retains up to 10 most recent backups to prevent storage bloat.
     */
    fun backupDatabaseFile(
        context: Context,
        tag: String = "auto",
        database: AppDatabase? = null,
        customDbName: String? = null
    ): File? = backupDatabaseFileResult(context, tag, database, customDbName).getOrNull()

    fun backupDatabaseFileResult(
        context: Context,
        tag: String = "auto",
        database: AppDatabase? = null,
        customDbName: String? = null
    ): Result<File> {
        return try {
            val dbName = customDbName ?: DB_NAME
            val dbFile = context.getDatabasePath(dbName)
            if (!dbFile.exists() || dbFile.length() == 0L) {
                return Result.failure(java.io.IOException("ملف قاعدة البيانات غير موجود أو فارغ"))
            }

            // Step 1: Force WAL checkpoint before copying
            val checkpointOk = checkpointDatabase(context, database, dbName)
            if (!checkpointOk) {
                return Result.failure(java.io.IOException("تعذّر إتمام حفظ المعاملات المؤقتة (WAL checkpoint) قبل النسخ"))
            }

            val backupDir = File(context.filesDir, "db_backups").apply {
                if (!exists() && !mkdirs()) {
                    return Result.failure(java.io.IOException("تعذّر إنشاء مجلد النسخ الاحتياطي"))
                }
            }
            val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val backupFile = File(backupDir, "db_${tag}_${timeStamp}.db")

            // Step 2: Copy primary .db file
            FileInputStream(dbFile).use { input ->
                FileOutputStream(backupFile).use { output ->
                    input.copyTo(output)
                }
            }

            // Also copy companion -wal and -shm files if present
            val walFile = File(dbFile.path + "-wal")
            val backupWal = File(backupDir, "${backupFile.name}-wal")
            if (walFile.exists() && walFile.length() > 0L) {
                FileInputStream(walFile).use { input ->
                    FileOutputStream(backupWal).use { output ->
                        input.copyTo(output)
                    }
                }
            }

            val shmFile = File(dbFile.path + "-shm")
            val backupShm = File(backupDir, "${backupFile.name}-shm")
            if (shmFile.exists() && shmFile.length() > 0L) {
                FileInputStream(shmFile).use { input ->
                    FileOutputStream(backupShm).use { output ->
                        input.copyTo(output)
                    }
                }
            }

            // Step 3: Verify SQLite integrity of the resulting backup file
            var isIntegrityOk = false
            try {
                val checkDb = SQLiteDatabase.openDatabase(backupFile.path, null, SQLiteDatabase.OPEN_READONLY)
                checkDb.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    if (cursor.moveToFirst()) {
                        val result = cursor.getString(0)
                        isIntegrityOk = result.equals("ok", ignoreCase = true)
                    }
                }
                checkDb.close()
            } catch (e: Exception) {
                e.printStackTrace()
                isIntegrityOk = false
            }

            if (!isIntegrityOk) {
                backupFile.delete()
                if (backupWal.exists()) backupWal.delete()
                if (backupShm.exists()) backupShm.delete()
                return Result.failure(java.io.IOException("فشل فحص سلامة ملف النسخة الاحتياطية (integrity_check)"))
            }

            // Step 4: Keep up to 10 latest auto backups to manage storage
            val backups = backupDir.listFiles { _, name -> name.endsWith(".db") }
                ?.sortedByDescending { it.lastModified() }
            if (backups != null && backups.size > 10) {
                backups.drop(10).forEach { oldDb ->
                    oldDb.delete()
                    File(backupDir, "${oldDb.name}-wal").delete()
                    File(backupDir, "${oldDb.name}-shm").delete()
                }
            }

            Result.success(backupFile)
        } catch (e: Exception) {
            e.printStackTrace()
            val reason = if (StorageSpaceHelper.isDiskFullThrowable(e)) {
                "مساحة التخزين غير كافية لإنشاء النسخة الاحتياطية"
            } else {
                e.message?.takeIf { it.isNotBlank() } ?: "خطأ غير معروف أثناء إنشاء النسخة الاحتياطية"
            }
            Result.failure(java.io.IOException(reason, e))
        }
    }
}

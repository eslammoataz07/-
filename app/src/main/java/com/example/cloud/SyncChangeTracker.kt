package com.example.cloud

import com.example.data.local.AppDatabase
import com.example.data.local.SyncTriggers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * متتبّع التغييرات المحلية (المرحلة ب) — يقرأ التعديلات المسجّلة عبر مشغّلات SQLite
 * (updatedAt و sync_tombstones) لتجهيز طبقة المزامنة في المرحلة التالية دون أي اتصال سحابي.
 */
class SyncChangeTracker(private val db: AppDatabase) {

    /**
     * يحسب إجمالي عدد الصفوف المعدّلة بعد [cursor] عبر جميع الجداول الأساسية المتتبَّعة
     * مضافاً إليها سجلات الحذف في sync_tombstones بعد [cursor].
     */
    suspend fun countChangesSince(cursor: Long): Int = withContext(Dispatchers.IO) {
        val sqliteDb = db.openHelper.readableDatabase
        var total = 0
        for (spec in SyncTriggers.TRACKED_TABLES) {
            sqliteDb.query(
                "SELECT COUNT(*) FROM `${spec.tableName}` WHERE `updatedAt` > ?",
                arrayOf(cursor)
            ).use { c ->
                if (c.moveToFirst()) {
                    total += c.getInt(0)
                }
            }
        }
        sqliteDb.query(
            "SELECT COUNT(*) FROM `sync_tombstones` WHERE `deletedAt` > ?",
            arrayOf(cursor)
        ).use { c ->
            if (c.moveToFirst()) {
                total += c.getInt(0)
            }
        }
        total
    }

    /**
     * يعيد معرّفات الصفوف التي تغيّرت بعد [sinceUpdatedAt] لجدول [table] بحد أقصى [limit]،
     * مرتّبة تصاعدياً حسب updatedAt ثم id.
     * يتحقّق من أن اسم الجدول ضمن القائمة المسموح بها لمنع أي حقن SQL.
     */
    suspend fun getChangedRowIds(
        table: String,
        sinceUpdatedAt: Long,
        limit: Int = 200
    ): List<String> = withContext(Dispatchers.IO) {
        require(table in SyncTriggers.TRACKED_TABLE_NAMES) {
            "الجدول غير مدعوم في تتبّع التغييرات: $table"
        }
        val safeLimit = limit.coerceAtLeast(0)
        if (safeLimit == 0) return@withContext emptyList()

        val sqliteDb = db.openHelper.readableDatabase
        val result = mutableListOf<String>()
        sqliteDb.query(
            "SELECT CAST(`id` AS TEXT) FROM `$table` WHERE `updatedAt` > ? ORDER BY `updatedAt` ASC, `id` ASC LIMIT ?",
            arrayOf<Any>(sinceUpdatedAt, safeLimit)
        ).use { c ->
            while (c.moveToNext()) {
                result.add(c.getString(0))
            }
        }
        result
    }
}

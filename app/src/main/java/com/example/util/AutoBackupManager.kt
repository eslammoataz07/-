package com.example.util

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import com.example.MainActivity
import com.example.MatgariApp
import com.example.data.local.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class AutoBackupInterval(val id: String, val labelAr: String, val millis: Long) {
    HOURS_8("8h", "كل 8 ساعات", 8L * 60L * 60L * 1000L),
    HOURS_12("12h", "كل 12 ساعة", 12L * 60L * 60L * 1000L),
    DAY_1("1d", "يوميًا (كل 24 ساعة)", 24L * 60L * 60L * 1000L),
    WEEK_1("1w", "أسبوعيًا", 7L * 24L * 60L * 60L * 1000L),
    MONTH_1("1m", "شهريًا (كل 30 يومًا)", 30L * 24L * 60L * 60L * 1000L);

    companion object {
        fun fromId(id: String?): AutoBackupInterval {
            return entries.find { it.id == id } ?: DAY_1
        }
    }
}

data class BackupRecordSummary(
    val productsCount: Int = 0,
    val categoriesCount: Int = 0,
    val customersCount: Int = 0,
    val suppliersCount: Int = 0,
    val accountsCount: Int = 0,
    val salesCount: Int = 0,
    val saleItemsCount: Int = 0,
    val purchasesCount: Int = 0,
    val purchaseItemsCount: Int = 0,
    val returnsCount: Int = 0,
    val returnItemsCount: Int = 0,
    val expensesCount: Int = 0,
    val incomesCount: Int = 0,
    val financialTransactionsCount: Int = 0,
    val stockMovementsCount: Int = 0,
    val ordersCount: Int = 0,
    val orderItemsCount: Int = 0,
    val usersCount: Int = 0,
    val serviceRecipeItemsCount: Int = 0,
    val saleItemMaterialsCount: Int = 0,
    val customerLedgerCount: Int = 0,
    val supplierLedgerCount: Int = 0,
    val auditLogsCount: Int = 0,
    val inventoryCountsCount: Int = 0,
    val inventoryCountItemsCount: Int = 0,
    val hasStoreSettings: Boolean = false
) {
    val totalRecords: Int
        get() = productsCount + categoriesCount + customersCount + suppliersCount +
            accountsCount + salesCount + saleItemsCount + purchasesCount + purchaseItemsCount +
            returnsCount + returnItemsCount + expensesCount + incomesCount +
            financialTransactionsCount + stockMovementsCount + ordersCount + orderItemsCount +
            usersCount + serviceRecipeItemsCount + saleItemMaterialsCount +
            customerLedgerCount + supplierLedgerCount + auditLogsCount +
            inventoryCountsCount + inventoryCountItemsCount + (if (hasStoreSettings) 1 else 0)

    fun toArabicSummaryText(): String {
        val parts = mutableListOf(
            "منتجات: $productsCount",
            "عملاء: $customersCount",
            "موردين: $suppliersCount",
            "فواتير: $salesCount",
            "مشتريات: $purchasesCount",
            "مصروفات: $expensesCount",
            "مستخدمين: $usersCount"
        )
        if (ordersCount > 0) parts.add("طلبات: $ordersCount")
        if (returnsCount > 0) parts.add("مرتجعات: $returnsCount")
        if (incomesCount > 0) parts.add("إيرادات: $incomesCount")
        if (accountsCount > 0) parts.add("حسابات: $accountsCount")
        return parts.joinToString("، ")
    }

    companion object {
        fun fromJson(jsonString: String): BackupRecordSummary {
            val root = JSONObject(jsonString)
            fun countArr(key: String): Int = root.optJSONArray(key)?.length() ?: 0
            return BackupRecordSummary(
                productsCount = countArr("products"),
                categoriesCount = countArr("categories"),
                customersCount = countArr("customers"),
                suppliersCount = countArr("suppliers"),
                accountsCount = countArr("accounts"),
                salesCount = countArr("sales"),
                saleItemsCount = countArr("sale_items"),
                purchasesCount = countArr("purchases"),
                purchaseItemsCount = countArr("purchase_items"),
                returnsCount = countArr("returns"),
                returnItemsCount = countArr("return_items"),
                expensesCount = countArr("expenses"),
                incomesCount = countArr("incomes"),
                financialTransactionsCount = countArr("financial_transactions"),
                stockMovementsCount = countArr("stock_movements"),
                ordersCount = countArr("orders"),
                orderItemsCount = countArr("order_items"),
                usersCount = countArr("users"),
                serviceRecipeItemsCount = countArr("service_recipe_items"),
                saleItemMaterialsCount = countArr("sale_item_materials"),
                customerLedgerCount = countArr("customer_ledger"),
                supplierLedgerCount = countArr("supplier_ledger"),
                auditLogsCount = countArr("audit_logs"),
                inventoryCountsCount = countArr("inventory_counts"),
                inventoryCountItemsCount = countArr("inventory_count_items"),
                hasStoreSettings = root.has("store_settings") && !root.isNull("store_settings")
            )
        }
    }
}

data class BackupFileMeta(
    val idOrPath: String,
    val name: String,
    val sizeBytes: Long,
    val lastModified: Long
)

data class WrittenBackupDescriptor(
    val idOrPath: String,
    val fileName: String,
    val locationDisplayName: String,
    val sizeBytes: Long
)

data class BackupVerificationResult(
    val valid: Boolean,
    val statusLabelAr: String,
    val fileName: String? = null,
    val locationDisplayName: String? = null,
    val sizeBytes: Long = 0L,
    val lastModified: Long = 0L,
    val recordSummary: BackupRecordSummary? = null,
    val message: String
)

data class ResolvedBackupFile(
    val meta: BackupFileMeta,
    val file: File,
    val deleteAfterUse: Boolean = false
)

/**
 * Abstraction over the backup target destination.
 * Implementations: [LocalDirDestination] and [SafTreeDestination].
 */
interface BackupDestination {
    val isExternalSaf: Boolean
    fun getLocationDisplayName(): String
    fun ensureWritable()
    fun getAvailableFreeBytes(): Long
    fun listFiles(): List<BackupFileMeta>
    fun writeAndVerify(
        fileName: String,
        mimeType: String,
        payloadBytes: ByteArray,
        verifyPayload: (ByteArray) -> Boolean
    ): WrittenBackupDescriptor

    /**
     * Streaming file-based write + post-write verification (constant memory).
     * Default implementation delegates to [writeAndVerify] for backward compatibility with custom/test destinations.
     */
    fun writeFileAndVerify(
        fileName: String,
        mimeType: String,
        sourceFile: File,
        verifyFile: (File) -> Boolean
    ): WrittenBackupDescriptor {
        val bytes = sourceFile.readBytes()
        return writeAndVerify(fileName, mimeType, bytes) { written ->
            val tmp = File.createTempFile("bkp_verify_", ".tmp", sourceFile.parentFile)
            try {
                tmp.writeBytes(written)
                verifyFile(tmp)
            } finally {
                tmp.delete()
            }
        }
    }

    fun pruneOldBackups(
        retentionCount: Int,
        hasValidHeader: (ByteArray) -> Boolean
    ): Int

    fun readLatestBackupFile(): Pair<BackupFileMeta, ByteArray>?

    /**
     * Resolves the latest backup file on disk (streaming into [tempDir] if backed by SAF) without loading it into RAM.
     */
    fun resolveLatestBackupFile(tempDir: File): ResolvedBackupFile? {
        val pair = readLatestBackupFile() ?: return null
        if (!tempDir.exists()) tempDir.mkdirs()
        val tmp = File(tempDir, "latest_${System.nanoTime()}_${pair.first.name}")
        tmp.writeBytes(pair.second)
        return ResolvedBackupFile(meta = pair.first, file = tmp, deleteAfterUse = true)
    }
}

class LocalDirDestination(
    val dir: File
) : BackupDestination {

    override val isExternalSaf: Boolean = false

    override fun getLocationDisplayName(): String = "مجلد التطبيق الداخلي (${dir.name})"

    override fun ensureWritable() {
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("تعذر إنشاء مجلد النسخ الاحتياطي الداخلي")
        }
        if (!dir.canWrite()) {
            throw IOException("مجلد النسخ الاحتياطي الداخلي غير قابل للكتابة")
        }
    }

    override fun getAvailableFreeBytes(): Long {
        val statBytes = try {
            val stat = StatFs(dir.absolutePath)
            stat.availableBytes
        } catch (_: Exception) {
            0L
        }
        return if (statBytes > 0L) statBytes else Long.MAX_VALUE
    }

    override fun listFiles(): List<BackupFileMeta> {
        return dir.listFiles()?.filter { it.isFile }?.map {
            BackupFileMeta(
                idOrPath = it.absolutePath,
                name = it.name,
                sizeBytes = it.length(),
                lastModified = it.lastModified()
            )
        } ?: emptyList()
    }

    override fun writeAndVerify(
        fileName: String,
        mimeType: String,
        payloadBytes: ByteArray,
        verifyPayload: (ByteArray) -> Boolean
    ): WrittenBackupDescriptor {
        ensureWritable()
        val tempFile = File(dir, "$fileName.tmp")
        val finalFile = File(dir, fileName)

        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(payloadBytes)
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Exception) {
                }
            }
        } catch (e: Exception) {
            tempFile.delete()
            val msg = e.message ?: ""
            if (msg.contains("ENOSPC", ignoreCase = true) || msg.contains("No space", ignoreCase = true)) {
                throw IOException("مساحة التخزين ممتلئة؛ تعذر كتابة ملف النسخة الاحتياطية", e)
            }
            throw IOException("حدث خطأ أثناء كتابة ملف النسخة الاحتياطية: ${e.message}", e)
        }

        val writtenBytes = try {
            tempFile.readBytes()
        } catch (e: Exception) {
            tempFile.delete()
            throw IOException("تعذر إعادة قراءة ملف النسخة الاحتياطية للتحقق منه: ${e.message}", e)
        }

        if (!verifyPayload(writtenBytes)) {
            tempFile.delete()
            throw IllegalStateException("فشل التحقق من سلامة ملف النسخة الاحتياطية بعد كتابته")
        }

        if (finalFile.exists()) {
            finalFile.delete()
        }
        if (!tempFile.renameTo(finalFile)) {
            tempFile.copyTo(finalFile, overwrite = true)
            tempFile.delete()
        }

        if (!finalFile.exists() || finalFile.length() == 0L) {
            throw IOException("فشل تثبيت ملف النسخة الاحتياطية النهائي")
        }

        return WrittenBackupDescriptor(
            idOrPath = finalFile.absolutePath,
            fileName = finalFile.name,
            locationDisplayName = getLocationDisplayName(),
            sizeBytes = finalFile.length()
        )
    }

    override fun writeFileAndVerify(
        fileName: String,
        mimeType: String,
        sourceFile: File,
        verifyFile: (File) -> Boolean
    ): WrittenBackupDescriptor {
        ensureWritable()
        val tempFile = File(dir, "$fileName.tmp")
        val finalFile = File(dir, fileName)

        try {
            sourceFile.inputStream().buffered(64 * 1024).use { input ->
                FileOutputStream(tempFile).use { fos ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        fos.write(buf, 0, n)
                    }
                    fos.flush()
                    try {
                        fos.fd.sync()
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (e: Exception) {
            tempFile.delete()
            val msg = e.message ?: ""
            if (msg.contains("ENOSPC", ignoreCase = true) || msg.contains("No space", ignoreCase = true)) {
                throw IOException("مساحة التخزين ممتلئة؛ تعذر كتابة ملف النسخة الاحتياطية", e)
            }
            throw IOException("حدث خطأ أثناء كتابة ملف النسخة الاحتياطية: ${e.message}", e)
        }

        val ok = try {
            verifyFile(tempFile)
        } catch (e: Exception) {
            tempFile.delete()
            throw IOException("تعذر التحقق من سلامة ملف النسخة الاحتياطية: ${e.message}", e)
        }

        if (!ok) {
            tempFile.delete()
            throw IllegalStateException("فشل التحقق من سلامة ملف النسخة الاحتياطية بعد كتابته")
        }

        if (finalFile.exists()) {
            finalFile.delete()
        }
        if (!tempFile.renameTo(finalFile)) {
            tempFile.copyTo(finalFile, overwrite = true)
            tempFile.delete()
        }

        if (!finalFile.exists() || finalFile.length() == 0L) {
            throw IOException("فشل تثبيت ملف النسخة الاحتياطية النهائي")
        }

        return WrittenBackupDescriptor(
            idOrPath = finalFile.absolutePath,
            fileName = finalFile.name,
            locationDisplayName = getLocationDisplayName(),
            sizeBytes = finalFile.length()
        )
    }

    override fun pruneOldBackups(
        retentionCount: Int,
        hasValidHeader: (ByteArray) -> Boolean
    ): Int {
        val keepCount = retentionCount.coerceIn(
            AutoBackupManager.MIN_RETENTION_COUNT,
            AutoBackupManager.MAX_RETENTION_COUNT
        )
        val candidates = dir.listFiles()?.filter { file ->
            file.isFile &&
                file.name.startsWith(AutoBackupManager.AUTO_BACKUP_PREFIX) &&
                !file.name.endsWith(".tmp") &&
                hasFileValidHeader(file, hasValidHeader)
        }?.sortedByDescending { it.name } ?: return 0

        if (candidates.size <= keepCount) return 0
        var deletedCount = 0
        // Delete oldest first
        candidates.drop(keepCount).reversed().forEach { oldFile ->
            try {
                if (oldFile.delete()) deletedCount++
            } catch (_: Exception) {
            }
        }
        return deletedCount
    }

    override fun readLatestBackupFile(): Pair<BackupFileMeta, ByteArray>? {
        val latestFile = dir.listFiles()?.filter { file ->
            file.isFile &&
                file.name.startsWith(AutoBackupManager.AUTO_BACKUP_PREFIX) &&
                !file.name.endsWith(".tmp")
        }?.maxByOrNull { it.name } ?: return null

        val bytes = latestFile.readBytes()
        val meta = BackupFileMeta(
            idOrPath = latestFile.absolutePath,
            name = latestFile.name,
            sizeBytes = latestFile.length(),
            lastModified = latestFile.lastModified()
        )
        return meta to bytes
    }

    override fun resolveLatestBackupFile(tempDir: File): ResolvedBackupFile? {
        val latestFile = dir.listFiles()?.filter { file ->
            file.isFile &&
                file.name.startsWith(AutoBackupManager.AUTO_BACKUP_PREFIX) &&
                !file.name.endsWith(".tmp")
        }?.maxByOrNull { it.name } ?: return null

        val meta = BackupFileMeta(
            idOrPath = latestFile.absolutePath,
            name = latestFile.name,
            sizeBytes = latestFile.length(),
            lastModified = latestFile.lastModified()
        )
        return ResolvedBackupFile(meta = meta, file = latestFile, deleteAfterUse = false)
    }

    private fun hasFileValidHeader(file: File, hasValidHeader: (ByteArray) -> Boolean): Boolean {
        if (!file.exists() || file.length() < 4L) return false
        return try {
            val header = ByteArray(16)
            val read = file.inputStream().use { it.read(header) }
            if (read < 2) return false
            hasValidHeader(header.copyOf(read))
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * Storage Access Framework (SAF) destination writing directly into the user-selected Document Tree URI
 * via [DocumentsContract] and [android.content.ContentResolver].
 * Does not rely on in-tree rename and never deletes old backups unless the newly written file passes full verification.
 */
class SafTreeDestination(
    private val context: Context,
    val treeUri: Uri
) : BackupDestination {

    override val isExternalSaf: Boolean = true

    private fun getRootDocumentUri(): Uri {
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
    }

    override fun getLocationDisplayName(): String {
        val queriedName = try {
            val rootDocUri = getRootDocumentUri()
            context.contentResolver.query(
                rootDocUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
        if (!queriedName.isNullOrBlank()) {
            return queriedName
        }
        val fallbackDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (_: Exception) {
            treeUri.lastPathSegment ?: treeUri.toString()
        }
        return fallbackDocId.substringAfterLast(':').ifBlank { fallbackDocId }
    }

    override fun ensureWritable() {
        val hasPersistedPermission = try {
            context.contentResolver.persistedUriPermissions.any { perm ->
                perm.uri == treeUri && perm.isReadPermission && perm.isWritePermission
            }
        } catch (_: Exception) {
            false
        }
        if (!hasPersistedPermission) {
            throw SecurityException("فُقدت صلاحية الوصول لمجلد النسخ الاحتياطي المختار؛ يرجى اختيار مجلد جديد")
        }

        val rootDocUri = try {
            getRootDocumentUri()
        } catch (e: Exception) {
            throw IllegalStateException("رابط المجلد المختار غير صالح؛ يرجى اختيار مجلد جديد", e)
        }

        val folderExists = try {
            context.contentResolver.query(
                rootDocUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME
                ),
                null,
                null,
                null
            )?.use { cursor ->
                cursor.moveToFirst()
            } ?: false
        } catch (e: SecurityException) {
            throw SecurityException("فُقدت صلاحية الوصول لمجلد النسخ الاحتياطي المختار؛ يرجى اختيار مجلد جديد", e)
        } catch (e: Exception) {
            throw IOException("تعذر الوصول إلى المجلد المختار: ${e.message}", e)
        }

        if (!folderExists) {
            throw IOException("لم يعد المجلد المختار موجودًا؛ يرجى اختيار مجلد جديد")
        }
    }

    override fun getAvailableFreeBytes(): Long = Long.MAX_VALUE

    override fun listFiles(): List<BackupFileMeta> {
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
        val results = mutableListOf<BackupFileMeta>()
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)

            while (cursor.moveToNext()) {
                val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "" else ""
                val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) ?: "" else ""
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                val lastMod = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                results.add(
                    BackupFileMeta(
                        idOrPath = docUri.toString(),
                        name = name,
                        sizeBytes = size,
                        lastModified = lastMod
                    )
                )
            }
        }
        return results
    }

    override fun writeAndVerify(
        fileName: String,
        mimeType: String,
        payloadBytes: ByteArray,
        verifyPayload: (ByteArray) -> Boolean
    ): WrittenBackupDescriptor {
        ensureWritable()
        val rootDocUri = getRootDocumentUri()
        val createdDocUri = try {
            DocumentsContract.createDocument(
                context.contentResolver,
                rootDocUri,
                mimeType,
                fileName
            )
        } catch (e: SecurityException) {
            throw SecurityException("فُقدت صلاحية الكتابة في المجلد المختار؛ يرجى اختيار مجلد جديد", e)
        } catch (e: Exception) {
            throw IOException("تعذر إنشاء ملف النسخة الاحتياطية في المجلد المختار: ${e.message}", e)
        } ?: throw IOException("تعذر إنشاء ملف النسخة الاحتياطية في المجلد المختار")

        try {
            val outStream = context.contentResolver.openOutputStream(createdDocUri)
                ?: throw IOException("تعذر فتح مجرى الكتابة لملف النسخة الاحتياطية في المجلد المختار")
            outStream.use { os ->
                os.write(payloadBytes)
                os.flush()
            }
        } catch (e: Exception) {
            safeDeleteDocument(createdDocUri)
            val msg = e.message ?: ""
            if (msg.contains("ENOSPC", ignoreCase = true) || msg.contains("No space", ignoreCase = true)) {
                throw IOException("مساحة التخزين ممتلئة في الوجهة المختارة؛ تعذر حفظ النسخة الاحتياطية", e)
            }
            throw IOException("حدث خطأ أثناء كتابة النسخة الاحتياطية في المجلد المختار: ${e.message}", e)
        }

        val writtenBytes = try {
            context.contentResolver.openInputStream(createdDocUri)?.use { it.readBytes() }
                ?: throw IOException("تعذر إعادة قراءة الملف المكتوب من المجلد المختار للتحقق منه")
        } catch (e: Exception) {
            safeDeleteDocument(createdDocUri)
            throw IOException("تعذر إعادة قراءة النسخة الاحتياطية من المجلد المختار للتحقق من سلامتها: ${e.message}", e)
        }

        if (!verifyPayload(writtenBytes)) {
            safeDeleteDocument(createdDocUri)
            throw IllegalStateException("فشل التحقق من سلامة ملف النسخة الاحتياطية بعد كتابته؛ تم حذف الملف غير السليم والاحتفاظ بالنسخ القديمة")
        }

        val actualDisplayName = queryDocumentDisplayName(createdDocUri)?.takeIf { it.isNotBlank() } ?: fileName

        return WrittenBackupDescriptor(
            idOrPath = createdDocUri.toString(),
            fileName = actualDisplayName,
            locationDisplayName = getLocationDisplayName(),
            sizeBytes = writtenBytes.size.toLong()
        )
    }

    private fun queryDocumentDisplayName(docUri: Uri): String? {
        return try {
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    override fun pruneOldBackups(
        retentionCount: Int,
        hasValidHeader: (ByteArray) -> Boolean
    ): Int {
        val keepCount = retentionCount.coerceIn(
            AutoBackupManager.MIN_RETENTION_COUNT,
            AutoBackupManager.MAX_RETENTION_COUNT
        )
        val candidates = listFiles().filter { meta ->
            meta.name.startsWith(AutoBackupManager.AUTO_BACKUP_PREFIX) &&
                !meta.name.endsWith(".tmp") &&
                hasDocumentValidHeader(Uri.parse(meta.idOrPath), hasValidHeader)
        }.sortedByDescending { it.name }

        if (candidates.size <= keepCount) return 0
        var deleted = 0
        // Delete oldest first, never touching any unrelated file
        candidates.drop(keepCount).reversed().forEach { oldMeta ->
            if (safeDeleteDocument(Uri.parse(oldMeta.idOrPath))) {
                deleted++
            }
        }
        return deleted
    }

    override fun writeFileAndVerify(
        fileName: String,
        mimeType: String,
        sourceFile: File,
        verifyFile: (File) -> Boolean
    ): WrittenBackupDescriptor {
        ensureWritable()
        val rootDocUri = getRootDocumentUri()
        val createdDocUri = try {
            DocumentsContract.createDocument(
                context.contentResolver,
                rootDocUri,
                mimeType,
                fileName
            )
        } catch (e: SecurityException) {
            throw SecurityException("فُقدت صلاحية الكتابة في المجلد المختار؛ يرجى اختيار مجلد جديد", e)
        } catch (e: Exception) {
            throw IOException("تعذر إنشاء ملف النسخة الاحتياطية في المجلد المختار: ${e.message}", e)
        } ?: throw IOException("تعذر إنشاء ملف النسخة الاحتياطية في المجلد المختار")

        try {
            val outStream = context.contentResolver.openOutputStream(createdDocUri)
                ?: throw IOException("تعذر فتح مجرى الكتابة لملف النسخة الاحتياطية في المجلد المختار")
            sourceFile.inputStream().buffered(64 * 1024).use { input ->
                outStream.use { os ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        os.write(buf, 0, n)
                    }
                    os.flush()
                }
            }
        } catch (e: Exception) {
            safeDeleteDocument(createdDocUri)
            val msg = e.message ?: ""
            if (msg.contains("ENOSPC", ignoreCase = true) || msg.contains("No space", ignoreCase = true)) {
                throw IOException("مساحة التخزين ممتلئة في الوجهة المختارة؛ تعذر حفظ النسخة الاحتياطية", e)
            }
            throw IOException("حدث خطأ أثناء كتابة النسخة الاحتياطية في المجلد المختار: ${e.message}", e)
        }

        val verifyTemp = File(sourceFile.parentFile ?: context.cacheDir, "saf_verify_${System.nanoTime()}.tmp")
        val writtenSize: Long
        val ok = try {
            val inStream = context.contentResolver.openInputStream(createdDocUri)
                ?: throw IOException("تعذر إعادة قراءة الملف المكتوب من المجلد المختار للتحقق منه")
            inStream.use { input ->
                FileOutputStream(verifyTemp).use { fos ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        fos.write(buf, 0, n)
                        total += n
                    }
                    fos.flush()
                    writtenSize = total
                }
            }
            verifyFile(verifyTemp)
        } catch (e: Exception) {
            safeDeleteDocument(createdDocUri)
            throw IOException("تعذر إعادة قراءة النسخة الاحتياطية من المجلد المختار للتحقق من سلامتها: ${e.message}", e)
        } finally {
            verifyTemp.delete()
        }

        if (!ok) {
            safeDeleteDocument(createdDocUri)
            throw IllegalStateException("فشل التحقق من سلامة ملف النسخة الاحتياطية بعد كتابته؛ تم حذف الملف غير السليم والاحتفاظ بالنسخ القديمة")
        }

        val actualDisplayName = queryDocumentDisplayName(createdDocUri)?.takeIf { it.isNotBlank() } ?: fileName

        return WrittenBackupDescriptor(
            idOrPath = createdDocUri.toString(),
            fileName = actualDisplayName,
            locationDisplayName = getLocationDisplayName(),
            sizeBytes = writtenSize
        )
    }

    override fun readLatestBackupFile(): Pair<BackupFileMeta, ByteArray>? {
        ensureWritable()
        val latestMeta = listFiles().filter { meta ->
            meta.name.startsWith(AutoBackupManager.AUTO_BACKUP_PREFIX) &&
                !meta.name.endsWith(".tmp")
        }.maxByOrNull { it.name } ?: return null

        val docUri = Uri.parse(latestMeta.idOrPath)
        val bytes = context.contentResolver.openInputStream(docUri)?.use { it.readBytes() }
            ?: throw IOException("تعذر قراءة ملف النسخة الاحتياطية الأخيرة (${latestMeta.name})")
        val updatedMeta = latestMeta.copy(sizeBytes = bytes.size.toLong())
        return updatedMeta to bytes
    }

    override fun resolveLatestBackupFile(tempDir: File): ResolvedBackupFile? {
        ensureWritable()
        val latestMeta = listFiles().filter { meta ->
            meta.name.startsWith(AutoBackupManager.AUTO_BACKUP_PREFIX) &&
                !meta.name.endsWith(".tmp")
        }.maxByOrNull { it.name } ?: return null

        if (!tempDir.exists()) tempDir.mkdirs()
        val docUri = Uri.parse(latestMeta.idOrPath)
        val tmpFile = File(tempDir, "saf_latest_${System.nanoTime()}_${latestMeta.name}")
        try {
            val inStream = context.contentResolver.openInputStream(docUri)
                ?: throw IOException("تعذر قراءة ملف النسخة الاحتياطية الأخيرة (${latestMeta.name})")
            var total = 0L
            inStream.use { input ->
                FileOutputStream(tmpFile).use { fos ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        fos.write(buf, 0, n)
                        total += n
                    }
                    fos.flush()
                }
            }
            return ResolvedBackupFile(
                meta = latestMeta.copy(sizeBytes = total),
                file = tmpFile,
                deleteAfterUse = true
            )
        } catch (e: Exception) {
            tmpFile.delete()
            throw e
        }
    }

    private fun hasDocumentValidHeader(docUri: Uri, hasValidHeader: (ByteArray) -> Boolean): Boolean {
        return try {
            val header = ByteArray(16)
            val read = context.contentResolver.openInputStream(docUri)?.use { it.read(header) } ?: -1
            if (read < 2) return false
            hasValidHeader(header.copyOf(read))
        } catch (_: Exception) {
            false
        }
    }

    private fun safeDeleteDocument(docUri: Uri): Boolean {
        return try {
            DocumentsContract.deleteDocument(context.contentResolver, docUri)
        } catch (_: Exception) {
            false
        }
    }
}

data class AutoBackupState(
    val enabled: Boolean = false,
    val interval: AutoBackupInterval = AutoBackupInterval.DAY_1,
    val retentionCount: Int = AutoBackupManager.DEFAULT_RETENTION_COUNT,
    val safTreeUri: String? = null,
    val encryptionEnabled: Boolean = false,
    val lastSuccessTime: Long = 0L,
    val lastSuccessFileName: String = "",
    val lastSuccessLocation: String = "",
    val lastSuccessSizeBytes: Long = 0L,
    val lastSuccessSummaryText: String = "",
    val lastFailureTime: Long = 0L,
    val lastFailureReason: String? = null,
    val hasFolderError: Boolean = false,
    val consecutiveFailures: Int = 0,
    val notificationPermissionPrompted: Boolean = false,
    val notificationPermissionDenied: Boolean = false,
    val isRunning: Boolean = false
)

data class AutoBackupRunResult(
    val success: Boolean,
    val message: String,
    val filePathOrUri: String? = null,
    val retryLater: Boolean = false,
    val fileName: String? = null,
    val locationDisplayName: String? = null,
    val sizeBytes: Long = 0L,
    val backupTimeMillis: Long = 0L,
    val recordSummary: BackupRecordSummary? = null
)

interface BackupKeyWrapper {
    fun wrapKey(rawKey: ByteArray): Pair<ByteArray, ByteArray>
    fun unwrapKey(wrappedKey: ByteArray, iv: ByteArray): ByteArray
    fun clearKey()
}

class AndroidKeystoreBackupKeyWrapper(
    private val keyAlias: String = "matgari_autobackup_wrap_key"
) : BackupKeyWrapper {

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existingKey = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existingKey != null) return existingKey

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    override fun wrapKey(rawKey: ByteArray): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val wrapped = cipher.doFinal(rawKey)
        return Pair(wrapped, cipher.iv)
    }

    override fun unwrapKey(wrappedKey: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(wrappedKey)
    }

    override fun clearKey() {
        try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (keyStore.containsAlias(keyAlias)) {
                keyStore.deleteEntry(keyAlias)
            }
        } catch (_: Exception) {
        }
    }
}

class AutoBackupManager(
    private val context: Context,
    private val db: AppDatabase,
    private val keyWrapper: BackupKeyWrapper = AndroidKeystoreBackupKeyWrapper(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    var customDestinationProvider: ((AutoBackupState) -> BackupDestination)? = null,
    deferInitialPrefsLoad: Boolean = false
) {
    companion object {
        const val PREFS_NAME = "matgari_backup_prefs"
        const val KEY_AUTO_ENABLED = "auto_backup_enabled"
        const val KEY_INTERVAL_ID = "auto_backup_interval_id"
        const val KEY_RETENTION_COUNT = "auto_backup_retention_count"
        const val KEY_SAF_TREE_URI = "auto_backup_saf_tree_uri"
        const val KEY_ENCRYPTION_ENABLED = "backup_encryption_enabled"
        const val KEY_WRAPPED_DERIVED_KEY = "backup_wrapped_derived_key"
        const val KEY_WRAPPED_KEY_IV = "backup_wrapped_key_iv"
        const val KEY_DERIVED_KEY_SALT = "backup_derived_key_salt"
        const val KEY_DERIVED_KEY_ITERATIONS = "backup_derived_key_iterations"
        const val KEY_LAST_SUCCESS_TIME = "auto_backup_last_success_time"
        const val KEY_LAST_SUCCESS_FILE = "auto_backup_last_file_name"
        const val KEY_LAST_SUCCESS_LOCATION = "auto_backup_last_location"
        const val KEY_LAST_SUCCESS_SIZE = "auto_backup_last_size_bytes"
        const val KEY_LAST_SUCCESS_SUMMARY = "auto_backup_last_summary_text"
        const val KEY_LAST_FAILURE_TIME = "auto_backup_last_failure_time"
        const val KEY_LAST_FAILURE_REASON = "auto_backup_last_failure_reason"
        const val KEY_HAS_FOLDER_ERROR = "auto_backup_has_folder_error"
        const val KEY_CONSECUTIVE_FAILURES = "auto_backup_consecutive_failures"
        const val KEY_NOTIF_PERM_PROMPTED = "auto_backup_notif_perm_prompted"
        const val KEY_NOTIF_PERM_DENIED = "auto_backup_notif_perm_denied"

        const val DEFAULT_RETENTION_COUNT = 10
        const val MIN_RETENTION_COUNT = 3
        const val MAX_RETENTION_COUNT = 30
        const val MIN_FREE_SPACE_BYTES = 2L * 1024L * 1024L // 2 MB minimum safety margin
        const val AUTO_BACKUP_PREFIX = "matgari_autobackup_"
        const val NOTIFICATION_CHANNEL_ID = "matgari_autobackup_alerts"
        const val NOTIFICATION_CHANNEL_NAME_AR = "تنبيهات النسخ الاحتياطي التلقائي"
        const val NOTIFICATION_ID_FAILURE = 4901
        const val SYNC_STALE_BACKUP_MIN_MILLIS = 7L * 24L * 60L * 60L * 1000L // 7 days minimum threshold when sync is active
        const val EXTRA_OPEN_SCREEN = "extra_open_screen"
        const val EXTRA_OPEN_SCREEN_BACKUP = "BACKUP"

        const val ENCRYPTION_WARNING_AR = "إذا نسيت كلمة مرور النسخ فلن تستطيع استعادتها أبدًا"
        const val APPROXIMATE_TIMING_NOTE_AR = "ملاحظة: التوقيت تقريبي وقد يتأخر قليلًا حسب حالة البطارية ونظام التشغيل، ويتم التعويض تلقائيًا عند فتح التطبيق."
        const val FALLBACK_FOLDER_WARNING_AR = "هذه النسخ تُحذف إذا حذفت التطبيق، اختر مجلدًا خارجيًا"
        const val NOTIFICATION_DISABLED_WARNING_AR = "الإشعارات معطلة؛ لن تُنبَّه عند فشل النسخ"
        const val NOTIFICATION_RATIONALE_TEXT_AR = "يحتاج التطبيق إلى إذن الإشعارات لتنبيهك في حال تعذر إتمام النسخ الاحتياطي التلقائي في الخلفية."

        const val AUTO_BACKUP_WORK_NAME = "matgari_periodic_auto_backup"
        const val AUTO_BACKUP_WORK_TAG = "matgari_auto_backup_tag"

        const val INTERVAL_8H = "8h"
        const val INTERVAL_12H = "12h"
        const val INTERVAL_1D = "1d"
        const val INTERVAL_1W = "1w"
        const val INTERVAL_1M = "1m"

        fun formatFileSizeAr(bytes: Long): String {
            if (bytes < 1024L) return "$bytes بايت"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return String.format(Locale.US, "%.1f ك.ب", kb)
            val mb = kb / 1024.0
            return String.format(Locale.US, "%.2f م.ب", mb)
        }

        fun takePersistableSafPermission(context: Context, treeUri: Uri): Boolean {
            return try {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(treeUri, flags)
                context.contentResolver.persistedUriPermissions.any {
                    it.uri == treeUri && it.isReadPermission && it.isWritePermission
                }
            } catch (_: Exception) {
                false
            }
        }

        fun createNotificationSettingsIntent(context: Context): Intent {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        }
    }

    private val prefs: SharedPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var periodicJob: Job? = null

    private val _state = MutableStateFlow(
        if (deferInitialPrefsLoad) AutoBackupState() else loadStateFromPrefs()
    )
    val state: StateFlow<AutoBackupState> = _state.asStateFlow()

    fun reloadFromPrefs() {
        _state.value = loadStateFromPrefs().copy(isRunning = _state.value.isRunning)
    }

    var minFreeSpaceOverrideForTest: Long? = null

    private fun loadStateFromPrefs(): AutoBackupState {
        val retention = prefs.getInt(KEY_RETENTION_COUNT, DEFAULT_RETENTION_COUNT)
            .coerceIn(MIN_RETENTION_COUNT, MAX_RETENTION_COUNT)
        val hasWrappedKey = !prefs.getString(KEY_WRAPPED_DERIVED_KEY, null).isNullOrBlank()
        val encEnabled = prefs.getBoolean(KEY_ENCRYPTION_ENABLED, false) && hasWrappedKey
        return AutoBackupState(
            enabled = prefs.getBoolean(KEY_AUTO_ENABLED, false),
            interval = AutoBackupInterval.fromId(prefs.getString(KEY_INTERVAL_ID, AutoBackupInterval.DAY_1.id)),
            retentionCount = retention,
            safTreeUri = prefs.getString(KEY_SAF_TREE_URI, null),
            encryptionEnabled = encEnabled,
            lastSuccessTime = prefs.getLong(KEY_LAST_SUCCESS_TIME, 0L),
            lastSuccessFileName = prefs.getString(KEY_LAST_SUCCESS_FILE, "") ?: "",
            lastSuccessLocation = prefs.getString(KEY_LAST_SUCCESS_LOCATION, "") ?: "",
            lastSuccessSizeBytes = prefs.getLong(KEY_LAST_SUCCESS_SIZE, 0L),
            lastSuccessSummaryText = prefs.getString(KEY_LAST_SUCCESS_SUMMARY, "") ?: "",
            lastFailureTime = prefs.getLong(KEY_LAST_FAILURE_TIME, 0L),
            lastFailureReason = prefs.getString(KEY_LAST_FAILURE_REASON, null),
            hasFolderError = prefs.getBoolean(KEY_HAS_FOLDER_ERROR, false),
            consecutiveFailures = prefs.getInt(KEY_CONSECUTIVE_FAILURES, 0),
            notificationPermissionPrompted = prefs.getBoolean(KEY_NOTIF_PERM_PROMPTED, false),
            notificationPermissionDenied = prefs.getBoolean(KEY_NOTIF_PERM_DENIED, false),
            isRunning = false
        )
    }

    private fun refreshState(isRunning: Boolean = _state.value.isRunning) {
        _state.value = loadStateFromPrefs().copy(isRunning = isRunning)
    }

    fun currentTimeMillis(): Long = clock()

    fun isLastBackupStale(currentState: AutoBackupState = _state.value): Boolean {
        if (currentState.lastSuccessTime <= 0L) return false
        val elapsedMillis = clock() - currentState.lastSuccessTime
        return elapsedMillis > (currentState.interval.millis * 2L)
    }

    fun getStaleBackupBannerText(currentState: AutoBackupState = _state.value): String? {
        if (!isLastBackupStale(currentState)) return null
        val elapsedMillis = (clock() - currentState.lastSuccessTime).coerceAtLeast(0L)
        val days = (elapsedMillis / (24L * 60L * 60L * 1000L)).coerceAtLeast(1L)
        return "تنبيه: آخر نسخة ناجحة منذ $days أيام (تجاوزت ضعف الفترة المختارة)"
    }

    fun getAutoBackupDisabledWarningText(currentState: AutoBackupState = _state.value): String? {
        if (currentState.enabled) return null
        return "تنبيه للمدير: النسخ الاحتياطي التلقائي مقفول حالياً. يُنصح بتفعيله لحماية بيانات المتجر."
    }

    /**
     * Returns true when Cloud Sync is active and no verified local backup has succeeded within
     * max(7 days, 2 * selected auto-backup interval), unless the user dismissed the banner within
     * the current period. Disappears immediately after any successful local backup.
     */
    fun isBackupStaleForSync(
        isSyncActive: Boolean,
        currentState: AutoBackupState = _state.value,
        dismissedAtMillis: Long = 0L
    ): Boolean {
        if (!isSyncActive) return false
        val now = clock()
        val thresholdMillis = maxOf(SYNC_STALE_BACKUP_MIN_MILLIS, currentState.interval.millis * 2L)
        val isStale = if (currentState.lastSuccessTime <= 0L) {
            true
        } else {
            (now - currentState.lastSuccessTime) >= thresholdMillis
        }
        if (!isStale) return false
        if (dismissedAtMillis > 0L && (now - dismissedAtMillis) < thresholdMillis) {
            return false
        }
        return true
    }

    fun getSyncStaleBackupWarningText(
        isSyncActive: Boolean,
        currentState: AutoBackupState = _state.value,
        dismissedAtMillis: Long = 0L
    ): String? {
        if (!isBackupStaleForSync(isSyncActive, currentState, dismissedAtMillis)) return null
        return if (currentState.lastSuccessTime <= 0L) {
            "المزامنة مفعّلة ولم يتم حفظ أي نسخة احتياطية محلية بعد. المزامنة ليست نسخة احتياطية — احفظ نسخة الآن لحماية بياناتك."
        } else {
            val days = ((clock() - currentState.lastSuccessTime) / (24L * 60L * 60L * 1000L)).coerceAtLeast(1L)
            "المزامنة مفعّلة وآخر نسخة احتياطية محلية كانت منذ $days يوم. يُنصح بأخذ نسخة احتياطية الآن."
        }
    }

    fun isNotificationPermissionGranted(): Boolean {
        val runtimePermOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val nmEnabled = try {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        } catch (_: Exception) {
            true
        }
        return runtimePermOk && nmEnabled
    }

    fun hasPromptedNotificationPermission(): Boolean =
        prefs.getBoolean(KEY_NOTIF_PERM_PROMPTED, false)

    fun isNotificationPermissionDenied(): Boolean =
        prefs.getBoolean(KEY_NOTIF_PERM_DENIED, false)

    fun markNotificationPermissionPrompted(granted: Boolean) {
        prefs.edit()
            .putBoolean(KEY_NOTIF_PERM_PROMPTED, true)
            .putBoolean(KEY_NOTIF_PERM_DENIED, !granted)
            .apply()
        refreshState()
    }

    fun ensureBackupNotificationChannel(
        nm: NotificationManager? = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                NOTIFICATION_CHANNEL_NAME_AR,
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "إشعارات حالة وفشل النسخ الاحتياطي التلقائي لبيانات المتجر"
            }
            nm.createNotificationChannel(channel)
        }
    }

    fun getDefaultAutoBackupDir(): File {
        val extDir = try {
            context.getExternalFilesDir("auto_backups")
        } catch (_: Exception) {
            null
        }
        val dir = extDir ?: File(context.filesDir, "auto_backups")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun getInternalAutoBackupDir(): File = getDefaultAutoBackupDir()
    fun isEncryptionEnabled(): Boolean = _state.value.encryptionEnabled
    fun isAutoBackupEnabled(): Boolean = _state.value.enabled
    fun getIntervalCode(): String = _state.value.interval.id
    fun getRetentionCount(): Int = _state.value.retentionCount
    fun getSafTreeUri(): String? = _state.value.safTreeUri
    fun getLastSuccessTime(): Long = _state.value.lastSuccessTime
    fun getLastSuccessFile(): String = _state.value.lastSuccessFileName
    fun getLastSuccessLocation(): String = _state.value.lastSuccessLocation
    fun getLastSuccessSizeBytes(): Long = _state.value.lastSuccessSizeBytes
    fun getLastSuccessSummaryText(): String = _state.value.lastSuccessSummaryText
    fun getLastError(): String? = _state.value.lastFailureReason
    fun hasFolderError(): Boolean = _state.value.hasFolderError
    fun getConsecutiveFailures(): Int = _state.value.consecutiveFailures

    fun resolveDestination(currentState: AutoBackupState = loadStateFromPrefs()): BackupDestination {
        customDestinationProvider?.let { return it(currentState) }
        val safUriStr = currentState.safTreeUri
        return if (!safUriStr.isNullOrBlank()) {
            SafTreeDestination(context, Uri.parse(safUriStr))
        } else {
            LocalDirDestination(getDefaultAutoBackupDir())
        }
    }

    fun getSelectedDestinationDisplayName(currentState: AutoBackupState = loadStateFromPrefs()): String {
        return try {
            resolveDestination(currentState).getLocationDisplayName()
        } catch (_: Exception) {
            currentState.safTreeUri ?: "مجلد التطبيق الداخلي"
        }
    }

    fun getExpectedNextBackupTimeMillis(currentState: AutoBackupState = loadStateFromPrefs()): Long? {
        if (!currentState.enabled) return null
        val baseTime = if (currentState.lastSuccessTime > 0L) currentState.lastSuccessTime else clock()
        return baseTime + currentState.interval.millis
    }

    suspend fun executeAutoBackupNow(): Result<String> {
        val r = runAutoBackupNow()
        return if (r.success) Result.success(r.filePathOrUri ?: "") else Result.failure(IllegalStateException(r.message))
    }

    fun setAutoBackupEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_ENABLED, enabled).apply()
        refreshState()
        if (enabled) {
            startScheduleAndCatchUp()
        } else {
            periodicJob?.cancel()
            periodicJob = null
            cancelPeriodicAutoBackup()
        }
    }

    fun setInterval(interval: AutoBackupInterval) {
        prefs.edit().putString(KEY_INTERVAL_ID, interval.id).apply()
        refreshState()
        if (_state.value.enabled) {
            schedulePeriodicAutoBackup(interval)
            if (isCatchUpDue(_state.value)) {
                periodicJob?.cancel()
                periodicJob = scope.launch {
                    if (!BackupHelper.backupMutex.isLocked) {
                        runAutoBackupNow()
                    }
                }
            }
        }
    }

    fun setRetentionCount(count: Int) {
        val clamped = count.coerceIn(MIN_RETENTION_COUNT, MAX_RETENTION_COUNT)
        prefs.edit().putInt(KEY_RETENTION_COUNT, clamped).apply()
        refreshState()
    }

    fun setSafTreeUri(uriString: String?) {
        val editor = prefs.edit()
        if (uriString.isNullOrBlank()) {
            editor.remove(KEY_SAF_TREE_URI)
            editor.putBoolean(KEY_HAS_FOLDER_ERROR, false)
        } else {
            editor.putString(KEY_SAF_TREE_URI, uriString)
            editor.putBoolean(KEY_HAS_FOLDER_ERROR, false)
            editor.remove(KEY_LAST_FAILURE_REASON)
        }
        editor.apply()
        refreshState()
        if (_state.value.enabled) {
            schedulePeriodicAutoBackup(_state.value.interval)
        }
    }

    /**
     * Enables backup encryption by deriving the AES-256 key via PBKDF2WithHmacSHA256 (310,000 iterations)
     * and storing ONLY the Keystore-wrapped derived key (never the plaintext password).
     */
    fun enableBackupEncryption(password: String): Result<Unit> {
        if (!SecurityUtils.isValidBackupPassword(password)) {
            return Result.failure(
                IllegalArgumentException("كلمة مرور النسخة الاحتياطية يجب ألا تقل عن ${SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH} أحرف")
            )
        }
        return try {
            val salt = SecurityUtils.generateBackupSaltBytes()
            val iterations = SecurityUtils.BACKUP_PBKDF2_ITERATIONS
            val derivedKey = SecurityUtils.deriveBackupKeyBytes(password, salt, iterations)
            val (wrappedKey, iv) = keyWrapper.wrapKey(derivedKey)
            derivedKey.fill(0)

            prefs.edit()
                .putBoolean(KEY_ENCRYPTION_ENABLED, true)
                .putString(KEY_WRAPPED_DERIVED_KEY, Base64.encodeToString(wrappedKey, Base64.NO_WRAP))
                .putString(KEY_WRAPPED_KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                .putString(KEY_DERIVED_KEY_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
                .putInt(KEY_DERIVED_KEY_ITERATIONS, iterations)
                .apply()
            refreshState()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(IllegalStateException("تعذر تفعيل تشفير النسخ الاحتياطي: ${e.message}"))
        }
    }

    fun disableBackupEncryption() {
        keyWrapper.clearKey()
        prefs.edit()
            .putBoolean(KEY_ENCRYPTION_ENABLED, false)
            .remove(KEY_WRAPPED_DERIVED_KEY)
            .remove(KEY_WRAPPED_KEY_IV)
            .remove(KEY_DERIVED_KEY_SALT)
            .remove(KEY_DERIVED_KEY_ITERATIONS)
            .apply()
        refreshState()
    }

    /**
     * Verifies whether the provided password matches the currently configured backup encryption key.
     */
    fun verifyConfiguredBackupPassword(password: String): Boolean {
        val saltB64 = prefs.getString(KEY_DERIVED_KEY_SALT, null) ?: return false
        val wrappedB64 = prefs.getString(KEY_WRAPPED_DERIVED_KEY, null) ?: return false
        val ivB64 = prefs.getString(KEY_WRAPPED_KEY_IV, null) ?: return false
        val iterations = prefs.getInt(KEY_DERIVED_KEY_ITERATIONS, SecurityUtils.BACKUP_PBKDF2_ITERATIONS)
        return try {
            val salt = Base64.decode(saltB64, Base64.NO_WRAP)
            val wrapped = Base64.decode(wrappedB64, Base64.NO_WRAP)
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val storedKey = keyWrapper.unwrapKey(wrapped, iv)
            val candidateKey = SecurityUtils.deriveBackupKeyBytes(password, salt, iterations)
            val match = java.security.MessageDigest.isEqual(storedKey, candidateKey)
            storedKey.fill(0)
            candidateKey.fill(0)
            match
        } catch (_: Exception) {
            false
        }
    }

    private fun getWorkManagerOrNull(): WorkManager? {
        return try {
            WorkManager.getInstance(context)
        } catch (_: Exception) {
            null
        }
    }

    fun schedulePeriodicAutoBackup(interval: AutoBackupInterval = loadStateFromPrefs().interval) {
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
            .build()

        val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(
            interval.millis,
            TimeUnit.MILLISECONDS
        )
            .setConstraints(constraints)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                WorkRequest.MIN_BACKOFF_MILLIS,
                TimeUnit.MILLISECONDS
            )
            .addTag(AUTO_BACKUP_WORK_TAG)
            .build()

        getWorkManagerOrNull()?.enqueueUniquePeriodicWork(
            AUTO_BACKUP_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun cancelPeriodicAutoBackup() {
        getWorkManagerOrNull()?.cancelUniqueWork(AUTO_BACKUP_WORK_NAME)
    }

    /**
     * Enqueues/updates the WorkManager PeriodicWorkRequest and executes a catch-up backup on app launch
     * if elapsed > 1x configured interval or if no backup has ever succeeded.
     */
    fun startScheduleAndCatchUp() {
        periodicJob?.cancel()
        val current = loadStateFromPrefs()
        if (!current.enabled) {
            cancelPeriodicAutoBackup()
            return
        }

        val destination = resolveDestination(current)
        if (destination.isExternalSaf) {
            try {
                destination.ensureWritable()
            } catch (e: Exception) {
                val reason = e.message ?: "تعذر الوصول لمجلد النسخ الاحتياطي المختار أو فُقدت صلاحية الكتابة؛ تم إيقاف الجدولة بعد إشعارك، يرجى اختيار مجلد جديد"
                stopScheduleWithExplicitNotice(reason)
                return
            }
        }

        schedulePeriodicAutoBackup(current.interval)

        if (isCatchUpDue(current)) {
            periodicJob = scope.launch {
                if (!BackupHelper.backupMutex.isLocked) {
                    runAutoBackupNow(failFastIfMutexLocked = true)
                }
            }
        }
    }

    fun isCatchUpDue(currentState: AutoBackupState = loadStateFromPrefs()): Boolean {
        if (!currentState.enabled) return false
        val lastSuccess = currentState.lastSuccessTime
        if (lastSuccess <= 0L) return true
        val elapsed = clock() - lastSuccess
        return elapsed > currentState.interval.millis
    }

    /**
     * Executes a single atomic, verified auto-backup run immediately into the configured [BackupDestination]
     * ([SafTreeDestination] when safTreeUri is set, otherwise [LocalDirDestination]).
     * Never writes to a fallback location behind the user's back when [SafTreeDestination] fails.
     */
    suspend fun runAutoBackupNow(failFastIfMutexLocked: Boolean = false): AutoBackupRunResult = withContext(Dispatchers.IO) {
        if (failFastIfMutexLocked && BackupHelper.backupMutex.isLocked) {
            return@withContext AutoBackupRunResult(
                success = false,
                message = "تجرى حاليًا عملية استعادة أو مسح بيانات؛ سيتم إعادة المحاولة لاحقًا",
                retryLater = true
            )
        }
        refreshState(isRunning = true)
        try {
            val currentState = loadStateFromPrefs()
            val destination = resolveDestination(currentState)

            // 1. Verify destination accessibility & permission BEFORE exporting or writing
            try {
                destination.ensureWritable()
            } catch (e: SecurityException) {
                val reason = e.message ?: "فُقدت صلاحية الوصول لمجلد النسخ الاحتياطي المختار؛ يرجى اختيار مجلد جديد"
                if (destination.isExternalSaf) {
                    stopScheduleWithExplicitNotice(reason)
                } else {
                    recordFailure(reason, isFolderError = true)
                }
                return@withContext AutoBackupRunResult(success = false, message = reason)
            } catch (e: Exception) {
                val reason = e.message ?: "لم يعد المجلد المختار موجودًا أو تعذر الوصول إليه؛ يرجى اختيار مجلد جديد"
                if (destination.isExternalSaf) {
                    stopScheduleWithExplicitNotice(reason)
                } else {
                    recordFailure(reason, isFolderError = true)
                }
                return@withContext AutoBackupRunResult(success = false, message = reason)
            }

            if (failFastIfMutexLocked && BackupHelper.backupMutex.isLocked) {
                return@withContext AutoBackupRunResult(
                    success = false,
                    message = "تجرى حاليًا عملية استعادة أو مسح بيانات؛ سيتم إعادة المحاولة لاحقًا",
                    retryLater = true
                )
            }

            // 2. Prepare encryption key if enabled (Chunked AEAD v2)
            var derivedKeyForVerification: ByteArray? = null
            var saltForEncryption: ByteArray? = null
            var iterationsForEncryption = SecurityUtils.BACKUP_PBKDF2_ITERATIONS
            if (currentState.encryptionEnabled) {
                val wrappedB64 = prefs.getString(KEY_WRAPPED_DERIVED_KEY, null)
                val ivB64 = prefs.getString(KEY_WRAPPED_KEY_IV, null)
                val saltB64 = prefs.getString(KEY_DERIVED_KEY_SALT, null)
                iterationsForEncryption = prefs.getInt(KEY_DERIVED_KEY_ITERATIONS, SecurityUtils.BACKUP_PBKDF2_ITERATIONS)
                if (wrappedB64.isNullOrBlank() || ivB64.isNullOrBlank() || saltB64.isNullOrBlank()) {
                    val reason = "مفتاح تشفير النسخ التلقائي غير متوفر؛ يرجى إعادة إدخال كلمة مرور التشفير"
                    recordFailure(reason, isFolderError = false)
                    return@withContext AutoBackupRunResult(success = false, message = reason)
                }
                val wrapped = Base64.decode(wrappedB64, Base64.NO_WRAP)
                val iv = Base64.decode(ivB64, Base64.NO_WRAP)
                saltForEncryption = Base64.decode(saltB64, Base64.NO_WRAP)
                derivedKeyForVerification = keyWrapper.unwrapKey(wrapped, iv)
            }

            val stagingDir = File(context.cacheDir, "autobackup_staging").apply { mkdirs() }
            val nowMillis = clock()
            val timestampStr = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(nowMillis))
            val extension = if (currentState.encryptionEnabled) "mtgbkp" else "json.gz"
            val mimeType = if (currentState.encryptionEnabled) "application/octet-stream" else "application/gzip"
            val finalFileName = "${AUTO_BACKUP_PREFIX}${timestampStr}.$extension"
            val stagedFile = File(stagingDir, "stage_$finalFileName")

            try {
                val availableBytes = minFreeSpaceOverrideForTest ?: destination.getAvailableFreeBytes()
                if (availableBytes < MIN_FREE_SPACE_BYTES) {
                    val reason = "مساحة التخزين المتاحة غير كافية لإنشاء النسخة الاحتياطية بأمان"
                    recordFailure(reason, isFolderError = true)
                    return@withContext AutoBackupRunResult(success = false, message = reason)
                }

                // 3. Stream consistent DB snapshot directly to staged file (GZIP + optional Chunked AEAD v2) with SHA-256 verification
                val writeResult = BackupHelper.backupMutex.withLock {
                    BackupHelper.writeFullBackupToFile(
                        db = db,
                        outputFile = stagedFile,
                        derivedKey = derivedKeyForVerification,
                        salt = saltForEncryption,
                        iterations = iterationsForEncryption,
                        gzipOutput = true
                    )
                }
                val recordSummary = writeResult.recordSummary
                val expectedJsonSha256 = writeResult.jsonSha256

                val requiredBytes = maxOf(MIN_FREE_SPACE_BYTES, writeResult.sizeBytes * 2L)
                val availableAfterStage = minFreeSpaceOverrideForTest ?: destination.getAvailableFreeBytes()
                if (availableAfterStage < requiredBytes) {
                    val reason = "مساحة التخزين المتاحة غير كافية لإنشاء النسخة الاحتياطية بأمان"
                    recordFailure(reason, isFolderError = true)
                    return@withContext AutoBackupRunResult(success = false, message = reason)
                }

                // 4. Stream staged file to destination and verify on disk/SAF before promoting or pruning
                val writtenDescriptor = destination.writeFileAndVerify(
                    fileName = finalFileName,
                    mimeType = mimeType,
                    sourceFile = stagedFile,
                    verifyFile = { writtenFile ->
                        BackupHelper.verifyBackupFile(
                            file = writtenFile,
                            derivedKey = derivedKeyForVerification,
                            expectedJsonSha256 = expectedJsonSha256,
                            requireCoreTables = true
                        ).valid
                    }
                )

                // Prune old backups ONLY after verification of the newly written backup succeeds
                destination.pruneOldBackups(
                    retentionCount = currentState.retentionCount,
                    hasValidHeader = ::hasValidAutoBackupHeaderBytes
                )

                val summaryText = recordSummary.toArabicSummaryText()
                recordSuccess(
                    nowMillis = nowMillis,
                    fileName = writtenDescriptor.fileName,
                    locationDisplayName = writtenDescriptor.locationDisplayName,
                    sizeBytes = writtenDescriptor.sizeBytes,
                    summaryText = summaryText
                )

                val formattedTime = SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()).format(Date(nowMillis))
                val formattedSize = formatFileSizeAr(writtenDescriptor.sizeBytes)
                val detailedSuccessMessage =
                    "تم إنشاء النسخة الاحتياطية والتحقق من سلامتها بنجاح.\n" +
                        "المجلد: ${writtenDescriptor.locationDisplayName} | الملف: ${writtenDescriptor.fileName} | الحجم: $formattedSize | الوقت: $formattedTime\n" +
                        "السجلات المنسوخة: $summaryText"

                if (destination.isExternalSaf) {
                    val treeUri = (destination as? SafTreeDestination)?.treeUri
                    if (treeUri != null && isCloudUri(treeUri, context.packageName)) {
                        (context.applicationContext as? MatgariApp)?.googleDriveManager?.recordOffDeviceBackup(nowMillis)
                            ?: GoogleDriveManager.peekInstance()?.recordOffDeviceBackup(nowMillis)
                    }
                }

                if (ENABLE_DRIVE_API_LINKING) {
                    try {
                        DriveUploadWorker.schedule(context)
                    } catch (_: Exception) {}
                }

                AutoBackupRunResult(
                    success = true,
                    message = detailedSuccessMessage,
                    filePathOrUri = writtenDescriptor.idOrPath,
                    fileName = writtenDescriptor.fileName,
                    locationDisplayName = writtenDescriptor.locationDisplayName,
                    sizeBytes = writtenDescriptor.sizeBytes,
                    backupTimeMillis = nowMillis,
                    recordSummary = recordSummary
                )
            } finally {
                stagedFile.delete()
                File(stagedFile.parentFile, "${stagedFile.name}.tmp").delete()
                derivedKeyForVerification?.fill(0)
            }
        } catch (e: SecurityException) {
            val reason = e.message ?: "فُقدت صلاحية الوصول لمجلد النسخ الاحتياطي المختار؛ يرجى اختيار مجلد جديد"
            stopScheduleWithExplicitNotice(reason)
            AutoBackupRunResult(success = false, message = reason)
        } catch (e: IOException) {
            val reason = e.message ?: "حدث خطأ إدخال/إخراج (IOException) أثناء كتابة النسخة الاحتياطي في المجلد المختار"
            recordFailure(reason, isFolderError = true)
            AutoBackupRunResult(success = false, message = reason)
        } catch (e: Exception) {
            val reason = e.message ?: "فشل غير متوقع أثناء النسخ الاحتياطي التلقائي"
            recordFailure(reason, isFolderError = false)
            AutoBackupRunResult(success = false, message = reason)
        } finally {
            refreshState(isRunning = false)
        }
    }

    suspend fun readLatestBackupFilePair(): Pair<String, ByteArray>? = withContext(Dispatchers.IO) {
        try {
            val dest = resolveDestination(loadStateFromPrefs())
            val pair = dest.readLatestBackupFile() ?: return@withContext null
            Pair(pair.first.name, pair.second)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Resolves the latest backup file for streaming upload (e.g. [DriveUploadWorker]) without loading it into RAM.
     */
    suspend fun resolveLatestBackupFile(): ResolvedBackupFile? = withContext(Dispatchers.IO) {
        try {
            val dest = resolveDestination(loadStateFromPrefs())
            val stagingDir = File(context.cacheDir, "autobackup_staging").apply { mkdirs() }
            dest.resolveLatestBackupFile(stagingDir)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reads the latest backup file in the currently selected destination and verifies its integrity,
     * decryption (if encrypted), JSON structure, and record counts via constant-memory streaming.
     */
    suspend fun verifyLatestBackupInDestination(backupPassword: String? = null): BackupVerificationResult = withContext(Dispatchers.IO) {
        val currentState = loadStateFromPrefs()
        val destination = resolveDestination(currentState)
        val locationName = try {
            destination.getLocationDisplayName()
        } catch (_: Exception) {
            currentState.safTreeUri ?: "مجلد التطبيق الداخلي"
        }

        val stagingDir = File(context.cacheDir, "autobackup_staging").apply { mkdirs() }
        val resolved = try {
            destination.resolveLatestBackupFile(stagingDir)
        } catch (e: Exception) {
            val msg = "تعذر الوصول للوجهة المختارة ($locationName): ${e.message}"
            return@withContext BackupVerificationResult(
                valid = false,
                statusLabelAr = "تالف / غير متاح",
                locationDisplayName = locationName,
                message = msg
            )
        }

        if (resolved == null) {
            return@withContext BackupVerificationResult(
                valid = false,
                statusLabelAr = "غير موجود",
                locationDisplayName = locationName,
                message = "لا توجد أي نسخة احتياطية في الوجهة المختارة ($locationName)"
            )
        }

        val meta = resolved.meta
        val file = resolved.file
        var derivedKey: ByteArray? = null
        try {
            if (SecurityUtils.isEncryptedBackupFile(file) && backupPassword.isNullOrBlank()) {
                val wrappedB64 = prefs.getString(KEY_WRAPPED_DERIVED_KEY, null)
                val ivB64 = prefs.getString(KEY_WRAPPED_KEY_IV, null)
                if (!wrappedB64.isNullOrBlank() && !ivB64.isNullOrBlank()) {
                    derivedKey = keyWrapper.unwrapKey(
                        Base64.decode(wrappedB64, Base64.NO_WRAP),
                        Base64.decode(ivB64, Base64.NO_WRAP)
                    )
                }
            }

            val verification = BackupHelper.verifyBackupFile(
                file = file,
                backupPassword = backupPassword,
                derivedKey = derivedKey,
                expectedJsonSha256 = null,
                requireCoreTables = true
            )

            if (!verification.valid || verification.recordSummary == null) {
                return@withContext BackupVerificationResult(
                    valid = false,
                    statusLabelAr = "تالف",
                    fileName = meta.name,
                    locationDisplayName = locationName,
                    sizeBytes = meta.sizeBytes,
                    lastModified = meta.lastModified,
                    message = "النسخة الأخيرة تالفة أو تعذر فك تشفيرها (${meta.name}): ${verification.message.ifBlank { "بيانات غير صالحة" }}"
                )
            }

            val summary = verification.recordSummary
            BackupVerificationResult(
                valid = true,
                statusLabelAr = "سليم",
                fileName = meta.name,
                locationDisplayName = locationName,
                sizeBytes = meta.sizeBytes,
                lastModified = meta.lastModified,
                recordSummary = summary,
                message = "النسخة الأخيرة سليمة (${meta.name}) في ($locationName) | السجلات: ${summary.toArabicSummaryText()}"
            )
        } catch (e: Exception) {
            BackupVerificationResult(
                valid = false,
                statusLabelAr = "تالف",
                fileName = meta.name,
                locationDisplayName = locationName,
                sizeBytes = meta.sizeBytes,
                lastModified = meta.lastModified,
                message = "النسخة الأخيرة تالفة أو تعذر فك تشفيرها (${meta.name}): ${e.message ?: "بيانات غير صالحة"}"
            )
        } finally {
            derivedKey?.fill(0)
            if (resolved.deleteAfterUse) {
                runCatching { file.delete() }
            }
        }
    }

    fun verifyWrittenPayload(
        writtenBytes: ByteArray,
        derivedKey: ByteArray?,
        expectedJsonSha256: String
    ): Boolean {
        return BackupHelper.verifyBackupStream(
            input = java.io.ByteArrayInputStream(writtenBytes),
            backupPassword = null,
            derivedKey = derivedKey,
            expectedJsonSha256 = expectedJsonSha256,
            requireCoreTables = true
        ).valid
    }

    /**
     * Retains only the newest [retentionCount] auto-backup files that match our naming prefix AND valid header.
     * Never deletes unrelated files in the directory.
     */
    fun pruneOldBackupsInDir(dir: File, retentionCount: Int) {
        LocalDirDestination(dir).pruneOldBackups(retentionCount, ::hasValidAutoBackupHeaderBytes)
    }

    fun hasValidAutoBackupHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 4L) return false
        return try {
            val header = ByteArray(16)
            val read = file.inputStream().use { it.read(header) }
            if (read < 2) return false
            hasValidAutoBackupHeaderBytes(header.copyOf(read))
        } catch (_: Exception) {
            false
        }
    }

    fun hasValidAutoBackupHeaderBytes(slice: ByteArray): Boolean {
        if (slice.size < 2) return false
        return SecurityUtils.hasEncryptedBackupHeaderPrefix(slice) || BackupHelper.isGzipBytes(slice)
    }

    fun isSafFolderWritable(treeUri: Uri): Boolean {
        return try {
            SafTreeDestination(context, treeUri).ensureWritable()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun recordSuccess(
        nowMillis: Long,
        fileName: String,
        locationDisplayName: String,
        sizeBytes: Long,
        summaryText: String
    ) {
        prefs.edit()
            .putLong(KEY_LAST_SUCCESS_TIME, nowMillis)
            .putString(KEY_LAST_SUCCESS_FILE, fileName)
            .putString(KEY_LAST_SUCCESS_LOCATION, locationDisplayName)
            .putLong(KEY_LAST_SUCCESS_SIZE, sizeBytes)
            .putString(KEY_LAST_SUCCESS_SUMMARY, summaryText)
            .remove(KEY_LAST_FAILURE_REASON)
            .putBoolean(KEY_HAS_FOLDER_ERROR, false)
            .putInt(KEY_CONSECUTIVE_FAILURES, 0)
            .apply()
        refreshState()
    }

    private fun stopScheduleWithExplicitNotice(reason: String) {
        val now = clock()
        val failures = prefs.getInt(KEY_CONSECUTIVE_FAILURES, 0) + 1
        // Send explicit notification FIRST before stopping the schedule so it is never stopped silently
        sendFailureNotificationIfPermitted(reason, failures, forceImmediate = true)
        prefs.edit()
            .putBoolean(KEY_AUTO_ENABLED, false)
            .putLong(KEY_LAST_FAILURE_TIME, now)
            .putString(KEY_LAST_FAILURE_REASON, reason)
            .putBoolean(KEY_HAS_FOLDER_ERROR, true)
            .putInt(KEY_CONSECUTIVE_FAILURES, failures)
            .apply()
        cancelPeriodicAutoBackup()
        refreshState()
    }

    private fun recordFailure(reason: String, isFolderError: Boolean = false) {
        val now = clock()
        val failures = prefs.getInt(KEY_CONSECUTIVE_FAILURES, 0) + 1
        prefs.edit()
            .putLong(KEY_LAST_FAILURE_TIME, now)
            .putString(KEY_LAST_FAILURE_REASON, reason)
            .putBoolean(KEY_HAS_FOLDER_ERROR, isFolderError)
            .putInt(KEY_CONSECUTIVE_FAILURES, failures)
            .apply()
        refreshState()
        if (failures >= 2 || isFolderError) {
            sendFailureNotificationIfPermitted(reason, failures, forceImmediate = isFolderError)
        }
    }

    fun sendFailureNotificationIfPermitted(
        reason: String,
        consecutiveFailures: Int,
        forceImmediate: Boolean = false
    ) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            ensureBackupNotificationChannel(nm)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    prefs.edit().putBoolean(KEY_NOTIF_PERM_DENIED, true).apply()
                    refreshState()
                    return
                }
            }
            val title = if (forceImmediate) {
                "تنبيه هام: تعذر الوصول لمجلد النسخ الاحتياطي"
            } else {
                "تعذر إتمام النسخ الاحتياطي التلقائي ($consecutiveFailures مرات)"
            }
            val openBackupIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_OPEN_SCREEN, EXTRA_OPEN_SCREEN_BACKUP)
            }
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val contentPendingIntent = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID_FAILURE,
                openBackupIntent,
                pendingFlags
            )

            val notification = NotificationCompat.Builder(context, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(title)
                .setContentText(reason)
                .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(contentPendingIntent)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIFICATION_ID_FAILURE, notification)
        } catch (_: Exception) {
        }
    }
}

class AutoBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        @Volatile
        var managerProviderForTesting: ((Context) -> AutoBackupManager)? = null
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // Do not run while a backup restore or data wipe operation holds the shared lock
        if (BackupHelper.backupMutex.isLocked) {
            return@withContext Result.retry()
        }

        val manager = try {
            managerProviderForTesting?.invoke(applicationContext)
                ?: (applicationContext as? MatgariApp)?.takeIf { it.isDatabaseReady() }?.autoBackupManager
                ?: AutoBackupManager(applicationContext, AppDatabase.getInstance(applicationContext))
        } catch (t: Throwable) {
            LocalCrashLogger.recordWorkerError(
                context = applicationContext,
                workerName = "AutoBackupWorker",
                throwable = t
            )
            return@withContext Result.failure()
        }

        if (!manager.isAutoBackupEnabled()) {
            manager.cancelPeriodicAutoBackup()
            return@withContext Result.success()
        }

        return@withContext try {
            val runResult = manager.runAutoBackupNow(failFastIfMutexLocked = true)
            when {
                runResult.retryLater -> Result.retry()
                runResult.success -> Result.success()
                else -> {
                    LocalCrashLogger.recordWorkerError(
                        context = applicationContext,
                        workerName = "AutoBackupWorker",
                        throwable = IllegalStateException(runResult.message.ifBlank { "AutoBackupWorker failed" })
                    )
                    if (!manager.isAutoBackupEnabled()) {
                        manager.cancelPeriodicAutoBackup()
                        Result.failure()
                    } else {
                        Result.retry()
                    }
                }
            }
        } catch (t: Throwable) {
            LocalCrashLogger.recordWorkerError(
                context = applicationContext,
                workerName = "AutoBackupWorker",
                throwable = t
            )
            Result.retry()
        }
    }
}

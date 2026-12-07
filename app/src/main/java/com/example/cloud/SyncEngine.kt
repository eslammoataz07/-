package com.example.cloud

import android.content.Context
import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SyncStateEntity
import com.example.util.BackupHelper
import com.example.util.DatabaseBackupUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * محدد معدل العمليات (Rate Limiter) لكل دقيقة لحماية الحصة المجانية في Firestore.
 */
class SyncRateLimiter(
    private val maxReadsPerMinute: Int = 2_000,
    private val maxWritesPerMinute: Int = 1_000,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private var windowStartMs: Long = 0L
    private var readsInWindow: Int = 0
    private var writesInWindow: Int = 0

    @Synchronized
    private fun refreshWindow() {
        val now = clock()
        if (windowStartMs == 0L || now - windowStartMs >= 60_000L) {
            windowStartMs = now
            readsInWindow = 0
            writesInWindow = 0
        }
    }

    @Synchronized
    fun hasReadBudget(): Boolean {
        refreshWindow()
        return readsInWindow < maxReadsPerMinute
    }

    @Synchronized
    fun recordReads(count: Int) {
        refreshWindow()
        readsInWindow += count.coerceAtLeast(1)
    }

    @Synchronized
    fun tryConsumeReads(count: Int): Boolean {
        refreshWindow()
        if (readsInWindow + count > maxReadsPerMinute) return false
        readsInWindow += count
        return true
    }

    @Synchronized
    fun tryConsumeWrites(count: Int): Boolean {
        refreshWindow()
        if (writesInWindow + count > maxWritesPerMinute) return false
        writesInWindow += count
        return true
    }

    @Synchronized
    fun reset() {
        windowStartMs = 0L
        readsInWindow = 0
        writesInWindow = 0
    }
}

data class SyncProgress(
    val phaseLabelAr: String,
    val currentTableLabelAr: String,
    val completedTables: Int,
    val totalTables: Int,
    val processedRows: Int
) {
    val fraction: Float
        get() = if (totalTables <= 0) 0f else (completedTables.toFloat() / totalTables.toFloat()).coerceIn(0f, 1f)
}

data class SyncRunResult(
    val pushedCount: Int = 0,
    val pulledCount: Int = 0,
    val deletedCount: Int = 0,
    val fkBlockedDeletes: Int = 0,
    val clockSkewWarningAr: String? = null,
    val userSessionInvalidatedReason: String? = null,
    val perTablePushed: Map<String, Int> = emptyMap(),
    val perTablePulled: Map<String, Int> = emptyMap(),
    val totalReadDocs: Int = 0
)

data class BootstrapResult(
    val perTableCounts: Map<String, Int>,
    val totalUploaded: Int
)

data class SecondaryJoinResult(
    val backupPath: String?,
    val perTablePulled: Map<String, Int>,
    val totalPulled: Int,
    val completed: Boolean
)

/**
 * محرك مزامنة البيانات الأساسية (المرحلة ج):
 * - يزامن الجداول الأساسية التسعة فقط بترتيب FK (لا فواتير ولا حركات ولا أرصدة ولا مخزون).
 * - يدعم الدفع التزايدي والسحب التزايدي بـ serverUpdatedAt مع تداخل أمان 5 ثوانٍ ومنع دوران كامل.
 * - يحل التعارضات بقاعدة LWW (updatedAt ثم كسر التعادل بـ deviceId).
 * - يحمي الحذف بـ FK-safe delete مع تسجيل "تعذر الحذف" دون إيقاف المزامنة.
 * - يدعم الرفع الأولي للجهاز الأساسي (Bootstrap) والانضمام الآمن القابل للاستئناف للجهاز الثانوي.
 * - يدعم فحص انحراف ساعة الجهاز، تراجع أسي عند الأخطاء، ومستمعات الواجهة الأمامية فقط.
 */
class SyncEngine(
    private val db: AppDatabase,
    var cloudStore: CloudStore,
    private val deviceIdProvider: () -> String,
    val logStore: SyncLogStore? = null,
    var clock: () -> Long = { System.currentTimeMillis() },
    private val rateLimiter: SyncRateLimiter = SyncRateLimiter(clock = clock),
    var currentUserIdProvider: () -> String? = { null },
    var onCurrentUserInvalidated: (suspend (reasonAr: String) -> Unit)? = null,
    var isAppLockEnabledProvider: (() -> Boolean)? = null
) {
    private val applier = SyncLocalApplier(db)
    private val syncMutex = Mutex()
    private val activeListeners = mutableListOf<CloudListenerRegistration>()
    private val restorePauseCount = java.util.concurrent.atomic.AtomicInteger(0)

    fun isPausedForRestore(): Boolean = restorePauseCount.get() > 0

    fun pauseForRestore() {
        restorePauseCount.incrementAndGet()
        stopRealtimeListeners()
    }

    fun resumeAfterRestore() {
        restorePauseCount.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
    }

    private fun checkPreconditions(): Throwable? {
        if (isPausedForRestore()) return IllegalStateException("SYNC_PAUSED_FOR_RESTORE")
        val lockCheck = isAppLockEnabledProvider
        if (lockCheck != null && !lockCheck()) {
            return IllegalStateException("APP_LOCK_REQUIRED")
        }
        return null
    }

    @Volatile
    var consecutiveFailures: Int = 0
        private set

    @Volatile
    var nextAllowedSyncAtMs: Long = 0L
        private set

    fun isInBackoff(): Boolean = clock() < nextAllowedSyncAtMs

    fun resetBackoff() {
        consecutiveFailures = 0
        nextAllowedSyncAtMs = 0L
    }

    private fun recordFailureBackoff(error: Throwable?) {
        consecutiveFailures++
        val msg = error?.message?.uppercase().orEmpty()
        val isQuota = msg.contains("RESOURCE_EXHAUSTED") || msg.contains("QUOTA")
        val baseMs = if (isQuota) 60_000L else 5_000L
        val shift = (consecutiveFailures - 1).coerceAtMost(8)
        val delayMs = (baseMs * (1L shl shift)).coerceAtMost(MAX_BACKOFF_MS)
        nextAllowedSyncAtMs = clock() + delayMs
    }

    /**
     * الرفع الأولي لمرة واحدة من الجهاز الأساسي (Bootstrap):
     * يرفع كل الصفوف المحلية للجداول التسعة في دفعات من 400 مستند ويضبط bootstrapCompleted = true.
     */
    suspend fun bootstrapPrimaryStore(
        storeId: String,
        onProgress: (SyncProgress) -> Unit = {}
    ): Result<BootstrapResult> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            checkPreconditions()?.let { return@withLock Result.failure(it) }
            if (!cloudStore.isAvailable()) {
                return@withLock Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
            }
            val myDeviceId = deviceIdProvider()
            db.syncDao().setDeviceId(myDeviceId)

            val perTableCounts = linkedMapOf<String, Int>()
            var totalUploaded = 0
            val totalTables = SyncTableRegistry.TABLES.size

            for ((index, spec) in SyncTableRegistry.TABLES.withIndex()) {
                onProgress(
                    SyncProgress(
                        phaseLabelAr = "جاري رفع بيانات المتجر الأساسية...",
                        currentTableLabelAr = spec.labelAr,
                        completedTables = index,
                        totalTables = totalTables,
                        processedRows = totalUploaded
                    )
                )

                val docs = applier.collectRowsForPush(
                    spec = spec,
                    myDeviceId = myDeviceId,
                    pushCursor = 0L,
                    fullBootstrap = true
                )

                var tableServerTs = 0L
                if (docs.isNotEmpty()) {
                    for (chunk in docs.chunked(CloudStore.MAX_BATCH_SIZE)) {
                        val pushRes = cloudStore.pushBatch(storeId, spec.collectionName, chunk)
                        if (pushRes.isFailure) {
                            val err = pushRes.exceptionOrNull()!!
                            logStore?.append(spec.tableName, "bootstrap_push", "فشل: ${err.message ?: "خطأ"}")
                            recordFailureBackoff(err)
                            return@withLock Result.failure(err)
                        }
                        tableServerTs = maxOf(tableServerTs, pushRes.getOrDefault(0L))
                    }
                }

                // مسح tombstones قديمة قبل الرفع الأولي وتحديث مؤشرات الدفع والسحب
                db.syncDao().deleteTombstonesForTable(spec.tableName)
                val maxRowUpdatedAt = docs.maxOfOrNull { it.updatedAt } ?: 0L
                db.syncDao().putStateLong(
                    SyncTableRegistry.pushCursorKey(spec.tableName),
                    maxOf(maxRowUpdatedAt, clock())
                )
                if (tableServerTs > 0L) {
                    db.syncDao().putStateLong(SyncTableRegistry.pullCursorKey(spec.tableName), tableServerTs)
                    db.syncDao().putStateLong(SyncTableRegistry.lastPullServerTimeKey(spec.tableName), tableServerTs)
                }

                perTableCounts[spec.tableName] = docs.size
                totalUploaded += docs.size
                logStore?.append(spec.tableName, "bootstrap_push", "تم رفع ${docs.size} سجل")
            }

            val markRes = cloudStore.markBootstrapCompleted(storeId)
            if (markRes.isFailure) {
                val err = markRes.exceptionOrNull()!!
                logStore?.append("meta/store", "bootstrap_complete", "فشل: ${err.message ?: "خطأ"}")
                recordFailureBackoff(err)
                return@withLock Result.failure(err)
            }

            resetBackoff()
            onProgress(
                SyncProgress(
                    phaseLabelAr = "اكتمل الرفع الأولي بنجاح",
                    currentTableLabelAr = "الكل",
                    completedTables = totalTables,
                    totalTables = totalTables,
                    processedRows = totalUploaded
                )
            )
            logStore?.append("all", "bootstrap", "اكتمل رفع $totalUploaded سجل")
            Result.success(BootstrapResult(perTableCounts, totalUploaded))
        }
    }

    /**
     * انضمام الجهاز الثانوي وسحب كل الجداول الأساسية بترتيب FK (مع قابلية الاستئناف عند انقطاع الشبكة):
     * 1. نسخة احتياطية كاملة تلقائية قبل أي تغيير.
     * 2. مسح بيانات المتجر المحلية (الأساسية والتشغيلية) مع الإبقاء على deviceId و SharedPreferences.
     * 3. سحب الجداول التسعة بترتيب FK مع حفظ التقدم بعد كل جدول وصفحة.
     * 4. استدعاء [onJoinCompletedResetAuth] لتصفير البصمة والنمط وتسجيل الخروج.
     */
    suspend fun joinSecondaryAndPullAll(
        storeId: String,
        appContext: Context,
        onProgress: (SyncProgress) -> Unit = {},
        onJoinCompletedResetAuth: (suspend () -> Unit)? = null
    ): Result<SecondaryJoinResult> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            checkPreconditions()?.let { return@withLock Result.failure(it) }
            if (!cloudStore.isAvailable()) {
                return@withLock Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
            }
            val myDeviceId = deviceIdProvider()
            db.syncDao().setDeviceId(myDeviceId)

            val wipeDone = db.syncDao().getStateValue(SyncTableRegistry.KEY_JOIN_WIPE_COMPLETED) == "1"
            var backupPath: String? = null

            if (!wipeDone) {
                // 1) نسخة احتياطية كاملة محلية تلقائية قبل أي مسح
                backupPath = createAutomaticSafetyBackup(appContext)
                logStore?.append("backup", "pre_join_backup", if (backupPath != null) "تم إنشاء نسخة احتياطية" else "نسخة احتياطية محلية")

                // 2) مسح البيانات التجارية المحلية تحت applyingRemote = 1
                applier.wipeLocalBusinessDataForSecondaryJoin()
                db.syncDao().putState(SyncStateEntity(SyncTableRegistry.KEY_JOIN_IN_PROGRESS, "1"))
                db.syncDao().putState(SyncStateEntity(SyncTableRegistry.KEY_JOIN_WIPE_COMPLETED, "1"))
                db.syncDao().putState(
                    SyncStateEntity(
                        SyncTableRegistry.KEY_JOIN_PENDING_TABLES,
                        SyncTableRegistry.TABLE_NAMES.joinToString(",")
                    )
                )
                logStore?.append("all", "secondary_wipe", "تم تفريغ البيانات المحلية استعداداً للسحب")
            }

            val pendingNames = db.syncDao().getStateValue(SyncTableRegistry.KEY_JOIN_PENDING_TABLES)
                ?.split(",")
                ?.filter { it.isNotBlank() }
                ?.ifEmpty { SyncTableRegistry.TABLE_NAMES }
                ?: SyncTableRegistry.TABLE_NAMES

            val remaining = pendingNames.toMutableList()
            val totalTables = SyncTableRegistry.TABLES.size
            val perTablePulled = linkedMapOf<String, Int>()
            var totalPulled = 0

            val serverNow = cloudStore.fetchServerTimeMillis(storeId, myDeviceId).getOrDefault(clock())

            for (tableName in pendingNames) {
                val spec = SyncTableRegistry.BY_TABLE_NAME[tableName] ?: continue
                val completedSoFar = (totalTables - remaining.size).coerceAtLeast(0)
                onProgress(
                    SyncProgress(
                        phaseLabelAr = "جاري تنزيل بيانات المتجر الأساسية...",
                        currentTableLabelAr = spec.labelAr,
                        completedTables = completedSoFar,
                        totalTables = totalTables,
                        processedRows = totalPulled
                    )
                )

                val pullRes = pullTable(
                    storeId = storeId,
                    spec = spec,
                    myDeviceId = myDeviceId,
                    serverNow = serverNow,
                    forceOverlap = false
                )
                if (pullRes.isFailure) {
                    val err = pullRes.exceptionOrNull()!!
                    logStore?.append(spec.tableName, "secondary_join_pull", "انقطع السحب: ${err.message ?: "خطأ"}")
                    recordFailureBackoff(err)
                    return@withLock Result.failure(err)
                }

                val pulledStats = pullRes.getOrThrow()
                perTablePulled[spec.tableName] = pulledStats.appliedCount
                totalPulled += pulledStats.appliedCount
                remaining.remove(tableName)
                db.syncDao().putState(
                    SyncStateEntity(
                        SyncTableRegistry.KEY_JOIN_PENDING_TABLES,
                        remaining.joinToString(",")
                    )
                )
                logStore?.append(spec.tableName, "secondary_join_pull", "تم تنزيل ${pulledStats.appliedCount} سجل")
            }

            // اكتمال الانضمام بنجاح
            db.syncDao().deleteStateKey(SyncTableRegistry.KEY_JOIN_IN_PROGRESS)
            db.syncDao().deleteStateKey(SyncTableRegistry.KEY_JOIN_WIPE_COMPLETED)
            db.syncDao().deleteStateKey(SyncTableRegistry.KEY_JOIN_PENDING_TABLES)

            if (db.storeSettingsDao().getSettings() == null) {
                db.syncDao().setApplyingRemote(true)
                try {
                    db.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1))
                } finally {
                    db.syncDao().setApplyingRemote(false)
                }
            }

            resetBackoff()
            onJoinCompletedResetAuth?.invoke()

            onProgress(
                SyncProgress(
                    phaseLabelAr = "اكتمل تنزيل بيانات المتجر الأساسية",
                    currentTableLabelAr = "الكل",
                    completedTables = totalTables,
                    totalTables = totalTables,
                    processedRows = totalPulled
                )
            )
            logStore?.append("all", "secondary_join", "اكتمل الانضمام وتنزيل $totalPulled سجل")
            Result.success(
                SecondaryJoinResult(
                    backupPath = backupPath,
                    perTablePulled = perTablePulled,
                    totalPulled = totalPulled,
                    completed = true
                )
            )
        }
    }

    suspend fun hasPendingResumableJoin(): Boolean = withContext(Dispatchers.IO) {
        db.syncDao().getStateValue(SyncTableRegistry.KEY_JOIN_IN_PROGRESS) == "1"
    }

    /**
     * دورة مزامنة تزايدية كاملة (فحص الساعة -> دفع -> سحب -> فحص جلسة المستخدم الحالي).
     */
    suspend fun syncOnce(
        storeId: String,
        isPrimary: Boolean,
        manual: Boolean = false,
        forceOverlap: Boolean = false,
        onProgress: (SyncProgress) -> Unit = {}
    ): Result<SyncRunResult> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            checkPreconditions()?.let { return@withLock Result.failure(it) }
            if (!cloudStore.isAvailable()) {
                return@withLock Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
            }
            if (!manual && isInBackoff()) {
                return@withLock Result.failure(IllegalStateException("SYNC_BACKOFF_ACTIVE"))
            }

            val myDeviceId = deviceIdProvider()
            db.syncDao().setDeviceId(myDeviceId)

            // 1) فحص انحراف ساعة الجهاز مقابل ساعة الخادم (بدون إيقاف المزامنة)
            var clockSkewWarning: String? = null
            val serverTimeRes = cloudStore.fetchServerTimeMillis(storeId, myDeviceId)
            val serverNow = if (serverTimeRes.isSuccess) {
                val st = serverTimeRes.getOrThrow()
                if (abs(st - clock()) > CLOCK_SKEW_THRESHOLD_MS) {
                    clockSkewWarning = CLOCK_SKEW_WARNING_AR
                    logStore?.append("meta/clock", "clock_check", CLOCK_SKEW_WARNING_AR)
                }
                st
            } else {
                clock()
            }

            // لقطة لحالة المستخدم الحالي قبل سحب جدول users
            val currentUserId = currentUserIdProvider()
            val userBeforePull = currentUserId?.let { db.userDao().getUserById(it) }

            val perTablePushed = linkedMapOf<String, Int>()
            val perTablePulled = linkedMapOf<String, Int>()
            var totalPushed = 0
            var totalPulled = 0
            var totalDeleted = 0
            var totalFkBlocked = 0
            var totalReadDocs = 0
            val totalTables = SyncTableRegistry.TABLES.size

            // 2) الدفع التزايدي بترتيب FK
            for ((index, spec) in SyncTableRegistry.TABLES.withIndex()) {
                if (!isPrimary && spec.primaryWriteOnly) {
                    perTablePushed[spec.tableName] = 0
                    continue
                }
                onProgress(
                    SyncProgress(
                        phaseLabelAr = "جاري رفع التعديلات المحلية...",
                        currentTableLabelAr = spec.labelAr,
                        completedTables = index,
                        totalTables = totalTables * 2,
                        processedRows = totalPushed
                    )
                )

                val pushRes = pushTableIncremental(storeId, spec, myDeviceId)
                if (pushRes.isFailure) {
                    val err = pushRes.exceptionOrNull()!!
                    logStore?.append(spec.tableName, "push", "فشل: ${err.message ?: "خطأ"}")
                    recordFailureBackoff(err)
                    return@withLock Result.failure(err)
                }
                val pushed = pushRes.getOrDefault(0)
                perTablePushed[spec.tableName] = pushed
                totalPushed += pushed
                if (pushed > 0) {
                    logStore?.append(spec.tableName, "push", "تم رفع $pushed تغيير")
                }
            }

            // 3) السحب التزايدي بترتيب FK
            for ((index, spec) in SyncTableRegistry.TABLES.withIndex()) {
                onProgress(
                    SyncProgress(
                        phaseLabelAr = "جاري سحب التحديثات السحابية...",
                        currentTableLabelAr = spec.labelAr,
                        completedTables = totalTables + index,
                        totalTables = totalTables * 2,
                        processedRows = totalPushed + totalPulled
                    )
                )

                val pullRes = pullTable(
                    storeId = storeId,
                    spec = spec,
                    myDeviceId = myDeviceId,
                    serverNow = serverNow,
                    forceOverlap = forceOverlap
                )
                if (pullRes.isFailure) {
                    val err = pullRes.exceptionOrNull()!!
                    logStore?.append(spec.tableName, "pull", "فشل: ${err.message ?: "خطأ"}")
                    recordFailureBackoff(err)
                    return@withLock Result.failure(err)
                }
                val pullStats = pullRes.getOrThrow()
                perTablePulled[spec.tableName] = pullStats.appliedCount
                totalPulled += pullStats.appliedCount
                totalDeleted += pullStats.deletedCount
                totalFkBlocked += pullStats.fkBlockedCount
                totalReadDocs += pullStats.readDocsCount
                if (pullStats.appliedCount > 0 || pullStats.deletedCount > 0) {
                    logStore?.append(
                        spec.tableName,
                        "pull",
                        "تطبيق ${pullStats.appliedCount}، حذف ${pullStats.deletedCount}"
                    )
                }
            }

            // 4) التحقق من صلاحية جلسة المستخدم الحالي بعد سحب جدول users
            val sessionInvalidatedReason = evaluateCurrentUserAfterPull(currentUserId, userBeforePull)
            if (sessionInvalidatedReason != null) {
                logStore?.append(SyncTableRegistry.TABLE_USERS, "session_check", sessionInvalidatedReason)
                onCurrentUserInvalidated?.invoke(sessionInvalidatedReason)
            }

            resetBackoff()
            onProgress(
                SyncProgress(
                    phaseLabelAr = "اكتملت المزامنة",
                    currentTableLabelAr = "الكل",
                    completedTables = totalTables * 2,
                    totalTables = totalTables * 2,
                    processedRows = totalPushed + totalPulled
                )
            )
            logStore?.append("all", "sync", "دفع $totalPushed، سحب $totalPulled، حذف $totalDeleted")
            Result.success(
                SyncRunResult(
                    pushedCount = totalPushed,
                    pulledCount = totalPulled,
                    deletedCount = totalDeleted,
                    fkBlockedDeletes = totalFkBlocked,
                    clockSkewWarningAr = clockSkewWarning,
                    userSessionInvalidatedReason = sessionInvalidatedReason,
                    perTablePushed = perTablePushed,
                    perTablePulled = perTablePulled,
                    totalReadDocs = totalReadDocs
                )
            )
        }
    }

    private suspend fun pushTableIncremental(
        storeId: String,
        spec: SyncTableSpec,
        myDeviceId: String
    ): Result<Int> {
        val pushCursorKey = SyncTableRegistry.pushCursorKey(spec.tableName)
        val currentPushCursor = db.syncDao().getStateLong(pushCursorKey, 0L)

        val rowDocs = applier.collectRowsForPush(
            spec = spec,
            myDeviceId = myDeviceId,
            pushCursor = currentPushCursor,
            fullBootstrap = false
        )
        val tombstones = db.syncDao().getTombstonesForTable(spec.tableName)
            .filter { it.deviceId.isNullOrBlank() || it.deviceId == myDeviceId }

        val tombstoneDocs = tombstones.map { t ->
            SyncRemoteDoc(
                id = t.entityId,
                payload = "",
                updatedAt = t.deletedAt.coerceAtLeast(1L),
                deviceId = myDeviceId,
                deleted = true
            )
        }

        val allDocs = rowDocs + tombstoneDocs
        if (allDocs.isEmpty()) return Result.success(0)

        if (!rateLimiter.tryConsumeWrites(allDocs.size)) {
            return Result.failure(IllegalStateException("RATE_LIMIT_EXCEEDED"))
        }

        var maxUploadedRowUpdatedAt = currentPushCursor
        for (chunk in rowDocs.chunked(CloudStore.MAX_BATCH_SIZE)) {
            val res = cloudStore.pushBatch(storeId, spec.collectionName, chunk)
            if (res.isFailure) return Result.failure(res.exceptionOrNull()!!)
            val chunkMax = chunk.maxOfOrNull { it.updatedAt } ?: currentPushCursor
            if (chunkMax > maxUploadedRowUpdatedAt) {
                maxUploadedRowUpdatedAt = chunkMax
            }
        }
        if (maxUploadedRowUpdatedAt > currentPushCursor) {
            db.syncDao().putStateLong(pushCursorKey, maxUploadedRowUpdatedAt)
        }

        for (chunk in tombstoneDocs.chunked(CloudStore.MAX_BATCH_SIZE)) {
            val res = cloudStore.pushBatch(storeId, spec.collectionName, chunk)
            if (res.isFailure) return Result.failure(res.exceptionOrNull()!!)
            db.syncDao().deleteTombstonesByIds(spec.tableName, chunk.map { it.id })
        }

        return Result.success(allDocs.size)
    }

    private data class PullTableOutcome(
        val appliedCount: Int,
        val deletedCount: Int,
        val fkBlockedCount: Int,
        val readDocsCount: Int
    )

    private suspend fun pullTable(
        storeId: String,
        spec: SyncTableSpec,
        myDeviceId: String,
        serverNow: Long,
        forceOverlap: Boolean
    ): Result<PullTableOutcome> {
        val pullCursorKey = SyncTableRegistry.pullCursorKey(spec.tableName)
        val lastPullTimeKey = SyncTableRegistry.lastPullServerTimeKey(spec.tableName)
        val savedPullCursor = db.syncDao().getStateLong(pullCursorKey, 0L)
        val lastPullServerTime = db.syncDao().getStateLong(lastPullTimeKey, 0L)

        // تداخل 5 ثوانٍ للأمان عند استئناف بعد فترة أو عند طلب التداخل الصريح،
        // مع قراءة صفر مستندات عند تنفيذ مزامنتين متتاليتين مباشرةً لمنع الدوران.
        val shouldApplyOverlap = savedPullCursor > 0L && (
            forceOverlap ||
                (lastPullServerTime > 0L && (serverNow - lastPullServerTime) >= OVERLAP_WINDOW_MS)
            )
        var pageCursor = if (shouldApplyOverlap) {
            (savedPullCursor - OVERLAP_WINDOW_MS).coerceAtLeast(0L)
        } else {
            savedPullCursor
        }

        var highestSeenCursor = savedPullCursor
        var appliedCount = 0
        var deletedCount = 0
        var fkBlockedCount = 0
        var readDocsCount = 0

        while (true) {
            if (!rateLimiter.hasReadBudget()) {
                return Result.failure(IllegalStateException("RATE_LIMIT_EXCEEDED"))
            }

            val pageRes = cloudStore.pullPage(
                storeId = storeId,
                collectionName = spec.collectionName,
                afterServerUpdatedAt = pageCursor,
                limit = CloudStore.DEFAULT_PAGE_LIMIT
            )
            if (pageRes.isFailure) {
                return Result.failure(pageRes.exceptionOrNull()!!)
            }

            val page = pageRes.getOrThrow()
            rateLimiter.recordReads(page.size.coerceAtLeast(1))
            readDocsCount += page.size
            if (page.isEmpty()) break

            var pageMaxServerTs = pageCursor
            val pageOutcome = applyRemotePageInTransaction(spec, page, myDeviceId)
            appliedCount += pageOutcome.appliedCount
            deletedCount += pageOutcome.deletedCount
            fkBlockedCount += pageOutcome.fkBlockedCount

            for (doc in page) {
                if (doc.serverUpdatedAt > pageMaxServerTs) pageMaxServerTs = doc.serverUpdatedAt
                if (doc.serverUpdatedAt > highestSeenCursor) highestSeenCursor = doc.serverUpdatedAt
            }

            // حفظ المؤشر بعد كل صفحة لضمان الاستئناف الآمن
            if (highestSeenCursor > savedPullCursor) {
                db.syncDao().putStateLong(pullCursorKey, highestSeenCursor)
            }

            if (page.size < CloudStore.DEFAULT_PAGE_LIMIT) break
            if (pageMaxServerTs <= pageCursor) break
            pageCursor = pageMaxServerTs
        }

        if (highestSeenCursor > savedPullCursor) {
            db.syncDao().putStateLong(pullCursorKey, highestSeenCursor)
        }
        db.syncDao().putStateLong(lastPullTimeKey, maxOf(serverNow, highestSeenCursor))

        return Result.success(
            PullTableOutcome(
                appliedCount = appliedCount,
                deletedCount = deletedCount,
                fkBlockedCount = fkBlockedCount,
                readDocsCount = readDocsCount
            )
        )
    }

    /**
     * يطبق صفحة كاملة في معاملة Room واحدة مع تفعيل applyingRemote = '1' وإعادته لـ '0' في finally.
     */
    private suspend fun applyRemotePageInTransaction(
        spec: SyncTableSpec,
        docs: List<SyncRemoteDoc>,
        myDeviceId: String
    ): PullTableOutcome {
        var applied = 0
        var deleted = 0
        var fkBlocked = 0

        db.withTransaction {
            db.syncDao().setApplyingRemote(true)
            try {
                for (doc in docs) {
                    // منع الدوران: تجاهل أي مستند كتبه هذا الجهاز نفسه
                    if (doc.deviceId == myDeviceId) continue

                    val localMeta = applier.readLocalMeta(spec.tableName, doc.id)
                    if (!remoteWinsConflict(localMeta, doc)) continue

                    if (doc.deleted) {
                        if (localMeta.exists) {
                            when (applier.applyRemoteDeleteSafe(spec.tableName, doc.id)) {
                                RemoteDeleteOutcome.DELETED -> deleted++
                                RemoteDeleteOutcome.FK_BLOCKED -> {
                                    fkBlocked++
                                    logStore?.append(
                                        spec.tableName,
                                        "delete",
                                        "تعذر الحذف: السجل مرتبط بعمليات محلية (${doc.id.take(8)})"
                                    )
                                }
                                RemoteDeleteOutcome.NOT_FOUND -> Unit
                            }
                        }
                    } else {
                        applier.applyRemoteUpsert(spec, doc)
                        applied++
                    }
                }
            } finally {
                db.syncDao().setApplyingRemote(false)
            }
        }
        return PullTableOutcome(applied, deleted, fkBlocked, docs.size)
    }

    /**
     * قاعدة حل التعارض LWW:
     * يفوز المستند السحابي إذا لم يوجد الصف محلياً، أو كان updatedAt السحابي أحدث،
     * أو عند التساوي كان deviceId السحابي أكبر معجمياً (تطابق حتمي بين كل الأجهزة).
     */
    private fun remoteWinsConflict(local: LocalRowMeta, remote: SyncRemoteDoc): Boolean {
        if (!local.exists) return true
        if (remote.updatedAt > local.updatedAt) return true
        if (remote.updatedAt < local.updatedAt) return false
        val localDev = local.deviceId.orEmpty()
        return remote.deviceId > localDev
    }

    private suspend fun evaluateCurrentUserAfterPull(
        currentUserId: String?,
        before: com.example.data.model.UserEntity?
    ): String? {
        if (currentUserId.isNullOrBlank() || before == null) return null
        val after = db.userDao().getUserById(currentUserId)
        return when {
            after == null -> "تم حذف حسابك من الجهاز الأساسي؛ تم تسجيل الخروج تلقائياً."
            !after.isActive -> "تم تعطيل حسابك من الجهاز الأساسي؛ تم تسجيل الخروج تلقائياً."
            after.role != before.role || after.permissions != before.permissions ->
                "تم تعديل صلاحيات حسابك من الجهاز الأساسي؛ يرجى إعادة تسجيل الدخول."
            else -> null
        }
    }

    /**
     * بدء مستمعات Firestore اللحظية أثناء وجود التطبيق في الواجهة الأمامية فقط.
     */
    suspend fun startRealtimeListeners(
        storeId: String,
        scope: CoroutineScope,
        onApplied: () -> Unit = {}
    ) {
        stopRealtimeListeners()
        if (checkPreconditions() != null) return
        if (!cloudStore.isAvailable()) return
        val myDeviceId = deviceIdProvider()

        for (spec in SyncTableRegistry.TABLES) {
            val cursor = db.syncDao().getStateLong(SyncTableRegistry.pullCursorKey(spec.tableName), 0L)
            val reg = cloudStore.listenCollection(
                storeId = storeId,
                collectionName = spec.collectionName,
                afterServerUpdatedAt = cursor,
                onChanges = { docs ->
                    scope.launch(Dispatchers.IO) {
                        syncMutex.withLock {
                            val currentUid = currentUserIdProvider()
                            val beforeUser = if (spec.tableName == SyncTableRegistry.TABLE_USERS && currentUid != null) {
                                db.userDao().getUserById(currentUid)
                            } else null

                            applyRemotePageInTransaction(spec, docs, myDeviceId)

                            val maxTs = docs.maxOfOrNull { it.serverUpdatedAt } ?: 0L
                            val prev = db.syncDao().getStateLong(SyncTableRegistry.pullCursorKey(spec.tableName), 0L)
                            if (maxTs > prev) {
                                db.syncDao().putStateLong(SyncTableRegistry.pullCursorKey(spec.tableName), maxTs)
                                db.syncDao().putStateLong(SyncTableRegistry.lastPullServerTimeKey(spec.tableName), maxTs)
                            }

                            if (spec.tableName == SyncTableRegistry.TABLE_USERS) {
                                val reason = evaluateCurrentUserAfterPull(currentUid, beforeUser)
                                if (reason != null) {
                                    logStore?.append(SyncTableRegistry.TABLE_USERS, "realtime_session_check", reason)
                                    onCurrentUserInvalidated?.invoke(reason)
                                }
                            }
                            onApplied()
                        }
                    }
                },
                onError = { err ->
                    logStore?.append(spec.tableName, "listener", "خطأ مستمع: ${err.message ?: "غير معروف"}")
                }
            )
            synchronized(activeListeners) {
                activeListeners.add(reg)
            }
        }
    }

    fun stopRealtimeListeners() {
        synchronized(activeListeners) {
            activeListeners.forEach { runCatching { it.remove() } }
            activeListeners.clear()
        }
    }

    suspend fun getTableStats(isPrimary: Boolean): List<SyncTableStats> = withContext(Dispatchers.IO) {
        applier.getTableStats(deviceIdProvider(), isPrimary)
    }

    suspend fun getPendingRowIdsByTable(
        tables: Set<String>,
        isPrimary: Boolean
    ): Map<String, Set<String>> = withContext(Dispatchers.IO) {
        applier.getPendingRowIdsByTable(tables, deviceIdProvider(), isPrimary)
    }

    private suspend fun createAutomaticSafetyBackup(appContext: Context): String? {
        val dbFileBackup = DatabaseBackupUtils.backupDatabaseFile(
            context = appContext,
            tag = "pre_cloud_join",
            database = db
        )
        if (dbFileBackup != null) return dbFileBackup.absolutePath

        return try {
            val payload = BackupHelper.createBackupPayload(db)
            val dir = File(appContext.filesDir, "db_backups").apply { mkdirs() }
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(clock()))
            val file = File(dir, "pre_cloud_join_$ts.json")
            file.writeText(payload, Charsets.UTF_8)
            file.absolutePath
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        const val OVERLAP_WINDOW_MS: Long = 5_000L
        const val CLOCK_SKEW_THRESHOLD_MS: Long = 120_000L
        const val MAX_BACKOFF_MS: Long = 15 * 60_000L
        const val CLOCK_SKEW_WARNING_AR: String =
            "ضبط تاريخ ووقت الجهاز غير دقيق وقد يسبب تعارضاً في التعديلات"
    }
}

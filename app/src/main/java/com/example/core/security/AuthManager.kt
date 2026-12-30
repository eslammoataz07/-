package com.example.core.security

import android.content.Context
import android.content.SharedPreferences
import com.example.data.local.AppDatabase
import com.example.data.model.AuditLogEntity
import com.example.data.model.Permissions
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.util.SecurityUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class RecoveryQuestionsConfig(
    val question1: String,
    val question2: String
)

class AuthManager private constructor(
    context: Context,
    private val db: AppDatabase,
    val biometricSettings: BiometricSettingsManager = BiometricSettingsManager.getInstance(context),
    prefsSuffix: String = "",
    private val deferInitialPrefsLoad: Boolean = false
) {
    private val appContext: Context = context.applicationContext ?: context
    private val prefs: SharedPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSharedPreferences(
            if (prefsSuffix.isBlank()) "matgari_auth_lockout" else "matgari_auth_lockout_$prefsSuffix",
            Context.MODE_PRIVATE
        )
    }
    private val securityPrefs: SharedPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSharedPreferences(
            if (prefsSuffix.isBlank()) SECURITY_PREFS_NAME else "${SECURITY_PREFS_NAME}_$prefsSuffix",
            Context.MODE_PRIVATE
        )
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _appLockEnabled = MutableStateFlow(
        if (deferInitialPrefsLoad) false else securityPrefs.getBoolean(KEY_APP_LOCK_ENABLED, false)
    )
    val appLockEnabled: StateFlow<Boolean> = _appLockEnabled.asStateFlow()

    private val _passwordResetNotice = MutableStateFlow(
        if (deferInitialPrefsLoad) null else securityPrefs.getString(KEY_PASSWORD_RESET_NOTICE, null)
    )
    val passwordResetNotice: StateFlow<String?> = _passwordResetNotice.asStateFlow()

    private val _skipScreenReauthAfterUnlock = MutableStateFlow(
        if (deferInitialPrefsLoad) false else securityPrefs.getBoolean(KEY_SKIP_SCREEN_REAUTH, false)
    )
    val skipScreenReauthAfterUnlock: StateFlow<Boolean> = _skipScreenReauthAfterUnlock.asStateFlow()

    private val lastLoginPrefs: SharedPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSharedPreferences(
            if (prefsSuffix.isBlank()) LAST_LOGIN_PREFS_NAME else "${LAST_LOGIN_PREFS_NAME}_$prefsSuffix",
            Context.MODE_PRIVATE
        )
    }

    private val _lastLoginUserId = MutableStateFlow<String?>(
        if (deferInitialPrefsLoad) null else lastLoginPrefs.getString(KEY_LAST_LOGIN_USER_ID, null)?.takeIf { it.isNotBlank() }
    )
    val lastLoginUserId: StateFlow<String?> = _lastLoginUserId.asStateFlow()

    fun getLastSuccessfulLoginUserId(): String? =
        lastLoginPrefs.getString(KEY_LAST_LOGIN_USER_ID, null)?.takeIf { it.isNotBlank() }

    private fun saveLastSuccessfulLoginUserId(userId: String) {
        if (userId.isBlank()) return
        lastLoginPrefs.edit().putString(KEY_LAST_LOGIN_USER_ID, userId).apply()
        _lastLoginUserId.value = userId
    }

    fun reloadFromPrefs() {
        biometricSettings.reloadFromPrefs()
        _appLockEnabled.value = securityPrefs.getBoolean(KEY_APP_LOCK_ENABLED, false)
        _passwordResetNotice.value = securityPrefs.getString(KEY_PASSWORD_RESET_NOTICE, null)
        _skipScreenReauthAfterUnlock.value = securityPrefs.getBoolean(KEY_SKIP_SCREEN_REAUTH, false)
        val persistedLastLoginId = getLastSuccessfulLoginUserId()
        _lastLoginUserId.value = persistedLastLoginId
        if (_currentUser.value == null && _pendingPinChangeUser.value == null && _selectedLoginUserId.value == null) {
            _selectedLoginUserId.value = persistedLastLoginId
        }
    }

    private val _currentUser = MutableStateFlow<UserEntity?>(null)
    val currentUser: StateFlow<UserEntity?> = _currentUser.asStateFlow()

    private val _isLocked = MutableStateFlow(true)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    private val _isAuthReady = MutableStateFlow(false)
    val isAuthReady: StateFlow<Boolean> = _isAuthReady.asStateFlow()

    private val _pendingPinChangeUser = MutableStateFlow<UserEntity?>(null)
    val pendingPinChangeUser: StateFlow<UserEntity?> = _pendingPinChangeUser.asStateFlow()

    val mustChangePinUser: StateFlow<UserEntity?>
        get() = pendingPinChangeUser

    private val _selectedLoginUserId = MutableStateFlow<String?>(_lastLoginUserId.value)
    val selectedLoginUserId: StateFlow<String?> = _selectedLoginUserId.asStateFlow()

    var reauthWindowMinutes: Long = REAUTH_WINDOW_MINUTES
    var currentTimeProvider: () -> Long = { System.currentTimeMillis() }

    private val _reauthSessionActive = MutableStateFlow(false)
    val reauthSessionActive: StateFlow<Boolean> = _reauthSessionActive.asStateFlow()

    private val _lastReauthTimestamp = MutableStateFlow(0L)
    val lastReauthTimestamp: StateFlow<Long> = _lastReauthTimestamp.asStateFlow()

    private var reauthenticatedUserId: String? = null

    private var lastUserActivityTimestamp = System.currentTimeMillis()

    init {
        scope.launch {
            _currentUser
                .map { it?.id }
                .distinctUntilChanged()
                .collect { uid ->
                    persistActiveUserId(uid)
                }
        }
        scope.launch {
            try {
                syncInitialSecurityState()
                db.userDao().getAllUsers().collect { users ->
                    if (!_appLockEnabled.value && _pendingPinChangeUser.value == null) {
                        val mainAdmin = users.firstOrNull { it.id == "admin_user" && it.isActive }
                            ?: users.firstOrNull { it.role == UserRole.ADMIN.name && it.isActive }
                        if (mainAdmin != null && mainAdmin.pinHash.isBlank() && !mainAdmin.mustChangePin) {
                            _currentUser.value = mainAdmin
                            _isLocked.value = false
                            _selectedLoginUserId.value = mainAdmin.id
                            return@collect
                        }
                    }
                    val trackedId = _currentUser.value?.id ?: _pendingPinChangeUser.value?.id ?: return@collect
                    val updated = users.find { it.id == trackedId }
                    applyLiveUserUpdate(trackedId, updated)
                }
            } catch (_: Exception) {
                // Database may be closed in unit tests
            }
        }
    }

    private suspend fun persistActiveUserId(userId: String?) {
        try {
            db.syncDao().setActiveUserId(userId?.takeIf { it.isNotBlank() })
        } catch (_: Exception) {
            // Database may be closed in unit tests
        }
    }

    fun isAppLockEnabled(): Boolean = _appLockEnabled.value

    internal fun setCurrentUserForTesting(user: UserEntity?) {
        _currentUser.value = user
    }

    internal fun setAuthReadyForTesting(ready: Boolean) {
        _isAuthReady.value = ready
    }

    private val securityStateLock = Any()

    fun setAppLockEnabled(enabled: Boolean) {
        synchronized(securityStateLock) {
            securityPrefs.edit()
                .putBoolean(KEY_EXPLICITLY_DISABLED_BY_ADMIN, !enabled)
                .apply()
            setAppLockEnabledInternal(enabled)
        }
    }

    fun setAppLockEnabledInternal(enabled: Boolean) {
        synchronized(securityStateLock) {
            securityPrefs.edit()
                .putBoolean(KEY_APP_LOCK_ENABLED, enabled)
                .putBoolean(KEY_APP_LOCK_INITIALIZED, true)
                .apply()
            _appLockEnabled.value = enabled
        }
        if (!enabled) {
            biometricSettings.resetAllBiometrics()
        }
    }

    /**
     * Evaluates fresh install vs. upgrade on a device with existing data/users:
     * - Fresh install & empty database: appLockEnabled = false, main admin has no PIN and logs in directly.
     * - Upgrade with existing store data, >1 user, or any user with non-blank pinHash/mustChangePin:
     *   appLockEnabled = true to preserve existing protection.
     */
    suspend fun syncInitialSecurityState(markReadyIfEmpty: Boolean = false) {
        val users = db.userDao().getAllUsersList()
        val hasExistingData = hasAnyStoreOperationalData()
        if (users.isEmpty() && !hasExistingData) {
            // Database has not been seeded yet; wait until initializeCleanDatabase or user insertion
            if (markReadyIfEmpty) {
                _isAuthReady.value = true
            }
            return
        }
        val anyUserHasPin = users.any { it.pinHash.isNotBlank() || it.mustChangePin }
        val hasMultipleUsers = users.size > 1

        val shouldEnableLock = synchronized(securityStateLock) {
            val explicitPrefExists = securityPrefs.getBoolean(KEY_APP_LOCK_INITIALIZED, false) &&
                    securityPrefs.contains(KEY_APP_LOCK_ENABLED)

            val resolved = if (explicitPrefExists) {
                val saved = securityPrefs.getBoolean(KEY_APP_LOCK_ENABLED, false)
                // If a user with mustChangePin or default 1234 exists in DB and lock wasn't explicitly disabled after setup
                if (!saved && anyUserHasPin && !securityPrefs.getBoolean(KEY_EXPLICITLY_DISABLED_BY_ADMIN, false)) {
                    true
                } else {
                    saved
                }
            } else {
                hasExistingData || hasMultipleUsers || anyUserHasPin
            }

            securityPrefs.edit()
                .putBoolean(KEY_APP_LOCK_ENABLED, resolved)
                .putBoolean(KEY_APP_LOCK_INITIALIZED, true)
                .apply()
            _appLockEnabled.value = resolved
            resolved
        }

        if (!shouldEnableLock) {
            val mainAdmin = users.firstOrNull { it.id == "admin_user" && it.isActive }
                ?: users.firstOrNull { it.role == UserRole.ADMIN.name && it.isActive }
            if (mainAdmin != null) {
                val cleanAdmin = if (mainAdmin.mustChangePin || mainAdmin.pinHash.isNotBlank()) {
                    mainAdmin.copy(pinHash = "", pinSalt = "", pinCode = "", mustChangePin = false).also {
                        db.userDao().updateUser(it)
                    }
                } else {
                    mainAdmin
                }
                _pendingPinChangeUser.value = null
                _currentUser.value = cleanAdmin
                _isLocked.value = false
                _selectedLoginUserId.value = cleanAdmin.id
                persistActiveUserId(cleanAdmin.id)
            }
        } else {
            val current = _currentUser.value
            if (current != null && (current.mustChangePin || SecurityUtils.verifyPin("1234", current.pinSalt, current.pinHash))) {
                _currentUser.value = null
                _isLocked.value = true
                _pendingPinChangeUser.value = current.copy(mustChangePin = true)
                persistActiveUserId(null)
            } else if (current == null) {
                _isLocked.value = true
                persistActiveUserId(null)
            }
        }
        _isAuthReady.value = true
    }

    private suspend fun hasAnyStoreOperationalData(): Boolean {
        return try {
            db.productDao().hasAnyProduct() ||
                    db.saleDao().hasAnySale() ||
                    db.customerDao().hasAnyCustomer() ||
                    db.supplierDao().hasAnySupplier() ||
                    db.purchaseDao().hasAnyPurchase() ||
                    db.expenseDao().hasAnyExpense() ||
                    db.incomeDao().hasAnyIncome() ||
                    db.orderDao().hasAnyOrder()
        } catch (_: Exception) {
            false
        }
    }

    fun applyLiveUserUpdate(updated: UserEntity?) {
        val trackedId = _currentUser.value?.id ?: _pendingPinChangeUser.value?.id ?: updated?.id ?: return
        applyLiveUserUpdate(trackedId, updated)
    }

    fun applyLiveUserUpdate(currentId: String, updated: UserEntity?) {
        if (!_appLockEnabled.value && _pendingPinChangeUser.value == null) {
            if (updated != null && updated.id == currentId && !updated.mustChangePin && updated.pinHash.isBlank()) {
                _currentUser.value = updated
                _isLocked.value = false
                return
            }
        }
        if (_pendingPinChangeUser.value?.id == currentId && _currentUser.value == null) {
            if (updated == null || !updated.isActive) {
                biometricSettings.disableForUser(currentId)
                logout()
            } else if (updated.mustChangePin) {
                biometricSettings.disableForUser(updated.id)
                _pendingPinChangeUser.value = updated
                invalidateScreenReauth()
            }
            return
        }
        if (_currentUser.value?.id != currentId) return
        if (updated == null || !updated.isActive) {
            biometricSettings.disableForUser(currentId)
            logout()
        } else if (updated.mustChangePin) {
            setAppLockEnabledInternal(true)
            biometricSettings.disableForUser(updated.id)
            _currentUser.value = null
            _isLocked.value = true
            _pendingPinChangeUser.value = updated
            invalidateScreenReauth()
        } else {
            _currentUser.value = updated
        }
    }

    suspend fun syncSessionWithDatabase() {
        if (!_appLockEnabled.value && _pendingPinChangeUser.value == null) {
            val users = db.userDao().getAllUsersList()
            val mainAdmin = users.firstOrNull { it.id == "admin_user" && it.isActive }
                ?: users.firstOrNull { it.role == UserRole.ADMIN.name && it.isActive }
            if (mainAdmin != null && !mainAdmin.mustChangePin && mainAdmin.pinHash.isBlank()) {
                _currentUser.value = mainAdmin
                _isLocked.value = false
                _selectedLoginUserId.value = mainAdmin.id
                return
            }
        }
        val trackedId = _currentUser.value?.id ?: _pendingPinChangeUser.value?.id ?: return
        val updated = db.userDao().getUserById(trackedId)
        applyLiveUserUpdate(trackedId, updated)
    }

    fun updateActivity() {
        lastUserActivityTimestamp = System.currentTimeMillis()
    }

    fun checkInactivityAutoLock(inactivityMinutes: Int) {
        if (!_appLockEnabled.value) return
        if (inactivityMinutes <= 0 || _isLocked.value || _currentUser.value == null) return
        val idleMs = System.currentTimeMillis() - lastUserActivityTimestamp
        val thresholdMs = inactivityMinutes * 60 * 1000L
        if (idleMs >= thresholdMs) {
            lock()
        }
    }

    // ----------------------------------------------------
    // Persistent Lockout Management (Saved in SharedPreferences)
    // ----------------------------------------------------
    class LockoutTracker(
        private val prefs: SharedPreferences,
        private val prefix: String,
        private val timeProvider: () -> Long = { System.currentTimeMillis() }
    ) {
        fun isLockedOut(): Boolean {
            val until = prefs.getLong("${prefix}lockout_until", 0L)
            return timeProvider() < until
        }

        fun getRemainingLockoutSeconds(): Long {
            val until = prefs.getLong("${prefix}lockout_until", 0L)
            val diff = until - timeProvider()
            return if (diff > 0) (diff + 999) / 1000 else 0L
        }

        fun getFailedAttempts(): Int {
            return prefs.getInt("${prefix}failed_attempts", 0)
        }

        @Synchronized
        fun recordFailedAttempt(): Long {
            val currentAttempts = getFailedAttempts() + 1
            var lockoutDuration = prefs.getLong("${prefix}lockout_duration", 30L)
            if (lockoutDuration < 30L) lockoutDuration = 30L

            return if (currentAttempts >= 5) {
                val lockoutUntil = timeProvider() + (lockoutDuration * 1000)
                prefs.edit()
                    .putInt("${prefix}failed_attempts", 0)
                    .putLong("${prefix}lockout_until", lockoutUntil)
                    .putLong("${prefix}lockout_duration", lockoutDuration * 2)
                    .apply()
                lockoutDuration
            } else {
                prefs.edit()
                    .putInt("${prefix}failed_attempts", currentAttempts)
                    .apply()
                0L
            }
        }

        @Synchronized
        fun recordSuccess() {
            prefs.edit()
                .putInt("${prefix}failed_attempts", 0)
                .putLong("${prefix}lockout_until", 0L)
                .putLong("${prefix}lockout_duration", 30L)
                .apply()
        }
    }

    val loginLockout = LockoutTracker(prefs, "") { currentTimeProvider() }
    val delegationLockout = LockoutTracker(prefs, "admin_delegation_") { currentTimeProvider() }
    val reauthLockout = LockoutTracker(prefs, "screen_reauth_") { currentTimeProvider() }
    val recoveryLockout = LockoutTracker(prefs, "recovery_questions_") { currentTimeProvider() }

    fun isLockedOut(): Boolean = loginLockout.isLockedOut()
    fun getRemainingLockoutSeconds(): Long = loginLockout.getRemainingLockoutSeconds()

    fun isAdminDelegationLockedOut(): Boolean = delegationLockout.isLockedOut()
    fun getRemainingAdminDelegationLockoutSeconds(): Long = delegationLockout.getRemainingLockoutSeconds()

    fun isReauthLockedOut(): Boolean = reauthLockout.isLockedOut()
    fun getRemainingReauthLockoutSeconds(): Long = reauthLockout.getRemainingLockoutSeconds()

    fun isRecoveryLockedOut(): Boolean = recoveryLockout.isLockedOut()
    fun getRemainingRecoveryLockoutSeconds(): Long = recoveryLockout.getRemainingLockoutSeconds()

    /** يصفّر جميع عدّادات القفل المؤقت محلياً (يُستدعى بعد انضمام الجهاز الثانوي للمتجر). */
    fun clearAllLockouts() {
        loginLockout.recordSuccess()
        delegationLockout.recordSuccess()
        reauthLockout.recordSuccess()
        recoveryLockout.recordSuccess()
    }

    // ----------------------------------------------------
    // Recovery Questions & Optional App Lock Operations
    // ----------------------------------------------------
    fun hasRecoveryQuestions(userId: String = "admin_user"): Boolean {
        return getRecoveryQuestions(userId) != null
    }

    fun getRecoveryQuestions(userId: String = "admin_user"): RecoveryQuestionsConfig? {
        val q1 = securityPrefs.getString("recovery_q1_$userId", null)
            ?: securityPrefs.getString("recovery_q1_admin_user", null)
        val q2 = securityPrefs.getString("recovery_q2_$userId", null)
            ?: securityPrefs.getString("recovery_q2_admin_user", null)
        val h1 = securityPrefs.getString("recovery_h1_$userId", null)
            ?: securityPrefs.getString("recovery_h1_admin_user", null)
        val h2 = securityPrefs.getString("recovery_h2_$userId", null)
            ?: securityPrefs.getString("recovery_h2_admin_user", null)
        if (q1.isNullOrBlank() || q2.isNullOrBlank() || h1.isNullOrBlank() || h2.isNullOrBlank()) {
            return null
        }
        return RecoveryQuestionsConfig(question1 = q1, question2 = q2)
    }

    private fun saveRecoveryQuestionsInternal(
        userId: String,
        question1: String,
        answer1: String,
        question2: String,
        answer2: String
    ) {
        val salt1 = SecurityUtils.generateSalt()
        val hash1 = SecurityUtils.hashRecoveryAnswer(answer1, salt1)
        val salt2 = SecurityUtils.generateSalt()
        val hash2 = SecurityUtils.hashRecoveryAnswer(answer2, salt2)

        val editor = securityPrefs.edit()
        val idsToSave = setOf(userId, "admin_user")
        for (id in idsToSave) {
            editor.putString("recovery_q1_$id", question1.trim())
            editor.putString("recovery_s1_$id", salt1)
            editor.putString("recovery_h1_$id", hash1)
            editor.putString("recovery_q2_$id", question2.trim())
            editor.putString("recovery_s2_$id", salt2)
            editor.putString("recovery_h2_$id", hash2)
        }
        editor.apply()
    }

    private fun clearAllRecoveryQuestionsInternal() {
        val editor = securityPrefs.edit()
        securityPrefs.all.keys
            .filter {
                it.startsWith("recovery_q1_") ||
                        it.startsWith("recovery_s1_") ||
                        it.startsWith("recovery_h1_") ||
                        it.startsWith("recovery_q2_") ||
                        it.startsWith("recovery_s2_") ||
                        it.startsWith("recovery_h2_")
            }
            .forEach { editor.remove(it) }
        editor.apply()
    }

    fun hasPasswordResetNotice(): Boolean = !_passwordResetNotice.value.isNullOrBlank()

    fun dismissPasswordResetNotice() {
        securityPrefs.edit().remove(KEY_PASSWORD_RESET_NOTICE).apply()
        _passwordResetNotice.value = null
    }

    fun validatePinStrength(rawPin: String): Result<String> = Companion.validatePinStrength(rawPin)

    fun validateRecoveryQuestionsAndAnswers(
        question1: String,
        answer1: String,
        question2: String,
        answer2: String
    ): Result<Unit> {
        val q1 = question1.trim()
        val q2 = question2.trim()
        if (q1.isBlank() || q2.isBlank()) {
            return Result.failure(IllegalArgumentException("يرجى تحديد أو كتابة سؤالي الاسترداد"))
        }
        if (q1 == q2) {
            return Result.failure(IllegalArgumentException("يرجى اختيار أو كتابة سؤالين مختلفين"))
        }
        if (!SecurityUtils.isValidRecoveryAnswer(answer1) || !SecurityUtils.isValidRecoveryAnswer(answer2)) {
            return Result.failure(IllegalArgumentException("يجب ألا تقل إجابة كل سؤال عن 3 أحرف"))
        }
        return Result.success(Unit)
    }

    /**
     * يُستدعى فقط إذا حُذف المستخدم النشط أو عُطّل عبر المزامنة من جهاز آخر:
     * لا يمسح البصمة ولا النمط ولا يفرض تفعيل قفل التطبيق.
     */
    suspend fun onCurrentUserRemovedFromSync() {
        val current = _currentUser.value ?: return
        val dbUser = db.userDao().getUserById(current.id)
        if (dbUser != null && dbUser.isActive) {
            _currentUser.value = dbUser
            return
        }
        if (!_appLockEnabled.value) {
            val users = db.userDao().getAllUsersList()
            val fallbackAdmin = users.firstOrNull { it.id == "admin_user" && it.isActive }
                ?: users.firstOrNull { it.role == UserRole.ADMIN.name && it.isActive }
            if (fallbackAdmin != null && fallbackAdmin.pinHash.isBlank() && !fallbackAdmin.mustChangePin) {
                _currentUser.value = fallbackAdmin
                _isLocked.value = false
                _selectedLoginUserId.value = fallbackAdmin.id
                return
            }
        }
        logout()
    }

    suspend fun enableAppLock(
        newPin: String,
        question1: String,
        answer1: String,
        question2: String,
        answer2: String
    ): Result<UserEntity> = enableAppLock(
        newPin = newPin,
        confirmPin = newPin,
        question1 = question1,
        answer1 = answer1,
        question2 = question2,
        answer2 = answer2
    )

    suspend fun enableAppLock(
        newPin: String,
        confirmPin: String,
        question1: String,
        answer1: String,
        question2: String,
        answer2: String
    ): Result<UserEntity> {
        if (newPin.trim() != confirmPin.trim()) {
            return Result.failure(IllegalArgumentException("تأكيد الرقم السري غير مطابق"))
        }
        val validPinRes = validatePinStrength(newPin)
        if (validPinRes.isFailure) {
            return Result.failure(validPinRes.exceptionOrNull()!!)
        }
        val pin = validPinRes.getOrThrow()

        val validQaRes = validateRecoveryQuestionsAndAnswers(question1, answer1, question2, answer2)
        if (validQaRes.isFailure) {
            return Result.failure(validQaRes.exceptionOrNull()!!)
        }

        val users = db.userDao().getAllUsersList()
        val targetAdmin = _currentUser.value?.takeIf { it.role == UserRole.ADMIN.name && it.isActive }
            ?: users.firstOrNull { it.id == "admin_user" && it.isActive }
            ?: users.firstOrNull { it.role == UserRole.ADMIN.name && it.isActive }
            ?: return Result.failure(IllegalStateException("لا يوجد حساب مدير نشط لتفعيل الحماية"))

        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin(pin, salt)
        val updatedAdmin = targetAdmin.copy(
            pinCode = "",
            pinSalt = salt,
            pinHash = hash,
            mustChangePin = false,
            updatedAt = maxOf(currentTimeProvider(), targetAdmin.updatedAt + 1L)
        )
        db.userDao().updateUser(updatedAdmin)

        saveRecoveryQuestionsInternal(updatedAdmin.id, question1, answer1, question2, answer2)

        securityPrefs.edit()
            .putBoolean(KEY_APP_LOCK_ENABLED, true)
            .putBoolean(KEY_APP_LOCK_INITIALIZED, true)
            .putBoolean(KEY_EXPLICITLY_DISABLED_BY_ADMIN, false)
            .apply()
        _appLockEnabled.value = true

        _pendingPinChangeUser.value = null
        _currentUser.value = updatedAdmin
        _isLocked.value = false
        _selectedLoginUserId.value = updatedAdmin.id
        persistActiveUserId(updatedAdmin.id)
        reauthenticatedUserId = updatedAdmin.id
        _lastReauthTimestamp.value = currentTimeProvider()
        _reauthSessionActive.value = true
        updateActivity()

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = updatedAdmin.id,
                userName = updatedAdmin.fullName,
                action = "تفعيل كلمة المرور",
                details = "تم تفعيل حماية التطبيق بكلمة مرور وضبط أسئلة الاسترداد للمدير ${updatedAdmin.fullName}"
            )
        )

        return Result.success(updatedAdmin)
    }

    suspend fun updateRecoveryQuestions(
        currentPin: String,
        question1: String,
        answer1: String,
        question2: String,
        answer2: String
    ): Result<Unit> {
        if (!_appLockEnabled.value) {
            return Result.failure(IllegalStateException("حماية كلمة المرور غير مفعلة حالياً"))
        }
        val validQaRes = validateRecoveryQuestionsAndAnswers(question1, answer1, question2, answer2)
        if (validQaRes.isFailure) {
            return Result.failure(validQaRes.exceptionOrNull()!!)
        }

        val adminRes = verifyAdminPin(currentPin.trim(), "تحديث أسئلة الاسترداد")
        if (adminRes.isFailure) {
            return Result.failure(adminRes.exceptionOrNull() ?: SecurityException("الرقم السري الحالي غير صحيح"))
        }
        val admin = adminRes.getOrThrow()

        saveRecoveryQuestionsInternal(admin.id, question1, answer1, question2, answer2)

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = admin.id,
                userName = admin.fullName,
                action = "تحديث أسئلة الاسترداد",
                details = "تم تحديث أسئلة الاسترداد لحساب المدير ${admin.fullName}"
            )
        )
        return Result.success(Unit)
    }

    suspend fun disableAppLock(currentPin: String): Result<Unit> {
        if (!_appLockEnabled.value) {
            return Result.success(Unit)
        }
        val adminRes = verifyAdminPin(currentPin.trim(), "إيقاف كلمة المرور وحماية التطبيق")
        if (adminRes.isFailure) {
            return Result.failure(adminRes.exceptionOrNull() ?: SecurityException("الرقم السري الحالي غير صحيح"))
        }
        val admin = adminRes.getOrThrow()

        // Clear PIN on admin accounts so main admin has no PIN
        val allUsers = db.userDao().getAllUsersList()
        var mainAdmin: UserEntity? = null
        for (u in allUsers) {
            if (u.role == UserRole.ADMIN.name || u.id == admin.id) {
                val cleared = u.copy(pinCode = "", pinHash = "", pinSalt = "", mustChangePin = false)
                db.userDao().updateUser(cleared)
                if (cleared.id == "admin_user" || mainAdmin == null) {
                    mainAdmin = cleared
                }
            }
        }
        val activeMainAdmin = mainAdmin ?: admin.copy(pinCode = "", pinHash = "", pinSalt = "", mustChangePin = false)

        clearAllRecoveryQuestionsInternal()
        biometricSettings.resetAllBiometrics()
        invalidateScreenReauth()

        securityPrefs.edit()
            .putBoolean(KEY_APP_LOCK_ENABLED, false)
            .putBoolean(KEY_APP_LOCK_INITIALIZED, true)
            .putBoolean(KEY_EXPLICITLY_DISABLED_BY_ADMIN, true)
            .putBoolean(KEY_SKIP_SCREEN_REAUTH, false)
            .remove(KEY_PASSWORD_RESET_NOTICE)
            .apply()
        _appLockEnabled.value = false
        _skipScreenReauthAfterUnlock.value = false
        _passwordResetNotice.value = null

        _pendingPinChangeUser.value = null
        _currentUser.value = activeMainAdmin
        _isLocked.value = false
        _selectedLoginUserId.value = activeMainAdmin.id
        persistActiveUserId(activeMainAdmin.id)
        updateActivity()

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = activeMainAdmin.id,
                userName = activeMainAdmin.fullName,
                action = "إيقاف كلمة المرور",
                details = "تم إيقاف حماية التطبيق بكلمة مرور وحذف الرقم السري وأسئلة الاسترداد والبصمات"
            )
        )

        return Result.success(Unit)
    }

    suspend fun resetAdminPinWithRecovery(
        answer1: String,
        answer2: String,
        newPin: String
    ): Result<UserEntity> = resetAdminPinWithRecovery(
        userId = "admin_user",
        answer1 = answer1,
        answer2 = answer2,
        newPin = newPin,
        confirmPin = newPin
    )

    suspend fun resetAdminPinWithRecovery(
        userId: String,
        answer1: String,
        answer2: String,
        newPin: String,
        confirmPin: String = newPin
    ): Result<UserEntity> {
        if (!_appLockEnabled.value) {
            return Result.failure(IllegalStateException("حماية كلمة المرور غير مفعلة"))
        }
        if (isRecoveryLockedOut()) {
            val remaining = getRemainingRecoveryLockoutSeconds()
            return Result.failure(
                IllegalStateException("تم قفل استرداد كلمة المرور مؤقتاً لتكرار الخطأ. انتظر $remaining ثانية")
            )
        }

        val user = db.userDao().getUserById(userId)
            ?: return Result.failure(IllegalArgumentException("المستخدم غير موجود"))

        if (!user.isActive) {
            return Result.failure(SecurityException("حساب المستخدم معطل حالياً"))
        }

        if (user.role != UserRole.ADMIN.name) {
            return Result.failure(SecurityException("اطلب من المدير إعادة تعيين رقمك"))
        }

        val s1 = securityPrefs.getString("recovery_s1_${user.id}", null)
            ?: securityPrefs.getString("recovery_s1_admin_user", null)
        val h1 = securityPrefs.getString("recovery_h1_${user.id}", null)
            ?: securityPrefs.getString("recovery_h1_admin_user", null)
        val s2 = securityPrefs.getString("recovery_s2_${user.id}", null)
            ?: securityPrefs.getString("recovery_s2_admin_user", null)
        val h2 = securityPrefs.getString("recovery_h2_${user.id}", null)
            ?: securityPrefs.getString("recovery_h2_admin_user", null)

        if (s1.isNullOrBlank() || h1.isNullOrBlank() || s2.isNullOrBlank() || h2.isNullOrBlank()) {
            return Result.failure(
                IllegalStateException("لم يتم ضبط أسئلة استرداد؛ اطلب مساعدة مدير آخر أو استعد نسخة احتياطية")
            )
        }

        val isAns1Valid = SecurityUtils.verifyRecoveryAnswer(answer1, s1, h1)
        val isAns2Valid = SecurityUtils.verifyRecoveryAnswer(answer2, s2, h2)

        if (!isAns1Valid || !isAns2Valid) {
            val lockedSec = recoveryLockout.recordFailedAttempt()
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = user.id,
                    userName = user.fullName,
                    action = "محاولة استرداد كلمة مرور فاشلة",
                    details = if (lockedSec > 0) {
                        "فشل التحقق من إجابات الاسترداد وتفعيل قفل الاسترداد لمدة $lockedSec ثانية"
                    } else {
                        "فشل التحقق من إجابات الاسترداد"
                    }
                )
            )
            return if (lockedSec > 0) {
                Result.failure(
                    SecurityException("الإجابات غير صحيحة. تم تجاوز 5 محاولات خاطئة وقفل الاسترداد لمدة $lockedSec ثانية")
                )
            } else {
                Result.failure(SecurityException("الإجابات غير صحيحة"))
            }
        }

        if (newPin.trim() != confirmPin.trim()) {
            return Result.failure(IllegalArgumentException("تأكيد الرقم السري غير مطابق"))
        }
        val validPinRes = validatePinStrength(newPin)
        if (validPinRes.isFailure) {
            return Result.failure(validPinRes.exceptionOrNull()!!)
        }
        val pin = validPinRes.getOrThrow()

        recoveryLockout.recordSuccess()
        loginLockout.recordSuccess()

        val newSalt = SecurityUtils.generateSalt()
        val newHash = SecurityUtils.hashPin(pin, newSalt)
        val updatedUser = user.copy(
            pinCode = "",
            pinSalt = newSalt,
            pinHash = newHash,
            mustChangePin = false,
            updatedAt = maxOf(currentTimeProvider(), user.updatedAt + 1L)
        )
        db.userDao().updateUser(updatedUser)

        // Disable all biometrics on recovery PIN reset
        biometricSettings.resetAllBiometrics()

        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(currentTimeProvider()))
        val noticeText = "تم تغيير كلمة المرور بتاريخ $dateStr"
        securityPrefs.edit().putString(KEY_PASSWORD_RESET_NOTICE, noticeText).apply()
        _passwordResetNotice.value = noticeText

        _pendingPinChangeUser.value = null
        _currentUser.value = updatedUser
        _isLocked.value = false
        _selectedLoginUserId.value = updatedUser.id
        persistActiveUserId(updatedUser.id)
        updateActivity()

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = updatedUser.id,
                userName = updatedUser.fullName,
                action = "استرداد كلمة المرور بأسئلة الأمان",
                details = "تمت إعادة تعيين كلمة المرور للمدير ${updatedUser.fullName} عبر أسئلة الاسترداد وإيقاف البصمة"
            )
        )

        return Result.success(updatedUser)
    }

    // ----------------------------------------------------
    // Core Auth Operations
    // ----------------------------------------------------
    private suspend fun recordFailedCredentialAttempt(
        user: UserEntity,
        invalidMessagePrefix: String,
        auditShortDetail: String
    ): Result<UserEntity> {
        val lockedSec = loginLockout.recordFailedAttempt()
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = user.id,
                userName = user.fullName,
                action = "محاولة دخول فاشلة",
                details = if (lockedSec > 0) "$auditShortDetail وتفعيل قفل الأمان لمدة $lockedSec ثانية" else auditShortDetail
            )
        )
        return if (lockedSec > 0) {
            Result.failure(IllegalStateException("$invalidMessagePrefix. تم تجاوز 5 محاولات خاطئة. تم قفل النظام لمدة $lockedSec ثانية."))
        } else {
            val attemptsLeft = 5 - loginLockout.getFailedAttempts()
            Result.failure(SecurityException("$invalidMessagePrefix. متبقي $attemptsLeft محاولات قبل القفل."))
        }
    }

    private suspend fun completeCredentialSessionAndAudit(
        user: UserEntity,
        action: String = "تسجيل دخول",
        details: String = "تم تسجيل الدخول بنجاح للمستخدم ${user.fullName} (${user.role})"
    ): Result<UserEntity> {
        loginLockout.recordSuccess()
        _pendingPinChangeUser.value = null
        _currentUser.value = user
        _isLocked.value = false
        _selectedLoginUserId.value = user.id
        saveLastSuccessfulLoginUserId(user.id)
        persistActiveUserId(user.id)
        updateActivity()

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = user.id,
                userName = user.fullName,
                action = action,
                details = details
            )
        )
        return Result.success(user)
    }

    suspend fun login(userId: String, pin: String): Result<UserEntity> {
        if (isLockedOut()) {
            val remaining = getRemainingLockoutSeconds()
            return Result.failure(IllegalStateException("تم قفل تسجيل الدخول مؤقتاً لتكرار الخطأ. انتظر $remaining ثانية"))
        }

        val user = db.userDao().getUserById(userId)
            ?: return Result.failure(IllegalArgumentException("المستخدم غير موجود"))

        if (!user.isActive) {
            biometricSettings.disableForUser(user.id)
            return Result.failure(SecurityException("حساب المستخدم معطل حالياً"))
        }

        if (user.pinHash.isNotBlank() && !_appLockEnabled.value) {
            setAppLockEnabledInternal(true)
        }

        if (user.pinHash.isBlank() || user.pinSalt.isBlank()) {
            return Result.failure(IllegalStateException("اطلب من المدير تعيين رقمك"))
        }

        val normalizedPin = com.example.util.PhoneNumberFormatter.normalizeArabicDigits(pin).trim()
        val isValid = SecurityUtils.verifyPin(normalizedPin, user.pinSalt, user.pinHash)
        if (!isValid) {
            return recordFailedCredentialAttempt(
                user = user,
                invalidMessagePrefix = "رمز PIN غير صحيح",
                auditShortDetail = "محاولة إدخال رمز PIN خاطئ"
            )
        }

        loginLockout.recordSuccess()

        // Mandatory PIN change gate: do NOT set currentUser and do NOT unlock before changePin succeeds
        if (user.mustChangePin || normalizedPin == "1234") {
            setAppLockEnabledInternal(true)
            biometricSettings.disableForUser(user.id)
            val pendingUser = if (!user.mustChangePin) {
                user.copy(mustChangePin = true).also { db.userDao().updateUser(it) }
            } else {
                user
            }
            _currentUser.value = null
            _isLocked.value = true
            _pendingPinChangeUser.value = pendingUser
            _selectedLoginUserId.value = pendingUser.id
            return Result.failure(IllegalStateException("يجب تغيير رمز PIN الافتراضي أو المؤقت قبل الدخول"))
        }

        return completeCredentialSessionAndAudit(user)
    }

    suspend fun loginWithPattern(userId: String, pattern: List<Int>): Result<UserEntity> {
        if (isLockedOut()) {
            val remaining = getRemainingLockoutSeconds()
            return Result.failure(IllegalStateException("تم قفل تسجيل الدخول مؤقتاً لتكرار الخطأ. انتظر $remaining ثانية"))
        }

        val user = db.userDao().getUserById(userId)
            ?: return Result.failure(IllegalArgumentException("المستخدم غير موجود"))

        if (!user.isActive) {
            biometricSettings.disableForUser(user.id)
            return Result.failure(SecurityException("حساب المستخدم معطل حالياً"))
        }

        if (user.pinHash.isNotBlank() && !_appLockEnabled.value) {
            setAppLockEnabledInternal(true)
        }

        if (user.mustChangePin || SecurityUtils.verifyPin("1234", user.pinSalt, user.pinHash)) {
            setAppLockEnabledInternal(true)
            biometricSettings.disableForUser(user.id)
            return Result.failure(SecurityException("يجب تغيير رمز PIN الافتراضي أو المؤقت قبل الدخول بالنقش"))
        }

        if (!biometricSettings.hasPatternForUser(user.id)) {
            return Result.failure(SecurityException("النقش غير مفعّل لهذا المستخدم"))
        }

        if (pattern.size < com.example.ui.components.PatternLockUtils.MIN_PATTERN_DOTS) {
            return recordFailedCredentialAttempt(
                user = user,
                invalidMessagePrefix = "${com.example.ui.components.PatternLockUtils.MSG_PATTERN_TOO_SHORT} - ${com.example.ui.components.PatternLockUtils.MSG_PATTERN_INVALID}",
                auditShortDetail = "محاولة إدخال نقش قصير أو خاطئ"
            )
        }

        val isValid = biometricSettings.verifyPatternForUser(user.id, pattern)
        if (!isValid) {
            return recordFailedCredentialAttempt(
                user = user,
                invalidMessagePrefix = com.example.ui.components.PatternLockUtils.MSG_PATTERN_INVALID,
                auditShortDetail = "محاولة إدخال نقش خاطئ"
            )
        }

        return completeCredentialSessionAndAudit(
            user = user,
            action = "تسجيل دخول",
            details = "تم تسجيل الدخول بالنقش بنجاح للمستخدم ${user.fullName} (${user.role})"
        )
    }

    suspend fun unlockWithPattern(pattern: List<Int>): Result<UserEntity> {
        val current = _currentUser.value ?: _pendingPinChangeUser.value
            ?: return Result.failure(IllegalStateException("لا يوجد مستخدم حالي مفتوح"))
        return loginWithPattern(current.id, pattern)
    }

    /**
     * Biometric Login: failing or cancelling biometric NEVER increments PIN lockout attempts.
     */
    suspend fun loginWithBiometric(
        userId: String,
        capability: BiometricCapability = BiometricCapability.STRONG_AVAILABLE
    ): Result<UserEntity> {
        val userCheck = db.userDao().getUserById(userId)
        if (!_appLockEnabled.value && !securityPrefs.getBoolean(KEY_EXPLICITLY_DISABLED_BY_ADMIN, false) && userCheck?.pinHash?.isNotBlank() == true) {
            setAppLockEnabledInternal(true)
        }
        if (!_appLockEnabled.value) {
            return Result.failure(SecurityException("لا يمكن استخدام البصمة بينما حماية كلمة المرور غير مفعلة"))
        }
        if (capability == BiometricCapability.STRONG_AVAILABLE) {
            val cipherRes = biometricSettings.prepareCryptoCipher()
            if (cipherRes is CipherResult.KeyInvalidated) {
                return loginWithBiometric(userId, BiometricAuthResult.KeyInvalidated(cipherRes.message), capability)
            }
        }
        return loginWithBiometric(userId, BiometricAuthResult.Success, capability)
    }

    suspend fun loginWithBiometric(
        userId: String,
        authResult: BiometricAuthResult,
        capability: BiometricCapability = BiometricCapability.STRONG_AVAILABLE
    ): Result<UserEntity> {
        val user = db.userDao().getUserById(userId)
            ?: return Result.failure(IllegalArgumentException("المستخدم غير موجود"))

        if (!_appLockEnabled.value && !securityPrefs.getBoolean(KEY_EXPLICITLY_DISABLED_BY_ADMIN, false) && user.pinHash.isNotBlank()) {
            setAppLockEnabledInternal(true)
        }
        if (!_appLockEnabled.value) {
            return Result.failure(SecurityException("لا يمكن استخدام البصمة بينما حماية كلمة المرور غير مفعلة"))
        }

        when (authResult) {
            is BiometricAuthResult.KeyInvalidated -> {
                biometricSettings.disableBiometricForAllUsers(authResult.message)
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = user.id,
                        userName = user.fullName,
                        action = "إيقاف البصمة لتغير بصمات الجهاز",
                        details = authResult.message
                    )
                )
                return Result.failure(SecurityException(authResult.message))
            }
            is BiometricAuthResult.Failed -> {
                return Result.failure(SecurityException(authResult.message))
            }
            is BiometricAuthResult.Cancelled -> {
                return Result.failure(IllegalStateException(authResult.message))
            }
            is BiometricAuthResult.Error -> {
                return Result.failure(IllegalStateException(authResult.message))
            }
            is BiometricAuthResult.Success -> Unit
        }

        if (!user.isActive) {
            biometricSettings.disableBiometricForUser(user.id)
            if (_currentUser.value?.id == user.id) {
                logout()
            }
            return Result.failure(SecurityException("حساب المستخدم معطل حالياً"))
        }

        if (user.mustChangePin || SecurityUtils.verifyPin("1234", user.pinSalt, user.pinHash)) {
            biometricSettings.disableBiometricForUser(user.id)
            if (_currentUser.value?.id == user.id) {
                _currentUser.value = null
            }
            _isLocked.value = true
            return Result.failure(SecurityException("يجب تغيير رمز PIN الافتراضي أولاً قبل استخدام البصمة"))
        }

        if (!biometricSettings.isGlobalBiometricEnabled() || !biometricSettings.isBiometricEnabledForUser(user.id)) {
            return Result.failure(SecurityException("الدخول بالبصمة غير مفعّل لهذا المستخدم"))
        }

        if (capability == BiometricCapability.WEAK_ONLY && !biometricSettings.isUserEligibleForWeakBiometric(user)) {
            return Result.failure(
                SecurityException("لا يُسمح بالمصادقة الحيوية الضعيفة (الوجه) للمدير أو أصحاب الصلاحيات الحساسة")
            )
        }

        if (capability == BiometricCapability.NONE_ENROLLED || capability == BiometricCapability.UNAVAILABLE) {
            return Result.failure(SecurityException("المصادقة الحيوية غير متاحة على هذا الجهاز"))
        }

        _pendingPinChangeUser.value = null
        _currentUser.value = user
        _isLocked.value = false
        _selectedLoginUserId.value = user.id
        saveLastSuccessfulLoginUserId(user.id)
        persistActiveUserId(user.id)
        updateActivity()

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = user.id,
                userName = user.fullName,
                action = "تسجيل دخول بالبصمة",
                details = "تم تسجيل الدخول بالبصمة بنجاح للمستخدم ${user.fullName} (${user.role})"
            )
        )

        return Result.success(user)
    }

    suspend fun enableBiometricForUser(
        targetUser: UserEntity,
        adminUser: UserEntity,
        capability: BiometricCapability = BiometricCapability.STRONG_AVAILABLE
    ): Result<Unit> {
        if (!_appLockEnabled.value && !securityPrefs.getBoolean(KEY_EXPLICITLY_DISABLED_BY_ADMIN, false) &&
            (targetUser.pinHash.isNotBlank() || adminUser.pinHash.isNotBlank())
        ) {
            setAppLockEnabledInternal(true)
        }
        if (!_appLockEnabled.value) {
            return Result.failure(IllegalStateException("لا يمكن تفعيل البصمة إلا بعد تفعيل كلمة المرور للتطبيق"))
        }
        if (!biometricSettings.isGlobalBiometricEnabled()) {
            return Result.failure(IllegalStateException("الدخول بالبصمة معطّل من إعدادات التطبيق العامة"))
        }
        if (!targetUser.isActive) {
            return Result.failure(IllegalStateException("لا يمكن تفعيل البصمة لحساب معطّل"))
        }
        if (targetUser.mustChangePin) {
            return Result.failure(IllegalStateException("يجب على المستخدم تغيير رمز PIN المؤقت أولاً قبل تفعيل البصمة"))
        }
        if (capability == BiometricCapability.WEAK_ONLY && !biometricSettings.isUserEligibleForWeakBiometric(targetUser)) {
            return Result.failure(
                SecurityException("لا يُسمح بتفعيل المصادقة الحيوية الضعيفة (الوجه) للمدير أو لحساب يملك صلاحيات حساسة")
            )
        }
        biometricSettings.setBiometricEnabledForUser(targetUser.id, true)
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = adminUser.id,
                userName = adminUser.fullName,
                action = "تفعيل الدخول بالبصمة",
                details = "تم تفعيل الدخول بالبصمة للمستخدم ${targetUser.fullName} (${targetUser.username})"
            )
        )
        return Result.success(Unit)
    }

    suspend fun enableBiometricForUser(
        targetUserId: String,
        adminPin: String,
        capability: BiometricCapability = BiometricCapability.STRONG_AVAILABLE
    ): Result<Unit> {
        return enableBiometricForUser(targetUserId, adminPin, BiometricAuthResult.Success, capability)
    }

    /**
     * Enables biometric login for a specific user after:
     * 1. Verifying appLockEnabled is true
     * 2. Verifying manager PIN
     * 3. Checking user eligibility (active, not mustChangePin, weak biometric restriction)
     * 4. Succeeding one biometric prompt
     */
    suspend fun enableBiometricForUser(
        targetUserId: String,
        adminPin: String,
        biometricResult: BiometricAuthResult,
        capability: BiometricCapability = BiometricCapability.STRONG_AVAILABLE
    ): Result<Unit> {
        val targetUser = db.userDao().getUserById(targetUserId)
            ?: return Result.failure(IllegalArgumentException("المستخدم غير موجود"))

        if (!_appLockEnabled.value && !securityPrefs.getBoolean(KEY_EXPLICITLY_DISABLED_BY_ADMIN, false) && targetUser.pinHash.isNotBlank()) {
            setAppLockEnabledInternal(true)
        }
        if (!_appLockEnabled.value) {
            return Result.failure(IllegalStateException("لا يمكن تفعيل البصمة إلا بعد تفعيل كلمة المرور للتطبيق"))
        }
        if (!biometricSettings.isGlobalBiometricEnabled()) {
            return Result.failure(IllegalStateException("الدخول بالبصمة معطّل من إعدادات التطبيق العامة"))
        }

        if (!targetUser.isActive) {
            return Result.failure(IllegalStateException("لا يمكن تفعيل البصمة لحساب معطّل"))
        }

        if (targetUser.mustChangePin) {
            return Result.failure(IllegalStateException("يجب على المستخدم تغيير رمز PIN المؤقت أولاً قبل تفعيل البصمة"))
        }

        if (capability == BiometricCapability.NONE_ENROLLED || capability == BiometricCapability.UNAVAILABLE) {
            return Result.failure(IllegalStateException("المصادقة الحيوية غير متاحة أو غير مسجلة على هذا الجهاز"))
        }

        if (capability == BiometricCapability.WEAK_ONLY && !biometricSettings.isUserEligibleForWeakBiometric(targetUser)) {
            return Result.failure(
                SecurityException("لا يُسمح بتفعيل المصادقة الحيوية الضعيفة (الوجه) للمدير أو لحساب يملك صلاحيات حساسة")
            )
        }

        val adminRes = verifyAdminPin(adminPin, "تفعيل الدخول بالبصمة للمستخدم ${targetUser.fullName}")
        if (adminRes.isFailure) {
            return Result.failure(adminRes.exceptionOrNull() ?: SecurityException("فشل التحقق من رمز PIN للمدير"))
        }
        val adminUser = adminRes.getOrThrow()

        if (biometricResult is BiometricAuthResult.KeyInvalidated) {
            biometricSettings.disableBiometricForAllUsers(biometricResult.message)
            return Result.failure(SecurityException(biometricResult.message))
        }

        if (biometricResult !is BiometricAuthResult.Success) {
            return Result.failure(SecurityException("يلزم التحقق من البصمة بنجاح مرة واحدة لتأكيد التفعيل"))
        }

        biometricSettings.setBiometricEnabledForUser(targetUser.id, true)
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = adminUser.id,
                userName = adminUser.fullName,
                action = "تفعيل الدخول بالبصمة",
                details = "تم تفعيل الدخول بالبصمة للمستخدم ${targetUser.fullName} (${targetUser.username})"
            )
        )
        return Result.success(Unit)
    }

    suspend fun disableBiometricForUserWithAudit(
        targetUser: UserEntity,
        actor: UserEntity?,
        reason: String = "إيقاف يدوي"
    ) {
        disableBiometricForUserWithAudit(targetUser.id, actor, reason)
    }

    suspend fun disableBiometricForUserWithAudit(
        targetUserId: String,
        actor: UserEntity?,
        reason: String = "إيقاف يدوي"
    ) {
        val wasEnabled = biometricSettings.isBiometricEnabledForUser(targetUserId)
        biometricSettings.disableBiometricForUser(targetUserId)
        if (wasEnabled) {
            val targetUser = db.userDao().getUserById(targetUserId)
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor?.id ?: targetUserId,
                    userName = actor?.fullName ?: (targetUser?.fullName ?: "النظام"),
                    action = "إيقاف البصمة لمستخدم",
                    details = "تم إيقاف الدخول بالبصمة للمستخدم ${targetUser?.fullName ?: targetUserId} ($reason)"
                )
            )
        }
    }

    /**
     * Enables or disables weak biometric (face) authentication for ADMIN and privileged users.
     * Enabling requires that the current user is an active ADMIN and provides their own valid PIN.
     */
    suspend fun setAllowWeakAuthForPrivileged(
        enabled: Boolean,
        adminPin: String = ""
    ): Result<Unit> {
        val current = _currentUser.value
            ?: return Result.failure(SecurityException("يجب تسجيل الدخول بحساب مدير (ADMIN) أولاً"))
        val dbUser = db.userDao().getUserById(current.id) ?: current
        if (!dbUser.isActive || dbUser.role != UserRole.ADMIN.name) {
            return Result.failure(SecurityException("لا يُسمح بتغيير هذا الإعداد إلا لمدير النظام (ADMIN)"))
        }
        val res = biometricSettings.setAllowWeakAuthForPrivileged(enabled, dbUser, adminPin)
        if (res.isSuccess) {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = dbUser.id,
                    userName = dbUser.fullName,
                    action = if (enabled) "السماح بالوجه للصلاحيات الحساسة" else "منع الوجه للصلاحيات الحساسة",
                    details = if (enabled) {
                        "تم السماح بالمصادقة الحيوية الضعيفة (الوجه) للمدير وأصحاب الصلاحيات الحساسة"
                    } else {
                        "تم إيقاف المصادقة الحيوية الضعيفة (الوجه) للمدير وأصحاب الصلاحيات الحساسة"
                    }
                )
            )
        }
        return res
    }

    private suspend fun verifyPinForPatternChange(
        targetUser: UserEntity,
        pin: String,
        operationDescription: String
    ): Result<UserEntity> {
        if (delegationLockout.isLockedOut()) {
            val remaining = delegationLockout.getRemainingLockoutSeconds()
            return Result.failure(IllegalStateException("تم قفل التحقق مؤقتاً لتكرار الخطأ. انتظر $remaining ثانية"))
        }
        val cleanPin = com.example.util.PhoneNumberFormatter.normalizeArabicDigits(pin).trim()
        val matched: UserEntity? = when {
            cleanPin.isBlank() -> null
            SecurityUtils.verifyPin(cleanPin, targetUser.pinSalt, targetUser.pinHash) -> targetUser
            else -> db.userDao().getAllUsersList().firstOrNull {
                it.isActive && !it.mustChangePin && it.role == UserRole.ADMIN.name && SecurityUtils.verifyPin(cleanPin, it.pinSalt, it.pinHash)
            }
        }
        if (matched == null) {
            val lockedSec = delegationLockout.recordFailedAttempt()
            val actor = _currentUser.value
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor?.id ?: "unknown",
                    userName = actor?.fullName ?: "مستخدم غير مسجل",
                    action = "فشل تحقق PIN",
                    details = "محاولة PIN خاطئة لـ: $operationDescription" +
                            if (lockedSec > 0) " (تم تفعيل القفل لمدة $lockedSec ثانية)" else ""
                )
            )
            return if (lockedSec > 0) {
                Result.failure(IllegalStateException("رمز PIN الحالي غير صحيح. تم تجاوز 5 محاولات خاطئة. تم القفل لمدة $lockedSec ثانية."))
            } else {
                val attemptsLeft = 5 - delegationLockout.getFailedAttempts()
                Result.failure(SecurityException("رمز PIN الحالي غير صحيح. متبقي $attemptsLeft محاولات قبل القفل."))
            }
        }
        delegationLockout.recordSuccess()
        return Result.success(matched)
    }

    /**
     * Enrolls or updates an in-app pattern for [targetUserId] after verifying current PIN
     * (either the target user's own PIN or an active ADMIN's PIN) and confirming the pattern twice.
     */
    suspend fun setPatternForUser(
        targetUserId: String,
        currentPin: String,
        pattern: List<Int>,
        confirmPattern: List<Int> = pattern
    ): Result<Unit> {
        val targetUser = db.userDao().getUserById(targetUserId)
            ?: return Result.failure(IllegalArgumentException("المستخدم غير موجود"))
        if (!targetUser.isActive) {
            return Result.failure(SecurityException("لا يمكن تفعيل النقش لحساب معطّل"))
        }
        if (targetUser.mustChangePin || SecurityUtils.verifyPin("1234", targetUser.pinSalt, targetUser.pinHash)) {
            return Result.failure(SecurityException("يجب تغيير رمز PIN المؤقت أو الافتراضي أولاً قبل تفعيل النقش"))
        }
        if (targetUser.pinHash.isNotBlank() && !_appLockEnabled.value) {
            setAppLockEnabledInternal(true)
        }
        if (!_appLockEnabled.value) {
            return Result.failure(IllegalStateException("يجب تفعيل كلمة المرور للتطبيق أولاً قبل تفعيل النقش"))
        }

        val pinCheck = verifyPinForPatternChange(targetUser, currentPin, "تفعيل أو تحديث النقش: ${targetUser.fullName}")
        if (pinCheck.isFailure) {
            return Result.failure(pinCheck.exceptionOrNull() ?: SecurityException("رمز PIN الحالي غير صحيح"))
        }

        val validation = com.example.ui.components.PatternLockUtils.validatePattern(pattern)
        if (validation.isFailure) {
            return Result.failure(validation.exceptionOrNull()!!)
        }
        if (pattern != confirmPattern) {
            return Result.failure(IllegalArgumentException("النقشان غير متطابقين، يرجى رسم نفس النقش للتأكيد"))
        }

        val saveRes = biometricSettings.savePatternForUser(targetUser.id, pattern)
        if (saveRes.isFailure) {
            return saveRes
        }

        val actor = _currentUser.value ?: targetUser
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "تفعيل النقش",
                details = "تم تفعيل أو تحديث نقش الدخول للمستخدم ${targetUser.fullName}"
            )
        )
        return Result.success(Unit)
    }

    suspend fun removePatternForUser(
        targetUserId: String,
        currentPin: String
    ): Result<Unit> {
        val targetUser = db.userDao().getUserById(targetUserId)
            ?: return Result.failure(IllegalArgumentException("المستخدم غير موجود"))

        val pinCheck = verifyPinForPatternChange(targetUser, currentPin, "إلغاء النقش: ${targetUser.fullName}")
        if (pinCheck.isFailure) {
            return Result.failure(pinCheck.exceptionOrNull() ?: SecurityException("رمز PIN الحالي غير صحيح"))
        }

        biometricSettings.clearPatternForUser(targetUser.id)
        val actor = _currentUser.value ?: targetUser
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "إلغاء النقش",
                details = "تم إلغاء نقش الدخول للمستخدم ${targetUser.fullName}"
            )
        )
        return Result.success(Unit)
    }

    suspend fun changeOwnPin(oldPin: String, newPin: String): Result<Unit> {
        val current = _currentUser.value
            ?: return Result.failure(IllegalStateException("لا يوجد مستخدم مسجل حالياً"))
        val dbUser = db.userDao().getUserById(current.id)
            ?: return Result.failure(IllegalArgumentException("المستخدم غير موجود"))
        if (!SecurityUtils.verifyPin(oldPin.trim(), dbUser.pinSalt, dbUser.pinHash)) {
            return Result.failure(SecurityException("رمز PIN الحالي غير صحيح"))
        }
        return changePin(dbUser.id, newPin)
    }

    suspend fun unlock(pin: String): Result<UserEntity> {
        val current = _currentUser.value ?: _pendingPinChangeUser.value
            ?: return Result.failure(IllegalStateException("لا يوجد مستخدم حالي مفتوح"))
        return login(current.id, pin)
    }

    fun lock() {
        if (!_appLockEnabled.value && _pendingPinChangeUser.value == null) return
        val current = _currentUser.value
        if (current != null && current.mustChangePin) {
            _currentUser.value = null
            _pendingPinChangeUser.value = current
        }
        _isLocked.value = true
        invalidateScreenReauth()
    }

    fun switchUser(targetUserId: String? = null) {
        if (!_appLockEnabled.value && _pendingPinChangeUser.value == null) return
        _currentUser.value = null
        _isLocked.value = true
        _pendingPinChangeUser.value = null
        _selectedLoginUserId.value = targetUserId ?: _lastLoginUserId.value
        invalidateScreenReauth()
    }

    fun logout() {
        _currentUser.value = null
        _isLocked.value = true
        _pendingPinChangeUser.value = null
        _selectedLoginUserId.value = _lastLoginUserId.value
        invalidateScreenReauth()
    }

    // ----------------------------------------------------
    // Screen Re-Authentication (إعادة التحقق للشاشات الحساسة: الإعدادات والنسخ الاحتياطي)
    // ----------------------------------------------------
    fun invalidateScreenReauth() {
        _reauthSessionActive.value = false
        _lastReauthTimestamp.value = 0L
        reauthenticatedUserId = null
    }

    fun isSkipScreenReauthEnabled(): Boolean = _skipScreenReauthAfterUnlock.value

    suspend fun enableSkipScreenReauthWithPin(pin: String): Result<Unit> {
        if (!_appLockEnabled.value) {
            return Result.failure(IllegalStateException("يجب تفعيل قفل التطبيق أولاً"))
        }
        val sessionUser = _currentUser.value
        if (sessionUser == null || _isLocked.value || _pendingPinChangeUser.value != null) {
            return Result.failure(IllegalStateException("لا توجد جلسة مستخدم نشطة"))
        }
        val dbUser = db.userDao().getUserById(sessionUser.id)
            ?: return Result.failure(IllegalArgumentException("المستخدم غير موجود"))
        if (!dbUser.isActive || dbUser.role != UserRole.ADMIN.name) {
            return Result.failure(SecurityException("المدير فقط يمكنه تغيير هذا الإعداد"))
        }
        if (dbUser.mustChangePin) {
            return Result.failure(SecurityException("يجب تغيير رمز PIN الإجباري أولاً"))
        }
        val verifyRes = reauthenticateWithPin(pin, "تفعيل الدخول المباشر للشاشات الحساسة")
        if (verifyRes.isFailure) {
            return Result.failure(verifyRes.exceptionOrNull() ?: SecurityException("رمز PIN غير صحيح"))
        }
        val verifiedAdmin = verifyRes.getOrThrow()
        if (!verifiedAdmin.isActive || verifiedAdmin.role != UserRole.ADMIN.name) {
            return Result.failure(SecurityException("المدير فقط يمكنه تغيير هذا الإعداد"))
        }
        synchronized(securityStateLock) {
            securityPrefs.edit().putBoolean(KEY_SKIP_SCREEN_REAUTH, true).apply()
            _skipScreenReauthAfterUnlock.value = true
        }
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = verifiedAdmin.id,
                userName = verifiedAdmin.fullName,
                action = "تفعيل الدخول المباشر للشاشات الحساسة",
                details = "قام المدير ${verifiedAdmin.fullName} بتفعيل عدم طلب كلمة المرور أو البصمة مرة أخرى بعد فتح التطبيق"
            )
        )
        return Result.success(Unit)
    }

    suspend fun enableSkipScreenReauthWithBiometric(
        authResult: BiometricAuthResult,
        capability: BiometricCapability = BiometricCapability.STRONG_AVAILABLE
    ): Result<Unit> {
        if (!_appLockEnabled.value) {
            return Result.failure(IllegalStateException("يجب تفعيل قفل التطبيق أولاً"))
        }
        val sessionUser = _currentUser.value
        if (sessionUser == null || _isLocked.value || _pendingPinChangeUser.value != null) {
            return Result.failure(IllegalStateException("لا توجد جلسة مستخدم نشطة"))
        }
        val dbUser = db.userDao().getUserById(sessionUser.id)
            ?: return Result.failure(IllegalArgumentException("المستخدم غير موجود"))
        if (!dbUser.isActive || dbUser.role != UserRole.ADMIN.name) {
            return Result.failure(SecurityException("المدير فقط يمكنه تغيير هذا الإعداد"))
        }
        if (dbUser.mustChangePin) {
            return Result.failure(SecurityException("يجب تغيير رمز PIN الإجباري أولاً"))
        }
        val verifyRes = reauthenticateWithBiometric(
            screenName = "تفعيل الدخول المباشر للشاشات الحساسة",
            authResult = authResult,
            capability = capability
        )
        if (verifyRes.isFailure) {
            return Result.failure(verifyRes.exceptionOrNull() ?: SecurityException("فشل التحقق بالبصمة"))
        }
        val verifiedAdmin = verifyRes.getOrThrow()
        if (!verifiedAdmin.isActive || verifiedAdmin.role != UserRole.ADMIN.name) {
            return Result.failure(SecurityException("المدير فقط يمكنه تغيير هذا الإعداد"))
        }
        synchronized(securityStateLock) {
            securityPrefs.edit().putBoolean(KEY_SKIP_SCREEN_REAUTH, true).apply()
            _skipScreenReauthAfterUnlock.value = true
        }
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = verifiedAdmin.id,
                userName = verifiedAdmin.fullName,
                action = "تفعيل الدخول المباشر للشاشات الحساسة",
                details = "قام المدير ${verifiedAdmin.fullName} بتفعيل عدم طلب كلمة المرور أو البصمة مرة أخرى بعد فتح التطبيق بالبصمة"
            )
        )
        return Result.success(Unit)
    }

    suspend fun disableSkipScreenReauth(): Result<Unit> {
        val sessionUser = _currentUser.value
        if (sessionUser == null || _isLocked.value || _pendingPinChangeUser.value != null) {
            return Result.failure(IllegalStateException("لا توجد جلسة مستخدم نشطة"))
        }
        val dbUser = db.userDao().getUserById(sessionUser.id)
            ?: return Result.failure(IllegalArgumentException("المستخدم غير موجود"))
        if (!dbUser.isActive || dbUser.role != UserRole.ADMIN.name) {
            return Result.failure(SecurityException("المدير فقط يمكنه تغيير هذا الإعداد"))
        }
        synchronized(securityStateLock) {
            securityPrefs.edit().putBoolean(KEY_SKIP_SCREEN_REAUTH, false).apply()
            _skipScreenReauthAfterUnlock.value = false
        }
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = dbUser.id,
                userName = dbUser.fullName,
                action = "إعادة تفعيل إعادة التحقق للشاشات الحساسة",
                details = "قام المدير ${dbUser.fullName} بإيقاف الدخول المباشر وإعادة تفعيل التحقق للشاشات الحساسة"
            )
        )
        return Result.success(Unit)
    }

    fun isScreenReauthenticated(nowMs: Long = currentTimeProvider()): Boolean {
        if (!_appLockEnabled.value) {
            return true
        }
        val current = _currentUser.value ?: return false
        if (!current.isActive || _isLocked.value || _pendingPinChangeUser.value != null || current.mustChangePin) {
            return false
        }
        if (_skipScreenReauthAfterUnlock.value) {
            return true
        }
        if (!_reauthSessionActive.value || reauthenticatedUserId != current.id) {
            return false
        }
        val windowMins = reauthWindowMinutes
        if (windowMins > 0L) {
            val elapsed = nowMs - _lastReauthTimestamp.value
            if (elapsed < 0L || elapsed > windowMins * 60_000L) {
                return false
            }
        }
        return true
    }

    suspend fun reauthenticateWithPin(
        pin: String,
        screenName: String = "الإعدادات / النسخ الاحتياطي"
    ): Result<UserEntity> {
        if (isReauthLockedOut()) {
            val remaining = getRemainingReauthLockoutSeconds()
            return Result.failure(IllegalStateException("تم قفل إعادة التحقق مؤقتاً لتكرار الخطأ. انتظر $remaining ثانية"))
        }

        val sessionUser = _currentUser.value
        if (sessionUser == null || _isLocked.value || _pendingPinChangeUser.value != null) {
            return Result.failure(IllegalStateException("لا توجد جلسة مستخدم نشطة لإعادة التحقق"))
        }

        val user = db.userDao().getUserById(sessionUser.id)
            ?: return Result.failure(IllegalArgumentException("المستخدم غير موجود"))

        if (!user.isActive) {
            logout()
            return Result.failure(SecurityException("حساب المستخدم معطل حالياً"))
        }

        if (user.mustChangePin || SecurityUtils.verifyPin("1234", user.pinSalt, user.pinHash)) {
            applyLiveUserUpdate(user.id, user.copy(mustChangePin = true))
            return Result.failure(SecurityException("يجب تغيير رمز PIN الافتراضي أولاً"))
        }

        val normalizedPin = com.example.util.PhoneNumberFormatter.normalizeArabicDigits(pin).trim()
        val isValid = SecurityUtils.verifyPin(normalizedPin, user.pinSalt, user.pinHash)
        if (!isValid) {
            val lockedSec = reauthLockout.recordFailedAttempt()
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = user.id,
                    userName = user.fullName,
                    action = "فشل إعادة التحقق",
                    details = if (lockedSec > 0) {
                        "محاولة PIN خاطئة لإعادة التحقق لفتح ($screenName) وتفعيل قفل التحقق لمدة $lockedSec ثانية"
                    } else {
                        "محاولة PIN خاطئة لإعادة التحقق لفتح ($screenName)"
                    }
                )
            )
            return if (lockedSec > 0) {
                Result.failure(IllegalStateException("تم تجاوز 5 محاولات خاطئة. تم قفل إعادة التحقق لمدة $lockedSec ثانية."))
            } else {
                val attemptsLeft = 5 - reauthLockout.getFailedAttempts()
                Result.failure(SecurityException("رمز PIN غير صحيح. متبقي $attemptsLeft محاولات قبل القفل."))
            }
        }

        reauthLockout.recordSuccess()
        reauthenticatedUserId = user.id
        _lastReauthTimestamp.value = currentTimeProvider()
        _reauthSessionActive.value = true
        updateActivity()

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = user.id,
                userName = user.fullName,
                action = "نجاح إعادة التحقق",
                details = "تمت إعادة التحقق بالرقم السري بنجاح لفتح ($screenName)"
            )
        )
        return Result.success(user)
    }

    suspend fun reauthenticateWithBiometric(
        screenName: String = "الإعدادات / النسخ الاحتياطي",
        capability: BiometricCapability = BiometricCapability.STRONG_AVAILABLE
    ): Result<UserEntity> {
        if (capability == BiometricCapability.STRONG_AVAILABLE) {
            val cipherRes = biometricSettings.prepareCryptoCipher()
            if (cipherRes is CipherResult.KeyInvalidated) {
                return reauthenticateWithBiometric(
                    screenName = screenName,
                    authResult = BiometricAuthResult.KeyInvalidated(cipherRes.message),
                    capability = capability
                )
            }
        }
        return reauthenticateWithBiometric(
            screenName = screenName,
            authResult = BiometricAuthResult.Success,
            capability = capability
        )
    }

    suspend fun reauthenticateWithBiometric(
        screenName: String = "الإعدادات / النسخ الاحتياطي",
        authResult: BiometricAuthResult,
        capability: BiometricCapability = BiometricCapability.STRONG_AVAILABLE
    ): Result<UserEntity> {
        val sessionUser = _currentUser.value
        if (sessionUser == null || _isLocked.value || _pendingPinChangeUser.value != null) {
            return Result.failure(IllegalStateException("لا توجد جلسة مستخدم نشطة لإعادة التحقق"))
        }

        val user = db.userDao().getUserById(sessionUser.id)
            ?: return Result.failure(IllegalArgumentException("المستخدم غير موجود"))

        when (authResult) {
            is BiometricAuthResult.KeyInvalidated -> {
                biometricSettings.disableBiometricForAllUsers(authResult.message)
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = user.id,
                        userName = user.fullName,
                        action = "إيقاف البصمة لتغير بصمات الجهاز",
                        details = authResult.message
                    )
                )
                return Result.failure(SecurityException(authResult.message))
            }
            is BiometricAuthResult.Failed -> {
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = user.id,
                        userName = user.fullName,
                        action = "فشل إعادة التحقق بالبصمة",
                        details = "لم يتم التعرف على البصمة عند محاولة فتح ($screenName)"
                    )
                )
                return Result.failure(SecurityException(authResult.message))
            }
            is BiometricAuthResult.Cancelled -> {
                return Result.failure(IllegalStateException(authResult.message))
            }
            is BiometricAuthResult.Error -> {
                return Result.failure(IllegalStateException(authResult.message))
            }
            is BiometricAuthResult.Success -> Unit
        }

        if (!user.isActive) {
            biometricSettings.disableBiometricForUser(user.id)
            logout()
            return Result.failure(SecurityException("حساب المستخدم معطل حالياً"))
        }

        if (user.mustChangePin || SecurityUtils.verifyPin("1234", user.pinSalt, user.pinHash)) {
            biometricSettings.disableBiometricForUser(user.id)
            applyLiveUserUpdate(user.id, user.copy(mustChangePin = true))
            return Result.failure(SecurityException("يجب تغيير رمز PIN الافتراضي أولاً قبل استخدام البصمة"))
        }

        if (!biometricSettings.isGlobalBiometricEnabled() || !biometricSettings.isBiometricEnabledForUser(user.id)) {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = user.id,
                    userName = user.fullName,
                    action = "فشل إعادة التحقق بالبصمة",
                    details = "رفض إعادة التحقق بالبصمة لفتح ($screenName) لأن البصمة غير مفعلة"
                )
            )
            return Result.failure(SecurityException("الدخول بالبصمة غير مفعّل لهذا المستخدم"))
        }

        if (capability == BiometricCapability.WEAK_ONLY && !biometricSettings.isUserEligibleForWeakBiometric(user)) {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = user.id,
                    userName = user.fullName,
                    action = "فشل إعادة التحقق بالبصمة",
                    details = "منع المصادقة الحيوية الضعيفة (الوجه) لفتح ($screenName) لحساب مدير أو ذي صلاحيات حساسة"
                )
            )
            return Result.failure(
                SecurityException("لا يُسمح بالمصادقة الحيوية الضعيفة (الوجه) للمدير أو أصحاب الصلاحيات الحساسة")
            )
        }

        if (capability == BiometricCapability.NONE_ENROLLED || capability == BiometricCapability.UNAVAILABLE) {
            return Result.failure(SecurityException("المصادقة الحيوية غير متاحة على هذا الجهاز"))
        }

        reauthenticatedUserId = user.id
        _lastReauthTimestamp.value = currentTimeProvider()
        _reauthSessionActive.value = true
        updateActivity()

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = user.id,
                userName = user.fullName,
                action = "نجاح إعادة التحقق بالبصمة",
                details = "تمت إعادة التحقق بالبصمة بنجاح لفتح ($screenName)"
            )
        )
        return Result.success(user)
    }

    // ----------------------------------------------------
    // Manager Delegation (تفويض مدير مع حماية التخمين وسجل تدقيق)
    // ----------------------------------------------------
    suspend fun verifyAdminPin(
        pin: String,
        operationDescription: String = "تفويض عملية حساسة"
    ): Result<UserEntity> {
        if (delegationLockout.isLockedOut()) {
            val remaining = delegationLockout.getRemainingLockoutSeconds()
            return Result.failure(IllegalStateException("تم قفل تفويض المدير مؤقتاً لتكرار الخطأ. انتظر $remaining ثانية"))
        }

        val admins = db.userDao().getAllUsersList()
            .filter { it.role == UserRole.ADMIN.name && it.isActive }

        if (admins.isEmpty()) {
            return Result.failure(IllegalStateException("لا يوجد حساب مدير نشط مسجل في النظام"))
        }

        val eligibleAdmins = admins.filter { !it.mustChangePin }
        if (eligibleAdmins.isEmpty()) {
            return Result.failure(SecurityException("يجب تغيير رمز PIN المؤقت للمدير أولاً قبل التفويض"))
        }

        val normalizedPin = com.example.util.PhoneNumberFormatter.normalizeArabicDigits(pin).trim()
        val matchedAdmin = eligibleAdmins.firstOrNull { SecurityUtils.verifyPin(normalizedPin, it.pinSalt, it.pinHash) }

        if (matchedAdmin == null) {
            val lockedSec = delegationLockout.recordFailedAttempt()
            val currentUserName = _currentUser.value?.fullName ?: "مستخدم غير مسجل"
            val currentUserId = _currentUser.value?.id ?: "unknown"

            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = currentUserId,
                    userName = currentUserName,
                    action = "فشل تفويض مدير",
                    details = "محاولة PIN خاطئة لتفويض: $operationDescription" +
                            if (lockedSec > 0) " (تم تفعيل قفل التفويض لمدة $lockedSec ثانية)" else ""
                )
            )

            return if (lockedSec > 0) {
                Result.failure(IllegalStateException("تم تجاوز 5 محاولات خاطئة. تم قفل تفويض المدير لمدة $lockedSec ثانية."))
            } else {
                val attemptsLeft = 5 - delegationLockout.getFailedAttempts()
                Result.failure(SecurityException("رمز PIN للمدير غير صحيح. متبقي $attemptsLeft محاولات قبل القفل."))
            }
        }

        // Success
        delegationLockout.recordSuccess()
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = matchedAdmin.id,
                userName = matchedAdmin.fullName,
                action = "موافقة تفويض مدير",
                details = "تم اعتماد تفويض: $operationDescription بواسطة المدير ${matchedAdmin.fullName}"
            )
        )

        return Result.success(matchedAdmin)
    }

    // ----------------------------------------------------
    // Change PIN (تغيير رمز PIN الإجباري أو الاختياري)
    // ----------------------------------------------------
    suspend fun changePin(userId: String, newPin: String): Result<Unit> {
        val validPinRes = validatePinStrength(newPin)
        if (validPinRes.isFailure) {
            return Result.failure(validPinRes.exceptionOrNull()!!)
        }
        val pin = validPinRes.getOrThrow()

        val user = db.userDao().getUserById(userId)
            ?: return Result.failure(IllegalArgumentException("المستخدم غير موجود"))

        if (!user.isActive) {
            return Result.failure(SecurityException("حساب المستخدم معطل حالياً"))
        }

        if (user.mustChangePin && user.pinHash.isNotBlank() && SecurityUtils.verifyPin(pin, user.pinSalt, user.pinHash)) {
            return Result.failure(IllegalArgumentException("لا يمكن استخدام نفس رمز PIN المؤقت أو القديم، الرجاء اختيار رمز جديد"))
        }

        val newSalt = SecurityUtils.generateSalt()
        val newHash = SecurityUtils.hashPin(pin, newSalt)

        val updatedUser = user.copy(
            pinCode = "", // Never store plaintext pin
            pinSalt = newSalt,
            pinHash = newHash,
            mustChangePin = false,
            updatedAt = maxOf(currentTimeProvider(), user.updatedAt + 1L)
        )
        db.userDao().updateUser(updatedUser)

        if (!_appLockEnabled.value) {
            setAppLockEnabledInternal(true)
        }

        // Changing PIN automatically disables biometric and pattern login for this user until re-enrolled
        disableBiometricForUserWithAudit(userId, updatedUser, "تغيير رمز PIN")
        biometricSettings.clearPatternForUser(userId)

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = user.id,
                userName = user.fullName,
                action = "تغيير رمز PIN",
                details = "تم تحديث رمز PIN للمستخدم ${user.fullName} بنجاح"
            )
        )

        val wasPendingLogin = _pendingPinChangeUser.value?.id == userId
        if (wasPendingLogin) {
            _pendingPinChangeUser.value = null
            _currentUser.value = updatedUser
            _isLocked.value = false
            _selectedLoginUserId.value = updatedUser.id
            persistActiveUserId(updatedUser.id)
            updateActivity()
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = updatedUser.id,
                    userName = updatedUser.fullName,
                    action = "تسجيل دخول",
                    details = "تم تسجيل الدخول بنجاح للمستخدم ${updatedUser.fullName} (${updatedUser.role})"
                )
            )
        } else if (_currentUser.value?.id == userId) {
            _currentUser.value = updatedUser
            persistActiveUserId(updatedUser.id)
        }

        return Result.success(Unit)
    }

    companion object {
        const val REAUTH_WINDOW_MINUTES = 2L
        const val SECURITY_PREFS_NAME = "matgari_security_prefs"
        const val LAST_LOGIN_PREFS_NAME = "matgari_last_login_user_prefs"
        const val KEY_LAST_LOGIN_USER_ID = "last_successful_login_user_id"
        const val KEY_APP_LOCK_ENABLED = "app_lock_enabled"
        const val KEY_APP_LOCK_INITIALIZED = "app_lock_initialized"
        const val KEY_EXPLICITLY_DISABLED_BY_ADMIN = "app_lock_explicitly_disabled"
        const val KEY_PASSWORD_RESET_NOTICE = "password_reset_notice"
        const val KEY_SKIP_SCREEN_REAUTH = "skip_screen_reauth_after_unlock"

        @Volatile
        private var instance: AuthManager? = null

        fun getInstance(
            context: Context,
            db: AppDatabase,
            deferInitialPrefsLoad: Boolean = false
        ): AuthManager {
            return instance ?: synchronized(this) {
                instance ?: AuthManager(
                    context = context.applicationContext,
                    db = db,
                    biometricSettings = BiometricSettingsManager.getInstance(
                        context = context.applicationContext,
                        deferInitialPrefsLoad = deferInitialPrefsLoad
                    ),
                    deferInitialPrefsLoad = deferInitialPrefsLoad
                ).also { instance = it }
            }
        }

        internal fun createForTesting(
            context: Context,
            db: AppDatabase,
            prefsSuffix: String = "",
            timeProvider: () -> Long = { System.currentTimeMillis() }
        ): AuthManager = AuthManager(
            context = context.applicationContext,
            db = db,
            prefsSuffix = prefsSuffix
        ).apply {
            currentTimeProvider = timeProvider
        }

        fun validatePinStrength(rawPin: String): Result<String> {
            val pin = com.example.util.PhoneNumberFormatter.normalizeArabicDigits(rawPin).trim()
            if (pin.length !in 4..8 || !pin.all { it in '0'..'9' }) {
                return Result.failure(IllegalArgumentException("رمز PIN يجب أن يتكون من 4 إلى 8 أرقام فقط"))
            }
            if (pin.toSet().size == 1) {
                return Result.failure(IllegalArgumentException("لا يمكن استخدام أرقام متكررة متطابقة كرمز PIN"))
            }
            val isAscending = pin.indices.drop(1).all { idx -> pin[idx] - pin[idx - 1] == 1 }
            val isDescending = pin.indices.drop(1).all { idx -> pin[idx - 1] - pin[idx] == 1 }
            val weakPins = setOf(
                "1234", "4321", "0123", "0000", "1111", "2222", "3333",
                "4444", "5555", "6666", "7777", "8888", "9999",
                "123456", "012345", "654321", "1122", "2211", "1212", "2121"
            )
            if (pin in weakPins || isAscending || isDescending) {
                return Result.failure(IllegalArgumentException("رمز PIN ضعيف جداً وسهل التخمين، الرجاء اختيار رمز أكثر أماناً"))
            }
            return Result.success(pin)
        }

        fun normalizeUsername(raw: String): String {
            val stripped = com.example.util.StoreSettingsValidator.stripDirectionalAndControlChars(raw)
            val asciiDigits = com.example.util.PhoneNumberFormatter.normalizeArabicDigits(stripped)
            return asciiDigits.filter { !it.isWhitespace() }.lowercase(Locale.ROOT)
        }

        fun validateUsername(raw: String): Result<String> {
            val normalized = normalizeUsername(raw)
            if (normalized.isEmpty()) {
                return Result.failure(IllegalArgumentException("يرجى إدخال اسم المستخدم"))
            }
            if (normalized.length > 60) {
                return Result.failure(IllegalArgumentException("اسم المستخدم يجب ألا يتجاوز 60 حرفاً"))
            }
            return Result.success(normalized)
        }

        fun createInstanceForTesting(
            context: Context,
            db: AppDatabase,
            biometricSettings: BiometricSettingsManager = BiometricSettingsManager.getInstance(context)
        ): AuthManager {
            return AuthManager(context.applicationContext, db, biometricSettings)
        }
    }
}

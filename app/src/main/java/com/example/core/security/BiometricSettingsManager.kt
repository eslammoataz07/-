package com.example.core.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import com.example.data.model.Permissions
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.components.PatternLockUtils
import com.example.util.SecurityUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

sealed class CipherResult {
    data class Ready(val cipher: Cipher?) : CipherResult()
    data class KeyInvalidated(val message: String) : CipherResult()
    data class Error(val message: String) : CipherResult()
}

interface KeystoreCipherProvider {
    fun getEncryptCipher(): CipherResult
    fun deleteKey()
}

class AndroidKeystoreCipherProvider : KeystoreCipherProvider {
    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "matgari_biometric_master_key"
        private const val TRANSFORMATION =
            "${KeyProperties.KEY_ALGORITHM_AES}/${KeyProperties.PURPOSE_ENCRYPT}/${KeyProperties.ENCRYPTION_PADDING_PKCS7}"
    }

    override fun getEncryptCipher(): CipherResult {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val secretKey = (keyStore.getKey(KEY_ALIAS, null) as? SecretKey) ?: generateSecretKey()
            val cipher = Cipher.getInstance("AES/CBC/PKCS7Padding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            CipherResult.Ready(cipher)
        } catch (e: KeyPermanentlyInvalidatedException) {
            deleteKey()
            CipherResult.KeyInvalidated(
                "تم تعديل البصمات المسجلة على الجهاز؛ تم إيقاف الدخول بالبصمة أمنيًا ويلزم الدخول برمز PIN"
            )
        } catch (e: Exception) {
            CipherResult.Error(e.message ?: "تعذر تهيئة مفتاح التشفير الحيوي")
        }
    }

    override fun deleteKey() {
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.deleteEntry(KEY_ALIAS)
            }
        } catch (_: Exception) {
        }
    }

    private fun generateSecretKey(): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val specBuilder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_CBC)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_PKCS7)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        keyGenerator.init(specBuilder.build())
        return keyGenerator.generateKey()
    }
}

class BiometricSettingsManager(
    context: Context,
    private var cipherProvider: KeystoreCipherProvider = AndroidKeystoreCipherProvider(),
    private val deferInitialPrefsLoad: Boolean = false
) {
    companion object {
        const val BIOMETRIC_SHARED_WARNING =
            "أي بصمة مسجلة على هذا الجهاز تستطيع الدخول بأي مستخدم مفعّلة له البصمة"
        const val SHARED_BIOMETRIC_WARNING = BIOMETRIC_SHARED_WARNING
        const val WEAK_BIOMETRIC_WARNING =
            "تنبيه أمني: هذا الجهاز يستخدم مصادقة حيوية ضعيفة (مثل بصمة الوجه الثنائية الأبعاد)؛ لذا يُسمح بها فقط للمستخدمين العاديين وتُحجب عن المدير والعمليات الحساسة."
        const val WEAK_PRIVILEGED_WARNING =
            "تحذير أمني: الوجه أضعف أمنياً من البصمة ويمكن خداعه بصورة في بعض الأجهزة. تفعيل هذا الخيار يسمح للمدير وأصحاب الصلاحيات الحساسة بالدخول بالوجه."

        private const val PREFS_NAME = "matgari_biometric_prefs"
        const val PATTERN_PREFS_NAME = "matgari_pattern_prefs"

        private const val KEY_GLOBAL_ENABLED = "global_biometric_enabled"
        private const val KEY_AUTO_PROMPT = "auto_prompt_on_launch"
        private const val KEY_ALLOW_WEAK_FOR_PRIVILEGED = "allow_weak_auth_for_privileged"
        private const val KEY_USER_PREFIX = "user_biometric_enabled_"
        private const val KEY_INVALIDATION_NOTICE = "biometric_invalidation_notice"

        private const val KEY_PATTERN_HASH_PREFIX = "pattern_hash_"
        private const val KEY_PATTERN_SALT_PREFIX = "pattern_salt_"
        private const val KEY_SHOW_PATTERN_PATH = "show_pattern_path"

        @Volatile
        private var INSTANCE: BiometricSettingsManager? = null

        fun peekInstance(): BiometricSettingsManager? = INSTANCE

        fun getInstance(context: Context, deferInitialPrefsLoad: Boolean = false): BiometricSettingsManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: BiometricSettingsManager(
                    context = context.applicationContext,
                    deferInitialPrefsLoad = deferInitialPrefsLoad
                ).also { INSTANCE = it }
            }
        }

        fun setInstanceForTesting(instance: BiometricSettingsManager) {
            INSTANCE = instance
        }

        fun createForTesting(context: Context, cipherProvider: KeystoreCipherProvider): BiometricSettingsManager {
            return BiometricSettingsManager(context.applicationContext, cipherProvider).also {
                INSTANCE = it
            }
        }
    }

    private val appContext = context.applicationContext ?: context

    private val prefs: SharedPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val patternPrefs: SharedPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSharedPreferences(PATTERN_PREFS_NAME, Context.MODE_PRIVATE)
    }

    init {
        INSTANCE = this
    }

    private fun loadEnabledUserIds(): Set<String> {
        return prefs.all.entries
            .filter { it.key.startsWith(KEY_USER_PREFIX) && it.value == true }
            .map { it.key.removePrefix(KEY_USER_PREFIX) }
            .toSet()
    }

    private fun loadPatternEnabledUserIds(): Set<String> {
        return patternPrefs.all.entries
            .filter { it.key.startsWith(KEY_PATTERN_HASH_PREFIX) && (it.value as? String)?.isNotBlank() == true }
            .map { it.key.removePrefix(KEY_PATTERN_HASH_PREFIX) }
            .filter { uid -> !patternPrefs.getString(KEY_PATTERN_SALT_PREFIX + uid, null).isNullOrBlank() }
            .toSet()
    }

    private val _globalEnabled = MutableStateFlow(
        if (deferInitialPrefsLoad) true else prefs.getBoolean(KEY_GLOBAL_ENABLED, true)
    )
    val globalEnabled: StateFlow<Boolean> = _globalEnabled.asStateFlow()
    val globalBiometricEnabled: StateFlow<Boolean> = _globalEnabled.asStateFlow()

    private val _autoPromptOnLaunch = MutableStateFlow(
        if (deferInitialPrefsLoad) false else prefs.getBoolean(KEY_AUTO_PROMPT, false)
    )
    val autoPromptOnLaunch: StateFlow<Boolean> = _autoPromptOnLaunch.asStateFlow()

    private val _allowWeakAuthForPrivileged = MutableStateFlow(
        if (deferInitialPrefsLoad) false else prefs.getBoolean(KEY_ALLOW_WEAK_FOR_PRIVILEGED, false)
    )
    val allowWeakAuthForPrivilegedFlow: StateFlow<Boolean> = _allowWeakAuthForPrivileged.asStateFlow()

    var allowWeakAuthForPrivileged: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_WEAK_FOR_PRIVILEGED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ALLOW_WEAK_FOR_PRIVILEGED, value).apply()
            _allowWeakAuthForPrivileged.value = value
            _enrolledUsersVersion.value += 1
        }

    private val _enabledUserIds = MutableStateFlow(
        if (deferInitialPrefsLoad) emptySet() else loadEnabledUserIds()
    )
    val enabledUserIds: StateFlow<Set<String>> = _enabledUserIds.asStateFlow()

    private val _patternEnabledUserIds = MutableStateFlow(
        if (deferInitialPrefsLoad) emptySet() else loadPatternEnabledUserIds()
    )
    val patternEnabledUserIds: StateFlow<Set<String>> = _patternEnabledUserIds.asStateFlow()

    private val _showPatternPath = MutableStateFlow(
        if (deferInitialPrefsLoad) true else patternPrefs.getBoolean(KEY_SHOW_PATTERN_PATH, true)
    )
    val showPatternPath: StateFlow<Boolean> = _showPatternPath.asStateFlow()

    fun reloadFromPrefs() {
        _globalEnabled.value = prefs.getBoolean(KEY_GLOBAL_ENABLED, true)
        _autoPromptOnLaunch.value = prefs.getBoolean(KEY_AUTO_PROMPT, false)
        _allowWeakAuthForPrivileged.value = prefs.getBoolean(KEY_ALLOW_WEAK_FOR_PRIVILEGED, false)
        _enabledUserIds.value = loadEnabledUserIds()
        _patternEnabledUserIds.value = loadPatternEnabledUserIds()
        _showPatternPath.value = patternPrefs.getBoolean(KEY_SHOW_PATTERN_PATH, true)
    }

    private val _enrolledUsersVersion = MutableStateFlow(0)
    val enrolledUsersVersion: StateFlow<Int> = _enrolledUsersVersion.asStateFlow()

    private val _invalidationNotice = MutableStateFlow(prefs.getString(KEY_INVALIDATION_NOTICE, null))
    val invalidationNotice: StateFlow<String?> = _invalidationNotice.asStateFlow()

    fun setCipherProviderForTesting(provider: KeystoreCipherProvider) {
        this.cipherProvider = provider
    }

    fun isGlobalBiometricEnabled(): Boolean = prefs.getBoolean(KEY_GLOBAL_ENABLED, true)

    fun setGlobalBiometricEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GLOBAL_ENABLED, enabled).apply()
        _globalEnabled.value = enabled
        if (!enabled) {
            disableBiometricForAllUsers()
            cipherProvider.deleteKey()
        }
    }

    fun isAutoPromptOnLaunch(): Boolean = prefs.getBoolean(KEY_AUTO_PROMPT, false)

    fun setAutoPromptOnLaunch(autoPrompt: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_PROMPT, autoPrompt).apply()
        _autoPromptOnLaunch.value = autoPrompt
    }

    fun isAllowWeakAuthForPrivileged(): Boolean = allowWeakAuthForPrivileged

    /**
     * Enabling allowWeakAuthForPrivileged requires the current user to be an active ADMIN
     * and to re-enter their valid PIN.
     */
    fun setAllowWeakAuthForPrivileged(
        enabled: Boolean,
        currentUser: UserEntity?,
        adminPin: String = ""
    ): Result<Unit> {
        if (currentUser == null || !currentUser.isActive || currentUser.role != UserRole.ADMIN.name) {
            return Result.failure(SecurityException("يتطلب تفعيل هذا الخيار أن يكون المستخدم الحالي مدير نظام (ADMIN)"))
        }
        if (enabled) {
            val cleanPin = adminPin.trim()
            if (cleanPin.isBlank() || !SecurityUtils.verifyPin(cleanPin, currentUser.pinSalt, currentUser.pinHash)) {
                return Result.failure(SecurityException("رمز PIN للمدير غير صحيح"))
            }
        }
        allowWeakAuthForPrivileged = enabled
        return Result.success(Unit)
    }

    fun isBiometricEnabledForUser(userId: String): Boolean {
        if (userId.isBlank()) return false
        return prefs.getBoolean(KEY_USER_PREFIX + userId, false)
    }

    fun isUserBiometricEnabled(userId: String): Boolean = isBiometricEnabledForUser(userId)

    fun setBiometricEnabledForUser(userId: String, enabled: Boolean) {
        if (userId.isBlank()) return
        prefs.edit().putBoolean(KEY_USER_PREFIX + userId, enabled).apply()
        _enabledUserIds.value = loadEnabledUserIds()
        _enrolledUsersVersion.value += 1
    }

    fun setUserBiometricEnabled(userId: String, enabled: Boolean) = setBiometricEnabledForUser(userId, enabled)

    fun disableBiometricForUser(userId: String) {
        setBiometricEnabledForUser(userId, false)
    }

    fun disableForUser(userId: String) {
        disableBiometricForUser(userId)
        clearPatternForUser(userId)
    }

    fun disableBiometricForAllUsers(invalidationReason: String? = null) {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(KEY_USER_PREFIX) }.forEach { key ->
            editor.remove(key)
        }
        if (invalidationReason != null) {
            editor.putString(KEY_INVALIDATION_NOTICE, invalidationReason)
            _invalidationNotice.value = invalidationReason
        }
        editor.apply()
        _enabledUserIds.value = emptySet()
        _enrolledUsersVersion.value += 1
    }

    fun disableAllUsersBiometric(invalidationReason: String? = null) = disableBiometricForAllUsers(invalidationReason)

    fun resetAllBiometrics() {
        disableBiometricForAllUsers()
        clearAllPatterns()
        allowWeakAuthForPrivileged = false
        cipherProvider.deleteKey()
    }

    fun onBackupRestoreOrWipe() = resetAllBiometrics()

    // ----------------------------------------------------
    // In-App Pattern Lock Storage (matgari_pattern_prefs)
    // ----------------------------------------------------
    fun isShowPatternPath(): Boolean = patternPrefs.getBoolean(KEY_SHOW_PATTERN_PATH, true)

    fun setShowPatternPath(show: Boolean) {
        patternPrefs.edit().putBoolean(KEY_SHOW_PATTERN_PATH, show).apply()
        _showPatternPath.value = show
    }

    fun hasPatternForUser(userId: String): Boolean {
        if (userId.isBlank()) return false
        val hash = patternPrefs.getString(KEY_PATTERN_HASH_PREFIX + userId, null)
        val salt = patternPrefs.getString(KEY_PATTERN_SALT_PREFIX + userId, null)
        return !hash.isNullOrBlank() && !salt.isNullOrBlank()
    }

    fun isPatternEnabledForUser(userId: String): Boolean = hasPatternForUser(userId)

    fun savePatternForUser(userId: String, pattern: List<Int>): Result<Unit> {
        if (userId.isBlank()) {
            return Result.failure(IllegalArgumentException("معرف المستخدم غير صالح"))
        }
        val validation = PatternLockUtils.validatePattern(pattern)
        if (validation.isFailure) {
            return Result.failure(validation.exceptionOrNull()!!)
        }
        val formattedSecret = PatternLockUtils.formatPatternSecret(pattern)
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin(formattedSecret, salt)
        patternPrefs.edit()
            .putString(KEY_PATTERN_HASH_PREFIX + userId, hash)
            .putString(KEY_PATTERN_SALT_PREFIX + userId, salt)
            .apply()
        _patternEnabledUserIds.value = loadPatternEnabledUserIds()
        _enrolledUsersVersion.value += 1
        return Result.success(Unit)
    }

    fun verifyPatternForUser(userId: String, pattern: List<Int>): Boolean {
        if (userId.isBlank()) return false
        val hash = patternPrefs.getString(KEY_PATTERN_HASH_PREFIX + userId, null) ?: return false
        val salt = patternPrefs.getString(KEY_PATTERN_SALT_PREFIX + userId, null) ?: return false
        if (hash.isBlank() || salt.isBlank()) return false
        val formattedSecret = PatternLockUtils.formatPatternSecret(pattern)
        return SecurityUtils.verifyPin(formattedSecret, salt, hash)
    }

    fun clearPatternForUser(userId: String) {
        if (userId.isBlank()) return
        patternPrefs.edit()
            .remove(KEY_PATTERN_HASH_PREFIX + userId)
            .remove(KEY_PATTERN_SALT_PREFIX + userId)
            .apply()
        _patternEnabledUserIds.value = loadPatternEnabledUserIds()
        _enrolledUsersVersion.value += 1
    }

    fun clearAllPatterns() {
        val editor = patternPrefs.edit()
        patternPrefs.all.keys
            .filter { it.startsWith(KEY_PATTERN_HASH_PREFIX) || it.startsWith(KEY_PATTERN_SALT_PREFIX) }
            .forEach { editor.remove(it) }
        editor.apply()
        _patternEnabledUserIds.value = emptySet()
        _enrolledUsersVersion.value += 1
    }

    fun clearInvalidationNotice() {
        prefs.edit().remove(KEY_INVALIDATION_NOTICE).apply()
        _invalidationNotice.value = null
    }

    fun prepareCryptoCipher(): CipherResult {
        val res = cipherProvider.getEncryptCipher()
        if (res is CipherResult.KeyInvalidated) {
            disableBiometricForAllUsers(res.message)
        }
        return res
    }

    fun getCipherForPrompt(allowWeakFallback: Boolean = false): Result<Cipher?> {
        if (allowWeakFallback) {
            return Result.success(null)
        }
        return when (val res = prepareCryptoCipher()) {
            is CipherResult.Ready -> Result.success(res.cipher)
            is CipherResult.KeyInvalidated -> Result.failure(SecurityException(res.message))
            is CipherResult.Error -> Result.failure(IllegalStateException(res.message))
        }
    }

    fun isUserEligibleForWeakBiometric(user: UserEntity): Boolean {
        if (allowWeakAuthForPrivileged) return true
        if (user.role == UserRole.ADMIN.name) return false
        if (user.hasPermission(Permissions.USERS_MANAGE)) return false
        if (user.hasPermission(Permissions.BACKUP_RESTORE)) return false
        if (user.hasPermission(Permissions.DATA_WIPE)) return false
        return true
    }

    fun canUserAuthenticateWithBiometric(
        user: UserEntity?,
        capability: BiometricCapability
    ): Boolean {
        if (user == null) return false
        if (!isGlobalBiometricEnabled()) return false
        if (!user.isActive || user.mustChangePin) return false
        if (!isBiometricEnabledForUser(user.id)) return false
        return when (capability) {
            BiometricCapability.STRONG_AVAILABLE -> true
            BiometricCapability.WEAK_ONLY -> isUserEligibleForWeakBiometric(user)
            BiometricCapability.NONE_ENROLLED, BiometricCapability.UNAVAILABLE -> false
        }
    }
}

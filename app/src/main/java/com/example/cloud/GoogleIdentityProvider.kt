package com.example.cloud

import android.accounts.Account
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.example.BuildConfig
import com.example.R
import com.google.android.gms.auth.GoogleAuthException
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import java.io.IOException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.security.KeyStore
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * تنفيذ [CloudIdentityProvider] عبر Credential Manager (`GetGoogleIdOption`) مباشرةً بدون أي خدمات وسيطة إضافية.
 * - يستخرج `sub` من Google ID Token JWT لاشتقاق `storeId` حتمي مشترك بين كل أجهزة نفس الحساب.
 * - يقرأ `serverClientId` من `BuildConfig.GOOGLE_WEB_CLIENT_ID` أو `strings.xml` ولا يُضمّن أي Client Secret أبداً.
 */
class GoogleIdentityProvider(
    private val appContext: Context
) : CloudIdentityProvider {

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    internal fun resolveWebClientId(): String? {
        fun String.validClientIdOrNull(): String? {
            val v = trim()
            if (v.isBlank() || v.equals("MY_GOOGLE_WEB_CLIENT_ID", ignoreCase = true) || v.startsWith("YOUR_")) {
                return null
            }
            return v
        }

        val fromBuildConfig = try {
            BuildConfig.GOOGLE_WEB_CLIENT_ID.validClientIdOrNull()
        } catch (_: Throwable) {
            null
        }
        if (fromBuildConfig != null) return fromBuildConfig

        val fromStrings = try {
            appContext.getString(R.string.google_web_client_id).validClientIdOrNull()
        } catch (_: Throwable) {
            null
        }
        if (fromStrings != null) return fromStrings

        return try {
            val resId = appContext.resources.getIdentifier(
                "default_web_client_id",
                "string",
                appContext.packageName
            )
            if (resId == 0) null
            else appContext.getString(resId).trim().takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }

    override fun isConfigured(): Boolean = hasWebClientId()

    override fun hasWebClientId(): Boolean = resolveWebClientId() != null

    override val currentIdentity: CloudIdentity?
        get() {
            val uid = prefs.getString(KEY_STORE_UID, null)?.trim()?.takeIf { it.isNotBlank() }
                ?: return null
            val email = prefs.getString(KEY_EMAIL, null)?.trim()?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotBlank() }
            val sub = prefs.getString(KEY_GOOGLE_SUB, null)?.trim()?.takeIf { it.isNotBlank() }
                ?: uid
            return CloudIdentity(uid = uid, email = email, googleSub = sub)
        }

    override suspend fun signIn(activityContext: Context): Result<CloudIdentity> {
        val webClientId = resolveWebClientId()
            ?: return Result.failure(IllegalStateException("MISSING_WEB_CLIENT_ID"))

        return try {
            val credentialManager = CredentialManager.create(activityContext)
            val googleIdOption = GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(false)
                .setAutoSelectEnabled(false)
                .setServerClientId(webClientId)
                .build()

            val request = GetCredentialRequest.Builder()
                .addCredentialOption(googleIdOption)
                .build()

            val response = credentialManager.getCredential(
                context = activityContext,
                request = request
            )

            val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(response.credential.data)
            val idToken = googleIdTokenCredential.idToken
            if (idToken.isBlank()) {
                return Result.failure(IllegalStateException("DEVELOPER_ERROR: empty idToken"))
            }

            val claims = parseGoogleIdTokenClaims(idToken)
            val sub = claims.sub?.takeIf { it.isNotBlank() }
                ?: return Result.failure(IllegalStateException("INVALID_ID_TOKEN: missing sub claim"))
            val email = (claims.email ?: googleIdTokenCredential.id)
                .trim()
                .lowercase(Locale.ROOT)
                .takeIf { it.isNotBlank() }

            val storeId = CloudIdentity.deriveStoreIdFromSub(sub)
            val identity = CloudIdentity(uid = storeId, email = email, googleSub = sub)
            persistIdentity(identity)
            Result.success(identity)
        } catch (e: GetCredentialCancellationException) {
            Result.failure(IllegalStateException("CANCELLED", e))
        } catch (e: NoCredentialException) {
            Result.failure(IllegalStateException("NO_CREDENTIAL", e))
        } catch (e: GetCredentialException) {
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * يُنشئ Intent لتسجيل الدخول المباشر بحساب Gmail وطلب نطاق `drive.appdata` في خطوة واحدة فقط،
     * دون الحاجة لضبط Web Client ID يدوياً.
     */
    @Suppress("DEPRECATION")
    fun createGmailSignInIntent(): Intent {
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestId()
            .requestScopes(Scope(CloudIdentity.DRIVE_APPDATA_SCOPE))
            .build()
        return GoogleSignIn.getClient(appContext, gso).signInIntent
    }

    /**
     * يعالج نتيجة شاشة اختيار حساب Gmail ويحفظ هوية الحساب محلياً.
     */
    @Suppress("DEPRECATION")
    fun handleGmailSignInIntentResult(data: Intent?): Result<CloudIdentity> {
        return try {
            val task = GoogleSignIn.getSignedInAccountFromIntent(data)
            val account = task.getResult(ApiException::class.java)
                ?: return Result.failure(IllegalStateException("CANCELLED"))
            val email = account.email?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
            val sub = account.id?.trim()?.takeIf { it.isNotBlank() }
                ?: email
                ?: return Result.failure(IllegalStateException("INVALID_ACCOUNT"))
            val storeId = CloudIdentity.deriveStoreIdFromSub(sub)
            val identity = CloudIdentity(uid = storeId, email = email, googleSub = sub)
            persistIdentity(identity)
            Result.success(identity)
        } catch (e: ApiException) {
            if (e.statusCode == 12501 || e.statusCode == 16) {
                Result.failure(IllegalStateException("CANCELLED", e))
            } else {
                Result.failure(e)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun signOut(): Result<Unit> {
        return withContext(NonCancellable + Dispatchers.IO) {
            try {
                prefs.edit().clear().apply()
                @Suppress("DEPRECATION")
                runCatching {
                    val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                        .requestEmail()
                        .build()
                    GoogleSignIn.getClient(appContext, gso).signOut()
                }
                if (isConfigured()) {
                    try {
                        withTimeoutOrNull(2_000L) {
                            CredentialManager.create(appContext)
                                .clearCredentialState(ClearCredentialStateRequest())
                        }
                    } catch (_: Throwable) {
                    }
                }
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    private fun persistIdentity(identity: CloudIdentity) {
        prefs.edit()
            .putString(KEY_STORE_UID, identity.uid)
            .putString(KEY_EMAIL, identity.email)
            .putString(KEY_GOOGLE_SUB, identity.googleSub)
            .apply()
    }

    data class IdTokenClaims(val sub: String?, val email: String?)

    companion object {
        private const val PREFS_NAME = "matgari_google_identity_prefs"
        private const val KEY_STORE_UID = "store_uid"
        private const val KEY_EMAIL = "google_email"
        private const val KEY_GOOGLE_SUB = "google_sub"
        const val GOOGLE_ACCOUNT_TYPE = "com.google"

        fun getPersistedEmail(context: Context): String? {
            return context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_EMAIL, null)
                ?.trim()
                ?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotBlank() }
        }

        fun getPersistedGoogleAccount(context: Context): Account? {
            val email = getPersistedEmail(context) ?: return null
            return Account(email, GOOGLE_ACCOUNT_TYPE)
        }

        /**
         * فك تشفير حمولة JWT (الجزء الثاني من idToken) لاستخراج `sub` و `email` بأمان.
         */
        fun parseGoogleIdTokenClaims(idToken: String): IdTokenClaims {
            val parts = idToken.split(".")
            if (parts.size < 2) return IdTokenClaims(null, null)
            return try {
                val decodedBytes = Base64.decode(
                    parts[1],
                    Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
                )
                val json = JSONObject(String(decodedBytes, Charsets.UTF_8))
                val sub = json.optString("sub", "").takeIf { it.isNotBlank() }
                val email = json.optString("email", "").takeIf { it.isNotBlank() }
                IdTokenClaims(sub = sub, email = email)
            } catch (_: Throwable) {
                IdTokenClaims(null, null)
            }
        }
    }
}

/**
 * تفويض Google Drive بنطاق `drive.appdata` فقط باستخدام `Identity.getAuthorizationClient(context)`.
 * - يخزن رمز الوصول في الذاكرة + مشفّر عبر Android Keystore.
 * - في الخلفية (WorkManager)، إذا تطلّب التفويض تدخل المستخدم يعيد [DriveAuthResult.ReauthRequired]
 *   ليتوقف العامل بأمان ويُرسل إشعار «أعد ربط حساب جوجل».
 */
class GoogleDriveAuthProvider(
    private val appContext: Context,
    private val accountEmailProvider: () -> String? = {
        GoogleIdentityProvider.getPersistedEmail(appContext)
            ?: CloudSyncPrefs(appContext).signedInEmail
    },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val directTokenFetcher: (suspend (Account, String) -> String?)? = null,
    private val directTokenInvalidator: (suspend (String) -> Unit)? = null
) : DriveAuthProvider {

    private val tokenPrefs: SharedPreferences =
        appContext.getSharedPreferences(TOKEN_PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var memoryToken: String? = null

    @Volatile
    private var memoryExpiresAt: Long = 0L

    internal fun resolveTargetAccount(): Account? {
        val persistedEmail = accountEmailProvider()
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotBlank() }
        if (persistedEmail != null) {
            return Account(persistedEmail, GoogleIdentityProvider.GOOGLE_ACCOUNT_TYPE)
        }
        @Suppress("DEPRECATION")
        val lastSignedIn = runCatching { GoogleSignIn.getLastSignedInAccount(appContext) }.getOrNull()
        lastSignedIn?.account?.let { return it }
        val lastEmail = lastSignedIn?.email?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
        return lastEmail?.let { Account(it, GoogleIdentityProvider.GOOGLE_ACCOUNT_TYPE) }
    }

    override suspend fun authorizeDriveAppData(allowInteractiveResolution: Boolean): DriveAuthResult {
        getCachedAccessToken()?.let { cached ->
            return DriveAuthResult.Authorized(cached, memoryExpiresAt)
        }
        return withContext(Dispatchers.IO) {
            val targetAccount = resolveTargetAccount()
            if (targetAccount == null && !allowInteractiveResolution) {
                return@withContext DriveAuthResult.ReauthRequired(
                    reason = "أعد ربط حساب جوجل — لم يُعثر على حساب محفوظ",
                    reasonCode = "NO_SAVED_ACCOUNT",
                    technicalDetail = "NO_SAVED_ACCOUNT"
                )
            }

            var directFailureCode: String? = null
            val scopeString = "oauth2:${CloudIdentity.DRIVE_APPDATA_SCOPE}"

            // 1. محاولة التجديد الصامت المباشر عبر الحساب المحفوظ (يعمل في الخلفية حتى لو كان GoogleSignIn.getLastSignedInAccount == null)
            if (targetAccount != null) {
                try {
                    val directToken = if (directTokenFetcher != null) {
                        directTokenFetcher.invoke(targetAccount, scopeString)
                    } else {
                        GoogleAuthUtil.getToken(appContext, targetAccount, scopeString)
                    }
                    if (!directToken.isNullOrBlank()) {
                        val expiresAt = clock() + DEFAULT_TOKEN_TTL_MS
                        saveAccessToken(directToken, expiresAt)
                        return@withContext DriveAuthResult.Authorized(directToken, expiresAt)
                    } else {
                        directFailureCode = "EMPTY_TOKEN_DIRECT"
                    }
                } catch (e: IOException) {
                    // خطأ شبكة عابر أثناء التجديد الصامت — لا نعتبره ReauthRequired
                    return@withContext DriveAuthResult.Error(
                        code = "NETWORK_ERROR",
                        messageAr = "تعذر الاتصال بخدمات Google لتجديد رمز الدخول مؤقتاً. ستتم إعادة المحاولة لاحقاً.",
                        cause = e
                    )
                } catch (_: UserRecoverableAuthException) {
                    directFailureCode = "USER_RECOVERABLE_AUTH"
                } catch (e: GoogleAuthException) {
                    directFailureCode = "GOOGLE_AUTH_EXCEPTION_${e.javaClass.simpleName}"
                } catch (e: Exception) {
                    directFailureCode = "DIRECT_EXCEPTION_${e.javaClass.simpleName}"
                }
            }

            // 2. التفويض عبر Identity AuthorizationClient مع تمرير setAccount(targetAccount) لتجنب طلب اختيار الحساب في الخلفية
            try {
                val requestBuilder = AuthorizationRequest.builder()
                    .setRequestedScopes(listOf(Scope(CloudIdentity.DRIVE_APPDATA_SCOPE)))
                if (targetAccount != null) {
                    requestBuilder.setAccount(targetAccount)
                }
                val request = requestBuilder.build()

                val authResult = Identity.getAuthorizationClient(appContext)
                    .authorize(request)
                    .awaitTask()

                if (authResult.hasResolution()) {
                    return@withContext if (allowInteractiveResolution) {
                        DriveAuthResult.NeedsUserResolution(
                            pendingIntent = authResult.pendingIntent
                        )
                    } else {
                        DriveAuthResult.ReauthRequired(
                            reason = "أعد ربط حساب جوجل — يتطلب تفويضاً تفاعلياً",
                            reasonCode = "HAS_RESOLUTION",
                            technicalDetail = listOfNotNull("HAS_RESOLUTION", directFailureCode).joinToString("|")
                        )
                    }
                }

                val token = authResult.accessToken?.takeIf { it.isNotBlank() }
                    ?: return@withContext DriveAuthResult.ReauthRequired(
                        reason = "أعد ربط حساب جوجل — تعذر استلام رمز الوصول",
                        reasonCode = "EMPTY_TOKEN",
                        technicalDetail = listOfNotNull("EMPTY_TOKEN", directFailureCode).joinToString("|")
                    )

                val expiresAt = clock() + DEFAULT_TOKEN_TTL_MS
                saveAccessToken(token, expiresAt)
                DriveAuthResult.Authorized(token, expiresAt)
            } catch (e: ApiException) {
                val status = e.statusCode
                if (status == CommonStatusCodes.NETWORK_ERROR ||
                    status == CommonStatusCodes.TIMEOUT ||
                    status == CommonStatusCodes.SERVICE_VERSION_UPDATE_REQUIRED ||
                    status == CommonStatusCodes.INTERNAL_ERROR
                ) {
                    return@withContext DriveAuthResult.Error(
                        code = "NETWORK_ERROR_$status",
                        messageAr = "تعذر الاتصال بخدمات Google مؤقتاً (رمز $status).",
                        cause = e
                    )
                }
                val code = "API_EXCEPTION_$status"
                if (!allowInteractiveResolution) {
                    DriveAuthResult.ReauthRequired(
                        reason = "أعد ربط حساب جوجل (رمز Google: $status)",
                        reasonCode = code,
                        technicalDetail = listOfNotNull(code, directFailureCode).joinToString("|")
                    )
                } else {
                    val translated = translateAuthThrowable(e)
                    DriveAuthResult.Error(translated.code, translated.messageAr, e)
                }
            } catch (e: IOException) {
                DriveAuthResult.Error(
                    code = "NETWORK_ERROR",
                    messageAr = "تعذر الاتصال بالإنترنت أثناء تجديد تفويض Google Drive.",
                    cause = e
                )
            } catch (e: Exception) {
                val code = "EXCEPTION_${e.javaClass.simpleName}"
                if (!allowInteractiveResolution) {
                    DriveAuthResult.ReauthRequired(
                        reason = "أعد ربط حساب جوجل",
                        reasonCode = code,
                        technicalDetail = listOfNotNull(code, directFailureCode).joinToString("|")
                    )
                } else {
                    val translated = translateAuthThrowable(e)
                    DriveAuthResult.Error(translated.code, translated.messageAr, e)
                }
            }
        }
    }

    /**
     * معالجة نتيجة الـ Activity بعد موافقة المستخدم على `PendingIntent` الخاص بـ Drive.
     */
    fun handleAuthorizationActivityResult(data: Intent?): DriveAuthResult {
        return try {
            val result = Identity.getAuthorizationClient(appContext)
                .getAuthorizationResultFromIntent(data)
            val token = result.accessToken?.takeIf { it.isNotBlank() }
                ?: return DriveAuthResult.ReauthRequired(
                    reason = "تعذر الحصول على رمز الوصول من Google Drive",
                    reasonCode = "EMPTY_TOKEN_ACTIVITY_RESULT",
                    technicalDetail = "EMPTY_TOKEN_ACTIVITY_RESULT"
                )
            val expiresAt = clock() + DEFAULT_TOKEN_TTL_MS
            saveAccessToken(token, expiresAt)
            DriveAuthResult.Authorized(token, expiresAt)
        } catch (e: Exception) {
            val translated = translateAuthThrowable(e)
            DriveAuthResult.Error(translated.code, translated.messageAr, e)
        }
    }

    override fun getCachedAccessToken(): String? {
        val now = clock()
        val mem = memoryToken
        if (!mem.isNullOrBlank() && now < memoryExpiresAt - TOKEN_SAFETY_MARGIN_MS) {
            return mem
        }
        val persistedExpires = tokenPrefs.getLong(KEY_EXPIRES_AT, 0L)
        if (now >= persistedExpires - TOKEN_SAFETY_MARGIN_MS) {
            return null
        }
        val encrypted = tokenPrefs.getString(KEY_ENC_TOKEN, null) ?: return null
        val decrypted = decryptWithKeystore(encrypted) ?: return null
        memoryToken = decrypted
        memoryExpiresAt = persistedExpires
        return decrypted
    }

    override fun saveAccessToken(token: String, expiresAtMillis: Long) {
        memoryToken = token
        memoryExpiresAt = expiresAtMillis
        val encrypted = encryptWithKeystore(token)
        if (encrypted != null) {
            tokenPrefs.edit()
                .putString(KEY_ENC_TOKEN, encrypted)
                .putLong(KEY_EXPIRES_AT, expiresAtMillis)
                .apply()
        }
    }

    override fun clearAccessToken() {
        memoryToken = null
        memoryExpiresAt = 0L
        tokenPrefs.edit().clear().apply()
    }

    override suspend fun invalidateAccessToken(token: String?) {
        val toClear = token?.takeIf { it.isNotBlank() } ?: memoryToken
        clearAccessToken()
        if (!toClear.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                runCatching {
                    if (directTokenInvalidator != null) {
                        directTokenInvalidator.invoke(toClear)
                    } else {
                        GoogleAuthUtil.clearToken(appContext, toClear)
                    }
                }
            }
        }
    }

    private fun getOrCreateKeystoreKey(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing

            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGen.init(spec)
            keyGen.generateKey()
        } catch (_: Throwable) {
            null
        }
    }

    private fun encryptWithKeystore(plaintext: String): String? {
        return try {
            val key = getOrCreateKeystoreKey() ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(1 + iv.size + ciphertext.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Throwable) {
            null
        }
    }

    private fun decryptWithKeystore(encoded: String): String? {
        return try {
            val key = getOrCreateKeystoreKey() ?: return null
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 14) return null
            val ivLen = combined[0].toInt() and 0xFF
            if (ivLen <= 0 || 1 + ivLen >= combined.size) return null
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { exception ->
            if (cont.isActive) cont.resumeWithException(exception)
        }
        addOnCanceledListener {
            if (cont.isActive) cont.resumeWithException(IllegalStateException("CANCELLED"))
        }
    }

    companion object {
        private const val TOKEN_PREFS_NAME = "matgari_drive_token_enc"
        private const val KEY_ENC_TOKEN = "enc_access_token"
        private const val KEY_EXPIRES_AT = "expires_at"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "matgari_drive_access_token_key_v1"
        private const val DEFAULT_TOKEN_TTL_MS = 50L * 60L * 1000L
        private const val TOKEN_SAFETY_MARGIN_MS = 2L * 60L * 1000L
    }
}

package com.example.cloud

import android.content.Context
import java.util.Locale

/**
 * تنفيذ وهمي لـ [CloudIdentityProvider] مخصص للاختبارات.
 * يدعم الهويات ببريد إلكتروني أو بدونه (email = null) للتحقق من أن كود المتجر والأجهزة لا يعتمد إلا على uid المشتق من Google sub.
 */
class FakeIdentityProvider(
    var configured: Boolean = true,
    var webClientIdAvailable: Boolean = true
) : CloudIdentityProvider {

    private var activeIdentity: CloudIdentity? = null

    var nextSignInIdentity: CloudIdentity = CloudIdentity(
        uid = CloudIdentity.deriveStoreIdFromSub("google_sub_store_owner_1"),
        email = "store.owner@gmail.com",
        googleSub = "google_sub_store_owner_1"
    )

    var nextSignInFailure: Throwable? = null

    val recordedOperations = mutableListOf<String>()

    override val currentIdentity: CloudIdentity?
        get() = if (configured) activeIdentity else null

    fun setIdentityForTest(identity: CloudIdentity?) {
        activeIdentity = identity?.copy(
            email = identity.email?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
        )
    }

    override fun isConfigured(): Boolean = configured

    override fun hasWebClientId(): Boolean = configured && webClientIdAvailable

    override suspend fun signIn(activityContext: Context): Result<CloudIdentity> {
        recordedOperations.add("signIn")
        if (!configured) return Result.failure(IllegalStateException("GOOGLE_SIGNIN_NOT_CONFIGURED"))
        if (!webClientIdAvailable) return Result.failure(IllegalStateException("MISSING_WEB_CLIENT_ID"))
        nextSignInFailure?.let { err ->
            nextSignInFailure = null
            return Result.failure(err)
        }
        val normalized = nextSignInIdentity.copy(
            email = nextSignInIdentity.email?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
        )
        activeIdentity = normalized
        return Result.success(normalized)
    }

    override suspend fun signOut(): Result<Unit> {
        recordedOperations.add("signOut")
        activeIdentity = null
        return Result.success(Unit)
    }
}

/**
 * تنفيذ وهمي لـ [DriveAuthProvider] للاختبارات، يدعم محاكاة نجاح التفويض أو الحاجة لإعادة الربط.
 */
class FakeDriveAuthProvider(
    var initialToken: String? = "fake_drive_appdata_token_1"
) : DriveAuthProvider {

    private var cachedToken: String? = initialToken
    private var expiresAt: Long = System.currentTimeMillis() + 60L * 60L * 1000L

    var requireUserResolution: Boolean = false
    var forceReauthRequired: Boolean = false
    var authorizeCalls: Int = 0
        private set

    override suspend fun authorizeDriveAppData(allowInteractiveResolution: Boolean): DriveAuthResult {
        authorizeCalls++
        if (forceReauthRequired) {
            return DriveAuthResult.ReauthRequired("أعد ربط حساب جوجل")
        }
        if (requireUserResolution) {
            return if (allowInteractiveResolution) {
                DriveAuthResult.NeedsUserResolution(null)
            } else {
                DriveAuthResult.ReauthRequired("أعد ربط حساب جوجل")
            }
        }
        val token = cachedToken ?: "fake_drive_appdata_token_$authorizeCalls"
        cachedToken = token
        return DriveAuthResult.Authorized(token, expiresAt)
    }

    override fun getCachedAccessToken(): String? =
        if (forceReauthRequired) null else cachedToken

    override fun saveAccessToken(token: String, expiresAtMillis: Long) {
        cachedToken = token
        expiresAt = expiresAtMillis
    }

    override fun clearAccessToken() {
        cachedToken = null
        expiresAt = 0L
    }
}

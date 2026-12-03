package com.example.cloud

import android.content.Context
import java.util.Locale

/**
 * تنفيذ وهمي لـ [CloudIdentityProvider] مخصص للاختبارات.
 * يدعم الهويات ببريد إلكتروني أو بدونه (email = null) للتحقق من أن كود المتجر والأجهزة لا يعتمد إلا على uid.
 */
class FakeIdentityProvider(
    var configured: Boolean = true,
    var webClientIdAvailable: Boolean = true
) : CloudIdentityProvider {

    private var activeIdentity: CloudIdentity? = null

    var nextSignInIdentity: CloudIdentity = CloudIdentity(
        uid = "uid_store_owner_1",
        email = "store.owner@gmail.com"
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
        if (!configured) return Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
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

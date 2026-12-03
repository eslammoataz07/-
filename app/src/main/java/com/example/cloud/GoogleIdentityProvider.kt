package com.example.cloud

import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.gms.tasks.Task
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * تنفيذ [CloudIdentityProvider] عبر تسجيل الدخول بحساب Google (Credential Manager + Firebase Auth).
 * هذا هو الملف الوحيد في التطبيق الذي يتعامل مع androidx.credentials و GoogleIdTokenCredential و FirebaseAuth.
 * محمي بفحص [isConfigured] حتى لا ينهار التطبيق عند غياب google-services.json.
 */
class GoogleIdentityProvider(
    private val appContext: Context
) : CloudIdentityProvider {

    override fun isConfigured(): Boolean {
        return try {
            val googleAppIdRes = appContext.resources.getIdentifier(
                "google_app_id",
                "string",
                appContext.packageName
            )
            if (googleAppIdRes == 0) {
                false
            } else {
                FirebaseApp.getApps(appContext).isNotEmpty() ||
                    FirebaseApp.initializeApp(appContext) != null
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun resolveWebClientId(): String? {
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

    override fun hasWebClientId(): Boolean = resolveWebClientId() != null

    private fun auth(): FirebaseAuth = FirebaseAuth.getInstance()

    override val currentIdentity: CloudIdentity?
        get() {
            if (!isConfigured()) return null
            return try {
                val u = auth().currentUser ?: return null
                CloudIdentity(
                    uid = u.uid,
                    email = u.email?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
                )
            } catch (_: Throwable) {
                null
            }
        }

    override suspend fun signIn(activityContext: Context): Result<CloudIdentity> {
        if (!isConfigured()) {
            return Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        }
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

            val firebaseCredential = GoogleAuthProvider.getCredential(idToken, null)
            val authResult = withContext(Dispatchers.IO) {
                auth().signInWithCredential(firebaseCredential).awaitTask()
            }
            val firebaseUser = authResult.user
                ?: return Result.failure(IllegalStateException("تعذر الحصول على بيانات الحساب بعد تسجيل الدخول"))

            Result.success(
                CloudIdentity(
                    uid = firebaseUser.uid,
                    email = firebaseUser.email?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
                )
            )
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

    override suspend fun signOut(): Result<Unit> {
        if (!isConfigured()) return Result.success(Unit)
        return withContext(NonCancellable + Dispatchers.IO) {
            try {
                auth().signOut()
                try {
                    CredentialManager.create(appContext)
                        .clearCredentialState(ClearCredentialStateRequest())
                } catch (_: Throwable) {
                }
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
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
}

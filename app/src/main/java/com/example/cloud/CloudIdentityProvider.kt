package com.example.cloud

import android.content.Context

/**
 * هوية سحابية مجردة لا تفترض مزوّد دخول بعينه (Google حالياً، أو دخول مجهول بموافقة المالك لاحقاً).
 * باقي كود المتجر السحابي والأجهزة وقواعد الأمان يعتمد على [uid] فقط، بينما [email] اختياري للعرض فقط.
 */
data class CloudIdentity(
    val uid: String,
    val email: String? = null
)

/**
 * واجهة عزل الهوية السحابية (Identity Layer).
 * تتيح استبدال طريقة تسجيل الدخول لاحقاً دون تعديل كود المتجر السحابي أو الأجهزة أو المزامنة.
 */
interface CloudIdentityProvider {
    val currentIdentity: CloudIdentity?

    val isSignedIn: Boolean
        get() = currentIdentity != null

    fun isConfigured(): Boolean

    fun hasWebClientId(): Boolean

    suspend fun signIn(activityContext: Context): Result<CloudIdentity>

    suspend fun signOut(): Result<Unit>
}

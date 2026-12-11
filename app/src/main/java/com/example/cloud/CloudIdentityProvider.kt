package com.example.cloud

import android.app.PendingIntent
import android.content.Context
import java.security.MessageDigest

/**
 * هوية سحابية مجردة لحساب المتجر الواحد على Google Drive.
 * - [uid] يمثل معرّف المتجر الحتمي المشتق من `sub` في رمز هوية Google (لا يعتمد على البريد وحده).
 * - [email] اختياري للعرض فقط.
 */
data class CloudIdentity(
    val uid: String,
    val email: String? = null,
    val googleSub: String = uid
) {
    companion object {
        const val DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata"

        /**
         * اشتقاق معرّف متجر حتمي من معرّف Google الدائم (`sub`) باستخدام SHA-256،
         * بحيث تحصل كل أجهزة نفس الحساب على نفس `storeId` دون الاعتماد على البريد الإلكتروني وحده.
         */
        fun deriveStoreIdFromSub(googleSub: String): String {
            val normalized = googleSub.trim()
            require(normalized.isNotBlank()) { "Google sub claim cannot be blank" }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("matgari-drive-store:$normalized".toByteArray(Charsets.UTF_8))
            val hex = digest.take(16).joinToString("") { "%02x".format(it) }
            return "store_$hex"
        }
    }
}

/**
 * واجهة عزل الهوية السحابية (Identity Layer).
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

/**
 * نتيجة طلب تفويض Google Drive (`drive.appdata` فقط).
 */
sealed class DriveAuthResult {
    data class Authorized(
        val accessToken: String,
        val expiresAtMillis: Long = System.currentTimeMillis() + 50L * 60L * 1000L
    ) : DriveAuthResult()

    data class NeedsUserResolution(
        val pendingIntent: PendingIntent?,
        val messageAr: String = "يلزم منح صلاحية Google Drive (مساحة التطبيق الخاصة) للمتابعة."
    ) : DriveAuthResult()

    data class ReauthRequired(
        val reason: String = "أعد ربط حساب جوجل",
        val reasonCode: String = "REAUTH_REQUIRED",
        val technicalDetail: String = reasonCode
    ) : DriveAuthResult()

    data class Error(
        val code: String,
        val messageAr: String,
        val cause: Throwable? = null
    ) : DriveAuthResult()
}

/**
 * واجهة عزل تفويض Google Drive للحصول على رمز الوصول (Access Token) بنطاق `drive.appdata` فقط.
 * لا يُخزّن فيها كلمة مرور جوجل ولا Client Secret أبداً.
 */
interface DriveAuthProvider {
    suspend fun authorizeDriveAppData(allowInteractiveResolution: Boolean): DriveAuthResult

    fun getCachedAccessToken(): String?

    fun saveAccessToken(token: String, expiresAtMillis: Long = System.currentTimeMillis() + 50L * 60L * 1000L)

    fun clearAccessToken()

    /**
     * يمسح رمز الوصول المنتهي/المرفوض محلياً ومن طبقة خدمات Google (مثل GoogleAuthUtil.clearToken)
     * قبل محاولة التجديد الصامت بعد استجابة HTTP 401.
     */
    suspend fun invalidateAccessToken(token: String?) {
        clearAccessToken()
    }
}

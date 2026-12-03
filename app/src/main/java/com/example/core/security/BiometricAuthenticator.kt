package com.example.core.security

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import javax.crypto.Cipher

enum class BiometricCapability {
    STRONG_AVAILABLE,
    WEAK_ONLY,
    NONE_ENROLLED,
    UNAVAILABLE;

    val hasStrong: Boolean get() = this == STRONG_AVAILABLE
    val hasWeak: Boolean get() = this == STRONG_AVAILABLE || this == WEAK_ONLY

    companion object {
        val STRONG = STRONG_AVAILABLE

        operator fun invoke(hasStrong: Boolean, hasWeak: Boolean): BiometricCapability {
            return when {
                hasStrong -> STRONG_AVAILABLE
                hasWeak -> WEAK_ONLY
                else -> UNAVAILABLE
            }
        }
    }
}

sealed class BiometricAuthResult {
    object Success : BiometricAuthResult()
    data class Failed(val message: String = "لم يتم التعرف على البصمة، حاول مرة أخرى أو استخدم رمز PIN") : BiometricAuthResult()
    data class Cancelled(val message: String = "تم إلغاء المصادقة الحيوية") : BiometricAuthResult()
    data class KeyInvalidated(val message: String) : BiometricAuthResult()
    data class Error(val errorCode: Int, val message: String) : BiometricAuthResult()
}

interface BiometricAuthenticator {
    fun getCapability(): BiometricCapability = BiometricCapability.UNAVAILABLE
    fun checkCapability(context: Context): BiometricCapability = getCapability()
    fun getStatusLabel(): String = "غير متاح"
    fun authenticate(
        activity: FragmentActivity?,
        title: String,
        subtitle: String,
        allowWeakBiometric: Boolean,
        cipher: Cipher? = null,
        onResult: (BiometricAuthResult) -> Unit
    )
}

class AndroidBiometricAuthenticator(
    private val appContext: Context? = null,
    private val settingsManager: BiometricSettingsManager? = appContext?.let { BiometricSettingsManager.getInstance(it) }
) : BiometricAuthenticator {

    override fun getCapability(): BiometricCapability {
        val ctx = appContext ?: return BiometricCapability.UNAVAILABLE
        return checkCapability(ctx)
    }

    override fun checkCapability(context: Context): BiometricCapability {
        val manager = BiometricManager.from(context)
        val strongStatus = manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        if (strongStatus == BiometricManager.BIOMETRIC_SUCCESS) {
            return BiometricCapability.STRONG_AVAILABLE
        }
        val weakStatus = manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
        if (weakStatus == BiometricManager.BIOMETRIC_SUCCESS) {
            return BiometricCapability.WEAK_ONLY
        }
        if (strongStatus == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ||
            weakStatus == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED
        ) {
            return BiometricCapability.NONE_ENROLLED
        }
        return BiometricCapability.UNAVAILABLE
    }

    override fun getStatusLabel(): String {
        return when (getCapability()) {
            BiometricCapability.STRONG_AVAILABLE -> "بصمة (مصادقة قوية BIOMETRIC_STRONG)"
            BiometricCapability.WEAK_ONLY -> "وجه (مصادقة ضعيفة BIOMETRIC_WEAK)"
            BiometricCapability.NONE_ENROLLED -> "غير متاح (لا توجد بصمة مسجلة على الجهاز)"
            BiometricCapability.UNAVAILABLE -> "غير متاح على هذا الجهاز"
        }
    }

    override fun authenticate(
        activity: FragmentActivity?,
        title: String,
        subtitle: String,
        allowWeakBiometric: Boolean,
        cipher: Cipher?,
        onResult: (BiometricAuthResult) -> Unit
    ) {
        if (activity == null) {
            onResult(BiometricAuthResult.Error(-1, "تعذر فتح نافذة البصمة"))
            return
        }

        val capability = checkCapability(activity)
        when (capability) {
            BiometricCapability.NONE_ENROLLED -> {
                onResult(BiometricAuthResult.Error(-2, "لا توجد بصمات مسجلة في إعدادات هذا الجهاز"))
                return
            }
            BiometricCapability.UNAVAILABLE -> {
                onResult(BiometricAuthResult.Error(-3, "المصادقة الحيوية غير متاحة على هذا الجهاز"))
                return
            }
            BiometricCapability.WEAK_ONLY -> {
                if (!allowWeakBiometric) {
                    onResult(
                        BiometricAuthResult.Error(
                            -4,
                            "لا يُسمح بالمصادقة الحيوية الضعيفة (الوجه) للمدير أو أصحاب الصلاحيات الحساسة"
                        )
                    )
                    return
                }
            }
            BiometricCapability.STRONG_AVAILABLE -> Unit
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                onResult(BiometricAuthResult.Success)
            }

            override fun onAuthenticationFailed() {
                super.onAuthenticationFailed()
                onResult(BiometricAuthResult.Failed())
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                if (errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                ) {
                    onResult(BiometricAuthResult.Cancelled(errString.toString()))
                } else {
                    onResult(BiometricAuthResult.Error(errorCode, errString.toString()))
                }
            }
        }

        val prompt = BiometricPrompt(activity, executor, callback)

        if (capability == BiometricCapability.STRONG_AVAILABLE) {
            val activeCipher = cipher ?: run {
                val mgr = settingsManager ?: BiometricSettingsManager.getInstance(activity)
                when (val cipherResult = mgr.prepareCryptoCipher()) {
                    is CipherResult.KeyInvalidated -> {
                        onResult(BiometricAuthResult.KeyInvalidated(cipherResult.message))
                        return
                    }
                    is CipherResult.Error -> {
                        onResult(BiometricAuthResult.Error(-5, cipherResult.message))
                        return
                    }
                    is CipherResult.Ready -> cipherResult.cipher
                }
            }
            val promptInfo = BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setNegativeButtonText("استخدام رمز PIN")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .build()
            if (activeCipher != null) {
                prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(activeCipher))
            } else {
                prompt.authenticate(promptInfo)
            }
        } else {
            val promptInfo = BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setNegativeButtonText("استخدام رمز PIN")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                .build()
            prompt.authenticate(promptInfo)
        }
    }
}

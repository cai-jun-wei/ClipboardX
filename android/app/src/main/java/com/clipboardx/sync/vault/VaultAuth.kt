package com.clipboardx.sync.vault

import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.clipboardx.sync.App
import com.clipboardx.sync.I18n

/** BiometricPrompt gate for the vault (biometrics or the device screen lock). */
object VaultAuth {
    private fun authenticators(): Int =
        if (Build.VERSION.SDK_INT >= 30) BIOMETRIC_STRONG or DEVICE_CREDENTIAL else BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    /**
     * Unlocks the vault, prompting when the policy requires it. Calls [onResult] with true once
     * unlocked. Devices without any screen lock open directly (there is nothing to verify).
     */
    fun unlock(activity: FragmentActivity, onResult: (Boolean) -> Unit) {
        val vault = App.vault
        if (vault.isUnlocked()) {
            onResult(true)
            return
        }
        val can = BiometricManager.from(activity).canAuthenticate(authenticators())
        if (can == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED || can == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE ||
            can == BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE || can == BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED
        ) {
            if (!isDeviceSecure(activity)) {
                App.toast(I18n.t("vault.no_screen_lock"))
                vault.markUnlocked()
                onResult(true)
                return
            }
        }
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    vault.markUnlocked()
                    onResult(true)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onResult(false)
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(I18n.t("vault.unlock_prompt"))
            .setAllowedAuthenticators(authenticators())
            .build()
        try {
            prompt.authenticate(info)
        } catch (e: Exception) {
            App.toast(I18n.t("vault.auth_failed"))
            onResult(false)
        }
    }

    private fun isDeviceSecure(activity: FragmentActivity): Boolean {
        val km = activity.getSystemService(android.app.KeyguardManager::class.java)
        return km?.isDeviceSecure == true
    }
}

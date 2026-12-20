package io.github.sigmasd.llamachat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * `llamachat.unlock(reason)` for the model's pages: Android's own prompt, a fingerprint or the phone's screen
 * lock. WebView has no web passkeys for a page on the app's own address, so a page's "unlock with your
 * fingerprint" goes through here. It says whether it's the phone's owner: an app lock, not a key to the data.
 */
object Unlock {
    private val ways get() = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

    /** True once the user passed, false if they cancelled; fails when the phone has no fingerprint nor screen lock. */
    suspend fun ask(context: Context, title: String, reason: String): Boolean {
        // what's needed to tell why it failed: this app, its version, and whether Android gave it the permission
        val app = "${context.packageName} ${BuildConfig.VERSION_NAME}"
        if (context.checkSelfPermission(Manifest.permission.USE_BIOMETRIC) != PackageManager.PERMISSION_GRANTED) {
            throw IllegalStateException("$app doesn't have the USE_BIOMETRIC permission (installed ${installed(context)})")
        }
        return try {
            prompt(context, title, reason)
        } catch (e: SecurityException) {
            throw IllegalStateException("$app: ${e.message}")
        }
    }

    private fun installed(context: Context) = runCatching {
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)
            .format(java.util.Date(context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime))
    }.getOrDefault("?")

    private suspend fun prompt(context: Context, title: String, reason: String): Boolean {
        if (Build.VERSION.SDK_INT >= 30 && context.getSystemService(BiometricManager::class.java).canAuthenticate(ways) != BiometricManager.BIOMETRIC_SUCCESS) {
            throw IllegalStateException("This phone has no fingerprint nor screen lock set up")
        }
        return suspendCancellableCoroutine { k ->
            val cancel = CancellationSignal()
            k.invokeOnCancellation { cancel.cancel() }
            val b = BiometricPrompt.Builder(context).setTitle(title.ifBlank { "Llama Chat" })
            if (reason.isNotBlank()) b.setSubtitle(reason)
            if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(ways) else @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
            b.build().authenticate(
                cancel,
                context.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (k.isActive) k.resume(true)
                    }

                    // cancelled, too many tries, no hardware… (a finger that didn't match just tries again)
                    override fun onAuthenticationError(code: Int, message: CharSequence) {
                        if (k.isActive) k.resume(false)
                    }
                },
            )
        }
    }
}

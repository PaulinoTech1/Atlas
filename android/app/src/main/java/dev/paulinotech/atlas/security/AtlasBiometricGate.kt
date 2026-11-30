package dev.paulinotech.atlas.security

import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure monotonic-clock session tracker for Atlas's short-lived biometric vault session (default 60s).
 * Uses elapsedRealtime (not wall clock) so manual clock changes cannot extend an expired session.
 */
class BiometricSessionClock(val ttlMillis: Long = DEFAULT_TTL_MILLIS) {
    private var unlockedAtElapsed: Long? = null

    @Synchronized
    fun markUnlocked(nowElapsed: Long) {
        unlockedAtElapsed = nowElapsed
    }

    @Synchronized
    fun lock() {
        unlockedAtElapsed = null
    }

    @Synchronized
    fun remainingMillis(nowElapsed: Long): Long {
        val at = unlockedAtElapsed ?: return 0L
        val elapsed = (nowElapsed - at).coerceAtLeast(0L)
        val rem = (ttlMillis - elapsed).coerceAtLeast(0L)
        if (rem == 0L) unlockedAtElapsed = null
        return rem
    }

    fun isUnlocked(nowElapsed: Long): Boolean = remainingMillis(nowElapsed) > 0L

    companion object {
        const val DEFAULT_TTL_MILLIS = 60_000L // 60 seconds for sensitive vault operations
    }
}

/**
 * Tiered Android BiometricPrompt gate for high-trust Titan M2 & export operations:
 * - Short-lived 60-second monotonic vault session (invalidated immediately on device lock / screen-off)
 * - Fresh authentication ([requireFreshUnlock]) enforced for secret disclosure & unredacted exports
 * - Everyday RF/NetOps/Sensor/Arduino monitoring tools stay instant and zero-friction.
 */
object AtlasBiometricGate {
    private val clock = BiometricSessionClock()
    private val _unlocked = MutableStateFlow(false)
    val unlocked = _unlocked.asStateFlow()

    fun isUnlocked(): Boolean {
        val ok = clock.isUnlocked(SystemClock.elapsedRealtime())
        if (_unlocked.value != ok) _unlocked.value = ok
        return ok
    }

    fun remainingLabel(): String {
        val rem = clock.remainingMillis(SystemClock.elapsedRealtime())
        if (rem <= 0L) {
            _unlocked.value = false
            return "Locked"
        }
        val secs = ((rem + 999L) / 1_000L).toInt()
        return "Unlocked · ${secs}s left"
    }

    fun lockNow(reason: String = "60s biometric vault session cleared") {
        val wasUnlocked = _unlocked.value
        clock.lock()
        _unlocked.value = false
        if (wasUnlocked) {
            AtlasSecurityAuditLog.record("VAULT_LOCKED", reason)
        }
    }

    fun invalidateOnDeviceLock(reason: String = "Device locked / screen off — vault session invalidated") {
        clock.lock()
        val wasUnlocked = _unlocked.value
        _unlocked.value = false
        if (wasUnlocked) {
            AtlasSecurityAuditLog.record("VAULT_LOCKED_DEVICE", reason)
        }
    }

    /** Requires a fresh BiometricPrompt verification (never satisfied by a cached session). */
    fun requireFreshUnlock(
        context: Context,
        title: String = "Confirm Identity",
        subtitle: String = "Fresh biometric or device-credential authentication is required for this sensitive action.",
        onUnlocked: () -> Unit,
        onDenied: (String) -> Unit = {}
    ) {
        val secure = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
        requireUnlock(
            context = context,
            deviceSecure = secure,
            title = title,
            subtitle = subtitle,
            requireFresh = true,
            onUnlocked = onUnlocked,
            onDenied = onDenied
        )
    }

    fun requireUnlock(
        context: Context,
        title: String = "Unlock Atlas Titan M2 Vault",
        subtitle: String = "Vault session stays active for 60s and locks immediately on screen-off.",
        onUnlocked: () -> Unit,
        onDenied: (String) -> Unit = {}
    ) {
        val secure = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
        requireUnlock(context, secure, title, subtitle, requireFresh = false, onUnlocked = onUnlocked, onDenied = onDenied)
    }

    internal fun requireUnlock(
        context: Context,
        deviceSecure: Boolean,
        title: String = "Unlock Atlas Titan M2 Vault",
        subtitle: String = "Vault session stays active for 60s and locks immediately on screen-off.",
        requireFresh: Boolean = false,
        onUnlocked: () -> Unit,
        onDenied: (String) -> Unit = {}
    ) {
        if (!deviceSecure) {
            clock.lock()
            _unlocked.value = false
            onDenied("Set a secure device screen lock before using the Atlas vault.")
            return
        }
        if (!requireFresh && isUnlocked()) {
            onUnlocked()
            return
        }
        val activity = findFragmentActivity(context)
        if (activity == null) {
            onDenied("Biometric prompt requires an active foreground screen.")
            return
        }
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(authenticators)
            .build()

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(activity, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                clock.markUnlocked(SystemClock.elapsedRealtime())
                _unlocked.value = true
                AtlasSecurityAuditLog.record(
                    if (requireFresh) "FRESH_AUTH_VERIFIED" else "VAULT_UNLOCKED_60S",
                    if (requireFresh) "Fresh biometric/credential verified for sensitive action ($title)"
                    else "Biometric/device credential verified (60s session)"
                )
                onUnlocked()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                onDenied(errString.toString())
            }
        })
        prompt.authenticate(promptInfo)
    }

    private fun findFragmentActivity(ctx: Context): FragmentActivity? {
        var cur: Context? = ctx
        while (cur is ContextWrapper) {
            if (cur is FragmentActivity) return cur
            cur = cur.baseContext
        }
        return cur as? FragmentActivity
    }
}

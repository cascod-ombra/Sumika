package io.github.cascodombra.sumika.security

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.view.Window
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.ui.settings.applySecureScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Delay options before locking Sumika after it goes to the background. */
enum class LockTimeout(val key: String, val millis: Long, val labelRes: Int) {
    IMMEDIATELY("immediately", 0L, R.string.lock_timeout_immediately),
    ONE_MINUTE("1m", 60_000L, R.string.lock_timeout_1m),
    FIVE_MINUTES("5m", 5 * 60_000L, R.string.lock_timeout_5m),
    FIFTEEN_MINUTES("15m", 15 * 60_000L, R.string.lock_timeout_15m),
    ONE_HOUR("1h", 60 * 60_000L, R.string.lock_timeout_1h);

    companion object {
        fun fromKey(key: String?): LockTimeout = entries.firstOrNull { it.key == key } ?: IMMEDIATELY
    }
}

/**
 * Pure decision for whether the app should lock when returning to the foreground.
 *
 * - Disabled -> never lock.
 * - Null [lastBackgroundAtMs] (cold start) -> always lock.
 * - [timeoutMs] <= 0 (Immediately) -> always lock.
 * - Clock moved backwards ([nowMs] < [lastBackgroundAtMs]) -> lock safely.
 * - Otherwise lock when elapsed time >= [timeoutMs].
 */
fun shouldLockOnForeground(
    enabled: Boolean,
    lastBackgroundAtMs: Long?,
    nowMs: Long,
    timeoutMs: Long,
): Boolean {
    if (!enabled) return false
    if (lastBackgroundAtMs == null) return true
    if (timeoutMs <= 0L) return true
    val elapsed = nowMs - lastBackgroundAtMs
    if (elapsed < 0L) return true
    return elapsed >= timeoutMs
}

/** Pure helper returning the allowed authenticator bitmask, or null if neither is available. */
fun resolveAllowedAuthenticators(
    biometricAvailable: Boolean,
    deviceCredentialAvailable: Boolean,
): Int? = when {
    biometricAvailable && deviceCredentialAvailable -> BIOMETRIC_WEAK or DEVICE_CREDENTIAL
    biometricAvailable -> BIOMETRIC_WEAK
    deviceCredentialAvailable -> DEVICE_CREDENTIAL
    else -> null
}

/** Unwraps Compose context wrappers to reach the host [FragmentActivity]. */
fun Context.findFragmentActivity(): FragmentActivity? {
    var current = this
    while (current is ContextWrapper) {
        if (current is FragmentActivity) return current
        current = current.baseContext
    }
    return null
}

private class PendingAuth(
    val onSuccess: () -> Unit,
    val onError: (String?) -> Unit,
)

/**
 * Process-wide app lock and hidden-category reveal state.
 * Locking only gates the UI; background workers, downloads, and notifications keep running.
 */
object AppLock : DefaultLifecycleObserver {
    private var appContext: Context? = null
    private var registered = false
    private var hasStartedOnce = false
    private var inBackground = false
    private var lastBackgroundAtMs: Long? = null
    private var autoPromptPending = false
    private var pendingAuth: PendingAuth? = null

    @Volatile
    var isAuthInProgress: Boolean = false
        private set

    private val _locked = MutableStateFlow(false)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    private val _lockError = MutableStateFlow<String?>(null)
    val lockError: StateFlow<String?> = _lockError.asStateFlow()

    private val _hiddenRevealed = MutableStateFlow(false)
    val hiddenRevealed: StateFlow<Boolean> = _hiddenRevealed.asStateFlow()

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _timeout = MutableStateFlow(LockTimeout.IMMEDIATELY)
    val timeout: StateFlow<LockTimeout> = _timeout.asStateFlow()

    private val _available = MutableStateFlow(false)
    val available: StateFlow<Boolean> = _available.asStateFlow()

    fun init(application: Application) {
        appContext = application.applicationContext
        val ctx = appContext!!
        _enabled.value = AppPrefs.appLockEnabled(ctx)
        _timeout.value = LockTimeout.fromKey(AppPrefs.appLockTimeout(ctx))
        _available.value = canAuthenticate(ctx)
        if (shouldLockOnForeground(isLockEffective(ctx), lastBackgroundAtMs = null, nowMs = SystemClock.elapsedRealtime(), timeoutMs = _timeout.value.millis)) {
            _locked.value = true
            autoPromptPending = true
        }
        if (!registered) {
            registered = true
            ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        }
    }

    fun allowedAuthenticators(context: Context): Int? {
        val bm = BiometricManager.from(context)
        val bio = bm.canAuthenticate(BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        val cred = bm.canAuthenticate(DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS
        return resolveAllowedAuthenticators(bio, cred)
    }

    fun canAuthenticate(context: Context): Boolean = allowedAuthenticators(context) != null

    fun refreshAvailability(context: Context): Boolean {
        val ok = canAuthenticate(context)
        _available.value = ok
        if (!ok && _locked.value) {
            // Never permanently trap the user if the device screen lock was removed.
            _locked.value = false
            _lockError.value = null
            autoPromptPending = false
        }
        return ok
    }

    private fun isLockEffective(context: Context? = appContext): Boolean {
        val ctx = context ?: return false
        return _enabled.value && canAuthenticate(ctx)
    }

    fun setEnabled(context: Context, on: Boolean) {
        AppPrefs.setAppLockEnabled(context, on)
        _enabled.value = on
        _available.value = canAuthenticate(context)
        if (!on) {
            _locked.value = false
            _lockError.value = null
            autoPromptPending = false
            lastBackgroundAtMs = null
        } else {
            // User just authenticated to turn lock on; keep the current session unlocked.
            lastBackgroundAtMs = null
            autoPromptPending = false
        }
    }

    fun setTimeout(context: Context, choice: LockTimeout) {
        AppPrefs.setAppLockTimeout(context, choice.key)
        _timeout.value = choice
    }

    fun setHiddenRevealed(revealed: Boolean) {
        _hiddenRevealed.value = revealed
    }

    private fun lockNow() {
        _locked.value = true
        _lockError.value = null
        _hiddenRevealed.value = false
        autoPromptPending = true
    }

    override fun onStart(owner: LifecycleOwner) {
        if (isAuthInProgress) return
        if (!hasStartedOnce) {
            hasStartedOnce = true
            inBackground = false
            return
        }
        onForegroundCheck()
    }

    override fun onStop(owner: LifecycleOwner) {
        if (isAuthInProgress) return
        val now = SystemClock.elapsedRealtime()
        if (!inBackground) {
            inBackground = true
            lastBackgroundAtMs = now
        }
        _hiddenRevealed.value = false
        if (isLockEffective() && shouldLockOnForeground(true, lastBackgroundAtMs, now, _timeout.value.millis)) {
            lockNow()
        }
    }

    /** Called before MainActivity finishes stopping (not on rotation or PiP). */
    fun onActivityStopping(window: Window, secureScreenEnabled: Boolean) {
        if (isAuthInProgress) return
        val now = SystemClock.elapsedRealtime()
        inBackground = true
        lastBackgroundAtMs = now
        _hiddenRevealed.value = false
        if (isLockEffective() && _timeout.value.millis <= 0L) {
            lockNow()
        }
        if (_locked.value || secureScreenEnabled) {
            applySecureScreen(window, true)
        }
    }

    /** Evaluates lock state when returning to the foreground (including < 700ms round-trips). */
    fun onForegroundCheck() {
        if (isAuthInProgress || !inBackground) return
        val now = SystemClock.elapsedRealtime()
        val effective = isLockEffective()
        val shouldLock = shouldLockOnForeground(effective, lastBackgroundAtMs, now, _timeout.value.millis)
        inBackground = false
        lastBackgroundAtMs = null
        if (shouldLock) {
            lockNow()
        } else if (_locked.value) {
            autoPromptPending = true
        }
    }

    fun consumeAutoPrompt(): Boolean {
        if (!_locked.value || !autoPromptPending || isAuthInProgress) return false
        autoPromptPending = false
        return true
    }

    /** Called in MainActivity.onCreate on recreation so a prompt surviving rotation keeps its callback. */
    fun reattachIfNeeded(activity: FragmentActivity) {
        val pending = pendingAuth ?: return
        BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), buildCallback(pending))
    }

    /** Called in MainActivity.onDestroy when finishing permanently (not rotating). */
    fun clearPendingAuth() {
        pendingAuth = null
        isAuthInProgress = false
    }

    fun unlock(activity: FragmentActivity) {
        _lockError.value = null
        authenticate(
            activity = activity,
            title = activity.getString(R.string.app_lock_prompt_title),
            onSuccess = {
                _locked.value = false
                _lockError.value = null
                autoPromptPending = false
                lastBackgroundAtMs = null
                inBackground = false
            },
            onError = { message -> _lockError.value = message },
        )
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String,
        onSuccess: () -> Unit,
        onError: (String?) -> Unit = {},
    ) {
        if (isAuthInProgress) return
        val allowed = allowedAuthenticators(activity)
        if (allowed == null) {
            onError(activity.getString(R.string.settings_app_lock_unavailable))
            return
        }
        val request = PendingAuth(onSuccess, onError)
        pendingAuth = request
        isAuthInProgress = true
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), buildCallback(request))
        val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setAllowedAuthenticators(allowed)
        if ((allowed and DEVICE_CREDENTIAL) == 0) {
            builder.setNegativeButtonText(activity.getString(R.string.cancel))
        }
        runCatching {
            prompt.authenticate(builder.build())
        }.onFailure {
            pendingAuth = null
            isAuthInProgress = false
            onError(it.localizedMessage)
        }
    }

    private fun buildCallback(request: PendingAuth) = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
            pendingAuth = null
            isAuthInProgress = false
            request.onSuccess()
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            pendingAuth = null
            isAuthInProgress = false
            val cancelled = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                errorCode == BiometricPrompt.ERROR_CANCELED ||
                errorCode == BiometricPrompt.ERROR_TIMEOUT
            request.onError(if (cancelled) null else errString.toString().ifBlank { null })
        }
    }
}

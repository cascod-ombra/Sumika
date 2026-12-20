package io.github.cascodombra.sumika.security

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Handler
import android.os.Looper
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

/** Handle allowing [AppLock] to cancel a running authentication prompt. */
fun interface AuthHandle {
    fun cancel()
}

/** Terminal callbacks for a single authentication request. */
interface AuthCallbacks {
    fun onSucceeded()
    fun onCancelled()
    fun onError(message: String?)
}

/** Abstraction over system biometric/device-credential authentication. */
interface Authenticator {
    fun canAuthenticate(context: Context): Boolean

    fun authenticate(
        activity: FragmentActivity,
        title: String,
        callbacks: AuthCallbacks,
    ): AuthHandle?

    /**
     * Reattaches callbacks to an already-showing prompt after activity recreation.
     * Returns null when no prompt survived recreation.
     */
    fun reattach(
        activity: FragmentActivity,
        callbacks: AuthCallbacks,
    ): AuthHandle? = null

    /** True when the prompt renders a real system window that takes focus away from the activity. */
    val stealsWindowFocus: Boolean get() = false

    /** True on Android versions where launching the device-credential prompt can trigger Activity.onStop(). */
    val systemPromptMayStopActivity: Boolean get() = false
}

/** Production [Authenticator] backed by AndroidX [BiometricPrompt]. */
class BiometricPromptAuthenticator : Authenticator {
    override val stealsWindowFocus: Boolean = true
    override val systemPromptMayStopActivity: Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.R

    override fun canAuthenticate(context: Context): Boolean = AppLock.allowedAuthenticators(context) != null

    override fun authenticate(
        activity: FragmentActivity,
        title: String,
        callbacks: AuthCallbacks,
    ): AuthHandle? {
        val allowed = AppLock.allowedAuthenticators(activity)
        if (allowed == null) {
            callbacks.onError(activity.getString(R.string.settings_app_lock_unavailable))
            return null
        }
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), buildCallback(callbacks))
        val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setAllowedAuthenticators(allowed)
        if ((allowed and DEVICE_CREDENTIAL) == 0) {
            builder.setNegativeButtonText(activity.getString(R.string.cancel))
        }
        return try {
            prompt.authenticate(builder.build())
            AuthHandle { runCatching { prompt.cancelAuthentication() } }
        } catch (t: Throwable) {
            callbacks.onError(t.localizedMessage)
            null
        }
    }

    override fun reattach(
        activity: FragmentActivity,
        callbacks: AuthCallbacks,
    ): AuthHandle? {
        val hasFragment = activity.supportFragmentManager.findFragmentByTag(BIOMETRIC_FRAGMENT_TAG) != null
        if (!hasFragment) return null
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), buildCallback(callbacks))
        return AuthHandle { runCatching { prompt.cancelAuthentication() } }
    }

    private fun buildCallback(callbacks: AuthCallbacks) = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
            callbacks.onSucceeded()
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            val cancelled = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                errorCode == BiometricPrompt.ERROR_CANCELED ||
                errorCode == BiometricPrompt.ERROR_TIMEOUT
            if (cancelled) {
                callbacks.onCancelled()
            } else {
                callbacks.onError(errString.toString().ifBlank { null })
            }
        }
    }

    private companion object {
        const val BIOMETRIC_FRAGMENT_TAG = "androidx.biometric.BiometricFragment"
    }
}

private class PendingAuth(
    val token: Long,
    val onSuccess: () -> Unit,
    val onError: (String?) -> Unit,
)

/**
 * Process-wide app lock and hidden-category reveal state.
 * Locking only gates the UI; background workers, downloads, and notifications keep running.
 */
object AppLock : DefaultLifecycleObserver {
    private const val FOCUS_LOST_RECOVERY_DELAY_MS = 450L

    private val machine = AppLockStateMachine()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var registered = false

    @Volatile
    private var authenticator: Authenticator = BiometricPromptAuthenticator()

    private var pendingAuth: PendingAuth? = null
    private var activeHandle: AuthHandle? = null
    private var authSawFocusLoss = false
    private var focusWatchdog: Runnable? = null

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
        val enabled = AppPrefs.appLockEnabled(ctx)
        val timeout = LockTimeout.fromKey(AppPrefs.appLockTimeout(ctx))
        val available = canAuthenticate(ctx)
        _timeout.value = timeout
        cancelWatchdog()
        cancelActiveHandle()
        pendingAuth = null
        applyTransition(machine.init(enabled = enabled, available = available, timeoutMs = timeout.millis))
        if (!registered) {
            registered = true
            ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        }
    }

    /** Replaces the [Authenticator] implementation (used by instrumented tests). */
    fun setAuthenticator(next: Authenticator) {
        cancelWatchdog()
        cancelActiveHandle()
        pendingAuth?.let { applyTransition(machine.promptLost(it.token)) }
        pendingAuth = null
        authenticator = next
        appContext?.let { refreshAvailability(it) }
    }

    /** Restores the default [BiometricPromptAuthenticator]. */
    fun resetAuthenticator() {
        setAuthenticator(BiometricPromptAuthenticator())
    }

    fun allowedAuthenticators(context: Context): Int? {
        val bm = BiometricManager.from(context)
        val bio = bm.canAuthenticate(BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        val cred = bm.canAuthenticate(DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS
        return resolveAllowedAuthenticators(bio, cred)
    }

    fun canAuthenticate(context: Context): Boolean = authenticator.canAuthenticate(context)

    fun refreshAvailability(context: Context): Boolean {
        val ok = canAuthenticate(context)
        applyTransition(machine.availabilityChanged(ok))
        return ok
    }

    fun setEnabled(context: Context, on: Boolean) {
        AppPrefs.setAppLockEnabled(context, on)
        applyTransition(machine.enabledChanged(enabled = on, available = canAuthenticate(context)))
    }

    fun setTimeout(context: Context, choice: LockTimeout) {
        AppPrefs.setAppLockTimeout(context, choice.key)
        _timeout.value = choice
        applyTransition(machine.timeoutChanged(choice.millis))
    }

    fun setHiddenRevealed(revealed: Boolean) {
        machine.setHiddenRevealed(revealed)
        _hiddenRevealed.value = revealed
    }

    override fun onStart(owner: LifecycleOwner) {
        applyTransition(machine.processStart(SystemClock.elapsedRealtime()))
    }

    override fun onStop(owner: LifecycleOwner) {
        cancelWatchdog()
        applyTransition(
            machine.processStop(
                nowMs = SystemClock.elapsedRealtime(),
                systemPromptMayStopActivity = authenticator.systemPromptMayStopActivity,
            ),
        )
    }

    /** Called before MainActivity finishes stopping (not on rotation or PiP). */
    fun onActivityStopping(window: Window, secureScreenEnabled: Boolean) {
        cancelWatchdog()
        applyTransition(
            machine.activityStopping(
                nowMs = SystemClock.elapsedRealtime(),
                systemPromptMayStopActivity = authenticator.systemPromptMayStopActivity,
            ),
        )
        if (_locked.value || secureScreenEnabled) {
            applySecureScreen(window, true)
        }
    }

    /** Evaluates lock state when returning to the foreground (including < 700ms round-trips). */
    fun onForegroundCheck() {
        applyTransition(machine.foregroundCheck(SystemClock.elapsedRealtime()))
    }

    fun consumeAutoPrompt(): Boolean {
        val shouldShow = machine.consumeAutoPrompt()
        publishSnapshot(machine.snapshot())
        return shouldShow
    }

    /**
     * Recovers if a real system prompt took window focus and later vanished without delivering
     * any callback (e.g., OEM/system dismissal bug).
     */
    fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!authenticator.stealsWindowFocus || !isAuthInProgress) {
            cancelWatchdog()
            return
        }
        if (!hasFocus) {
            authSawFocusLoss = true
            cancelWatchdog()
            return
        }
        if (!authSawFocusLoss) return
        val expectedToken = pendingAuth?.token ?: return
        cancelWatchdog()
        val task = Runnable {
            focusWatchdog = null
            if (pendingAuth?.token == expectedToken && isAuthInProgress) {
                applyTransition(machine.promptLost(expectedToken))
            }
        }
        focusWatchdog = task
        mainHandler.postDelayed(task, FOCUS_LOST_RECOVERY_DELAY_MS)
    }

    /** Called in MainActivity.onCreate on recreation so a prompt surviving rotation keeps its callback. */
    fun reattachIfNeeded(activity: FragmentActivity) {
        val pending = pendingAuth ?: return
        val handle = authenticator.reattach(activity, buildCallbacks(pending))
        if (handle != null) {
            activeHandle = handle
        } else {
            applyTransition(machine.activityRecreated(promptStillAttached = false))
        }
    }

    /** Called in MainActivity.onDestroy. */
    fun onActivityDestroyed(isChangingConfigurations: Boolean) {
        cancelWatchdog()
        applyTransition(machine.activityDestroyed(isChangingConfigurations))
    }

    fun unlock(activity: FragmentActivity) {
        authenticateInternal(
            activity = activity,
            title = activity.getString(R.string.app_lock_prompt_title),
            purpose = AuthPurpose.UNLOCK,
            onSuccess = {},
            onError = {},
        )
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String,
        onSuccess: () -> Unit,
        onError: (String?) -> Unit = {},
    ) {
        authenticateInternal(
            activity = activity,
            title = title,
            purpose = AuthPurpose.ACTION,
            onSuccess = onSuccess,
            onError = onError,
        )
    }

    private fun authenticateInternal(
        activity: FragmentActivity,
        title: String,
        purpose: AuthPurpose,
        onSuccess: () -> Unit,
        onError: (String?) -> Unit,
    ) {
        if (!canAuthenticate(activity)) {
            val message = activity.getString(R.string.settings_app_lock_unavailable)
            if (purpose == AuthPurpose.UNLOCK) _lockError.value = message
            onError(message)
            return
        }
        val started = machine.authStarted(purpose)
        publishSnapshot(started.snapshot)
        val token = started.token ?: return

        val request = PendingAuth(token, onSuccess, onError)
        pendingAuth = request
        authSawFocusLoss = false
        cancelWatchdog()

        val handle = authenticator.authenticate(activity, title, buildCallbacks(request))
        if (pendingAuth === request && isAuthInProgress) {
            activeHandle = handle
            if (handle == null) {
                // Authenticator returned null without firing a callback; never leave auth stuck.
                applyTransition(machine.authErrored(token, null))
            }
        }
    }

    private fun buildCallbacks(request: PendingAuth) = object : AuthCallbacks {
        override fun onSucceeded() {
            if (pendingAuth?.token != request.token) return
            cancelWatchdog()
            pendingAuth = null
            activeHandle = null
            authSawFocusLoss = false
            publishSnapshot(machine.authSucceeded(request.token).snapshot)
            request.onSuccess()
        }

        override fun onCancelled() {
            if (pendingAuth?.token != request.token) return
            cancelWatchdog()
            pendingAuth = null
            activeHandle = null
            authSawFocusLoss = false
            publishSnapshot(machine.authCancelled(request.token).snapshot)
            request.onError(null)
        }

        override fun onError(message: String?) {
            if (pendingAuth?.token != request.token) return
            cancelWatchdog()
            pendingAuth = null
            activeHandle = null
            authSawFocusLoss = false
            publishSnapshot(machine.authErrored(request.token, message).snapshot)
            request.onError(message)
        }
    }

    private fun applyTransition(result: TransitionResult) {
        if (result.shouldCancelPrompt) {
            cancelWatchdog()
            cancelActiveHandle()
            pendingAuth = null
            authSawFocusLoss = false
        }
        publishSnapshot(result.snapshot)
    }

    private fun publishSnapshot(snapshot: AppLockSnapshot) {
        isAuthInProgress = snapshot.authInProgress
        _locked.value = snapshot.locked
        _lockError.value = snapshot.lockError
        _hiddenRevealed.value = snapshot.hiddenRevealed
        _enabled.value = snapshot.enabled
        _available.value = snapshot.available
    }

    private fun cancelActiveHandle() {
        val handle = activeHandle
        activeHandle = null
        handle?.cancel()
    }

    private fun cancelWatchdog() {
        focusWatchdog?.let { mainHandler.removeCallbacks(it) }
        focusWatchdog = null
    }
}

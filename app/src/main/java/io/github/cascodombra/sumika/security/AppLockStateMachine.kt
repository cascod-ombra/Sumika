package io.github.cascodombra.sumika.security

/** Purpose of a single authentication prompt. */
enum class AuthPurpose {
    /** Unlocking the full-screen app lock. */
    UNLOCK,

    /** Confirming identity for an action (toggling app lock, revealing hidden categories). */
    ACTION,
}

/** Immutable view of the app lock state machine. */
data class AppLockSnapshot(
    val locked: Boolean,
    val shouldShowPrompt: Boolean,
    val authInProgress: Boolean,
    val lockError: String?,
    val hiddenRevealed: Boolean,
    val enabled: Boolean,
    val available: Boolean,
    val timeoutMs: Long,
    val inBackground: Boolean,
    val lastBackgroundAtMs: Long?,
    val inForeground: Boolean,
)

/** Result of feeding an event into [AppLockStateMachine]. */
data class TransitionResult(
    val snapshot: AppLockSnapshot,
    /** True when the host should cancel any active system authentication prompt. */
    val shouldCancelPrompt: Boolean = false,
    /** Non-null only for [AppLockStateMachine.authStarted] when a new auth request was accepted. */
    val token: Long? = null,
)

/**
 * Pure, deterministic state machine for app lock decisions.
 *
 * Invariants guaranteed by this class:
 * - When enabled, available, and timeout is Immediately (<= 0), returning to foreground after
 *   stopping always locks the app.
 * - [authInProgress] can never survive the app genuinely leaving to the background, activity
 *   destruction, or recreation without an attached prompt.
 * - At most one authentication prompt can be in progress at a time.
 * - When locked and in foreground, at most one automatic prompt is offered per return.
 * - Stale callbacks whose token does not match the current request are ignored.
 */
class AppLockStateMachine {
    private var enabled: Boolean = false
    private var available: Boolean = false
    private var timeoutMs: Long = 0L
    private var locked: Boolean = false
    private var inBackground: Boolean = false
    private var lastBackgroundAtMs: Long? = null
    private var hasStartedOnce: Boolean = false
    private var inForeground: Boolean = false
    private var authInProgress: Boolean = false
    private var authToken: Long = 0L
    private var authPurpose: AuthPurpose? = null
    private var authSawStop: Boolean = false
    private var authSystemPromptMayStop: Boolean = false
    private var autoPromptPending: Boolean = false
    private var autoPromptShownThisReturn: Boolean = false
    private var lockError: String? = null
    private var hiddenRevealed: Boolean = false

    private val isEffective: Boolean
        get() = enabled && available

    fun snapshot(): AppLockSnapshot = AppLockSnapshot(
        locked = locked,
        shouldShowPrompt = locked &&
            inForeground &&
            autoPromptPending &&
            !autoPromptShownThisReturn &&
            !authInProgress &&
            isEffective,
        authInProgress = authInProgress,
        lockError = lockError,
        hiddenRevealed = hiddenRevealed,
        enabled = enabled,
        available = available,
        timeoutMs = timeoutMs,
        inBackground = inBackground,
        lastBackgroundAtMs = lastBackgroundAtMs,
        inForeground = inForeground,
    )

    fun init(enabled: Boolean, available: Boolean, timeoutMs: Long): TransitionResult {
        this.enabled = enabled
        this.available = available
        this.timeoutMs = timeoutMs
        inBackground = false
        lastBackgroundAtMs = null
        hasStartedOnce = false
        inForeground = false
        clearAuthFields()
        lockError = null
        hiddenRevealed = false
        autoPromptShownThisReturn = false
        if (shouldLockOnForeground(isEffective, lastBackgroundAtMs = null, nowMs = 0L, timeoutMs = timeoutMs)) {
            locked = true
            autoPromptPending = true
        } else {
            locked = false
            autoPromptPending = false
        }
        return TransitionResult(snapshot())
    }

    fun availabilityChanged(available: Boolean): TransitionResult {
        this.available = available
        var cancel = false
        if (!available && locked) {
            // Never permanently trap the user if the device screen lock was removed.
            locked = false
            lockError = null
            autoPromptPending = false
            autoPromptShownThisReturn = false
            if (authInProgress) {
                clearAuthFields()
                cancel = true
            }
        }
        return TransitionResult(snapshot(), shouldCancelPrompt = cancel)
    }

    fun enabledChanged(enabled: Boolean, available: Boolean = this.available): TransitionResult {
        this.enabled = enabled
        this.available = available
        var cancel = false
        if (!enabled) {
            locked = false
            lockError = null
            autoPromptPending = false
            autoPromptShownThisReturn = false
            lastBackgroundAtMs = null
            inBackground = false
            if (authInProgress && authPurpose == AuthPurpose.UNLOCK) {
                clearAuthFields()
                cancel = true
            }
        } else {
            // User just authenticated to enable lock; keep the current session unlocked.
            locked = false
            lockError = null
            lastBackgroundAtMs = null
            inBackground = false
            autoPromptPending = false
            autoPromptShownThisReturn = false
        }
        return TransitionResult(snapshot(), shouldCancelPrompt = cancel)
    }

    fun timeoutChanged(timeoutMs: Long): TransitionResult {
        this.timeoutMs = timeoutMs
        return TransitionResult(snapshot())
    }

    fun setHiddenRevealed(revealed: Boolean) {
        hiddenRevealed = revealed
    }

    fun activityStopping(nowMs: Long, systemPromptMayStopActivity: Boolean = false): TransitionResult =
        handleStop(nowMs, systemPromptMayStopActivity)

    fun processStop(nowMs: Long, systemPromptMayStopActivity: Boolean = false): TransitionResult =
        handleStop(nowMs, systemPromptMayStopActivity)

    private fun handleStop(nowMs: Long, systemPromptMayStopActivity: Boolean): TransitionResult {
        inForeground = false
        hiddenRevealed = false
        autoPromptShownThisReturn = false
        if (!inBackground) {
            inBackground = true
            lastBackgroundAtMs = nowMs
        }
        if (authInProgress) {
            if (systemPromptMayStopActivity) {
                authSawStop = true
                authSystemPromptMayStop = true
                return TransitionResult(snapshot(), shouldCancelPrompt = false)
            }
            clearAuthFields()
            if (isEffective && (locked || shouldLockOnForeground(true, lastBackgroundAtMs, nowMs, timeoutMs))) {
                lockNow()
            }
            return TransitionResult(snapshot(), shouldCancelPrompt = true)
        }
        if (isEffective && (locked || shouldLockOnForeground(true, lastBackgroundAtMs, nowMs, timeoutMs))) {
            lockNow()
        }
        return TransitionResult(snapshot(), shouldCancelPrompt = false)
    }

    fun processStart(nowMs: Long): TransitionResult {
        if (!hasStartedOnce) {
            hasStartedOnce = true
            inForeground = true
            inBackground = false
            return TransitionResult(snapshot())
        }
        return foregroundCheck(nowMs)
    }

    fun foregroundCheck(nowMs: Long): TransitionResult {
        hasStartedOnce = true
        inForeground = true
        var cancel = false
        if (authInProgress) {
            if (authSawStop && authSystemPromptMayStop) {
                // On API < 30, ConfirmDeviceCredentialActivity may stop MainActivity while still open.
                // Wait for its callback (or the focus watchdog calling promptLost).
                return TransitionResult(snapshot())
            }
            if (inBackground) {
                // Returning from background with an auth flag still set means the prompt is gone.
                clearAuthFields()
                cancel = true
            } else {
                return TransitionResult(snapshot())
            }
        }
        if (!inBackground) {
            return TransitionResult(snapshot(), shouldCancelPrompt = cancel)
        }
        val shouldLock = shouldLockOnForeground(isEffective, lastBackgroundAtMs, nowMs, timeoutMs)
        inBackground = false
        lastBackgroundAtMs = null
        if (shouldLock) {
            lockNow()
        } else if (locked) {
            autoPromptPending = true
            autoPromptShownThisReturn = false
        }
        return TransitionResult(snapshot(), shouldCancelPrompt = cancel)
    }

    /** Consumes the one automatic prompt owed for the current foreground visit/cold start. */
    fun consumeAutoPrompt(): Boolean {
        if (!snapshot().shouldShowPrompt) return false
        autoPromptPending = false
        autoPromptShownThisReturn = true
        return true
    }

    /**
     * Marks an authentication prompt as started.
     * Returns a non-null [TransitionResult.token] if accepted, or null if one is already running
     * or authentication is unavailable.
     */
    fun authStarted(purpose: AuthPurpose): TransitionResult {
        if (authInProgress || !available) {
            return TransitionResult(snapshot(), shouldCancelPrompt = false, token = null)
        }
        authToken += 1L
        authInProgress = true
        authPurpose = purpose
        authSawStop = false
        authSystemPromptMayStop = false
        if (purpose == AuthPurpose.UNLOCK) {
            lockError = null
            autoPromptPending = false
            autoPromptShownThisReturn = true
        }
        return TransitionResult(snapshot(), shouldCancelPrompt = false, token = authToken)
    }

    fun authSucceeded(token: Long): TransitionResult {
        if (!authInProgress || token != authToken) return TransitionResult(snapshot())
        val purpose = authPurpose
        val sawStop = authSawStop
        clearAuthFields()
        if (purpose == AuthPurpose.UNLOCK) {
            locked = false
            lockError = null
            autoPromptPending = false
            autoPromptShownThisReturn = false
            inBackground = false
            lastBackgroundAtMs = null
            inForeground = true
        } else if (sawStop) {
            inBackground = false
            lastBackgroundAtMs = null
            inForeground = true
        }
        return TransitionResult(snapshot())
    }

    /**
     * Records a terminal authentication failure (the prompt has closed without succeeding).
     * Note: BiometricPrompt's soft `onAuthenticationFailed()` keeps the prompt open and should
     * not call this method.
     */
    fun authFailed(token: Long, message: String? = null): TransitionResult =
        authErrored(token, message)

    fun authErrored(token: Long, message: String?): TransitionResult {
        if (!authInProgress || token != authToken) return TransitionResult(snapshot())
        val purpose = authPurpose
        val sawStop = authSawStop
        clearAuthFields()
        if (purpose == AuthPurpose.UNLOCK) {
            lockError = message
            autoPromptPending = false
            autoPromptShownThisReturn = true
        }
        if (sawStop) {
            inBackground = false
            lastBackgroundAtMs = null
            inForeground = true
        }
        return TransitionResult(snapshot())
    }

    fun authCancelled(token: Long): TransitionResult {
        if (!authInProgress || token != authToken) return TransitionResult(snapshot())
        val purpose = authPurpose
        val sawStop = authSawStop
        clearAuthFields()
        if (purpose == AuthPurpose.UNLOCK) {
            lockError = null
            // Keep the lock screen up without re-opening the prompt on the same return.
            autoPromptPending = false
            autoPromptShownThisReturn = true
        }
        if (sawStop) {
            inBackground = false
            lastBackgroundAtMs = null
            inForeground = true
        }
        return TransitionResult(snapshot())
    }

    /** Called when the system prompt disappeared (e.g. Back/system dismissal) without a callback. */
    fun promptLost(token: Long): TransitionResult {
        if (!authInProgress || token != authToken) return TransitionResult(snapshot())
        val purpose = authPurpose
        val sawStop = authSawStop
        clearAuthFields()
        if (purpose == AuthPurpose.UNLOCK) {
            lockError = null
            autoPromptPending = false
            autoPromptShownThisReturn = true
        }
        if (sawStop) {
            inBackground = false
            lastBackgroundAtMs = null
            inForeground = true
        }
        return TransitionResult(snapshot(), shouldCancelPrompt = true)
    }

    /** Called after activity recreation when checking whether the prompt fragment survived. */
    fun activityRecreated(promptStillAttached: Boolean): TransitionResult {
        if (authInProgress && !promptStillAttached) {
            val wasUnlocking = authPurpose == AuthPurpose.UNLOCK && locked
            clearAuthFields()
            if (wasUnlocking) {
                autoPromptPending = true
                autoPromptShownThisReturn = false
            }
            return TransitionResult(snapshot(), shouldCancelPrompt = true)
        }
        return TransitionResult(snapshot())
    }

    /** Called from Activity.onDestroy; clears any active auth when not recreating for config change. */
    fun activityDestroyed(isChangingConfigurations: Boolean): TransitionResult {
        if (!isChangingConfigurations && authInProgress) {
            clearAuthFields()
            return TransitionResult(snapshot(), shouldCancelPrompt = true)
        }
        return TransitionResult(snapshot())
    }

    private fun lockNow() {
        locked = true
        lockError = null
        hiddenRevealed = false
        autoPromptPending = true
        autoPromptShownThisReturn = false
    }

    private fun clearAuthFields() {
        authInProgress = false
        authPurpose = null
        authSawStop = false
        authSystemPromptMayStop = false
        authToken += 1L
    }
}

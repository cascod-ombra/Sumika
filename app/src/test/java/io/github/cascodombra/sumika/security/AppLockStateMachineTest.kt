package io.github.cascodombra.sumika.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockStateMachineTest {
    @Test
    fun `sequence a b c - unlock on return, 1m stays unlocked, switching to Immediately locks on next return`() {
        val sm = AppLockStateMachine()
        // Cold start locked with Immediately.
        sm.init(enabled = true, available = true, timeoutMs = 0L)
        sm.processStart(nowMs = 1_000L)
        sm.foregroundCheck(nowMs = 1_000L)
        assertTrue(sm.snapshot().locked)
        assertTrue(sm.snapshot().shouldShowPrompt)

        // (a) Unlock through the automatic prompt shown on start/return.
        assertTrue(sm.consumeAutoPrompt())
        val unlock = sm.authStarted(AuthPurpose.UNLOCK)
        assertNotNull(unlock.token)
        assertFalse(sm.snapshot().shouldShowPrompt)
        sm.authSucceeded(unlock.token!!)
        assertFalse(sm.snapshot().locked)
        assertFalse(sm.snapshot().authInProgress)

        // (b) Set Lock after = 1 minute, press Home, return after 3 s -> NOT locked.
        sm.timeoutChanged(60_000L)
        sm.activityStopping(nowMs = 5_000L)
        sm.processStop(nowMs = 5_700L)
        sm.foregroundCheck(nowMs = 8_000L)
        assertFalse(sm.snapshot().locked)
        assertFalse(sm.snapshot().shouldShowPrompt)

        // (c) Set Lock after = Immediately, press Home 1 s later, return 2 s later -> MUST lock & prompt.
        sm.timeoutChanged(0L)
        sm.activityStopping(nowMs = 9_000L)
        sm.processStop(nowMs = 9_700L)
        assertTrue(sm.snapshot().locked)
        sm.foregroundCheck(nowMs = 11_000L)
        assertTrue(sm.snapshot().locked)
        assertTrue(sm.snapshot().shouldShowPrompt)
    }

    @Test
    fun `sequence c with stale authInProgress still locks on return when timeout is Immediately`() {
        val sm = AppLockStateMachine()
        sm.init(enabled = true, available = true, timeoutMs = 60_000L)
        sm.processStart(nowMs = 0L)
        val first = sm.authStarted(AuthPurpose.UNLOCK)
        sm.authSucceeded(first.token!!)

        // Simulate a prompt started (e.g. for an action) whose callback never fires.
        val stuck = sm.authStarted(AuthPurpose.ACTION)
        assertNotNull(stuck.token)
        assertTrue(sm.snapshot().authInProgress)

        sm.timeoutChanged(0L)
        val stopResult = sm.activityStopping(nowMs = 1_000L)
        assertTrue(stopResult.shouldCancelPrompt)
        assertFalse(sm.snapshot().authInProgress)
        assertTrue(sm.snapshot().locked)

        sm.foregroundCheck(nowMs = 3_000L)
        assertTrue(sm.snapshot().locked)
        assertTrue(sm.snapshot().shouldShowPrompt)
        assertFalse(sm.snapshot().authInProgress)
    }

    @Test
    fun `sequence d - cancelled or lost prompt stays locked, Back to home and reopen offers one auto prompt`() {
        val sm = AppLockStateMachine()
        sm.init(enabled = true, available = true, timeoutMs = 0L)
        sm.processStart(nowMs = 0L)
        sm.foregroundCheck(nowMs = 0L)
        assertTrue(sm.consumeAutoPrompt())
        val first = sm.authStarted(AuthPurpose.UNLOCK)
        sm.authCancelled(first.token!!)

        // Lock screen stays visible, no second prompt automatically on the same return.
        assertTrue(sm.snapshot().locked)
        assertFalse(sm.snapshot().authInProgress)
        assertFalse(sm.snapshot().shouldShowPrompt)
        assertFalse(sm.consumeAutoPrompt())

        // User presses Back (app goes to background) and reopens -> exactly one auto prompt.
        sm.activityStopping(nowMs = 2_000L)
        sm.processStop(nowMs = 2_700L)
        sm.foregroundCheck(nowMs = 4_000L)
        assertTrue(sm.snapshot().locked)
        assertTrue(sm.snapshot().shouldShowPrompt)
        assertTrue(sm.consumeAutoPrompt())
        assertFalse(sm.consumeAutoPrompt())
    }

    @Test
    fun `authInProgress never survives activity recreation without attached prompt`() {
        val sm = AppLockStateMachine()
        sm.init(enabled = true, available = true, timeoutMs = 0L)
        sm.processStart(nowMs = 0L)
        val first = sm.authStarted(AuthPurpose.UNLOCK)
        assertTrue(sm.snapshot().authInProgress)

        // Activity recreated with prompt still attached keeps authInProgress.
        val kept = sm.activityRecreated(promptStillAttached = true)
        assertFalse(kept.shouldCancelPrompt)
        assertTrue(sm.snapshot().authInProgress)

        // Activity recreated when prompt fragment is gone clears authInProgress and restores auto-prompt.
        val lost = sm.activityRecreated(promptStillAttached = false)
        assertTrue(lost.shouldCancelPrompt)
        assertFalse(sm.snapshot().authInProgress)
        assertTrue(sm.snapshot().locked)
        assertTrue(sm.snapshot().shouldShowPrompt)

        // Stale token callback from the lost prompt is ignored.
        sm.authSucceeded(first.token!!)
        assertTrue(sm.snapshot().locked)
    }

    @Test
    fun `authInProgress never survives promptLost, activityDestroyed, or backgrounding`() {
        val sm = AppLockStateMachine()
        sm.init(enabled = true, available = true, timeoutMs = 0L)
        sm.processStart(nowMs = 0L)

        // 1. Prompt dismissed by Back/system without callback.
        val t1 = sm.authStarted(AuthPurpose.UNLOCK).token!!
        assertTrue(sm.snapshot().authInProgress)
        val lost = sm.promptLost(t1)
        assertTrue(lost.shouldCancelPrompt)
        assertFalse(sm.snapshot().authInProgress)
        assertTrue(sm.snapshot().locked)

        // 2. Activity destroyed permanently.
        val t2 = sm.authStarted(AuthPurpose.UNLOCK).token!!
        assertTrue(sm.snapshot().authInProgress)
        assertFalse(sm.activityDestroyed(isChangingConfigurations = true).shouldCancelPrompt)
        assertTrue(sm.snapshot().authInProgress)
        assertTrue(sm.activityDestroyed(isChangingConfigurations = false).shouldCancelPrompt)
        assertFalse(sm.snapshot().authInProgress)
        sm.authSucceeded(t2)
        assertTrue(sm.snapshot().locked)

        // 3. Process stops while prompt is active.
        val t3 = sm.authStarted(AuthPurpose.UNLOCK).token!!
        assertTrue(sm.snapshot().authInProgress)
        assertTrue(sm.processStop(nowMs = 5_000L).shouldCancelPrompt)
        assertFalse(sm.snapshot().authInProgress)
        sm.authSucceeded(t3)
        assertTrue(sm.snapshot().locked)
    }

    @Test
    fun `at most one prompt at a time and stale callbacks are ignored`() {
        val sm = AppLockStateMachine()
        sm.init(enabled = true, available = true, timeoutMs = 0L)
        sm.processStart(nowMs = 0L)

        val first = sm.authStarted(AuthPurpose.UNLOCK)
        assertNotNull(first.token)
        val second = sm.authStarted(AuthPurpose.ACTION)
        assertNull(second.token)
        assertTrue(sm.snapshot().authInProgress)

        // Wrong token cannot clear or unlock.
        sm.authSucceeded(first.token!! + 99L)
        assertTrue(sm.snapshot().authInProgress)
        assertTrue(sm.snapshot().locked)

        sm.authErrored(first.token!!, "Hardware unavailable")
        assertFalse(sm.snapshot().authInProgress)
        assertTrue(sm.snapshot().locked)
        assertEquals("Hardware unavailable", sm.snapshot().lockError)
    }

    @Test
    fun `legacy API where system credential activity stops MainActivity recovers on callback or foreground return`() {
        val sm = AppLockStateMachine()
        sm.init(enabled = true, available = true, timeoutMs = 0L)
        sm.processStart(nowMs = 0L)
        val t1 = sm.authStarted(AuthPurpose.UNLOCK).token!!

        // On API < 30, ConfirmDeviceCredentialActivity calls onStop while user types PIN.
        val stop = sm.activityStopping(nowMs = 1_000L, systemPromptMayStopActivity = true)
        assertFalse(stop.shouldCancelPrompt)
        assertTrue(sm.snapshot().authInProgress)

        // Foreground check waits for the legacy callback while it is still active.
        sm.foregroundCheck(nowMs = 2_000L)
        assertTrue(sm.snapshot().authInProgress)

        // User enters PIN and succeeds -> unlocked and background flags cleared.
        sm.authSucceeded(t1)
        assertFalse(sm.snapshot().authInProgress)
        assertFalse(sm.snapshot().locked)
        assertFalse(sm.snapshot().inBackground)

        // Same legacy flow for ACTION cancel -> stays unlocked, does not lock on cancel.
        val t2 = sm.authStarted(AuthPurpose.ACTION).token!!
        sm.activityStopping(nowMs = 5_000L, systemPromptMayStopActivity = true)
        sm.authCancelled(t2)
        assertFalse(sm.snapshot().authInProgress)
        assertFalse(sm.snapshot().locked)
        assertFalse(sm.snapshot().inBackground)
    }

    @Test
    fun `authFailed closes prompt, keeps lock screen, and records error`() {
        val sm = AppLockStateMachine()
        sm.init(enabled = true, available = true, timeoutMs = 0L)
        sm.processStart(nowMs = 0L)
        val token = sm.authStarted(AuthPurpose.UNLOCK).token!!
        sm.authFailed(token, "Authentication failed")
        assertFalse(sm.snapshot().authInProgress)
        assertTrue(sm.snapshot().locked)
        assertEquals("Authentication failed", sm.snapshot().lockError)
        assertFalse(sm.snapshot().shouldShowPrompt)
    }

    @Test
    fun `exactly one auto prompt per return even with repeated foreground checks`() {
        val sm = AppLockStateMachine()
        sm.init(enabled = true, available = true, timeoutMs = 0L)
        sm.processStart(nowMs = 100L)
        sm.foregroundCheck(nowMs = 100L)
        assertTrue(sm.consumeAutoPrompt())
        assertFalse(sm.consumeAutoPrompt())
        sm.foregroundCheck(nowMs = 200L)
        assertFalse(sm.snapshot().shouldShowPrompt)
        assertFalse(sm.consumeAutoPrompt())

        // Leaving and returning resets the allowance to exactly one prompt.
        sm.activityStopping(nowMs = 1_000L)
        sm.foregroundCheck(nowMs = 1_200L)
        assertTrue(sm.consumeAutoPrompt())
        assertFalse(sm.consumeAutoPrompt())
    }

    @Test
    fun `enabledChanged and availabilityChanged behave safely`() {
        val sm = AppLockStateMachine()
        sm.init(enabled = false, available = true, timeoutMs = 0L)
        assertFalse(sm.snapshot().locked)

        // Enabling keeps the current session unlocked.
        sm.enabledChanged(enabled = true, available = true)
        assertFalse(sm.snapshot().locked)
        assertTrue(sm.snapshot().enabled)

        // Going to background and returning now locks.
        sm.activityStopping(nowMs = 1_000L)
        sm.foregroundCheck(nowMs = 1_500L)
        assertTrue(sm.snapshot().locked)

        // Removing device screen lock never traps the user.
        sm.availabilityChanged(available = false)
        assertFalse(sm.snapshot().locked)
        assertFalse(sm.snapshot().shouldShowPrompt)

        // Disabling clears lock and pending prompts.
        sm.availabilityChanged(available = true)
        sm.activityStopping(nowMs = 2_000L)
        sm.foregroundCheck(nowMs = 2_500L)
        assertTrue(sm.snapshot().locked)
        sm.enabledChanged(enabled = false)
        assertFalse(sm.snapshot().locked)
        assertFalse(sm.snapshot().shouldShowPrompt)
    }

    @Test
    fun `rapid background round trip shorter than process lifecycle delay still locks when Immediately`() {
        val sm = AppLockStateMachine()
        sm.init(enabled = true, available = true, timeoutMs = 0L)
        val unlock = sm.authStarted(AuthPurpose.UNLOCK)
        sm.authSucceeded(unlock.token!!)
        assertFalse(sm.snapshot().locked)

        // No processStop fired (round-trip < 700ms).
        sm.activityStopping(nowMs = 1_000L)
        sm.foregroundCheck(nowMs = 1_300L)
        assertTrue(sm.snapshot().locked)
        assertTrue(sm.snapshot().shouldShowPrompt)
    }

    @Test
    fun `processStop does not overwrite earlier activityStopping timestamp for delayed timeout`() {
        val sm = AppLockStateMachine()
        sm.init(enabled = true, available = true, timeoutMs = 60_000L)
        sm.authSucceeded(sm.authStarted(AuthPurpose.UNLOCK).token!!)

        sm.activityStopping(nowMs = 10_000L)
        sm.processStop(nowMs = 10_700L)
        assertEquals(10_000L, sm.snapshot().lastBackgroundAtMs)

        // At 70_000ms (60s after activityStopping, 59.3s after processStop) it MUST lock.
        sm.foregroundCheck(nowMs = 70_000L)
        assertTrue(sm.snapshot().locked)
    }
}

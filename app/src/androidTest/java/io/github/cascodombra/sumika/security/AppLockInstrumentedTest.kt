package io.github.cascodombra.sumika.security

import android.content.Context
import android.view.WindowManager
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Test-only fake [Authenticator] for driving [AppLock] without a real device PIN or biometric. */
private class FakeAuthenticator(
    var available: Boolean = true,
) : Authenticator {
    var authenticateCalls: Int = 0
        private set
    var cancelCalls: Int = 0
        private set
    var lastTitle: String? = null
        private set
    private var activeCallbacks: AuthCallbacks? = null

    override fun canAuthenticate(context: Context): Boolean = available

    override fun authenticate(
        activity: FragmentActivity,
        title: String,
        callbacks: AuthCallbacks,
    ): AuthHandle? {
        if (!available) return null
        authenticateCalls += 1
        lastTitle = title
        activeCallbacks = callbacks
        return AuthHandle {
            cancelCalls += 1
            activeCallbacks = null
        }
    }

    fun succeed() {
        val cb = checkNotNull(activeCallbacks) { "No active auth request to succeed" }
        activeCallbacks = null
        cb.onSucceeded()
    }

    fun cancel() {
        val cb = checkNotNull(activeCallbacks) { "No active auth request to cancel" }
        activeCallbacks = null
        cb.onCancelled()
    }

    fun error(message: String?) {
        val cb = checkNotNull(activeCallbacks) { "No active auth request to error" }
        activeCallbacks = null
        cb.onError(message)
    }

    fun dropWithoutCallback() {
        activeCallbacks = null
    }
}

@RunWith(AndroidJUnit4::class)
class AppLockInstrumentedTest {
    private lateinit var appContext: Context
    private lateinit var fake: FakeAuthenticator
    private var originalSecureScreen = false
    private var originalEnabled = false
    private var originalTimeout = LockTimeout.IMMEDIATELY

    @Before
    fun setUp() {
        appContext = InstrumentationRegistry.getInstrumentation().targetContext
        originalSecureScreen = AppPrefs.secureScreen(appContext)
        originalEnabled = AppPrefs.appLockEnabled(appContext)
        originalTimeout = LockTimeout.fromKey(AppPrefs.appLockTimeout(appContext))

        AppPrefs.setSecureScreen(appContext, false)
        fake = FakeAuthenticator(available = true)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            AppLock.setAuthenticator(fake)
            AppLock.setEnabled(appContext, false)
            AppLock.setTimeout(appContext, LockTimeout.IMMEDIATELY)
        }
    }

    @After
    fun tearDown() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            AppLock.setEnabled(appContext, originalEnabled)
            AppLock.setTimeout(appContext, originalTimeout)
            AppLock.resetAuthenticator()
        }
        AppPrefs.setSecureScreen(appContext, originalSecureScreen)
    }

    private fun enableLockViaAuth(scenario: ActivityScenario<MainActivity>, timeout: LockTimeout) {
        val beforeCalls = fake.authenticateCalls
        var callbackRan = false
        scenario.onActivity { activity ->
            AppLock.authenticate(
                activity = activity,
                title = "Confirm identity",
                onSuccess = {
                    AppLock.setEnabled(activity, true)
                    AppLock.setTimeout(activity, timeout)
                    callbackRan = true
                },
            )
        }
        assertEquals(beforeCalls + 1, fake.authenticateCalls)
        assertTrue(AppLock.isAuthInProgress)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { fake.succeed() }
        assertTrue(callbackRan)
        assertFalse(AppLock.isAuthInProgress)
        assertFalse(AppLock.locked.value)
        assertTrue(AppLock.enabled.value)
    }

    private fun hasFlagSecure(scenario: ActivityScenario<MainActivity>): Boolean {
        var flagged = false
        scenario.onActivity { activity ->
            flagged = (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        }
        return flagged
    }

    @Test
    fun immediatelyTimeoutLocksShowsOnePromptSetsFlagSecureAndUnlocksOnSuccess() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            enableLockViaAuth(scenario, LockTimeout.IMMEDIATELY)
            val callsAfterEnable = fake.authenticateCalls

            scenario.moveToState(Lifecycle.State.CREATED) // triggers onStop
            assertTrue(AppLock.locked.value)

            scenario.moveToState(Lifecycle.State.RESUMED) // triggers onStart + onResume
            assertTrue(AppLock.locked.value)
            assertTrue(hasFlagSecure(scenario))
            assertEquals(callsAfterEnable + 1, fake.authenticateCalls)
            assertTrue(AppLock.isAuthInProgress)

            InstrumentationRegistry.getInstrumentation().runOnMainSync { fake.succeed() }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertFalse(AppLock.locked.value)
            assertFalse(AppLock.isAuthInProgress)
            val deadline = android.os.SystemClock.uptimeMillis() + 2_000L
            while (hasFlagSecure(scenario) && android.os.SystemClock.uptimeMillis() < deadline) {
                Thread.sleep(25L)
            }
            assertFalse(hasFlagSecure(scenario))
        }
    }

    @Test
    fun oneMinuteTimeoutStaysUnlockedOnShortRoundTripThenLocksWhenSwitchedToImmediately() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            enableLockViaAuth(scenario, LockTimeout.ONE_MINUTE)
            val callsAfterEnable = fake.authenticateCalls

            // Sequence (b): short background/return with 1m timeout stays unlocked.
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertFalse(AppLock.locked.value)
            assertEquals(callsAfterEnable, fake.authenticateCalls)

            // Sequence (c): switch to Immediately, background, return -> must lock & prompt once.
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                AppLock.setTimeout(appContext, LockTimeout.IMMEDIATELY)
            }
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertTrue(AppLock.locked.value)
            assertEquals(callsAfterEnable + 1, fake.authenticateCalls)
            assertTrue(AppLock.isAuthInProgress)
        }
    }

    @Test
    fun cancelKeepsLockScreenWithoutLoopingAndNextReturnPromptsAgain() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            enableLockViaAuth(scenario, LockTimeout.IMMEDIATELY)
            val callsAfterEnable = fake.authenticateCalls

            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertEquals(callsAfterEnable + 1, fake.authenticateCalls)

            InstrumentationRegistry.getInstrumentation().runOnMainSync { fake.cancel() }
            assertTrue(AppLock.locked.value)
            assertFalse(AppLock.isAuthInProgress)
            assertEquals(null, AppLock.lockError.value)
            assertEquals(callsAfterEnable + 1, fake.authenticateCalls)

            // Background and return again -> offers one fresh automatic prompt.
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertTrue(AppLock.locked.value)
            assertEquals(callsAfterEnable + 2, fake.authenticateCalls)
        }
    }

    @Test
    fun errorKeepsLockScreenSetsMessageAndAllowsManualRetry() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            enableLockViaAuth(scenario, LockTimeout.IMMEDIATELY)
            val callsAfterEnable = fake.authenticateCalls

            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertEquals(callsAfterEnable + 1, fake.authenticateCalls)

            InstrumentationRegistry.getInstrumentation().runOnMainSync { fake.error("Too many attempts") }
            assertTrue(AppLock.locked.value)
            assertFalse(AppLock.isAuthInProgress)
            assertEquals("Too many attempts", AppLock.lockError.value)

            scenario.onActivity { activity -> AppLock.unlock(activity) }
            assertEquals(callsAfterEnable + 2, fake.authenticateCalls)
            assertEquals(null, AppLock.lockError.value)

            InstrumentationRegistry.getInstrumentation().runOnMainSync { fake.succeed() }
            assertFalse(AppLock.locked.value)
            assertFalse(AppLock.isAuthInProgress)
        }
    }

    @Test
    fun droppedCallbackDoesNotPreventLockingOnNextBackgroundReturn() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            enableLockViaAuth(scenario, LockTimeout.IMMEDIATELY)
            val callsAfterEnable = fake.authenticateCalls

            // Start an action prompt whose callback is silently dropped.
            scenario.onActivity { activity ->
                AppLock.authenticate(activity, "Confirm identity", onSuccess = {})
            }
            assertTrue(AppLock.isAuthInProgress)
            fake.dropWithoutCallback()

            // Going to background and returning must cancel the stale prompt, lock, and re-prompt.
            scenario.moveToState(Lifecycle.State.CREATED)
            assertFalse(AppLock.isAuthInProgress)
            assertTrue(AppLock.locked.value)
            assertTrue(fake.cancelCalls >= 1)

            scenario.moveToState(Lifecycle.State.RESUMED)
            assertTrue(AppLock.locked.value)
            assertEquals(callsAfterEnable + 2, fake.authenticateCalls)
            assertTrue(AppLock.isAuthInProgress)
        }
    }
}

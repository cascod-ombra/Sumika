package io.github.cascodombra.sumika.security

import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockTest {
    @Test
    fun disabledNeverLocks() {
        assertFalse(shouldLockOnForeground(enabled = false, lastBackgroundAtMs = null, nowMs = 1_000L, timeoutMs = 0L))
        assertFalse(shouldLockOnForeground(enabled = false, lastBackgroundAtMs = 100L, nowMs = 999_999L, timeoutMs = 60_000L))
    }

    @Test
    fun coldStartLocksWhenEnabled() {
        assertTrue(shouldLockOnForeground(enabled = true, lastBackgroundAtMs = null, nowMs = 5_000L, timeoutMs = 3_600_000L))
        assertTrue(shouldLockOnForeground(enabled = true, lastBackgroundAtMs = null, nowMs = 0L, timeoutMs = 0L))
    }

    @Test
    fun immediateTimeoutAlwaysLocksWhenEnabled() {
        assertTrue(shouldLockOnForeground(enabled = true, lastBackgroundAtMs = 1_000L, nowMs = 1_000L, timeoutMs = 0L))
        assertTrue(shouldLockOnForeground(enabled = true, lastBackgroundAtMs = 1_000L, nowMs = 1_001L, timeoutMs = 0L))
        assertTrue(shouldLockOnForeground(enabled = true, lastBackgroundAtMs = 1_000L, nowMs = 1_000L, timeoutMs = -10L))
    }

    @Test
    fun elapsedBoundariesForEveryTimeout() {
        val base = 10_000L
        LockTimeout.entries.filter { it.millis > 0L }.forEach { timeout ->
            assertFalse(
                "should stay unlocked just before ${timeout.key}",
                shouldLockOnForeground(enabled = true, lastBackgroundAtMs = base, nowMs = base + timeout.millis - 1L, timeoutMs = timeout.millis),
            )
            assertTrue(
                "should lock at exact ${timeout.key}",
                shouldLockOnForeground(enabled = true, lastBackgroundAtMs = base, nowMs = base + timeout.millis, timeoutMs = timeout.millis),
            )
            assertTrue(
                "should lock after ${timeout.key}",
                shouldLockOnForeground(enabled = true, lastBackgroundAtMs = base, nowMs = base + timeout.millis + 500L, timeoutMs = timeout.millis),
            )
        }
    }

    @Test
    fun clockGoingBackwardsLocksSafely() {
        assertTrue(shouldLockOnForeground(enabled = true, lastBackgroundAtMs = 50_000L, nowMs = 49_999L, timeoutMs = 60_000L))
    }

    @Test
    fun timeoutFromKeyDefaultsToImmediately() {
        assertEquals(LockTimeout.IMMEDIATELY, LockTimeout.fromKey(null))
        assertEquals(LockTimeout.IMMEDIATELY, LockTimeout.fromKey("unknown"))
        assertEquals(LockTimeout.IMMEDIATELY, LockTimeout.fromKey("immediately"))
        assertEquals(LockTimeout.ONE_MINUTE, LockTimeout.fromKey("1m"))
        assertEquals(LockTimeout.FIVE_MINUTES, LockTimeout.fromKey("5m"))
        assertEquals(LockTimeout.FIFTEEN_MINUTES, LockTimeout.fromKey("15m"))
        assertEquals(LockTimeout.ONE_HOUR, LockTimeout.fromKey("1h"))
    }

    @Test
    fun resolvesAllowedAuthenticators() {
        assertEquals(BIOMETRIC_WEAK or DEVICE_CREDENTIAL, resolveAllowedAuthenticators(biometricAvailable = true, deviceCredentialAvailable = true))
        assertEquals(BIOMETRIC_WEAK, resolveAllowedAuthenticators(biometricAvailable = true, deviceCredentialAvailable = false))
        assertEquals(DEVICE_CREDENTIAL, resolveAllowedAuthenticators(biometricAvailable = false, deviceCredentialAvailable = true))
        assertNull(resolveAllowedAuthenticators(biometricAvailable = false, deviceCredentialAvailable = false))
    }
}

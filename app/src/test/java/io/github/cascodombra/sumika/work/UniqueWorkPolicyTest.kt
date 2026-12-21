package io.github.cascodombra.sumika.work

import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UniqueWorkPolicyTest {
    @Test
    fun nothingOrOnlyFinishedEnqueuesFresh() {
        assertEquals(ExistingWorkPolicy.REPLACE, uniqueWorkPolicy(emptyList(), false))
        assertEquals(ExistingWorkPolicy.REPLACE, uniqueWorkPolicy(listOf(State.SUCCEEDED, State.CANCELLED, State.FAILED), false))
    }

    @Test
    fun waitingJobIsReplacedSoItTakesTheCurrentSettings() {
        // The bug on the phone: a job queued with "unmetered only" waited forever even after the
        // setting changed, because KEEP left the old constraints in place.
        assertEquals(ExistingWorkPolicy.REPLACE, uniqueWorkPolicy(listOf(State.ENQUEUED), false))
        assertEquals(ExistingWorkPolicy.REPLACE, uniqueWorkPolicy(listOf(State.ENQUEUED, State.BLOCKED), false))
    }

    @Test
    fun runningJobGetsOneFollower() {
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, uniqueWorkPolicy(listOf(State.RUNNING), false))
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, uniqueWorkPolicy(listOf(State.SUCCEEDED, State.RUNNING), false))
        assertNull(uniqueWorkPolicy(listOf(State.RUNNING, State.BLOCKED), false))
        assertNull(uniqueWorkPolicy(listOf(State.RUNNING, State.ENQUEUED), false))
    }

    @Test
    fun restartRunningReplaces() {
        assertEquals(ExistingWorkPolicy.REPLACE, uniqueWorkPolicy(listOf(State.RUNNING), true))
        assertEquals(ExistingWorkPolicy.REPLACE, uniqueWorkPolicy(listOf(State.RUNNING, State.BLOCKED), true))
    }
}

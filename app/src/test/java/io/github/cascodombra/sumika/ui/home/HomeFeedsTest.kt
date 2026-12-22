package io.github.cascodombra.sumika.ui.home

import io.github.cascodombra.sumika.data.Incognito
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class HomeFeedsTest {
    @Test
    fun sameOwnerSharesTheFlowAndANewOwnerGetsANewOne() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ownerA = Any()
        val a1 = HomeFeeds.get(scope, "t.share", ownerA) { MutableStateFlow(1) }
        val a2 = HomeFeeds.get(scope, "t.share", ownerA) { MutableStateFlow(2) }
        val b = HomeFeeds.get(scope, "t.share", Any()) { MutableStateFlow(3) }
        assertSame(a1, a2)
        assertNotSame(a1, b)
        scope.cancel()
    }

    @Test
    fun valueIsReadyOnReturnAndDroppedAfterTheKeepTime() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val source = MutableStateFlow(listOf("one"))
        val feed = HomeFeeds.get(scope, "t.keep", Any(), keepMs = 300) { source }
        assertNull(feed.value) // nothing collected yet
        val visit = scope.launch { feed.collect {} }
        assertEquals(listOf("one"), withTimeout(2_000) { feed.filterNotNull().first() })
        visit.cancel() // Home closed
        source.value = listOf("one", "two") // changed while away: still observed during the keep time
        delay(100)
        assertEquals(listOf("one", "two"), feed.value) // back within the keep time: current value at once
        delay(700)
        assertNull(feed.value) // after the keep time: dropped, never stale
        scope.cancel()
    }

    @Test
    fun theRealListWaitsDuringIncognitoWithoutReadingAnything() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = MutableStateFlow<Incognito.Session?>(null)
        var readings = 0
        // Like the library: its history follows the session by itself.
        val library = { session.onStart { readings++ }.map { if (it == null) "real" else "private ${it.id}" } }
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        scope.launch { during(null, session, library).collect { seen += it } }
        delay(100)
        for (id in 1..20) { session.value = Incognito.Session(id); delay(5); session.value = null; delay(5) }
        session.value = Incognito.Session(99)
        delay(100)
        val before = readings
        delay(100)
        assertEquals(before, readings)
        assertEquals(setOf("real"), seen.toSet())
        val private = scope.async { during(99, session, library).first() }
        assertEquals("private 99", withTimeout(2_000) { private.await() })
        scope.cancel()
    }
}

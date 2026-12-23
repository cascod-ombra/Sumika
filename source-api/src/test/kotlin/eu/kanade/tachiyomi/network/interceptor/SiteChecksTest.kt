package eu.kanade.tachiyomi.network.interceptor

import eu.kanade.tachiyomi.network.SiteCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class SiteChecksTest {
    @Volatile private var cookie: String? = null
    private var now = 0L
    private val solved = AtomicInteger()
    private val checks = SiteChecks(failedForMs = 60_000L, clock = { now })

    private fun pass(site: String = "a", page: String = "/", sent: String? = null, canceled: () -> Boolean = { false }, solve: (String?) -> Boolean) =
        checks.pass(site, page, sent, { cookie }, canceled) { solved.incrementAndGet(); solve(it) }

    @Test fun manyRequestsAtOnceShareOneCheck() {
        val pool = Executors.newFixedThreadPool(12)
        try {
            val all = List(12) { pool.submit(Callable { pass { Thread.sleep(100); cookie = "ok"; true } }) }
            assertTrue(all.all { it.get(10, TimeUnit.SECONDS) })
            assertEquals(1, solved.get())
        } finally { pool.shutdownNow() }
    }

    @Test fun aSiteDoesNotHoldUpAnother() {
        val pool = Executors.newSingleThreadExecutor()
        val go = AtomicBoolean(false)
        try {
            val slow = pool.submit(Callable { pass("slow") { while (!go.get()) Thread.sleep(5); true } })
            while (solved.get() == 0) Thread.sleep(5)
            assertTrue(pass("quick") { true })
            go.set(true)
            assertTrue(slow.get(5, TimeUnit.SECONDS))
        } finally { pool.shutdownNow() }
    }

    @Test fun aFailedCheckIsNotRepeatedForAWhile() {
        assertFalse(pass { false })
        now = 59_000
        assertFalse(pass { true })
        assertEquals(1, solved.get())
        now = 61_000
        assertTrue(pass { true })
        assertEquals(2, solved.get())
    }

    @Test fun onePageThatCannotPassDoesNotBlockTheSiteButTwoDo() {
        assertFalse(pass(page = "/api") { false })
        assertTrue(pass(page = "/list") { true })
        assertFalse(pass(page = "/a") { false })
        assertFalse(pass(page = "/b") { false })
        assertFalse(pass(page = "/c") { error("not needed") })
        now = 61_000
        assertTrue(pass(page = "/c") { true })
    }

    @Test fun passingItByHandWorksAtOnce() {
        assertFalse(pass { false })
        cookie = "by hand"
        assertTrue("the refused request had no cookie", pass(sent = null) { error("not needed") })
        cookie = "expired later"
        assertTrue("refused with that very cookie: check again", pass(sent = "expired later") { true })
    }

    @Test fun aCancelledRequestLeavesAndIsNotAFailure() {
        val canceled = AtomicBoolean(false)
        assertFalse(pass(canceled = canceled::get) { canceled.set(true); false })
        assertTrue("the next one may check at once", pass { true })
        try { pass(canceled = { true }) { true }; fail() } catch (_: IOException) {}
    }

    @Test fun waitingEndsWhenTheRequestIsCancelled() {
        val pool = Executors.newFixedThreadPool(2)
        val go = AtomicBoolean(false); val canceled = AtomicBoolean(false)
        try {
            val first = pool.submit(Callable { pass { while (!go.get()) Thread.sleep(5); true } })
            while (solved.get() == 0) Thread.sleep(5)
            val second = pool.submit(Callable { runCatching { pass(canceled = canceled::get) { true } }.exceptionOrNull() })
            canceled.set(true)
            assertTrue(second.get(3, TimeUnit.SECONDS) is IOException)
            go.set(true)
            assertTrue(first.get(3, TimeUnit.SECONDS))
        } finally { pool.shutdownNow() }
    }

    @Test fun afterTheUserHasPassedTheSiteIsTriedAgainAtOnce() {
        assertFalse(pass(page = "/a") { false })
        assertFalse(pass(page = "/b") { false })
        assertFalse(pass(page = "/c") { true })
        checks.forgive("a")
        assertTrue(pass(page = "/c") { true })
    }

    @Test fun onlyTheKindThatWaitsForATapIsShownAtOnce() {
        assertTrue(asksForTap("window._cf_chl_opt = {cvId: '3', cType: 'interactive', cRay: 'x'}"))
        assertTrue(asksForTap("cType:\"interactive\""))
        assertFalse(asksForTap("window._cf_chl_opt = {cType: 'managed'}"))
        assertFalse(asksForTap("an interactive page"))
    }

    @Test fun aCheckIsFoundAgainFromTheTextOfItsError() {
        val asked = SiteCheck.ask(SiteCheck("one.example", "https://one.example/list?page=2"))
        assertEquals("https://one.example/list?page=2", SiteCheck.find("java.io.IOException: " + asked.message)?.url)
        assertEquals("https://two.example/", SiteCheck.find(SiteCheck.message("two.example"))?.url)
        assertEquals(null, SiteCheck.find("HTTP error 403"))
        assertEquals(null, SiteCheck.find(null))
    }
}

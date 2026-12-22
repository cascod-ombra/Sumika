package io.github.cascodombra.sumika.reader

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import io.github.cascodombra.sumika.download.validateImageFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PageLoaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val opened: MutableList<Int> = Collections.synchronizedList(ArrayList())

    @After fun close() = scope.cancel()

    private inner class Fake(val open: (Int) -> InputStream) : PageStreamSource, Source by proxy() {
        override fun openPage(page: Page): InputStream { opened += page.index; return open(page.index) }
    }

    private fun loader(count: Int, stored: Boolean = false, delays: (Int, String?) -> Long = { _, _ -> 20L }, open: (Int) -> InputStream) =
        PageLoader(Fake(open), List(count) { Page(it) }, tmp.root, scope, stored = stored, validate = { validateImageFile(it) }, retryDelayMs = delays)

    private suspend fun PageLoader.settled(index: Int): PageState? = withTimeoutOrNull(5_000) {
        while (true) {
            val s = state(index).value
            if (s is PageState.Ready || s is PageState.Error) return@withTimeoutOrNull s
            delay(5)
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    @Test fun `a web page instead of an image is an error, not a page`() = runBlocking<Unit> {
        val l = loader(1) { "<html>busy</html>".byteInputStream() }
        l.focus(0)
        assertTrue(l.settled(0) is PageState.Error)
        assertEquals(PageLoader.MAX_ATTEMPTS, opened.size)
        assertEquals("no leftovers", emptyList<String>(), tmp.root.list()!!.toList())
    }

    @Test fun `a web page followed by the image ends well`() = runBlocking<Unit> {
        val n = AtomicInteger()
        val l = loader(1) { if (n.getAndIncrement() == 0) "<html>busy</html>".byteInputStream() else PNG.inputStream() }
        l.focus(0)
        assertArrayEquals(PNG, (l.settled(0) as PageState.Ready).file.readBytes())
    }

    @Test fun `a bad file left in the cache is fetched again`() = runBlocking<Unit> {
        File(tmp.root, "0").writeText("<html>old error</html>")
        val l = loader(1) { PNG.inputStream() }
        l.focus(0)
        assertArrayEquals(PNG, (l.settled(0) as PageState.Ready).file.readBytes())
    }

    @Test fun `a good file in the cache is not fetched`() = runBlocking<Unit> {
        File(tmp.root, "0").writeBytes(PNG)
        val l = loader(1) { error("not needed") }
        l.focus(0)
        assertTrue(l.settled(0) is PageState.Ready)
        assertEquals(0, opened.size)
    }

    @Test fun `a passing failure is tried again without asking`() = runBlocking<Unit> {
        val n = AtomicInteger()
        val l = loader(1) { if (n.getAndIncrement() < 2) throw IOException("timeout") else PNG.inputStream() }
        l.focus(0)
        assertTrue(l.settled(0) is PageState.Ready)
        assertEquals(3, n.get())
    }

    @Test fun `a lasting failure is not tried again`() = runBlocking<Unit> {
        val l = loader(1) { throw IllegalStateException("gone") }
        l.focus(0)
        assertEquals(PageState.Error("gone"), l.settled(0))
        assertEquals(1, opened.size)
    }

    @Test fun `a page that keeps failing does not hold up the others`() = runBlocking<Unit> {
        val l = loader(5, delays = { _, _ -> 10_000L }) { if (it < 3) throw IOException("timeout") else PNG.inputStream() }
        l.focus(0)
        assertTrue(l.settled(3) is PageState.Ready)
        assertTrue(l.settled(4) is PageState.Ready)
    }

    @Test fun `a server asking for a long wait gives an error to act on`() = runBlocking<Unit> {
        val l = loader(1, delays = { _, _ -> 60_000L }) { throw IOException("429") }
        l.focus(0)
        assertTrue(l.settled(0) is PageState.Error)
        assertEquals(1, opened.size)
    }

    @Test fun `retry brings back the pages around that failed with it`() = runBlocking<Unit> {
        var online = false
        val l = loader(3) { if (online) PNG.inputStream() else throw IOException("offline") }
        l.focus(0)
        for (i in 0..2) assertTrue(l.settled(i) is PageState.Error)
        online = true
        l.retry(1)
        for (i in 0..2) assertTrue("page $i", l.settled(i) is PageState.Ready)
    }

    @Test fun `coming back to a page that failed tries it again`() = runBlocking<Unit> {
        var online = false
        val l = loader(40) { if (online || it > 10) PNG.inputStream() else throw IOException("offline") }
        l.focus(0)
        assertTrue(l.settled(0) is PageState.Error)
        l.focus(30); l.settled(30)
        online = true
        l.focus(0)
        assertTrue(l.settled(0) is PageState.Ready)
    }

    @Test fun `jumping ahead goes straight to the new page`() = runBlocking<Unit> {
        val gate = CountDownLatch(1)
        // The pages of the start are stuck; the reader jumps to page 80.
        val l = loader(100) { if (it < 10) gate.await(5, TimeUnit.SECONDS); PNG.inputStream() }
        l.focus(0)
        while (opened.size < PageLoader.PARALLEL) delay(5)
        for (p in 8..80 step 8) l.focus(p)
        assertTrue(l.settled(80) is PageState.Ready)
        gate.countDown()
        for (i in 81..84) l.settled(i)
        l.settled(79)
        delay(200)
        assertEquals(PageState.Queued, l.state(0).value)
        // Only the last stop is loaded in full; at the stops in between at most the few already started.
        assertTrue("${opened.size} pages opened", opened.size <= PageLoader.PARALLEL * 11 + 6)
        assertEquals("no leftovers", emptyList<String>(), tmp.root.list()!!.filter { it.endsWith(".part") })
    }

    @Test fun `never more than three at once in normal reading, and all pages arrive`() = runBlocking<Unit> {
        val now = AtomicInteger(); val most = AtomicInteger()
        val l = loader(40) { most.accumulateAndGet(now.incrementAndGet(), ::maxOf); Thread.sleep(3); now.decrementAndGet(); PNG.inputStream() }
        for (p in 0 until 40) { l.focus(p); assertTrue("page $p", l.settled(p) is PageState.Ready) }
        assertTrue("$most at once", most.get() <= PageLoader.PARALLEL)
        assertEquals(40, opened.size)
    }

    @Test fun `a finished download is only read`() = runBlocking<Unit> {
        val damaged = File(tmp.root, "1").apply { writeText("<html>") }
        File(tmp.root, "0").writeBytes(PNG)
        val l = loader(2, stored = true) { PNG.inputStream() }
        l.focus(0)
        assertTrue(l.settled(0) is PageState.Ready)
        assertTrue(l.settled(1) is PageState.Error)
        assertEquals(0, opened.size)
        assertEquals("<html>", damaged.readText())
    }

    @Test fun `on mobile data fewer pages are fetched ahead`() = runBlocking<Unit> {
        val l = loader(20) { PNG.inputStream() }
        l.ahead = PageLoader.AHEAD_METERED
        l.focus(5)
        for (i in 4..7) assertTrue(l.settled(i) is PageState.Ready)
        delay(100)
        assertEquals(setOf(4, 5, 6, 7), opened.toSet())
    }

    @Test fun `hammering focus and retry never loses a page`() = runBlocking<Unit> {
        val n = AtomicInteger()
        val l = loader(60, delays = { _, _ -> 1L }) { if (n.incrementAndGet() % 4 == 0) throw IOException("hiccup"); Thread.sleep(1); PNG.inputStream() }
        val random = java.util.Random(7)
        repeat(2_000) { if (it % 5 == 0) l.retry(random.nextInt(60)) else l.focus(random.nextInt(60)); if (it % 20 == 0) delay(1) }
        for (p in 0 until 60) { l.focus(p); val s = l.settled(p); if (s is PageState.Error) { l.retry(p); l.settled(p) } }
        for (p in 0 until 60) assertArrayEquals(PNG, (l.state(p).value as PageState.Ready).file.readBytes())
        delay(100)
        assertEquals(emptyList<String>(), tmp.root.list()!!.filter { it.endsWith(".part") })
    }

    private companion object {
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(100)
        fun proxy(): Source = Proxy.newProxyInstance(Source::class.java.classLoader, arrayOf(Source::class.java)) { _, m, _ -> error(m.name) } as Source
    }
}

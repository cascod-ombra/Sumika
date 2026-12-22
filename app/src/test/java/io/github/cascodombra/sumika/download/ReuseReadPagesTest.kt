package io.github.cascodombra.sumika.download

import eu.kanade.tachiyomi.source.model.Page
import io.github.cascodombra.sumika.chromeMajor
import io.github.cascodombra.sumika.reader.PageLoader
import java.io.File
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReuseReadPagesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun copiesOnlyFreshMissingPagesOfTheChapter() {
        val now = 1_000_000_000_000L
        val from = tmp.newFolder("reader")
        val to = tmp.newFolder("chapter")
        fun read(name: String, text: String, at: Long = now - 1000) = File(from, name).apply { writeText(text); setLastModified(at) }
        read("0", "read"); read("1", "read"); read("2", ""); read("3", "old", now - 25 * 3_600_000L); read("4.9.part", "half"); read("7", "beyond")
        read(PageLoader.LIST, "v1", now - 48 * 3_600_000L)
        File(to, "1").writeText("downloaded")
        reuseReadPages(from, to, "v2", 5, now)
        assertEquals("another version of the chapter", setOf("1"), to.list()!!.toSet())
        reuseReadPages(from, to, "v1", 5, now)
        assertEquals(setOf("0", "1"), to.list()!!.toSet())
        assertEquals("read", File(to, "0").readText())
        assertEquals("downloaded", File(to, "1").readText())
        assertEquals("the reader keeps its own", "read", File(from, "0").readText())
    }

    @Test fun aChapterNeverOpenedIsFine() {
        val to = tmp.newFolder("chapter")
        reuseReadPages(File(tmp.root, "missing"), to, "v1", 3)
        assertFalse(to.list()!!.isNotEmpty())
    }

    @Test fun pagesSavedBeforeTheChapterChangedAreNotUsed() {
        val now = 1_000_000_000_000L
        val from = tmp.newFolder("reader"); val to = tmp.newFolder("chapter")
        File(from, "0").apply { writeText("old version"); setLastModified(now - 5000) }
        File(from, "1").apply { writeText("new version"); setLastModified(now - 1000) }
        File(from, PageLoader.LIST).apply { writeText("v2"); setLastModified(now - 3000) }
        reuseReadPages(from, to, "v2", 2, now)
        assertEquals(listOf("1"), to.list()!!.toList())
    }

    @Test fun signatureFollowsTheListNotTheTokens() {
        fun of(vararg urls: String) = PageLoader.signature(urls.mapIndexed { i, u -> Page(i, "", u) })
        assertEquals(of("a/1.jpg?t=1", "a/2.jpg"), of("a/1.jpg?t=2", "a/2.jpg"))
        assertNotEquals(of("a/1.jpg", "a/2.jpg"), of("a/2.jpg", "a/1.jpg"))
        assertNotEquals(of("a/1.jpg"), of("a/1.jpg", "a/2.jpg"))
        val resolved = PageLoader.signature(listOf(Page(0, "page/1", "img")))
        assertEquals("the image link is found later", PageLoader.signature(listOf(Page(0, "page/1", null))), resolved)
    }

    @Test fun anExtensionsOwnTimeoutIsAnErrorAndARealStopIsNot() = runBlocking<Unit> {
        try { timeoutsAsErrors { withTimeout(10) { delay(5_000) } }; fail() } catch (_: java.io.IOException) {}
        var seen: Throwable? = null
        val job = launch { try { timeoutsAsErrors { delay(5_000) } } catch (e: Throwable) { seen = e; throw e } }
        delay(50); job.cancelAndJoin()
        assertTrue(seen is kotlinx.coroutines.CancellationException)
    }

    @Test fun chromeVersionComesFromAPlausibleWebViewOnly() {
        assertEquals(143, chromeMajor("143.0.7499.34"))
        for (odd in listOf(null, "", "14.0.0.331", "83.0.4103.106", "beta")) assertEquals(131, chromeMajor(odd))
    }
}

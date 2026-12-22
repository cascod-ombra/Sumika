package io.github.cascodombra.sumika.download

import io.github.cascodombra.sumika.chromeMajor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ReuseReadPagesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun copiesOnlyFreshMissingPagesOfTheChapter() {
        val now = 1_000_000_000_000L
        val from = tmp.newFolder("reader")
        val to = tmp.newFolder("chapter")
        fun read(name: String, text: String, at: Long = now - 1000) = File(from, name).apply { writeText(text); setLastModified(at) }
        read("0", "read"); read("1", "read"); read("2", ""); read("3", "old", now - 25 * 3_600_000L); read("4.9.part", "half"); read("7", "beyond")
        File(to, "1").writeText("downloaded")
        reuseReadPages(from, to, 5, now)
        assertEquals(setOf("0", "1"), to.list()!!.toSet())
        assertEquals("read", File(to, "0").readText())
        assertEquals("downloaded", File(to, "1").readText())
        assertEquals("the reader keeps its own", "read", File(from, "0").readText())
    }

    @Test fun aChapterNeverOpenedIsFine() {
        val to = tmp.newFolder("chapter")
        reuseReadPages(File(tmp.root, "missing"), to, 3)
        assertFalse(to.list()!!.isNotEmpty())
    }

    @Test fun chromeVersionComesFromAPlausibleWebViewOnly() {
        assertEquals(143, chromeMajor("143.0.7499.34"))
        for (odd in listOf(null, "", "14.0.0.331", "83.0.4103.106", "beta")) assertEquals(131, chromeMajor(odd))
    }
}

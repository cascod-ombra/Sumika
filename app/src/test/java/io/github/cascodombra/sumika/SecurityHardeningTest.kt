package io.github.cascodombra.sumika

import io.github.cascodombra.sumika.backup.BackupTooLargeException
import io.github.cascodombra.sumika.backup.Backups
import io.github.cascodombra.sumika.data.hiddenOnlySeries
import io.github.cascodombra.sumika.extension.repo.StoreClient
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream

/** Hostile inputs found by the security review: each must fail cleanly instead of hurting the user. */
class SecurityHardeningTest {

    /** A small gzip file that unpacks to [size] zero bytes. */
    private fun gzipBomb(size: Long): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gz ->
            val zeros = ByteArray(1024 * 1024)
            var left = size
            while (left > 0) {
                val n = minOf(left, zeros.size.toLong()).toInt()
                gz.write(zeros, 0, n)
                left -= n
            }
        }
        return out.toByteArray()
    }

    /** A client that answers every request with [body], without touching the network. */
    private fun clientServing(body: ByteArray) = OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody()).build()
    }.build()

    @Test
    fun backupThatUnpacksBeyondTheLimitIsRefused() {
        val bomb = gzipBomb(Backups.MAX_BACKUP_BYTES + 1024 * 1024)
        assertTrue("the bomb itself must be small", bomb.size < 1024 * 1024)
        try {
            Backups.read(ByteArrayInputStream(bomb))
            fail("a gzip bomb must not be read")
        } catch (_: BackupTooLargeException) {
        }
    }

    @Test
    fun readAtMostKeepsSmallInputWhole() {
        val data = ByteArray(200_000) { (it % 251).toByte() }
        val read = with(Backups) { ByteArrayInputStream(data).readAtMost(200_000) }
        assertArrayEquals(data, read)
        try {
            with(Backups) { ByteArrayInputStream(data).readAtMost(199_999) }
            fail("one byte over the limit must be refused")
        } catch (_: BackupTooLargeException) {
        }
    }

    @Test
    fun protectionSettingsNeverTravelInBackups() {
        for (key in listOf("app_lock_enabled", "app_lock_timeout", "secure_screen", "incognito", "local_folder")) {
            assertTrue(key, Backups.isExcludedSetting(key))
        }
        for (key in listOf("theme", "reader_mode", "skip_completed")) {
            assertFalse(key, Backups.isExcludedSetting(key))
        }
    }

    @Test
    fun repositoryDownloadBeyondTheLimitIsRefused() {
        val client = StoreClient { clientServing(gzipBomb(StoreClient.MAX_APK_BYTES + 1024 * 1024)) }
        try {
            client.download("https://example.invalid/ext.apk")
            fail("an oversized download must be refused")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("too large"))
        }
    }

    @Test
    fun repositoryIndexBeyondTheLimitIsRefused() {
        val client = StoreClient { clientServing(gzipBomb(StoreClient.MAX_INDEX_BYTES + 1024 * 1024)) }
        try {
            client.fetchStore("https://example.invalid/index.min.json")
            fail("an oversized index must be refused")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("too large"))
        }
    }

    @Test
    fun normalDownloadsStillWorkPlainAndGzipped() {
        val apk = ByteArray(300_000) { (it % 7).toByte() }
        assertArrayEquals(apk, StoreClient { clientServing(apk) }.download("https://example.invalid/a.apk"))
        val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(apk) } }.toByteArray()
        assertArrayEquals(apk, StoreClient { clientServing(gz) }.download("https://example.invalid/a.apk"))
    }

    @Test
    fun legacyRepositoryWithoutARealSigningKeyIsRefused() {
        val repo = """{"meta":{"name":"Bad","signingKeyFingerprint":"not-a-key"}}""".toByteArray()
        try {
            StoreClient { clientServing(repo) }.fetchStore("https://example.invalid/repo.json")
            fail("a repository without a valid key must be refused")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("signing key"))
        }
        val good = """{"meta":{"name":"Good","signingKeyFingerprint":"${"AB".repeat(32)}"}}""".toByteArray()
        assertEquals("ab".repeat(32), StoreClient { clientServing(good) }.fetchStore("https://example.invalid/repo.json").signingKey)
    }

    @Test
    fun packageNamesCannotEscapeTheFolder() {
        assertTrue(StoreClient.isValidPackageName("eu.kanade.tachiyomi.extension.en.example"))
        assertTrue(StoreClient.isValidPackageName("eu.kanade.tachiyomi.animeextension.it_x.a1"))
        for (bad in listOf("../../files/x", "a/b.c", "single", "a..b", ".a.b", "a.b.", "a.b\u0000", "a.b/../c", "")) {
            assertFalse(bad, StoreClient.isValidPackageName(bad))
        }
    }

    @Test
    fun hiddenOnlySeriesSkipsSeriesAlsoInAVisibleCategory() {
        // series 1: hidden only; series 2: hidden + visible; series 3: visible only
        val links = listOf(1L to 10L, 2L to 10L, 2L to 20L, 3L to 20L)
        assertEquals(setOf(1L), hiddenOnlySeries(links, setOf(10L), { it.first }, { it.second }))
        assertEquals(emptySet<Long>(), hiddenOnlySeries(links, emptySet(), { it.first }, { it.second }))
    }

    @Test
    fun `a moved series keeps its categories and stays hidden`() {
        fun carried(from: List<Long>, to: List<Long>) = io.github.cascodombra.sumika.data.carriedCategories(from, to, setOf(9L, 8L))
        assertEquals(listOf(1L), carried(listOf(1), emptyList()))
        assertEquals(listOf(2L, 1L), carried(listOf(1, 2), listOf(2)))
        assertEquals(listOf(9L), carried(listOf(9), emptyList()))
        assertEquals(listOf(9L), carried(listOf(9), listOf(1)))
        assertEquals(listOf(9L), carried(listOf(1), listOf(9)))
        assertEquals(listOf(9L), carried(emptyList(), listOf(9)))
        assertEquals(listOf(8L, 9L), carried(listOf(9, 1), listOf(8)))
        // In a visible category too: it was not hidden before either.
        assertEquals(listOf(9L, 1L), carried(listOf(9, 1), emptyList()))
        assertEquals(emptyList<Long>(), carried(emptyList(), emptyList()))
    }
}

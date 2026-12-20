package io.github.cascodombra.sumika.download

import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class DownloadPolicyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseRetryAfterSupportsSecondsAndHttpDates() {
        val nowMs = Instant.parse("2026-12-20T12:00:00Z").toEpochMilli()
        assertEquals(0L, parseRetryAfterMs("0", nowMs))
        assertEquals(5_000L, parseRetryAfterMs(" 5 ", nowMs))
        assertNull(parseRetryAfterMs("-3", nowMs))
        assertNull(parseRetryAfterMs("", nowMs))
        assertNull(parseRetryAfterMs(null, nowMs))
        assertNull(parseRetryAfterMs("not-a-date", nowMs))
        assertEquals(MAX_RETRY_AFTER_MS, parseRetryAfterMs("999999999999999999", nowMs))

        val futureHeader = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs + 12_000L), ZoneOffset.UTC)
            .format(DateTimeFormatter.RFC_1123_DATE_TIME)
        assertEquals(12_000L, parseRetryAfterMs(futureHeader, nowMs))

        val pastHeader = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs - 5_000L), ZoneOffset.UTC)
            .format(DateTimeFormatter.RFC_1123_DATE_TIME)
        assertEquals(0L, parseRetryAfterMs(pastHeader, nowMs))
    }

    @Test
    fun computeRetryDelayAppliesBackoffJitterAndCapsRetryAfter() {
        assertEquals(1_000L, computeRetryDelayMs(attempt = 0, jitterRandom = 0.5))
        assertEquals(2_000L, computeRetryDelayMs(attempt = 1, jitterRandom = 0.5))
        assertEquals(4_000L, computeRetryDelayMs(attempt = 2, jitterRandom = 0.5))
        assertEquals(750L, computeRetryDelayMs(attempt = 0, jitterRandom = 0.0))
        assertEquals(1_250L, computeRetryDelayMs(attempt = 0, jitterRandom = 1.0))
        assertEquals(MAX_RETRY_DELAY_MS, computeRetryDelayMs(attempt = 10, jitterRandom = 0.5))

        // Retry-After overrides backoff (not jittered) and is capped at MAX_RETRY_AFTER_MS.
        assertEquals(7_000L, computeRetryDelayMs(attempt = 0, retryAfterHeader = "7", jitterRandom = 0.0))
        assertEquals(MAX_RETRY_AFTER_MS, computeRetryDelayMs(attempt = 0, retryAfterHeader = "300", jitterRandom = 1.0))
    }

    @Test
    fun isRetryableClassifiesNetworkAndHttpErrors() {
        assertTrue(isRetryablePageError(IOException("reset")))
        assertTrue(isRetryablePageError(SocketTimeoutException("timeout")))
        assertTrue(isRetryablePageError(UnknownHostException("dns")))
        assertTrue(isRetryablePageError(InvalidImageException("empty image")))
        assertTrue(isRetryablePageError(HttpException(408)))
        assertTrue(isRetryablePageError(HttpException(429, "2")))
        assertTrue(isRetryablePageError(HttpException(500)))
        assertTrue(isRetryablePageError(HttpException(503)))

        assertFalse(isRetryablePageError(HttpException(400)))
        assertFalse(isRetryablePageError(HttpException(401)))
        assertFalse(isRetryablePageError(HttpException(403)))
        assertFalse(isRetryablePageError(HttpException(404)))
        assertFalse(isRetryablePageError(HttpException(410)))
        assertFalse(isRetryablePageError(CancellationException("cancel")))
        assertFalse(isRetryablePageError(InterruptedException("stop")))
        assertFalse(isRetryablePageError(IOException("wrapped", CancellationException("cancel"))))
    }

    @Test
    fun isExpiredUrlCodeMatches403_404_410Only() {
        assertTrue(isExpiredUrlCode(403))
        assertTrue(isExpiredUrlCode(404))
        assertTrue(isExpiredUrlCode(410))
        assertFalse(isExpiredUrlCode(401))
        assertFalse(isExpiredUrlCode(429))
        assertFalse(isExpiredUrlCode(503))
    }

    @Test
    fun formatPageErrorProducesShortEnglishMessagesWithPageNumber() {
        assertEquals("Page 12: server error 503", formatPageError(11, HttpException(503)))
        assertEquals("Page 1: too many requests (429)", formatPageError(0, HttpException(429)))
        assertEquals("Page 3: access denied (403)", formatPageError(2, HttpException(403)))
        assertEquals("Page 4: not found (404)", formatPageError(3, HttpException(404)))
        assertEquals("Page 5: link expired (410)", formatPageError(4, HttpException(410)))
        assertEquals("Page 2: connection timed out", formatPageError(1, SocketTimeoutException("read timed out")))
        assertEquals("Page 6: host unreachable", formatPageError(5, UnknownHostException("example.invalid")))
        assertEquals("Page 7: connection failed", formatPageError(6, ConnectException("refused")))
        assertEquals("Page 8: error page instead of image", formatPageError(7, InvalidImageException("error page instead of image")))
    }

    @Test
    fun validateImageFileAcceptsKnownSignatures() {
        val samples = mapOf(
            "page.jpg" to byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10),
            "page.png" to byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00),
            "page.webp" to "RIFF\u0010\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1),
            "page87.gif" to "GIF87a\u0001\u0000\u0001\u0000".toByteArray(Charsets.ISO_8859_1),
            "page89.gif" to "GIF89a\u0001\u0000\u0001\u0000".toByteArray(Charsets.ISO_8859_1),
            "page.avif" to "\u0000\u0000\u0000\u001cftypavif\u0000\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1),
            "page.heic" to "\u0000\u0000\u0000\u001cftypheic\u0000\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1),
        )
        for ((name, bytes) in samples) {
            val file = writeBytes(name, bytes)
            assertEquals(name, ImageValidationResult.Valid, validateImageFile(file))
        }
    }

    @Test
    fun validateImageFileRejectsEmptyHtmlJsonAndGarbage() {
        assertTrue(validateImageFile(File(tempFolder.root, "missing")) is ImageValidationResult.Invalid)
        assertTrue(validateImageFile(writeBytes("empty", ByteArray(0))) is ImageValidationResult.Invalid)

        val html = writeBytes("err.html", "<!DOCTYPE html><html><body>503</body></html>".toByteArray())
        val bomHtml = writeBytes("bom.html", byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "  <html>error</html>".toByteArray())
        val json = writeBytes("err.json", """{"error":"rate limited"}""".toByteArray())
        val garbage = writeBytes("garbage.bin", byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05))

        assertEquals(ImageValidationResult.Invalid("error page instead of image"), validateImageFile(html))
        assertEquals(ImageValidationResult.Invalid("error page instead of image"), validateImageFile(bomHtml))
        assertEquals(ImageValidationResult.Invalid("error page instead of image"), validateImageFile(json))
        assertEquals(ImageValidationResult.Invalid("invalid image"), validateImageFile(garbage))
    }

    @Test
    fun validateImageFileUsesBoundsCheckerAndAllowsAvifFallbackOnOlderAndroid() {
        val jpeg = writeBytes("bad.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))
        val avif = writeBytes("ok.avif", "\u0000\u0000\u0000\u001cftypavif\u0000\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1))

        assertEquals(ImageValidationResult.Invalid("invalid image"), validateImageFile(jpeg) { false })
        assertEquals(ImageValidationResult.Valid, validateImageFile(jpeg) { true })
        assertEquals(ImageValidationResult.Valid, validateImageFile(avif) { false })
    }

    @Test
    fun selectPagesToDownloadKeepsValidAndRefetchesMissingEmptyAndInvalid() {
        val dir = tempFolder.newFolder("chapter")
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00)
        File(dir, "0").writeBytes(pngBytes)
        File(dir, "1").writeBytes(ByteArray(0))
        // page 2 missing
        File(dir, "3").writeText("<html>error</html>")
        File(dir, "4").writeBytes(pngBytes)

        val plan = selectPagesToDownload(dir, pageCount = 5)
        assertEquals(listOf(0, 4), plan.validIndices)
        assertEquals(listOf(1, 2, 3), plan.missingIndices)
    }

    private fun writeBytes(name: String, bytes: ByteArray): File =
        File(tempFolder.root, name).apply { writeBytes(bytes) }
}

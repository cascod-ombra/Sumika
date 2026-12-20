package io.github.cascodombra.sumika.anime.download

import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import sun.misc.Unsafe
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(UnstableApi::class)
class DownloadPolicyTest {
    private val unsafe: Unsafe by lazy {
        Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe
    }

    private fun dummyDataSpec(): DataSpec = unsafe.allocateInstance(DataSpec::class.java) as DataSpec

    private fun httpError(
        code: Int,
        headers: Map<String, List<String>> = emptyMap(),
    ): HttpDataSource.InvalidResponseCodeException =
        HttpDataSource.InvalidResponseCodeException(
            code,
            "HTTP $code",
            null,
            headers,
            dummyDataSpec(),
            ByteArray(0),
        )

    @Test
    fun parsesRetryAfterSecondsHttpDateAndClamps() {
        val now = Instant.parse("2026-12-20T12:00:00Z").toEpochMilli()
        assertEquals(7_000L, parseRetryAfterMs("7", nowMs = now))
        assertEquals(0L, parseRetryAfterMs("0", nowMs = now))
        assertEquals(MAX_RETRY_AFTER_MS, parseRetryAfterMs("99999", nowMs = now))
        assertNull(parseRetryAfterMs("-5", nowMs = now))
        assertNull(parseRetryAfterMs("not-a-date", nowMs = now))
        assertNull(parseRetryAfterMs("  ", nowMs = now))
        assertNull(parseRetryAfterMs(null, nowMs = now))

        val future = DateTimeFormatter.RFC_1123_DATE_TIME.format(
            Instant.ofEpochMilli(now + 12_000L).atZone(ZoneOffset.UTC),
        )
        assertEquals(12_000L, parseRetryAfterMs(future, nowMs = now))

        val past = DateTimeFormatter.RFC_1123_DATE_TIME.format(
            Instant.ofEpochMilli(now - 10_000L).atZone(ZoneOffset.UTC),
        )
        assertEquals(0L, parseRetryAfterMs(past, nowMs = now))
    }

    @Test
    fun retryDelayHonoursRetryAfterCaseInsensitively() {
        val err429 = httpError(429, mapOf("retry-after" to listOf("15")))
        assertEquals(15_000L, retryDelayMs(attemptIndex = 0, error = err429))
        // When exponential backoff exceeds Retry-After, backoff wins.
        assertEquals(30_000L, retryDelayMs(attemptIndex = 4, error = err429))

        val err503 = httpError(503, mapOf("Retry-After" to listOf("500")))
        assertEquals(MAX_RETRY_AFTER_MS, retryDelayMs(attemptIndex = 0, error = err503))

        val plainIo = IOException("Socket closed")
        assertEquals(2_000L, retryDelayMs(attemptIndex = 0, error = plainIo))
        assertEquals(4_000L, retryDelayMs(attemptIndex = 1, error = plainIo))
        assertEquals(30_000L, retryDelayMs(attemptIndex = 10, error = plainIo))
    }

    @Test
    fun detectsExpiredUrlsAndRangeFallbackErrors() {
        assertTrue(isUrlExpiredError(httpError(401)))
        assertTrue(isUrlExpiredError(httpError(403)))
        assertTrue(isUrlExpiredError(httpError(404)))
        assertTrue(isUrlExpiredError(httpError(410)))
        assertTrue(isUrlExpiredError(IOException("wrap", httpError(403))))
        assertFalse(isUrlExpiredError(httpError(429)))
        assertFalse(isUrlExpiredError(httpError(500)))
        assertFalse(isUrlExpiredError(SocketTimeoutException("timeout")))

        assertTrue(isRangeFallbackError(httpError(416)))
        assertTrue(isRangeFallbackError(httpError(405)))
        assertTrue(isRangeFallbackError(httpError(501)))
        assertTrue(isRangeFallbackError(RangeMismatchException("incomplete")))
        assertFalse(isRangeFallbackError(httpError(403)))
        assertFalse(isRangeFallbackError(httpError(503)))
        assertFalse(isRangeFallbackError(kotlinx.coroutines.CancellationException("cancel")))
    }

    @Test
    fun parseRangeSupportValidates206AndIdentityEncoding() {
        assertEquals(20_000_000L, parseRangeSupport(206, "bytes 0-0/20000000", null))
        assertEquals(20_000_000L, parseRangeSupport(206, "bytes 0-0/20000000", "identity"))
        assertNull(parseRangeSupport(200, "bytes 0-0/20000000", null))
        assertNull(parseRangeSupport(206, "bytes 0-0/*", null))
        assertNull(parseRangeSupport(206, "bytes 10-20/100", null))
        assertNull(parseRangeSupport(206, "bytes 0-0/20000000", "gzip"))
        assertNull(parseRangeSupport(206, null, null))
    }

    @Test
    fun planByteChunksCoversExactRangeAndSkipsSmallFiles() {
        assertTrue(planByteChunks(0L).isEmpty())
        assertEquals(listOf(ByteRange(0L, 4_000_000L)), planByteChunks(4_000_000L))

        val total = 25_000_003L
        val chunks = planByteChunks(total, maxChunks = 4, minFileBytes = 8L * 1024 * 1024, minChunkBytes = 2L * 1024 * 1024)
        assertEquals(4, chunks.size)
        assertEquals(0L, chunks.first().start)
        assertEquals(total - 1L, chunks.last().endInclusive)
        assertEquals(total, chunks.sumOf { it.length })
        for (i in 1 until chunks.size) {
            assertEquals(chunks[i - 1].endInclusive + 1L, chunks[i].start)
        }
    }

    @Test
    fun completionVerificationChecksProgressiveAndSegments() {
        assertEquals(CompletionCheck.Ok, verifyProgressiveCompletion(1_000L, 1_000L))
        assertEquals(CompletionCheck.Ok, verifyProgressiveCompletion(500L, -1L))
        assertTrue(verifyProgressiveCompletion(0L, -1L) is CompletionCheck.Failed)
        assertTrue(verifyProgressiveCompletion(999L, 1_000L) is CompletionCheck.Failed)
        assertTrue(verifyProgressiveCompletion(1_001L, 1_000L) is CompletionCheck.Failed)

        assertEquals(CompletionCheck.Ok, verifySegmentCompletion(totalSegments = 10, missingSegments = 0, cachedBytes = 5_000L))
        assertTrue(verifySegmentCompletion(totalSegments = 0, missingSegments = 0, cachedBytes = 5_000L) is CompletionCheck.Failed)
        assertTrue(verifySegmentCompletion(totalSegments = 10, missingSegments = 2, cachedBytes = 4_000L) is CompletionCheck.Failed)
        assertTrue(verifySegmentCompletion(totalSegments = 10, missingSegments = 0, cachedBytes = 0L) is CompletionCheck.Failed)
    }

    @Test
    fun adaptiveCandidateHeuristicAndAutoQualitySelectionWorkWithoutProbing() {
        assertTrue(isLikelyAdaptiveCandidate("Auto", "https://host/stream/123"))
        assertTrue(isLikelyAdaptiveCandidate("Server 1 HLS", "https://host/stream/123"))
        assertTrue(isLikelyAdaptiveCandidate("Server 1", "https://host/master.m3u8?t=1"))
        assertFalse(isLikelyAdaptiveCandidate("720p MP4", "https://host/video.mp4"))

        val candidates = listOf(
            QualityCandidate("720p", height = 720, adaptive = false),
            QualityCandidate("Auto", height = null, adaptive = true),
            QualityCandidate("1080p", height = 1080, adaptive = false),
        )
        assertEquals("Auto", QualitySelector.select(candidates, "auto"))
        assertEquals("Auto", QualitySelector.select(candidates, "best"))
        assertEquals("720p", QualitySelector.select(candidates, "720"))
    }

    @Test
    fun friendlyDownloadErrorProducesShortEnglishMessages() {
        assertEquals("Main video: Video link expired (HTTP 403)", friendlyDownloadError("main video", httpError(403)))
        assertEquals("Main video: Video not found (HTTP 404)", friendlyDownloadError("main video", httpError(404)))
        assertEquals("Main video: Too many requests (HTTP 429)", friendlyDownloadError("main video", httpError(429)))
        assertEquals("Main video: Server error (HTTP 503)", friendlyDownloadError("main video", httpError(503)))
        assertEquals("Main video: Connection timed out", friendlyDownloadError("main video", SocketTimeoutException("read timed out")))
        assertEquals("Main video: Connection dropped", friendlyDownloadError("main video", SocketException("Socket closed")))
        assertEquals("Main video: No connection to host", friendlyDownloadError("main video", UnknownHostException("host")))
        assertEquals("Main video: Connection ended early", friendlyDownloadError("main video", EOFException()))
        assertEquals("Main video: Unreadable video stream", friendlyDownloadError("main video", ParserException.createForMalformedManifest("bad", null)))
    }

    @Test
    fun boundedSegmentExecutorCapsConcurrencyWithoutDeadlock() {
        val bounded = BoundedSegmentExecutor(maxTotalThreads = 3)
        try {
            val exec = bounded.executorFor(maxPerDownload = 2) { false }
            val active = AtomicInteger(0)
            val maxActive = AtomicInteger(0)
            val done = CountDownLatch(12)

            repeat(12) {
                exec.execute {
                    val now = active.incrementAndGet()
                    maxActive.accumulateAndGet(now, ::maxOf)
                    try {
                        Thread.sleep(20L)
                    } finally {
                        active.decrementAndGet()
                        done.countDown()
                    }
                }
            }

            assertTrue("All tasks should complete without deadlock", done.await(5L, TimeUnit.SECONDS))
            assertTrue("Per-episode cap should keep concurrency <= 2 (was ${maxActive.get()})", maxActive.get() in 1..2)
        } finally {
            bounded.shutdown()
        }
    }
}

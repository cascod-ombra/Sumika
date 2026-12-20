package io.github.cascodombra.sumika.anime

import androidx.media3.common.MimeTypes
import io.github.cascodombra.sumika.anime.download.BoundedSegmentExecutor
import io.github.cascodombra.sumika.anime.download.parseRangeSupport
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AnimeNetworkMockTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun probeStreamMimeSkipsHttpRequestForKnownExtensions() = runBlocking {
        assertEquals(
            MimeTypes.APPLICATION_M3U8,
            AnimeEngine.probeStreamMime(server.url("/master.m3u8?token=1").toString(), null, client),
        )
        assertEquals(
            MimeTypes.APPLICATION_MPD,
            AnimeEngine.probeStreamMime(server.url("/manifest.mpd").toString(), null, client),
        )
        assertNull(
            AnimeEngine.probeStreamMime(server.url("/episode1.mp4").toString(), null, client),
        )
        assertEquals(0, server.requestCount)
    }

    @Test
    fun probeStreamMimeSniffsUnknownUrlWithRangeAndCustomHeaders() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Type", "text/plain")
                .setBody("#EXTM3U\n#EXT-X-VERSION:3\n"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Type", "application/dash+xml")
                .setBody("<MPD></MPD>"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Type", "video/mp4")
                .setBody("0000ftypisom"),
        )

        val headers = Headers.headersOf("Referer", "https://example.org/")
        val hls = AnimeEngine.probeStreamMime(server.url("/playlist/1").toString(), headers, client)
        val dash = AnimeEngine.probeStreamMime(server.url("/playlist/2").toString(), headers, client)
        val mp4 = AnimeEngine.probeStreamMime(server.url("/playlist/3").toString(), headers, client)

        assertEquals(MimeTypes.APPLICATION_M3U8, hls)
        assertEquals(MimeTypes.APPLICATION_MPD, dash)
        assertNull(mp4)

        val req1 = server.takeRequest()
        assertEquals("bytes=0-2047", req1.getHeader("Range"))
        assertEquals("https://example.org/", req1.getHeader("Referer"))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun parseRangeSupportMatchesMockWebServerResponses() {
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-0/10485760")
                .setBody("x"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("full"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-0/10485760")
                .setHeader("Content-Encoding", "gzip")
                .setBody("x"),
        )

        fun probe(): Long? = client.newCall(
            Request.Builder().url(server.url("/video.mp4")).header("Range", "bytes=0-0").build(),
        ).execute().use { r ->
            parseRangeSupport(r.code, r.header("Content-Range"), r.header("Content-Encoding"))
        }

        assertEquals(10_485_760L, probe())
        assertNull(probe())
        assertNull(probe())
    }

    @Test
    fun boundedSegmentExecutorDownloadsSegmentsConcurrentlyFromMockServer() {
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val done = CountDownLatch(8)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val cur = active.incrementAndGet()
                peak.accumulateAndGet(cur, ::maxOf)
                try {
                    Thread.sleep(60L)
                } finally {
                    active.decrementAndGet()
                }
                return MockResponse().setResponseCode(200).setBody("seg-${request.path}")
            }
        }

        val bounded = BoundedSegmentExecutor(maxTotalThreads = 4)
        val errors = AtomicInteger(0)
        try {
            val exec = bounded.executorFor(maxPerDownload = 4) { false }
            repeat(8) { i ->
                exec.execute {
                    try {
                        val req = Request.Builder().url(server.url("/seg/$i.ts")).build()
                        client.newCall(req).execute().use { r ->
                            check(r.isSuccessful && r.body.string() == "seg-/seg/$i.ts")
                        }
                    } catch (_: Throwable) {
                        errors.incrementAndGet()
                    } finally {
                        done.countDown()
                    }
                }
            }
            assertTrue(done.await(10L, TimeUnit.SECONDS))
            assertEquals(0, errors.get())
            assertTrue("Expected concurrent fetches > 1 and <= 4, got ${peak.get()}", peak.get() in 2..4)
        } finally {
            bounded.shutdown()
        }
    }
}

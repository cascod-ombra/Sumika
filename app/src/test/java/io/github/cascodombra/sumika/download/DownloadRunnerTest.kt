package io.github.cascodombra.sumika.download

import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DownloadRunnerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient

    private val validPng = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(250, TimeUnit.MILLISECONDS)
            .build()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun chapterCompletesDespite503_429_Timeout_HtmlError_AndUrlExpiry() = runBlocking {
        val attempts = ConcurrentHashMap<String, AtomicInteger>()
        val recordedDelays = CopyOnWriteArrayList<Long>()
        val progressEvents = CopyOnWriteArrayList<Int>()
        val refreshCalls = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: return MockResponse().setResponseCode(404)
                val attempt = attempts.computeIfAbsent(path) { AtomicInteger(0) }.incrementAndGet()
                return when (path) {
                    "/p0" -> if (attempt == 1) {
                        MockResponse().setResponseCode(503)
                    } else {
                        pngResponse()
                    }
                    "/p1" -> if (attempt == 1) {
                        MockResponse().setResponseCode(429).addHeader("Retry-After", "3")
                    } else {
                        pngResponse()
                    }
                    "/p2" -> if (attempt == 1) {
                        MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                    } else {
                        pngResponse()
                    }
                    "/p3" -> if (attempt == 1) {
                        MockResponse().setResponseCode(200).setBody("<html><body>error</body></html>")
                    } else {
                        pngResponse()
                    }
                    "/p4-expired" -> MockResponse().setResponseCode(403)
                    "/p4-fresh" -> pngResponse()
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val dir = tempFolder.newFolder("ch1")
        val initialUrls = listOf(
            server.url("/p0").toString(),
            server.url("/p1").toString(),
            server.url("/p2").toString(),
            server.url("/p3").toString(),
            server.url("/p4-expired").toString(),
        )
        val stats = downloadChapterPages(
            dir = dir,
            pageCount = initialUrls.size,
            initialImageUrl = { i -> initialUrls[i] },
            resolveImageUrl = { i ->
                if (i == 4) {
                    refreshCalls.incrementAndGet()
                    server.url("/p4-fresh").toString()
                } else {
                    initialUrls[i]
                }
            },
            fetchImage = { _, url, onStream ->
                val request = Request.Builder().url(url).build()
                client.newCall(request).awaitSuccess().use { response ->
                    onStream(response.body.byteStream())
                }
            },
            validator = { validateImageFile(it) },
            globalLimiter = Semaphore(MAX_GLOBAL_PAGE_DOWNLOADS),
            baseDelayMs = 10L,
            maxDelayMs = 50L,
            maxRetryAfterMs = 10_000L,
            jitterRandom = { 0.5 },
            delayFn = { recordedDelays.add(it) },
            isCancelled = { false },
            onProgress = { done, _ -> progressEvents.add(done) },
        )

        assertEquals(5, stats.totalPages)
        assertEquals(5, stats.fetchedPages)
        assertEquals(0, stats.reusedPages)
        assertEquals(5L * validPng.size, stats.bytesDownloaded)
        assertEquals(1, refreshCalls.get())
        assertTrue("Expected Retry-After delay of 3000ms to be honoured: $recordedDelays", recordedDelays.contains(3_000L))
        assertEquals(progressEvents.sorted(), progressEvents)
        assertEquals(5, progressEvents.last())
        for (i in 0 until 5) {
            assertEquals(ImageValidationResult.Valid, validateImageFile(File(dir, i.toString())))
            assertFalse(File(dir, "$i.part").exists())
        }
    }

    @Test
    fun failedChapterDoesNotCompleteAndKeepsValidPagesForResume() = runBlocking {
        val requests = ConcurrentHashMap<String, AtomicInteger>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: return MockResponse().setResponseCode(404)
                requests.computeIfAbsent(path) { AtomicInteger(0) }.incrementAndGet()
                return when (path) {
                    "/ok0", "/ok2" -> pngResponse()
                    "/bad1" -> MockResponse().setResponseCode(503)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val dir = tempFolder.newFolder("ch2")
        val doneMarker = File(dir, ".done")
        val urls = listOf(
            server.url("/ok0").toString(),
            server.url("/bad1").toString(),
            server.url("/ok2").toString(),
        )
        var thrown: ChapterDownloadException? = null
        try {
            downloadChapterPages(
                dir = dir,
                pageCount = urls.size,
                initialImageUrl = { urls[it] },
                resolveImageUrl = { urls[it] },
                fetchImage = { _, url, onStream ->
                    client.newCall(Request.Builder().url(url).build()).awaitSuccess().use { r ->
                        onStream(r.body.byteStream())
                    }
                },
                validator = { validateImageFile(it) },
                globalLimiter = Semaphore(4),
                maxAttempts = 3,
                baseDelayMs = 1L,
                jitterRandom = { 0.5 },
                delayFn = {},
                isCancelled = { false },
                onProgress = { _, _ -> },
            )
            doneMarker.writeText(urls.size.toString())
        } catch (e: ChapterDownloadException) {
            thrown = e
        }

        assertEquals("Page 2: server error 503", thrown?.message)
        assertFalse("DONE marker must not be written when a page failed", doneMarker.exists())
        assertEquals(3, requests["/bad1"]?.get())
        assertEquals(ImageValidationResult.Valid, validateImageFile(File(dir, "0")))
        assertFalse(File(dir, "1").exists())
        assertEquals(ImageValidationResult.Valid, validateImageFile(File(dir, "2")))

        // Now fix page 2 and resume: pages 0 and 2 must not be fetched again.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: return MockResponse().setResponseCode(404)
                requests.computeIfAbsent(path) { AtomicInteger(0) }.incrementAndGet()
                return pngResponse()
            }
        }
        val resumed = downloadChapterPages(
            dir = dir,
            pageCount = urls.size,
            initialImageUrl = { urls[it] },
            resolveImageUrl = { urls[it] },
            fetchImage = { _, url, onStream ->
                client.newCall(Request.Builder().url(url).build()).awaitSuccess().use { r ->
                    onStream(r.body.byteStream())
                }
            },
            validator = { validateImageFile(it) },
            globalLimiter = Semaphore(4),
            delayFn = {},
            isCancelled = { false },
            onProgress = { _, _ -> },
        )
        doneMarker.writeText(urls.size.toString())

        assertTrue(doneMarker.exists())
        assertEquals(2, resumed.reusedPages)
        assertEquals(1, resumed.fetchedPages)
        assertEquals(1, requests["/ok0"]?.get())
        assertEquals(1, requests["/ok2"]?.get())
    }

    @Test
    fun respectsPerChapterAndGlobalConcurrencyCapsAndPrefetchesUrls() = runBlocking {
        val inFlight = AtomicInteger(0)
        val maxObserved = AtomicInteger(0)
        val resolvedUrls = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val active = inFlight.incrementAndGet()
                maxObserved.accumulateAndGet(active) { prev, cur -> maxOf(prev, cur) }
                try {
                    Thread.sleep(60L)
                    return pngResponse()
                } finally {
                    inFlight.decrementAndGet()
                }
            }
        }

        val globalLimiter = Semaphore(3)
        val dirA = tempFolder.newFolder("chA")
        val dirB = tempFolder.newFolder("chB")
        val runA = async {
            downloadChapterPages(
                dir = dirA,
                pageCount = 6,
                initialImageUrl = { null },
                resolveImageUrl = { i ->
                    resolvedUrls.incrementAndGet()
                    server.url("/a/$i").toString()
                },
                fetchImage = { _, url, onStream ->
                    client.newCall(Request.Builder().url(url).build()).awaitSuccess().use { r ->
                        onStream(r.body.byteStream())
                    }
                },
                validator = { validateImageFile(it) },
                globalLimiter = globalLimiter,
                maxPagesPerChapter = 4,
                isCancelled = { false },
                onProgress = { _, _ -> },
            )
        }
        val runB = async {
            downloadChapterPages(
                dir = dirB,
                pageCount = 6,
                initialImageUrl = { server.url("/b/$it").toString() },
                resolveImageUrl = { server.url("/b/$it").toString() },
                fetchImage = { _, url, onStream ->
                    client.newCall(Request.Builder().url(url).build()).awaitSuccess().use { r ->
                        onStream(r.body.byteStream())
                    }
                },
                validator = { validateImageFile(it) },
                globalLimiter = globalLimiter,
                maxPagesPerChapter = 4,
                isCancelled = { false },
                onProgress = { _, _ -> },
            )
        }

        val statsA = runA.await()
        val statsB = runB.await()
        assertEquals(6, statsA.fetchedPages)
        assertEquals(6, statsB.fetchedPages)
        assertEquals(6, resolvedUrls.get())
        assertTrue("Expected concurrent downloads (>1), got ${maxObserved.get()}", maxObserved.get() > 1)
        assertTrue("Global cap of 3 exceeded: ${maxObserved.get()}", maxObserved.get() <= 3)
    }

    private fun pngResponse(): MockResponse = MockResponse()
        .setResponseCode(200)
        .addHeader("Content-Type", "image/png")
        .setBody(Buffer().write(validPng))
}

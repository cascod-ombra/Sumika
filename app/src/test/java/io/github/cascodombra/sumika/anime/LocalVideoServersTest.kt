package io.github.cascodombra.sumika.anime

import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.HttpServer
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Socket

class LocalVideoServersTest {
    private class Fake(override val id: Long, private val serves: Boolean = true) : AnimeHttpSource() {
        override val name = "Fake"
        override val baseUrl = "https://example.invalid"
        override val lang = "en"
        override val supportsLatest = false
        override suspend fun getPopularAnime(page: Int) = AnimesPage(emptyList(), false)
        override suspend fun getLatestUpdates(page: Int) = AnimesPage(emptyList(), false)
        override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList) = AnimesPage(emptyList(), false)
        override suspend fun getAnimeDetails(anime: SAnime) = anime

        val made = ArrayList<HttpServer>()
        var elsewhere = ""
        override fun createHttpServer(): HttpServer? = if (!serves) null else object : HttpServer() {
            override fun serve(session: IHTTPSession): Response = when (session.uri) {
                "/away" -> newFixedLengthResponse(Response.Status.REDIRECT, "text/plain", "").apply { addHeader("Location", elsewhere) }
                else -> newFixedLengthResponse("$id ${session.uri} $url")
            }
        }.also { made += it }
    }

    private val scope = CoroutineScope(Dispatchers.Default)
    private val web = MockWebServer()

    @After fun end() { scope.cancel(); web.shutdown() }

    private fun OkHttpClient.read(url: String) = newCall(Request.Builder().url(url).build()).execute().use { it.request.url.toString() to it.body.string() }
    private fun video(url: String) = Video(videoUrl = url, videoTitle = "x", subtitleTracks = listOf(Track("http://localhost:1/s.vtt", "en")))

    @Test fun addressesNameTheirSourceAndAreNewEachTime() {
        val servers = LocalVideoServers(scope) { null }
        val a = servers.address(video("http://localhost:1/v.m3u8?u=1"), 42)
        assertTrue(a.videoUrl, Regex("""http://\w+\.42\.localhost:1/v\.m3u8\?u=1""").matches(a.videoUrl))
        assertTrue(a.subtitleTracks[0].url.endsWith(".42.localhost:1/s.vtt"))
        assertNotEquals(a.videoUrl, servers.address(video("http://localhost:1/v.m3u8?u=1"), 42).videoUrl)
        val plain = Video(videoUrl = "http://localhost:1234/v", videoTitle = "x")
        assertSame(plain, servers.address(plain, 42))
    }

    @Test fun theServerStartsWhenAskedAndOnlyForThisPhone() {
        val sources = mapOf(1L to Fake(1), 2L to Fake(2))
        val servers = LocalVideoServers(scope) { sources[it] }
        val client = servers.join(OkHttpClient.Builder()).build()
        val one = servers.address(video("http://localhost:1/a"), 1).videoUrl
        assertTrue(sources[1]!!.made.isEmpty())
        val (from, text) = client.read(one)
        // The links of a playlist start from the lasting address, and those the server writes with its port work too.
        assertEquals(one, from)
        assertTrue(text, text.startsWith("1 /a http://localhost:"))
        val port = sources[1]!!.made.single().listeningPort
        assertTrue(client.read("http://localhost:$port/b").second.startsWith("1 /b"))
        assertTrue(client.read(servers.address(video("http://localhost:1/c"), 2).videoUrl).second.startsWith("2 /c"))
        assertEquals(1, sources[1]!!.made.size)
        NetworkInterface.getNetworkInterfaces().asSequence().flatMap { it.inetAddresses.asSequence() }.filter { it is java.net.Inet4Address && !it.isLoopbackAddress }.take(2)
            .forEach { home -> assertThrows(IOException::class.java) { Socket().use { s -> s.connect(java.net.InetSocketAddress(home, port), 1500) } } }
        servers.close()
        assertFalse(sources[1]!!.made.single().isAlive)
        assertThrows(ConnectException::class.java) { Socket(InetAddress.getByName("127.0.0.1"), port).close() }
        assertThrows(IOException::class.java) { client.read(one) }
    }

    @Test fun itStopsWhenNobodyAsksAndComesBack() {
        val source = Fake(1)
        val servers = LocalVideoServers(scope, idleMs = 200) { source }
        val client = servers.join(OkHttpClient.Builder()).build()
        val url = servers.address(video("http://localhost:1/a"), 1).videoUrl
        // As long as an answer is being read it stays.
        client.newCall(Request.Builder().url(url).build()).execute().use { Thread.sleep(500); assertTrue(source.made.single().isAlive) }
        val port = source.made.single().listeningPort
        val end = System.currentTimeMillis() + 5_000
        while (source.made.single().isAlive && System.currentTimeMillis() < end) Thread.sleep(20)
        assertFalse(source.made.single().isAlive)
        // A playlist written before still names the old port.
        assertTrue(client.read("http://localhost:$port/later").second.startsWith("1 /later"))
        assertEquals(2, source.made.size)
        servers.close()
    }

    @Test fun anUpdatedExtensionGetsANewServer() {
        var source = Fake(1)
        val servers = LocalVideoServers(scope) { source }
        val client = servers.join(OkHttpClient.Builder()).build()
        val url = servers.address(video("http://localhost:1/a"), 1).videoUrl
        client.read(url)
        val old = source
        source = Fake(1)
        client.read(url)
        assertFalse(old.made.single().isAlive)
        assertTrue(source.made.single().isAlive)
        servers.close()
    }

    @Test fun redirectsLeadToTheWebButNeverBackToThePhone() {
        val source = Fake(1)
        val servers = LocalVideoServers(scope) { source }
        val client = servers.join(OkHttpClient.Builder()).build()
        web.enqueue(MockResponse().setBody("cdn"))
        source.elsewhere = web.url("/cdn").toString()
        val (from, text) = client.read(servers.address(video("http://localhost:1/away"), 1).videoUrl)
        assertEquals(source.elsewhere to "cdn", from to text)
        assertEquals("${web.hostName}:${web.port}", web.takeRequest().getHeader("Host"))
        // The server sends to another of its own addresses, by path or in full: links start from there and still work.
        val port = source.made.single().listeningPort
        for (next in listOf("/b", "http://localhost:$port/b")) {
            source.elsewhere = next
            val (end, body) = client.read(servers.address(video("http://localhost:1/away"), 1).videoUrl)
            assertEquals("http://127.0.0.1:$port/b", end)
            assertTrue(body, body.startsWith("1 /b"))
            assertTrue(client.read(end).second.startsWith("1 /b"))
        }
        // Only the server's own name leaves the app: a client without the interceptors cannot find it.
        assertThrows(IOException::class.java) { OkHttpClient().read("http://phone.invalid:$port/b") }
        servers.close()
    }

    @Test fun withoutAServerItIsAnError() {
        val servers = LocalVideoServers(scope) { if (it == 1L) Fake(1, serves = false) else null }
        val client = servers.join(OkHttpClient.Builder()).build()
        for (id in 1L..2L) assertThrows(IOException::class.java) { client.read(servers.address(video("http://localhost:1/a"), id).videoUrl) }
    }

    @Test fun aSiteReachedFromTheServerCannotSendToThePhone() {
        val source = Fake(1)
        val servers = LocalVideoServers(scope) { source }
        val client = servers.join(OkHttpClient.Builder()).build()
        client.read(servers.address(video("http://localhost:1/a"), 1).videoUrl)
        source.elsewhere = web.url("/cdn").toString().replace("localhost", "127.0.0.1.nip.invalid")
        val port = source.made.single().listeningPort
        // The test site is on this phone too: here it gets a name of its own, as a real one has.
        val far = servers.join(OkHttpClient.Builder().dns { listOf(InetAddress.getByName("127.0.0.1")) }).build()
        for (back in listOf("http://phone.invalid:$port/b", "http://127.0.0.1:$port/b", "//localhost:$port/b")) {
            web.enqueue(MockResponse().setResponseCode(302).setHeader("Location", back))
            assertThrows(back, IOException::class.java) { far.read(servers.address(video("http://localhost:1/away"), 1).videoUrl) }
        }
        assertEquals(3, web.requestCount)
        servers.close()
    }

    @Test fun anUpdateLetsTheOldServerFinish() {
        var source = Fake(1)
        val servers = LocalVideoServers(scope) { source }
        val client = servers.join(OkHttpClient.Builder()).build()
        val url = servers.address(video("http://localhost:1/a"), 1).videoUrl
        val old = source
        client.newCall(Request.Builder().url(url).build()).execute().use {
            source = Fake(1)
            client.read(url)
            assertTrue(old.made.single().isAlive)
        }
        assertFalse(old.made.single().isAlive)
        assertTrue(source.made.single().isAlive)
        val second = source
        client.newCall(Request.Builder().url(url).build()).execute().use {
            source = Fake(1)
            client.read(url)
            assertTrue(second.made.single().isAlive)
            servers.close()
            assertFalse(second.made.single().isAlive || source.made.single().isAlive)
        }
    }

    @Test fun aSiteCannotSayTheNameOfThePhone() {
        val servers = LocalVideoServers(scope) { Fake(1) }
        val client = servers.join(OkHttpClient.Builder()).build()
        client.read(servers.address(video("http://localhost:1/a"), 1).videoUrl)
        assertThrows(IOException::class.java) { client.read("http://phone.invalid:${web.port}/x") }
        assertEquals(0, web.requestCount)
        servers.close()
    }

    @Test fun whatTheExtensionAddedSeesTheAddressItExpects() {
        val servers = LocalVideoServers(scope) { Fake(1) }
        val seen = ArrayList<String>()
        val client = servers.join(OkHttpClient.Builder().addInterceptor { seen += it.request().url.host; it.proceed(it.request()) }).build()
        client.read(servers.address(video("http://localhost:1/a"), 1).videoUrl)
        assertEquals(listOf("127.0.0.1"), seen)
        servers.close()
    }

    @Test fun videosOfOneSourceCountAsOneServer() {
        val servers = LocalVideoServers(scope) { null }
        val options = serverOptions(List(2) { VideoOption("${it}80p", servers.address(video("http://localhost:1/$it"), 1)) })
        assertEquals("1.localhost:1", options.map { it.host }.distinct().single())
    }
}

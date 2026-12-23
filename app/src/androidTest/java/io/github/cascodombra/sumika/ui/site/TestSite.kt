package io.github.cascodombra.sumika.ui.site

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** A small site on the device itself that can ask, like Cloudflare does, whether a person is there. */
class TestSite : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${server.localPort}"

    /** Asks whoever has not the pass yet. */
    @Volatile var guarded = true
    /** The kind that never passes by itself. */
    @Volatile var wantsTap = true
    val pass = "cf_clearance=ok${server.localPort}"
    val refusals = AtomicInteger()

    init { thread(isDaemon = true) { while (!server.isClosed) runCatching { server.accept() }.getOrNull()?.let { s -> thread(isDaemon = true) { runCatching { s.use(::answer) } } } } }

    private fun answer(socket: Socket) {
        val lines = generateSequence(socket.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
        val path = lines.first().split(" ")[1]
        val allowed = !guarded || lines.any { it.startsWith("cookie:", true) && pass in it }
        val out = socket.getOutputStream()
        fun send(status: String, type: String, body: ByteArray, extra: String = "") {
            out.write("HTTP/1.1 $status\r\nServer: cloudflare\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n$extra\r\n".toByteArray())
            out.write(body); out.flush()
        }
        when {
            !allowed -> { refusals.incrementAndGet(); send("403 Forbidden", "text/html", check().toByteArray(), "cf-mitigated: challenge\r\n") }
            path.startsWith("/image/") -> send("200 OK", "image/png", picture(path.substringAfterLast('/').toInt()))
            else -> send("200 OK", "text/html", "<html><body><h1>Test site</h1>$path</body></html>".toByteArray())
        }
    }

    private fun check() = """<html><head><meta name="viewport" content="width=device-width"></head><body style="font-family:sans-serif;padding:32px">
        <script>window._cf_chl_opt = { cType: '${if (wantsTap) "interactive" else "managed"}' }; /* challenge-platform */
        function ok() { document.cookie = '$pass; path=/'; location.reload(); }</script>
        <h2>Test check</h2><p>This is a stand-in made for testing.</p>
        <button id="ok" style="font-size:20px;padding:16px" onclick="ok()">I am human</button>
        <p><a id="away" href="http://localhost:${server.localPort}/away">Elsewhere</a></p></body></html>"""

    private fun picture(n: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(800, 1200, Bitmap.Config.RGB_565)
        Canvas(bitmap).apply {
            drawColor(Color.HSVToColor(floatArrayOf(n * 47f % 360, 0.25f, 0.95f)))
            drawText("$n", 400f, 700f, Paint().apply { textSize = 320f; color = Color.BLACK; textAlign = Paint.Align.CENTER })
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    override fun close() = server.close()
}

/** A source that reads [TestSite]. */
class TestSource(override val baseUrl: String) : HttpSource() {
    override val name = "Test site"
    override val lang = "en"
    override val supportsLatest = false
    override val id = 4_242_424_242L
    /** Raised to make new chapters come out. */
    @Volatile var newest = 12

    override fun popularMangaRequest(page: Int) = Request.Builder().url("$baseUrl/list").headers(headers).build()
    override fun popularMangaParse(response: Response): MangasPage {
        response.close()
        return MangasPage(listOf(SManga.create().apply { url = "/series"; title = "Test: series?"; thumbnail_url = "$baseUrl/image/1" }), false)
    }
    override fun searchMangaRequest(page: Int, query: String, filters: FilterList) = popularMangaRequest(page)
    override fun searchMangaParse(response: Response) = popularMangaParse(response)
    override fun mangaDetailsParse(response: Response): SManga { response.close(); return SManga.create().apply { title = "Test: series?"; description = "Made for testing."; initialized = true } }
    override fun chapterListParse(response: Response): List<SChapter> {
        response.close()
        return (newest downTo 1).map { n -> SChapter.create().apply { url = "/chapter/$n"; name = "Chapter $n"; chapter_number = n.toFloat() } }
    }
    override fun pageListParse(response: Response): List<Page> { response.close(); return (1..8).map { Page(it - 1, "", "$baseUrl/image/$it") } }
    override fun imageUrlParse(response: Response) = throw UnsupportedOperationException()
}

package io.github.cascodombra.sumika.sample.manga

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Test source that never leaves the device: an interceptor draws the pages and, depending on the
 * chapter, adds delays and faults. It goes through the same client, reader and download code as a
 * real extension. Every request is logged with the tag "TestPages".
 */
class TestPagesSource : HttpSource() {
    override val name = "Sumika test manga"
    override val baseUrl = "https://example.invalid"
    override val lang = "en"
    override val supportsLatest = false

    private val hits = ConcurrentHashMap<String, AtomicInteger>()
    private val total = AtomicInteger()

    override val client: OkHttpClient by lazy { network.client.newBuilder().addInterceptor(Interceptor(::answer)).build() }

    private fun manga() = SManga.create().also {
        it.url = "/test"
        it.title = "Fault test"
        it.description = "Pages drawn on the device, with scripted faults."
        it.status = SManga.ONGOING
        it.initialized = true
    }

    private val chapters = listOf(
        "ok" to "All fine, 200 ms a page",
        "hiccup" to "First request of every page fails",
        "html" to "First answer of every page is an HTML error page",
        "dead" to "Page 3 never loads",
        "slow" to "Slow server, 1.5 s a page",
        "crawl" to "Very slow server, 55 s a page (over ten minutes in all)",
    )

    override suspend fun getPopularManga(page: Int) = MangasPage(listOf(manga()), false)
    override suspend fun getLatestUpdates(page: Int) = MangasPage(emptyList(), false)
    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList) = MangasPage(listOf(manga()), false)

    override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate {
        Log.i("TestPages", "update details=$fetchDetails chapters=$fetchChapters")
        return SMangaUpdate(
            manga(),
            this.chapters.mapIndexed { i, (key, label) ->
                SChapter.create().also {
                    it.url = "/$key"
                    it.name = "Chapter ${i + 1} - $label"
                    it.chapter_number = i + 1f
                }
            }.reversed(),
        )
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> =
        List(if (chapter.url == "/crawl") 60 else 40) { Page(it, imageUrl = "$baseUrl${chapter.url}/$it") }

    private fun answer(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val (kind, page) = request.url.pathSegments
        val hit = hits.getOrPut("$kind/$page") { AtomicInteger() }.incrementAndGet()
        Log.i("TestPages", "$kind/$page hit=$hit total=${total.incrementAndGet()}")
        Thread.sleep(when (kind) { "slow" -> 1_500L; "crawl" -> 55_000L; else -> 200L })
        if (kind == "hiccup" && hit == 1) throw IOException("scripted network error")
        if (kind == "dead" && page == "2") throw IOException("scripted dead page")
        val builder = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        if (kind == "html" && hit == 1) {
            return builder.body("<html><body>Too many requests</body></html>".toResponseBody("text/html".toMediaType())).build()
        }
        return builder.body(draw("$kind ${page.toInt() + 1}", page.toInt()).toResponseBody("image/jpeg".toMediaType())).build()
    }

    private fun draw(label: String, page: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(1080, 1500, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).run {
            drawColor(Color.HSVToColor(floatArrayOf(page * 37f % 360, 0.45f, 0.9f)))
            drawText(label, 120f, 780f, Paint().apply { textSize = 180f; color = Color.BLACK; isAntiAlias = true })
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }
}

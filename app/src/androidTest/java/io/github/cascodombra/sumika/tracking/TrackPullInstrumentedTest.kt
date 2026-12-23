package io.github.cascodombra.sumika.tracking

import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.MainActivity
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.ChapterEntity
import io.github.cascodombra.sumika.data.Incognito
import io.github.cascodombra.sumika.data.MangaEntity
import io.github.cascodombra.sumika.data.Track
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** The whole round with an AniList account that exists only here: nothing leaves the device. Skipped where a real one is connected. */
class TrackPullInstrumentedTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SumikaApplication
    private val db = app.library.db
    /** What the account has: title to progress. */
    private val list = mutableMapOf<Int, Int>()
    private var calls = 0
    private var broken = false
    private var manga = 0L
    private var ready = false

    private val fake = OkHttpClient.Builder().addInterceptor { chain ->
        calls++
        val query = JSONObject(Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()).getString("query")
        fun entry(id: Int) = """{"progress":${list[id]},"status":"CURRENT","media":{"id":$id}}"""
        val data = when {
            "Viewer" in query -> """{"Viewer":{"id":77}}"""
            "mediaList(" in query -> """{"Page":{"mediaList":[${list.keys.filter { Regex("\\b$it\\b") in query.substringAfter("mediaId_in") }.joinToString(",") { entry(it) }}]}}"""
            "mutation" in query -> {
                val id = Regex("mediaId:(\\d+)").find(query)!!.groupValues[1].toInt()
                list[id] = Regex("progress:(\\d+)").find(query)!!.groupValues[1].toInt()
                """{"SaveMediaListEntry":{"progress":${list[id]},"status":"CURRENT"}}"""
            }
            else -> {
                val id = Regex("Media\\(id:(\\d+)").find(query)!!.groupValues[1].toInt()
                """{"Media":{"chapters":0,"mediaListEntry":${if (id in list) """{"progress":${list[id]},"status":"CURRENT"}""" else "null"}}}"""
            }
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (broken) 500 else 200).message("")
            .body("""{"data":$data}""".toResponseBody("application/json".toMediaType())).build()
    }.build()

    @Before fun connect() = runBlocking {
        waitFor("the accounts") { true.also { Thread.sleep(500) } }
        assumeTrue("a real account is connected", Service.ANILIST !in app.tracking.connected.value)
        Accounts::class.java.getDeclaredField("client\$delegate").apply { isAccessible = true }.set(app.tracking, lazyOf(fake))
        val store = Accounts::class.java.declaredMethods.single { it.name == "storeSession" }.apply { isAccessible = true }
        val session = JSONObject().put("access_token", "made-up-for-this-test").put("owner", 77)
        suspendCoroutineUninterceptedOrReturn<Any?> { store.invoke(app.tracking, Service.ANILIST, session, it) }
        ready = true
        manga = db.manga().insert(MangaEntity(source = 1, url = "/pull-test", title = "Pull test", favorite = false))
        db.chapters().sync(manga, (1..10).map(::chapter))
        db.tracks().link(Track(manga, "manga", Service.ANILIST, 77, 500, "Pull test", "", 0, 0.0, 0))
        waitFor("the account") { Service.ANILIST in app.tracking.connected.value }
    }

    @After fun disconnect() {
        if (!ready) return
        Incognito.set(false)
        app.tracking.logout(Service.ANILIST)
        db.openHelper.writableDatabase.run {
            execSQL("DELETE FROM track WHERE owner = 77")
            execSQL("DELETE FROM chapter WHERE manga_id = $manga")
            execSQL("DELETE FROM manga WHERE id = $manga")
        }
        waitFor("the disconnection") { Service.ANILIST !in app.tracking.connected.value }
        assertFalse(AppPrefs.trackPull(app, "ANILIST"))
    }

    private fun chapter(n: Int) = ChapterEntity(mangaId = manga, url = "/$n", name = "$n", number = n.toFloat(), scanlator = null, dateUpload = 0, sourceOrder = 100 - n, dateFetch = 100)
    private fun read() = runBlocking { db.chapters().list(manga).filter { it.read }.map { it.number.toInt() }.sorted() }

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!done()) { assertTrue("waiting for $what", System.currentTimeMillis() < end); Thread.sleep(50) }
    }

    private fun pull(): PullState {
        val before = TrackPull.state.value[Service.ANILIST]
        TrackPull.start(app, Service.ANILIST)
        waitFor("the look at the account") { TrackPull.state.value[Service.ANILIST].let { it != null && !it.running && it !== before } }
        return TrackPull.state.value.getValue(Service.ANILIST)
    }

    @Test fun there_and_back() = runBlocking<Unit> {
        AppPrefs.setTrackPull(app, "ANILIST", true)
        // Not on the account yet: nothing to mark, and what Sumika sends later is its own.
        assertEquals(0, pull().marked)
        db.openHelper.writableDatabase.execSQL("UPDATE chapter SET read = 1 WHERE manga_id = $manga AND number = 5")
        TrackingApi(app.tracking, Service.ANILIST).let { api ->
            val link = db.tracks().of(manga, "manga").single()
            val (saved, before) = api.sync(link, 5)
            db.tracks().synced(manga, "manga", Service.ANILIST, 77, 500, saved.progress, saved.status, saved.total, before)
        }
        assertEquals(5, list[500])
        assertEquals(0, pull().marked)
        assertEquals("only what was read here", listOf(5), read())
        // Read elsewhere up to 12, two more than the source has.
        list[500] = 12
        assertEquals(5, pull().marked)
        assertEquals(listOf(5, 6, 7, 8, 9, 10), read())
        db.chapters().sync(manga, (1..14).map(::chapter), TrackPull.reached(app, db, manga, "manga"))
        assertEquals((5..12).toList(), read())
        // Put back to unread by hand, or started again on the site: Sumika leaves things as they are.
        db.openHelper.writableDatabase.execSQL("UPDATE chapter SET read = 0 WHERE manga_id = $manga AND number = 7")
        list[500] = 2
        assertEquals(0, pull().marked)
        assertEquals((5..12).toList() - 7, read())
    }

    @Test fun failures_and_incognito() {
        list[500] = 4
        AppPrefs.setTrackPull(app, "ANILIST", true)
        broken = true
        assertTrue(pull().failed)
        assertEquals("a failure is not a look done", 0L, AppPrefs.trackPulledAt(app, "ANILIST"))
        broken = false
        Incognito.set(true)
        val before = calls
        TrackPull.start(app, Service.ANILIST); TrackPull.onOpened(app); Thread.sleep(1500)
        assertEquals("no request in incognito", before, calls)
        assertEquals(emptyList<Int>(), read())
        Incognito.set(false)
        assertEquals(4, pull().marked)
        // Off: opening the app asks nothing.
        AppPrefs.setTrackPull(app, "ANILIST", false)
        val asked = calls
        TrackPull.onOpened(app); Thread.sleep(800)
        assertEquals(asked, calls)
        assertEquals(0, runBlocking { TrackPull.reached(app, db, manga, "manga") })
    }

    /** Keeps the app open with the made-up account, to look at Settings by hand: `-e look 60`. */
    @Test fun look() {
        val seconds = InstrumentationRegistry.getArguments().getString("look")?.toLongOrNull()
        assumeTrue(seconds != null)
        list[500] = 4
        ActivityScenario.launch(MainActivity::class.java).use { Thread.sleep(seconds!! * 1000) }
    }
}

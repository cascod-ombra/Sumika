package io.github.cascodombra.sumika.ui.site

import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.network.SiteCheck
import eu.kanade.tachiyomi.network.SiteCheckException
import eu.kanade.tachiyomi.source.Source
import io.github.cascodombra.sumika.MainActivity
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.extension.Extension
import io.github.cascodombra.sumika.sourceapi.SourceRuntime
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SiteCheckInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var site: TestSite

    @Before fun start() { site = TestSite() }

    @After fun end() {
        instrumentation.runOnMainSync { SiteDoor.close(settled = false) }
        CookieManager.getInstance().setCookie(site.base, "cf_clearance=; Max-Age=0; path=/")
        site.close()
    }

    private fun get(path: String = "/list"): Int =
        SourceRuntime.network.client.newCall(Request.Builder().url(site.base + path).build()).execute().use { it.code }

    private fun refused(path: String = "/list"): SiteCheck = try {
        error("let in with ${get(path)}")
    } catch (e: SiteCheckException) { e.check }

    private fun waitFor(what: String, ms: Long = 15_000, test: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!test()) { check(System.currentTimeMillis() < end) { "Never happened: $what" }; Thread.sleep(100) }
    }

    private fun web(scenario: ActivityScenario<MainActivity>): WebView? {
        fun find(v: View): WebView? = v as? WebView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        var found: WebView? = null
        scenario.onActivity { found = find(it.window.decorView) }
        return found
    }

    private fun js(scenario: ActivityScenario<MainActivity>, code: String): String? {
        var out: String? = null
        val view = web(scenario) ?: return null
        val done = java.util.concurrent.CountDownLatch(1)
        instrumentation.runOnMainSync { view.evaluateJavascript(code) { out = it; done.countDown() } }
        done.await(5, java.util.concurrent.TimeUnit.SECONDS)
        return out
    }

    private fun opened(test: (ActivityScenario<MainActivity>, SiteCheck) -> Unit) {
        val check = refused()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            instrumentation.runOnMainSync { SiteDoor.pass(check) }
            waitFor("the page of the check") { js(scenario, "!!document.getElementById('ok')") == "true" }
            test(scenario, check)
        }
    }

    @Test fun aCheckThatWantsATapIsReportedAtOnce() {
        val from = System.currentTimeMillis()
        val check = refused()
        assertTrue("No hidden attempt", System.currentTimeMillis() - from < 5_000)
        assertEquals(site.base + "/list", check.url)
        assertEquals(check.url, SiteCheck.find("Something failed: " + SiteCheck.message(check.host))?.url)
    }

    @Test fun passingItClosesThePageAndLetsRequestsIn() = opened { scenario, check ->
        val before = SiteDoor.returnsFrom(check.host)
        js(scenario, "document.getElementById('ok').click()")
        waitFor("the page closing by itself") { SiteDoor.visit == null }
        assertEquals(before + 1, SiteDoor.returnsFrom(check.host))
        assertEquals(200, get())
        waitFor("the web view going away") { web(scenario) == null }
    }

    @Test fun aRefusalStaysOpenAlsoAfterAReload() = opened { scenario, _ ->
        repeat(2) {
            Thread.sleep(2_500)
            assertNotNull("Closed without being let in", SiteDoor.visit)
            js(scenario, "location.reload()")
        }
        Thread.sleep(1_500)
        assertNotNull(SiteDoor.visit)
    }

    @Test fun beingLetInWithoutAPassAlsoCloses() = opened { scenario, _ ->
        site.guarded = false
        js(scenario, "location.reload()")
        waitFor("the page closing by itself") { SiteDoor.visit == null }
    }

    @Test fun givingUpRetriesNothing() = opened { scenario, check ->
        val before = SiteDoor.returnsFrom(check.host)
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("the page closing") { SiteDoor.visit == null }
        assertEquals(before, SiteDoor.returnsFrom(check.host))
        refused()
    }

    @Test fun goingBackRightAfterPassingCounts() = opened { scenario, check ->
        val before = SiteDoor.returnsFrom(check.host)
        scenario.onActivity {
            CookieManager.getInstance().setCookie(site.base, "cf_clearance=fresh; path=/")
            it.onBackPressedDispatcher.onBackPressed()
        }
        waitFor("the page closing") { SiteDoor.visit == null }
        assertEquals(before + 1, SiteDoor.returnsFrom(check.host))
    }

    @Test fun aPageThatCrashesClosesAloneAndNotTheApp() = opened { scenario, check ->
        val before = SiteDoor.returnsFrom(check.host)
        val view = web(scenario)!!
        instrumentation.runOnMainSync { view.loadUrl("chrome://crash") }
        waitFor("the page closing") { SiteDoor.visit == null }
        assertEquals("Not taken for a pass", before, SiteDoor.returnsFrom(check.host))
        waitFor("the web view going away") { web(scenario) == null }
    }

    @Test fun aCheckDoesNotLeadToAnotherSite() = opened { scenario, _ ->
        js(scenario, "document.getElementById('away').click()")
        Thread.sleep(2_000)
        assertEquals("\"127.0.0.1\"", js(scenario, "location.hostname"))
        assertNotNull(SiteDoor.visit)
    }

    @Test fun aSiteThatDoesNotAnswerIsNotTakenForAPass() {
        val check = refused()
        site.close()
        ActivityScenario.launch(MainActivity::class.java).use {
            instrumentation.runOnMainSync { SiteDoor.pass(check) }
            Thread.sleep(5_000)
            assertNotNull(SiteDoor.visit)
        }
    }

    /**
     * Keeps the app open with the test source installed, to look at it by hand:
     * `-e look 240 -e class …SiteCheckInstrumentedTest#look`. Skipped otherwise.
     */
    @Test fun look() {
        val seconds = InstrumentationRegistry.getArguments().getString("look")?.toLongOrNull()
        assumeTrue(seconds != null)
        val app = instrumentation.targetContext.applicationContext as SumikaApplication
        site.guarded = InstrumentationRegistry.getArguments().getString("open") == null
        waitFor("the extensions") { !app.extensions.loading.value }
        val field = app.extensions.javaClass.getDeclaredField("_extensions").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val list = field.get(app.extensions) as MutableStateFlow<List<Extension>>
        val source = TestSource(site.base)
        list.value += Extension.Loaded(Extension.Info("test.site", "Test site", "1.0", 1, null, false, emptyList()), listOf<Source>(source))
        ActivityScenario.launch(MainActivity::class.java).use {
            val end = System.currentTimeMillis() + seconds!! * 1000
            val flag = java.io.File(app.cacheDir, "guard")
            val newest = java.io.File(app.cacheDir, "newest")
            while (System.currentTimeMillis() < end) {
                // "adb shell run-as … touch cache/guard" makes the site ask again.
                if (flag.delete()) { site.guarded = true; CookieManager.getInstance().setCookie(site.base, "cf_clearance=; Max-Age=0; path=/") }
                // "echo 14 > cache/newest": chapters 13 and 14 come out.
                newest.takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()?.let { source.newest = it }
                Thread.sleep(500)
            }
        }
    }
}

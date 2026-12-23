package io.github.cascodombra.sumika.ui.site

import android.webkit.CookieManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.SiteCheck
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A site to show inside Sumika. With [check] it is open only to pass a verification, and closes by itself. */
class SiteVisit(val url: String, val userAgent: String?, val headers: Map<String, String> = emptyMap(), val check: Boolean = false) {
    val host: String = url.toHttpUrlOrNull()?.host ?: url
}

/**
 * The one place that opens a site inside Sumika, over whatever is on screen. Cookies are shared with the
 * sources, so a verification or a sign-in done here also counts for them.
 */
object SiteDoor {
    var visit by mutableStateOf<SiteVisit?>(null)
        private set

    /** How many times the user came back from each site: what was waiting for it tries again. */
    private val returns = mutableStateMapOf<String, Int>()

    fun pass(check: SiteCheck) {
        visit = SiteVisit(check.url, check.userAgent, check.headers, check = true)
    }

    fun open(url: String, userAgent: String?) {
        visit = SiteVisit(url, userAgent)
    }

    fun returnsFrom(host: String): Int = returns[host] ?: 0

    /** [settled] is false when the user gave up on a check: nothing has changed for the site. */
    fun close(settled: Boolean) {
        val from = visit ?: return
        visit = null
        CookieManager.getInstance().flush()
        if (!settled) return
        CloudflareInterceptor.forgive(from.host)
        returns[from.host] = returnsFrom(from.host) + 1
    }
}

/** Address and browser identity of a source's site. */
class SiteLink(val url: String, val userAgent: String?) {
    fun open() = SiteDoor.open(url, userAgent)

    /** Another page of the same site. */
    fun page(url: String) = SiteLink(url, userAgent)

    companion object {
        /** Extensions compute these values with their own code: whatever goes wrong there, there is simply no link. */
        private fun of(url: () -> String, userAgent: () -> String?): SiteLink? =
            runCatching { url() }.getOrNull()?.takeIf { it.toHttpUrlOrNull() != null }?.let { SiteLink(it, runCatching { userAgent() }.getOrNull()) }

        fun of(source: Source?): SiteLink? =
            (source as? HttpSource)?.let { s -> of({ s.getHomeUrl() }, { s.headers["User-Agent"] }) }

        fun of(source: AnimeSource?): SiteLink? =
            (source as? AnimeHttpSource)?.let { s -> of({ s.getHomeUrl() }, { s.headers["User-Agent"] }) }
    }
}

package eu.kanade.tachiyomi.network

import android.content.Context
import android.webkit.CookieManager
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Desktop version of Sumika's NetworkHelper: same public API. Cookies live in memory; those of a
 * passed check come from the app at every start. No disk cache: extensions may not write files.
 */
@Suppress("UNUSED_PARAMETER")
class NetworkHelper(private val context: Context, private val userAgent: () -> String) {

    val cookieJar: CookieJar = MemoryCookieJar()

    init {
        CookieManager.attach(SharedCookies(cookieJar))
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(2, TimeUnit.MINUTES)
            .addInterceptor(UncaughtExceptionInterceptor())
            .addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))
            .addInterceptor(CloudflareInterceptor(::defaultUserAgentProvider))
            .build()
    }

    @Deprecated("The regular client handles Cloudflare by default")
    @Suppress("unused")
    val cloudflareClient: OkHttpClient get() = client

    fun defaultUserAgentProvider(): String = userAgent().trim()
}

/** Android's CookieManager over the same cookies the requests use. */
private class SharedCookies(private val jar: CookieJar) : CookieManager() {
    override fun getCookie(url: String): String? =
        url.toHttpUrlOrNull()?.let(jar::loadForRequest)?.takeIf { it.isNotEmpty() }?.joinToString("; ") { "${it.name}=${it.value}" }

    override fun setCookie(url: String, value: String) {
        val at = url.toHttpUrlOrNull() ?: "https://$url".toHttpUrlOrNull() ?: return
        Cookie.parse(at, value)?.let { jar.saveFromResponse(at, listOf(it)) }
    }
}

private class MemoryCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, MutableMap<String, Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        cookies.forEach { c -> store.getOrPut(c.domain) { ConcurrentHashMap() }["${c.name}|${c.path}"] = c }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        return store.values.flatMap { it.values }.filter { it.expiresAt > now && it.matches(url) }
    }
}

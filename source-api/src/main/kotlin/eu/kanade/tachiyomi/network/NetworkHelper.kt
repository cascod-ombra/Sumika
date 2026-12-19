package eu.kanade.tachiyomi.network

import android.content.Context
import android.webkit.CookieManager
import okhttp3.Cache
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.brotli.BrotliInterceptor
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Client HTTP comune che le estensioni ricevono da [eu.kanade.tachiyomi.source.online.HttpSource.network]
 * o da `Injekt.get<NetworkHelper>()`. I cookie stanno nel CookieManager di Android, così sono gli stessi
 * della WebView quando un sito chiede una verifica.
 */
class NetworkHelper(context: Context, private val userAgent: () -> String) {

    val cookieJar: CookieJar = WebViewCookieJar()

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .cache(Cache(File(context.cacheDir, "network_cache"), 5L * 1024 * 1024))
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(2, TimeUnit.MINUTES)
            .addInterceptor(BrotliInterceptor)
            .addInterceptor { chain ->
                val request = chain.request()
                if (request.header("User-Agent") != null) {
                    chain.proceed(request)
                } else {
                    chain.proceed(request.newBuilder().header("User-Agent", defaultUserAgentProvider()).build())
                }
            }
            .build()
    }

    @Deprecated("The regular client handles Cloudflare by default")
    @Suppress("unused")
    val cloudflareClient: OkHttpClient get() = client

    fun defaultUserAgentProvider(): String = userAgent().trim()
}

/** CookieJar sopra il CookieManager di Android. */
private class WebViewCookieJar : CookieJar {
    private val manager: CookieManager by lazy { CookieManager.getInstance() }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val key = url.toString()
        cookies.forEach { manager.setCookie(key, it.toString()) }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val header = manager.getCookie(url.toString()) ?: return emptyList()
        return header.split(";").mapNotNull { Cookie.parse(url, it.trim()) }
    }
}

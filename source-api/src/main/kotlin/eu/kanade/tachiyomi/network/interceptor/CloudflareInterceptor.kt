package eu.kanade.tachiyomi.network.interceptor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Supera la verifica anti-bot di Cloudflare: se un sito risponde con la pagina di verifica, la apre
 * in una WebView invisibile con lo stesso User-Agent, aspetta il cookie `cf_clearance` e ripete la
 * richiesta. I cookie stanno nel CookieManager di Android, condiviso con il client HTTP.
 * One check at a time per site: the other requests that ran into it wait and use the same cookie.
 * Le estensioni Keiyoushi ne controllano la presenza per nome di classe: il nome non va cambiato.
 */
class CloudflareInterceptor(
    private val context: Context,
    private val userAgent: () -> String,
) : Interceptor {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url.toString()
        val sent = cookieValue(url)
        val response = chain.proceed(request)
        if (!isChallenge(response)) return response
        response.close()

        val passed = checks.pass(
            site = request.url.host,
            page = request.method + request.url.encodedPath,
            sent = sent,
            cookie = { cookieValue(url) },
            canceled = { chain.call().isCanceled() },
        ) { before -> solve(request, before) { chain.call().isCanceled() } }
        if (!passed) throw IOException("Cloudflare: verification did not finish, open the site in WebView")
        return chain.proceed(request)
    }

    private fun isChallenge(response: Response): Boolean =
        response.code in CHALLENGE_CODES &&
            response.header("Server").orEmpty().startsWith("cloudflare", ignoreCase = true) &&
            (response.header("cf-mitigated") == "challenge" || response.peekBody(64 * 1024).string().contains("challenge-platform"))

    private fun cookieValue(url: String): String? =
        CookieManager.getInstance().getCookie(url)?.split(";")
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("cf_clearance=") }

    @SuppressLint("SetJavaScriptEnabled")
    private fun solve(request: Request, before: String?, canceled: () -> Boolean): Boolean {
        val url = request.url.toString()
        val done = CountDownLatch(1)
        var webView: WebView? = null
        val headers = request.headers.toMultimap()
            .filterKeys { !it.equals("User-Agent", true) && !it.equals("Cookie", true) }
            .mapValues { it.value.joinToString(",") }

        mainHandler.post {
            webView = WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = request.header("User-Agent") ?: userAgent()
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, finishedUrl: String) {
                        val now = cookieValue(url)
                        if (now != null && now != before) done.countDown()
                    }
                }
                loadUrl(url, headers)
            }
        }

        // Il cookie può arrivare dopo onPageFinished (redirect interni): controllo anche a intervalli.
        var solved = false
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (System.currentTimeMillis() < deadline && !canceled()) {
            if (done.await(1, TimeUnit.SECONDS)) {
                solved = true
                break
            }
            val now = cookieValue(url)
            if (now != null && now != before) {
                solved = true
                break
            }
        }
        mainHandler.post {
            webView?.run {
                stopLoading()
                destroy()
            }
        }
        CookieManager.getInstance().flush()
        return solved
    }

    private companion object {
        /** Shared by every client: extensions build their own from this one. */
        val checks = SiteChecks()
        val CHALLENGE_CODES = setOf(403, 503)
        const val TIMEOUT_MS = 30_000L
    }
}

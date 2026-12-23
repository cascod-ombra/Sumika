package eu.kanade.tachiyomi.network.interceptor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import eu.kanade.tachiyomi.network.SiteCheck
import eu.kanade.tachiyomi.network.SiteCheckException
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Supera la verifica anti-bot di Cloudflare: se un sito risponde con la pagina di verifica, la apre
 * in una WebView invisibile con lo stesso User-Agent, aspetta il cookie `cf_clearance` e ripete la
 * richiesta. I cookie stanno nel CookieManager di Android, condiviso con il client HTTP.
 * One check at a time per site: the other requests that ran into it wait and use the same cookie.
 * A check that wants a tap cannot pass unseen: it fails with a [SiteCheckException], and the app shows the page.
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
        val challenge = challengeOf(response) ?: return response
        response.close()

        val passed = checks.pass(
            site = request.url.host,
            page = request.method + request.url.encodedPath,
            sent = sent,
            cookie = { cookieValue(url) },
            canceled = { chain.call().isCanceled() },
        ) { before -> !challenge.wantsTap && solve(request, before) { chain.call().isCanceled() } }
        if (!passed) {
            if (chain.call().isCanceled()) throw IOException("Canceled")
            throw SiteCheck.ask(SiteCheck(request.url.host, url, pageHeaders(request), request.header("User-Agent") ?: userAgent()))
        }
        return chain.proceed(request)
    }

    private class Challenge(val wantsTap: Boolean)

    private fun challengeOf(response: Response): Challenge? {
        if (response.code !in CHALLENGE_CODES) return null
        if (!response.header("Server").orEmpty().startsWith("cloudflare", ignoreCase = true)) return null
        val page = runCatching { response.peekBody(64 * 1024).string() }.getOrDefault("")
        if (response.header("cf-mitigated") != "challenge" && "challenge-platform" !in page) return null
        return Challenge(wantsTap = asksForTap(page))
    }

    private fun cookieValue(url: String): String? =
        CookieManager.getInstance().getCookie(url)?.split(";")
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("cf_clearance=") }

    @SuppressLint("SetJavaScriptEnabled")
    private fun solve(request: Request, before: String?, canceled: () -> Boolean): Boolean {
        val url = request.url.toString()
        val done = CountDownLatch(1)
        val gone = AtomicBoolean(false)
        var webView: WebView? = null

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

                    // Left alone, a page that crashes or takes too much memory would close the whole app.
                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        gone.set(true)
                        return true
                    }
                }
                loadUrl(url, pageHeaders(request))
            }
        }

        // Il cookie può arrivare dopo onPageFinished (redirect interni): controllo anche a intervalli.
        var solved = false
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (System.currentTimeMillis() < deadline && !canceled() && !gone.get()) {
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

    private fun pageHeaders(request: Request): Map<String, String> = request.headers.toMultimap()
        .filterKeys { !it.equals("User-Agent", true) && !it.equals("Cookie", true) }
        .mapValues { it.value.joinToString(",") }

    companion object {
        /** Shared by every client: extensions build their own from this one. */
        private val checks = SiteChecks()
        private val CHALLENGE_CODES = setOf(403, 503)

        /** Checks that pass by themselves take a few seconds. Longer than this, the user is better served by seeing the page. */
        private const val TIMEOUT_MS = 15_000L

        /** The user has been on [host]'s page: requests may try again at once. */
        fun forgive(host: String) = checks.forgive(host)
    }
}

private val TAP_CHECK = Regex("""cType\s*:\s*['"]interactive""")

/** Cloudflare writes in its page which kind of check it is; this kind always waits for the user. */
internal fun asksForTap(page: String): Boolean = TAP_CHECK.containsMatchIn(page)

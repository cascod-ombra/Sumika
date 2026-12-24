package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Has the class name Keiyoushi extensions look for in the client. It only recognises a Cloudflare
 * challenge and reports it: "SITE_CHECK <address> [browser name, if the extension uses its own]". The
 * app then lets the person pass it in a browser window and starts the host again with the cookies.
 */
class CloudflareInterceptor(private val userAgent: () -> String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val challenged = response.code in setOf(403, 503) &&
            response.header("Server").orEmpty().startsWith("cloudflare", ignoreCase = true) &&
            (response.header("cf-mitigated") == "challenge" || response.peekBody(4096).string().contains("challenge-platform"))
        if (challenged) {
            response.close()
            // As it was really sent: extensions add their own headers after this point.
            val request = response.request
            // A browser window can only open a page, not repeat a form or a script's request.
            val page = if (request.method == "GET") request.url else request.url.resolve("/") ?: request.url
            val agent = request.header("User-Agent").orEmpty().trim()
            throw IOException("SITE_CHECK $page ${if (agent == userAgent()) "" else agent}".trim())
        }
        return response
    }
}

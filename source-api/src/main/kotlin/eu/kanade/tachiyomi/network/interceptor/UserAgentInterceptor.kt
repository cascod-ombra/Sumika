package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Mette lo User-Agent predefinito alle richieste che non ne hanno uno. Le estensioni Keiyoushi ne
 * controllano la presenza per nome di classe: il nome non va cambiato.
 */
class UserAgentInterceptor(private val userAgent: () -> String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!request.header("User-Agent").isNullOrEmpty()) return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("User-Agent", userAgent()).build())
    }
}

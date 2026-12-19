package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Primo intercettore del client: trasforma qualsiasi eccezione in IOException, così un errore in
 * un'estensione fa fallire la richiesta invece di chiudere l'app. Le estensioni Keiyoushi ne
 * controllano la presenza per nome di classe: il nome non va cambiato.
 */
class UncaughtExceptionInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response = try {
        chain.proceed(chain.request())
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException(e)
    }
}

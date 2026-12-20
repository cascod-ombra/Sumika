package io.github.cascodombra.sumika.image

import android.content.Context
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Path.Companion.toOkioPath
import java.util.concurrent.ConcurrentHashMap

/** Header interno: dice quale sorgente deve scaricare l'immagine. Non arriva mai al sito. */
const val SOURCE_HEADER = "X-Sumika-Source"

/**
 * Scarica copertine e immagini con il client della loro sorgente, così valgono i suoi cookie
 * (per esempio quello di Cloudflare) e i suoi interceptor. Tutte le copertine condividono però un
 * dispatcher più largo: OkHttp di base fa solo 5 richieste per sito alla volta, e una griglia di
 * copertine arriva a ondate.
 */
class SourceCallFactory(
    private val fallback: () -> OkHttpClient,
    /** The client of a manga or anime source, by source id (null = unknown source). */
    private val clientOf: (Long) -> OkHttpClient?,
) : Call.Factory {

    private val dispatcher = Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 12
    }
    private val clients = ConcurrentHashMap<Long, OkHttpClient>()
    private val plain by lazy { fallback().newBuilder().dispatcher(dispatcher).build() }

    override fun newCall(request: Request): Call {
        val id = request.header(SOURCE_HEADER)?.toLongOrNull()
        val clean = request.newBuilder().removeHeader(SOURCE_HEADER).build()
        val sourceClient = id?.let(clientOf)
        val client = if (id == null || sourceClient == null) plain else clients.getOrPut(id) {
            sourceClient.newBuilder().dispatcher(dispatcher).cache(null).build()
        }
        return client.newCall(clean)
    }

    /** Drops cached clients (anime engine released: its sources and class loaders can go). */
    fun forget(ids: Collection<Long>) = ids.forEach { clients.remove(it) }
}

/** Il caricatore di immagini dell'app: cache su disco di 300 MB e dissolvenza breve. */
fun buildImageLoader(context: Context, calls: Call.Factory): ImageLoader =
    ImageLoader.Builder(context)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { calls })) }
        // 15% of the app's memory: covers stay quick without crowding out the reader.
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.15).build() }
        .diskCache {
            DiskCache.Builder()
                .directory(context.cacheDir.resolve("covers").toOkioPath())
                .maxSizeBytes(300L * 1024 * 1024)
                .build()
        }
        .crossfade(150)
        .build()

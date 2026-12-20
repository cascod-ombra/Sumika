package io.github.cascodombra.sumika.image

import android.content.Context
import coil3.SingletonImageLoader
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource

/** Richiesta per una copertina: header della sorgente e il suo client (tramite [SOURCE_HEADER]). */
fun coverRequest(context: Context, source: Source?, url: String?): ImageRequest =
    ImageRequest.Builder(context)
        .data(url)
        .httpHeaders(sourceHeaders(source))
        .build()

fun sourceHeaders(source: Source?): NetworkHeaders {
    val nh = NetworkHeaders.Builder()
    (source as? HttpSource)?.headers?.forEach { (k, v) -> nh[k] = v }
    if (source != null) nh[SOURCE_HEADER] = source.id.toString()
    return nh.build()
}

/**
 * Scarica in anticipo nella cache su disco le copertine che non sono ancora sullo schermo, così
 * scorrendo compaiono subito. Non le decodifica: occupano solo disco.
 */
fun prefetchCovers(context: Context, source: Source, urls: List<String>) {
    val loader = SingletonImageLoader.get(context)
    for (url in urls) {
        loader.enqueue(
            ImageRequest.Builder(context)
                .data(url)
                .httpHeaders(sourceHeaders(source))
                .memoryCachePolicy(CachePolicy.DISABLED)
                .build(),
        )
    }
}

/** Cover of an anime: same routing as manga covers, through the anime source's client. */
fun animeCoverRequest(context: Context, source: eu.kanade.tachiyomi.animesource.AnimeSource?, url: String?): ImageRequest =
    ImageRequest.Builder(context)
        .data(url)
        .httpHeaders(animeSourceHeaders(source))
        .build()

fun animeSourceHeaders(source: eu.kanade.tachiyomi.animesource.AnimeSource?): NetworkHeaders {
    val nh = NetworkHeaders.Builder()
    (source as? eu.kanade.tachiyomi.animesource.online.AnimeHttpSource)?.headers?.forEach { (k, v) -> nh[k] = v }
    if (source != null) nh[SOURCE_HEADER] = source.id.toString()
    return nh.build()
}

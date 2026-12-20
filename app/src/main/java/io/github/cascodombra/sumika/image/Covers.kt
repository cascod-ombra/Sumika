package io.github.cascodombra.sumika.image

import android.content.Context
import coil3.SingletonImageLoader
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource

/** Richiesta per una copertina: file locale con chiave basata su mtime, oppure header della sorgente. */
fun coverRequest(context: Context, source: Source?, url: String?): ImageRequest =
    coverRequestBuilder(context, source, url).build()

fun coverRequestBuilder(context: Context, source: Source?, url: String?): ImageRequest.Builder =
    buildCoverRequestBuilder(context, url) { sourceHeaders(source) }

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
        if (isLocalCoverPath(url)) continue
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
    animeCoverRequestBuilder(context, source, url).build()

fun animeCoverRequestBuilder(
    context: Context,
    source: eu.kanade.tachiyomi.animesource.AnimeSource?,
    url: String?,
): ImageRequest.Builder = buildCoverRequestBuilder(context, url) { animeSourceHeaders(source) }

fun animeSourceHeaders(source: eu.kanade.tachiyomi.animesource.AnimeSource?): NetworkHeaders {
    val nh = NetworkHeaders.Builder()
    (source as? eu.kanade.tachiyomi.animesource.online.AnimeHttpSource)?.headers?.forEach { (k, v) -> nh[k] = v }
    if (source != null) nh[SOURCE_HEADER] = source.id.toString()
    return nh.build()
}

private inline fun buildCoverRequestBuilder(
    context: Context,
    url: String?,
    headers: () -> NetworkHeaders,
): ImageRequest.Builder {
    val builder = ImageRequest.Builder(context)
    if (isLocalCoverPath(url)) {
        val file = localCoverFile(url!!)
        val key = localCoverCacheKey(file.absolutePath, file.lastModified())
        return builder
            .data(file)
            .memoryCacheKey(key)
            .diskCacheKey(key)
    }
    return builder
        .data(url)
        .httpHeaders(headers())
}

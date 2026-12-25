package io.github.cascodombra.sumika.anime.download

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.StreamKey
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadRequest
import io.github.cascodombra.sumika.download.QueueControl
import io.github.cascodombra.sumika.download.QueueEntry
import io.github.cascodombra.sumika.download.retryFailed
import kotlinx.serialization.Serializable

/** Public download state of a single episode exposed by [AnimeDownloads.state]. */
sealed interface EpisodeDownload {
    data class Queued(val progress: Int = 0, val error: String? = null, val paused: Boolean = false) : EpisodeDownload
    data class Done(val bytes: Long) : EpisodeDownload
}

/** Persisted queue entry for an episode waiting to download or currently active. */
@Serializable
data class QueuedEpisode(
    val episodeId: Long,
    val animeId: Long,
    override val error: String? = null,
    /** Of a series in a hidden category, queued by itself: the notification does not name it. */
    val discreet: Boolean = false,
    override val paused: Boolean = false,
    val progress: Int = 0,
) : QueueEntry<QueuedEpisode> {
    override val downloadId get() = episodeId
    override fun withStatus(paused: Boolean, error: String?) = copy(paused = paused, error = error)
}

@Serializable
data class StreamKeyMeta(
    val periodIndex: Int,
    val groupIndex: Int,
    val streamIndex: Int,
) {
    @OptIn(UnstableApi::class)
    fun toStreamKey(): StreamKey = StreamKey(periodIndex, groupIndex, streamIndex)

    companion object {
        @OptIn(UnstableApi::class)
        fun from(key: StreamKey): StreamKeyMeta = StreamKeyMeta(key.periodIndex, key.groupIndex, key.streamIndex)
    }
}

@Serializable
data class DownloadRequestMeta(
    val id: String,
    val uri: String,
    val mime: String? = null,
    val streamKeys: List<StreamKeyMeta> = emptyList(),
    val customCacheKey: String? = null,
) {
    @OptIn(UnstableApi::class)
    fun toDownloadRequest(): DownloadRequest = DownloadRequest.Builder(id, Uri.parse(uri))
        .setMimeType(mime)
        .setStreamKeys(streamKeys.map { it.toStreamKey() })
        .setCustomCacheKey(customCacheKey)
        .build()

    companion object {
        @OptIn(UnstableApi::class)
        fun from(request: DownloadRequest): DownloadRequestMeta = DownloadRequestMeta(
            id = request.id,
            uri = request.uri.toString(),
            mime = request.mimeType,
            streamKeys = request.streamKeys.map { StreamKeyMeta.from(it) },
            customCacheKey = request.customCacheKey,
        )
    }
}

@Serializable
data class SubtitleMeta(
    val path: String,
    val lang: String = "",
    val mime: String,
)

@Serializable
data class AudioTrackMeta(
    val url: String,
    val lang: String = "",
    val mime: String? = null,
    val customCacheKey: String? = null,
)

/**
 * Completed download metadata stored in `filesDir/anime-downloads/meta/<episodeId>.json`.
 * Written only once the video, external audio tracks and subtitle files have all finished.
 */
@Serializable
data class EpisodeDownloadMeta(
    val episodeId: Long,
    val animeId: Long,
    val videoUrl: String,
    val mime: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val request: DownloadRequestMeta,
    val subtitles: List<SubtitleMeta> = emptyList(),
    val audioTracks: List<AudioTrackMeta> = emptyList(),
    val bytes: Long,
    val completedAt: Long,
)

internal fun snapshotProgress(queue: List<QueuedEpisode>, progress: Map<Long, Int>) = queue.map { item ->
    progress[item.episodeId]?.let { item.copy(progress = it.coerceIn(0, 100)) } ?: item
}

/** Appends [episodeIds] for [animeId] while skipping duplicates and already-downloaded episodes. */
internal fun enqueueQueueItems(
    current: List<QueuedEpisode>,
    downloadedIds: Set<Long>,
    animeId: Long,
    episodeIds: List<Long>,
    discreet: Boolean = false,
    automatic: Boolean = false,
    control: QueueControl = QueueControl(),
): List<QueuedEpisode> = control.enqueue(
    current, episodeIds.map { QueuedEpisode(it, animeId, discreet = discreet) }, downloadedIds, automatic,
)

/** Moves a failed episode to the end of the queue with its [errorMessage] so remaining items proceed. */
internal fun moveFailedToEnd(
    current: List<QueuedEpisode>,
    episodeId: Long,
    errorMessage: String,
): List<QueuedEpisode> {
    val failed = current.firstOrNull { it.episodeId == episodeId } ?: return current
    return current.filter { it.episodeId != episodeId } + failed.copy(error = errorMessage)
}

/** Clears the error on [episodeId] while preserving its current position in the queue. */
internal fun clearQueueError(
    current: List<QueuedEpisode>,
    episodeId: Long,
): List<QueuedEpisode> =
    current.retryFailed(episodeId)

/** Clears errors on all queued items while preserving their queue order. */
internal fun clearAllQueueErrors(
    current: List<QueuedEpisode>,
): List<QueuedEpisode> =
    current.retryFailed()

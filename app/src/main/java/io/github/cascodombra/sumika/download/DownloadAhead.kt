package io.github.cascodombra.sumika.download

import android.content.Context
import android.util.Log
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.AnimeEngine
import io.github.cascodombra.sumika.anime.PlayerSettings
import io.github.cascodombra.sumika.data.ChapterEntity
import io.github.cascodombra.sumika.data.Incognito
import io.github.cascodombra.sumika.data.chapterNeighbours
import io.github.cascodombra.sumika.data.dedupeChapters
import io.github.cascodombra.sumika.data.priorityRankMap
import io.github.cascodombra.sumika.local.LocalSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** The next [count] of [list] (newest first, as sources give it) going up from [first], leaving out the ones already [done]. */
internal fun <T> upNext(list: List<T>, first: Int, count: Int, done: (T) -> Boolean): List<T> =
    if (first !in list.indices || count <= 0) emptyList()
    else (first downTo 0).asSequence().map { list[it] }.filterNot(done).take(count).toList()

/** The chapters the reader would open after [currentId], in that order: it skips duplicates of other groups when the reader does. */
internal fun chaptersAhead(chapters: List<ChapterEntity>, currentId: Long, ranks: Map<String, Int>, skipDuplicates: Boolean, count: Int): List<ChapterEntity> {
    val next = chapterNeighbours(chapters, currentId, ranks, skipDuplicates).first ?: return emptyList()
    val shown = dedupeChapters(chapters, ranks, skipDuplicates)
    return upNext(shown, shown.indexOfFirst { it.id == next.id }, count) { it.read }
}

/**
 * While something of the library is being read or watched, the next ones go in the download queue, so that going on
 * does not need the network. Never called in incognito, where nothing must be left behind.
 */
internal object DownloadAhead {
    private const val TAG = "DownloadAhead"
    /** Opening a chapter by mistake, or skipping through several, downloads nothing. */
    const val READ_FOR_MS = 5_000L
    const val WATCHED_FOR_MS = 60_000L
    /** A stream comes first: downloads wait until the network keeps up with it. The player never holds much more than this. */
    const val STREAM_READY_MS = AnimeEngine.MIN_BUFFER_MS.toLong()

    /** Asked for once while the app runs: one that was cancelled or deleted by hand does not come back at the next chapter. */
    private val askedChapters: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val askedEpisodes: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    suspend fun manga(context: Context, mangaId: Long, chapterId: Long) = quietly {
        val app = context.applicationContext as SumikaApplication
        val count = AppPrefs.downloadAhead(app)
        if (count <= 0) return@quietly
        val db = app.library.db
        val m = db.manga().get(mangaId) ?: return@quietly
        // Without its extension every one of them would only fail.
        if (!m.favorite || m.source == LocalSource.ID || app.library.source(m.source) == null) return@quietly
        val skip = AppPrefs.skipDuplicates(app, mangaId)
        val ranks = if (skip) priorityRankMap(db.scanlatorPriorities().list(mangaId)) else emptyMap()
        val ahead = chaptersAhead(db.chapters().list(mangaId), chapterId, ranks, skip, count).filter { it.id !in askedChapters }
        if (ahead.isEmpty()) return@quietly
        val discreet = mangaId in AutoDownload.hiddenManga(db)
        app.downloads.enqueue(ahead.map { DownloadItem(it.id, m.id, m.title, it.name, sourceId = m.source, discreet = discreet) }, automatic = true)
        val ids = ahead.map { it.id }
        askedChapters += ids
        // Automatic downloads must not ask for them again either, once they are cancelled.
        if (m.autoDownload > 0) db.chapters().setAutoQueued(ids)
    }

    /** The same for the anime side, whose [engine] the player keeps awake. */
    suspend fun anime(context: Context, engine: AnimeEngine, animeId: Long, episodeId: Long) = quietly {
        val app = context.applicationContext as SumikaApplication
        val count = PlayerSettings.downloadAhead(app)
        if (count <= 0) return@quietly
        val db = app.library.db
        val a = db.anime().get(animeId) ?: return@quietly
        if (!a.favorite || engine.library.source(a.source) == null) return@quietly
        val list = db.episodes().list(animeId)
        val ahead = upNext(list, list.indexOfFirst { it.id == episodeId } - 1, count) { it.seen }.map { it.id }.filter { it !in askedEpisodes }
        if (ahead.isEmpty()) return@quietly
        engine.downloads.enqueue(animeId, ahead, discreet = animeId in AutoDownload.hiddenAnime(db), automatic = true)
        askedEpisodes += ahead
        if (a.autoDownload > 0) db.episodes().setAutoQueued(ahead)
    }

    /** Reading and watching go on whatever happens here. */
    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            // Incognito may have started since the page asked.
            if (!Incognito.on) withContext(Dispatchers.IO) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Next ones not queued", e)
        }
    }
}

package io.github.cascodombra.sumika.download

import android.content.Context
import android.util.Log
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.AnimeEngine
import io.github.cascodombra.sumika.data.SumikaDatabase
import io.github.cascodombra.sumika.data.hiddenOnlySeries
import io.github.cascodombra.sumika.data.normalizeScanlator
import io.github.cascodombra.sumika.data.priorityRankMap
import io.github.cascodombra.sumika.local.LocalSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One chapter or episode of a series with automatic downloads. */
internal data class AutoItem(
    val id: Long,
    val number: Float,
    /** Place in the source's list: the higher, the older. */
    val order: Int,
    /** Preference of the group that made it: the lower, the better. */
    val rank: Int = Int.MAX_VALUE,
    /** Read or watched. */
    val done: Boolean = false,
    /** Automatic downloads saw to it already. */
    val handled: Boolean = false,
    /** Downloaded or in the queue. */
    val stored: Boolean = false,
    /** Found after automatic downloads were turned on. */
    val fresh: Boolean = false,
)

/** What to [download] now, oldest first, and what is [settled]: read, downloaded by hand, or there already from another group. */
internal data class AutoPick(val download: List<Long>, val settled: List<Long>)

/**
 * Chooses among the [items] of one series. Each number is taken once, from the best group. With [keep] above 0 no
 * more than that many downloaded by themselves wait to be read: the others stay for a later check, when some have
 * been read. Failed ones count too: a source that does not answer must not fill the queue at every check.
 * Nothing is ever deleted to make room.
 */
internal fun pickAutomatic(items: List<AutoItem>, keep: Int): AutoPick {
    // Once settled it stays so: deleting what was downloaded by hand must not make it come back by itself.
    val (settled, fresh) = items.filter { it.fresh && !it.handled }.partition { it.done || it.stored }
    if (fresh.isEmpty()) return AutoPick(emptyList(), settled.map { it.id })
    val have = items.filter { it.number >= 0f && (it.done || it.handled || it.stored) }.mapTo(HashSet()) { it.number }
    val (again, wanted) = fresh.partition { it.number in have }
    val room = if (keep <= 0) Int.MAX_VALUE else (keep - items.count { it.handled && it.stored && !it.done }).coerceAtLeast(0)
    val best = wanted.groupBy { if (it.number >= 0f) it.number else it }
        .map { (_, same) -> same.minWith(compareBy({ it.rank }, { it.order })) }
        .sortedByDescending { it.order }
        .take(room)
    return AutoPick(best.map { it.id }, (settled + again).map { it.id })
}

/**
 * New chapters and episodes of the series the user chose go in the download queue by themselves. It works on what the
 * library checks found and never asks the sites anything itself; the downloads follow the rules in Settings › Downloads.
 */
internal object AutoDownload {
    private const val TAG = "AutoDownload"
    private val lock = Mutex()

    /** After a check of the whole library, or of [only] one series. */
    suspend fun manga(context: Context, only: Long? = null) = quietly {
        val app = context.applicationContext as SumikaApplication
        val db = app.library.db
        val series = db.manga().autoDownloadsOnce().filter { (only == null || it.id == only) && it.source != LocalSource.ID }
        if (series.isEmpty()) return@quietly
        val hidden = hiddenManga(db)
        val keep = AppPrefs.autoDownloadKeep(context)
        for (m in series) {
            val stored = app.downloads.downloaded.value + app.downloads.queue.value.map { it.chapterId }
            val chapters = db.chapters().list(m.id)
            val ranks = priorityRankMap(db.scanlatorPriorities().list(m.id))
            val pick = pickAutomatic(
                chapters.map {
                    AutoItem(
                        it.id, it.number, it.sourceOrder, ranks[normalizeScanlator(it.scanlator)] ?: Int.MAX_VALUE, it.read, it.autoQueued,
                        it.id in stored, it.dateFetch >= m.autoDownload && it.dateFetch > m.dateAdded,
                    )
                },
                keep,
            )
            val byId = chapters.associateBy { it.id }
            app.downloads.enqueue(
                pick.download.mapNotNull(byId::get).map { DownloadItem(it.id, m.id, m.title, it.name, sourceId = m.source, discreet = m.id in hidden) },
                automatic = true,
            )
            // After the queue has them: stopped in between, they are asked for again and the queue knows them already.
            (pick.download + pick.settled).chunked(500).forEach { db.chapters().setAutoQueued(it) }
        }
    }

    /** The same for the anime side, whose [engine] the caller keeps awake. */
    suspend fun anime(context: Context, engine: AnimeEngine, only: Long? = null) = quietly {
        val app = context.applicationContext as SumikaApplication
        val db = app.library.db
        val series = db.anime().autoDownloadsOnce().filter { only == null || it.id == only }
        if (series.isEmpty()) return@quietly
        val hidden = hiddenAnime(db)
        val keep = AppPrefs.autoDownloadKeep(context)
        for (a in series) {
            // Every state counts: downloaded, waiting, failed.
            val stored = engine.downloads.state.value.keys
            val pick = pickAutomatic(
                db.episodes().list(a.id).map {
                    AutoItem(
                        it.id, it.number, it.sourceOrder, Int.MAX_VALUE, it.seen, it.autoQueued,
                        it.id in stored, it.dateFetch >= a.autoDownload && it.dateFetch > a.dateAdded,
                    )
                },
                keep,
            )
            engine.downloads.enqueue(a.id, pick.download, discreet = a.id in hidden, automatic = true)
            (pick.download + pick.settled).chunked(500).forEach { db.episodes().setAutoQueued(it) }
        }
    }

    /** Series that notifications must not name. */
    suspend fun hiddenManga(db: SumikaDatabase): Set<Long> = hiddenOnlySeries(
        db.categories().linksOnce(), db.categories().allOnce().filter { it.hidden }.mapTo(HashSet()) { it.id }, { it.mangaId }, { it.categoryId },
    )

    suspend fun hiddenAnime(db: SumikaDatabase): Set<Long> = hiddenOnlySeries(
        db.animeCategories().linksOnce(), db.animeCategories().allOnce().filter { it.hidden }.mapTo(HashSet()) { it.id }, { it.animeId }, { it.categoryId },
    )

    /** A problem here must not turn a check that went well into a failed one: the next check tries again. */
    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            lock.withLock { withContext(Dispatchers.IO) { block() } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Automatic downloads not queued", e)
        }
    }
}

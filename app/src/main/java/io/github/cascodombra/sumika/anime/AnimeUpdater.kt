package io.github.cascodombra.sumika.anime

import io.github.cascodombra.sumika.data.EpisodeUpdateRow
import io.github.cascodombra.sumika.data.SourceTrouble
import io.github.cascodombra.sumika.data.UpdatePlan
import io.github.cascodombra.sumika.data.UpdateRun
import io.github.cascodombra.sumika.data.backgroundPlan
import io.github.cascodombra.sumika.data.detailsDue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

data class AnimeUpdateProgress(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val lastRunAt: Long = 0,
    val found: List<EpisodeUpdateRow> = emptyList(),
    val failed: List<String> = emptyList(),
)

/** Checks the anime in the library for new episodes (same rules as the manga updater). */
class AnimeUpdater(private val library: AnimeLibrary, private val context: android.content.Context, private val engine: AnimeEngine) {
    private val halfway = UpdateRun(context, UpdateRun.ANIME)
    private val mutex = Mutex()
    private val _progress = MutableStateFlow(AnimeUpdateProgress())
    val progress: StateFlow<AnimeUpdateProgress> = _progress

    suspend fun run(
        skipCompleted: Boolean,
        background: Boolean = false,
        quietLessOften: Boolean = false,
        /** Only the series with automatic downloads: for a side checked just because of them. */
        onlyAutomatic: Boolean = false,
    ): AnimeUpdateProgress = mutex.withLock {
        val now = System.currentTimeMillis()
        val all = library.favoritesOnce().filter { !(skipCompleted && it.status == COMPLETED) && (!onlyAutomatic || it.autoDownload > 0) }
        val plan = if (!background) UpdatePlan(all, now) else {
            backgroundPlan(all, { it.id }, { it.lastRefresh }, library.newestReleases(now), quietLessOften, halfway.interrupted(now), now)
        }
        val started = plan.startedAt
        val items = plan.series
        val trouble = SourceTrouble(enabled = background)
        if (background) halfway.begin(started)
        _progress.value = AnimeUpdateProgress(running = true, total = items.size, lastRunAt = _progress.value.lastRunAt)
        try {
            val failed = mutableListOf<String>()
            val gate = Semaphore(3)
            coroutineScope {
                items.map { anime ->
                    async {
                        gate.withPermit {
                            try {
                                if (trouble.givenUp(anime.source)) throw java.io.IOException("Site not answering")
                                library.refresh(anime.id, withDetails = !background || detailsDue(anime.id, anime.lastRefresh, now))
                                trouble.worked(anime.source)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: io.github.cascodombra.sumika.data.EmptySourceList) {
                                // Perhaps only this series was taken down: the site did answer.
                                synchronized(failed) { failed += anime.title }
                                trouble.worked(anime.source)
                            } catch (_: Throwable) {
                                synchronized(failed) { failed += anime.title }
                                trouble.failed(anime.source)
                            }
                            _progress.update { it.copy(done = it.done + 1) }
                        }
                    }
                }.awaitAll()
            }
            val result = AnimeUpdateProgress(
                running = false, done = items.size, total = items.size, lastRunAt = started,
                found = library.foundSince(if (background) halfway.announceFrom(started) else started), failed = failed,
            )
            halfway.end()
            if (!background) halfway.announced()
            _progress.value = result
            io.github.cascodombra.sumika.download.AutoDownload.anime(context, engine)
            result
        } finally {
            _progress.update { if (it.running) it.copy(running = false) else it }
        }
    }

    private companion object {
        const val COMPLETED = 2
    }
}

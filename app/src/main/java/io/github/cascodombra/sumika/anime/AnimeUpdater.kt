package io.github.cascodombra.sumika.anime

import io.github.cascodombra.sumika.data.EpisodeUpdateRow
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
class AnimeUpdater(private val library: AnimeLibrary, context: android.content.Context) {
    private val halfway = UpdateRun(context, "anime")
    private val mutex = Mutex()
    private val _progress = MutableStateFlow(AnimeUpdateProgress())
    val progress: StateFlow<AnimeUpdateProgress> = _progress

    suspend fun run(
        skipCompleted: Boolean,
        background: Boolean = false,
        quietLessOften: Boolean = false,
    ): AnimeUpdateProgress = mutex.withLock {
        val now = System.currentTimeMillis()
        val all = library.favoritesOnce().filter { !(skipCompleted && it.status == COMPLETED) }
        val plan = if (!background) UpdatePlan(all, now) else {
            backgroundPlan(all, { it.id }, { it.lastRefresh }, library.newestReleases(now), quietLessOften, halfway.interrupted(now), now)
        }
        val started = plan.since
        val items = plan.series
        if (background) halfway.begin(started)
        _progress.value = AnimeUpdateProgress(running = true, total = items.size, lastRunAt = _progress.value.lastRunAt)
        val failed = mutableListOf<String>()
        val gate = Semaphore(3)
        coroutineScope {
            items.map { anime ->
                async {
                    gate.withPermit {
                        try {
                            library.refresh(anime.id, withDetails = !background || detailsDue(anime.id, anime.lastRefresh, now))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            synchronized(failed) { failed += anime.title }
                        }
                        _progress.update { it.copy(done = it.done + 1) }
                    }
                }
            }.awaitAll()
        }
        val result = AnimeUpdateProgress(
            running = false, done = items.size, total = items.size, lastRunAt = started,
            found = library.foundSince(started), failed = failed,
        )
        halfway.end()
        _progress.value = result
        result
    }

    private companion object {
        const val COMPLETED = 2
    }
}

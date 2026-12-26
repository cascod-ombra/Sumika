package io.github.cascodombra.sumika.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** Progress of a library update, shown under the Library button while it runs. */
data class UpdateProgress(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val lastRunAt: Long = 0,
    val found: List<UpdateRow> = emptyList(),
    val failed: List<String> = emptyList(),
)

/**
 * Checks every library series for new chapters. Used both by the Library button and by the periodic
 * background job; a second call while one is running waits for it instead of doubling the traffic.
 *
 * The button always asks about everything. The background job saves battery and data: only the chapter
 * list on most days, series with nothing new for months less often ([quietLessOften]), and after an
 * interruption only what was left.
 */
class LibraryUpdater(private val library: Library, private val context: android.content.Context) {
    private val halfway = UpdateRun(context, UpdateRun.MANGA)
    private val mutex = Mutex()
    private val _progress = MutableStateFlow(UpdateProgress())
    val progress: StateFlow<UpdateProgress> = _progress.asStateFlow()

    suspend fun run(
        skipCompleted: Boolean = false,
        background: Boolean = false,
        quietLessOften: Boolean = false,
        /** Only the series with automatic downloads: for a side checked just because of them. */
        onlyAutomatic: Boolean = false,
    ): UpdateProgress = mutex.withLock {
        val now = System.currentTimeMillis()
        val all = library.favoritesOnce().filter { (!skipCompleted || it.status != STATUS_COMPLETED) && (!onlyAutomatic || it.autoDownload > 0) }
        val plan = if (!background) UpdatePlan(all, now) else {
            backgroundPlan(all, { it.id }, { it.lastRefresh }, library.newestReleases(now), quietLessOften, halfway.interrupted(now), now)
        }
        val started = plan.startedAt
        val series = plan.series
        val trouble = SourceTrouble(enabled = background)
        if (background) halfway.begin(started)
        _progress.value = UpdateProgress(running = true, total = series.size, lastRunAt = _progress.value.lastRunAt)
        try {
            val failed = java.util.Collections.synchronizedList(ArrayList<String>())
            // Three at a time: fast enough, and gentle with the sites.
            val gate = Semaphore(3)
            coroutineScope {
                series.map { manga ->
                    async {
                        gate.withPermit {
                            try {
                                if (trouble.givenUp(manga.source)) throw java.io.IOException("Site not answering")
                                library.refresh(manga.id, withDetails = !background || detailsDue(manga.id, manga.lastRefresh, now))
                                trouble.worked(manga.source)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: EmptySourceList) {
                                // Perhaps only this series was taken down: the site did answer.
                                failed += manga.title
                                trouble.worked(manga.source)
                            } catch (_: Throwable) {
                                failed += manga.title
                                trouble.failed(manga.source)
                            } finally {
                                _progress.update { it.copy(done = it.done + 1) }
                            }
                        }
                    }
                }.awaitAll()
            }
            val result = UpdateProgress(
                running = false,
                done = series.size,
                total = series.size,
                lastRunAt = started,
                found = library.foundSince(if (background) halfway.announceFrom(started) else started),
                failed = failed.toList(),
            )
            halfway.end()
            // Checked by hand: the user has the result on screen. In the background the job announces it.
            if (!background) halfway.announced()
            _progress.value = result
            io.github.cascodombra.sumika.download.AutoDownload.manga(context)
            result
        } finally {
            // Cut short: without this the button would stay disabled until the app is restarted.
            _progress.update { if (it.running) it.copy(running = false) else it }
        }
    }

    private companion object {
        const val STATUS_COMPLETED = 2
    }
}

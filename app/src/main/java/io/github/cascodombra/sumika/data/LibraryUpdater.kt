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
 */
class LibraryUpdater(private val library: Library) {
    private val mutex = Mutex()
    private val _progress = MutableStateFlow(UpdateProgress())
    val progress: StateFlow<UpdateProgress> = _progress.asStateFlow()

    suspend fun run(skipCompleted: Boolean = false): UpdateProgress = mutex.withLock {
        val started = System.currentTimeMillis()
        val series = library.favoritesOnce().filter { !skipCompleted || it.status != STATUS_COMPLETED }
        _progress.value = UpdateProgress(running = true, total = series.size, lastRunAt = _progress.value.lastRunAt)
        val failed = java.util.Collections.synchronizedList(ArrayList<String>())
        // Three at a time: fast enough, and gentle with the sites.
        val gate = Semaphore(3)
        coroutineScope {
            series.map { manga ->
                async {
                    gate.withPermit {
                        try {
                            library.refresh(manga.id)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            failed += manga.title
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
            found = library.foundSince(started),
            failed = failed.toList(),
        )
        _progress.value = result
        result
    }

    private companion object {
        const val STATUS_COMPLETED = 2
    }
}

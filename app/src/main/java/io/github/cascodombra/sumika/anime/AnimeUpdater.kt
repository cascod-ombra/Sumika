package io.github.cascodombra.sumika.anime

import io.github.cascodombra.sumika.data.EpisodeUpdateRow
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
class AnimeUpdater(private val library: AnimeLibrary) {
    private val mutex = Mutex()
    private val _progress = MutableStateFlow(AnimeUpdateProgress())
    val progress: StateFlow<AnimeUpdateProgress> = _progress

    suspend fun run(skipCompleted: Boolean): AnimeUpdateProgress = mutex.withLock {
        val started = System.currentTimeMillis()
        val items = library.favoritesOnce().filter { !(skipCompleted && it.status == COMPLETED) }
        _progress.value = AnimeUpdateProgress(running = true, total = items.size, lastRunAt = _progress.value.lastRunAt)
        val failed = mutableListOf<String>()
        val gate = Semaphore(3)
        coroutineScope {
            items.map { anime ->
                async {
                    gate.withPermit {
                        runCatching { library.refresh(anime.id) }.onFailure { synchronized(failed) { failed += anime.title } }
                        _progress.value = _progress.value.copy(done = _progress.value.done + 1)
                    }
                }
            }.awaitAll()
        }
        val result = AnimeUpdateProgress(
            running = false, done = items.size, total = items.size, lastRunAt = started,
            found = library.foundSince(started), failed = failed,
        )
        _progress.value = result
        result
    }

    private companion object {
        const val COMPLETED = 2
    }
}

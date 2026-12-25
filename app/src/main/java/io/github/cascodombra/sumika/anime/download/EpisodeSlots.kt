package io.github.cascodombra.sumika.anime.download

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient

internal fun attemptCanRun(job: Job?, item: QueuedEpisode?) = job?.isActive == true && item?.canRun == true

/** A slot belongs to the old attempt until all its children have stopped writing. */
internal suspend fun drainEpisodes(
    parallel: Int,
    changed: Channel<Unit>,
    candidates: () -> List<QueuedEpisode>,
    run: suspend (QueuedEpisode) -> Unit,
) = coroutineScope {
    val jobs = mutableMapOf<Long, Job>()
    while (true) {
        ensureActive()
        jobs.entries.removeAll { it.value.isCompleted }
        for (item in candidates()) {
            if (jobs.size >= parallel.coerceIn(1, 3)) break
            if (!item.canRun || item.episodeId in jobs) continue
            val job = launch(Dispatchers.IO, start = CoroutineStart.LAZY) { run(item) }
            jobs[item.episodeId] = job
            job.invokeOnCompletion { changed.trySend(Unit) }
            job.start()
        }
        if (jobs.isEmpty()) break
        changed.receive()
    }
}

/** Media3 and the range/subtitle probes may be blocked in a read when their coroutine is cancelled. */
@OptIn(InternalCoroutinesApi::class)
internal fun OkHttpClient.forAttempt(job: Job, stopDownloaders: () -> Unit): OkHttpClient {
    val calls = ConcurrentHashMap.newKeySet<Call>()
    job.invokeOnCompletion(onCancelling = true) { cause ->
        if (cause != null) {
            calls.forEach { it.cancel() }
            stopDownloaders()
        }
    }
    return newBuilder().eventListener(object : EventListener() {
        override fun callStart(call: Call) {
            calls.add(call)
            if (!job.isActive) call.cancel()
        }

        override fun callEnd(call: Call) { calls.remove(call) }
        override fun callFailed(call: Call, ioe: IOException) { calls.remove(call) }
    }).build()
}

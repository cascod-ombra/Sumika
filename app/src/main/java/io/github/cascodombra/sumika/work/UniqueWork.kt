package io.github.cascodombra.sumika.work

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.concurrent.Executors

/**
 * Network constraint for downloads. "Only on Wi-Fi" means a network that is not metered: a Wi-Fi
 * network marked as metered (phone hotspot, 4G/5G router) counts as mobile data and is skipped.
 */
internal fun downloadConstraints(unmeteredOnly: Boolean): Constraints = Constraints.Builder()
    .setRequiredNetworkType(if (unmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
    .build()

/** What to do with a unique one-time download job, given the states of the work already under that name. */
internal fun uniqueWorkPolicy(states: List<WorkInfo.State>, restartRunning: Boolean): ExistingWorkPolicy? {
    val unfinished = states.filterNot { it.isFinished }
    if (unfinished.isEmpty()) return ExistingWorkPolicy.REPLACE
    val running = WorkInfo.State.RUNNING in unfinished
    if (!running) {
        // Waiting work keeps the constraints it was created with: replace it so it always uses the
        // current settings (a queued job created with old settings would otherwise wait forever).
        return ExistingWorkPolicy.REPLACE
    }
    if (restartRunning) return ExistingWorkPolicy.REPLACE
    // A running job may be about to finish: chain one follower so items added now are never lost.
    val hasFollower = unfinished.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }
    return if (hasFollower) null else ExistingWorkPolicy.APPEND_OR_REPLACE
}

/** Schedules unique download jobs off the main thread, in call order. */
internal object UniqueWork {
    private const val TAG = "UniqueWork"
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "sumika-work-scheduler").apply { isDaemon = true } }

    /**
     * Hands the queue [kind] to a [DownloadJobs] job where Android allows it, otherwise enqueues [request]
     * under its name, if [stillNeeded] is still true when the call runs.
     * [restartRunning] restarts a running job, so a stricter network setting applies at once
     * (finished parts stay on disk and the download resumes from there).
     */
    fun enqueue(
        context: Context,
        kind: DownloadKind,
        unmeteredOnly: Boolean,
        restartRunning: Boolean = false,
        stillNeeded: () -> Boolean,
        request: () -> OneTimeWorkRequest,
    ) {
        val app = context.applicationContext
        executor.execute {
            runCatching {
                if (!stillNeeded()) return@runCatching
                val wm = WorkManager.getInstance(app)
                val name = kind.work
                val states = wm.getWorkInfosForUniqueWork(name).get().map { it.state }
                if (DownloadJobs.schedule(app, kind, unmeteredOnly, restartRunning)) {
                    if (states.any { !it.isFinished }) wm.cancelUniqueWork(name).result.get()
                    return@runCatching
                }
                val policy = uniqueWorkPolicy(states, restartRunning) ?: return@runCatching
                wm.enqueueUniqueWork(name, policy, request()).result.get()
            }.onFailure { Log.w(TAG, "Could not schedule ${kind.work}", it) }
        }
    }

    /** Stops the job of [kind], unless something [stillNeeded] was added by the time the call runs. */
    fun cancel(context: Context, kind: DownloadKind, stillNeeded: () -> Boolean) {
        val app = context.applicationContext
        // In line with the requests above, so that an older one cannot come after the cancellation.
        executor.execute {
            runCatching {
                if (stillNeeded()) return@runCatching
                DownloadJobs.cancel(app, kind)
                WorkManager.getInstance(app).cancelUniqueWork(kind.work).result.get()
            }.onFailure { Log.w(TAG, "Could not cancel ${kind.work}", it) }
        }
    }
}

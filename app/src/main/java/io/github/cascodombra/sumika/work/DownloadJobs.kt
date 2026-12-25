package io.github.cascodombra.sumika.work

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.work.ForegroundInfo
import io.github.cascodombra.sumika.anime.download.AnimeDownloadRun
import io.github.cascodombra.sumika.download.MangaDownloadRun
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** The two download queues, each with its own job. */
internal enum class DownloadKind(val work: String, val jobId: Int, val pausedId: Int) {
    MANGA("downloads", 1, 1005),
    ANIME("anime-downloads", 2, 1006),
    ;

    val noticeVersion = java.util.concurrent.atomic.AtomicLong()
    val resumeTap = NotificationTap()

    fun run(context: Context): DownloadRun = when (this) {
        MANGA -> MangaDownloadRun(context)
        ANIME -> AnimeDownloadRun(context)
    }
}

/** One pass over a download queue, the same in a WorkManager job and in a [DownloadJobService]. */
internal interface DownloadRun {
    fun hasPending(): Boolean
    fun firstNotification(): ForegroundInfo

    /** Downloads what is queued, showing progress with [show]. True = stopped because there is no internet. */
    suspend fun drain(show: suspend (ForegroundInfo) -> Unit): Boolean

    /**
     * Writes the queue to disk before returning. With the app swiped away, Android ends the process the
     * moment its job is over: a write still on its way would be lost, and what was done would come back.
     */
    fun saveNow()
}

/**
 * Downloads as "user-initiated data transfers", the kind of job Android 14 made for them: no limit of
 * ten minutes or six hours, and allowed to start by itself when the connection comes back even with the
 * app closed. It can only be asked for with the app on screen; everywhere else WorkManager is used.
 */
internal object DownloadJobs {
    private const val TAG = "DownloadJobs"
    /** Android may list a job for a moment after it has ended. */
    private const val JUST_ENDED_MS = 3_000L

    /** Also makes "nothing left, stop" and "something was added" happen one at a time, so nothing is forgotten. */
    private val lock = Any()
    private val running = HashMap<DownloadKind, Any>()
    private val endedAt = HashMap<DownloadKind, Long>()

    // Its own namespace: job numbers cannot clash with WorkManager's.
    @RequiresApi(34)
    private fun scheduler(context: Context): JobScheduler =
        context.getSystemService(JobScheduler::class.java).forNamespace("sumika-downloads")

    /** Whether a job of this kind takes care of the queue; false = use WorkManager. */
    fun schedule(context: Context, kind: DownloadKind, unmeteredOnly: Boolean, restartRunning: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        val network = if (unmeteredOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        synchronized(lock) {
            val jobs = scheduler(context)
            val justEnded = endedAt[kind]?.let { SystemClock.elapsedRealtime() - it < JUST_ENDED_MS } == true
            val listed = jobs.getPendingJob(kind.jobId)?.takeIf { kind in running || !justEnded }
            // Asking again for a job that is running would stop it: it sees by itself what was added.
            // One that only waits is asked for again: after a few lost connections Android makes it wait
            // for hours, and a new request starts over.
            val executing = kind in running || jobs.getPendingJobReason(kind.jobId) == JobScheduler.PENDING_JOB_REASON_EXECUTING
            @Suppress("DEPRECATION")
            if (!restartRunning && listed != null && executing && listed.networkType == network) return true
            fun job() = JobInfo.Builder(kind.jobId, ComponentName(context, DownloadJobService::class.java))
                .setUserInitiated(true)
                .setRequiredNetworkType(network)
                .setPersisted(true)
                .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_LINEAR)
                .setExtras(PersistableBundle().apply { putString(KIND, kind.name) })
                .build()
            val accepted = runCatching { jobs.schedule(job()) == JobScheduler.RESULT_SUCCESS }
                .onFailure { Log.w(TAG, "Not accepted: ${it.message}") }
                .getOrDefault(false)
            return accepted || listed != null
        }
    }

    fun cancel(context: Context, kind: DownloadKind) {
        if (Build.VERSION.SDK_INT >= 34) synchronized(lock) { scheduler(context).cancel(kind.jobId) }
    }

    fun begin(kind: DownloadKind, token: Any) = synchronized(lock) { running[kind] = token }

    /** Ends the run [token] if [done] still holds; false = something was added in the meantime, go on. */
    fun end(kind: DownloadKind, token: Any, done: () -> Boolean = { true }): Boolean = synchronized(lock) {
        if (!done()) return false
        if (running[kind] === token) {
            running.remove(kind)
            endedAt[kind] = SystemClock.elapsedRealtime()
        }
        true
    }

    const val KIND = "kind"
}

@RequiresApi(34)
internal class DownloadJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val active = HashMap<Int, Pair<Any, Job>>()

    override fun onStartJob(params: JobParameters): Boolean {
        val kind = params.extras.getString(DownloadJobs.KIND)?.let { name -> DownloadKind.entries.firstOrNull { it.name == name } } ?: return false
        val run = kind.run(applicationContext)
        val token = Any()
        DownloadJobs.begin(kind, token)
        if (DownloadJobs.end(kind, token) { !run.hasPending() }) return false
        fun show(info: ForegroundInfo) = setNotification(params, info.notificationId, info.notification, JOB_END_NOTIFICATION_POLICY_REMOVE)
        // Android wants it within seconds, before anything is loaded.
        show(run.firstNotification())
        val job = scope.launch {
            val later = try {
                drainAll(run, kind, token) { show(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("DownloadJobs", "Download job failed", e)
                DownloadJobs.end(kind, token)
                run.hasPending()
            }
            run.saveNow()
            jobFinished(params, later)
        }
        active[params.jobId] = token to job
        return true
    }

    /** Returns true if something is left for later. */
    private suspend fun drainAll(run: DownloadRun, kind: DownloadKind, token: Any, show: suspend (ForegroundInfo) -> Unit): Boolean {
        var idlePasses = 0
        while (true) {
            val startedAt = SystemClock.elapsedRealtime()
            val offline = run.drain(show)
            if (SystemClock.elapsedRealtime() - startedAt < 1_000L) idlePasses++ else idlePasses = 0
            if (offline || idlePasses > 5) {
                DownloadJobs.end(kind, token)
                return run.hasPending()
            }
            if (DownloadJobs.end(kind, token) { !run.hasPending() }) return false
        }
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val (token, job) = active.remove(params.jobId) ?: return true
        params.extras.getString(DownloadJobs.KIND)?.let { DownloadJobs.end(DownloadKind.valueOf(it), token) }
        job.cancel()
        // Finished pages are kept and it goes on later, unless the user stopped it from the system's own list.
        return params.stopReason != JobParameters.STOP_REASON_USER
    }

    /** The next requests simply use the new network; those cut off are tried again. */
    override fun onNetworkChanged(params: JobParameters) = Unit

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

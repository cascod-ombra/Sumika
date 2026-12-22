package io.github.cascodombra.sumika.anime.download

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.OneTimeWorkRequestBuilder
import io.github.cascodombra.sumika.anime.PlayerSettings
import io.github.cascodombra.sumika.work.DownloadKind
import io.github.cascodombra.sumika.work.UniqueWork
import io.github.cascodombra.sumika.work.downloadConstraints
import kotlinx.serialization.json.Json
import java.util.concurrent.TimeUnit

/**
 * Shared preferences persistence and WorkManager scheduling for the anime download queue.
 * Kept separate from Media3 so app startup can resume pending downloads without waking the anime engine.
 */
object AnimeDownloadScheduler {
    const val PREFS_FILE = "anime_downloads"
    const val KEY_QUEUE = "queue"

    private val json = Json { ignoreUnknownKeys = true }

    fun loadQueue(context: Context): List<QueuedEpisode> =
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .getString(KEY_QUEUE, null)
            ?.let { runCatching { json.decodeFromString<List<QueuedEpisode>>(it) }.getOrNull() }
            .orEmpty()

    fun saveQueue(context: Context, queue: List<QueuedEpisode>) {
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_QUEUE, json.encodeToString(queue))
            .apply()
    }

    /** Waits for the last [saveQueue] to be on disk: commit() also writes what apply() left pending. */
    fun saveNow(context: Context) {
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE).edit().commit()
    }

    /**
     * Enqueues the unique download worker respecting the "Only on Wi-Fi" preference. A job that is
     * still waiting is replaced, so it always uses the current setting. [restartRunning] also
     * restarts a running job (used when the setting becomes stricter).
     */
    fun enqueueWork(context: Context, restartRunning: Boolean = false) {
        val app = context.applicationContext
        UniqueWork.enqueue(
            context = app,
            kind = DownloadKind.ANIME,
            unmeteredOnly = PlayerSettings.downloadWifiOnly(app),
            restartRunning = restartRunning,
            stillNeeded = { loadQueue(app).any { it.error == null } },
        ) {
            OneTimeWorkRequestBuilder<AnimeDownloadWorker>()
                .setConstraints(downloadConstraints(PlayerSettings.downloadWifiOnly(app)))
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30L, TimeUnit.SECONDS)
                .build()
        }
    }

    fun cancelWork(context: Context) {
        val app = context.applicationContext
        UniqueWork.cancel(app, DownloadKind.ANIME, stillNeeded = { loadQueue(app).any { it.error == null } })
    }

    /** Schedules the worker on app startup only if there are queued items without errors. */
    fun resumeIfPending(context: Context) {
        if (loadQueue(context).any { it.error == null }) {
            enqueueWork(context)
        }
    }
}

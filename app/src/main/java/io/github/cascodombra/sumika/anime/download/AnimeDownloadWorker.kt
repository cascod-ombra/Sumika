package io.github.cascodombra.sumika.anime.download

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.PlayerSettings
import io.github.cascodombra.sumika.work.ForegroundRefused
import io.github.cascodombra.sumika.work.UpdateWorker
import io.github.cascodombra.sumika.work.UpdateWorker.Companion.hideTitlesWhenLocked
import io.github.cascodombra.sumika.work.tryForeground

/**
 * Drains the anime download queue in the foreground as a data-sync service, holding [AnimeEngine]
 * alive for the duration of the run.
 */
class AnimeDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private data class RenderedNotification(
        val title: String,
        val text: String?,
        val progress: Int,
        val indeterminate: Boolean,
    )

    override suspend fun doWork(): Result = try {
        drain()
    } catch (_: ForegroundRefused) {
        Result.retry()
    }

    private suspend fun drain(): Result {
        val app = applicationContext as SumikaApplication
        // Nothing left (e.g. a follower job chained while the last one was finishing): leave at once
        // without a foreground notification and without waking the anime engine.
        if (AnimeDownloadScheduler.loadQueue(applicationContext).none { it.error == null }) return Result.success()
        var lastRendered = render(null)
        var lastUpdatedAt = SystemClock.elapsedRealtime()
        tryForeground(foregroundInfo(lastRendered))
        app.withAnimeEngineHold { engine ->
            engine.extensions.awaitLoaded()
            do {
                engine.downloads.drainQueue(PlayerSettings.downloadParallel(applicationContext)) { summary ->
                    val rendered = render(summary)
                    val now = SystemClock.elapsedRealtime()
                    if (rendered != lastRendered && now - lastUpdatedAt >= MIN_NOTIFY_INTERVAL_MS) {
                        lastRendered = rendered
                        lastUpdatedAt = now
                        tryForeground(foregroundInfo(rendered))
                    }
                }
            } while (engine.downloads.hasPendingWork() && !isStopped)
        }
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(render(null))

    private fun render(summary: DownloadProgressSummary?): RenderedNotification {
        val title = when {
            summary == null -> applicationContext.getString(R.string.anime_downloads_title)
            summary.activeCount > 1 -> applicationContext.getString(R.string.anime_downloads_title)
            else -> summary.animeTitle
        }
        val text = when {
            summary == null -> null
            summary.activeCount > 1 -> applicationContext.resources.getQuantityString(
                R.plurals.anime_download_active,
                summary.activeCount,
                summary.activeCount,
                summary.progress,
            )
            else -> "${summary.episodeName} · ${summary.progress}%"
        }
        return RenderedNotification(
            title = title,
            text = text,
            progress = summary?.progress ?: 0,
            indeterminate = summary == null,
        )
    }

    private fun foregroundInfo(rendered: RenderedNotification): ForegroundInfo {
        UpdateWorker.ensureChannel(applicationContext)
        val n = NotificationCompat.Builder(applicationContext, UpdateWorker.CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(rendered.title)
            .setContentText(rendered.text)
            .setProgress(100, rendered.progress, rendered.indeterminate)
            .setOngoing(true)
            .setSilent(true)
            .hideTitlesWhenLocked(applicationContext, applicationContext.getString(R.string.anime_downloads_title))
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, n)
        }
    }

    private companion object {
        const val NOTIFICATION_ID = 1003
        const val MIN_NOTIFY_INTERVAL_MS = 1000L
    }
}

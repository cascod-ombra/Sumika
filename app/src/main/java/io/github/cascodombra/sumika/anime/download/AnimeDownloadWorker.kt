package io.github.cascodombra.sumika.anime.download

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.PlayerSettings
import io.github.cascodombra.sumika.work.UpdateWorker

/**
 * Drains the anime download queue in the foreground as a data-sync service, holding [AnimeEngine]
 * alive for the duration of the run.
 */
class AnimeDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as SumikaApplication
        setForeground(foregroundInfo(null))
        app.withAnimeEngineHold { engine ->
            engine.extensions.awaitLoaded()
            engine.downloads.drainQueue(PlayerSettings.downloadParallel(applicationContext)) { summary ->
                setForeground(foregroundInfo(summary))
            }
        }
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(null)

    private fun foregroundInfo(summary: DownloadProgressSummary?): ForegroundInfo {
        UpdateWorker.ensureChannel(applicationContext)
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
        val n = NotificationCompat.Builder(applicationContext, UpdateWorker.CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, summary?.progress ?: 0, summary == null)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, n)
        }
    }

    private companion object {
        const val NOTIFICATION_ID = 1003
    }
}

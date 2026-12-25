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
import io.github.cascodombra.sumika.download.hasRunnable
import io.github.cascodombra.sumika.work.DownloadKind
import io.github.cascodombra.sumika.work.DownloadRun
import io.github.cascodombra.sumika.work.PauseActions
import io.github.cascodombra.sumika.work.addPauseActions
import io.github.cascodombra.sumika.work.ForegroundRefused
import io.github.cascodombra.sumika.work.UpdateWorker
import io.github.cascodombra.sumika.work.UpdateWorker.Companion.hideTitlesWhenLocked
import io.github.cascodombra.sumika.work.tryForeground
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/** Drains the anime download queue in the foreground as a data-sync service. */
class AnimeDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val run = AnimeDownloadRun(context)

    override suspend fun doWork(): Result = try {
        run.drain { tryForeground(it, DownloadKind.ANIME.resumeTap) }
        run.saveNow()
        if (run.hasPending()) Result.retry() else Result.success()
    } catch (_: ForegroundRefused) {
        if (run.hasPending()) Result.retry() else Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = run.firstNotification()
}

/**
 * One pass over the anime queue with its notification, whatever kind of Android job it runs in,
 * holding [AnimeEngine] alive for the duration of the run.
 */
internal class AnimeDownloadRun(private val context: Context) : DownloadRun {
    private data class RenderedNotification(
        val title: String,
        val text: String?,
        val progress: Int,
        val indeterminate: Boolean,
        val actions: PauseActions = PauseActions(),
    )

    override fun hasPending(): Boolean = AnimeDownloadScheduler.loadQueue(context).hasRunnable()

    override fun firstNotification(): ForegroundInfo = foregroundInfo(render(null))

    override fun saveNow() = AnimeDownloadScheduler.saveNow(context)

    override suspend fun drain(show: suspend (ForegroundInfo) -> Unit): Boolean {
        val app = context.applicationContext as SumikaApplication
        // Nothing left (e.g. a follower job chained while the last one was finishing): leave at once
        // without a foreground notification and without waking the anime engine.
        if (!hasPending()) return false
        var lastRendered = render(null)
        show(foregroundInfo(lastRendered))
        return app.withAnimeEngineHold { engine ->
            engine.extensions.awaitLoaded()
            var offline: Boolean
            do {
                offline = engine.downloads.drainQueue(PlayerSettings.downloadParallel(context)) { summary ->
                    val rendered = render(summary)
                    if (rendered != lastRendered) {
                        lastRendered = rendered
                        show(foregroundInfo(rendered))
                    }
                }
            } while (!offline && engine.downloads.hasPendingWork() && currentCoroutineContext().isActive)
            offline
        }
    }

    private fun render(summary: DownloadProgressSummary?): RenderedNotification {
        val title = when {
            summary == null -> context.getString(R.string.anime_downloads_title)
            summary.activeCount > 1 -> context.getString(R.string.anime_downloads_title)
            else -> summary.animeTitle
        }
        val text = when {
            summary == null -> null
            summary.activeCount > 1 -> context.resources.getQuantityString(
                R.plurals.anime_download_active,
                summary.activeCount,
                summary.activeCount,
                summary.progress,
            )
            else -> if (summary.episodeName.isEmpty()) "${summary.progress}%" else "${summary.episodeName} · ${summary.progress}%"
        }
        return RenderedNotification(
            title = title,
            actions = summary?.actions ?: PauseActions(),
            text = text,
            progress = summary?.progress ?: 0,
            indeterminate = summary == null,
        )
    }

    private fun foregroundInfo(rendered: RenderedNotification): ForegroundInfo {
        UpdateWorker.ensureChannel(context)
        val n = NotificationCompat.Builder(context, UpdateWorker.CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(rendered.title)
            .setContentText(rendered.text)
            .setProgress(100, rendered.progress, rendered.indeterminate)
            .addPauseActions(context, DownloadKind.ANIME, rendered.actions)
            .setOngoing(true)
            .setSilent(true)
            .hideTitlesWhenLocked(context, context.getString(R.string.anime_downloads_title))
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

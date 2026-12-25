package io.github.cascodombra.sumika.work

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.download.AnimeDownloadScheduler
import io.github.cascodombra.sumika.download.AutoDownload
import io.github.cascodombra.sumika.work.UpdateWorker.Companion.hideTitlesWhenLocked
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class PauseActions(val id: Long? = null, val all: Boolean = false)

internal fun pauseActions(active: List<Long>, runnable: Int) =
    PauseActions(active.singleOrNull(), active.isNotEmpty() && runnable > 1)

internal data class DownloadCommand(val kind: DownloadKind, val resume: Boolean, val id: Long?) {
    // Extras are ignored for PendingIntent identity. Include the whole target in the action.
    val action get() = "${kind.name}/${if (resume) "resume" else "pause"}/${id ?: "all"}"

    fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, DownloadReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        fun parse(action: String?): DownloadCommand? {
            val parts = action?.split('/') ?: return null
            if (parts.size != 3) return null
            val kind = DownloadKind.entries.firstOrNull { it.name == parts[0] } ?: return null
            val resume = when (parts[1]) {
                "resume" -> true
                "pause" -> false
                else -> return null
            }
            val id = if (parts[2] == "all") null else parts[2].toLongOrNull() ?: return null
            return DownloadCommand(kind, resume, id)
        }
    }
}

internal fun NotificationCompat.Builder.addPauseActions(context: Context, kind: DownloadKind, actions: PauseActions) = apply {
    actions.id?.let {
        addAction(0, context.getString(R.string.download_pause), DownloadCommand(kind, false, it).pending(context))
    }
    if (actions.all) {
        addAction(0, context.getString(R.string.download_pause_all), DownloadCommand(kind, false, null).pending(context))
    }
}

internal fun DownloadKind.dismissPaused(context: Context) = synchronized(this) {
    noticeVersion.incrementAndGet()
    context.getSystemService(NotificationManager::class.java).cancel(pausedId)
}

internal fun visibleDownloadName(discreet: Boolean, seriesId: Long, hidden: Set<Long>, title: String?, name: String?): String? =
    if (discreet || seriesId in hidden) null else listOfNotNull(title, name).joinToString(" · ").ifBlank { null }

internal class DownloadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val command = DownloadCommand.parse(intent.action) ?: return
        if (command.resume) command.kind.resumeTap.happened()
        val app = context.applicationContext as SumikaApplication
        val result = goAsync()
        app.appScope.launch(Dispatchers.IO) {
            try {
                actions.withLock { applyCommand(app, command) }
            } catch (e: Exception) {
                Log.w("DownloadReceiver", "Download action failed", e)
            } finally {
                result.finish()
            }
        }
    }

    private suspend fun applyCommand(app: SumikaApplication, command: DownloadCommand) {
        val (kind, resume, id) = command
        val version = kind.noticeVersion.get()
        when (kind) {
            DownloadKind.MANGA -> {
                val downloads = app.downloads
                val item = downloads.queue.value.firstOrNull { it.chapterId == id }
                if (id != null && item == null) return
                if (!downloads.setPaused(id, !resume)) return
                downloads.saveNow()
                if (resume) return
                val name = item?.let {
                    visibleDownloadName(it.discreet, it.mangaId, AutoDownload.hiddenManga(app.library.db), it.mangaTitle, it.chapterName)
                }
                showPaused(app, command, name, version)
            }
            DownloadKind.ANIME -> {
                if (id != null && AnimeDownloadScheduler.loadQueue(app).none { it.episodeId == id }) return
                app.withAnimeEngineHold { engine ->
                    val downloads = engine.downloads
                    val item = downloads.queue.value.firstOrNull { it.episodeId == id }
                    if (!downloads.setPaused(id, !resume)) return@withAnimeEngineHold
                    AnimeDownloadScheduler.saveNow(app)
                    if (resume) return@withAnimeEngineHold
                    val name = item?.let {
                        visibleDownloadName(
                            it.discreet, it.animeId, AutoDownload.hiddenAnime(app.library.db),
                            engine.library.animeOnce(it.animeId)?.title, engine.library.episode(it.episodeId)?.name,
                        )
                    }
                    showPaused(app, command, name, version)
                }
            }
        }
    }

    private fun showPaused(context: Context, command: DownloadCommand, name: String?, version: Long) {
        val kind = command.kind
        val title = context.getString(if (kind == DownloadKind.MANGA) R.string.downloads_title else R.string.anime_downloads_title)
        val text = context.getString(if (command.id == null) R.string.download_all_paused else R.string.download_paused)
        UpdateWorker.ensureChannel(context)
        val notification = NotificationCompat.Builder(context, UpdateWorker.CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(name ?: title)
            .setContentText(text)
            .setSilent(true)
            .setOngoing(false)
            .addAction(0, context.getString(R.string.download_resume), command.copy(resume = true).pending(context))
            .hideTitlesWhenLocked(context, title)
            .build()
        synchronized(kind) {
            // A resume or cancel may have won while the title was being looked up.
            if (kind.noticeVersion.get() != version) return
            try {
                context.getSystemService(NotificationManager::class.java).notify(kind.pausedId, notification)
            } catch (_: SecurityException) {
                // Notifications are optional. The pause is already on disk.
            }
        }
    }

    private companion object {
        val actions = Mutex()
    }
}

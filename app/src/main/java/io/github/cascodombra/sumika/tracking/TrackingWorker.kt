package io.github.cascodombra.sumika.tracking

import android.content.Context
import androidx.room.withTransaction
import androidx.work.*
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.SumikaDatabase
import io.github.cascodombra.sumika.data.Track
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal fun progress(number: Float?): Int = number?.takeIf { it.isFinite() && it >= 1 && it < Int.MAX_VALUE }
    ?.toInt() ?: 0

internal fun advance(link: Track, highest: Int): Track? {
    if (highest <= 0 || link.status.equals("completed", true)) return null
    // The account was put back on purpose (started again) after Sumika had seen it further on: only going past that is news.
    if (link.progress < link.pulled && highest <= link.pulled) return null
    val known = link.total > 0
    val next = if (known) minOf(link.total, highest) else highest
    val done = known && next == link.total
    if (next < link.progress || (next == link.progress && !done)) return null
    val status = when {
        link.service == Service.ANILIST -> if (done) "COMPLETED" else "CURRENT"
        done -> "completed"
        link.kind == "anime" -> "watching"
        else -> "reading"
    }
    return link.copy(progress = next, status = status)
}

internal suspend fun recordCompletion(
    context: Context, db: SumikaDatabase, kind: String, ids: List<Long>, finished: Boolean,
    save: suspend () -> Unit,
) {
    if (!finished || io.github.cascodombra.sumika.data.Incognito.on) return save()
    val dao = db.tracks()
    val changed = db.withTransaction {
        val series = if (kind == "manga") dao.newChapters(ids) else dao.newEpisodes(ids)
        save()
        series
    }
    for (id in changed) {
        val highest = progress(if (kind == "manga") dao.lastChapter(id) else dao.lastEpisode(id))
        for (link in dao.observe(id, kind).first()) {
            if (advance(link, highest) == null) continue
            val data = workDataOf("id" to id, "kind" to kind, "service" to link.service.name,
                "owner" to link.owner, "remote" to link.remoteId)
            val work = OneTimeWorkRequestBuilder<TrackingWorker>().setInputData(data)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "track-$kind-$id-${link.service}-${link.owner}-${link.remoteId}-$highest", ExistingWorkPolicy.KEEP, work,
            )
        }
    }
}

/** One exchange with the accounts at a time, in either direction. */
internal val syncLock = Mutex()

class TrackingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (io.github.cascodombra.sumika.data.Incognito.on) return@withContext Result.retry()
        try {
            syncLock.withLock { upload() }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            Result.retry()
        } catch (_: LoginRequired) {
            Result.failure()
        } catch (_: Exception) {
            Result.failure()
        }
    }

    private suspend fun upload() {
        val app = applicationContext as SumikaApplication
        val dao = app.library.db.tracks()
        val kind = inputData.getString("kind") ?: return
        val id = inputData.getLong("id", -1)
        val link = dao.observe(id, kind).first().singleOrNull {
            it.service.name == inputData.getString("service") && it.owner == inputData.getLong("owner", -1) &&
                it.remoteId == inputData.getInt("remote", -1)
        } ?: return
        val highest = progress(if (kind == "manga") dao.lastChapter(id) else dao.lastEpisode(id))
        if (advance(link, highest) == null) return
        val api = TrackingApi(app.tracking, link.service)
        if (api.owner() != link.owner) return
        val (saved, before) = api.sync(link, highest)
        dao.synced(id, kind, link.service, link.owner, link.remoteId, saved.progress, saved.status, saved.total, before)
    }
}

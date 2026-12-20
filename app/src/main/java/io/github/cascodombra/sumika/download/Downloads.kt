package io.github.cascodombra.sumika.download

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.source.online.HttpSource
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.work.UpdateWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class DownloadItem(
    val chapterId: Long,
    val mangaId: Long,
    val mangaTitle: String,
    val chapterName: String,
    val done: Int = 0,
    val total: Int = 0,
    val error: String? = null,
)

/**
 * Chapter downloads. Pages go to the app's own folder (downloads/<series>/<chapter>/<page>), with a
 * ".done" marker holding the page count once complete. The queue is saved, so it resumes after a
 * restart; a WorkManager job (foreground, with a notification) drains it.
 */
class Downloads(private val context: Context) {
    private val root = File(context.filesDir, "downloads")
    private val prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _queue = MutableStateFlow(loadQueue())
    val queue: StateFlow<List<DownloadItem>> = _queue.asStateFlow()

    private val _downloaded = MutableStateFlow(scan())
    /** Ids of chapters fully downloaded. */
    val downloaded: StateFlow<Set<Long>> = _downloaded.asStateFlow()

    fun chapterDir(mangaId: Long, chapterId: Long) = File(root, "$mangaId/$chapterId")

    /** Page count of a downloaded chapter, or null if it is not (fully) downloaded. */
    fun pageCount(mangaId: Long, chapterId: Long): Int? =
        File(chapterDir(mangaId, chapterId), DONE).takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()

    fun enqueue(items: List<DownloadItem>) {
        val have = _queue.value.mapTo(HashSet()) { it.chapterId } + _downloaded.value
        val add = items.filter { it.chapterId !in have }
        if (add.isEmpty()) return
        _queue.update { it + add }
        saveQueue()
        start()
    }

    fun cancel(chapterId: Long) {
        _queue.update { q -> q.filter { it.chapterId != chapterId } }
        saveQueue()
    }

    fun clearQueue() {
        _queue.value = emptyList()
        saveQueue()
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }

    fun delete(mangaId: Long, chapterId: Long) {
        chapterDir(mangaId, chapterId).deleteRecursively()
        _downloaded.update { it - chapterId }
    }

    /** Series with at least one downloaded chapter (for the Library "Downloaded" filter). */
    fun seriesWithDownloads(): Set<Long> =
        root.listFiles()?.filter { m -> m.listFiles()?.any { File(it, DONE).exists() } == true }
            ?.mapNotNull { it.name.toLongOrNull() }?.toSet().orEmpty()

    /** Bytes used by downloads, for Settings > Data and storage. */
    fun sizeBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun deleteAll() {
        root.deleteRecursively()
        _downloaded.value = emptySet()
    }

    /** (Re)starts the queue job; called at app start too, so a queue left from last time resumes. */
    fun start() {
        if (_queue.value.isEmpty()) return
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (AppPrefs.downloadWifiOnly(context)) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<DownloadWorker>().setConstraints(constraints).build(),
        )
    }

    /** Downloads the first item in the queue. Returns false when the queue is empty. */
    internal suspend fun downloadNext(onProgress: suspend (DownloadItem) -> Unit): Boolean = withContext(Dispatchers.IO) {
        val item = _queue.value.firstOrNull() ?: return@withContext false
        val app = context.applicationContext as SumikaApplication
        try {
            val chapter = app.library.chapter(item.chapterId) ?: error("Chapter not found")
            val manga = app.library.mangaOnce(item.mangaId) ?: error("Series not found")
            val any = app.library.source(manga.source)
            if (any is io.github.cascodombra.sumika.local.LocalSource) error("Local files are already on the device")
            val source = any as? HttpSource ?: error("The extension for this series is not installed")
            val pages = app.library.pages(chapter, manga)
            if (pages.isEmpty()) error("No pages")
            val dir = chapterDir(item.mangaId, item.chapterId).apply { mkdirs() }
            pages.forEachIndexed { i, page ->
                if (_queue.value.none { it.chapterId == item.chapterId }) throw CancellationException("cancelled")
                val file = File(dir, i.toString())
                if (file.length() == 0L) {
                    if (page.imageUrl.isNullOrEmpty()) page.imageUrl = source.getImageUrl(page)
                    val tmp = File(dir, "$i.part")
                    source.getImage(page).use { r -> tmp.outputStream().use { r.body.byteStream().copyTo(it) } }
                    if (tmp.length() == 0L || !tmp.renameTo(file)) error("Could not save page ${i + 1}")
                }
                val p = item.copy(done = i + 1, total = pages.size)
                _queue.update { q -> q.map { if (it.chapterId == item.chapterId) p else it } }
                onProgress(p)
            }
            File(dir, DONE).writeText(pages.size.toString())
            _downloaded.update { it + item.chapterId }
            _queue.update { q -> q.filter { it.chapterId != item.chapterId } }
        } catch (e: CancellationException) {
            if (e.message != "cancelled") throw e
            chapterDir(item.mangaId, item.chapterId).deleteRecursively()
        } catch (e: Throwable) {
            // A failed chapter moves to the end with its error, so the rest of the queue goes on.
            val failed = item.copy(error = generateSequence(e) { it.cause }.last().message ?: e.javaClass.simpleName)
            _queue.update { q -> q.filter { it.chapterId != item.chapterId } + failed }
            if (_queue.value.all { it.error != null }) {
                saveQueue()
                return@withContext false
            }
        }
        saveQueue()
        true
    }

    private fun scan(): Set<Long> =
        root.listFiles()?.flatMap { m -> m.listFiles()?.filter { File(it, DONE).exists() }?.mapNotNull { it.name.toLongOrNull() }.orEmpty() }
            ?.toSet().orEmpty()

    private fun loadQueue(): List<DownloadItem> =
        prefs.getString(KEY, null)?.let { runCatching { json.decodeFromString<List<DownloadItem>>(it) }.getOrNull() }
            ?.map { it.copy(error = null) }.orEmpty()

    private fun saveQueue() = prefs.edit().putString(KEY, json.encodeToString(_queue.value)).apply()

    companion object {
        const val WORK = "downloads"
        private const val KEY = "queue"
        private const val DONE = ".done"
    }
}

/** Drains the download queue in the foreground, with a progress notification. */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val downloads = (applicationContext as SumikaApplication).downloads
        setForeground(info(null))
        while (downloads.downloadNext { setForeground(info(it)) }) Unit
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = info(null)

    private fun info(item: DownloadItem?): ForegroundInfo {
        UpdateWorker.ensureChannel(applicationContext)
        val n = NotificationCompat.Builder(applicationContext, UpdateWorker.CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(item?.mangaTitle ?: applicationContext.getString(R.string.downloads_title))
            .setContentText(item?.let { "${it.chapterName} · ${it.done}/${it.total}" })
            .setProgress(item?.total ?: 0, item?.done ?: 0, item == null)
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
        const val NOTIFICATION_ID = 1002
    }
}

package io.github.cascodombra.sumika.reader

import eu.kanade.tachiyomi.network.SiteCheck
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import io.github.cascodombra.sumika.download.ImageValidationResult
import io.github.cascodombra.sumika.download.InvalidImageException
import io.github.cascodombra.sumika.download.STREAM_BUFFER_BYTES
import io.github.cascodombra.sumika.download.computeRetryDelayMs
import io.github.cascodombra.sumika.download.decodeImageBoundsValid
import io.github.cascodombra.sumika.download.findHttpException
import io.github.cascodombra.sumika.download.isRetryablePageError
import io.github.cascodombra.sumika.download.moveAtomically
import io.github.cascodombra.sumika.download.validateImageFile
import io.github.cascodombra.sumika.local.LocalSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

sealed interface PageState {
    data object Queued : PageState
    data class Loading(val progress: Int) : PageState
    data class Ready(val file: File) : PageState
    data class Error(val message: String) : PageState
}

/**
 * Scarica le pagine di un capitolo nella cache, con il client della sorgente (servono i suoi
 * header, cookie e interceptor: alcuni siti ricompongono le immagini proprio lì). Dalla cache su
 * file l'immagine si può anche ingrandire a piena risoluzione senza tenerla tutta in memoria.
 *
 * Only the pages around the reader are wanted: the current one, [ahead] ahead and one behind, at most
 * [PARALLEL] at a time and always the current one first. Jumping elsewhere in the chapter drops the
 * pages that are no longer near, so neither time nor data goes to pages nobody is looking at.
 * A page that fails for a passing reason is tried again by itself; an answer that is not an image
 * (sites under load send an HTML page) is an error, never a page.
 *
 * With [stored] the pages are a finished download: they are only read, never fetched or replaced.
 */
internal class PageLoader(
    private val source: Source?,
    val pages: List<Page>,
    private val dir: File,
    private val scope: CoroutineScope,
    private val session: File? = null,
    private val stored: Boolean = false,
    private val validate: (File) -> ImageValidationResult = { validateImageFile(it, ::decodeImageBoundsValid) },
    private val retryDelayMs: (attempt: Int, retryAfter: String?) -> Long = { attempt, after -> computeRetryDelayMs(attempt, after) },
) {
    /** Pages loaded in advance; fewer on a connection that costs. */
    @Volatile
    var ahead: Int = AHEAD

    private val states = List(pages.size) { MutableStateFlow<PageState>(PageState.Queued) }

    /** Guards everything below. */
    private val lock = Any()
    private var wanted: List<Int> = emptyList()
    private val running = HashMap<Int, Job>()
    /** Pages waiting for their next automatic attempt. */
    private val waiting = HashMap<Int, Job>()
    private val attempts = IntArray(pages.size)
    /** Pages whose error may be gone by now (network, busy server): tried again when they come back near. */
    private val passing = HashSet<Int>()

    init {
        dir.mkdirs()
        if (!stored) dir.listFiles()?.forEach { if (it.name.endsWith(PART)) it.delete() }
    }

    fun state(index: Int): StateFlow<PageState> = states[index]

    /** La pagina [first]..[last] è sullo schermo: prima lei, poi le successive. */
    fun focus(first: Int, last: Int = first) {
        val lo = minOf(first, last)
        val hi = maxOf(first, last)
        val near = buildList {
            addAll(lo..hi)
            addAll(hi + 1..hi + ahead)
            add(lo - 1)
            if (hi > lo) add(lo - 2)
        }.filter { it in pages.indices }
        synchronized(lock) {
            val before = wanted.toHashSet()
            wanted = near
            val keep = near.toHashSet()
            drop(running) { it !in keep }
            drop(waiting) { it !in keep }
            for (i in near) if (i !in before && i in passing) forget(i)
            pump()
        }
    }

    /** Tries [index] again now, together with the pages around it that failed for the same passing reasons. */
    fun retry(index: Int) {
        if (index !in pages.indices) return
        synchronized(lock) {
            drop(running) { it == index }
            drop(waiting) { it == index }
            forget(index)
            for (i in wanted) if (i in passing) forget(i)
            if (index !in wanted) wanted = listOf(index) + wanted
            pump()
        }
    }

    private fun drop(jobs: HashMap<Int, Job>, which: (Int) -> Boolean) {
        for (i in jobs.keys.filter(which)) {
            jobs.remove(i)?.cancel()
            attempts[i] = 0
            states[i].value = PageState.Queued
        }
    }

    private fun forget(index: Int) {
        passing.remove(index)
        attempts[index] = 0
        states[index].value = PageState.Queued
    }

    /** Starts the nearest pages still missing, up to [PARALLEL]. Call with [lock] held. */
    private fun pump() {
        for (i in wanted) {
            if (running.size >= PARALLEL) return
            if (i in running || i in waiting || states[i].value is PageState.Ready || states[i].value is PageState.Error) continue
            // Its own temporary file: a cancelled attempt, even of a reader just closed, may still be writing to its own.
            val tmp = File(dir, "$i.${partCounter.getAndIncrement()}$PART")
            // Registered before it runs, so that even a page read at once finds itself in the list.
            val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) { load(i, tmp) }
            running[i] = job
            states[i].value = PageState.Loading(0)
            job.start()
        }
    }

    private suspend fun load(index: Int, tmp: File) {
        val self = currentCoroutineContext()[Job]
        val result = try {
            Result.success(fetch(index, tmp))
        } catch (e: CancellationException) {
            tmp.delete()
            // The reader dropped it, or is closing: nothing to report.
            if (self?.isActive != true) throw e
            Result.failure(e)
        } catch (e: Throwable) {
            tmp.delete()
            Result.failure(e)
        }
        synchronized(lock) {
            // Dropped while it was finishing: the page belongs to another attempt now.
            if (running[index] !== self) return
            running.remove(index)
            result.onSuccess { states[index].value = PageState.Ready(it) }
                .onFailure { failed(index, it) }
            pump()
        }
    }

    /** Call with [lock] held. */
    private fun failed(index: Int, e: Throwable) {
        val passes = !stored && source !is LocalSource && isRetryablePageError(e)
        val attempt = attempts[index]++
        if (passes && attempt + 1 < MAX_ATTEMPTS) {
            val wait = retryDelayMs(attempt, findHttpException(e)?.retryAfter)
            if (wait <= MAX_SILENT_WAIT_MS) {
                // Waits outside the running pages, so a page that keeps failing never holds up the others.
                val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                    delay(wait)
                    val self = currentCoroutineContext()[Job]
                    synchronized(lock) { if (waiting[index] === self) { waiting.remove(index); pump() } }
                }
                waiting[index] = job
                job.start()
                return
            }
        }
        val root = generateSequence(e) { it.cause }.last()
        val message = root.message?.takeIf { it.isNotBlank() } ?: root.javaClass.simpleName
        // Once the user has passed the site's check on one page, the others that ran into it follow.
        if (passes || SiteCheck.find(message) != null) passing.add(index)
        states[index].value = PageState.Error(message)
    }

    private suspend fun fetch(index: Int, tmp: File): File {
        val file = File(dir, index.toString())
        if (file.length() > 0 && validate(file) is ImageValidationResult.Valid) return file
        if (stored) error("This page is damaged. Delete the download and get the chapter again.")
        val page = pages[index]
        val local = source as? PageStreamSource
        if (local != null) {
            val stream = if (local is LocalSource) local.openPage(page, session) else local.openPage(page)
            stream.use { save(it, tmp) }
        } else {
            val http = source as? HttpSource ?: error("This source cannot load pages")
            if (page.imageUrl.isNullOrEmpty()) page.imageUrl = http.getImageUrl(page)
            http.getImage(page).use { save(it.body.byteStream(), tmp) }
        }
        (validate(tmp) as? ImageValidationResult.Invalid)?.let { throw InvalidImageException(it.reason) }
        // A dropped page must not replace the file of the attempt that took its place.
        currentCoroutineContext().ensureActive()
        if (!moveAtomically(tmp, file)) error("Could not save the page")
        return file
    }

    /** Copies checking for cancellation, so a dropped page stops using the network at once. */
    private suspend fun save(input: InputStream, tmp: File) {
        val context = currentCoroutineContext()
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        tmp.outputStream().use { out ->
            while (true) {
                context.ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
            }
        }
    }

    companion object {
        const val AHEAD = 4
        /** On mobile data: a page left unread is money spent, and two are enough to turn without waiting. */
        const val AHEAD_METERED = 2
        const val PARALLEL = 3
        const val MAX_ATTEMPTS = 4

        /** A server asking to wait longer than this gets an error with "Retry" instead of a silent spinner. */
        const val MAX_SILENT_WAIT_MS = 15_000L
        private const val PART = ".part"
        private val partCounter = AtomicLong(System.currentTimeMillis())

        /** Where the pages of a chapter being read are kept, if it was opened lately (nothing is created). */
        fun existingChapterDir(cacheDir: File, chapterId: Long): File = File(cacheDir, "reader/$chapterId")

        /** File in a chapter's folder saying which list its pages belong to. */
        const val LIST = "list"

        /** Tells one version of a chapter from another. Without what follows "?", which often changes every time. */
        fun signature(pages: List<Page>): String =
            pages.joinToString("\n") { it.url.ifEmpty { it.imageUrl.orEmpty() }.substringBefore('?') }.hashCode().toString() + "/" + pages.size

        /** Notes in [dir] which list is being read; pages saved before the list changed are older than the note. */
        fun noteList(dir: File, pages: List<Page>) {
            val note = File(dir, LIST)
            val now = signature(pages)
            runCatching { if (!note.exists() || note.readText() != now) note.writeText(now) }
        }

        /** Cartella dei capitoli in lettura; restano solo gli ultimi [keep] aperti. */
        fun chapterDir(cacheDir: File, chapterId: Long, keep: Int = 3): File {
            val root = File(cacheDir, "reader").apply { mkdirs() }
            root.listFiles()?.filter { it.name != chapterId.toString() }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(keep - 1)
                ?.forEach { it.deleteRecursively() }
            return File(root, chapterId.toString()).apply { mkdirs(); setLastModified(System.currentTimeMillis()) }
        }
    }
}

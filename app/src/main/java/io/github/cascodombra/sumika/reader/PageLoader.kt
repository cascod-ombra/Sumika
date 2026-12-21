package io.github.cascodombra.sumika.reader

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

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
 * Si scaricano la pagina corrente, una indietro e [AHEAD] avanti, al massimo 3 alla volta.
 */
class PageLoader(
    private val source: Source?,
    val pages: List<Page>,
    private val dir: File,
    private val scope: CoroutineScope,
    private val session: File? = null,
) {
    private val states = List(pages.size) { MutableStateFlow<PageState>(PageState.Queued) }
    private val jobs = arrayOfNulls<Job>(pages.size)
    private val permits = Semaphore(3)

    init {
        dir.mkdirs()
    }

    fun state(index: Int): StateFlow<PageState> = states[index]

    /** La pagina [first]..[last] è sullo schermo: prima lei, poi le successive. */
    fun focus(first: Int, last: Int = first) {
        val lo = minOf(first, last)
        val hi = maxOf(first, last)
        for (i in lo..hi) load(i)
        for (i in hi + 1..hi + AHEAD) load(i)
        load(lo - 1)
        if (hi > lo) load(lo - 2)
    }

    fun retry(index: Int) {
        if (index !in pages.indices) return
        jobs[index]?.cancel()
        jobs[index] = null
        states[index].value = PageState.Queued
        load(index)
    }

    private fun load(index: Int) {
        if (index !in pages.indices) return
        val current = states[index].value
        if (current is PageState.Ready || current is PageState.Error || jobs[index]?.isActive == true) return
        jobs[index] = scope.launch(Dispatchers.IO) { permits.withPermit { fetch(index) } }
    }

    private suspend fun fetch(index: Int) {
        val file = File(dir, index.toString())
        if (file.length() > 0) {
            states[index].value = PageState.Ready(file)
            return
        }
        states[index].value = PageState.Loading(0)
        try {
            val page = pages[index]
            val tmp = File(dir, "$index.part")
            val local = source as? PageStreamSource
            if (local != null) {
                val stream = if (local is io.github.cascodombra.sumika.local.LocalSource) local.openPage(page, session)
                    else local.openPage(page)
                stream.use { input -> tmp.outputStream().use { out -> input.copyTo(out) } }
            } else {
                val http = source as? HttpSource ?: error("This source cannot load pages")
                if (page.imageUrl.isNullOrEmpty()) page.imageUrl = http.getImageUrl(page)
                http.getImage(page).use { response ->
                    tmp.outputStream().use { out -> response.body.byteStream().copyTo(out) }
                }
            }
            if (tmp.length() == 0L) error("Empty image")
            if (!tmp.renameTo(file)) error("Could not save the page")
            states[index].value = PageState.Ready(file)
        } catch (e: CancellationException) {
            states[index].value = PageState.Queued
            throw e
        } catch (e: Throwable) {
            val root = generateSequence(e) { it.cause }.last()
            states[index].value = PageState.Error(root.message?.takeIf { it.isNotBlank() } ?: root.javaClass.simpleName)
        }
    }

    companion object {
        const val AHEAD = 4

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

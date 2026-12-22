package io.github.cascodombra.sumika.reader

import android.os.SystemClock
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.ChapterEntity
import io.github.cascodombra.sumika.data.MangaEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope

/**
 * The next chapter's page list and first pages, fetched while the end of the current one is being read,
 * so the next one opens at once. It is only a head start: if anything goes wrong the chapter is simply
 * loaded when it is opened.
 */
internal class PreparedChapter {
    private var chapterId = 0L
    private var pages: List<Page> = emptyList()
    private var readyAt = 0L

    /** Pages of [id] if they were prepared a short while ago: links to images do not last forever. */
    fun take(id: Long): List<Page>? {
        val found = pages.takeIf { chapterId == id && it.isNotEmpty() && SystemClock.elapsedRealtime() - readyAt < MAX_AGE_MS }
        if (chapterId == id) { chapterId = 0L; pages = emptyList() }
        return found
    }

    /** Runs until cancelled (the reader closes or moves on), which also stops the pages still loading. */
    suspend fun prepare(app: SumikaApplication, manga: MangaEntity, next: ChapterEntity) {
        if (app.downloads.pageCount(manga.id, next.id) != null) return
        val source = app.library.source(manga.source) as? HttpSource ?: return
        if (chapterId != next.id || pages.isEmpty()) {
            val list = try {
                app.library.pages(next, manga)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                return
            }
            if (list.isEmpty()) return
            chapterId = next.id
            pages = list
            readyAt = SystemClock.elapsedRealtime()
        }
        val list = pages
        coroutineScope {
            val loader = PageLoader(source, list, PageLoader.chapterDir(app.cacheDir, next.id).also { PageLoader.noteList(it, list) }, this)
            loader.ahead = PAGES - 1
            loader.focus(if (next.read) 0 else next.lastPage.coerceIn(0, list.size - 1))
            awaitCancellation()
        }
    }

    private companion object {
        const val PAGES = 3
        const val MAX_AGE_MS = 10 * 60_000L
    }
}

package io.github.cascodombra.sumika.ui.library

import io.github.cascodombra.sumika.data.LibraryRow
import io.github.cascodombra.sumika.data.MangaEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class ArrangeLibraryTest {
    private fun row(id: Long, title: String, unread: Int = 0, lastRead: Long = 0, added: Long = 0, status: Int = 1, latest: Long? = null) =
        LibraryRow(MangaEntity(id = id, source = 1, url = "/$id", title = title, lastReadAt = lastRead, dateAdded = added, status = status), 10, unread, 0, latest)

    private val rows = listOf(
        row(1, "beta", unread = 3, lastRead = 100, added = 5, latest = 50),
        row(2, "Alpha", unread = 0, lastRead = 300, added = 9, status = 2),
        row(3, "gamma", unread = 7, lastRead = 0, added = 1, latest = null),
    )

    private fun ids(filter: LibraryFilter = LibraryFilter.ALL, sort: LibrarySort = LibrarySort.TITLE, asc: Boolean = true, cat: Long? = null, links: Map<Long, Set<Long>> = emptyMap(), dl: Set<Long> = emptySet()) =
        arrangeLibrary(rows, filter, sort, asc, cat, links, dl).map { it.manga.id }

    @Test fun titleIgnoresCase() = assertEquals(listOf(2L, 1L, 3L), ids())
    @Test fun titleDescending() = assertEquals(listOf(3L, 1L, 2L), ids(asc = false))
    @Test fun lastReadNewestFirst() = assertEquals(listOf(2L, 1L, 3L), ids(sort = LibrarySort.LAST_READ, asc = false))
    @Test fun unreadMostFirst() = assertEquals(listOf(3L, 1L, 2L), ids(sort = LibrarySort.UNREAD, asc = false))
    @Test fun latestMissingLast() = assertEquals(listOf(1L, 2L, 3L).filter { it == 1L } + listOf(2L, 3L), ids(sort = LibrarySort.LATEST_UPLOAD, asc = false))
    @Test fun readingNeedsStartedAndUnread() = assertEquals(listOf(1L), ids(LibraryFilter.READING))
    @Test fun unreadFilter() = assertEquals(listOf(1L, 3L), ids(LibraryFilter.UNREAD))
    @Test fun completedFilter() = assertEquals(listOf(2L), ids(LibraryFilter.COMPLETED))
    @Test fun downloadedFilter() = assertEquals(listOf(3L), ids(LibraryFilter.DOWNLOADED, dl = setOf(3L)))
    @Test fun categoryFilter() = assertEquals(listOf(2L, 3L), ids(cat = 9L, links = mapOf(2L to setOf(9L), 3L to setOf(9L, 4L), 1L to setOf(4L))))
    @Test fun emptyInput() = assertEquals(emptyList<Long>(), arrangeLibrary(emptyList(), LibraryFilter.ALL, LibrarySort.TITLE, true, null, emptyMap(), emptySet()))
}

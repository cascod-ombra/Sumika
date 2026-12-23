package io.github.cascodombra.sumika.tracking

import io.github.cascodombra.sumika.data.Track
import org.junit.Assert.*
import org.junit.Test

class ProgressTest {
    private val book = Track(1, "manga", Service.MAL, 4, 5, "Book", "reading", 2, 8.0, 10)

    @Test fun invalidAndFractionalNumbers() {
        listOf(null, -1f, 0f, 0.5f, Float.NaN, Float.POSITIVE_INFINITY).forEach { assertEquals(0, progress(it)) }
        assertEquals(4, progress(4.9f))
    }

    @Test fun noRegressionOrDuplicates() {
        assertNull(advance(book, 2))
        assertNull(advance(book, 1))
        assertNull(advance(book.copy(status = "COMPLETED"), 5))
        assertEquals(book.copy(progress = 6), advance(book, 6))
    }

    @Test fun onlyKnownTotalsComplete() {
        assertEquals(book.copy(progress = 10, status = "completed"), advance(book, 11))
        assertEquals("reading", advance(book.copy(total = 0), 11)?.status)
        assertEquals("watching", advance(book.copy(kind = "anime"), 9)?.status)
        val show = book.copy(service = Service.ANILIST, kind = "anime")
        assertEquals("CURRENT", advance(show, 3)?.status)
        assertEquals("COMPLETED", advance(show, 10)?.status)
    }

    @Test fun retryAfter() {
        assertEquals(120L, retryDelay("120", 0))
        assertEquals(60L, retryDelay(null, 0))
        assertEquals(60L, retryDelay("invalid", 0))
        assertEquals(90L, retryDelay("Thu, 1 Jan 1970 00:01:30 GMT", 0))
    }

    @Test
    fun startedAgainOnTheSiteIsNotOverwritten() {
        val book = Track(1, "manga", Service.MAL, 7, 9, "Book", "reading", 3, 0.0, 0, pulled = 50)
        assertNull(advance(book, 50))
        assertEquals(51, advance(book, 51)?.progress)
        assertEquals("completed", advance(book.copy(progress = 50, total = 50), 50)?.status)
    }
}

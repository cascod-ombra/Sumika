package io.github.cascodombra.sumika.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchTitleTest {
    @Test
    fun stripsTrailingSiteTags() {
        assertEquals("Firefly Wedding", searchTitle("Firefly Wedding (ITA)"))
        assertEquals("Big Order", searchTitle("Big Order (TV)"))
        assertEquals("One Piece", searchTitle("One Piece [SUB ITA]"))
    }

    @Test
    fun keepsRealTitles() {
        assertEquals("Re:Zero (2nd Season) Part 2", searchTitle("Re:Zero (2nd Season) Part 2"))
        assertEquals("(Untitled)", searchTitle("(Untitled)"))
        assertEquals("Tokyo Revengers: War of the Three Titans Arc", searchTitle("Tokyo Revengers: War of the Three Titans Arc"))
    }
}

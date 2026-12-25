package io.github.cascodombra.sumika.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class SeriesCoverTest {
    @Test
    fun `a hidden series is covered only after the app was left and while hidden categories are closed`() {
        assertEquals(SeriesCover.COVERED, seriesCover(away = true, revealed = false, hidden = true))
        assertEquals(SeriesCover.NONE, seriesCover(away = false, revealed = false, hidden = true))
        assertEquals(SeriesCover.NONE, seriesCover(away = true, revealed = true, hidden = true))
        assertEquals(SeriesCover.NONE, seriesCover(away = true, revealed = false, hidden = false))
    }

    @Test
    fun `nothing is drawn until the hidden series are known`() {
        assertEquals(SeriesCover.UNKNOWN, seriesCover(away = true, revealed = false, hidden = null))
        assertEquals(SeriesCover.NONE, seriesCover(away = true, revealed = true, hidden = null))
    }
}

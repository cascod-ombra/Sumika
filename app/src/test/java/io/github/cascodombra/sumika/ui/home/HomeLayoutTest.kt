package io.github.cascodombra.sumika.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HomeLayoutTest {
    private val default = HomeRow.entries.map { HomeRowChoice(it) }

    @Test fun `nothing saved, or rubbish, gives the default rows`() {
        for (s in listOf(null, "", ",,", "WHAT,-EVER")) assertEquals(default, parseHomeRows(s))
    }

    @Test fun `order and switches survive saving`() {
        val mine = default.reversed().mapIndexed { i, c -> c.copy(on = i % 2 == 0) }
        assertEquals(mine, parseHomeRows(encodeHomeRows(mine)))
    }

    @Test fun `a row added by an update appears after its neighbour and changes nothing else`() {
        val old = default.filter { it.row != HomeRow.UPDATES && it.row != HomeRow.CONTINUE }.reversed()
        val read = parseHomeRows(encodeHomeRows(old))
        assertEquals(old, read.filter { it.row != HomeRow.UPDATES && it.row != HomeRow.CONTINUE })
        assertEquals(HomeRow.CONTINUE, read.first().row)
        assertEquals(read.indexOfFirst { it.row == HomeRow.HISTORY } + 1, read.indexOfFirst { it.row == HomeRow.UPDATES })
    }

    @Test fun `repeated rows count once`() {
        assertEquals(1, parseHomeRows("PICK,TRENDING,-TRENDING").count { it.row == HomeRow.TRENDING })
        assertEquals(HomeRow.entries.size, parseHomeRows("TRENDING,-TRENDING").size)
    }

    @Test fun `moving stops at the ends`() {
        assertEquals(default, moveHomeRow(default, HomeRow.CONTINUE, -1))
        assertEquals(default, moveHomeRow(default, HomeRow.LIBRARY, 1))
        assertEquals(HomeRow.HISTORY, moveHomeRow(default, HomeRow.CONTINUE, 1).first().row)
        assertFalse(moveHomeRow(default, HomeRow.HISTORY, 1) == default)
    }
}

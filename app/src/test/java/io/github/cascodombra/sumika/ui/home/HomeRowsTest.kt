package io.github.cascodombra.sumika.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRowsTest {
    private data class Row(val series: Long, val name: String, val done: Boolean = false)

    private fun group(vararg rows: Row) = newBySeries(rows.toList(), { it.series }, { it.done })

    @Test
    fun oneCoverPerSeriesInTheOrderOfTheNewest() {
        val got = group(Row(2, "b9"), Row(1, "a5"), Row(2, "b8"), Row(1, "a4"), Row(2, "b7"))
        assertEquals(listOf("b9" to 3, "a5" to 2), got.map { it.newest.name to it.count })
    }

    @Test
    fun whatWasReadIsNeitherCountedNorShown() {
        val got = group(Row(1, "a5", done = true), Row(1, "a4"), Row(2, "b9", done = true), Row(3, "c1"))
        assertEquals(listOf("a4" to 1, "c1" to 1), got.map { it.newest.name to it.count })
        assertTrue(group().isEmpty())
        assertTrue(group(Row(1, "a", done = true)).isEmpty())
    }

    @Test
    fun progressOnlyWhenThereIsSomethingToShow() {
        assertEquals(0.8f, continueProgress(false, 8, 10)!!, 0.0001f)
        assertEquals(1f, continueProgress(false, 12, 10)!!, 0f)
        assertNull(continueProgress(true, 8, 10))
        assertNull(continueProgress(null, 8, 10))
        assertNull(continueProgress(false, 0, 10))
        assertNull(continueProgress(false, 8, 0))
        assertNull(continueProgress(false, -5, 10))
    }
}

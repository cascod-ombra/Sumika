package io.github.cascodombra.sumika.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LibraryLogicTest {
    @Test
    fun `numero del capitolo dal nome`() {
        assertEquals(12f, guessNumber("Chapter 12"))
        assertEquals(12.5f, guessNumber("Ch. 12.5 - The end"))
        assertEquals(3f, guessNumber("Capitolo 3"))
        assertEquals(7.5f, guessNumber("Cap. 7,5"))
        assertEquals(41f, guessNumber("Vol.2 Ch.41"))
        assertEquals(-1f, guessNumber("Oneshot"))
    }

    @Test
    fun `titoli confrontati senza maiuscole accenti e punteggiatura`() {
        assertEquals(normalizeTitle("Boku no Hero Academia"), normalizeTitle("boku no hero academia!"))
        assertEquals(normalizeTitle("Pokémon Adventures"), normalizeTitle("Pokemon: Adventures"))
        assertEquals(normalizeTitle("ワンピース"), normalizeTitle("ワンピース"))
        assertNotEquals(normalizeTitle("One Piece"), normalizeTitle("One Punch-Man"))
    }
}

package io.github.cascodombra.sumika.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNamesTest {
    @Test fun naturalOrder() {
        val sorted = listOf("10.jpg", "2.jpg", "1.jpg", "Page 11.png", "page 3.png", "001a.jpg").sortedWith(LocalNames.natural)
        assertEquals(listOf("1.jpg", "001a.jpg", "2.jpg", "10.jpg", "page 3.png", "Page 11.png"), sorted)
    }

    @Test fun chapterNumbers() {
        assertEquals(12.5f, LocalNames.chapterNumber("Ch. 12.5 - The end.cbz"))
        assertEquals(10f, LocalNames.chapterNumber("Vol 2 Chapter 10"))
        assertEquals(7f, LocalNames.chapterNumber("Vol.3 007.zip"))
        assertEquals(3f, LocalNames.chapterNumber("Capitolo 3"))
        assertEquals(4.5f, LocalNames.chapterNumber("ep 4,5"))
        assertEquals(-1f, LocalNames.chapterNumber("Extra.cbz"))
    }

    @Test fun fileKinds() {
        assertTrue(LocalNames.isArchive("a.CBZ"))
        assertFalse(LocalNames.isArchive("a.cbr"))
        assertTrue(LocalNames.isImage("x.WebP"))
        assertFalse(LocalNames.isImage(".hidden.jpg"))
        assertTrue(LocalNames.isCover("Cover.jpg"))
        assertFalse(LocalNames.isCover("cover-2.jpg"))
        assertEquals("Ch 1", LocalNames.chapterName("Ch 1.cbz"))
        assertEquals("Ch 1", LocalNames.chapterName("Ch 1"))
    }
}

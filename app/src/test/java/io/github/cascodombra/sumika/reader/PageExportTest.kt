package io.github.cascodombra.sumika.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageExportTest {
    @Test fun theTypeComesFromTheFileAndNotFromItsName() {
        assertEquals(ImageType.PNG, ImageType.of(byteArrayOf(0x89.toByte()) + "PNG....".toByteArray()))
        assertEquals(ImageType.WEBP, ImageType.of("RIFF1234WEBPVP8 ".toByteArray()))
        assertEquals(ImageType.AVIF, ImageType.of("....ftypavif....".toByteArray()))
        assertEquals(ImageType.GIF, ImageType.of("GIF89a".toByteArray()))
        assertEquals(ImageType.JPEG, ImageType.of(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
        assertEquals(ImageType.JPEG, ImageType.of(ByteArray(0)))
    }

    @Test fun namesHoldNothingAFileCannot() {
        assertEquals("Re Zero What - Ch. 1 2 - 005.png", PageExport.fileName("Re:Zero \"What?\"", "Ch. 1/2", 4, ImageType.PNG))
        assertEquals("001.jpg", PageExport.fileName("...", " / ", 0, ImageType.JPEG))
        assertEquals("進撃の巨人 - 第1話 - 012.webp", PageExport.fileName("進撃の巨人", "第1話", 11, ImageType.WEBP))
    }

    @Test fun longNamesAreCutBetweenCharacters() {
        val name = PageExport.fileName("a".repeat(107) + "😀😀", "x".repeat(300), 0, ImageType.JPEG)
        assertTrue(name.toByteArray().size <= 255)
        assertTrue(name.startsWith("a".repeat(107) + " - "))
    }

    @Test
    fun `long names in any script fit in a file name`() {
        listOf("\u6f22", "\u0e01", "\ud83d\ude00", "a").forEach { character ->
            val name = PageExport.fileName(character.repeat(80), character.repeat(80), 4, ImageType.JPEG)
            assertTrue(name.toByteArray().size <= 255)
            assertTrue(name.endsWith(" - 005.jpg"))
            // Nothing cut in the middle: encoding and reading it back gives the same name.
            assertEquals(name, String(name.toByteArray()))
        }
    }
}

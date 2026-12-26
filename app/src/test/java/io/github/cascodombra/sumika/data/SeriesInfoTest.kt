package io.github.cascodombra.sumika.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesInfoTest {
    private val site = SeriesInfo("Site title", "Site author", null, "About", "Action\nSlice, of life")
    private val plain = EditedInfo(site)

    @Test fun `a change is shown, survives a refresh and can be undone`() {
        val edited = plain.edit(mapOf(InfoField.TITLE to "  Mine \n here ", InfoField.AUTHOR to ""), 100)
        assertEquals("Mine here", edited.shown.title)
        assertNull(edited.shown.author)
        assertEquals(site, edited.source)
        assertEquals(setOf(InfoField.TITLE, InfoField.AUTHOR), edited.edited)

        val fresh = site.copy(title = "New site title", author = "Someone else", description = "New text")
        val later = edited.refreshed(fresh)
        assertEquals("Mine here", later.shown.title)
        assertNull(later.shown.author)
        assertEquals("New text", later.shown.description)
        assertEquals(fresh, later.source)
        assertEquals(listOf("New site title", "Mine here"), later.names)

        val back = later.edit(mapOf(InfoField.TITLE to "New site title", InfoField.AUTHOR to "Someone else"), 200)
        assertEquals(fresh, back.shown)
        assertTrue(back.edited.isEmpty())
        assertEquals("Newest", back.refreshed(fresh.copy(title = "Newest")).shown.title)
    }

    @Test fun `an empty title follows the source, the same text is no change`() {
        val edited = plain.edit(mapOf(InfoField.TITLE to "Mine"), 100)
        assertEquals("Site title", edited.edit(mapOf(InfoField.TITLE to "  "), 200).shown.title)
        assertSame(plain, plain.edit(mapOf(InfoField.TITLE to "Site title "), 100))
        // The tag with a comma in it, written back as it was shown, is still the source's.
        assertSame(plain, plain.edit(mapOf(InfoField.GENRES to "Action, Slice, of life"), 100))
        assertSame(edited, edited.edit(emptyMap(), 300))
    }

    @Test fun `without changes nothing is kept`() {
        assertNull(plain.refreshed(site.copy(title = "Other")).kept)
        assertEquals("Site title", EditedInfo(site, "not json").source.title)
        assertNull(EditedInfo(site, "not json").refreshed(site).kept)
        assertEquals(setOf(InfoField.AUTHOR), EditedInfo(site, """{"at":5,"fields":{"AUTHOR":null,"LATER":"x"}}""").edited)
    }

    @Test fun `tags and long texts are tidied`() {
        assertEquals("Action\nDrama", plain.edit(mapOf(InfoField.GENRES to " Action,,\nDrama,action, drama"), 1).shown.genres)
        assertEquals(InfoField.DESCRIPTION.limit, plain.edit(mapOf(InfoField.DESCRIPTION to "x".repeat(3_000_000)), 1).shown.description!!.length)
    }

    @Test fun `between devices the last change wins, going back to the source included`() {
        val phone = plain.edit(mapOf(InfoField.TITLE to "Mine"), 100)
        val tablet = EditedInfo(site.copy(description = "Tablet's fresher text"))
        val synced = tablet.merged(phone)
        assertEquals("Mine", synced.shown.title)
        assertEquals("Site title", synced.source.title)
        assertEquals("Tablet's fresher text", synced.shown.description)

        val undone = synced.edit(mapOf(InfoField.TITLE to ""), 200)
        assertSame(undone, undone.merged(phone))
        assertEquals("Site title", phone.merged(undone).shown.title)
        // A backup made before any change, or by an older version.
        assertSame(phone, phone.merged(plain))
    }

    @Test fun `a clock ahead does not lock the details`() {
        val ahead = plain.edit(mapOf(InfoField.TITLE to "Future"), 9_000)
        val here = plain.merged(ahead)
        assertEquals("Future", here.shown.title)
        val changed = here.edit(mapOf(InfoField.TITLE to "Now"), 1_000)
        assertEquals("Now", here.merged(changed).shown.title)
        // The same backup once more.
        assertSame(changed, changed.merged(ahead))
    }

    @Test fun `changes come along to another source`() {
        val mine = plain.edit(mapOf(InfoField.TITLE to "Mine"), 100)
        val target = EditedInfo(SeriesInfo("Other site", "Other author"))
        val moved = mine.carriedTo(target, 200)
        assertEquals("Mine", moved.shown.title)
        assertEquals("Other author", moved.shown.author)
        assertEquals("Other site", moved.source.title)
        assertSame(target, plain.carriedTo(target, 200))
        // Where the new one has its own changes, those stay; the rest still comes along.
        val own = target.edit(mapOf(InfoField.AUTHOR to "Already changed"), 50)
        val both = mine.edit(mapOf(InfoField.AUTHOR to "Old change"), 150).carriedTo(own, 200)
        assertEquals("Mine", both.shown.title)
        assertEquals("Already changed", both.shown.author)
    }

    @Test fun `a field is restored even if the source changed meanwhile, the others are left alone`() {
        val mine = plain.edit(mapOf(InfoField.TITLE to "Mine", InfoField.AUTHOR to "Me"), 100)
        // The source takes the same title for a while: it is still the user's.
        val same = mine.refreshed(site.copy(title = "Mine", author = "New author"))
        val restored = same.edit(emptyMap(), 200, setOf(InfoField.AUTHOR))
        assertEquals("New author", restored.shown.author)
        assertEquals("Mine", restored.refreshed(site.copy(title = "Other")).shown.title)
    }

    @Test fun `two changes made at the same instant end up the same everywhere`() {
        val a = plain.edit(mapOf(InfoField.TITLE to "Phone"), 9_001)
        val b = plain.edit(mapOf(InfoField.TITLE to "Tablet"), 9_001)
        assertEquals(a.merged(b).shown, b.merged(a).shown)
        assertSame(a, a.merged(a.copy()))
    }

    @Test fun `a long text of the source is not cut when a part of it changes`() {
        val long = "a".repeat(25_000)
        val from = EditedInfo(site.copy(description = long))
        val first = "b" + long.drop(1)
        assertEquals(first, from.edit(mapOf(InfoField.DESCRIPTION to first), 1).shown.description)
        val late = long.take(21_000) + "b" + long.drop(21_001)
        assertEquals(late, from.edit(mapOf(InfoField.DESCRIPTION to late), 1).shown.description)
    }

    @Test fun `a moved change stays even if the new source says the same for now`() {
        val moved = plain.edit(mapOf(InfoField.TITLE to "Mine"), 100).carriedTo(EditedInfo(site.copy(title = "Mine")), 200)
        assertEquals("Mine", moved.refreshed(site.copy(title = "Other")).shown.title)
    }
}

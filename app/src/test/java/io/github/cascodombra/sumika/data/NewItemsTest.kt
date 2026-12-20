package io.github.cascodombra.sumika.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewItemsTest {
    @Test fun firstFetchIsNotNews() = assertFalse(isNewRelease(known = 0, number = 1204f, maxKnown = -1f))

    @Test fun allLinksChangedIsNotNews() = assertFalse(isNewRelease(known = 0, number = 1205f, maxKnown = 1204f))

    @Test fun nextChapterIsNews() = assertTrue(isNewRelease(known = 1204, number = 1205f, maxKnown = 1204f))

    @Test fun olderNumberFilledInIsNotNews() = assertFalse(isNewRelease(known = 1200, number = 50f, maxKnown = 1204f))

    @Test fun sameNumberReuploadIsNotNews() = assertFalse(isNewRelease(known = 1200, number = 1204f, maxKnown = 1204f))

    @Test fun unnumberedExtraIsNews() = assertTrue(isNewRelease(known = 10, number = -1f, maxKnown = 10f))

    @Test fun numberedAfterUnnumberedListIsNews() = assertTrue(isNewRelease(known = 3, number = 4f, maxKnown = -1f))
}

package io.github.cascodombra.sumika.anime.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class TvTracksTest {
    @Test fun `every name is there and none twice`() {
        assertEquals(listOf("Italian", "English 1", "English 2", "Track 4", "Track 5"), TvTracks.labels(listOf("Italian" to "it", "English" to "en", "English" to "en", null to null, "" to " ")))
        assertEquals(emptyList<String>(), TvTracks.labels(emptyList()))
    }
}

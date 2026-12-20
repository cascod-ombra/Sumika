package io.github.cascodombra.sumika.tracking

import io.github.cascodombra.sumika.data.parseMean
import org.junit.Assert.*
import org.junit.Test

class PublicScoresTest {
    @Test fun publicMeanIgnoresPersonalScore() {
        assertEquals(9.2, parseMean("""{"mean":9.2,"my_list_status":{"score":1}}""")!!, 0.001)
        for (value in listOf("null", "0", "11")) assertNull(parseMean("""{"mean":$value}"""))
        assertNull(parseMean("{}"))
    }
}

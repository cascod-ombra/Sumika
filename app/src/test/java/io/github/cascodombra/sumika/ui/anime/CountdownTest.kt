package io.github.cascodombra.sumika.ui.anime

import org.junit.Assert.assertEquals
import org.junit.Test

class CountdownTest {
    @Test fun `a frame takes its own time off`() = assertEquals(4.984f, countdownStep(5f, 16_000_000L), 0.0001f)
    @Test fun `it never goes below zero`() = assertEquals(0f, countdownStep(0.01f, 16_000_000L), 0f)
    @Test fun `coming back after a minute does not end it at once`() = assertEquals(4.75f, countdownStep(5f, 60_000_000_000L), 0.0001f)
    @Test fun `a clock going back does not add time`() = assertEquals(5f, countdownStep(5f, -1L), 0f)
}

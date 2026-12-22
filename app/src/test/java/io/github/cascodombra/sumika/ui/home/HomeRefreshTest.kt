package io.github.cascodombra.sumika.ui.home

import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class HomeRefreshTest {
    private val now = 1_000_000_000L

    @Test fun `a recent list is used`() = assertTrue(isFresh(now - 1_000, since = 0, now = now))
    @Test fun `an old list is read again`() = assertFalse(isFresh(now - HomeRowCache.TTL, since = 0, now = now))
    @Test fun `a pull makes every earlier list old`() = assertFalse(isFresh(now - 1_000, since = now - 500, now = now))
    @Test fun `a list read after the pull is used`() = assertTrue(isFresh(now - 100, since = now - 500, now = now))
    @Test fun `a clock moved back does not keep a list for ever`() = assertFalse(isFresh(now + 60_000, since = 0, now = now))

    @Test fun `pulling one Home leaves the other one asleep`() {
        val manga = HomeRefresh.of("MANGA").tick
        val anime = HomeRefresh.of("ANIME").tick
        HomeRefresh.anime.ask()
        assertTrue(HomeRefresh.of("ANIME").tick == anime + 1 && HomeRefresh.of("MANGA").tick == manga)
    }
}

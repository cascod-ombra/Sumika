package io.github.cascodombra.sumika.anime.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AheadTest {
    private fun block(n: Int, size: Int = 10) = ByteArray(size) { n.toByte() }

    @Test fun everythingArrivesInOrder() {
        val got = mutableListOf<Int>()
        Ahead(35).run({ put -> repeat(200) { put(block(it)) } }) { got += it[0].toInt() and 0xff }
        assertEquals((0 until 200).toList(), got)
    }

    @Test fun nothingToSend() = Ahead(10).run({ }) { throw AssertionError() }

    @Test fun preparesWhileTheTelevisionIsBusyButNotMoreThanAllowed() {
        val made = AtomicInteger()
        val seen = mutableListOf<Int>()
        Ahead(30).run({ put -> repeat(12) { made.incrementAndGet(); put(block(it)) } }) {
            Thread.sleep(40)
            seen += made.get()
        }
        // One being sent, three waiting, one in hand.
        assertTrue(seen.toString(), seen[0] in 4..5)
        assertTrue(seen.toString(), seen.withIndex().all { (i, n) -> n <= i + 5 })
    }

    @Test fun aBlockLargerThanTheLimitStillPasses() {
        var total = 0
        Ahead(5).run({ put -> repeat(3) { put(block(it, 100)) } }) { total += it.size }
        assertEquals(300, total)
    }

    @Test fun slowPiecesAreHiddenByWhatWasReady() {
        val ahead = Ahead(1000)
        ahead.run({ put -> repeat(10) { if (it == 7) Thread.sleep(60); put(block(it)) } }) { Thread.sleep(20) }
        assertEquals(0, ahead.gaps)
    }

    @Test fun aRealGapIsCounted() {
        val ahead = Ahead(1000)
        ahead.run({ put -> put(block(0)); Thread.sleep(120); put(block(1)) }) { }
        assertEquals(1, ahead.gaps)
        assertTrue(ahead.waitedMs >= 80)
    }

    @Test fun whatIsReadyGoesOutBeforeTheFailure() {
        val got = AtomicInteger()
        val e = assertThrows(IOException::class.java) {
            Ahead(1000).run({ put -> repeat(3) { put(block(it)) }; throw IOException("gone") }) { got.incrementAndGet(); Thread.sleep(10) }
        }
        assertEquals("gone", e.message)
        assertEquals(3, got.get())
    }

    @Test fun whenTheTelevisionLeavesTheFillerStops() {
        val over = CountDownLatch(1)
        val made = AtomicInteger()
        assertThrows(IOException::class.java) {
            Ahead(20).run({ put -> try { while (true) { made.incrementAndGet(); put(block(1)) } } finally { over.countDown() } }) { throw IOException("left") }
        }
        assertTrue(over.await(2, TimeUnit.SECONDS))
        assertTrue(made.get() <= 5)
    }

    @Test fun aFillerInTheMiddleOfAWaitStopsToo() {
        val over = CountDownLatch(1)
        assertThrows(IOException::class.java) {
            Ahead(20).run({ put -> try { put(block(1)); Thread.sleep(60_000) } finally { over.countDown() } }) { throw IOException("left") }
        }
        assertTrue(over.await(2, TimeUnit.SECONDS))
    }
}

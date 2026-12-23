package io.github.cascodombra.sumika.anime.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class TogetherTest {
    private fun piece(n: Int) = byteArrayOf(n.toByte())

    @Test fun inOrderAndOnceEachEvenWhenTheyArriveOutOfOrder() {
        val times = Collections.synchronizedList(mutableListOf<Int>())
        Together(20, 3) { it, _ -> times += it; Thread.sleep(if (it % 3 == 0) 15 else 1); piece(it) }.use { t ->
            assertEquals((0 until 20).toList(), (0 until 20).map { t[it][0].toInt() })
        }
        assertEquals((0 until 20).toList(), times.sorted())
    }

    @Test fun neverMoreThanTheWidth() {
        val now = AtomicInteger(); val most = AtomicInteger(); val furthest = AtomicInteger()
        Together(30, 3) { i, _ -> most.accumulateAndGet(now.incrementAndGet(), ::maxOf); furthest.accumulateAndGet(i, ::maxOf); Thread.sleep(5); now.decrementAndGet(); piece(i) }.use { t ->
            t[4]; Thread.sleep(60)
            assertEquals(6, furthest.get())
            for (i in 5 until 30) t[i]
        }
        assertEquals(3, most.get())
    }

    @Test fun theSameOneTwiceIsAskedOnce() {
        val asked = AtomicInteger()
        Together(1, 3) { _, _ -> asked.incrementAndGet(); piece(9) }.use { it[0]; it[0] }
        assertEquals(1, asked.get())
    }

    @Test fun aFailureArrivesAsItIsAndCanBeTriedAgain() {
        val tries = AtomicInteger()
        Together(3, 3) { it, _ -> if (it == 1 && tries.incrementAndGet() == 1) throw IOException("gone") else piece(it) }.use { t ->
            t[0]
            assertEquals("gone", assertThrows(IOException::class.java) { t[1] }.message)
            assertEquals(1, t[1][0].toInt())
            assertEquals(2, t[2][0].toInt())
        }
    }

    @Test fun closingStopsWhatIsRunning() {
        val started = CountDownLatch(2); val stopped = CountDownLatch(2)
        val t = Together(5, 3) { it, _ -> if (it == 0) piece(0) else { started.countDown(); try { Thread.sleep(60_000) } finally { stopped.countDown() }; piece(it) } }
        t[0]
        assertTrue(started.await(2, TimeUnit.SECONDS))
        t.close()
        assertTrue(stopped.await(2, TimeUnit.SECONDS))
    }

    @Test fun afterTroubleOneAtATime() {
        val now = AtomicInteger(); val most = AtomicInteger()
        Together(12, 3) { i, slowDown ->
            if (i == 0) slowDown()
            if (i > 2) most.accumulateAndGet(now.incrementAndGet(), ::maxOf)
            Thread.sleep(4)
            if (i > 2) now.decrementAndGet()
            piece(i)
        }.use { t -> assertEquals((0 until 12).toList(), (0 until 12).map { t[it][0].toInt() }) }
        assertEquals(1, most.get())
    }

    @Test fun largePiecesAreAskedTwoAtATime() {
        val furthest = AtomicInteger()
        Together(9, 3) { i, _ -> furthest.accumulateAndGet(i, ::maxOf); ByteArray(6 * 1024 * 1024) }.use { t ->
            t[0]; t[4]; Thread.sleep(50)
            assertEquals(5, furthest.get())
        }
    }
}

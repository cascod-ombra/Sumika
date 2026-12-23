package io.github.cascodombra.sumika.anime.tv

import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Asks for some pieces at the same time and gives them in order: a site that is slow for one request is often not slow
 * for three. For one reader, that goes forward. At most [width] pieces are kept,
 * two when they are large, and only one is asked for after [get] calls slowDown.
 */
internal class Together(private val count: Int, private val width: Int, private val get: (n: Int, slowDown: () -> Unit) -> ByteArray) : AutoCloseable {
    private val workers = Executors.newFixedThreadPool(width) { Thread(it, "tv-piece").apply { isDaemon = true } }
    private val asked = HashMap<Int, Future<ByteArray>>()
    private var largest = 0
    @Volatile private var alone = false

    /** Something went wrong: perhaps the site does not like so many requests. */
    private fun slowDown() { alone = true }

    operator fun get(i: Int): ByteArray {
        asked.keys.filter { it < i }.forEach { asked.remove(it)?.cancel(true) }
        for (n in i until minOf(i + if (alone) 1 else if (largest > LARGE) 2 else width, count)) asked.getOrPut(n) { workers.submit<ByteArray> { get.invoke(n, ::slowDown) } }
        try {
            return asked.getValue(i).get().also { largest = maxOf(largest, it.size) }
        } catch (e: ExecutionException) {
            // Asking again starts again.
            asked.remove(i)
            throw e.cause ?: e
        }
    }

    override fun close() {
        asked.clear()
        workers.shutdownNow()
    }

    private companion object {
        const val LARGE = 5 * 1024 * 1024
    }
}

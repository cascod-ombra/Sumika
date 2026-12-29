package io.github.cascodombra.sumika.anime.tv

import java.io.IOException
import java.util.ArrayDeque
import kotlin.concurrent.thread

/**
 * Gets what comes next while the television is still taking what came before, so that a slow answer of the source is not
 * a stop on its screen. At most [limit] bytes wait, or one block when it alone is larger.
 */
internal class Ahead(private val limit: Long, private val waiting: (Boolean) -> Unit = {}) {
    private val lock = Object()
    private val ready = ArrayDeque<ByteArray>()
    private var bytes = 0L
    private var ended = false
    private var failure: Throwable? = null

    /** Nobody wants the rest: whoever is filling should give up. */
    @Volatile var stopped = false
        private set

    /** Times the taker found nothing ready, and how long it waited for it in all. The first block is not counted. */
    var gaps = 0
        private set
    var waitedMs = 0L
        private set

    private fun put(block: ByteArray) = synchronized(lock) {
        while (!stopped && bytes > 0 && bytes + block.size > limit) lock.wait()
        if (stopped) throw IOException("Nobody takes it")
        ready += block
        bytes += block.size
        lock.notifyAll()
    }

    private fun take(first: Boolean): ByteArray? = synchronized(lock) {
        if (ready.isEmpty() && !ended) {
            val since = System.nanoTime()
            waiting(true)
            try { while (ready.isEmpty() && !ended) lock.wait() } finally { waiting(false) }
            if (!first && ready.isNotEmpty()) { gaps++; waitedMs += (System.nanoTime() - since) / 1_000_000 }
        }
        val block = ready.poll()
        if (block != null) { bytes -= block.size; lock.notifyAll() } else failure?.let { throw it }
        block
    }

    /** [fill] runs on a thread of its own and hands over blocks it does not touch again; [send] gets them in order, here. */
    fun run(fill: (put: (ByteArray) -> Unit) -> Unit, send: (ByteArray) -> Unit) {
        val filler = thread(name = "tv-ahead", isDaemon = true) {
            val why = runCatching { fill(::put) }.exceptionOrNull()
            synchronized(lock) { failure = why; ended = true; lock.notifyAll() }
        }
        try {
            var first = true
            while (true) { send(take(first) ?: return); first = false }
        } finally {
            synchronized(lock) { stopped = true; ready.clear(); bytes = 0; lock.notifyAll() }
            // Also out of a read or a pause between two tries.
            filler.interrupt()
        }
    }
}

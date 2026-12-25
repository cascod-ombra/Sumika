package io.github.cascodombra.sumika.download

/** Both queues use the same rules, including when a failed item is paused. */
interface QueueEntry<T> {
    val downloadId: Long
    val error: String?
    val paused: Boolean
    val canRun: Boolean get() = error == null && !paused
    fun withStatus(paused: Boolean, error: String?): T
}

internal fun List<QueueEntry<*>>.hasRunnable() = any { it.canRun }

/** Accessed under the queue lock. Only Pause all holds future automatic downloads. */
internal class QueueControl(held: Boolean = false) {
    private var hold = held

    fun savedHold(queue: List<QueueEntry<*>>): Boolean {
        hold = hold && queue.any { it.paused }
        return hold
    }

    fun <T : QueueEntry<T>> pause(queue: List<T>, id: Long?, paused: Boolean): List<T> {
        if (id == null) hold = paused && queue.isNotEmpty()
        return queue.map {
            if ((id == null || it.downloadId == id) && it.paused != paused) it.withStatus(paused, it.error) else it
        }
    }

    fun <T : QueueEntry<T>> enqueue(queue: List<T>, items: List<T>, downloaded: Set<Long>, automatic: Boolean): List<T> {
        val wanted = items.distinctBy { it.downloadId }.filter { it.downloadId !in downloaded }.associateBy { it.downloadId }
        val existing = queue.mapTo(HashSet()) { it.downloadId }
        val updated = if (automatic) queue else queue.map {
            if (it.downloadId in wanted && !it.canRun) it.withStatus(false, null) else it
        }
        return updated + wanted.values.filter { it.downloadId !in existing }.map { it.withStatus(automatic && hold, null) }
    }

    companion object {
        const val HOLD = "hold"
    }
}

internal fun <T : QueueEntry<T>> List<T>.retryFailed(id: Long? = null): List<T> = map {
    if (it.error != null && (id == null || it.downloadId == id)) it.withStatus(false, null) else it
}

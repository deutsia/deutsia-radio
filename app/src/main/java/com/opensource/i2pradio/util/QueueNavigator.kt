package com.opensource.i2pradio.util

/**
 * The list that the dial shows, always with [current] in it. When that one leaves the library
 * list [now], for example with its heart, it keeps its place from [before], as in [QueueNavigator].
 */
fun <T : Any> queueAround(now: List<T>, before: List<T>, current: T?, id: (T) -> Long): List<T> {
    if (current == null) return now
    // Nobody knows its place, so it has no neighbours.
    if (id(current) <= 0L) return listOf(current)
    if (now.any { id(it) == id(current) }) return now
    val present = now.associateBy(id)
    val place = before.indexOfFirst { id(it) == id(current) }
    if (place < 0) return listOf(current) + now
    val kept = before.mapNotNull { if (id(it) == id(current)) current else present[id(it)] }
    return kept + now.filter { new -> before.none { id(it) == id(new) } }
}

/**
 * Finds the station that next and previous lead to. Works on station ids only.
 *
 * The queue is the library as it is listed now. The playing station can leave that
 * list, e.g. when its heart is removed, so the last queue that had it is remembered:
 * its neighbours there are still the right ones.
 *
 * Not thread-safe: every call belongs on the main thread.
 */
class QueueNavigator {
    private var lastQueue = emptyList<Long>()

    /** Keep [queue] as the place of [current], unless only an older one still knows that place. */
    fun remember(queue: List<Long>, current: Long) {
        if (current in queue || current !in lastQueue) lastQueue = queue
    }

    /**
     * @param direction 1 for the next station, -1 for the previous one. Wraps around.
     * @return null if there is no other station
     */
    fun next(queue: List<Long>, current: Long, direction: Int): Long? {
        remember(queue, current)
        val place = lastQueue.indexOf(current)
        if (place < 0) return if (direction > 0) queue.firstOrNull() else queue.lastOrNull()
        val present = queue.toSet()
        return (1 until lastQueue.size)
            .map { lastQueue[(place + direction * it).mod(lastQueue.size)] }
            .firstOrNull { it in present }
            // None of the old neighbours is left, but there may be new stations.
            ?: (if (direction > 0) queue.firstOrNull() else queue.lastOrNull())?.takeIf { it != current }
    }
}

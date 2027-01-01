package digital.anchorstudio.soundprint

internal enum class ClapPriority(val label: String) { HIGH("High"), NORMAL("Normal"), LOW("Low") }

internal data class ClapAssignment(val id: String, val priority: ClapPriority)

/** List order is assignment order. Re-selecting an existing priority is a no-op. */
internal fun List<ClapAssignment>.assign(id: String, priority: ClapPriority): List<ClapAssignment> {
    if (any { it.id == id && it.priority == priority }) return this
    return filterNot { it.id == id } + ClapAssignment(id, priority)
}

/** The input is already in the library's title order. Keep explicit Normal ahead of defaults. */
internal fun <T> orderClapTracks(
    tracks: Collection<T>, assignments: List<ClapAssignment>, id: (T) -> String
): List<T> {
    if (assignments.isEmpty()) return if (tracks is List<T>) tracks else tracks.toList()
    val remaining = tracks.associateByTo(linkedMapOf(), id)
    val groups = assignments.groupBy { it.priority }
    fun take(priority: ClapPriority) = groups[priority].orEmpty().mapNotNull { remaining.remove(it.id) }
    return buildList(tracks.size) {
        addAll(take(ClapPriority.HIGH))
        addAll(take(ClapPriority.NORMAL))
        val low = take(ClapPriority.LOW)
        addAll(remaining.values)
        addAll(low)
    }
}

/**
 * Only pending IDs survive planning. A priority edit can reorder the remainder, never
 * repopulate it. Removing the ID before decoding also protects in-flight and failed retries.
 */
internal class ClapAnalysisQueue {
    var calibration: List<String> = emptyList()
    private val pending = linkedSetOf<String>()
    private var order: List<ClapAssignment>? = null
    private var iterator = emptyList<String>().iterator()

    fun add(id: String) {
        check(order == null)
        pending.add(id)
    }

    fun next(assignments: List<ClapAssignment>): String? {
        if (assignments != order) {
            order = assignments
            // Calibrate only among untouched tracks. Manual choices always take precedence.
            val reserved = assignments.mapTo(hashSetOf()) { it.id }
            val probes = calibration.filter { it in pending && it !in reserved }
                .map { ClapAssignment(it, ClapPriority.NORMAL) }
            iterator = orderClapTracks(pending, assignments + probes) { it }.iterator()
        }
        if (!iterator.hasNext()) return null
        return iterator.next().also { pending.remove(it) }
    }
}

/** Pin the worker's current song outside the scrollable priority list. Keep search scoped to matches. */
internal fun <T> splitScanQueue(
    ordered: List<T>, currentId: String?, id: (T) -> String
): Pair<T?, List<T>> {
    if (currentId == null) return null to ordered
    val activeIndex = ordered.indexOfFirst { id(it) == currentId }
    if (activeIndex < 0) return null to ordered
    // No full-library copy on every track change.
    val waiting = object : AbstractList<T>() {
        override val size = ordered.size - 1
        override fun get(index: Int): T =
            ordered[if (index < activeIndex) index else index + 1]
    }
    return ordered[activeIndex] to waiting
}

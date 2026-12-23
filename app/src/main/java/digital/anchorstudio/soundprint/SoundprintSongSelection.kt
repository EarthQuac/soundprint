package digital.anchorstudio.soundprint

/** A filter determines the scope of Select all, never the lifetime of a selection. */
internal data class SoundprintSongSelection(
    val active: Boolean = false,
    val ids: Set<String> = emptySet()
) {
    fun toggle(id: String) = SoundprintSongSelection(true, if (id in ids) ids - id else ids + id)
    fun allShown(shown: Set<String>) = shown.isNotEmpty() && ids.containsAll(shown)
    fun toggleShown(shown: Set<String>) =
        SoundprintSongSelection(true, if (allShown(shown)) ids - shown else ids + shown)
    fun clear() = SoundprintSongSelection(active = true)
    fun retain(available: Set<String>) = copy(ids = ids.intersect(available))
    fun completed(done: Set<String>): SoundprintSongSelection {
        val remaining = ids - done
        return SoundprintSongSelection(remaining.isNotEmpty(), remaining)
    }
}

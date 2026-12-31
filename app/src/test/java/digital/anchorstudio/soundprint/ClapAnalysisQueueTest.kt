package digital.anchorstudio.soundprint

import org.junit.Test

class ClapAnalysisQueueTest {
    @Test fun untouchedLibraryKeepsTheDatabaseTitleOrder() {
        val ids = listOf("z-id", "x-id", "a-id")
        val queue = ClapAnalysisQueue()
        ids.forEach(queue::add)
        check(generateSequence { queue.next(emptyList()) }.toList() == ids)
    }

    @Test fun explicitGroupsAreFifoAndNormalPrecedesUntouchedSongs() {
        val tracks = ('A'..'H').map { it.toString() }
        val edits = emptyList<ClapAssignment>()
            .assign("F", ClapPriority.LOW).assign("A", ClapPriority.LOW)
            .assign("H", ClapPriority.NORMAL).assign("G", ClapPriority.NORMAL)
            .assign("E", ClapPriority.HIGH).assign("C", ClapPriority.HIGH)
            .assign("E", ClapPriority.HIGH)
        check(orderClapTracks(tracks, edits) { it } == listOf("E","C","H","G","B","D","F","A"))
    }

    @Test fun liveEditsOnlyReorderUnclaimedSongsAcrossPages() {
        val queue = ClapAnalysisQueue()
        val ids = (0..1000).map { "track-$it" }
        ids.forEach(queue::add)
        queue.add(ids.first())
        val taken = mutableListOf<String>()
        var edits = emptyList<ClapAssignment>()
        fun take() { taken.add(checkNotNull(queue.next(edits))) }
        take() // A decoder is still busy with track 0.
        edits = edits.assign(ids[0], ClapPriority.HIGH)
            .assign(ids[1], ClapPriority.LOW)
            .assign(ids[999], ClapPriority.HIGH)
            .assign(ids[700], ClapPriority.HIGH)
        take()
        edits = edits.assign(ids[700], ClapPriority.LOW)
            .assign(ids[901], ClapPriority.NORMAL)
            .assign(ids[500], ClapPriority.HIGH)
            .assign(ids[999], ClapPriority.NORMAL)
        take()
        take()
        check(taken == listOf(ids[0], ids[999], ids[500], ids[901]))
        edits = edits.assign(ids[1], ClapPriority.HIGH).assign(ids[2], ClapPriority.LOW)
        take()
        check(taken.last() == ids[1])
        val rest = generateSequence { queue.next(edits) }.toList()
        check(rest.first() == ids[3] && rest.takeLast(2) == listOf(ids[700], ids[2]))
        check((taken + rest).size == ids.size && (taken + rest).toSet() == ids.toSet())
        check(queue.next(edits.assign(ids[0], ClapPriority.LOW)) == null)
    }

    @Test fun activeSongStaysAboveHighPrioritiesInAssignmentOrder() {
        val tracks = listOf("Adele", "Alvin", "Beat It", "Benson")
        val edits = emptyList<ClapAssignment>()
            .assign("Adele", ClapPriority.LOW)
            .assign("Benson", ClapPriority.HIGH)
            .assign("Alvin", ClapPriority.HIGH)
        val ordered = orderClapTracks(tracks, edits) { it }
        val (active, waiting) = splitScanQueue(ordered, "Adele") { it }
        check(active == "Adele")
        check(waiting == listOf("Benson", "Alvin", "Beat It"))
        check(splitScanQueue(ordered, null) { it }.second === ordered)
        val filtered = listOf("Alvin")
        check(splitScanQueue(filtered, "Adele") { it } == (null to filtered))
        check("Scoring with CLAP".moodScanText() == "Analysing mood")
    }
}

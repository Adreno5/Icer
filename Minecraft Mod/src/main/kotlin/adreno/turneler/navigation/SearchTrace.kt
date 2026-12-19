package adreno.turneler.navigation

/** A bounded sample of real expansions and discarded candidates, never a source of input. */
class SearchTrace {
    private val open = ArrayList<PadAim>()
    private val lost = ArrayList<PadAim>()
    var visited = 0
        private set
    var discarded = 0
        private set
    var limited = false
        internal set

    fun explore(p: Point2, y: Double) = record(open, visited++, p, y)
    fun reject(p: Point2, y: Double) = record(lost, discarded++, p, y)

    fun merge(other: SearchTrace) {
        val before = visited
        val dropped = discarded
        for (aim in other.open) explore(aim.p, aim.y)
        for (aim in other.lost) reject(aim.p, aim.y)
        visited = before + other.visited
        discarded = dropped + other.discarded
        limited = limited || other.limited
    }

    // Keep the first neighbourhood and a rotating sample of the frontier.
    private fun record(rows: ArrayList<PadAim>, index: Int, p: Point2, y: Double) {
        if (rows.size < 96) rows.add(PadAim(p, y))
        else if (index % 8 == 0) rows[32 + (index / 8) % 64] = PadAim(p, y)
    }

    fun snapshot() = SearchReading(open.toList(), lost.toList(), visited, discarded, limited)
}

data class SearchReading(val probes: List<PadAim> = emptyList(), val rejected: List<PadAim> = emptyList(),
                         val visited: Int = 0, val discarded: Int = 0, val limited: Boolean = false)

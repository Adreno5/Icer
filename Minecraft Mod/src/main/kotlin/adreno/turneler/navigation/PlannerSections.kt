package adreno.turneler.navigation

import kotlin.math.*

/** A sampled centre and the measured free travel of the hull centre towards the closer bank. */
internal data class PlannerStation(val point: Point2, val room: Double)

internal class PlannerSections(private val world: NavigationEnvironment, private val widthLimit: Double,
    private val probeBudget: Int = IcerSettings.DEFAULT.int(IcerParameter.BEAM)) {
    companion object {
        // One post-damping tick from rest moves by its applied impulse. This is a search/fit
        // resolution, NOT an allowance to cross a bank; reach() only returns tested free travel.
        private val weakestTick = minOf(IcerPhysics.BARE_TURN, IcerPhysics.REVERSE, IcerPhysics.FORWARD)
        fun resolution(p: Point2) = maxOf(weakestTick, Math.ulp(p.x), Math.ulp(p.z))
    }

    /** A ray is a sweep of the hull, not a series of independent tests beyond a possible divider. */
    fun reach(from: Point2, dir: Point2, limit: Double): Double {
        if (RouteSafety.chord(from, from + dir * limit, world)) return limit
        var lo = 0.0
        var hi = limit
        val precision = resolution(from)
        while (hi - lo > precision) {
            val mid = (lo + hi) / 2.0
            if (RouteSafety.chord(from + dir * lo, from + dir * mid, world)) lo = mid else hi = mid
        }
        return lo
    }

    private data class Banks(val lo: Double, val hi: Double) {
        fun station(origin: Point2, axis: Point2, offset: Double) =
            PlannerStation(origin + axis * offset, min(offset - lo, hi - offset).coerceAtLeast(0.0))
        val middle get() = (lo + hi) / 2.0
    }

    private fun banks(origin: Point2, axis: Point2, offset: Double): Banks {
        val seed = origin + axis * offset
        return Banks(offset - reach(seed, axis * -1.0, widthLimit), offset + reach(seed, axis, widthLimit))
    }

    fun at(origin: Point2, heading: Point2): PlannerStation {
        val axis = heading.normal()
        return banks(origin, axis, 0.0).station(origin, axis, 0.0)
    }

    fun start(origin: Point2, heading: Point2): PlannerStation {
        val axis = heading.normal()
        val b = banks(origin, axis, 0.0)
        return b.station(origin, axis, b.middle)
    }

    /** On a block floor, the set of tiles beneath the AABB changes only when one of its four
     * edges crosses an integer coordinate. Test every open interval on the slice, even when it
     * is too narrow to contain a regular probe. Supplement those events for sub-block shapes
     * and adapters which expose only occupancy/sweep predicates, not their shape coordinates. */
    private fun seedOffsets(origin: Point2, axis: Point2, extent: Double): List<Double> {
        val contacts = sortedSetOf(-extent, extent)
        fun boundaries(centre: Double, component: Double) {
            if (component == 0.0) return
            for (edge in listOf(centre - IcerRoute.HULL_HALF_WIDTH, centre + IcerRoute.HULL_HALF_WIDTH)) {
                val span = abs(component) * extent
                for (block in ceil(edge - span).toInt()..floor(edge + span).toInt()) {
                    val t = (block - edge) / component
                    if (t in -extent..extent) contacts += t
                }
            }
        }
        boundaries(origin.x, axis.x)
        boundaries(origin.z, axis.z)
        val probes = contacts.toMutableSet()
        val precision = resolution(origin)
        for ((a, b) in contacts.zipWithNext()) {
            probes += (a + b) / 2.0 // witness for this entire block-footprint interval
            val n = ceil((b - a) / precision).toInt().coerceIn(1, probeBudget)
            for (i in 0 until n) probes += a + (b - a) * ((i + 0.5) / n)
        }
        return probes.sorted()
    }

    /** One exit per connected interval on the forward face of the scan cell. If an island hides
     * its midpoint, split by visibility from the previous station instead of jumping across it. */
    fun exits(from: Point2, forward: Point2, step: Double): List<PlannerStation> {
        val origin = from + forward * step
        val axis = forward.normal()
        val extent = min(step, widthLimit)
        val offsets by lazy(LazyThreadSafetyMode.NONE) { seedOffsets(origin, axis, extent) }
        val sections = ArrayList<Banks>()
        val exits = ArrayList<PlannerStation>()
        fun visit(offset: Double) {
            val seed = origin + axis * offset
            if (sections.any { b -> offset in b.lo..b.hi ||
                    (abs(offset - offset.coerceIn(b.lo, b.hi)) <= resolution(seed) &&
                        RouteSafety.chord(seed, origin + axis * offset.coerceIn(b.lo, b.hi), world)) }) return
            if (!world.ice(seed) || !world.clear(seed, seed)) return
            val b = banks(origin, axis, offset)
            sections += b
            val lo = max(-extent, b.lo)
            val hi = min(extent, b.hi)
            val centre = b.station(origin, axis, b.middle.coerceIn(lo, hi))
            if (RouteSafety.chord(from, centre.point, world)) {
                exits += centre
                return
            }
            val probes = (listOf(lo) + offsets.filter { it > lo && it < hi } + hi).distinct()
            var first = -1
            for (i in 0..probes.size) {
                if (i < probes.size && RouteSafety.chord(from, origin + axis * probes[i], world)) {
                    if (first < 0) first = i
                } else if (first >= 0) {
                    exits += b.station(origin, axis, probes[(first + i - 1) / 2]) // already swept
                    first = -1
                }
            }
        }
        // In unbounded ice both banks saturate at the same distance from the direction of travel.
        visit(0.0)
        if (sections.singleOrNull()?.let { it.lo <= -extent && it.hi >= extent } == true) return exits
        offsets.sortedBy { abs(it) }.forEach(::visit)
        return exits
    }
}

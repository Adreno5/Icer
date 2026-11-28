package adreno.turneler.navigation

import adreno.turneler.navigation.IcerParameter.*
import kotlin.math.ceil

data class IcerRouteSample(val tick: Long, val route: IcerRoute)

/** Owned by the live tick thread. Snapshots contain raw routes, never previously averaged output. */
class IcerRouteHistory {
    private val samples = ArrayDeque<IcerRouteSample>()

    fun clear() = samples.clear()

    fun record(tick: Long, route: IcerRoute?, windowTicks: Int = IcerSettings.DEFAULT.int(HISTORY_TICKS)) {
        if (samples.lastOrNull()?.tick?.let { tick < it } == true) clear()
        while (samples.firstOrNull()?.tick?.let { it < tick - windowTicks + 1 } == true) samples.removeFirst()
        if (samples.lastOrNull()?.tick == tick) samples.removeLast()
        if (route != null) samples.addLast(IcerRouteSample(tick, route))
    }

    /** A fresh route will occupy [tick]; only the preceding window-1 ticks contribute history. */
    fun snapshot(tick: Long, windowTicks: Int = IcerSettings.DEFAULT.int(HISTORY_TICKS)): List<IcerRouteSample> =
        samples.filter { it.tick >= tick - windowTicks + 1 && it.tick < tick }
}

/** Average raw tick samples until each point matures; retain stable geometry and replace only its tail. */
object IcerRouteAverager {
    private data class MeanPoint(val distance: Double, val point: Point2, val ticks: Int, val raw: Point2)

    fun average(fresh: IcerRoute, tick: Long, history: List<IcerRouteSample>,
        environment: NavigationEnvironment, settings: IcerSettings = IcerSettings.DEFAULT,
        incumbent: IcerRoute? = null): IcerRoute {
        val window = settings.int(HISTORY_TICKS)
        if (window == 1) return fresh
        val start = fresh.path.start
        val direction = fresh.tangent(0.0)
        // Both profiles must cover the displacement of the hull centre (width already includes the hull).
        fun sameCorridor(route: IcerRoute, s: Double, freshS: Double, distance: Double) =
            distance <= minOf(route.halfWidth(s), fresh.halfWidth(freshS)) - IcerRoute.HULL_HALF_WIDTH + 1e-9
        fun alignedStart(route: IcerRoute): IcerProjection? {
            val p = route.project(start, (start - route.origin).length())
            if (p.tangent.dot(direction) <= 0.0 || !sameCorridor(route, p.s, 0.0, p.distance)) return null
            // Projection clamps to an endpoint, but the old route has no samples past its end.
            if (p.s >= route.length - 1e-9 && (start - p.point).dot(p.tangent) > 1e-9) return null
            return p
        }
        val retained = incumbent?.takeIf { it.frozenStart || it.frozenTailPoints.isNotEmpty() }
            ?.let(::alignedStart)?.takeIf { RouteSafety.chord(start, it.point, environment) }
        val stable = retained?.takeIf { it.s < incumbent.frozenLength - 1e-9 ||
            (it.s <= 1e-9 && incumbent.frozenStart) }
        val prefix = if (stable != null) incumbent.frozenSuffix(stable.s) else emptyList()
        val anchor = if (stable != null) prefix.lastOrNull()?.p3 ?: stable.point else null
        // Stable prefix points and their handles never enter a new fit. Only travelled geometry is trimmed.
        if (stable != null && (!RouteSafety.chord(fresh.origin, stable.point, environment) ||
                !environment.ice(stable.point) || !prefix.all { RouteSafety.curve(it, environment) })) return fresh
        val offset = anchor?.let { fresh.project(it, (it - start).length()).s } ?: 0.0
        val fixed = if (retained == null) emptyList() else incumbent.frozenTailPoints.filter { it.s >= retained.s - 1e-9 }
        if (fixed.any { old ->
                val p = fresh.project(old.point, old.s - retained!!.s)
                !sameCorridor(incumbent, old.s, p.s, p.distance) ||
                    !RouteSafety.chord(p.point, old.point, environment)
            }) return fresh
        // A held raw route counts once for every tick it was held; group only to avoid re-projecting it.
        val aligned = history.filter { it.tick >= tick - window + 1 && it.tick < tick }
            .distinctBy { it.tick }.groupingBy { it.route }.eachCount().mapNotNull { (route, weight) ->
                val p = alignedStart(route) ?: return@mapNotNull null
                // If the old route starts farther ahead, contribute only once its first station is reached.
                val from = if (p.s <= 1e-9) minOf(0.0, (start - p.point).dot(p.tangent)) else p.s
                Triple(route, from, weight)
            }
        if (aligned.isEmpty() && stable == null && fixed.isEmpty()) return fresh
        val remaining = fresh.length - offset
        if (remaining <= 1e-9 && prefix.isNotEmpty() && fixed.isEmpty()) {
            return IcerRoute.profiled(BezierPath(prefix), fresh.origin, environment,
                settings[WIDTH_LIMIT], fresh.reachesHorizon, prefix.size)
        }
        val count = ceil(remaining / settings[HISTORY_SPACING]).toInt().coerceAtLeast(1)
        val distances = DoubleArray(count + 1) { offset + remaining * it / count }
        val rawPoints = distances.map(fresh::point)
        val tangents = distances.map(fresh::tangent)
        val sums = rawPoints.toMutableList()
        val votes = IntArray(count + 1) { 1 }
        for ((route, oldOffset, ticks) in aligned) {
            // Missing/expired points do not vote. A swept divider between two supported points is
            // different: these are distinct lanes, even if their arithmetic mean happens to be on ice.
            val usable = ArrayList<Pair<Int, Point2>>()
            var divided = false
            for (i in distances.indices) {
                val s = oldOffset + distances[i]
                if (s < -1e-9 || s > route.length + 1e-9) continue
                val old = route.point(s)
                if (!sameCorridor(route, s, distances[i], (old - rawPoints[i]).length()) ||
                    route.tangent(s).dot(tangents[i]) <= 0.0 || !environment.ice(old) || !environment.clear(old, old)) continue
                if (!RouteSafety.chord(rawPoints[i], old, environment)) { divided = true; break }
                usable += i to old
            }
            if (!divided) for ((i, old) in usable) {
                sums[i] = sums[i] + old * ticks.toDouble()
                votes[i] += ticks
            }
        }
        if (stable == null && fixed.isEmpty() && votes.all { it == 1 }) return fresh
        val means = distances.indices.map { i ->
            if (i == 0 && anchor != null) MeanPoint(offset, anchor, window, anchor)
            else MeanPoint(distances[i], sums[i] * (1.0 / votes[i]), votes[i], rawPoints[i])
        }.toMutableList()
        // Agreement can fail at an earlier point and resume later. Such mature knots also stay fixed.
        var fixedDistance = offset
        val fixedMeans = fixed.map { old ->
            fixedDistance = fresh.project(old.point, old.s - retained!!.s).s.coerceAtLeast(fixedDistance)
            MeanPoint(fixedDistance, old.point, window, old.point)
        }
        means.removeAll { candidate -> candidate.point != anchor &&
            fixedMeans.any { kotlin.math.abs(it.distance - candidate.distance) <= 1e-9 } }
        means.addAll(fixedMeans)
        means.sortBy { it.distance }
        val points = means.map { it.point }
        val weights = means.map { it.ticks }.toIntArray()
        fun fit(tail: List<Point2>, ticks: IntArray): IcerRoute? {
            // The mean is always formed from raw history. Reusing a frozen prefix is not recursive averaging.
            if (tail.size < 2 || !RouteSafety.chord(fresh.origin, prefix.firstOrNull()?.p0 ?: tail.first(), environment))
                return null
            val joinHandle = prefix.lastOrNull()?.let { it.p3 - it.p2 }
            val curves = PlannerCurveFit.validated(tail, environment, joinHandle) ?: return null
            // Endpoints need a full window of contributing ticks before their cubic can freeze.
            val mature = (0 until tail.lastIndex).takeWhile { ticks[it] >= window && ticks[it + 1] >= window }.size
            return IcerRoute.profiled(BezierPath(prefix + curves), fresh.origin, environment,
                settings[WIDTH_LIMIT], fresh.reachesHorizon,
                prefix.size + mature, ticks[0] >= window,
                tail.indices.filter { it > mature && ticks[it] >= window }.map { prefix.size + it })
        }
        fit(points, weights)?.let { return it }
        // Two individually valid routes can average across a dry island or an obstacle.
        // A safe stable prefix remains fixed even if the mean tail cannot be joined safely.
        if (stable != null || fixed.isNotEmpty()) {
            val rawTail = means.map { it.raw }
            val rawTicks = means.map { if (it.point == it.raw && it.ticks >= window) window else 1 }.toIntArray()
            fit(rawTail, rawTicks)?.let { return it }
            if (fixed.isNotEmpty()) {
                val (index, suffix) = incumbent!!.suffix(retained!!.s)
                if (RouteSafety.chord(fresh.origin, suffix.first().p0, environment) && suffix.all { RouteSafety.curve(it, environment) }) {
                    val frozen = (incumbent.frozenSegments - index).coerceAtLeast(0)
                    return IcerRoute.profiled(BezierPath(suffix), fresh.origin, environment,
                        settings[WIDTH_LIMIT], false, frozen,
                        frozen > 0 || (retained.s <= 1e-9 && incumbent.frozenStart),
                        fixed.map { it.index - index })
                }
            }
            if (prefix.isNotEmpty()) return IcerRoute.profiled(BezierPath(prefix), fresh.origin, environment,
                settings[WIDTH_LIMIT], false, prefix.size)
        }
        return fresh
    }

}

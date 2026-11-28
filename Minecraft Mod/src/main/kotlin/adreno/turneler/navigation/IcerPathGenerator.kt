package adreno.turneler.navigation

import kotlin.math.*
import adreno.turneler.navigation.IcerParameter.*

data class IcerProjection(
    val point: Point2,
    val tangent: Point2,
    val curvature: Double,
    val s: Double,
    val distance: Double,
)

/** A mature knot beyond the continuously stable prefix. */
data class IcerFrozenPoint(val index: Int, val s: Double, val point: Point2)

/** A local centre line with mature knots. Width and friction belong to this terrain snapshot. */
class IcerRoute(
    val path: BezierPath,
    val origin: Point2,
    private val halfWidths: DoubleArray,
    private val frictions: DoubleArray,
    val reachesHorizon: Boolean = false,
    val frozenSegments: Int = 0,
    val frozenStart: Boolean = frozenSegments > 0,
    val frozenTailPoints: List<IcerFrozenPoint> = emptyList(),
) {
    internal val guidance by lazy { IcerGuidance.build(this) }
    private val arcs = path.segments.map { curve ->
        val polygon = (curve.p1 - curve.p0).length() + (curve.p2 - curve.p1).length() +
            (curve.p3 - curve.p2).length()
        val divisions = ceil(polygon * 8.0).toInt().coerceIn(16, 4000)
        DoubleArray(divisions + 1).also { arc ->
            var previous = curve.p0
            for (i in 1..divisions) {
                val point = curve.point(i.toDouble() / divisions)
                arc[i] = arc[i - 1] + (point - previous).length()
                previous = point
            }
        }
    }
    private val offsets = DoubleArray(arcs.size + 1).also { values ->
        for (i in arcs.indices) values[i + 1] = values[i] + arcs[i].last()
    }
    val length: Double get() = offsets.last()
    internal val hasForwardGeometry = length.isFinite() && length > 0.0 &&
        path.segments.zipWithNext().all { (a, b) -> a.p3 == b.p0 }
    val frozenLength: Double get() = offsets[frozenSegments.coerceIn(0, arcs.size)]

    internal fun segmentParameter(s: Double, incomingAtJoin: Boolean = false): Pair<Int, Double> {
        val distance = s.coerceIn(0.0, length)
        val found = offsets.binarySearch(distance)
        val index = if (incomingAtJoin && found > 0) found - 1 else if (found >= 0) found.coerceAtMost(arcs.lastIndex)
            else (-found - 2).coerceIn(0, arcs.lastIndex)
        val arc = arcs[index]
        val localDistance = distance - offsets[index]
        val sampleFound = arc.binarySearch(localDistance)
        val sample = if (sampleFound >= 0) sampleFound.coerceAtMost(arc.lastIndex - 1)
            else (-sampleFound - 2).coerceIn(0, arc.lastIndex - 1)
        val fraction = ((localDistance - arc[sample]) / (arc[sample + 1] - arc[sample]).coerceAtLeast(1e-9))
            .coerceIn(0.0, 1.0)
        return index to ((sample + fraction) / arc.lastIndex)
    }

    // Existing cubic arc-table knots in route order; only live tracking needs the flat index.
    private val trackingKnots by lazy {
        DoubleArray(1 + arcs.sumOf { it.lastIndex }).also { knots ->
            var i = 0
            for ((j, arc) in arcs.withIndex()) for (k in 1..arc.lastIndex) knots[++i] = offsets[j] + arc[k]
        }
    }

    /** Connected foot of the last measured movement. Unlike [project], never search through a
     * local distance minimum to the other arm of a crossing. The hull can also drift backwards. */
    internal fun trackProjection(position: Point2, hint: Double, travel: Double): IcerProjection {
        fun foot(s: Double): IcerProjection {
            val (p,t,k) = arcPoint(s)
            return IcerProjection(p, t, k, s, (p - position).length())
        }
        val start = hint.coerceIn(0.0, length)
        if (travel == 0.0) return foot(start)
        val origin = point(start)
        var best = start; var bestD2 = (position - origin).lengthSquared()
        var low = start; var high = start
        val knots = trackingKnots
        val match = knots.binarySearch(start)
        val middle = if (match >= 0) match else -match - 1
        for (sign in listOf(-1, 1)) {
            val bound = (start + sign * 2 * travel).coerceIn(0.0, length)
            var aS = start; var a = origin
            var i = if (sign > 0) middle else middle - 1
            while (i in knots.indices && aS != bound) {
                val knot = knots[i]; i += sign
                if (sign * (knot - aS) <= 0.0) continue
                val bS = if (sign * (knot - bound) > 0.0) bound else knot
                val b = point(bS); val chord = b - a; val len2 = chord.lengthSquared()
                val u = if (len2 == 0.0) 0.0 else ((position - a).dot(chord) / len2).coerceIn(0.0, 1.0)
                val d2 = (position - a - chord * u).lengthSquared()
                if (d2 < bestD2) {
                    bestD2 = d2; best = aS + u * (bS - aS); low = min(aS, bS); high = max(aS, bS)
                }
                if (u < 1.0) break
                aS = bS; a = b
            }
        }
        var p = foot(best)
        // Newton on arc length (unit tangent), confined to the winning chord's interval.
        for (i in 0 until 3) {
            val error = p.point - position
            val slope = 1.0 + p.curvature * error.dot(p.tangent.normal())
            if (high == low || slope <= 0.0) break
            val s = (p.s - error.dot(p.tangent) / slope).coerceIn(low, high)
            if (s == p.s) break
            val next = foot(s)
            if (next.distance >= p.distance) break
            p = next
        }
        return p
    }

    /** Polyline seed, then a bounded Newton solve on each eligible cubic. */
    fun project(position: Point2, previousS: Double = 0.0): IcerProjection {
        var bestPoint = path.start
        var bestTangent = path.segments.first().derivative(0.0).unit()
        var bestS = 0.0
        var bestDistanceSquared = Double.POSITIVE_INFINITY
        val ordered = path.segments.indices.map { segmentIndex ->
            val curve = path.segments[segmentIndex]
            val minX = minOf(curve.p0.x, curve.p1.x, curve.p2.x, curve.p3.x)
            val maxX = maxOf(curve.p0.x, curve.p1.x, curve.p2.x, curve.p3.x)
            val minZ = minOf(curve.p0.z, curve.p1.z, curve.p2.z, curve.p3.z)
            val maxZ = maxOf(curve.p0.z, curve.p1.z, curve.p2.z, curve.p3.z)
            val lowerBound = (position.x - position.x.coerceIn(minX, maxX)).pow(2) +
                (position.z - position.z.coerceIn(minZ, maxZ)).pow(2)
            segmentIndex to lowerBound
        }.sortedBy { it.second }
        for ((segmentIndex, lowerBound) in ordered) {
            if (lowerBound > bestDistanceSquared + 1e-9) continue
            val curve = path.segments[segmentIndex]
            val arc = arcs[segmentIndex]
            val divisions = arc.lastIndex
            var local = 0.0
            var seedDistance = Double.POSITIVE_INFINITY
            for (sample in 0 until divisions) {
                val a = curve.point(sample.toDouble() / divisions)
                val b = curve.point((sample + 1.0) / divisions)
                val edge = b - a
                val fraction = ((position - a).dot(edge) / edge.lengthSquared().coerceAtLeast(1e-12))
                    .coerceIn(0.0, 1.0)
                val d = (a + edge * fraction - position).lengthSquared()
                if (d < seedDistance) {
                    seedDistance = d
                    local = (sample + fraction) / divisions
                }
            }
            repeat(12) {
                val delta = curve.point(local) - position
                val derivative = curve.derivative(local)
                val gradient = delta.dot(derivative)
                val slope = derivative.lengthSquared() + delta.dot(curve.secondDerivative(local))
                if (abs(slope) > 1e-9) local = (local - (gradient / slope).coerceIn(-0.2, 0.2)).coerceIn(0.0, 1.0)
            }
            for (candidate in listOf(0.0, local, 1.0)) {
                val point = curve.point(candidate)
                val d = (point - position).lengthSquared()
                val scaled = candidate * divisions
                val sample = scaled.toInt().coerceAtMost(divisions - 1)
                val s = offsets[segmentIndex] + arc[sample] +
                    (arc[sample + 1] - arc[sample]) * (scaled - sample)
                if (d < bestDistanceSquared - 1e-9 ||
                    (abs(d - bestDistanceSquared) <= 1e-9 && abs(s - previousS) < abs(bestS - previousS))
                ) {
                    bestPoint = point
                    bestTangent = curve.derivative(candidate).unit(bestTangent)
                    bestS = s
                    bestDistanceSquared = d
                }
            }
        }
        return IcerProjection(bestPoint, bestTangent, curvature(bestS), bestS, sqrt(bestDistanceSquared))
    }

    private fun sample(values: DoubleArray, s: Double): Double {
        if (values.size == 1 || length == 0.0) return values.first()
        val index = s.coerceIn(0.0, length) / length * values.lastIndex
        val lower = index.toInt()
        val upper = (lower + 1).coerceAtMost(values.lastIndex)
        return values[lower] + (values[upper] - values[lower]) * (index - lower)
    }

    fun halfWidth(s: Double) = maxOf(sample(halfWidths, s), HULL_HALF_WIDTH)

    fun friction(s: Double) = sample(frictions, s)

    fun point(s: Double): Point2 {
        val (index, local) = segmentParameter(s)
        return path.segments[index].point(local)
    }

    /** Trim travelled geometry without refitting the remaining stable cubics. */
    internal fun frozenSuffix(s: Double): List<CubicBezier> {
        if (s >= frozenLength - 1e-9) return emptyList()
        val (index, local) = segmentParameter(s)
        return listOf(path.segments[index].suffix(local)) + path.segments.subList(index + 1, frozenSegments)
    }

    internal fun suffix(s: Double): Pair<Int, List<CubicBezier>> {
        val (index, local) = segmentParameter(s)
        return index to (listOf(path.segments[index].suffix(local)) + path.segments.drop(index + 1))
    }

    /** Actual cubic derivatives. A repeated handle has a one-sided direction but no defined curvature;
     * it is not a reason to spread an artificial curvature over neighbouring straight segments. */
    internal fun arcPoint(s: Double): IcerGuidance.ArcPoint {
        val (index, t) = segmentParameter(s, incomingAtJoin = true)
        val curve = path.segments[index]; val p = curve.point(t); val d = curve.derivative(t)
        val magnitude = hypot(d.x, d.z)
        if (magnitude > 1e-12) return IcerGuidance.ArcPoint(p, Point2(d.x/magnitude,d.z/magnitude),
            d.cross(curve.secondDerivative(t)) / magnitude.pow(3))
        val steps = arcs[index].lastIndex
        val j = ceil(t*steps).toInt().coerceIn(1,steps)
        val chord = curve.point(j.toDouble()/steps) - curve.point((j-1.0)/steps)
        val n = hypot(chord.x,chord.z)
        return IcerGuidance.ArcPoint(p, if (n == 0.0) Point2(0.0,1.0) else Point2(chord.x/n,chord.z/n), 0.0)
    }

    fun tangent(s: Double) = arcPoint(s).tangent
    fun curvature(s: Double) = arcPoint(s).curvature

    companion object {
        const val HULL_WIDTH = 1.375
        const val HULL_HALF_WIDTH = HULL_WIDTH / 2.0
        const val PROFILE_STEP = 1.0

        /** Width and friction must be measured on the actual output curve, including an averaged one. */
        internal fun profiled(path: BezierPath, origin: Point2, environment: NavigationEnvironment,
            widthLimit: Double, reachesHorizon: Boolean,
            frozenSegments: Int = 0, frozenStart: Boolean = frozenSegments > 0,
            frozenTailIndices: List<Int> = emptyList()): IcerRoute {
            val geometry = IcerRoute(path, origin, doubleArrayOf(HULL_HALF_WIDTH), doubleArrayOf(environment.friction(origin)))
            val count = ceil(geometry.length / PROFILE_STEP).toInt() + 1
            val halfWidths = DoubleArray(count)
            val intervals = ceil(geometry.length / HULL_HALF_WIDTH).toInt().coerceAtLeast(1)
            val frictions = DoubleArray(intervals + 1) { i -> environment.friction(geometry.point(geometry.length * i / intervals)) }
            val sections = PlannerSections(environment, widthLimit)
            for (i in 0 until count) {
                val s = geometry.length * i / (count - 1).coerceAtLeast(1)
                val point = geometry.point(s)
                val normal = geometry.tangent(s).normal()
                halfWidths[i] = HULL_HALF_WIDTH + min(sections.reach(point, normal, widthLimit), sections.reach(point, normal * -1.0, widthLimit))
            }
            return IcerRoute(path, origin, halfWidths, frictions, reachesHorizon,
                frozenSegments, frozenStart, frozenTailIndices.map { index ->
                    IcerFrozenPoint(index, geometry.offsets[index],
                        if (index == path.segments.size) path.end else path.segments[index].p0)
                })
        }
    }
}

/**
 * Beam trace through supported, collision-clear ice terrain. At each step, lateral probes
 * pull candidates onto the middle of their local cross-section. Cubics then smooth the trace,
 * and every resulting piece is
 * sampled against the hull footprint and collision adapter before it can be published.
 */
class IcerPathGenerator {
    @Volatile var status = "waiting for ice scan"
        private set

    private data class Trace(val stations: List<PlannerStation>, val direction: Point2,
        val distance: Double, val bend: Double, val clearance: Double) {
        val tip get() = stations.last().point
    }
    private data class Fit(val path: BezierPath, val complete: Boolean)

    fun generate(
        state: BoatState,
        environment: NavigationEnvironment,
        incumbent: IcerRoute? = null,
        horizon: Double = 48.0,
        settings: IcerSettings = IcerSettings.DEFAULT,
    ): IcerRoute? {
        fun reject(reason: String): IcerRoute? { status = reason; return null }
        if (!horizon.isFinite() || horizon <= 0.0) return reject("invalid scan horizon")
        if (!RouteSafety.chord(state.position, state.position, environment)) return reject("no hull-safe ice at start")
        status = "scanning ice"
        val sections = PlannerSections(environment, settings[WIDTH_LIMIT], settings.int(BEAM))
        // An old tangent is useful only on this reachable corridor, facing measured travel. The
        // guide length is one measured tick, not a tuned look-ahead or a substitute for momentum.
        val heading = incumbent?.let { route ->
            PlannerRouteContact.forwardProjection(route, state, environment)?.let { p ->
                route.tangent(min(route.length, p.s + state.speed)).takeIf { it.dot(state.travel) > 0.0 }
            }
        } ?: state.travel
        val start = sections.start(state.position, heading)
        if (!RouteSafety.chord(state.position, start.point, environment)) return reject("start to centre is blocked")
        val initial = Trace(listOf(start), heading, 0.0, 0.0, start.room)
        val steps = listOf(settings[COARSE_STEP], settings[FINE_STEP]).map { min(horizon, it) }.distinct()
        val intervals = ceil(horizon / steps.last())
        if (intervals >= Int.MAX_VALUE) return reject("scan exceeds addressable station count")
        // A guard station lets us split the fitted curve exactly at the requested arc length.
        val depthBudget = intervals.toInt() + 1
        var best: Fit? = null
        search@ for (breadth in listOf(1, settings.int(BEAM)).distinct()) for (step in steps) {
            val fit = trace(initial, sections, environment, step, horizon, depthBudget, breadth) ?: continue
            if (fit.complete) { best = fit; break@search }
            if (best == null || fit.path.length > best.path.length) best = fit
        }
        val fit = best ?: return reject("no connected ice ahead")
        val route = IcerRoute.profiled(fit.path, state.position, environment, settings[WIDTH_LIMIT], fit.complete)
        status = "centre line ${"%.0f".format(route.length)} blocks"
        return route
    }

    private fun trace(initial: Trace, sections: PlannerSections, world: NavigationEnvironment,
        step: Double, horizon: Double, depthBudget: Int, breadth: Int): Fit? {
        var beam = listOf(initial)
        var partial: Fit? = null
        val preference = compareBy<Trace> { it.bend }.thenByDescending { it.clearance }
        fun fit(trace: Trace): Fit? {
            val path = PlannerCurveFit.fit(trace.stations, world) ?: return null
            val complete = path.length >= horizon - 1e-9
            val clipped = if (complete) PlannerCurveFit.prefix(path, horizon) else path
            // De Casteljau preserves the curve; check the final subdivision's actual swept chords too.
            if (clipped !== path && !clipped.segments.all { RouteSafety.curve(it, world) }) return null
            return Fit(clipped, complete)
        }
        fun keep(trace: Trace): Fit? {
            val fitted = fit(trace) ?: return null
            if (fitted.complete) return fitted
            if (fitted.path.length > (partial?.path?.length ?: 0.0)) partial = fitted
            return null
        }
        for (depth in 1..depthBudget) {
            if (Thread.currentThread().isInterrupted) return null
            val next = ArrayList<Trace>()
            for (current in beam) {
                val forward = sections.exits(current.tip, current.direction, step)
                val outgoing = ArrayList<Trace>()
                fun extend(station: PlannerStation) {
                    val delta = station.point - current.tip
                    if (delta.dot(current.direction) < -1e-9 || revisits(current, station.point)) return
                    val direction = delta.unit()
                    outgoing += Trace(current.stations + station, direction, current.distance + delta.length(),
                        current.bend + abs(current.direction.angleTo(direction)), min(current.clearance, station.room))
                }
                forward.forEach(::extend)
                // On an obstructed front, the other two faces of the forward half-cell expose real
                // sideways exits. A wider search also keeps them at junctions before a cul-de-sac.
                if (outgoing.isEmpty() || breadth > 1) {
                    val side = current.direction.normal()
                    sections.exits(current.tip, side, step).forEach(::extend)
                    sections.exits(current.tip, side * -1.0, step).forEach(::extend)
                }
                if (outgoing.isEmpty()) {
                    // A bank can fall between stations. Publish the last reachable hull centre,
                    // not the previous whole stride, and never extend through the bank.
                    val remaining = sections.reach(current.tip, current.direction, step)
                    val end = current.tip + current.direction * remaining
                    if (remaining > 0.0 && end != current.tip && !revisits(current, end) &&
                        RouteSafety.chord(current.tip, end, world)) {
                        keep(current.copy(stations = current.stations + sections.at(end, current.direction),
                            distance = current.distance + remaining))?.let { return it }
                    }
                    keep(current)?.let { return it }
                } else next.addAll(outgoing)
            }
            if (next.isEmpty()) break
            beam = next.sortedWith(preference).distinctBy { cell(it.tip) to cell(it.tip + it.direction * step) }.take(breadth)
            for (candidate in beam) if (candidate.distance >= horizon || depth == depthBudget) {
                keep(candidate)?.let { return it }
            }
        }
        return partial
    }

    private fun cell(p: Point2) = floor(p.x).toInt() to floor(p.z).toInt()

    private fun revisits(trace: Trace, to: Point2): Boolean {
        val from = trace.tip
        val targetCell = cell(to)
        if (targetCell != cell(from) && trace.stations.any { cell(it.point) == targetCell }) return true
        // No crossing an earlier chord to manufacture more horizon in a closed pocket.
        val d = to - from
        for (i in 0 until trace.stations.size - 2) {
            val a = trace.stations[i].point
            val b = trace.stations[i + 1].point
            val edge = b - a
            val den = d.cross(edge)
            if (den == 0.0) continue
            val v = a - from
            if (v.cross(edge) / den in 0.0..1.0 && v.cross(d) / den in 0.0..1.0) return true
        }
        return false
    }
}

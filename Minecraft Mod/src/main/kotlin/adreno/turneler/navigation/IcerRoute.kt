package adreno.turneler.navigation

import kotlin.math.*

data class IcerProjection(val s: Double, val point: Point2, val tangent: Point2, val distance: Double)

/** Split only within each chord. A sample must never bridge a validated corner. */
internal fun sampleChords(vertices: List<Point2>): List<Point2> = buildList {
    if (vertices.isEmpty()) return@buildList
    add(vertices.first())
    for (i in 1 until vertices.size) {
        val a = last()
        val b = vertices[i]
        val d = b - a
        val length = d.length()
        if (length < 1e-9) continue
        val steps = ceil(length * 2.0).toInt()
        for (j in 1 until steps) add(a + d * (j.toDouble() / steps))
        add(b)
    }
}

/**
 * Ordered, immutable road used by the search and by measured execution. An automatic
 * search frontier has no finish plane, even if the next search cannot extend it.
 */
class IcerRoute(
    points: List<Point2>,
    terrain: NavigationEnvironment,
    val terminal: Boolean = false,
    settings: IcerSettings = IcerSettings.DEFAULT,
) {
    val points = sampleChords(points)
    private val arc = DoubleArray(this.points.size)
    private val directions: Array<Point2>
    private val limits = DoubleArray(arc.size)
    private val focus = DoubleArray(arc.size) { 1.0 }
    private val walls = BooleanArray(arc.size)
    private val retention = DoubleArray(arc.size)
    private class Passage(val s: Double, val p: Point2, val forward: Point2)
    private val passages = ArrayList<Passage>()
    val length get() = arc.last()
    /** The road ends at a physical edge, rather than at the limit of the scan. */
    internal val endsAtBank: Boolean

    init {
        require(this.points.size >= 2) { "A road needs two distinct points" }
        val line = this.points
        for (i in 1..line.lastIndex) arc[i] = arc[i - 1] + (line[i] - line[i - 1]).length()
        directions = Array(line.size) { i ->
            val previous = point(arc[i] - 0.5)
            val next = point(arc[i] + 0.5)
            (next - previous).unit((line[i] - previous).unit())
        }
        val span = settings[IcerParameter.CURVATURE_SPAN]
        // Select the closest point on this arm beside each web. Estimate the through
        // direction from both banks of the bend, not its short approach diagonal.
        if (terrain is IceTerrain && terrain.hasWebs) {
            val closest = HashMap<Point2, Int>()
            for ((i, p) in line.withIndex()) {
                val x = floor(p.x).toInt()
                val z = floor(p.z).toInt()
                for (u in x-2..x+2) for (v in z-2..z+2) {
                    if (!terrain.webAt(u, v)) continue
                    val centre = Point2(u + .5, v + .5)
                    val old = closest[centre]
                    if (old == null || (p - centre).lengthSquared() < (line[old] - centre).lengthSquared())
                        closest[centre] = i
                }
            }
            for ((centre, i) in closest.entries.sortedBy { it.value }) {
                val s = arc[i]
                val axis = (point(s + span) - point(s - span)).unit(directions[i])
                if (abs((line[i] - centre).dot(axis)) < 2 * HULL_HALF)
                    passages.add(Passage(s, line[i], axis))
            }
        }
        val reverseBudget = IcerPhysics.FORWARD * settings[IcerParameter.BRAKE_RESERVE]
        // A scan cut short by the horizon has room to continue. At a real drop
        // in support we must reserve braking distance before the last tile.
        // A drawn finish plane never asks the boat to come to a stop.
        val end = line.last()
        val beyond = end + directions.last() * (2 * HULL_HALF + 0.5)
        endsAtBank = !terminal && !terrain.supportedSweep(end, beyond) &&
            terrain.wallDistance(end, directions.last(), 2 * HULL_HALF + 0.5) == null
        var squared = if (endsAtBank) 0.0 else Double.POSITIVE_INFINITY
        for (i in line.lastIndex downTo 0) {
            val a = max(0.0, arc[i] - span)
            val b = min(length, arc[i] + span)
            val curvature = (tangent(a) - tangent(b)).length() / (b - a)
            val friction = terrain.friction(line[i])
            retention[i] = friction
            if (squared.isFinite() && i < line.lastIndex) {
                val drag = (1.0 - friction) * sqrt(squared)
                squared += 2.0 * (arc[i + 1] - arc[i]) * (reverseBudget + drag)
            }
            val normal = directions[i].normal()
            val left = terrain.clearance(line[i], normal)
            val room = if (left <= 1.5) 0.0 else
                max(0.0, min(left, terrain.clearance(line[i], normal * -1.0)) - 1.5)
            focus[i] = 1.0 / (1.0 + 4.0 * room)
            if (curvature > 1e-9) squared = min(squared, IcerPhysics.FORWARD * (1 / curvature + room))
            limits[i] = sqrt(squared)
            if (squared.isFinite()) {
                val reach = terrain.wallDistance(line[i], directions[i], settings[IcerParameter.WALL_REACH])
                walls[i] = reach != null && reach > 0.0 &&
                    terrain.supportedSweep(line[i], line[i] + directions[i] * reach)
            }
        }
        // Nearest wall sample along the same branch, including approach and exit.
        val reach = settings[IcerParameter.WALL_REACH]
        var nextWall = 0
        for (i in line.indices) {
            while (nextWall < line.size && (!walls[nextWall] || arc[nextWall] < arc[i] - reach)) nextWall++
            if (nextWall < line.size && arc[nextWall] <= arc[i] + reach) focus[i] = 1.0
        }
    }

    // First non-ice cell hit by the square hull, including gaps before a parallel lane.
    private fun NavigationEnvironment.clearance(p: Point2, axis: Point2): Double {
        var distance = wallDistance(p, axis, 8.0) ?: 8.0
        val end = p + axis * distance
        for (x in firstCell(min(p.x, end.x))..lastCell(max(p.x, end.x))) {
            for (z in firstCell(min(p.z, end.z))..lastCell(max(p.z, end.z))) {
                if (iceBlock(x, z) && (this !is IceTerrain || !webAt(x, z))) continue
                val cell = IceObstacle(x.toDouble(), z.toDouble(), x + 1.0, z + 1.0)
                distance = min(distance, cell.entry(p, axis.x, axis.z))
                if (distance <= 1.5) return distance
            }
        }
        return distance
    }

    internal fun offsetWeight(s: Double) = focus[nearest(s)]

    /** Cross-track miss from coasting to the near and far faces. A far aim point
     * can be perfectly straight while the swept hull intersects a hazard en route. */
    internal fun passageMiss(s: Double, state: BoatState, lead: Double): Double {
        if (passages.isEmpty()) return 0.0
        for (gate in passages) {
            if (gate.s < s - 2 * HULL_HALF) continue
            if (gate.s > s + 2 * lead * state.speed + 4 * HULL_HALF) break
            val axis = gate.forward
            val speed = state.velocity.dot(axis)
            if (speed <= IcerPhysics.FORWARD) continue
            val to = gate.p - state.position
            val distance = to.dot(axis)
            val half = (HULL_HALF + .5) * (abs(axis.x) + abs(axis.z))
            if (distance < -half) continue
            val t = max(0.0, distance - half) / speed
            if (t >= lead * 2) continue
            val side = axis.cross(to)
            val drift = axis.cross(state.velocity)
            val enter = abs(side - drift * t)
            val exit = abs(side - drift * ((distance + half) / speed))
            return max(enter, exit) * min(1.0, 2.0 - t / lead)
        }
        return 0.0
    }

    internal fun distanceAt(index: Int) = arc[index]

    private fun segment(s: Double): Int {
        val i = arc.binarySearch(s)
        return (if (i >= 0) i else -i - 2).coerceIn(0, arc.lastIndex - 1)
    }

    private fun fraction(i: Int, s: Double) = ((s - arc[i]) / (arc[i + 1] - arc[i])).coerceIn(0.0, 1.0)

    /** Fractional vertex at an arc distance, for clipping the visible stroke on irregular roads. */
    fun vertexAt(s: Double): Double {
        val i = segment(s)
        return i + fraction(i, s)
    }

    fun point(s: Double): Point2 {
        if (s <= 0.0) return points.first()
        if (s >= length) return points.last()
        val i = segment(s)
        return points[i] + (points[i + 1] - points[i]) * fraction(i, s)
    }

    private fun heading(i: Int, t: Double) =
        (directions[i] * (1.0 - t) + directions[i + 1] * t).unit(directions[i])

    fun tangent(s: Double): Point2 {
        val i = segment(s)
        return heading(i, fraction(i, s))
    }

    private fun nearest(s: Double): Int {
        val i = segment(s)
        return if (s - arc[i] < arc[i + 1] - s) i else i + 1
    }

    internal fun frictionAt(s: Double) = retention[nearest(s)]
    internal fun dragCost(span: Double, settings: IcerSettings): Double {
        var cost = 0.0
        for (i in 1..arc.lastIndex) {
            cost += (min(span, arc[i]) - arc[i - 1]) * settings.iceCost(retention[i])
            if (arc[i] >= span) break
        }
        return cost
    }
    fun speedLimit(s: Double) = limits[nearest(s)]
    fun wallAhead(s: Double) = walls[nearest(s)]

    fun finished(position: Point2, s: Double) =
        terminal && s >= length && (position - points.last()).dot(directions.last()) >= 0.0

    /** Search by distance along this branch, never by global proximity to another arm. */
    fun project(position: Point2, previousS: Double, travel: Double): IcerProjection {
        val hint = previousS.coerceIn(0.0, length)
        val span = 1.5 * (1.0 + abs(travel))
        val lo = max(0.0, hint - span)
        val hi = min(length, hint + span)
        var best = Double.POSITIVE_INFINITY
        var bestS = hint
        var bestIndex = segment(lo)
        var bestT = 0.0
        var i = bestIndex
        while (i < points.lastIndex && arc[i] <= hi) {
            val a = points[i]
            val b = points[i + 1]
            val x = position.x - a.x
            val z = position.z - a.z
            val dx = b.x - a.x
            val dz = b.z - a.z
            val t = ((x * dx + z * dz) / (dx * dx + dz * dz))
                .coerceIn(fraction(i, lo), fraction(i, hi))
            val ex = x - t * dx
            val ez = z - t * dz
            val dist = ex * ex + ez * ez
            val s = if (t == 1.0) arc[i + 1] else arc[i] + (arc[i + 1] - arc[i]) * t
            if (dist < best || dist == best && abs(s - hint) < abs(bestS - hint)) {
                best = dist
                bestIndex = i
                bestT = t
                bestS = s
            }
            i++
        }
        val a = points[bestIndex]
        val b = points[bestIndex + 1]
        return IcerProjection(bestS, a + (b - a) * bestT, heading(bestIndex, bestT), sqrt(best))
    }
}

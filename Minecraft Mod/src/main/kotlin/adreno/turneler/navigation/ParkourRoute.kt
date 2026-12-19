package adreno.turneler.navigation

import java.util.PriorityQueue
import kotlin.math.*

data class PadAim(val p: Point2, val y: Double, val water: Boolean = false, val bubble: Int = 0)

/**
 * A hint for the key search, never proof that a drop is possible. Each leg ends at a
 * real ice block or water surface. Water heights are guidance, never assigned to a boat.
 */
class ParkourRoute(val points: List<PadAim>, val explored: Int) {
    val arc = DoubleArray(points.size)
    private val end = IntArray(points.size)
    val length get() = arc.last()
    val last get() = points.lastIndex
    init {
        for (i in 1..last) arc[i] = arc[i - 1] + (points[i].p - points[i - 1].p).length()
        for (i in last downTo 0) end[i] = if (i == last || !sameLayer(points[i], points[i + 1])) i else end[i + 1]
    }

    fun endOfLeg(i: Int) = end[i]

    /** Stay on this arm of a self crossing. A lower arm can only be entered on actual contact. */
    private fun sameLayer(a: PadAim, b: PadAim) =
        if (a.water || b.water) a.water && b.water && abs(a.y - b.y) < 1.0 else a.y == b.y

    fun locate(at: BoatState, from: Int, distance: Double, ground: GroundSample): Int {
        if (at.ejected || ground.dry || from !in points.indices) return -1
        var i = from
        fun matches(aim: PadAim) = if (aim.water)
            ground.water != null && abs(at.y - aim.y) < 1.4
        else ground.ice && abs(at.y - aim.y) <= 1e-7
        if (ground.supported && !matches(points[i])) {
            i = end[i] + 1
            if (i > last || !matches(points[i])) return -1
        }
        // A valid link can span a missing tile (two cells). Always consider
        // the immediate neighbour, even at rest. Bound any further advancement.
        val bound = max(arc[min(i + 1, end[i])], arc[i] + distance + 2 * HULL_HALF)
        while (i < end[i] && arc[i + 1] <= bound &&
            (points[i + 1].p - at.position).lengthSquared() <= (points[i].p - at.position).lengthSquared()) i++
        return i
    }

    fun ahead(i: Int, distance: Double): Int {
        var j = i
        while (j < last && arc[j] < arc[i] + distance) j++
        return j
    }
}

/** Directed search on exposed ice tops. The same X/Z on two floors has two identities. */
internal object ParkourPath {
    private class Pad(val cell: IcePad, val aim: PadAim, val drag: Double) {
        val p get() = aim.p
        var cost = Double.POSITIVE_INFINITY
        var distance = 0.0
        var entrySpeed = 0.0
        var parent: Pad? = null
    }
    private data class Visit(val pad: Pad, val cost: Double) : Comparable<Visit> {
        override fun compareTo(other: Visit) = cost.compareTo(other.cost)
    }

    private fun accessible(field: IceVolume, tile: IcePad, y: Double): Point2? {
        val p = tile.centre
        if (field.passable(p, p, y)) return p
        // The centre of a single block beside a wall may be obstructed. Try a shifted centre.
        for (scale in doubleArrayOf(0.25, 0.5, 0.75, 1.0, 1.125)) for (d in offsets) {
            val q = p + d * scale
            if (field.passable(q, q, y)) return q
        }
        return null
    }

    private val offsets = listOf(Point2(1.0, 0.0), Point2(-1.0, 0.0), Point2(0.0, 1.0), Point2(0.0, -1.0),
        Point2(1.0, 1.0), Point2(-1.0, 1.0), Point2(1.0, -1.0), Point2(-1.0, -1.0))

    fun find(state: BoatState, field: IceVolume, direction: Point2, horizon: Double,
             settings: IcerSettings, trace: SearchTrace? = null, missed: PadAim? = null): ParkourRoute? {
        val origin = state.position
        val start = field.sample(origin, state.y)
        if (start.dry || state.ejected || !field.passable(origin, origin, state.y)) return null
        val budget = settings.int(IcerParameter.PATH_NODE_BUDGET)
        val pads = LinkedHashMap<IcePad, Pad>()
        val minimum = state.y - settings[IcerParameter.DROP_DEPTH] - 1e-7
        val highest = state.y + when {
            field.hasBubbles -> 6.0
            state.vy > 0.0 -> state.vy * (state.vy + IceVolume.GRAVITY) / (2 * IceVolume.GRAVITY)
            start.water != null -> 1.0
            else -> 1e-7
        }
        for (tile in field.pads.asSequence() + field.waterPads.asSequence()) {
            val water = field.water(tile.x, tile.y - 1, tile.z)
            val height = if (water == null) tile.y.toDouble()
                else tile.y - 1.0 + water.height - field.hullHeight * .65
            if (height > highest || height < minimum ||
                (tile.centre - origin).lengthSquared() > horizon * horizon) continue
            val p = accessible(field, tile, height) ?: continue
            pads[tile] = Pad(tile, PadAim(p, height, water != null, water?.bubble ?: 0),
                if (water == null) settings.iceCost(field.sample(p, height).friction) else 0.0)
        }
        val queue = PriorityQueue<Visit>()
        fun key(x: Int, z: Int) = (x.toLong() shl 32) xor (z.toLong() and 0xffffffffL)
        val grouped = pads.values.groupBy { it.cell.y }.mapValues { (_, all) ->
            all.groupBy { key(it.cell.x shr 3, it.cell.z shr 3) }
        }
        val y = state.y.roundToInt()
        for (pad in pads.values) {
            val delta = pad.p - origin
            val d = delta.length()
            var entryCost = d
            if (start.supported) {
                val cell = pad.cell
                if (if (start.ice) pad.aim.water || cell.y != y else
                        !pad.aim.water || abs(pad.aim.y - state.y) > 1.4) continue
                if (cell.x !in firstCell(origin.x)..lastCell(origin.x) ||
                    cell.z !in firstCell(origin.z)..lastCell(origin.z) || !field.passable(origin, pad.p, state.y)) continue
            } else {
                if (pad.aim.y >= state.y - 1e-7 && state.vy <= 0 || delta.dot(direction) < -HULL_HALF) continue
                val height = state.y - pad.aim.y
                val g = IceVolume.GRAVITY
                val peakTick = ceil(max(0.0, state.vy) / g)
                if (!pad.aim.water && height + peakTick * (state.vy - g * (peakTick - 1) / 2) < -1e-7) continue
                // Vanilla resolves vertical contact *before* the last horizontal move.
                // Bound pre-contact travel by the damped sum of every remaining W impulse.
                // Charge the required correction, otherwise a remote tile tied with
                // "touch the lip and drive" wins just because it entered the queue first.
                val moves = fallTicks(height, state.vy) - 1
                val drift = airTravel(moves)
                val correction = (delta - state.velocity * drift).length()
                val thrust = IcerPhysics.FORWARD * (moves - 0.9f * drift) / (1.0 - 0.9f)
                val excess = max(0.0, correction - sqrt(2.0) * (0.5 + HULL_HALF))
                if (excess > thrust + 1e-7) continue
                entryCost += excess
            }
            pad.cost = entryCost
            pad.distance = d
            pad.entrySpeed = sqrt(state.speed * state.speed + 2 * IcerPhysics.FORWARD * d)
            queue.add(Visit(pad, entryCost))
        }
        var visited = 0
        var best = Double.NEGATIVE_INFINITY
        var target: Pad? = null
        while (queue.isNotEmpty() && visited < budget) {
            if (Thread.currentThread().isInterrupted) return null
            val (a, cost) = queue.remove()
            if (a.cost != cost) continue
            visited++
            trace?.explore(a.p, a.aim.y)
            val fromStart = a.p - origin
            val along = fromStart.dot(direction)
            val cell = a.cell
            val incoming = a.parent?.let { (a.p - it.p).unit(direction) } ?: direction
            // A far toe-hold with nowhere to shed momentum is a poor destination.
            // Prefer a contiguous braking run, measured backwards on the actual approach.
            var runway = 0.0
            if (a.aim.y < state.y && !a.aim.water && start.ice) {
                val dx = incoming.x.roundToInt()
                val dz = incoming.z.roundToInt()
                val airSpeed = IcerPhysics.FORWARD / (1.0 - .9f)
                val stop = airSpeed * airSpeed / (2 * IcerPhysics.FORWARD * settings[IcerParameter.BRAKE_RESERVE])
                for (n in 1..ceil(stop).toInt().coerceAtMost(8)) {
                    val b = pads[IcePad(cell.x - n * dx, cell.y, cell.z - n * dz)] ?: break
                    if (!field.passable(a.p, b.p, a.aim.y)) break
                    runway = min(stop, (a.p - b.p).length())
                }
            }
            // Zigzags and diagonal excursions across a broad pond must not earn
            // more progress than the same useful distance along the through arm.
            val score = fromStart.length() + along + runway * 2 - (cost - fromStart.length()) / 2 -
                settings[IcerParameter.FORWARD_PREFERENCE] * abs(fromStart.cross(direction))
            if (along > 0 && score > best) {
                best = score
                target = a
            }
            fun link(b: Pad, drop: Int) {
                val delta = b.p - a.p
                val d = delta.length()
                if (d < 1e-7 || a.distance + d > horizon || cost + d >= b.cost) return
                val heading = delta * (1 / d)
                val rise = b.aim.y - a.aim.y
                val lift = rise > 1e-7 && a.aim.bubble > 0
                if (rise > 1e-7 && !lift && (!(b.aim.water || a.aim.water) || rise >= .9 || d > 2.5)) return
                if (lift && (rise > 4.25 || d > 9.0)) return
                if (a.distance < 1.0 && (b.p - origin).dot(direction) < -0.25) return
                if (drop > 0 && heading.dot(incoming) < -0.25) return
                // The key search discarded this approach. Only exclude its first
                // direct landing here. A different intermediate pad may lead back to it.
                if (missed != null && a.aim.y == state.y && b.aim.y == missed.y &&
                    (b.p - missed.p).lengthSquared() <= 4 * HULL_HALF * HULL_HALF) return
                val gap = max(0.0, d - 2 * HULL_HALF)
                var entrySpeed = sqrt(a.entrySpeed * a.entrySpeed + 2 * IcerPhysics.FORWARD * d)
                // A long flight cannot keep accelerating as on ice. Once the hull
                // leaves the last cell, retained air speed tends toward W / (1-f).
                // Charge the launch speed required *before* the landing move.
                val flight = if (drop > 0) {
                    val moves = fallTicks(drop.toDouble(), -IceVolume.GRAVITY) - 1
                    val drift = airTravel(moves + 1) - 1.0
                    val impulse = IcerPhysics.FORWARD * (moves - drift) / (1.0 - .9f)
                    val needed = max(.0, d - 1 - 2 * HULL_HALF - impulse) / (1 + drift)
                    // Air damping makes an earlier flight a poor substitute for
                    // a long runway. Carry its bound to the *next* drop.
                    val entry = sqrt(a.entrySpeed * a.entrySpeed + 2 * IcerPhysics.FORWARD * (0.5 + HULL_HALF))
                    val potential = sqrt(state.speed * state.speed + 2 * IcerPhysics.FORWARD * (a.distance + 2 * HULL_HALF))
                    if (needed > potential + IcerPhysics.FORWARD) return
                    val retention = .9f.toDouble().pow(moves + 1)
                    entrySpeed = (entry + IcerPhysics.FORWARD) * retention +
                        IcerPhysics.FORWARD * (1 - retention) / (1 - .9f) + IcerPhysics.FORWARD
                    val excess = max(.0, needed - entry)
                    gap * gap / (moves + 1) + HULL_HALF + needed * needed * settings[IcerParameter.BRAKE_WEIGHT] +
                        excess * settings[IcerParameter.BRAKE_SQUARED]
                } else gap
                val next = cost + d * (1 + b.drag) + (1 - heading.dot(incoming)) * HULL_HALF +
                    flight +
                    (if (b.aim.bubble < 0) settings[IcerParameter.PARTIAL_COST] else 0.0)
                if (next >= b.cost) return
                if (!field.passable(a.p, b.p, max(a.aim.y, b.aim.y))) {
                    trace?.reject(b.p, b.aim.y)
                    return
                }
                b.cost = next
                b.distance = a.distance + d
                b.entrySpeed = entrySpeed
                b.parent = a
                queue.add(Visit(b, next))
            }
            for (dx in -2..2) for (dz in -2..2) {
                val b = pads[IcePad(cell.x + dx, cell.y, cell.z + dz)] ?: continue
                link(b, 0)
            }
            // Only exposed edges can launch. Descending legs are proposals: the real tick
            // simulation still has to miss the upper lip, clear all sides and land on ice.
            if (grouped.size <= 1 || a.aim.bubble <= 0 && (0..3).all { i ->
                pads.containsKey(IcePad(cell.x + offsets[i].x.toInt(), cell.y, cell.z + offsets[i].z.toInt()))
            }) continue
            for ((height, lower) in grouped) {
                val drop = cell.y - height
                if (drop == 0 || drop < 0 && !a.aim.water && !field.hasWater) continue
                if (drop < 0 && a.aim.bubble <= 0 && drop < -1) continue
                val ticks = fallTicks(drop.toDouble(), -IceVolume.GRAVITY)
                val entry = sqrt(state.speed * state.speed + 2 * IcerPhysics.FORWARD * (a.distance + 2 * HULL_HALF))
                val reach = if (drop < 0) (if (a.aim.bubble > 0) 9.0 else 2.5)
                    else 2 + 2 * HULL_HALF + entry * airTravel(ticks) + IcerPhysics.FORWARD * ticks * (ticks + 1) / 2
                val radius = ceil(reach + 1).toInt()
                for (u in ((cell.x - radius) shr 3)..((cell.x + radius) shr 3))
                    for (v in ((cell.z - radius) shr 3)..((cell.z + radius) shr 3))
                        for (b in lower[key(u, v)].orEmpty()) {
                    val delta = b.p - a.p
                    if (delta.lengthSquared() > reach * reach || delta.lengthSquared() < HULL_HALF * HULL_HALF) continue
                    val step = delta.unit()
                    val dx = step.x.roundToInt()
                    val dz = step.z.roundToInt()
                    if (drop > 0 && field.ice(cell.x + dx, cell.y, cell.z + dz)) continue
                    link(b, drop)
                }
            }
        }
        if (queue.isNotEmpty()) trace?.limited = true
        var p = target ?: return null
        val path = ArrayList<PadAim>()
        while (true) {
            path.add(p.aim)
            p = p.parent ?: break
        }
        if (start.air || (path.last().p - origin).lengthSquared() > 1e-8)
            path.add(PadAim(origin, state.y, start.water != null, start.water?.bubble ?: 0))
        path.reverse()
        if (path.size < 2 || start.ice && path.all { !it.water && it.y == state.y }) return null
        return ParkourRoute(path, visited)
    }
}

/** Number of vertical moves to contact, including the next already-damped hook input. */
internal fun fallTicks(height: Double, vy: Double): Int {
    val g = IceVolume.GRAVITY
    val b = -vy - g * 0.5
    return ceil((sqrt(max(0.0, b * b + 2 * g * height)) - b) / g - 1e-9).toInt().coerceAtLeast(1)
}

internal fun airTravel(ticks: Int): Double {
    val f = 0.9f.toDouble()
    return (1 - f.pow(ticks)) / (1 - f)
}

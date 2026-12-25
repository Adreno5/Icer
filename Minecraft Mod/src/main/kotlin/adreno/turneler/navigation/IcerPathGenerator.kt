package adreno.turneler.navigation

import java.util.PriorityQueue
import java.util.concurrent.CompletableFuture
import kotlin.math.*

/** One terrain snapshot per search. No previous search state survives a map edit. */
class IcerPathGenerator {
    fun generate(
        state: BoatState,
        terrain: NavigationEnvironment,
        previous: IcerRoute?,
        horizon: Double,
        settings: IcerSettings = IcerSettings.DEFAULT,
        previousS: Double = 0.0,
        trace: SearchTrace? = null,
    ): IcerRoute? {
        if (!horizon.isFinite() || horizon <= 0 || !terrain.passableChord(state.position, state.position)) return null
        val foot = previous?.project(state.position, previousS, state.speed)
        val approach = if (foot == null) state.forward else {
            val behind = previous.point(foot.s - settings[IcerParameter.CURVATURE_SPAN])
            (foot.point - behind).unit(foot.tangent)
        }
        // A drifting boat can already have turned its bow towards the next corner.
        // Use actual movement to recognise the through road, keeping the incoming arm at rest.
        val heading = if (state.speed > IcerPhysics.FORWARD &&
            (previous == null || state.travel.dot(approach) > 0.0)) state.travel else approach
        val ray = state.position + heading * horizon
        val retained = foot != null && terrain.passableChord(state.position, foot.point)
        val bias = settings[IcerParameter.FORWARD_PREFERENCE]
        val diverges = previous != null && foot != null && previous.points.last().let {
            val ahead = it - foot.point
            ahead.dot(heading) + HULL_HALF < (previous.length - foot.s) * bias
        }
        if ((!retained || diverges) && through(state.position, ray, terrain)) {
            val line = fastLane(state.position, ray, terrain, settings)
            if (trace != null) for (p in sampleChords(line)) trace.explore(p, state.y)
            return checkedRoad(line, terrain, settings, false)
        }
        // A short guide has already reached its local frontier. Searching again *from*
        // the capped endpoint would rotate across its width and then follow our own wake.
        if (!retained) return extend(state, terrain, null, horizon, settings, heading, trace)
        if (previous.length - foot.s <= horizon / 2)
            return extend(state, terrain, null, horizon, settings, approach, trace)

        // Keep independent searches independent of scheduling. Only immutable terrain can
        // leave this thread. Neither task is allowed to query the client or publish a stale plan.
        val alternative = if (trace != null) SearchTrace() else null
        val search = { extend(state, terrain, null, horizon, settings, heading, alternative) }
        val future = if (terrain is IceTerrain) CompletableFuture.supplyAsync(search) else null
        val continued = extend(state, terrain, previous, horizon, settings, approach, trace, previousS)
        val fresh = if (future == null) search() else future.join()
        if (alternative != null) trace?.merge(alternative)
        if (continued == null) return fresh
        if (fresh == null) return continued
        // A branch that really ends early cannot win just because the old guide chose it.
        // Compare the same stretch on each arm, not the direction of a distant hairpin exit.
        val span = min(continued.length, fresh.length)
        fun forward(road: IcerRoute) = (road.point(span) - road.points.first()).dot(heading)
        val gain = fresh.length - continued.length
        val straighter = forward(fresh) - forward(continued)
        val margin = max(2 * HULL_HALF, settings[IcerParameter.CURVATURE_SPAN])
        val saving = if (terrain is IceTerrain && terrain.hasFasterIce)
            continued.dragCost(span, settings) - fresh.dragCost(span, settings) else 0.0
        return if (gain > margin || gain >= -margin && (straighter * bias > margin ||
                straighter >= -margin && saving > HULL_HALF)) fresh else continued
    }

    // Even on a clear straight there may be a faster strip alongside. Only compare
    // lanes reaching the same cross-section. Charge the extra arc and steering and
    // measure the real mix under the hull, including an edge touching slower ground.
    private fun fastLane(start: Point2, end: Point2, terrain: NavigationEnvironment, settings: IcerSettings): List<Point2> {
        val direct = listOf(start, end)
        if (terrain !is IceTerrain || !terrain.hasFasterIce || settings[IcerParameter.ICE_PREFERENCE] == 0.0) return direct
        val distance = (end - start).length()
        if (distance < 2 * HULL_HALF) return direct
        val forward = (end - start).unit()
        val side = forward.normal()
        val n = ceil(distance * 2).toInt()
        var best = direct
        var lowest = Double.POSITIVE_INFINITY
        for (i in 0..16) {
            val offset = ((i + 1) / 2) * (if (i % 2 == 0) .5 else -.5)
            val run = max(settings[IcerParameter.CURVATURE_SPAN] * 2, abs(offset) * 5)
            if (i != 0 && run >= distance) break
            val across = side * offset
            val join = start + forward * run + across
            val finish = end + across
            var loss = hypot(run, offset) - run + if (i == 0) 0.0 else (1 + abs(offset)) * HULL_HALF
            if (loss >= lowest) continue
            if (i != 0 && (!through(start, join, terrain) || !through(join, finish, terrain))) continue
            // A centre exactly on a cell boundary can still be in the original
            // lane after the faster one ends. Check the leading side of the
            // lane change as well, so a disappearing shoulder cannot win.
            if (i != 0) {
                val outer = finish + side * (offset.sign * HULL_HALF)
                if (!terrain.iceBlock(floor(outer.x).toInt(), floor(outer.z).toInt())) continue
            }
            for (k in 1..n) {
                val along = distance * k / n
                val p = start + forward * along + across * min(1.0, along / run)
                loss += settings.iceCost(terrain.friction(p)) * distance / n
                if (loss >= lowest) break
            }
            if (loss < lowest) {
                lowest = loss
                best = if (i == 0) direct else listOf(start, join, finish)
            }
        }
        return best
    }

    private fun through(start: Point2, end: Point2, terrain: NavigationEnvironment): Boolean {
        val delta = end - start
        val n = ceil(delta.length() * 2).toInt().coerceAtLeast(1)
        for (i in 0..n) {
            val p = start + delta * (i.toDouble() / n)
            if (!terrain.iceBlock(floor(p.x).toInt(), floor(p.z).toInt())) return false
        }
        return terrain.passableChord(start, end)
    }

    private fun extend(
        state: BoatState, terrain: NavigationEnvironment, previous: IcerRoute?, horizon: Double,
        settings: IcerSettings, direction: Point2, trace: SearchTrace?, previousS: Double = 0.0,
    ): IcerRoute? {
        val road = ArrayList<Point2>()
        var guide = direction
        var remaining = horizon
        if (previous != null) {
            // A drifting bow can already face the exit of the next turn. Keep the verified
            // branch until halfway to the frontier, leaving room to repair a changed tail.
            val foot = previous.project(state.position, previousS, state.speed)
            if (terrain.passableChord(state.position, foot.point)) {
                guide = foot.tangent
                road.add(foot.point)
                for (i in previous.points.indices) {
                    val s = previous.distanceAt(i)
                    if (s <= foot.s + 1e-9) continue
                    if (s - foot.s > horizon / 2) break
                    val p = previous.points[i]
                    if (!terrain.passableChord(road.last(), p)) {
                        // Make the same approach room as a hand-drawn repair.
                        val back = max(foot.s, s - REPAIR_SAMPLES * 0.5)
                        while (road.size > 1 && horizon - remaining > back - foot.s) {
                            val removed = road.removeLast()
                            remaining += (removed - road.last()).length()
                        }
                        guide = previous.tangent(foot.s + horizon - remaining)
                        break
                    }
                    road.add(p)
                    guide = previous.tangent(s)
                    remaining = horizon - (s - foot.s)
                }
            }
        }
        if (road.isEmpty()) road.add(state.position)
        val seed = road.last()
        var extension = findIcePath(seed, guide, terrain, settings, remaining, trace = trace, y = state.y)
        val length = extension?.zipWithNext()?.sumOf { (a, b) -> (a - b).length() } ?: 0.0
        if (length < remaining * .75 && (extension == null || !terrain.ice(extension.last()))) {
            val edge = RimPath.find(seed, guide, terrain, remaining, settings, trace, state.y)
            if (edge != null && (extension == null ||
                    (edge.last() - extension.last()).dot(guide) > 2 * HULL_HALF &&
                    (edge.last() - seed).length() > length)) extension = simplify(edge, terrain)
            if (terrain is IceTerrain && terrain.hasWalls) {
                val detour = EdgePassages.find(seed, guide, terrain, remaining, settings, trace, state.y)
                if (detour != null && (extension == null ||
                        (detour.last() - seed).length() > (extension.last() - seed).length() + 2 * HULL_HALF))
                    extension = simplify(detour, terrain)
            }
        }
        if (extension != null) {
            for (i in 1 until extension.size) {
                val step = extension[i] - road.last()
                val distance = step.length()
                if (distance >= remaining) {
                    road.add(road.last() + step * (remaining / distance))
                    break
                }
                road.add(extension[i])
                remaining -= distance
            }
        }
        return checkedRoad(eraseLoops(road, terrain), terrain, settings, terminal = false)
    }

    // Only automatic routes may erase a loop. A user-supplied crossing has its own progress
    // semantics. Require an actual short, validated connection, so a parallel return arm
    // separated by a divider, or a genuine hairpin, is never cut across.
    private fun eraseLoops(vertices: List<Point2>, terrain: NavigationEnvironment): List<Point2> {
        val points = sampleChords(vertices)
        if (points.size < 3) return points
        val kept = ArrayList<Point2>(points.size)
        for (p in points) {
            var i = 0
            while (i < kept.lastIndex) {
                val q = kept[i]
                if (abs(p.x - q.x) < HULL_HALF && abs(p.z - q.z) < HULL_HALF &&
                    (p - q).lengthSquared() < HULL_HALF * HULL_HALF &&
                    (i + 3 <= kept.lastIndex || (kept[i + 1] - q).dot(p - kept.last()) < 0.0) &&
                    terrain.passableChord(q, p)) {
                    kept.subList(i + 1, kept.size).clear()
                    break
                }
                i++
            }
            if (kept.lastOrNull() != p) kept.add(p)
        }
        return kept
    }

    /** Repair blocked intervals without overwriting the user's source line or inventing a finish. */
    fun buildRoad(
        points: List<Point2>,
        terrain: NavigationEnvironment,
        settings: IcerSettings = IcerSettings.DEFAULT,
    ): IcerRoute? {
        val line = sampleChords(points)
        if (line.size < 2 || !terrain.passableChord(line.first(), line.first())) return null
        val road = arrayListOf(line.first())
        var i = 0
        while (i < line.lastIndex) {
            if (terrain.passableChord(line[i], line[i + 1])) {
                road.add(line[++i])
                continue
            }
            var end = i + 1
            while (end < line.lastIndex && !terrain.passableChord(line[end], line[end])) end++
            // Leave space to turn on both sides of a blockage. Never skip the destination.
            var last = min(line.lastIndex, end + REPAIR_SAMPLES)
            while (last > end && !terrain.passableChord(line[last], line[last])) last--
            if (!terrain.passableChord(line[last], line[last])) return null
            val first = (road.lastIndex - REPAIR_SAMPLES).coerceAtLeast(0)
            val a = road[first]
            val b = line[last]
            val detour = findIcePath(a, (b - a).unit(), terrain, settings, (b - a).length() + REPAIR_SAMPLES, b)
                ?: return null
            road.subList(first, road.size).clear()
            road.addAll(detour)
            i = last
        }
        return checkedRoad(road, terrain, settings, terminal = true)
    }

    private fun checkedRoad(
        vertices: List<Point2>,
        terrain: NavigationEnvironment,
        settings: IcerSettings,
        terminal: Boolean,
    ): IcerRoute? {
        val line = sampleChords(vertices)
        if (line.size < 2) return null
        for (i in 1 until line.size) if (!terrain.passableChord(line[i - 1], line[i])) return null
        return IcerRoute(line, terrain, terminal, settings)
    }

    private class Cell(val p: Point2, val full: Boolean, val along: Double, val drag: Double = 0.0) {
        val neighbors = ArrayList<Cell>(8)
        var depth = -1
        var room = Int.MAX_VALUE
        var cost = Double.POSITIVE_INFINITY
        var via: Cell? = null
        var parent: Cell? = null
    }

    private data class Visit(val cell: Cell, val cost: Double) : Comparable<Visit> {
        override fun compareTo(other: Visit) = cost.compareTo(other.cost)
    }

    private fun findIcePath(
        start: Point2,
        direction: Point2,
        terrain: NavigationEnvironment,
        settings: IcerSettings,
        reach: Double,
        goal: Point2? = null,
        trace: SearchTrace? = null,
        y: Double = 0.0,
    ): List<Point2>? {
        val budget = settings.int(IcerParameter.PATH_NODE_BUDGET)
        val side = direction.normal()
        // On a featureless sheet the first cells to exhaust a breadth-first queue
        // depend on neighbor ordering. Prefer a clear, supported ray with room for
        // the hull on either side over any such artificial diagonal frontier.
        if (goal == null) {
            val end = start + direction * reach
            val steps = ceil(reach * 2).toInt().coerceAtLeast(1)
            // A transverse one-block seam reaches both banks. Count it only
            // along this ray, never as a sideways link between parallel lanes.
            fun interior(p: Point2): Boolean {
                if (terrain.insideLane(p)) return true
                for (x in firstCell(p.x)..lastCell(p.x)) for (z in firstCell(p.z)..lastCell(p.z)) {
                    if (terrain.laneBlock(x, z)) continue
                    val acrossZ = abs(direction.z) > abs(direction.x)
                    val dx = if (acrossZ) 0 else 1
                    val dz = if (acrossZ) 1 else 0
                    if (!terrain.iceBlock(x - dx, z - dz) || !terrain.iceBlock(x + dx, z + dz)) return false
                }
                return true
            }
            if (terrain.passableChord(start, end) && (0..steps).all { i ->
                    val p = start + direction * (reach * i / steps)
                    interior(p) && interior(p + side * HULL_HALF) && interior(p - side * HULL_HALF)
                }
            ) {
                val line = fastLane(start, end, terrain, settings)
                if (trace != null) for (p in sampleChords(line)) trace.explore(p, y)
                return line
            }
        }
        // Close only the lane just behind the boat. A global half-plane would sever
        // the returning arm of a hairpin. Repairs with a fixed goal may backtrack.
        fun bank(sign: Int): Double {
            var d = 0.5
            while (d <= reach) {
                val p = start + side * (d * sign)
                if (!terrain.laneBlock(floor(p.x).toInt(), floor(p.z).toInt()) || !terrain.clear(p, p)) break
                d += 0.5
            }
            return d
        }
        val left = if (goal == null) bank(-1) else 0.0
        val right = if (goal == null) bank(1) else 0.0
        val sx = (start.x * 2).roundToInt()
        val sz = (start.z * 2).roundToInt()
        val extent = ceil(reach * 2).toInt().coerceIn(2, budget)
        val width = 2 * extent + 1
        // Bounded dense lookup for local roads. Sparse keys avoid quadratic allocation for distant repairs.
        val dense = if (width <= 513) arrayOfNulls<Cell>(width * width) else null
        val sparse = if (dense == null) HashMap<Long, Cell>() else null
        val blocked = Cell(start, false, 0.0)
        fun at(x: Int, z: Int): Cell? {
            val i = x - sx + extent
            val j = z - sz + extent
            if (i !in 0 until width || j !in 0 until width) return null
            val key = j.toLong() * width + i
            val known = dense?.get(key.toInt()) ?: sparse?.get(key)
            if (known != null) return if (known === blocked) null else known

            val p = Point2(x * 0.5, z * 0.5)
            val delta = p - start
            val along = delta.dot(direction)
            val closed = goal == null && along < -0.25 && along > -1.25 && delta.dot(side) in -left..right
            var open = !closed
            // Keep lane centres on the interior grid. At a shared corner, the hull
            // can transition between diagonally touching tiles without losing support.
            if (open) for (u in ((x - 1) shr 1)..(x shr 1)) for (v in ((z - 1) shr 1)..(z shr 1)) {
                if (!terrain.laneBlock(u, v)) open = false
            }
            if (!closed && !open && x % 2 == 0 && z % 2 == 0) {
                val u = x / 2
                val v = z / 2
                open = terrain.iceBlock(u - 1, v - 1) && terrain.iceBlock(u, v) ||
                    terrain.iceBlock(u - 1, v) && terrain.iceBlock(u, v - 1)
            }
            val cell = if (open && terrain.avoidsBank(p, p) && terrain.clear(p, p))
                Cell(p, terrain.insideLane(p), along, if (terrain is IceTerrain && terrain.hasFasterIce)
                    settings.iceCost(terrain.friction(p)) else 0.0) else blocked
            if (cell === blocked) trace?.reject(p, y)
            if (dense != null) dense[key.toInt()] = cell else sparse!![key] = cell
            return if (cell === blocked) null else cell
        }

        var seed: Cell? = null
        var nearest = Double.POSITIVE_INFINITY
        for (x in sx - 2..sx + 2) for (z in sz - 2..sz + 2) {
            val cell = at(x, z) ?: continue
            val d = (start - cell.p).lengthSquared()
            if (d < nearest && terrain.passableChord(start, cell.p)) {
                seed = cell
                nearest = d
            }
        }
        val root = seed ?: return null
        root.depth = 0
        val queue = arrayListOf(root)
        val banks = ArrayDeque<Cell>()
        var goalCell: Cell? = null
        var k = 0
        while (k < queue.size) {
            if (Thread.currentThread().isInterrupted) return null
            val p = queue[k++]
            trace?.explore(p.p, y)
            val x = (p.p.x * 2).toInt()
            val z = (p.p.z * 2).toInt()
            if (goal != null && goalCell == null && (p.p - goal).lengthSquared() <= 0.125 &&
                terrain.passableChord(p.p, goal)
            ) goalCell = p
            val centre = x % 2 != 0 && z % 2 != 0
            var adjacent = 0
            fun dry(u: Int, v: Int) = !terrain.laneBlock((x shr 1) + u, (z shr 1) + v)
            for (i in 0 until (if (centre) STEPS.size else 8)) {
                val (dx, dz) = STEPS[i]
                val staggered = i >= 8
                var q = if (staggered) null else at(x + dx, z + dz)
                // A staggered link is for a missing straight landing only.
                // Otherwise it can cut across the divider of a return lane.
                if (q == null && centre && (if (staggered)
                        dry(dx / 2 * 2, dz / 2 * 2) && dry(dx / 2, dz / 2) && dry(dx.sign, dz.sign)
                    else dry(dx, dz))) {
                    // Follow the local approach around bends, without jumping sideways
                    // into a parallel lane or back across the starting cut.
                    var back = p
                    while (max(abs(p.p.x - back.p.x), abs(p.p.z - back.p.z)) < REPAIR_SAMPLES * 0.5) {
                        back = back.via ?: break
                    }
                    val approach = if (back === root) direction else p.p - back.p
                    val step = Point2(dx.toDouble(), dz.toDouble())
                    if (goal != null || step.dot(approach) > abs(step.cross(approach)) + 1e-9) {
                        val scale = if (staggered) 2 else 4
                        val land = at(x + scale * dx, z + scale * dz)
                        if (land != null && (goal != null || land.along >= -0.25 || p.along <= -1.25)) q = land
                    }
                }
                if (q == null || !terrain.passableChord(p.p, q.p)) continue
                if (q.depth < 0) {
                    if (queue.size >= budget && p.depth < extent) trace?.limited = true
                    if (queue.size >= budget || p.depth >= extent ||
                        goalCell != null && p.depth >= goalCell.depth + 4
                    ) continue
                    q.depth = p.depth + 1
                    q.via = p
                    queue.add(q)
                }
                if (abs(q.p.x - p.p.x) <= 0.5 && abs(q.p.z - p.p.z) <= 0.5) adjacent++
                p.neighbors.add(q)
            }
            if (adjacent < 8) {
                p.room = 1
                banks.addLast(p)
            }
        }
        if (goal != null && goalCell == null) return null
        while (banks.isNotEmpty()) {
            val p = banks.removeFirst()
            for (q in p.neighbors) if (q.room > p.room + 1) {
                q.room = p.room + 1
                banks.addLast(q)
            }
        }

        val bankCost = settings[IcerParameter.BANK_COST]
        val partialCost = settings[IcerParameter.PARTIAL_COST]
        val bias = settings[IcerParameter.FORWARD_PREFERENCE]
        val heap = PriorityQueue<Visit>()
        root.cost = 0.0
        heap.add(Visit(root, 0.0))
        var end = root
        var frontier = root
        var straight = root
        var forwardScore = 0.0
        var best = Double.NEGATIVE_INFINITY
        while (heap.isNotEmpty()) {
            val (p, cost) = heap.remove()
            if (cost > p.cost) continue
            if (goalCell === p) {
                end = p
                break
            }
            if (goal == null) {
                if (p.along > 0 && (p.depth > frontier.depth ||
                        p.depth == frontier.depth && p.along > frontier.along)) frontier = p
                // Depth measures graph connectivity. A wider arm is cheaper, but cannot buy
                // a gratuitous turn at a junction when the through arm is equally long.
                val across = (p.p - start).dot(side)
                val alignment = p.along - abs(across)
                if (alignment > forwardScore) {
                    straight = p
                    forwardScore = alignment
                }
                // A trip across the width we already occupy is not forward exploration.
                // Past a bank the path has actually reached a new arm, including hairpins.
                val lateral = if (across in -left..right) max(0.0, abs(across) - p.along) else 0.0
                val score = p.depth + (p.along - p.cost) / (1 + p.depth) +
                    bias * p.along.coerceIn(0.0, p.depth * 0.5) - 2 * lateral - if (p.full) 0.0 else partialCost
                if (score > best) {
                    end = p
                    best = score
                }
            }
            for (q in p.neighbors) {
                val ds = (q.p - p.p).length() * 2
                val newCost = cost + ds * (1 + q.drag + bankCost / q.room / q.room + if (q.full) 0.0 else partialCost)
                if (newCost < q.cost) {
                    q.cost = newCost
                    q.parent = p
                    heap.add(Visit(q, newCost))
                }
            }
        }
        // A short narrow lane can score below the stationary root at every node.
        if (goal == null && (end === root || end.along <= 0 && end.depth < frontier.depth)) end = frontier
        if (goal == null && queue.size < budget && end.depth < extent && straight !== root &&
            (end.p - start).dot(side) in -left..right && straight.along >= end.along - .5 &&
            terrain.passableChord(start, straight.p)) end = straight
        if (goal == null && (end === root || frontier === root && end.along <= 0.0)) return null
        val raw = ArrayList<Point2>()
        if (goal != null && goal != end.p) raw.add(goal)
        var p: Cell? = end
        while (p != null) {
            raw.add(p.p)
            p = p.parent
        }
        if (root.p != start) raw.add(start)
        raw.reverse()
        // The rounded grid seed can be slightly behind a fractional measured position.
        if (raw.size > 2 && root.p != start && terrain.passableChord(start, raw[2])) raw.removeAt(1)
        repeat(settings.int(IcerParameter.SMOOTH_PASSES)) {
            for (i in 1 until raw.lastIndex) {
                val a = raw[i - 1]
                val b = raw[i + 1]
                val q = raw[i] * 0.5 + (a + b) * 0.25
                if (terrain.insideLane(q) && terrain.passableChord(a, q) && terrain.passableChord(q, b)) raw[i] = q
            }
        }
        return simplify(raw, terrain)
    }

    private fun simplify(raw: List<Point2>, terrain: NavigationEnvironment): List<Point2> {
        val result = arrayListOf(raw.first())
        val ends = ArrayDeque<Int>()
        ends.addLast(raw.lastIndex)
        var i = 0
        while (ends.isNotEmpty()) {
            val j = ends.last()
            val a = raw[i]
            val d = raw[j] - a
            val d2 = d.lengthSquared()
            var split = (i + j) / 2
            var worst = 0.0
            for (k in i + 1 until j) {
                val delta = raw[k] - a
                val t = if (d2 == 0.0) 0.0 else (delta.dot(d) / d2).coerceIn(0.0, 1.0)
                val error = (delta - d * t).lengthSquared()
                if (error > worst) {
                    worst = error
                    split = k
                }
            }
            if (j > i + 1 && (worst > (HULL_HALF / 3).pow(2) || !terrain.passableChord(a, raw[j]))) {
                ends.addLast(split)
            } else {
                if (d2 > 1e-18) result.add(raw[j])
                i = ends.removeLast()
            }
        }
        return result
    }

    private fun NavigationEnvironment.passableChord(a: Point2, b: Point2) = clear(a, b) && supportedSweep(a, b)

    private companion object {
        const val REPAIR_SAMPLES = 8
        // Eight half-grid neighbors followed by staggered landings across a missing tile.
        val STEPS = arrayOf(
            -1 to -1, -1 to 0, -1 to 1, 0 to -1, 0 to 1, 1 to -1, 1 to 0, 1 to 1,
            1 to 2, -1 to 2, 1 to -2, -1 to -2, 2 to 1, -2 to 1, 2 to -1, -2 to -1,
        )
    }
}

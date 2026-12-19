package adreno.turneler.navigation

import adreno.turneler.navigation.IcerParameter.*
import kotlin.math.*

internal data class DriveStep(val before: BoatState, val input: BoatInput, val moved: BoatState)
data class ThrottleTrial(val input: BoatInput, val supported: Boolean, val rms: Double?)

/** Search from the measured post-drag state. The search has no clock or knowledge of track names. */
internal class IcerMotion(
    private val route: IcerRoute,
    private val terrain: NavigationEnvironment,
    private val settings: IcerSettings,
) {
    private class Node(
        val parent: Node?, val input: BoatInput, val ticks: Int, val state: BoatState,
        val s: Double, val loss: Double, val score: Double = 0.0, val offset: Double = 0.0,
        val along: Double = 0.0, val drift: Double = 0.0,
    )

    private val lead = settings[AIM_TICKS]
    private val extra = IcerPhysics.FORWARD * lead * lead * 0.5
    private val width = settings.int(BEAM_WIDTH)
    private val headingBins = settings.int(HEADING_BINS)
    private val quota = settings.int(HEADING_QUOTA)
    private val horizon = settings.int(PLAN_TICKS)
    private fun bow(state: BoatState) = state.yaw + settings[YAW_LEAD] * state.angularVelocity

    fun solve(start: BoatState, progress: Double): List<DriveStep> {
        var beam = listOf(Node(null, BoatInput.RELEASED, 0, start, progress, 0.0))
        var winner: Node? = null
        var bestArrival = Double.POSITIVE_INFINITY
        for (depth in 0 until horizon step STRIDE) {
            if (Thread.currentThread().isInterrupted) return emptyList()
            val layer = ArrayList<Node>(beam.size * actions.size)
            for (parent in beam) for (input in actions) {
                val child = expand(parent, input, minOf(STRIDE, horizon - depth)) ?: continue
                if (route.finished(child.state.position, child.s)) {
                    val arrival = depth + child.ticks + child.loss + settings[ARRIVAL_COST] * child.offset * child.offset
                    if (arrival < bestArrival) {
                        winner = child
                        bestArrival = arrival
                    }
                } else layer.add(child)
            }
            if (winner != null) break
            if (layer.isEmpty()) {
                // A whole three-tick hold may be impossible right at the edge. Only
                // send a shorter input if every tick of that prefix is still supported.
                if (depth == 0) {
                    for (length in STRIDE - 1 downTo 1) {
                        winner = actions.mapNotNull { expand(beam.first(), it, length) }.maxByOrNull { it.score }
                        if (winner != null) break
                    }
                }
                break
            }
            layer.sortByDescending { it.score }
            beam = diverse(layer)
            // A local scan boundary only bounds the forecast. It never signals a finish.
            if (!route.terminal && !route.endsAtBank && beam.first().s >= route.length) break
        }
        var node = winner ?: beam.first()
        val reversed = ArrayList<BoatInput>(horizon)
        while (true) {
            val parent = node.parent ?: break
            repeat(node.ticks) { reversed.add(node.input) }
            node = parent
        }
        return replay(start, reversed.asReversed())
    }

    private fun expand(parent: Node, input: BoatInput, length: Int): Node? {
        var state = parent.state
        var s = parent.s
        var loss = parent.loss
        var steps = 0
        var offset = 0.0
        var tangent = Point2.ZERO
        var wall = false
        var focus = 1.0
        while (steps < length) {
            val measured = if (parent.parent == null && steps == 0) state
                else IcerPhysics.damp(state, terrain.friction(state.position))
            val moved = IcerPhysics.resolve(measured, input, terrain) ?: return null
            if (moved.webbed || !terrain.supportedSweep(state.position, moved.position)) return null
            val delta = moved.position - state.position
            val distance = delta.length()
            val foot = route.project(moved.position, s, distance)
            s = foot.s
            state = moved
            steps++
            tangent = foot.tangent
            offset = tangent.cross(state.position - foot.point)
            wall = route.wallAhead(s)
            focus = route.offsetWeight(s)
            val f = terrain.friction(state.position)
            // Unavoidable slow ground costs distance instead of time at low speed.
            // Keep the usual penalty when good ice is available on the guide.
            val drag = max(0.0, settings[DRAG_THRESHOLD] - f)
            val weight = if (drag > 0.0 && route.frictionAt(s) < settings[DRAG_THRESHOLD]) min(1.0, distance) else 1.0
            loss += (if (wall) settings[WALL_OFFSET_COST] else settings[OFFSET_COST] * focus) * offset * offset +
                settings[DRAG_COST] * drag * weight
            if (terrain is IceTerrain && terrain.hasFasterIce && f < .989)
                loss += max(0.0, settings.iceCost(f) - settings.iceCost(route.frictionAt(s))) * min(1.0, distance)
            if (route.finished(state.position, s)) break
        }

        val along = state.velocity.dot(tangent)
        val drift = tangent.cross(state.velocity)
        val speed = max(0.0, along)
        val reach = lead * speed + extra
        val nextS = min(route.length, s + reach)
        val direction = route.tangent(nextS)
        val brake = if (wall) 0.0 else max(0.0, speed - route.speedLimit(s))
        // Projection stops at the scan boundary. Let the aim advance by the
        // overshoot too, or fast boats start steering back on a straight.
        val overrun = if (!route.terminal && s >= route.length)
            max(0.0, (state.position - route.points.last()).dot(tangent)) else 0.0
        val shift = overrun + max(0.0, reach - (route.length - s)) - min(2 * extra, lead * brake)
        // Don't keep aiming beyond a known cliff. Near the lip reserve time to turn
        // the bow and shed speed while the hull still has support.
        val thrust = if (route.endsAtBank && nextS >= route.length)
            route.points.last() - state.position - state.velocity * lead
        else route.point(nextS) + direction * shift - state.position - state.velocity * lead
        val aim = Point2.facing(bow(state)).dot(thrust) / sqrt(settings[AIM_SOFTENING] + thrust.lengthSquared())
        val miss = abs(direction.cross(thrust))
        val spin = Math.toDegrees(state.angularVelocity)
        val advance = if (route.endsAtBank) min(along, (route.length - s) / lead) else along
        val score = s - loss + settings[ALONG_WEIGHT] * advance - settings[DISTANCE_COST] * focus * offset * offset -
            settings[MISS_COST] * miss - settings[DRIFT_COST] * abs(drift) + settings[AIM_WEIGHT] * aim -
            settings[SPIN_COST] * spin * spin - settings[BRAKE_WEIGHT] * brake - settings[BRAKE_SQUARED] * brake * brake -
            settings[PASSAGE_COST] * route.passageMiss(s, state, lead)
        return Node(parent, input, steps, state, s, loss, score, offset, along, drift)
    }

    /** Keep distinct likely bow angles before filling unused capacity by overall score. */
    private fun diverse(layer: List<Node>): List<Node> {
        val bins = IntArray(headingBins)
        val seen = HashSet<Long>()
        val picked = ArrayList<Node>(width)
        val spare = ArrayList<Node>(width)
        for (node in layer) {
            val angle = Math.floorMod((Math.toDegrees(bow(node.state)) / (360.0 / headingBins)).roundToInt(), bins.size)
            val id = ((((node.offset * 3).roundToLong() * 31 + (node.along * 12).roundToLong()) * 61 +
                (node.drift * 20).roundToLong()) * headingBins + angle) * 61 +
                (Math.toDegrees(node.state.angularVelocity) / 2).roundToLong()
            if (!seen.add(id)) continue
            if (bins[angle]++ < quota) picked.add(node) else if (spare.size < width) spare.add(node)
            if (picked.size == width) break
        }
        picked.addAll(spare.subList(0, min(spare.size, width - picked.size)))
        return picked
    }

    private fun replay(start: BoatState, keys: List<BoatInput>): List<DriveStep> {
        val plan = ArrayList<DriveStep>(keys.size)
        var before = start
        for (input in keys) {
            val next = IcerPhysics.resolve(before, input, terrain) ?: return emptyList()
            if (next.webbed || !terrain.supportedSweep(before.position, next.position)) return emptyList()
            plan.add(DriveStep(before, input, next))
            before = IcerPhysics.damp(next, terrain.friction(next.position))
        }
        return plan
    }

    companion object {
        private const val STRIDE = 3
        val actions = listOf(1, 0, -1).flatMap { throttle ->
            listOf(0, 1, -1).map { turn -> BoatInput(turn < 0, turn > 0, throttle > 0, throttle < 0) }
        }

        /** Counterfactuals preserve the original steering and all subsequent inputs. */
        fun compare(plan: List<DriveStep>, terrain: NavigationEnvironment): List<ThrottleTrial> {
            val start = plan.firstOrNull() ?: return emptyList()
            return actions.filter { it.left == start.input.left && it.right == start.input.right }.map { first ->
                var state = start.before
                var supported = true
                var squared = 0.0
                for ((index, step) in plan.withIndex()) {
                    val moved = IcerPhysics.resolve(state, if (index == 0) first else step.input, terrain)
                        ?: return@map ThrottleTrial(first, false, null)
                    supported = supported && !moved.webbed && terrain.supportedSweep(state.position, moved.position)
                    squared += (moved.position - step.moved.position).lengthSquared()
                    state = IcerPhysics.damp(moved, terrain.friction(moved.position))
                }
                ThrottleTrial(first, supported, sqrt(squared / plan.size))
            }
        }
    }
}

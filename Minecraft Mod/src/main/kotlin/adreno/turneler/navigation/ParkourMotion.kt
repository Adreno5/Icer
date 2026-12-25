package adreno.turneler.navigation

import adreno.turneler.navigation.IcerParameter.*
import kotlin.math.*

/** Search actual whole-tick inputs. A flight is never published as an unfinished prefix. */
internal class ParkourMotion(
    private val course: ParkourRoute, private val field: IceVolume, private val settings: IcerSettings,
    private val trace: SearchTrace? = null,
) {
    private class Node(val parent: Node?, val input: BoatInput, val count: Int, val state: BoatState,
                       val index: Int, val grounded: Int, val loss: Double, val score: Double)

    private val settle = settings.int(LANDING_TICKS)
    private val horizon = settings.int(PLAN_TICKS)
    private val width = settings.int(BEAM_WIDTH)
    private val points = course.points
    private val aimTicks = settings[AIM_TICKS]
    private val gravity = IceVolume.GRAVITY

    /** Falling into a non-ice floor and clipping the side of an island are not landings. */
    private fun nextIndex(state: BoatState, moved: BoatState, from: Int, ground: GroundSample): Int {
        if (ground.dry || moved.ejected || moved.webbed || !field.avoidsBank(state.position, moved.position, moved.y)) return -1
        if (ground.ice && moved.y < state.y - 1e-7 && moved.vy == 0.0 &&
            !field.sample(state.position, moved.y).supported) return -1
        val last = course.endOfLeg(from)
        if (ground.air) {
            if (last == course.last) return -1
            val pad = points[last + 1]
            val high = moved.y + max(0.0, moved.vy) * max(0.0, moved.vy - gravity) / (2 * gravity)
            if (high < pad.y - (if (pad.water) 1.0 else 1e-7)) return -1
        }
        val i = course.locate(moved, from, (moved.position - state.position).length(), ground)
        if (i < 0 || ground.supported && (points[i].p - moved.position).lengthSquared() > 9.0) return -1
        return i
    }

    fun solve(start: BoatState, index: Int): List<DriveStep> {
        if (start.ejected) return emptyList()
        val supported = field.sample(start.position, start.y).supported
        var beam = listOf(Node(null, BoatInput.RELEASED, 0, start, index, if (supported) settle else 0, 0.0, 0.0))
        var safe: Node? = null
        var runway: Node? = null
        val initialEnd = course.endOfLeg(index)
        val dryDrop = supported && initialEnd < course.last && !points[initialEnd].water &&
            !points[initialEnd + 1].water && points[initialEnd + 1].y < start.y
        var best = Double.NEGATIVE_INFINITY
        var through = Double.NEGATIVE_INFINITY
        var depth = 0
        while (depth < horizon && beam.isNotEmpty()) {
            if (Thread.currentThread().isInterrupted) return emptyList()
            // Refine the first choice to one tick. Two-tick holds beyond it keep the
            // turn search affordable while still checking every intermediate contact.
            val stride = min(horizon - depth, if (depth == 0) 1 else 2)
            val layer = ArrayList<Node>(beam.size * IcerMotion.actions.size)
            for (parent in beam) for (input in IcerMotion.actions) {
                val child = expand(parent, input, stride) ?: continue
                layer.add(child)
                val approaching = dryDrop && child.index <= initialEnd
                val safeScore = if (approaching) child.score - child.state.speed * settings[BRAKE_WEIGHT] else child.score
                val buffer = if (approaching) max(settle, aimTicks.toInt()) else settle
                if (child.grounded >= settle && safeScore > best && canCoast(child.state, buffer)) {
                    best = safeScore
                    safe = child
                }
                // The trajectory can continue straight off a tiny stepping stone.
                // Keep the whole checked crossing, requiring a safe tail only at
                // the far end. Never issue a run-up that merely coasts to the lip.
                if (dryDrop && child.index > initialEnd && child.grounded > 0 && child.score > through &&
                    canCoast(child.state, max(1, settle - child.grounded))) {
                    through = child.score
                    runway = child
                }
            }
            layer.sortByDescending { it.score }
            beam = diverse(layer)
            if (trace != null) for (node in beam.take(4)) trace.explore(node.state.position, node.state.y)
            depth += stride
        }
        // Strong early steering can lose the short-term score before it clears
        // the near corner of a landing. Try whole take-offs in that case.
        val crossing = runway ?: if (dryDrop) probeLaunch(start, index, initialEnd) else null
        var cursor = crossing ?: safe ?: return emptyList()
        val sequence = ArrayList<BoatInput>()
        while (true) {
            val parent = cursor.parent ?: break
            repeat(cursor.count) { sequence.add(cursor.input) }
            cursor = parent
        }
        return replay(start, index, sequence.asReversed())
    }

    private fun probeLaunch(beamRoot: BoatState, index: Int, lip: Int): Node? {
        val range = (points[lip].p - beamRoot.position).length()
        if (range > beamRoot.speed * aimTicks + IcerPhysics.FORWARD * aimTicks * aimTicks) return null
        val fall = fallTicks(beamRoot.y - points[lip + 1].y, -gravity)
        if (fall >= horizon) return null
        val root = Node(null, BoatInput.RELEASED, 0, beamRoot, index, settle, .0, .0)
        val delay = min(horizon - fall, ceil(aimTicks).toInt())
        var best: Node? = null
        for (first in IcerMotion.actions) {
            var lead = root
            for (n in 1..delay) {
                if (Thread.currentThread().isInterrupted) return null
                lead = expand(lead, first, 1) ?: break
                if (lead.index > lip) break
                for (second in IcerMotion.actions) {
                    if (first === second && n > 1) continue
                    val landing = expand(lead, second, min(horizon - n, delay + fall + settle), lip) ?: continue
                    if (landing.index <= lip || landing.grounded == 0) continue
                    if ((best == null || landing.score > best.score) &&
                        canCoast(landing.state, max(1, settle - landing.grounded))) {
                        best = landing
                        trace?.explore(landing.state.position, landing.state.y)
                    }
                }
            }
        }
        return best
    }

    private fun canCoast(at: BoatState, ticks: Int): Boolean {
        var s = at
        repeat(ticks) {
            val before = s.position
            s = field.resolve(field.measure(s), BoatInput.RELEASED) ?: return false
            if (s.ejected || s.webbed || !field.sample(s.position, s.y).supported ||
                !field.avoidsBank(before, s.position, s.y)) return false
        }
        return true
    }

    private fun expand(parent: Node, input: BoatInput, stride: Int, stopAfter: Int = course.last): Node? {
        var state = parent.state
        var count = 0
        var i = parent.index
        var grounded = parent.grounded
        var loss = parent.loss
        var ground = field.sample(state.position, state.y)
        for (t in 0 until stride) {
            val before = if (t == 0 && parent.parent == null) state else field.measure(state, ground)
            val moved = field.resolve(before, input) ?: return null
            ground = field.sample(moved.position, moved.y)
            i = nextIndex(before, moved, i, ground)
            if (i < 0) {
                trace?.reject(moved.position, moved.y)
                return null
            }
            grounded = if (ground.supported) grounded + 1 else 0
            if (ground.supported) {
                val offset = (moved.position - points[i].p).length()
                loss += settings[OFFSET_COST] * max(0.0, offset - HULL_HALF).pow(2)
                if (ground.water?.bubble == -1 && moved.bubbleTime > 0)
                    loss += settings[PARTIAL_COST] / moved.bubbleTime
            }
            state = moved
            count++
            if (grounded > 0 && i > stopAfter) break
        }
        val p = state.position
        val v = state.velocity
        val end = course.endOfLeg(i)
        val dropping = end < course.last
        val target = if (dropping) end + 1 else end
        val delta = points[target].p - p
        val remaining = (points[end].p - p).length()
        val approach = min(end, course.ahead(i, 2 * HULL_HALF + state.speed * aimTicks * 0.5))
        val outgoing = if (dropping) (points[target].p - points[end].p).unit() else Point2.ZERO
        val dir = if (ground.air || i == end) outgoing.unit(delta.unit())
            else (points[approach].p - p).unit(outgoing)
        val along = v.dot(dir)
        val cross = v.cross(dir)
        val angle = Point2.facing(state.yaw + settings[YAW_LEAD] * state.angularVelocity)
        val spin = Math.toDegrees(state.angularVelocity)
        var progress = course.arc[i] + (p - points[i].p).dot(dir)
        val steer: Point2
        val miss: Double
        val brake: Double
        val charging = ground.water?.bubble == 1 && dropping && points[target].y > state.y + .9 &&
            state.bubbleTime > 0
        if (charging) {
            // Leaving before the pulse resets its countdown. Hold on the launch
            // surface and avoid gliding underneath the lip of an overhead ledge.
            val remain = min(state.bubbleTime, aimTicks.toInt())
            val drift = v * (airTravel(remain + 1) - 1.0)
            val predicted = p + drift
            val aim = points[end].p - p
            steer = aim - drift
            val off = field.sample(predicted, state.y).water?.bubble != 1 ||
                !field.headroom(predicted, state.y, points[target].y)
            miss = steer.length() + if (off) aimTicks else 0.0
            brake = max(0.0, state.speed - aim.length() / max(1, remain))
            progress += (60 - state.bubbleTime) * IcerPhysics.FORWARD
        } else if (ground.air) {
            val n = fallTicks(state.y - points[target].y, state.vy - gravity)
            // Y is clipped before this tick's lateral move. Aim between the pre- and
            // post-contact hull centres rather than at the end of a continuous arc.
            val drift = airTravel(n + 1) - 1.0
            steer = delta - v * (drift - 0.5 * 0.9.pow(n))
            miss = steer.length()
            progress = course.arc[target] - delta.length()
            brake = 0.0
        } else {
            val launch = if (dropping && points[end].y > points[target].y) {
                val n = fallTicks(points[end].y - points[target].y, -gravity)
                val gap = (points[target].p - points[end].p).length()
                max(0.0, gap - HULL_HALF - 0.5) / airTravel(n)
            } else if (dropping) state.speed + IcerPhysics.FORWARD else 0.0
            val limit = sqrt(launch * launch + 2 * IcerPhysics.FORWARD * settings[BRAKE_RESERVE] * remaining)
            brake = max(0.0, state.speed - limit)
            val wanted = if (dropping && remaining < 2 * HULL_HALF) outgoing * launch else dir * limit
            steer = wanted - v
            miss = if (dropping && remaining < 2 * HULL_HALF) steer.length() * aimTicks * 0.5
                else abs(cross) * min(aimTicks, remaining / max(0.1, state.speed))
            if (!dropping) progress = course.length - remaining
        }
        val aim = angle.dot(steer) / sqrt(settings[AIM_SOFTENING] + steer.lengthSquared())
        val score = progress - loss - settings[MISS_COST] * miss - settings[DRIFT_COST] * abs(cross) +
            settings[AIM_WEIGHT] * aim - settings[SPIN_COST] * spin * spin -
            settings[BRAKE_WEIGHT] * brake - settings[BRAKE_SQUARED] * brake * brake +
            settings[ALONG_WEIGHT] * (if (dropping) along else min(along, remaining / aimTicks))
        return Node(parent, input, count, state, i, grounded, loss, score)
    }

    private fun diverse(layer: List<Node>): List<Node> {
        val selected = ArrayList<Node>(width)
        val spare = ArrayList<Node>(width)
        val bins = settings.int(HEADING_BINS)
        val counts = IntArray(bins)
        val seen = HashSet<Long>()
        for (node in layer) {
            val s = node.state
            val yaw = Math.toDegrees(s.yaw + settings[YAW_LEAD] * s.angularVelocity)
            val heading = Math.floorMod((yaw * bins / 360).roundToInt(), bins)
            var key = node.index * 2L + if (node.grounded > 0) 1 else 0
            key = (key * 61 + s.bubbleTime) * 61 + s.underwaterTicks
            for (value in doubleArrayOf(s.position.x * 4, s.position.z * 4, s.y * 8,
                s.velocity.x * 24, s.velocity.z * 24, s.vy * 25, Math.toDegrees(s.angularVelocity), heading.toDouble()))
                key = key * 1009 + value.roundToLong()
            if (!seen.add(key)) continue
            if (counts[heading]++ < settings.int(HEADING_QUOTA)) selected.add(node)
            else if (spare.size < width) spare.add(node)
            if (selected.size == width) break
        }
        selected.addAll(spare.take(width - selected.size))
        return selected
    }

    fun progress(steps: List<DriveStep>, index: Int): Int {
        var i = index
        for ((before, _, moved) in steps) {
            i = course.locate(moved, i, (moved.position - before.position).length(), field.sample(moved.position, moved.y))
            if (i < 0) break
        }
        return i
    }

    fun replay(start: BoatState, index: Int, inputs: List<BoatInput>): List<DriveStep> {
        var before = start
        var i = index
        var hold = if (field.sample(start.position, start.y).supported) settle else 0
        val result = ArrayList<DriveStep>()
        for (input in inputs) {
            val next = field.resolve(before, input) ?: return emptyList()
            val ground = field.sample(next.position, next.y)
            i = nextIndex(before, next, i, ground)
            if (i < 0) return emptyList()
            hold = if (ground.supported) hold + 1 else 0
            result.add(DriveStep(before, input, next))
            before = field.measure(next, ground)
        }
        if (result.isEmpty() || hold == 0) return emptyList()
        val crossing = (i > course.endOfLeg(index) || field.sample(start.position, start.y).air) && !points[i].water
        val coast = if (crossing) max(1, settle - hold) else settle
        return if ((crossing || hold >= settle) && canCoast(result.last().moved, coast)) result else emptyList()
    }
}

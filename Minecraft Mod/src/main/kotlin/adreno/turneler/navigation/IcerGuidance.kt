package adreno.turneler.navigation

import kotlin.math.*

/** Platform-free counterpart of IcerGuidance. World vectors are in X/Z; steering operates in vanilla degrees. */
internal object IcerGuidance {
    data class ArcPoint(val position: Point2, val tangent: Point2, val curvature: Double)
    class Profile(val length: Double, val at: (Double) -> ArcPoint, val spacing: Double,
        val k: DoubleArray, val f: DoubleArray, val limit: DoubleArray) {
        val valid = k.all { it.isFinite() } && f.all { it > 0.0 && it < 1.0 }

        fun sample(values: DoubleArray, s: Double): Double {
            val u = if (spacing == 0.0) 0.0 else (s / spacing).coerceIn(0.0, values.lastIndex.toDouble())
            val i = u.toInt(); val j = min(i + 1, values.lastIndex); val t = u - i
            if (t == 0.0 || values[i] == values[j]) return values[i]
            if (!values[i].isFinite() || !values[j].isFinite()) return Double.POSITIVE_INFINITY
            return values[i] + (values[j] - values[i]) * t
        }
    }

    /** Limit is squared speed, not speed. A straight with no future bend has no finite cap. */
    fun build(route: IcerRoute) = build(route.length, route::arcPoint, route::friction)

    fun build(length: Double, at: (Double) -> ArcPoint, frictionAt: (Double) -> Double): Profile {
        val count = ceil(length / IcerRoute.HULL_HALF_WIDTH).toInt().coerceAtLeast(1)
        val ds = length / count
        val k = DoubleArray(count + 1) { at(it * ds).curvature }
        val f = DoubleArray(count + 1) { frictionAt(it * ds) }
        val limit = DoubleArray(count + 1) { if (k[it] == 0.0) Double.POSITIVE_INFINITY else IcerPhysics.FORWARD / abs(k[it]) }
        for (i in 1..count) {
            if (k[i] == 0.0 || k[i - 1] / k[i] >= 1.0) continue
            val previous = (k[i - 1] + k[(i - 2).coerceAtLeast(0)]) / 2
            val from = asin((previous / k[i]).coerceIn(-1.0, 1.0)); val angle = PI / 2 - from
            if (angle == 0.0) continue
            val steps = ceil(2 * sqrt(Math.toDegrees(angle) / IcerPhysics.YAW_STEP)).toInt()
            var impulse = 0.0
            for (t in 0 until steps) {
                val u = t.toDouble() / steps
                val phase = if (u < 0.5) 2 * u * u else 1 - 2 * (1 - u) * (1 - u)
                impulse += max(0.0, sin(from + phase * angle))
            }
            limit[i] *= impulse / steps
        }
        var toConstraint = 0.0 // ticks available to turn W away from the normal
        for (i in count - 1 downTo 0) {
            val v2 = limit[i + 1]
            if (!v2.isFinite()) continue
            val side = min(IcerPhysics.FORWARD, abs(k[i + 1]) * v2)
            val phase = min(PI / 2, Math.toRadians(IcerPhysics.YAW_STEP) * toConstraint * toConstraint / 2)
            val brake = min(remainingThrust(side), max(IcerPhysics.REVERSE, IcerPhysics.FORWARD * sin(phase)))
            val bound = v2 + 2 * ds * (brake + (1 - f[i]) * sqrt(v2))
            if (limit[i] < bound) toConstraint = 0.0 else if (ds > 0.0) toConstraint += 2 * ds / (sqrt(v2) + sqrt(bound))
            limit[i] = min(limit[i], bound)
        }
        return Profile(length, at, ds, k, f, limit)
    }

    private fun remainingThrust(side: Double) = sqrt((IcerPhysics.FORWARD - side) * (IcerPhysics.FORWARD + side))

    data class Decision(val keys: BoatInput, val bank: Int, val horizon: Int, val referenceS: Double,
        val targetYaw: Double, val firstYaw: Double, val referenceRate: Double,
        val firstImpulse: Double, val frontImpulse: Double, val backImpulse: Double, val loss: Double)
    data class Frame(val error: Point2, val tangent: Point2, val f: Double, val speed: Double,
        val natural: Double, val desiredT: Double, val desiredN: Double, val normalScale: Double, var weight: Double = 0.0)
    data class Reference(val frames: List<Frame>, val end: Double)
    private val maxHorizon = ceil(2 * sqrt(180.0 / IcerPhysics.YAW_STEP)).toInt()
    data class Room(val radius: Double, val offset: Double)

    /** A live terrain observation owns the room cache: a changed wall must not reuse last tick's room. */
    fun roomAt(profile: Profile, s: Double, cache: MutableMap<Int, Room>, chord: (Point2, Point2) -> Boolean): Room {
        val i = if (profile.spacing == 0.0) 0 else floor(s / profile.spacing + 0.5).toInt().coerceIn(0, profile.k.lastIndex)
        return cache.getOrPut(i) {
            val p = profile.at(i * profile.spacing); val h = IcerRoute.HULL_HALF_WIDTH
            if (!chord(p.position, p.position)) return@getOrPut Room(h, 0.0)
            val resolution = minOf(IcerPhysics.FORWARD, IcerPhysics.REVERSE, IcerPhysics.BARE_TURN)
            fun reach(sign: Double): Double {
                val dir = p.tangent.normal() * sign
                fun safe(d: Double) = chord(p.position, p.position + dir * d)
                if (safe(h)) return h
                var low = 0.0; var high = h
                while (high - low > resolution) {
                    val mid = (low + high) / 2
                    if (safe(mid)) low = mid else high = mid
                }
                return low
            }
            val minus = reach(-1.0); val plus = reach(1.0)
            Room((minus + plus) / 2, (plus - minus) / 2)
        }
    }

    fun reference(profile: Profile, state: BoatState, projection: IcerProjection, retention: Double,
        chord: (Point2, Point2) -> Boolean): Reference {
        var v = max(0.0, state.velocity.dot(projection.tangent)); var arc = projection.s
        var freeVelocity = state.velocity; var passive = state.position; var sweep = 0.0
        val frames = ArrayList<Frame>(maxHorizon); val roomCache = HashMap<Int, Room>()
        val h2 = IcerRoute.HULL_HALF_WIDTH * IcerRoute.HULL_HALF_WIDTH
        val thrust2 = IcerPhysics.FORWARD * IcerPhysics.FORWARD
        for (i in 0 until maxHorizon) {
            val f = if (i == 0) retention else profile.sample(profile.f, arc)
            if (i != 0) { v *= f; freeVelocity *= f }
            val k = if (arc >= profile.length) 0.0 else abs(profile.sample(profile.k, arc))
            val full = v + remainingThrust(min(IcerPhysics.FORWARD, k * v * v))
            v = if (arc + full > profile.length) full else min(full, sqrt(profile.sample(profile.limit, arc + full)))
            arc += v; passive += freeVelocity
            val s = min(arc, profile.length); val beyond = max(0.0, arc - profile.length)
            val p = profile.at(s); val t = p.tangent; val n = t.normal()
            val maxRate = IcerPhysics.YAW_STEP / (1 - f)
            val rate = if (beyond > 0.0) 0.0 else Math.toDegrees(v * p.curvature).coerceIn(-maxRate, maxRate)
            sweep += abs(Math.toRadians(rate))
            val tube = roomAt(profile, s, roomCache, chord); val room = tube.radius - abs(tube.offset)
            val error = p.position - passive + t * beyond + n * tube.offset
            frames += Frame(error, t, f, v, rate, v - freeVelocity.dot(t), -freeVelocity.dot(n),
                sqrt((h2 + thrust2) / (room * room + thrust2)))
            if (arc >= profile.length) break
        }
        val turn = sin(min(PI / 2, sweep))
        for (r in frames) {
            val excursion = hypot(r.error.dot(r.tangent.normal()), r.speed * frames.size / 2 * turn)
            r.weight = h2 / (h2 + excursion * excursion)
        }
        return Reference(frames, min(arc, profile.length))
    }

    /** Furthest visible display chord found by the Web refinement; never feeds the fit. */
    fun previewS(start: Double, end: Double, visible: (Double) -> Boolean): Double {
        if (visible(end)) return end
        var low = start; var high = end
        while (high - low > IcerRoute.HULL_HALF_WIDTH) {
            val mid = (low + high) / 2
            if (visible(mid)) low = mid else high = mid
        }
        return low
    }

    /** Interior stationary point, or the minimum on one of the four edges of [lo,hi]². */
    fun fitBox(h11: Double, h12: Double, h22: Double, b1: Double, b2: Double,
        lo: Double, hi: Double, out: DoubleArray) {
        if (h11 == 0.0 || h22 == 0.0) {
            out[0] = if (h11 == 0.0) 0.0 else (b1 / h11).coerceIn(lo, hi)
            out[1] = if (h22 == 0.0) 0.0 else (b2 / h22).coerceIn(lo, hi)
            return
        }
        val det = h11 * h22 - h12 * h12
        if (det > Math.ulp(1.0) * h11 * h22) {
            val a = (b1 * h22 - b2 * h12) / det
            val b = (b2 * h11 - b1 * h12) / det
            if (a in lo..hi && b in lo..hi) { out[0] = a; out[1] = b; return }
        }
        var best = Double.POSITIVE_INFINITY
        fun edge(a: Double, b: Double) {
            val cost = a * (h11 * a - 2 * b1) + b * (h22 * b - 2 * b2 + 2 * h12 * a)
            if (cost < best) { best = cost; out[0] = a; out[1] = b }
        }
        for (bound in doubleArrayOf(lo, hi)) {
            edge(bound, ((b2 - h12 * bound) / h22).coerceIn(lo, hi))
            edge(((b1 - h12 * bound) / h11).coerceIn(lo, hi), bound)
        }
    }

    /** One physical key now, two bounded continuous impulses for the hypothetical remainder only. */
    fun decide(profile: Profile, state: BoatState, projection: IcerProjection, retention: Double,
        chord: (Point2, Point2) -> Boolean = { _, _ -> true }, safe: (BoatInput) -> Boolean): Decision? {
        if (!profile.valid || !(retention > 0.0 && retention < 1.0)) return null
        return decide(state, reference(profile, state, projection, retention, chord), safe)
    }

    fun decide(state: BoatState, reference: Reference, safe: (BoatInput) -> Boolean): Decision? {
        val (refs, targetS) = reference
        val horizon = refs.size; val split = (horizon + 1) / 2
        val fit = DoubleArray(2)
        val safeInputs = HashMap<BoatInput, Boolean>(9)
        var best: Decision? = null
        // Column 0 = first tick; column 1 = rest of front half; column 2 = back half.
        val vx = DoubleArray(3); val vz = DoubleArray(3); val x = DoubleArray(3); val z = DoubleArray(3)
        val side = DoubleArray(3); val along = DoubleArray(3)
        val vt = DoubleArray(3); val vn = DoubleArray(3)
        for (index in 0..2 * horizon) {
            val bank = (index + 1) / 2 * (if (index % 2 == 0) 1 else -1) // tie order 0, -1, +1, ...
            vx.fill(0.0); vz.fill(0.0); x.fill(0.0); z.fill(0.0)
            var yaw = Math.toDegrees(state.yaw); var rate = Math.toDegrees(state.angularVelocity)
            var firstYaw = yaw; var targetYaw = yaw; var firstTurn = 0
            var c00 = 0.0; var c11 = 0.0; var c22 = 0.0; var c01 = 0.0; var c02 = 0.0; var c12 = 0.0
            var b0 = 0.0; var b1 = 0.0; var b2 = 0.0; var constant = 0.0
            for (i in refs.indices) {
                val r = refs[i]
                // Hypothetical unit responses use the continuous model. Actual collision predictions
                // use float controlBoat and its sine table via the caller's IcerPhysics action.
                if (i != 0) rate *= r.f
                val deltaRate = (r.natural - rate) / IcerPhysics.YAW_STEP
                val turn = if (i < abs(bank)) bank.compareTo(0) else
                    sign(deltaRate).toInt() * min(1, floor(abs(deltaRate) + 0.5).toInt())
                rate += turn * IcerPhysics.YAW_STEP
                yaw += rate
                if (i == 0) { firstTurn = turn; firstYaw = yaw }
                if (i == abs(bank).coerceAtMost(horizon - 1)) targetYaw = yaw
                val bow = Point2.facing(Math.toRadians(yaw))
                val slot = if (i == 0) 0 else if (i < split) 1 else 2
                val t = r.tangent; val n = t.normal()
                val d = r.error.dot(n) * r.normalScale; val forwardError = r.error.dot(t)
                val weight = r.weight
                constant += d * d + weight * forwardError * forwardError
                constant += r.desiredN * r.desiredN + weight * r.desiredT * r.desiredT
                if (i == horizon - 1) {
                    // Only the terminal residual must still be braked after the fitted window.
                    val residual = rate - r.natural
                    val spinArc = IcerRoute.HULL_HALF_WIDTH * residual * residual / (2 * IcerPhysics.YAW_STEP * (180.0 / Math.PI))
                    constant += spinArc * spinArc
                }
                for (j in 0..2) {
                    vx[j] = vx[j] * r.f + if (slot == j) bow.x else 0.0
                    vz[j] = vz[j] * r.f + if (slot == j) bow.z else 0.0
                    x[j] += vx[j]; z[j] += vz[j]
                    side[j] = (x[j] * n.x + z[j] * n.z) * r.normalScale
                    vt[j] = vx[j] * t.x + vz[j] * t.z; vn[j] = vx[j] * n.x + vz[j] * n.z
                    along[j] = x[j] * t.x + z[j] * t.z
                }
                fun positionGram(a: Int, b: Int) = side[a] * side[b] + weight * along[a] * along[b]
                fun velocityGram(a: Int, b: Int) = vn[a] * vn[b] + weight * vt[a] * vt[b]
                fun rhs(j: Int) = side[j] * d + weight * along[j] * forwardError +
                    (vn[j] * r.desiredN + weight * vt[j] * r.desiredT)
                c00 += positionGram(0, 0); c11 += positionGram(1, 1); c22 += positionGram(2, 2)
                c01 += positionGram(0, 1); c02 += positionGram(0, 2); c12 += positionGram(1, 2)
                c00 += velocityGram(0, 0); c11 += velocityGram(1, 1); c22 += velocityGram(2, 2)
                c01 += velocityGram(0, 1); c02 += velocityGram(0, 2); c12 += velocityGram(1, 2)
                b0 += rhs(0); b1 += rhs(1); b2 += rhs(2)
            }
            for (input in BoatInput.actionsFor(firstTurn)) {
                if (!safeInputs.getOrPut(input) { safe(input) }) continue
                val a0 = IcerPhysics.thrust(input).toDouble()
                val b = b1 - c01 * a0; val c = b2 - c02 * a0
                fitBox(c11, c12, c22, b, c, -IcerPhysics.REVERSE, IcerPhysics.FORWARD, fit)
                val a1 = fit[0]; val back = fit[1]
                val loss = max(0.0, constant + a0 * (a0 * c00 - 2 * b0) + a1 * (a1 * c11 - 2 * b) +
                    back * (back * c22 - 2 * c + 2 * c12 * a1))
                if (loss.isFinite() && (best == null || loss < best.loss)) best = Decision(input, bank, horizon,
                    targetS, targetYaw, firstYaw, refs[0].natural, a0, a1, back, loss)
            }
        }
        return best
    }
}

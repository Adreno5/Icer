package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.*

class IcerControllerTest {
    private fun open(f: Double = 0.98) = object : NavigationEnvironment {
        override fun iceBlock(x: Int, z: Int) = true
        override fun ice(position: Point2) = true
        override fun clear(from: Point2, to: Point2) = true
        override fun friction(position: Point2) = f
    }
    private fun line(a: Point2, b: Point2) = CubicBezier(a, a + (b - a) * (1.0 / 3), a + (b - a) * (2.0 / 3), b)
    private fun straight(f: Double = 0.98, origin: Point2 = Point2.ZERO, width: Double = 1.5) = IcerRoute(
        BezierPath(line(origin, origin + Point2(0.0, 1000.0))), origin, doubleArrayOf(width), doubleArrayOf(f), true)
    private fun bend(f: Double = 0.98, approach: Double = 80.0): IcerRoute {
        val a = Point2(0.0, approach); val r = 18.0; val h = r * 4 / 3 * tan(PI / 8)
        return IcerRoute(BezierPath(listOf(line(Point2.ZERO, a), CubicBezier(a, a + Point2(0.0, h),
            a + Point2(r - h, r), a + Point2(r, r)))), Point2.ZERO, doubleArrayOf(3.0), doubleArrayOf(f))
    }
    private fun state(x: Double = 0.0, z: Double = 0.0, vx: Double = 0.0, vz: Double = 0.0,
        yaw: Double = 0.0, omega: Double = 0.0) = BoatState(Point2(x, z), Point2(vx, vz), Math.toRadians(yaw), Math.toRadians(omega))

    @Test fun narrowStraightKeepsFullForwardThrustAtHighSpeedOnBothIceFrictions() {
        for (f in listOf(0.98, 0.989)) {
            val route = straight(f); val env = open(f); val pilot = IcerController(); var boat = state()
            repeat(180) { tick ->
                val measured = IcerPhysics.damp(boat, f)
                val input = pilot.next(measured, env, route)
                assertEquals(BoatInput.steer(0, forward = true), input, "F=$f tick=$tick")
                boat = IcerPhysics.moveAfterDamping(measured, input)
            }
            assertTrue(boat.speed > if (f == 0.98) 1.9 else 3.0)
        }
    }

    @Test fun backwardSpeedEnvelopeUsesTheRemainingWCircleAndDragExactlyOnce() {
        val ice = bend().guidance; val blue = bend(0.989).guidance
        val i = ice.k.indices.first { it < ice.k.lastIndex && ice.k[it] == 0.0 && ice.k[it+1] == 0.0 }
        val next = ice.limit[i+1]
        assertEquals(next + 2 * ice.spacing * (IcerPhysics.FORWARD + (1 - 0.98) * sqrt(next)), ice.limit[i], 1e-12)
        assertTrue(ice.limit[i] > blue.limit[i], "more passive drag permits a faster approach")
        assertTrue(ice.limit[i] > ice.limit.last())
        assertTrue(straight().guidance.limit.all { it == Double.POSITIVE_INFINITY })
        for (j in ice.k.indices) assertTrue(abs(ice.k[j]) * ice.limit[j] <= IcerPhysics.FORWARD + 1e-12)
    }

    @Test fun farBendDoesNotSuppressStraightThrustAndProfileSamplesDoNotCreateNaN() {
        val route = bend(approach = 240.0); val measured = state(vz = 1.5)
        assertEquals(BoatInput.steer(0, forward = true), IcerController().next(measured, open(), route))
        val p = straight().guidance; val a = doubleArrayOf(4.0, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)
        assertEquals(4.0, p.sample(a, -2.0)); assertEquals(Double.POSITIVE_INFINITY, p.sample(a, p.spacing / 2))
        assertEquals(Double.POSITIVE_INFINITY, p.sample(a, 400.0))
    }

    @Test fun bankCountersMeasuredSpinWithoutDoubleDampingIncludingNeutralSteering() {
        val route = straight(); val pilot = IcerController()
        for (w in listOf(-7.0, 0.0, 7.0)) {
            val boat = state(z = 15.0, vz = 1.0, omega = w)
            val input = pilot.next(boat, open(), route)
            assertEquals(BoatInput.steer(-sign(w).toInt(), forward = true), input)
            val d = pilot.decision!!
            assertEquals(w - sign(w), d.firstYaw, 1e-12)
            assertEquals(Math.toDegrees(IcerPhysics.moveAfterDamping(boat, input).yaw), d.firstYaw, 1e-12)
        }
    }

    @Test fun curvatureSpikeKeepsItsSideAndCannotNaNTheSolve() {
        val path = BezierPath(CubicBezier(Point2.ZERO, Point2(0.0, 0.01), Point2(5.0, 8.0), Point2(12.0, 8.0)))
        val route = IcerRoute(path, path.start, doubleArrayOf(3.0), doubleArrayOf(0.98))
        assertTrue(route.guidance.k.first() < -1.0)
        val pilot = IcerController(); val keys = pilot.next(state(vz = 0.6), open(), route)
        val d = pilot.decision!!
        assertTrue(d.referenceRate < 0.0 && d.loss.isFinite())
        // A brief S while establishing the bank can push away from the bend. Measure the
        // resulting world momentum over the actual response window, rather than one rudder sign.
        var boat = IcerPhysics.moveAfterDamping(state(vz = 0.6), keys)
        repeat(d.horizon - 1) {
            val measured = IcerPhysics.damp(boat, 0.98)
            boat = IcerPhysics.moveAfterDamping(measured, pilot.next(measured, open(), route))
        }
        assertTrue(boat.velocity.dot(route.tangent(0.0).normal()) < 0.0 && boat.position.x > 0.0,
            "did not redirect momentum into the bend: $boat, first $d")
    }

    @Test fun mirroredLateralPositionAndSlipYieldMirroredCorrectionEvenOnWideIce() {
        val pilot = IcerController(); val route = straight(width = 9.0)
        fun ride(sign: Double): Double {
            var boat = state(x = 2 * sign, z = 15.0, vx = 0.2 * sign, vz = 0.5)
            val first = pilot.next(boat, open(), route)
            assertEquals(BoatInput.steer(sign.toInt(), forward = true), first)
            repeat(40) {
                val m = IcerPhysics.damp(boat, 0.98); boat = IcerPhysics.moveAfterDamping(m, pilot.next(m, open(), route))
            }
            return boat.position.x
        }
        val right = ride(1.0); val left = ride(-1.0)
        assertTrue(abs(right) < 2.0 && abs(left) < 2.0, "$left / $right")
        assertEquals(-left, right, 0.02)
    }

    @Test fun firstImpulseIsTheActualKeyAndReverseIsNotReleasedOnAClock() {
        val boat = state(z = 15.0, vz = 1.5, yaw = 180.0); val pilot = IcerController(); val env = open()
        var route = straight(); val first = pilot.next(boat, env, route)
        assertTrue(first.backward && (first.left || first.right), "$first")
        repeat(24) { i ->
            if (i == 11) route = straight()
            if (i == 18) pilot.reset()
            assertEquals(first, pilot.next(boat, env, route), "repeat $i")
            val d = pilot.decision!!
            assertEquals(IcerPhysics.thrust(first).toDouble(), d.firstImpulse)
            assertTrue(d.frontImpulse in -IcerPhysics.REVERSE..IcerPhysics.FORWARD)
            assertTrue(d.backImpulse in -IcerPhysics.REVERSE..IcerPhysics.FORWARD)
        }
    }

    @Test fun terminalEdgeTravelIsChargedExactlyOnceAtTheResidualRate() {
        val boat = state(omega = 8.0)
        for (natural in listOf(listOf(8.25), listOf(8.0, 0.0), listOf(8.0, 0.0, 12.0, 5.0))) {
            // Only a released first tick is safe. This selects the neutral bank; zero future
            // thrust solves all translation residuals exactly. Only terminal spin has a loss.
            val ref = natural.map { rate -> IcerGuidance.Frame(Point2.ZERO, Point2(0.0,1.0), 0.98,
                0.0, rate, 0.0, 0.0, 1.0, 1.0) }
            val d = IcerGuidance.decide(boat, IcerGuidance.Reference(ref, 0.0)) { it == BoatInput.RELEASED }!!
            assertEquals(0, d.bank)
            var rate = 8.0
            for (i in 1 until natural.size) {
                rate *= 0.98
                val error = natural[i] - rate
                rate += if (error >= 0.5) 1 else if (error <= -0.5) -1 else 0
            }
            val degrees = (rate - natural.last()).pow(2) / (2 * IcerPhysics.YAW_STEP)
            val arc = IcerRoute.HULL_HALF_WIDTH * Math.toRadians(degrees)
            assertEquals(arc*arc, d.loss, 1e-14, "rates=$natural, terminal=$rate")
        }
    }

    @Test fun secondAndThirdBasisAreConstrainedAtTheActualBoxMinimum() {
        val result = DoubleArray(2)
        // Unconstrained minimum (2,-1); simply clipping gives (1,0), but the active edge solves b=0.2.
        IcerGuidance.fitBox(4.0, 3.0, 2.5, 5.0, 3.5, 0.0, 1.0, result)
        assertArrayEquals(doubleArrayOf(1.0, 0.2), result, 1e-12)
        IcerGuidance.fitBox(4.0, 0.5, 2.0, 1.25, 1.125, 0.0, 1.0, result)
        assertArrayEquals(doubleArrayOf(0.25, 0.5), result, 1e-12)
        IcerGuidance.fitBox(1.0, 1.0, 1.0, 0.7, 0.7, 0.0, 1.0, result)
        assertEquals(0.7, result.sum(), 1e-12)
    }

    @Test fun safeFirstMotionBeatsLowerCostAndIsCheckedOncePerPhysicalKey() {
        val route = straight(); val boat = state(vz = 0.8); val seen = mutableSetOf<BoatInput>()
        val d = IcerGuidance.decide(route.guidance, boat, route.project(boat.position), 0.98) { input ->
            assertTrue(seen.add(input), "duplicate hull sweep $input"); input == BoatInput.steer(0, reverse = true)
        }!!
        assertEquals(BoatInput.steer(0, reverse = true), d.keys); assertEquals(9, seen.size)
        assertNull(IcerGuidance.decide(route.guidance, boat, route.project(boat.position), 0.98) { false })
    }

    @Test fun clippedPreviewIsAVisibleRoutePointNotTheGoalOfTheForceFit() {
        val route = bend(approach = 3.0); val boat = state(vz = 1.1); val env = open(); val pilot = IcerController()
        val keys = pilot.next(boat, env, route); val far = pilot.target!!
        val obstructed = object : NavigationEnvironment by env {
            override fun clear(from: Point2, to: Point2) = (to - from).length() < 6.0
        }
        assertEquals(keys, pilot.next(boat, obstructed, route))
        val mark = pilot.target!!; assertTrue((mark - boat.position).length() < 6.0); assertNotEquals(far, mark)
        val foot = route.project(mark); assertTrue(foot.distance < 1e-6)
        assertTrue((foot.tangent - pilot.targetTangent!!).length() < 1e-6)
    }

    @Test fun liveFootStaysOnItsBranchAcrossACrossingUntilExplicitReanchor() {
        val points = listOf(Point2(0.0, -20.0), Point2(0.0, 20.0), Point2(-20.0, 20.0),
            Point2(-20.0, 0.0), Point2(20.0, 0.0))
        fun crossing() = IcerRoute(BezierPath(points.zipWithNext(::line)), points.first(), doubleArrayOf(3.0), doubleArrayOf(0.98))
        val route = crossing(); val pilot = IcerController(); val env = open()
        val start = state(z = -1.0); val crossed = state(x = 0.3, z = 0.05)
        val later = route.project(crossed.position).s
        assertTrue(later > 90, "the other arm really is globally closer")
        val hint = route.project(start.position).s
        assertEquals(hint, route.trackProjection(crossed.position,hint,0.0).s)
        assertEquals(hint + 0.1, route.trackProjection(crossed.position,hint,0.05).s, 1e-10)
        // Even an interval spanning the other arm cannot search past the first local minimum.
        assertEquals(20.05, route.trackProjection(crossed.position,hint,route.length).s, 1e-9)
        pilot.next(start, env, route)
        for (boat in listOf(crossed, crossed.copy(velocity = Point2(30.0, 0.0)), state(x = 0.3, z = 0.4))) {
            pilot.next(boat, env, route)
            assertTrue(pilot.decision!!.referenceS in 20.0..50.0, "same route must follow its first arm")
        }
        pilot.next(crossed, env, crossing())
        assertTrue(pilot.decision!!.referenceS > later, "a replacement anchors globally")
        pilot.next(start, env, route); pilot.reset(); pilot.next(crossed, env, route)
        assertTrue(pilot.decision!!.referenceS > later, "reset explicitly permits a new branch")
        assertEquals(later, route.project(crossed.position, 20.0).s, "manual nearest remains global")
    }

    @Test fun routeReplacementAndBackwardCorrectionReanchorToTheObservedPosition() {
        val route = straight(); val pilot = IcerController(); val env = open()
        pilot.next(state(z = 120.0, vz = 0.4), env, route); val previous = pilot.target!!.z
        val corrected = state(z = 3.0, vz = 0.4)
        val input = pilot.next(corrected, env, route); assertEquals(previous, pilot.target!!.z)
        assertTrue(pilot.decision!!.referenceS < previous, "held UI marker must not set the control reference")
        val new = IcerController(); assertEquals(input, new.next(corrected, env, straight()))
        assertEquals(new.decision, pilot.decision)
        pilot.next(corrected, env, straight()); assertEquals(new.target, pilot.target)
    }
}

package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.abs

class IcerSafetyTest {
    private fun world(support: (Point2) -> Boolean = { true },
        clear: (Point2, Point2) -> Boolean = { _, _ -> true }) = object : NavigationEnvironment {
        override fun iceBlock(x: Int, z: Int) = true // A centre tile is not the full hull.
        override fun ice(position: Point2) = support(position)
        override fun clear(from: Point2, to: Point2) = clear.invoke(from, to)
        override fun friction(position: Point2) = 0.98
    }
    private val route = IcerRoute(BezierPath(CubicBezier(Point2.ZERO, Point2(0.0, 10.0),
        Point2(0.0, 20.0), Point2(0.0, 30.0))), Point2.ZERO, doubleArrayOf(3.0), doubleArrayOf(0.98))
    private val stopped = BoatState(Point2.ZERO, Point2.ZERO, 0.0, 0.0)

    @Test fun evenASubTickForwardArcIsUsableButAnExhaustedOrDisconnectedRouteIsNot() {
        fun line(a: Point2, b: Point2) = CubicBezier(a, a + (b-a)*(1.0/3), a + (b-a)*(2.0/3), b)
        fun route(vararg curves: CubicBezier) = IcerRoute(BezierPath(curves.toList()), Point2.ZERO,
            doubleArrayOf(2.0), doubleArrayOf(0.98))
        val pilot = IcerController(); val env = world(); val end = Point2(0.0, 0.03125)
        val short = route(line(Point2.ZERO, end))
        assertTrue(pilot.next(stopped, env, short).forward, "safe crossing on continuing ice")
        assertEquals(1, pilot.decision!!.horizon)
        for (position in listOf(end, end * 2.0)) {
            assertFalse(pilot.next(stopped.copy(position = position), env, short).forward)
            assertNull(pilot.target, "no forward arc remains")
        }
        for (bad in listOf(route(line(end, end)), route(line(Point2.ZERO, end), line(end * 2.0, end * 4.0)),
            route(line(Point2.ZERO, Point2(Double.NaN, 0.0))))) {
            assertEquals(BoatInput.RELEASED, pilot.next(stopped, env, bad)); assertNull(pilot.target)
        }
        val drift = stopped.copy(velocity = Point2(0.0, 0.5))
        val bank = world(clear = { _, b -> b.z <= end.z })
        assertFalse(pilot.next(drift, bank, short).forward, "short reference cannot clip the actual hull sweep")
        assertNull(pilot.target)
    }

    @Test fun liveArcCoversTheReferenceAndReachableMotionButNotAnArbitraryTimeMultiple() {
        fun bank(at: Double) = world(clear = { a, b -> maxOf(a.z, b.z) < at })
        val pilot = IcerController(); val env = world()
        assertTrue(pilot.next(stopped, env, route).forward)
        val reference = pilot.decision!!.referenceS
        assertTrue(reference > 5.0)
        assertFalse(pilot.next(stopped, bank(reference - 0.01), route).forward)
        assertNull(pilot.target, "an obstacle inside the actual reference invalidates the route")
        // Slip can carry us farther in one tick than the entire along-route reference.
        val side = stopped.copy(velocity = Point2(reference + 2.0, 0.0))
        pilot.next(side, env, route)
        assertEquals(reference, pilot.decision!!.referenceS, 1e-10)
        pilot.next(side, bank(reference + 1.0), route)
        assertNull(pilot.target, "cover one reachable tick even when all momentum is across the line")
        pilot.next(side, bank(side.speed + 0.1), route)
        assertNotNull(pilot.target, "a wall beyond both horizons is not a veto this tick")
    }

    @Test fun noAdjacentLaneAcrossAnUnsupportedGap() {
        val ice = world({ p -> p.x >= 1.5 && p.x <= 3.5 })
        assertNull(IcerPathGenerator().generate(stopped, ice), "a scan may not teleport an unsupported hull onto nearby ice")
    }

    @Test fun currentHullAndConnectorToProjectionMustBothBeSafe() {
        for (terrain in listOf(world({ p -> abs(p.x - 2.0) > 0.25 }),
            world({ p -> abs(p.x - 1.0) > 0.25 }),
            world(clear = { a, b -> (a.x - 1.0) * (b.x - 1.0) > 0.0 }))) {
            val pilot = IcerController()
            val input = pilot.next(stopped.copy(position = Point2(2.0, 4.0)), terrain, route)
            assertFalse(input.forward, "$input")
            assertNull(pilot.target, "do not advertise an unreachable target")
        }
    }

    @Test fun actualNextTickIsCheckedEvenWhenTheCentreLineIsClear() {
        val state = stopped.copy(position = Point2(0.0, 3.0), velocity = Point2(1.5, 0.4))
        for (terrain in listOf(world({ p -> p.x < 0.8 }),
            world(clear = { _, b -> b.x < 0.8 }))) {
            val pilot = IcerController()
            val input = pilot.next(state, terrain, route)
            assertEquals(BoatInput.RELEASED, input, "all possible next hull positions cross the boundary")
            assertNull(pilot.target)
        }
    }

    @Test fun motionUsesVanillaFloatHeadingThrustAndGroundRetention() {
        val measured = BoatState(Point2.ZERO, Point2(0.3, 0.9), Math.toRadians(-72.125), Math.toRadians(2.125))
        val input = BoatInput(true, false, true, false)
        val result = IcerPhysics.step(measured, input, 0.989)
        val retention = 0.989f
        val rate = 2.125f * retention - 1f
        val radians = (-72.125f + rate) * (Math.PI / 180.0).toFloat()
        // Independent transcription of Mth.sin/cos: cosine shifts BEFORE truncation, also for negative yaw.
        fun lut(i: Long) = kotlin.math.sin((i and 65535) / 10430.378350470453).toFloat()
        val x = lut((-radians * 10430.378350470453).toLong()) * 0.04f
        val z = lut((radians * 10430.378350470453 + 16384.0).toLong()) * 0.04f
        assertEquals(Point2(x.toDouble(), z.toDouble()), result.acceleration)
        assertEquals(Point2(0.3 * retention + x, 0.9 * retention + z), result.velocity)
    }
}

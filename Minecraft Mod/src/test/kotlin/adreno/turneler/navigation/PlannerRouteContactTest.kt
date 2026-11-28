package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.PI

class PlannerRouteContactTest {
    private fun world(blocked: (Point2, Point2) -> Boolean = { _, _ -> false }) = object : NavigationEnvironment {
        override fun iceBlock(x: Int, z: Int) = true
        override fun ice(position: Point2) = true
        override fun clear(from: Point2, to: Point2) = !blocked(from, to)
        override fun friction(position: Point2) = 0.98
    }
    private val route = IcerRoute(BezierPath(CubicBezier(Point2.ZERO, Point2(0.0, 10.0), Point2(0.0, 20.0),
        Point2(0.0, 30.0))), Point2.ZERO, doubleArrayOf(6.0), doubleArrayOf(0.98))
    private val state = BoatState(Point2(0.0, 15.0), Point2(0.0, 1.2), PI / 2, 0.0)

    @Test fun aDelayedResultIsAcceptedFromTheCurrentHullNotItsDistantCaptureOrigin() {
        val p = PlannerRouteContact.forwardProjection(route, state, world())
        assertNotNull(p)
        assertEquals(15.0, p!!.s, 1e-8)
        assertNull(PlannerRouteContact.forwardProjection(route, state.copy(position = route.path.end), world()))
        assertNull(PlannerRouteContact.forwardProjection(route, state.copy(position = Point2(9.0, 12.0)), world()))
    }

    @Test fun liveHullConnectorAndMeasuredNextTickOfRouteAreBothChecked() {
        val across = state.copy(position = Point2(3.0, 15.0))
        val wall = world { a, b -> (a.x - 1.0) * (b.x - 1.0) <= 0.0 }
        assertNull(PlannerRouteContact.forwardProjection(route, across, wall))
        val newlyBlocked = world { a, b -> (a.z - 16.0) * (b.z - 16.0) <= 0.0 }
        assertNull(PlannerRouteContact.forwardProjection(route, state, newlyBlocked))
        assertNull(PlannerRouteContact.forwardProjection(route, state.copy(velocity = state.velocity * -1.0), world()))
    }

    @Test fun oneTickEnvelopeIncludesEveryVanillaKeyStateAndAnAxisClippedByACollision() {
        for (origin in listOf(Point2.ZERO, Point2(29999990.0, -29999990.0))) {
            val before = state.copy(position = origin, velocity = Point2(-1.1, 2.5), angularVelocity = 0.03)
            for (mask in 0..15) {
                val keys = BoatInput(mask and 1 != 0, mask and 2 != 0, mask and 4 != 0, mask and 8 != 0)
                val after = IcerPhysics.moveAfterDamping(before, keys).position
                assertFalse(PlannerRouteContact.outsideLastTick(origin, before.velocity, keys, after), "$mask $origin")
                assertFalse(PlannerRouteContact.outsideLastTick(origin, before.velocity, keys, Point2(origin.x, after.z)))
            }
        }
    }

    @Test fun lateralCorrectionsAreNotHiddenByAHighForwardSpeedOrAFourBlockFloor() {
        val v = Point2(0.0, 5.0)
        assertTrue(PlannerRouteContact.outsideLastTick(Point2.ZERO, v, BoatInput.RELEASED, Point2(0.3, 5.0)))
        assertTrue(PlannerRouteContact.outsideLastTick(Point2.ZERO, Point2.ZERO, BoatInput.RELEASED, Point2(0.1, 0.0)))
        assertTrue(PlannerRouteContact.outsideLastTick(Point2.ZERO, v, BoatInput.steer(0, forward = true), Point2(0.1, 5.0)))
    }
}

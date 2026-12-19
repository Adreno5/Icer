package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class IcerControllerTest {
    private val terrain = IceTerrain.grid(-8..8, -10..180) { _, _ -> true }
    private val start = BoatState(Point2.ZERO, Point2(0.0, 0.5), 0.0, 0.0)
    private val route = IcerRoute(listOf(start.position, Point2(0.0, 160.0)), terrain, true)
    private val w = BoatInput(false, false, true, false)

    @Test fun nineRealInputsIncludeCoastingAndSteeredReverse() {
        val commands = IcerMotion.actions
        assertEquals(9, commands.distinct().size)
        assertTrue(BoatInput.RELEASED in commands)
        assertEquals(2, commands.count { it.backward && it.left != it.right })
        assertTrue(commands.none { it.left && it.right || it.forward && it.backward })
    }

    @Test fun postDragFirstTickAndExactlyNineMatchingTicks() {
        val c = IcerController()
        var state = start
        repeat(19) { tick ->
            val input = c.next(state, terrain, route, tick = tick.toLong())
            assertEquals(w, input)
            val moved = IcerPhysics.moveAfterDamping(state, input)
            assertEquals(moved.position, c.trajectory[1])
            assertEquals(1 + tick / 9, c.solves)
            assertEquals(54 - tick % 9 + 1, c.trajectory.size)
            state = IcerPhysics.damp(moved, terrain.friction(moved.position))
        }
    }

    @Test fun firstThrottleTrialsNeverConsumeThePlan() {
        val c = IcerController()
        val input = c.next(start, terrain, route, tick = 99)
        val trials = c.trials
        assertEquals(3, trials.size)
        repeat(20) {
            assertSame(trials, c.trials)
            assertTrue(trials.all { it.supported && it.input.left == input.left && it.input.right == input.right })
            assertEquals(0.0, trials.single { it.input == input }.rms)
            assertTrue(trials.filterNot { it.input == input }.all { it.rms!! > 0.0 })
        }
        val state = IcerPhysics.moveAfterDamping(start, input)
        c.next(IcerPhysics.damp(state, terrain.friction(state.position)), terrain, route, tick = 100)
        assertEquals(1, c.solves)
        assertEquals(54, c.trajectory.size)
    }

    @Test fun everyMeasuredFieldAndRevisionCanInvalidateAPlan() {
        val first = IcerPhysics.moveAfterDamping(start, w)
        val actual = IcerPhysics.damp(first, terrain.friction(first.position))
        val variants = listOf(actual.copy(position = actual.position + Point2(0.001, 0.0)),
            actual.copy(velocity = Point2(0.0, 0.5)), actual.copy(yaw = 0.01), actual.copy(angularVelocity = 0.01),
            actual.copy(y = 0.1))
        for (case in 0..variants.size + 3) {
            val c = IcerController()
            c.next(start, terrain, route, tick = 12)
            val map = if (case == 5) IceTerrain.grid(-8..8, -10..180) { _, _ -> true } else terrain
            val road = if (case == 6) IcerRoute(route.points, map, true) else route
            val settings = if (case == 7) IcerSettings(mapOf("plan_reuse" to 2.0)) else IcerSettings.DEFAULT
            c.next(variants.getOrElse(case) { actual }, map, road, settings, if (case == 8) 14 else 13)
            assertEquals(2, c.solves, "case $case")
        }
    }

    @Test fun signedZeroAtAWallPreservesThePlanButEvenOneUlpOfRealDriftInvalidatesIt() {
        for (vx in listOf(-0.0, -Double.MIN_VALUE)) {
            val driver = IcerController()
            val input = driver.next(start, terrain, route, tick = 1)
            val moved = IcerPhysics.moveAfterDamping(start, input)
            val measured = IcerPhysics.damp(moved, terrain.friction(moved.position))
            assertEquals(0.0, measured.velocity.x)
            driver.next(measured.copy(velocity = measured.velocity.copy(x = vx)), terrain, route, tick = 2)
            assertEquals(if (vx == 0.0) 1 else 2, driver.solves)
        }
    }

    @Test fun noRouteOrIceClearsDiagnosticsAndReleasesAllKeys() {
        val c = IcerController()
        c.next(start, terrain, route, tick = 0)
        assertEquals(BoatInput.RELEASED, c.next(start, terrain, null, tick = 1))
        assertNull(c.target)
        assertTrue(c.trajectory.isEmpty() && c.trials.isEmpty())
        val missing = IceTerrain.grid(-10..10, -10..10) { _, _ -> false }
        assertEquals(BoatInput.RELEASED, c.next(start, missing, route, tick = 2))
        assertEquals(Support.NONE, c.support)
        assertFalse(c.status.contains("终点"))
    }
}

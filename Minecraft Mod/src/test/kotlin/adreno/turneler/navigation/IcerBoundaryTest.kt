package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class IcerBoundaryTest {
    private val start = Point2(0.5, 0.5)
    private fun moving(speed: Double) = BoatState(start, Point2(0.0, speed), 0.0, 0.0)

    @Test fun aRealGapCallsForBrakingButTheSameScanDistanceOnOpenIceDoesNot() {
        // Both maps extend well beyond the road. The gap is in known terrain.
        val open = IceTerrain.grid(-32..32, -32..64) { _, _ -> true }
        val gap = IceTerrain.grid(-32..32, -32..64) { _, z -> z !in 7..15 }
        val line = listOf(start, Point2(0.5, 6.5))
        val scan = IcerRoute(line, open)
        val edge = IcerRoute(line, gap)
        val finish = IcerRoute(line, gap, terminal = true)
        for (s in listOf(0.0, 3.0, 6.0)) {
            assertTrue(scan.speedLimit(s).isInfinite())
            assertTrue(finish.speedLimit(s).isInfinite())
            assertTrue(edge.speedLimit(s).isFinite())
        }
        assertTrue(edge.speedLimit(0.0) > edge.speedLimit(3.0))
        assertTrue(edge.speedLimit(3.0) > edge.speedLimit(6.0))

        val state = moving(1.0)
        assertTrue(IcerController().next(state, open, scan, tick = 0).forward)
        assertTrue(IcerController().next(state, gap, edge, tick = 0).backward)
        assertTrue(IcerController().next(state, gap, finish, tick = 0).forward)

        val beyond = Point2(0.5, 6.75)
        assertFalse(scan.finished(beyond, scan.length))
        assertFalse(edge.finished(beyond, edge.length))
        assertTrue(finish.finished(beyond, finish.length))
    }

    @Test fun oneSafeTickLeft() = checkShortPlan(1, 1.19)

    @Test fun twoSafeTicksLeft() = checkShortPlan(2, 1.11)

    private fun checkShortPlan(ticks: Int, speed: Double) {
        // S still leaves a sliver of the hull on ice at the last tick. Coasting loses it.
        val map = IceTerrain.grid(-8..8, -8..16) { _, z -> z < ticks }
        val route = IcerRoute(listOf(start, Point2(0.5, ticks + HULL_HALF - 0.001)), map)
        val controller = IcerController()
        var measured = moving(speed)
        val plan = IcerMotion(route, map, IcerSettings.DEFAULT).solve(measured, 0.0)
        assertEquals(ticks, plan.size)
        for ((index, step) in plan.withIndex()) {
            val key = controller.next(measured, map, route, tick = index.toLong())
            assertEquals(step.input, key)
            assertTrue(key.backward)
            assertEquals(1 + ticks - index, controller.trajectory.size)
            val coast = controller.trials.single { !it.input.forward && !it.input.backward }
            assertFalse(coast.supported)
            val moved = requireNotNull(IcerPhysics.resolve(measured, key, map))
            assertEquals(moved.position, controller.trajectory[1])
            assertTrue(map.supportedSweep(measured.position, moved.position))
            measured = IcerPhysics.damp(moved, map.friction(moved.position))
        }
        assertEquals(Support.CENTRE_OUT, Support.at(map, measured.position))
        for (key in IcerMotion.actions) {
            val moved = requireNotNull(IcerPhysics.resolve(measured, key, map))
            assertFalse(map.supportedSweep(measured.position, moved.position))
        }
        val progress = route.project(measured.position, controller.progress, measured.speed).s
        assertTrue(IcerMotion(route, map, IcerSettings.DEFAULT).solve(measured, progress).isEmpty())
        assertEquals(BoatInput.RELEASED, controller.next(measured, map, route, tick = ticks.toLong()))
        assertTrue(controller.progress < route.length)
        assertTrue(controller.trajectory.isEmpty())
        assertTrue(controller.trials.isEmpty())
    }
}

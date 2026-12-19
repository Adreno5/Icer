package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.*

class IcerPathTest {
    private val generator = IcerPathGenerator()
    private val start = Point2(0.5, 0.5)
    private val boat = BoatState(start, Point2.ZERO, 0.0, 0.0)
    private val straight = IceTerrain.grid(-64..64, -64..64) { x, _ -> x in -1..1 }

    private fun verify(route: IcerRoute, terrain: NavigationEnvironment) {
        for ((a, b) in route.points.zipWithNext()) {
            assertTrue((b - a).length() <= 0.50000001)
            assertTrue(terrain.clear(a, b), "obstacle $a -> $b")
            assertTrue(terrain.supportedSweep(a, b), "gap $a -> $b")
        }
    }

    @Test fun followsTheMiddleFromTheExactBoatLocationAndNeverFinishesAtTheHorizon() {
        val route = generator.generate(boat, straight, null, 26.0)!!
        verify(route, straight)
        assertEquals(start, route.points.first())
        assertEquals(26.0, route.length, 1e-8)
        assertEquals(Point2(0.5, 26.5), route.points.last())
        assertEquals(Double.POSITIVE_INFINITY, route.speedLimit(0.0))
        assertFalse(route.finished(Point2(0.5, 30.0), route.length))
        val budget = IcerSettings(mapOf(IcerParameter.PATH_NODE_BUDGET.key to 512.0))
        val plain = IceTerrain.grid(-80..80, -80..80) { _, z -> z !in 36..38 }
        val short = generator.generate(boat, plain, null, 72.0, budget)!!
        verify(short, plain)
        assertTrue(short.length < 72.0)
        assertFalse(short.terminal)
    }

    @Test fun openIceDoesNotChooseTheFirstGridFrontierInsteadOfTheHeading() {
        val terrain = IceTerrain.grid(-80..80, -80..80) { _, _ -> true }
        for (angle in 0..345 step 15) {
            val state = boat.copy(yaw = Math.toRadians(angle.toDouble()))
            val route = generator.generate(state, terrain, null, 48.0)!!
            assertEquals(48.0, route.length, 1e-8)
            assertEquals(1.0, route.tangent(0.0).dot(state.forward), 1e-8)
            verify(route, terrain)
        }
    }

    @Test fun allowsPartialContactButDoesNotChangeToTheOtherLaneAcrossAGap() {
        val narrow = IceTerrain.grid(-20..20, -60..60) { x, z -> x == 0 && z <= 14 || x == 2 }
        val route = generator.generate(boat, narrow, null, 40.0)!!
        verify(route, narrow)
        assertTrue(route.points.all { it.x == start.x && !narrow.ice(it) })
        assertTrue(route.points.last().z in 13.0..15.0)
        assertNull(generator.generate(boat.copy(position = Point2(-3.0, 0.0)), narrow, null, 24.0))
    }

    @Test fun shortNarrowAndStaggeredRunsCannotLoseToStandingStill() {
        for ((dx, dz, count) in listOf(Triple(0, 1, 2), Triple(0, 2, 3), Triple(1, 1, 3),
            Triple(1, 2, 7), Triple(-2, 1, 7), Triple(2, 2, 6), Triple(0, 2, 10))) {
            val tiles = (0 until count).map { dx * it to dz * it }.toSet()
            val ice = IceTerrain.grid(-32..32, -32..32) { x, z -> x to z in tiles }
            val state = boat.copy(yaw = -atan2(dx.toDouble(), dz.toDouble()))
            val route = generator.generate(state, ice, null, 30.0)!!
            verify(route, ice)
            assertEquals(Point2(0.5 + dx * (count - 1), 0.5 + dz * (count - 1)), route.points.last())
        }
    }

    @Test fun crossesASupportedSeamAfterTurningUnlessAWallBlocksIt() {
        for (blocked in listOf(false, true)) {
            val walls = if (blocked) listOf(IceObstacle(8.0, 10.0, 9.0, 11.0)) else emptyList()
            val map = IceTerrain.grid(-40..40, -40..40, walls) { x, z ->
                x == 0 && z in -4..10 || z == 10 && x in 1..18 && x != 8
            }
            val route = generator.generate(boat, map, null, 36.0)!!
            verify(route, map)
            val end = route.points.last()
            assertTrue(if (blocked) end.x < 8.0 else end.x > 17.0, "end=$end")
        }
    }

    @Test fun followsTheConnectedArmOfAMirroredOrRotatedReturn() {
        for (sign in listOf(1, -1)) for (transpose in listOf(false, true)) {
            val ice = IceTerrain.grid(-40..40, -40..40) { x, z ->
                val u = (if (transpose) z else x) * sign
                val v = if (transpose) x else z
                v in -10..15 && (u in -1..1 || u in 3..5 || v >= 13 && u in -1..5)
            }
            val state = boat.copy(yaw = if (transpose) -PI / 2 else 0.0)
            val road = generator.generate(state, ice, null, 48.0)!!
            verify(road, ice)
            val end = road.points.last()
            assertTrue((if (transpose) end.x else end.z) < -6.0, "end=$end")
            assertTrue(((if (transpose) end.z else end.x) - 0.5) * sign > 2.0)
            assertTrue(road.points.any { (if (transpose) it.x else it.z) > 13.0 })
        }
    }

    @Test fun preservesTheSupportedForwardBranchDespiteAReversedBow() {
        val previous = generator.generate(boat, straight, null, 32.0)!!
        val next = generator.generate(boat.copy(position = Point2(0.7, 12.5), yaw = PI), straight,
            previous, 32.0, previousS = 12.0)!!
        assertEquals(Point2(0.5, 12.5), next.points.first())
        assertEquals(previous.point(16.0), next.point(4.0))
        assertEquals(Point2(0.5, 44.5), next.points.last())
    }

    @Test fun newlyPlacedWallReopensTheApproachBeforeTheOldLineHitsIt() {
        val before = generator.generate(boat, straight, null, 32.0)!!
        val wall = IceObstacle(-0.5, 10.0, 1.5, 11.0)
        val changed = IceTerrain.grid(-64..64, -64..64, listOf(wall)) { x, _ -> x in -2..2 }
        val replacement = generator.generate(boat, changed, before, 32.0)!!
        verify(replacement, changed)
        assertEquals(before.point(3.0), replacement.point(3.0))
        assertTrue(abs(replacement.point(8.0).x - start.x) > 0.25)
        assertTrue(replacement.points.last().z > 28.0)
    }

    @Test fun checksEveryShortcutAndRepairsOnlyTheBlockedPartOfAHandDrawnLine() {
        val wall = IceObstacle(-0.4, 10.0, 1.1, 12.0)
        val terrain = IceTerrain.grid(-64..64, -64..64, listOf(wall)) { x, _ -> x in -3..3 }
        val target = Point2(0.5, 22.5)
        val manual = generator.buildRoad(listOf(start, target), terrain)!!
        val auto = generator.generate(boat, terrain, null, 24.0)!!
        for (route in listOf(manual, auto)) {
            verify(route, terrain)
            assertTrue(route.points.any { abs(it.x - start.x) > 1.0 })
            assertTrue(route.points.last().z > 20.0)
        }
        assertTrue(manual.terminal)
        assertEquals(target, manual.points.last())
        assertEquals(Point2(0.5, 3.5), manual.point(3.0))
        val cut = IceTerrain.grid(-64..64, -64..64) { x, z -> x in -3..3 && z !in 9..11 }
        assertNull(generator.buildRoad(listOf(start, target), cut))
        val prefix = generator.generate(boat, cut, manual, 24.0)!!
        verify(prefix, cut)
        assertTrue(prefix.points.last().z < 10.0)
        assertFalse(prefix.terminal)
    }

    @Test fun projectionAndFinishRespectTheTraversedBranchAndFinalPlane() {
        val line = listOf(start, Point2(0.5, 10.5), Point2(6.5, 10.5),
            Point2(6.5, 1.5), Point2(-1.0, 1.5))
        val road = IcerRoute(line, straight, terminal = true)
        val crossing = Point2(0.5, 1.5)
        assertEquals(1.0, road.project(crossing, 0.5, 0.5).s, 1e-9)
        assertEquals(road.length - 1.5, road.project(crossing, road.length - 2.0, 0.5).s, 1e-9)
        val beyond = Point2(-1.5, 1.5)
        assertFalse(road.finished(beyond, 1.0))
        assertFalse(road.finished(crossing, road.length))
        assertTrue(road.finished(beyond, road.length))
    }

    @Test fun brakingUsesContactFrictionAndOnlyCountsReachableWalls() {
        val line = listOf(start, Point2(0.5, 14.5), Point2(12.5, 14.5))
        val wall = IceObstacle(-1.0, 17.0, 2.0, 18.0)
        fun road(friction: Double, gap: Boolean = false) =
            IcerRoute(line, IceTerrain.grid(-64..64, -64..64, listOf(wall), friction) { _, z ->
                !gap || z !in 7..9
            })
        val ice = road(0.98)
        assertTrue(ice.wallAhead(1.0))
        assertFalse(road(0.98, true).wallAhead(1.0))
        assertFalse(IcerRoute(line, straight).wallAhead(1.0))
        assertTrue(ice.speedLimit(1.0) > ice.speedLimit(12.0))
        assertTrue(ice.speedLimit(1.0) > road(0.989).speedLimit(1.0))
        assertEquals(Double.POSITIVE_INFINITY, ice.speedLimit(ice.length))
    }
}

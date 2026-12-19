package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class IcerTest {
    private val start = BoatState(Point2(0.5, 0.5), Point2.ZERO, 0.0, 0.0)

    @Test fun aWallClipsMotionBeforeTheIceCheckWithoutErasingTangentialSpeedOrSpin() {
        val terrain = IceTerrain.grid(-10..10, -10..10, listOf(IceObstacle(-4.0, 3.0, 4.0, 4.0))) { _, z -> z <= 2 }
        val state = start.copy(velocity = Point2(0.3, 8.0), angularVelocity = 0.06)
        val moved = IcerPhysics.resolve(state, BoatInput.RELEASED, terrain)!!
        assertEquals(Point2(0.8, 3 - HULL_HALF), moved.position)
        assertEquals(Point2(0.3, 0.0), moved.velocity)
        assertTrue(moved.angularVelocity > 0)
        assertTrue(terrain.supportedSweep(state.position, moved.position))
        assertFalse(terrain.supportedSweep(state.position, state.position + state.velocity))
    }

    @Test fun aMovingFrontierNeverFinishesAndUnsupportedRoutesNeverRun() {
        val terrain = IceTerrain.grid(-10..10, -10..80) { _, z -> z !in 2..4 }
        val blocked = IcerRoute(listOf(start.position, Point2(0.5, 12.5)), terrain)
        val c = IcerController()
        assertEquals(BoatInput.RELEASED, c.next(start.copy(velocity = Point2(0.0, 2.0)), terrain, blocked, tick = 0))
        val tiny = IcerRoute(listOf(start.position, Point2(0.5, 1.0)), terrain)
        assertEquals(BoatInput.RELEASED, c.next(start.copy(position = tiny.points.last()), terrain, tiny, tick = 1))
        assertFalse(c.status.contains("终点"))
        assertTrue(c.trajectory.isEmpty())
    }

    @Test fun dynamicallyReplacingATileWithAWallInvalidatesThePriorLine() {
        val terrain = IceTerrain.grid(-10..10, -10..80) { _, _ -> true }
        val changed = IceTerrain.grid(-10..10, -10..80, listOf(IceObstacle(-9.0, 4.0, 9.0, 5.0))) { _, _ -> true }
        val route = IcerRoute(listOf(start.position, Point2(0.5, 54.0)), terrain)
        val c = IcerController()
        val moving = start.copy(velocity = Point2(0.0, 0.5))
        assertTrue(c.next(moving, terrain, route, tick = 1).forward)
        assertEquals(BoatInput.RELEASED, c.next(moving, changed, route, tick = 2))
        assertTrue(c.trajectory.isEmpty())
    }

    @Test fun allSupportReadingsAreDistinctAndNoKeyDependsOnTheClock() {
        val map = IceTerrain.grid(-10..10, -10..70) { x, _ -> x in -1..1 }
        val line = IcerRoute(listOf(start.position, Point2(0.5, 60.0)), map)
        assertEquals(Support.FULL, Support.at(map, start.position))
        assertEquals(Support.PARTIAL, Support.at(map, Point2(1.6, 0.0)))
        assertEquals(Support.CENTRE_OUT, Support.at(map, Point2(2.1, 0.0)))
        assertEquals(Support.NONE, Support.at(map, Point2(2.6875, 0.0)))
        for (tick in listOf(0L, 7L, 136L)) {
            val c = IcerController()
            val key = c.next(start, map, line, tick = tick)
            assertTrue(key.forward)
            assertFalse(key.left || key.right || key.backward)
            assertTrue(map.supportedSweep(start.position, c.target!!))
            assertTrue(map.clear(start.position, c.target!!))
        }
    }
}

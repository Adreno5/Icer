package adreno.turneler.navigation

import kotlin.random.Random
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class IceTerrainTest {
    @Test fun aFloorOrOverheadFaceDoesNotBlockTheMapOrTheHull() {
        for (bottom in listOf(64.0, Math.nextDown(64.0), Math.nextUp(64.0))) {
            val b = IceTerrain.Builder(-3..3, -3..5, bottom)
            val top = bottom + 0.5625
            assertFalse(b.intersectsHull(63.0, 63.5, top))
            assertFalse(b.intersectsHull(63.0, 64.0, top))
            assertFalse(b.intersectsHull(top, 65.0, top))
            assertTrue(b.intersectsHull(64.0, 64.0625, top))
            assertTrue(b.intersectsHull(63.0, 64.5, top))
        }
    }

    @Test fun onlyThinEnclosedLinesCountForWidthAndNeverSupplyIce() {
        val b = IceTerrain.Builder(-10..10, -10..10)
        for (x in -10..10) for (z in -10..10) {
            if (x == 6 || x == -5 && z in -2..2 || x in 0..1 && z in 0..1 ||
                x == -2 && z == 4 || x == 3 && z == 4) continue
            b.floor(x, z, true, 0.98f)
        }
        b.unknown(-2, 4)
        b.obstacle(IceObstacle(3.0, 4.0, 4.0, 5.0))
        val terrain = b.build()
        assertTrue(terrain.laneBlock(-5, 0))
        assertFalse(terrain.iceBlock(-5, 0))
        assertFalse(terrain.laneBlock(6, 0))
        assertFalse(terrain.laneBlock(0, 0))
        assertFalse(terrain.laneBlock(-2, 4))
        assertFalse(terrain.laneBlock(3, 4))
        assertFalse(terrain.supportedSweep(Point2(1.0, -1.0), Point2(1.0, 3.0)))
    }

    @Test fun mapDistinguishesEmptyCellsFromUnknownAndOffMapCells() {
        val builder = IceTerrain.Builder(-3..2, -3..2)
        builder.unknown(-2, -1)
        builder.obstacle(IceObstacle(-2.0, -1.0, -1.0, 0.0))
        val terrain = builder.build()
        assertTrue(terrain.knownCell(-3, 2))
        assertFalse(terrain.iceBlock(-3, 2))
        assertFalse(terrain.obstacleAt(-2.5, 2.5))
        assertFalse(terrain.knownCell(-2, -1))
        assertFalse(terrain.obstacleAt(-1.5, -0.5))
        assertFalse(terrain.knownCell(-4, 0))
        assertFalse(terrain.knownCell(0, 3))
        assertFalse(terrain.obstacleAt(-3.1, 0.0))
        assertFalse(terrain.obstacleAt(0.0, 3.0))
        assertFalse(IceTerrain.Builder(-1..1, -1..1).build().obstacleAt(0.0, 0.0))
    }

    @Test fun mapUsesExactThinWallBoundsAcrossNegativeCellEdges() {
        val builder = IceTerrain.Builder(-3..2, -3..2)
        builder.obstacle(IceObstacle(-1.8, -0.9, -1.6, -0.7))
        builder.obstacle(IceObstacle(-1.2, -0.5, -0.8, -0.45))
        val terrain = builder.build()
        assertTrue(terrain.obstacleAt(-1.7, -0.8))
        assertTrue(terrain.obstacleAt(-1.2, -0.5))
        assertTrue(terrain.obstacleAt(-1.0, -0.48))
        assertTrue(terrain.obstacleAt(-0.9, -0.48))
        assertFalse(terrain.obstacleAt(-0.8, -0.48))
        assertFalse(terrain.obstacleAt(-1.1, -0.45))
        assertFalse(terrain.obstacleAt(-1.1, -0.51))
    }

    @Test fun edgeContactIsNotSupportAndPartialSupportIsNotFull() {
        val terrain = IceTerrain.grid(-5..5, -5..5) { x, z -> x == 0 && z == -1 }
        for (edge in listOf(-HULL_HALF, 1.0 + HULL_HALF)) {
            assertFalse(terrain.touchesIce(Point2(edge, -0.5)))
            assertTrue(terrain.touchesIce(Point2(Math.nextAfter(edge, 0.5), -0.5)))
        }
        assertTrue(terrain.touchesIce(Point2(-0.125, -1.25)))
        assertFalse(terrain.ice(Point2(0.5, -0.5)))
        assertFalse(terrain.iceBlock(-1, -2))
    }

    @Test fun detectsGapsAtSingleInstantsAndBetweenSupportedEndpoints() {
        val terrain = IceTerrain.grid(-5..5, -5..5) { x, z -> x <= 0 || z >= 2 }
        val a = Point2(0.6875, 0.3125)
        for (gap in listOf(0.0, 0.00001, 0.05)) {
            val b = Point2(2.6875, 2.3125 - gap)
            assertTrue(terrain.touchesIce(a) && terrain.touchesIce(b))
            assertFalse(terrain.supportedSweep(a, b))
            assertFalse(terrain.supportedSweep(b, a))
            assertTrue(terrain.clear(a, b))
        }
        assertTrue(terrain.supportedSweep(a, Point2(2.6875, 2.31251)))
        // Both support faces meet exactly at t = 1/5. Rounding t before interpolation
        // can make the boat appear one ulp into the next tile at the instant of loss.
        val corner = IceTerrain.grid(-12..12, -12..12) { x, z -> x <= 0 || z >= 1 }
        val p = Point2(0.6875, -1.6875)
        val q = Point2(5.6875, 8.3125)
        assertFalse(corner.supportedSweep(p, q))
        assertFalse(corner.supportedSweep(q, p))
        val rail = IceTerrain.grid(-7..7, -7..7) { x, _ -> x != 1 }
        assertTrue(rail.supportedSweep(Point2.ZERO, Point2(4.0, 0.0)))
    }

    @Test fun compareBothDirectionsToIndependentEdgeAndIntervalEnumeration() {
        val random = Random(909)
        val ice = (-6..6).flatMap { x -> (-6..6).map { z -> x to z } }.filter { random.nextInt(5) == 0 }.toSet()
        val terrain = IceTerrain.grid(-6..6, -6..6) { x, z -> x to z in ice }
        fun point() = Point2(random.nextDouble(-4.0, 4.0), random.nextDouble(-4.0, 4.0))
        repeat(1500) {
            val a = point()
            val b = point()
            val delta = b - a
            val events = sortedSetOf(0.0, 1.0)
            for (line in -5..5) for (edge in listOf(-0.6875, 0.6875)) {
                val tx = (line - edge - a.x) / delta.x
                val tz = (line - edge - a.z) / delta.z
                if (tx in 0.0..1.0) events.add(tx)
                if (tz in 0.0..1.0) events.add(tz)
            }
            val expected = (events + events.zipWithNext { l, r -> (l + r) / 2 }).all { t ->
                val p = a + delta * t
                ice.any { (x, z) ->
                    p.x + 0.6875 > x && p.x - 0.6875 < x + 1 &&
                        p.z + 0.6875 > z && p.z - 0.6875 < z + 1
                }
            }
            assertEquals(expected, terrain.supportedSweep(a, b), "$a -> $b")
            assertEquals(expected, terrain.supportedSweep(b, a), "$b -> $a")
        }
    }

    @Test fun groundIncludesDryBlocksAndCountsOneContactPerShapeOwner() {
        val builder = IceTerrain.Builder(-5..5, -5..5)
        builder.floor(-1, -1, true, 0.98f)
        builder.floor(-1, 0, true, 0.989f)
        builder.floor(0, -1, false, 0.6f)
        val boxes = mutableListOf(IceObstacle(0.0, 0.0, 0.2, 0.1), IceObstacle(0.2, 0.0, 0.3, 0.1))
        builder.contact(0, 0, 0.7f, boxes, true)
        boxes.clear()
        val terrain = builder.build()
        assertTrue(terrain.touchesIce(Point2.ZERO))
        assertFalse(terrain.ice(Point2.ZERO))
        assertTrue(terrain.clear(Point2.ZERO, Point2(3.0, 0.0)))
        assertEquals(((0.98f + 0.989f + 0.6f + 0.7f) / 4).toDouble(), terrain.friction(Point2.ZERO))
        assertThrows(IllegalStateException::class.java) { builder.floor(1, 0, true, 0.98f) }
    }

    @Test fun thinWallAndConnectingArmBlockEvenWhenEndpointsAreClear() {
        val boxes = mutableListOf(IceObstacle(1.4, 2.4, 1.6, 2.6), IceObstacle(0.0, 2.45, 1.4, 2.55))
        val terrain = IceTerrain.grid(-8..8, -8..8, boxes) { _, _ -> true }
        boxes.clear()
        val p = Point2.ZERO
        val dest = Point2(0.0, 4.0)
        assertTrue(terrain.clear(p, p) && terrain.clear(dest, dest))
        assertFalse(terrain.clear(p, dest) || terrain.clear(dest, p))
        assertEquals(2.45 - HULL_HALF, terrain.wallDistance(p, dest, 5.0)!!, 1e-12)
        assertNull(terrain.wallDistance(p, dest, 1.5))
        assertEquals(Point2(0.0, 2.45 - HULL_HALF), terrain.clip(p, dest))
        assertEquals(Point2(0.0, 2.55 + HULL_HALF - 4.0), terrain.clip(dest, p - dest))
        val flush = Point2(0.0, 2.45 - HULL_HALF)
        val slide = Point2(0.5, 0.0)
        assertTrue(terrain.clear(flush, flush + slide))
        assertEquals(slide, terrain.clip(flush, slide + dest))
        assertNull(terrain.wallDistance(flush, slide, 0.5))
        assertEquals(1.4 - HULL_HALF, terrain.wallDistance(flush, slide, 1.0)!!, 1e-12)
        assertEquals(Point2(1.4 - HULL_HALF, 0.0), terrain.clip(flush, slide * 2.0 + dest))
    }

    @Test fun axisOrderUsesDominantComponentAndXWinsTies() {
        val corner = IceObstacle(2.0, 2.0, 4.0, 4.0)
        val terrain = IceTerrain.grid(-8..8, -8..8, listOf(corner)) { _, _ -> true }
        val a = Point2.ZERO
        assertEquals(Point2(2.0, 2.0 - HULL_HALF), terrain.clip(a, Point2(2.0, 2.0)))
        assertEquals(Point2(2.0 - HULL_HALF, 2.1), terrain.clip(a, Point2(2.0, 2.1)))
        assertNull(terrain.clip(Point2(2.0, 2.0), Point2(1.0, 0.0)))
        assertEquals((2.0 - HULL_HALF) * kotlin.math.sqrt(2.0),
            terrain.wallDistance(a, Point2(1.0, 1.0), 5.0)!!, 1e-10)
    }

    @Test fun unknownCellsFailClosedAndMapsAreComparedByContent() {
        fun build(friction: Float = 0.98f, wall: Boolean = true, prior: IceTerrain? = null): IceTerrain {
            val b = IceTerrain.Builder(-7..7, -7..7)
            for (x in -7..7) for (z in -7..7) b.floor(x, z, true, friction)
            b.unknown(0, 3)
            if (wall) b.obstacle(IceObstacle(3.0, 0.0, 4.0, 1.0))
            return b.build(prior)
        }
        val terrain = build()
        assertTrue(terrain.ice(Point2.ZERO))
        assertFalse(terrain.iceBlock(0, 3))
        assertSame(terrain, build(prior = terrain))
        assertFalse(terrain.sameGeometry(build(wall = false)))
        assertFalse(terrain.sameGeometry(build(friction = 0.989f)))
        for (dest in listOf(Point2(0.0, 4.0), Point2(-9.0, 0.0))) {
            assertFalse(terrain.clear(Point2.ZERO, dest))
            assertNull(terrain.clip(Point2.ZERO, dest))
            assertNull(terrain.wallDistance(Point2.ZERO, dest, 6.0))
        }
    }

    @Test fun stopWallRayAtTheFirstUnknownTileEvenWithinOneSection() {
        fun map(gap: Int): IceTerrain {
            val b = IceTerrain.Builder(-4..4, -4..4)
            b.unknown(gap, 0)
            b.obstacle(IceObstacle(2.0, 0.0, 3.0, 1.0))
            return b.build()
        }
        val east = Point2(1.0, 0.0)
        val p = Point2(0.0, 0.5)
        assertEquals(2.0 - HULL_HALF, map(3).wallDistance(p, east, 48.0))
        assertEquals(2.0 - HULL_HALF, map(3).wallDistance(p, east, 2.0 - HULL_HALF))
        assertNull(map(1).wallDistance(p, east, 48.0))
    }
}

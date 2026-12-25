package adreno.turneler.client

import adreno.turneler.navigation.IceTerrain
import adreno.turneler.navigation.IcerRoute
import adreno.turneler.navigation.Point2
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.PI

class MinimapViewTest {
    private val centre = Point2(-52.375, 243.8125)
    private val ice = IceTerrain.grid(-8..64, -8..64) { _, _ -> true }

    private fun assertPoint(expected: Point2, actual: Point2) {
        assertEquals(expected.x, actual.x, 1e-9)
        assertEquals(expected.z, actual.z, 1e-9)
    }

    @Test fun playerStaysCentredAndLookingUpInAllEightCompassDirections() {
        // Minecraft yaw starts facing south and increases toward west.
        val compass = listOf(
            Point2(0.0, 1.0), Point2(-1.0, 1.0), Point2(-1.0, 0.0), Point2(-1.0, -1.0),
            Point2(0.0, -1.0), Point2(1.0, -1.0), Point2(1.0, 0.0), Point2(1.0, 1.0),
        )
        for (i in compass.indices) {
            val yaw = (if (i <= 4) i else i - 8) * PI / 4
            val view = MinimapView(centre, yaw, 12.0, 145)
            val ahead = compass[i].unit() * view.radius
            val right = compass[(i + 2) % 8].unit() * view.radius
            assertPoint(Point2(72.5, 72.5), view.project(centre))
            assertPoint(Point2(72.5, 0.0), view.project(centre + ahead))
            assertPoint(Point2(145.0, 72.5), view.project(centre + right))
            assertPoint(centre, view.world(72.5, 72.5))
        }
    }

    @Test fun terrainPixelsAndWorldOverlaysRoundTripAtArbitraryYawAndScale() {
        for (yaw in listOf(-2.41, 0.0, 0.39, 3 * PI)) for (size in listOf(88, 145)) {
            for (radius in listOf(6.25, MinimapView.MAX_RADIUS)) {
                val view = MinimapView(centre, yaw, radius, size)
                for (x in listOf(0.5, size / 2.0, size - 0.5)) for (y in listOf(0.5, 12.75, size - 0.5)) {
                    val world = view.world(x, y)
                    assertPoint(Point2(x, y), view.project(world))
                    assertPoint(world + view.across, view.world(x + 1, y))
                    assertPoint(world + view.down, view.world(x, y + 1))
                }
                val point = centre + Point2(-1.25, 2.75)
                val pixel = view.project(point)
                assertPoint(point, view.world(pixel.x, pixel.z))
            }
        }
    }

    @Test fun opposingCornersOfAnSBendBothTightenTheView() {
        val first = listOf(Point2.ZERO, Point2(0.0, 6.0), Point2(6.0, 6.0))
        val single = IcerRoute(first, ice)
        val double = IcerRoute(first + Point2(6.0, 18.0), ice)
        val one = MinimapView.bend(single, 0.0)
        val both = MinimapView.bend(double, 0.0)
        assertTrue(one > 0.0)
        assertTrue(both > one)
        assertTrue(MapReading(ice, 16.0, double).radius < MapReading(ice, 16.0, single).radius)
    }

    @Test fun farAndPassedCornersDoNotAffectTheView() {
        val corner = MinimapView.MAX_RADIUS + 8.0
        val route = IcerRoute(listOf(Point2.ZERO, Point2(0.0, corner), Point2(28.0, corner)), ice)
        val straight = MapReading(ice, 20.0).radius
        fun radiusAt(s: Double) = MapReading(ice, 20.0, route, s).radius
        assertEquals(straight, radiusAt(0.0), 1e-9)
        assertTrue(radiusAt(corner - 15.0) < straight)
        assertTrue(radiusAt(corner - 3.0) < radiusAt(corner - 15.0))
        assertEquals(straight, radiusAt(corner + 2.0), 1e-9)
        assertEquals(straight, radiusAt(route.length + 4.0), 1e-9)
    }

    @Test fun fasterMeansWiderAndSharperMeansCloserWithoutExceedingTheMapRange() {
        val speeds = listOf(0.0, 1.0, 10.0, 40.0, 80.0, 1e6)
        val bends = listOf(0.0, PI / 8, PI / 4, PI / 2, PI, 3 * PI)
        for (speed in speeds) {
            val radii = bends.map { MinimapView.radius(speed, it) }
            assertTrue(radii.all { it > 0 && it <= MinimapView.MAX_RADIUS })
            assertTrue(radii.zipWithNext().all { (a, b) -> a > b })
        }
        for (angle in bends) {
            val radii = speeds.map { MinimapView.radius(it, angle) }
            assertTrue(radii.zipWithNext().all { (a, b) -> a < b })
        }
        for (invalid in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals(MinimapView.radius(0.0, 0.0), MinimapView.radius(invalid, invalid))
        }
    }

    @Test fun retargetingTheLensKeepsPositionAndVelocityContinuous() {
        val lens = MapLens(22.0)
        val dt = 1e-6
        val before = lens.step(8.0, 1.0 / 60)
        assertTrue(before in 8.0..22.0 && before < 22.0)
        val current = lens.step(8.0, dt)
        assertEquals(current, lens.step(22.0, 0.0), 1e-12)
        val after = lens.step(22.0, dt)
        assertTrue(after < current)
        assertEquals((current - before) / dt, (after - current) / dt, 0.01)
        repeat(120) { lens.step(22.0, 1.0 / 60) }
        assertEquals(22.0, lens.radius, 1e-8)
    }

    @Test fun lensFollowsTheSameElapsedTimeAtThirtySixtyAndHighFrameRates() {
        fun samples(fps: Int): List<Double> {
            val lens = MapLens(21.0)
            return listOf(7.0, 7.0, 20.0, 13.0, 13.0).map { target ->
                repeat(fps / 10) { lens.step(target, 1.0 / fps) }
                lens.radius
            }
        }
        val reference = samples(30)
        assertTrue(reference.first() in 7.01..20.99)
        for (fps in listOf(60, 120, 240)) {
            reference.zip(samples(fps)).forEach { (a, b) -> assertEquals(a, b, 1e-9) }
        }
    }

    @Test fun hudAndMapRemainInsideTheWindowWhenDraggedTogether() {
        for ((w, h) in listOf(320 to 180, 640 to 360, 1920 to 1080, 320 to 120)) {
            val hud = HudLayout(w, h, map = true)
            val plain = HudLayout(w, h, map = false)
            assertTrue(hud.mapSize > 0)
            assertTrue(hud.mapLeft > hud.card)
            assertEquals(hud.mapLeft + hud.mapSize, hud.width)
            assertTrue(hud.mapHeight > hud.mapSize && hud.mapHeight <= hud.height)
            assertEquals(0, plain.mapSize)
            assertEquals(0, plain.mapHeight)
            assertEquals(plain.card, plain.width)
            assertTrue(plain.width < hud.width)
            for (layout in listOf(hud, plain)) {
                assertTrue(layout.width in 1..w && layout.height in 1..h)
                val x = w - layout.width
                val y = h - layout.height
                assertArrayEquals(intArrayOf(0, 0), layout.placed(-100, -100))
                assertArrayEquals(intArrayOf(x, y), layout.placed(w, h))
                assertArrayEquals(intArrayOf(x / 2, y / 2), layout.placed(x / 2, y / 2))
            }
        }
    }

    @Test fun resizingByOnePixelCannotDoubleTheHudOrChangeBothCardsAtOnce() {
        for (gui in 1..4) {
            for (w in 320..960) {
                val hud = HudLayout(w, 480, true, gui)
                val next = HudLayout(w + 1, 480, true, gui)
                assertTrue(next.width - hud.width in 0..3, "width=$w, scale=$gui")
                assertTrue(next.height - hud.height in 0..2)
            }
            for (h in 240..480) {
                val hud = HudLayout(960, h, true, gui)
                val next = HudLayout(960, h + 1, true, gui)
                assertTrue(next.width - hud.width in 0..3, "height=$h, scale=$gui")
                assertTrue(next.height - hud.height in 0..2)
            }
        }
    }
}

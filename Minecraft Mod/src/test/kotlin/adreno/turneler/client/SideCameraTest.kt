package adreno.turneler.client

import adreno.turneler.navigation.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.*

class SideCameraTest {
    private val here = Point2(.5, .5)
    private val surface = IceTerrain.grid(-36..36, -36..36) { x, _ -> x in -2..2 }
    private val flat = MapReading(surface, 0.0)
    private fun shot(data: MapReading) = SideCamera().frame(data, here, .0, 1.0 / 60, 256)

    @Test fun slowRidesShowTheBoatAndFastRidesShowMoreRoad() {
        var before = 0.0
        for (speed in listOf(0.0, .1, 2.0, 4.0, 12.0, 32.0, 72.0)) {
            val shot = shot(flat.copy(speed = speed))
            assertTrue(shot.radius > before)
            assertEquals(10.0, Math.toDegrees(shot.pitch), 1e-9)
            val ship = shot.project(here, .0)
            assertTrue(ship.x in 76.0..128.0)
            assertTrue(shot.project(Point2(.5, 3.0), .0).x > ship.x)
            before = shot.radius
        }
        assertEquals(4.0, shot(flat).radius)
        assertTrue(HudLayout(1920, 1080, true).mapSize > 170)
    }

    @Test fun sideHoldsWhenCountersteeringAndTiltsOnlyForForeshortening() {
        val camera = SideCamera()
        val sample = flat.copy(speed = 12.0, velocity = Point2(.0, .6))
        repeat(140) {
            val view = camera.frame(sample.copy(bow = it * .18), here, .0, 1.0 / 60, 256)
            assertEquals(0.0, view.axis.x, 1e-9)
            assertEquals(10.0, Math.toDegrees(view.pitch), 1e-8)
        }
        val across = sample.copy(trajectory = listOf(here, Point2(5.5, .5)))
        val initial = camera.frame(across, here, .0, 1.0 / 60, 256)
        assertTrue(Math.toDegrees(initial.pitch) in 10.0..12.0)
        assertTrue(shot(across).pitch > initial.pitch)
        repeat(150) { camera.frame(sample, here, .0, 1.0 / 60, 256) }
        assertEquals(10.0, Math.toDegrees(camera.frame(sample, here, .0, .0, 256).pitch), 1e-6)
    }

    @Test fun lowerLandingIsInFrameAndTheCeilingAndDecorDoNotHideIt() {
        val field = IceVolume.Builder(-12..12, -10..9, -12..12).apply {
            for (i in -2..1) block(0, -1, i, true)
            for (i in 3..5) block(0, -4, i, true)
            for (i in -5..5) block(0, 2, i, true)
            block(1, 0, 1)
            block(1, 1, 1)
            water(1, -1, -1, WaterCell(bubble = 1))
        }.build()
        val landing = Point2(.5, 3.5)
        val sample = flat.copy(volume = field, steps = listOf(PadAim(here, .0), PadAim(landing, -3.0)))
        val view = shot(sample)
        val p = view.project(landing, -3.0)
        assertTrue(p.x in 1.0..255.0 && p.z in 1.0..255.0)
        val boxes = MapGeometry.collect(sample, here, view.radius)
        assertFalse(boxes.any { it.top > 1.0 })
        assertTrue(boxes.any { it.top == -3.0 && it.paint == MapGeometry.ICE })
        assertTrue(boxes.any { it.paint == MapGeometry.WALL })
        assertTrue(boxes.any { it.paint == MapGeometry.UP })
        val image = MinimapImage()
        image.render3d(view, sample)
        assertTrue(image.pixels.any { it == 0xFF9BBCEF.toInt() })
        assertTrue(image.pixels.any { it == 0xFF5BEEAD.toInt() })
    }
}

package adreno.turneler.client

import adreno.turneler.navigation.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.PI

class MinimapImageTest {
    private val tile = MinimapImage()
    private val player = Point2(0.5, 0.5)
    private val terrain = IceTerrain.grid(-16..16, -16..16,
        listOf(IceObstacle(0.375, 5.375, 0.625, 5.625))) { x, _ -> x in -2..2 }

    private fun pixel(x: Int, y: Int) = tile.pixels[y * tile.size + x]

    @Test fun anInsetIsDistinctFromIceEmptySpaceAndProtrudingBoxes() {
        val map = IceTerrain.grid(-10..10, -10..10, listOf(IceObstacle(0.0, 6.0, 1.0, 7.0))) { x, z ->
            x in -3..3 && !(x == 0 && z in 3..4)
        }
        tile.render(MinimapView(player, 0.0, 8.0, tile.size), MapReading(map, 0.0), 0.02)
        assertEquals(0xFFB1C5D2.toInt(), pixel(128, 64))
        assertEquals(0xFF6493B8.toInt(), pixel(128, 48))
        assertEquals(0xFFFFB067.toInt(), pixel(128, 32))
        assertEquals(0xFF1E2A36.toInt(), pixel(48, 64))
    }

    @Test fun fenceRotatesWhileThePlayerStaysFacingUp() {
        val read = MapReading(terrain, 0.0)
        for ((i, post) in listOf(128 to 48, 48 to 128, 128 to 208, 208 to 128).withIndex()) {
            tile.render(MinimapView(player, i * PI / 2.0, 8.0, tile.size), read, 0.02)
            assertEquals(0xFFFFB067.toInt(), pixel(post.first, post.second))
            assertEquals(-1, pixel(127, 118))
            assertEquals(0xFFB5ECFF.toInt(), pixel(128, 118))
            assertNotEquals(-1, pixel(127, 138))
        }
    }

    @Test fun tracingAPlanNeverChangesItsInputsAndUnmountClearsBothLines() {
        val end = Point2(0.5, -7.5)
        val route = IcerRoute(listOf(player, end), terrain)
        val motion = listOf(player, Point2(1.5, -3.5), end)
        val read = MapReading(terrain, 12.0, route, 0.0, motion)
        val view = MinimapView(player, PI, 8.0, tile.size)
        val initial = route.points.toList()
        repeat(15) { tile.render(view, read, 0.02) }
        assertEquals(0xFF53F2A9.toInt(), pixel(128, 64))
        assertEquals(0xFF3BAFFF.toInt(), pixel(144, 64))
        assertEquals(initial, route.points)
        assertEquals(motion, read.trajectory)
        tile.clear()
        tile.render(view, MapReading(terrain, 0.0), 0.02)
        assertFalse(tile.pixels.any { it == 0xFF53F2A9.toInt() || it == 0xFF3BAFFF.toInt() })
        assertNotEquals(pixel(64, 64), pixel(128, 64))
    }
}

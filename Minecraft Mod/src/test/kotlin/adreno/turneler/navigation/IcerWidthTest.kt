package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class IcerWidthTest {
    @Test fun bothBanksLimitTheWeight() {
        val line = listOf(Point2(0.5, 0.5), Point2(0.5, 20.5))
        fun weight(map: IceTerrain) = IcerRoute(line, map, true).offsetWeight(10.0)
        assertEquals(1.0 / 27.0, weight(IceTerrain.grid(-10..10, -2..22) { _, _ -> true }))
        for (sign in listOf(-1, 1)) {
            val gap = IceTerrain.grid(-10..10, -2..22) { x, _ -> x != sign * 2 }
            assertEquals(1.0, weight(gap))
        }
        val post = IceObstacle(2.0, 10.0, 2.1, 10.1)
        assertEquals(1.0, weight(IceTerrain.grid(-10..10, -2..22, listOf(post)) { _, _ -> true }))
    }
}

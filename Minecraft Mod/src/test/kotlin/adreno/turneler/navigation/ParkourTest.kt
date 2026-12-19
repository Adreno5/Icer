package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.*

class ParkourTest {
    private val settings = IcerSettings.DEFAULT
    private val start = BoatState(Point2(0.5, 0.5), Point2.ZERO, 0.0, 0.0, y = 5.0)
    private val up = Point2(0.0, 1.0)
    private fun world() = IceVolume.Builder(-24..24, -10..9, -14..48)
    private fun IceVolume.Builder.row(x: Int, z: IntRange, y: Int) {
        for (i in z) block(x, y - 1, i, true, if (y % 2 == 0) 0.989f else 0.98f)
    }

    private fun drive(map: IceVolume, initial: BoatState = start, target: Double, distance: Double): List<BoatState> {
        val pilot = LocalPilot()
        val floors = map.pads.map { it.y }.distinct().associateWith { y ->
            IceTerrain.grid(-24..24, -14..48) { x, z -> map.ice(x, y, z) }
        }
        val air = IceTerrain.grid(-24..24, -14..48) { _, _ -> false }
        var state = initial
        val rows = arrayListOf(initial)
        val log = StringBuilder()
        for (tick in 0 until 120) {
            val measured = map.measure(state)
            val floor = if (measured.y % 1.0 == 0.0) floors[measured.y.toInt()] ?: air else air
            val keys = pilot.next(measured, floor, settings, 48, tick.toLong(), inspect = tick == 0) { map }
            val c = pilot.controller
            if (tick == 0) log.appendLine(c.parkour?.points.toString())
            log.appendLine("$tick: ${state.position} ${state.y}, v=${state.velocity}, ${c.status} ${c.padIndex} $keys")
            state = requireNotNull(map.resolve(measured, keys)) { log.toString() }
            assertFalse(map.sample(state.position, state.y).dry) { log.toString() }
            assertEquals(state.position, c.trajectory.getOrNull(1)) { log.toString() }
            if (c.parkour != null) assertEquals(state.y, c.levels[1])
            rows.add(state)
            if (state.y == target && state.position.z >= distance && map.sample(state.position, state.y).ice) return rows
        }
        fail<Unit>(log.toString())
        return rows
    }

    @Test fun landsOnOffsetNarrowPlatformsAndKeepsDrivingInBothDirections() {
        for (sign in listOf(-1, 1)) {
            val map = world().apply {
                row(0, -2..3, 5)
                row(sign, 7..11, 4)
                row(sign * 3, 15..19, 2)
                row(sign * 2, 23..39, 1)
            }.build()
            val ride = drive(map, target = 1.0, distance = 26.0)
            assertEquals(listOf(5.0, 4.0, 2.0, 1.0), ride.filter { map.sample(it.position, it.y).ice }.map { it.y }.distinct())
            assertTrue(ride.any { it.vy < 0.0 && it.acceleration != Point2.ZERO })
        }
    }

    @Test fun unreachableRiseAndUnknownAreNeverAFlightPlan() {
        for (height in listOf(6, 4)) {
            val map = world().apply {
                row(0, -1..1, 5)
                row(0, 4..9, height)
                if (height == 4) for (x in -24..24) unknown(x, 3)
            }.build()
            assertNull(ParkourPath.find(map.measure(start), map, up, 48.0, settings))
        }
    }

    @Test fun aRouteHintNeverAuthorizesAnUnfinishedFall() {
        val map = world().apply {
            row(0, -1..1, 5)
            row(0, 11..14, 4)
        }.build()
        val edge = start.copy(position = Point2(0.5, 2.67), velocity = Point2(0.0, 0.2))
        val route = ParkourRoute(listOf(PadAim(edge.position, 5.0), PadAim(Point2(0.5, 11.5), 4.0)), 2)
        assertTrue(ParkourMotion(route, map, settings).solve(map.measure(edge), 0).isEmpty())
    }
}

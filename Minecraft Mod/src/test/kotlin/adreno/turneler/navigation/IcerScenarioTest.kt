package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.*

/** Exercise the actual rolling route and cached control loop with no precomputed guide. */
class IcerScenarioTest {
    private class Ride(yaw: Double = 0.0) {
        val pilot = LocalPilot()
        var state = BoatState(Point2(0.5, 0.5), Point2.ZERO, yaw, 0.0)
        private var tick = 0L

        fun step(map: IceTerrain): BoatInput {
            val before = state.position
            val measured = IcerPhysics.damp(state, map.friction(before))
            val input = pilot.next(measured, map, IcerSettings.DEFAULT, 48, tick++, inspect = false)
            val message = "tick $tick at $before, input $input, ${pilot.controller.status}"
            state = requireNotNull(IcerPhysics.resolve(measured, input, map)) { message }
            assertTrue(map.supportedSweep(before, state.position), message)
            assertTrue(map.clear(state.position, state.position), message)
            assertEquals(false, pilot.route?.terminal, message)
            assertEquals(state.position, pilot.controller.trajectory.getOrNull(1), message)
            return input
        }
    }

    @Test fun drivesFromAPadOntoDiagonalSingleTilesAndAcrossAMissingRow() {
        for (sign in listOf(-1, 0, 1)) {
            val map = IceTerrain.grid(-64..64, -64..64) { x, z ->
                if (sign == 0) x == 0 && z != 7 || x == 2
                else if (z in -1..1) abs(x) <= 1 else z >= 2 && x == sign * z
            }
            val ride = Ride(-sign * PI / 4)
            for (tick in 1..100) {
                ride.step(map)
                if (ride.state.position.z > 15) break
            }
            assertTrue(ride.state.position.z > 15, "sign=$sign ${ride.state}")
            if (sign == 0) assertEquals(0.5, ride.state.position.x, 0.1)
        }
    }

    @Test fun detoursAroundFlushSolidChevronsAndDots() {
        for (diagonal in listOf(false, true)) {
            val builder = IceTerrain.Builder(-16..86, -16..80)
            for (z in -12..76) for (x in -10..84) {
                val across = if (diagonal) x - z else x
                if (abs(across) > (if (diagonal) 7 else 5)) continue
                val mark = if (diagonal) {
                    x == 8 && z in 8..11 || z == 8 && x in 8..11 || x == z && z in 10..15
                } else {
                    z == 8 + abs(x) && abs(x) <= 3 || x == 0 && z in 12..16
                }
                builder.floor(x, z, !mark, if (mark) 0.6f else 0.98f)
            }
            val map = builder.build()
            val dot = Point2(if (diagonal) 13.5 else 0.5, 13.5)
            assertFalse(map.ice(dot))
            assertFalse(map.insideLane(dot))
            assertFalse(map.avoidsBank(dot, dot))
            assertTrue(map.friction(dot) < 0.97)
            val ride = Ride(if (diagonal) -PI / 4 else 0.0)
            for (tick in 1..200) {
                ride.step(map)
                if (tick == 1) {
                    val line = ride.pilot.route!!.points
                    assertTrue(line.last().z > 25, line.last().toString())
                    for ((a, b) in line.zipWithNext()) assertTrue(map.avoidsBank(a, b))
                }
                val p = ride.state.position
                assertTrue(map.iceBlock(floor(p.x).toInt(), floor(p.z).toInt()), p.toString())
                if (ride.state.position.z >= 25) break
            }
            assertTrue(ride.state.position.z >= 25, ride.state.toString())
        }
    }

    @Test fun rotatedAndMirroredCornersReachTheExitAlongTheNewHeading() {
        for ((rotate, sign) in listOf(false to 1, false to -1, true to 1)) {
            val map = IceTerrain.grid(-64..64, -64..64) { x, z ->
                val across = (if (rotate) -z else x) * sign
                val along = if (rotate) x else z
                across in -1..1 && along <= 21 || along in 19..21 && across >= -1
            }
            val ride = Ride(if (rotate) -PI / 2 else 0.0)
            val exit = if (rotate) Point2(0.0, -sign.toDouble()) else Point2(sign.toDouble(), 0.0)
            val corner = if (rotate) Point2(20.5, 0.5) else Point2(0.5, 20.5)
            var turned = false
            for (tick in 1..110) {
                ride.step(map)
                if ((ride.state.position - corner).dot(exit) > 14.0) {
                    turned = true
                    break
                }
            }
            assertTrue(turned, "rotate=$rotate sign=$sign ${ride.state}")
            assertTrue(ride.state.velocity.dot(exit) > 0.0)
            assertTrue(abs((ride.state.position - corner).cross(exit)) < 1.5)
        }
    }

    @Test fun aWallPlacedDuringExecutionChangesTheRouteBeforeTheBoatGetsThere() {
        fun road(vararg walls: IceObstacle) =
            IceTerrain.grid(-64..64, -64..80, walls.toList()) { x, _ -> x in -2..2 }
        val open = road()
        val obstacle = IceObstacle(-0.5, 22.0, 1.5, 23.0)
        val blocked = road(obstacle)
        val ride = Ride()
        repeat(5) { ride.step(open) }
        val old = ride.pilot.route!!
        val initialCount = ride.pilot.controller.solves
        assertTrue(old.points.any(obstacle::overlaps))
        ride.step(blocked)
        assertTrue(ride.pilot.controller.solves > initialCount)
        assertNotSame(old, ride.pilot.route)
        assertTrue(ride.pilot.route!!.points.none(obstacle::overlaps))
        for (tick in 1..100) {
            ride.step(blocked)
            if (ride.state.position.z > 30.0) break
        }
        assertTrue(ride.state.position.z > 30.0, ride.state.toString())
        val count = ride.pilot.controller.solves
        ride.step(open)
        assertTrue(ride.pilot.controller.solves > count)
    }

    @Test fun aSideImpulseInvalidatesTheCachedPlanAndTheBoatReturnsToTheLane() {
        val map = IceTerrain.grid(-64..64, -64..100) { x, _ -> x in -1..1 }
        val ride = Ride()
        repeat(14) { ride.step(map) }
        val count = ride.pilot.controller.solves
        ride.state = ride.state.copy(velocity = ride.state.velocity + Point2(0.09, 0.0))
        ride.step(map)
        assertTrue(ride.pilot.controller.solves > count)
        var peak = 0.0
        repeat(45) {
            ride.step(map)
            peak = max(peak, abs(ride.state.position.x - 0.5))
        }
        assertTrue(peak > 0.2)
        assertTrue(abs(ride.state.position.x - 0.5) < peak / 2, "peak=$peak end=${ride.state}")
        assertTrue(ride.state.position.z > 28.0)
    }

    @Test fun longBlueIceStraightStaysOnCourseAcrossMovingTerrainWindows() {
        val ride = Ride()
        var anchor = Int.MIN_VALUE
        var windows = 0
        lateinit var map: IceTerrain
        for (tick in 1..130) {
            // Same eight-block alignment and horizon margin as MinecraftTerrain.snapshot.
            val z = floor(ride.state.position.z).toInt() and -8
            if (anchor != z) {
                anchor = z
                windows++
                map = IceTerrain.grid(-51..58, z - 51..z + 58, friction = 0.989) { x, _ -> x in -1..1 }
            }
            val before = ride.state.position
            val input = ride.step(map)
            assertTrue(input.forward && !input.left && !input.right, "tick $tick, $input")
            assertEquals(before.x, ride.state.position.x, 1e-8)
            assertTrue(ride.state.position.z > before.z)
            if (ride.state.position.z >= 160.0) break
        }
        assertTrue(ride.state.position.z >= 160.0)
        assertTrue(windows >= 20)
    }
}

package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.*

class WaterRideTest {
    private fun drive(field: IceVolume, y: Double, z: Double, targetY: Double?, correct: Boolean = false): List<BoatState> {
        val pilot = LocalPilot()
        var state = BoatState(Point2(.5, .5), Point2.ZERO, .0, .0, y = y)
        val log = StringBuilder()
        val result = ArrayList<BoatState>()
        var fixed = false
        for (t in 0L..220) {
            val at = field.measure(state)
            val measured = if (correct && !fixed && at.medium == BoatMedium.IN_AIR && at.vy < -.08) {
                fixed = true
                at.copy(position = at.position + Point2(.125, .0), velocity = at.velocity + Point2(.008, .0))
            } else at
            val map = field.slice(measured.y)
            val keys = pilot.next(measured, map, IcerSettings.DEFAULT, 36, t, false) { field }
            val c = pilot.controller
            if (t == 0L) log.appendLine("route=" + c.parkour?.points)
            state = field.resolve(measured, keys)!!
            val g = field.sample(state.position, state.y)
            result.add(state)
            if (t % 5 == 0L || t > 15 || c.trajectory.size < 2)
                log.appendLine("$t ${state.position} y=${state.y} v=${state.velocity} vy=${state.vy} ${c.status} $keys i=${c.padIndex} ${c.trajectory.size} to=${c.trajectory.lastOrNull()}")
            assertFalse(g.dry || state.ejected || state.webbed, log::toString)
            assertEquals(state.position, c.trajectory.getOrNull(1)) { log.toString() }
            if (state.position.z > z && if (targetY == null) g.water != null else g.ice && state.y == targetY) {
                assertEquals(correct, fixed)
                return result
            }
        }
        fail<Unit>(log.toString())
        return result
    }

    @Test fun launchBySurfaceBubbleOnlyThenLandOnElevatedIce() {
        val field = IceVolume.Builder(-16..16, -8..12, -15..42).apply {
            for (x in -2..2) {
                for (z in -4..3) water(x, -1, z, WaterCell(bubble = 1))
                for (z in 4..20) block(x, 1, z, true)
            }
        }.build()
        val tape = drive(field, -.48, 9.0, 2.0)
        assertTrue(tape.take(59).all { it.y < 0 })
        assertTrue(tape.any { it.vy == .6 })
    }

    @Test fun bubbleLaunchAtWorldHeightWithSolidBanks() {
        val field = IceVolume.Builder(-16..16, 65..94, -15..42).apply {
            for (x in -3..3) for (z in -5..21) {
                block(x, 78, z)
                if (abs(x) == 3 || z == -5 || z == 21) block(x, 79, z)
                else water(x, 79, z, WaterCell(bubble = if (z < 4) 1 else 0))
                if (abs(x) <= 2 && z >= 4) block(x, 81, z, true, .989f)
            }
        }.build()
        drive(field, 79.52, 9.0, 82.0)
    }

    @Test fun replanDuringAscentTargetsTheReachableLipNotTheFarEndOfTheShelf() {
        for (sign in listOf(-1, 1)) {
            val field = IceVolume.Builder(-14..14, 65..94, -12..42).apply {
                for (x in -2..2) {
                    for (z in -4..20) water(x, 79, z, WaterCell(bubble = if (z < 4) 1 else 0))
                    for (z in 4..21) block(x, 81, z, true, .989f)
                }
            }.build()
            // Re-anchor on a new vertical snapshot, two ticks after a genuine surface pulse.
            val state = field.measure(BoatState(Point2(.5 - sign * .172, 3.208), Point2(-sign * .0081, .0122),
                Math.toRadians(sign * 22.0), Math.toRadians(-sign * 6.0), y = 80.38326, vy = .41,
                medium = BoatMedium.IN_AIR))
            val course = requireNotNull(ParkourPath.find(state, field, Point2(.0, 1.0), 36.0, IcerSettings.DEFAULT))
            val motion = ParkourMotion(course, field, IcerSettings.DEFAULT)
            val steps = motion.solve(state, 0)
            assertTrue(steps.isNotEmpty()) { "Unreachable initial landing: ${course.points.take(3)}" }
            val last = steps.last().moved
            assertTrue(last.y == 82.0 && field.sample(last.position, last.y).ice)
        }
    }

    @Test fun exitDownwardColumnBeforeItEjectsThePlayer() {
        val field = IceVolume.Builder(-16..16, -7..9, -15..42).apply {
            for (x in -2..2) for (z in -4..20)
                water(x, -1, z, WaterCell(bubble = if (z < 4) -1 else 0))
        }.build()
        val tape = drive(field, -.48, 9.0, null)
        assertTrue(tape.size < 60 && tape.last().bubbleTime == 0)
    }

    @Test fun landInMovingWaterAfterAnAirborneCorrection() {
        val field = IceVolume.Builder(-16..16, -8..12, -15..42).apply {
            for (x in -2..2) {
                for (z in -4..3) block(x, -1, z, true)
                for (z in 4..26) water(x, -3, z, if (z in 11..15)
                    WaterCell(source = false, flow = Point2(.4, .8)) else WaterCell())
            }
        }.build()
        val tape = drive(field, .0, 18.0, null, true)
        assertTrue(tape.any { it.medium == BoatMedium.IN_AIR })
        assertTrue(tape.any { it.medium == BoatMedium.IN_WATER })
    }
}

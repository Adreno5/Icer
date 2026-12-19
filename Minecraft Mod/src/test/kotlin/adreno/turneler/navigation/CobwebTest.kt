package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.*

class CobwebTest {
    private val start = Point2(.5, .5)
    private val boat = BoatState(start, Point2.ZERO, 0.0, 0.0)
    private fun road(webX: Int? = null, y: Int = 0, z: Int = 12, previous: IceVolume? = null) =
        IceVolume.Builder(-9..9, -3..5, -8..80).apply {
            for (x in -4..4) for (i in -6..76) block(x, -1, i, true)
            if (webX != null) web(webX, y, z)
        }.build(previous)

    @Test fun rimOnWebIsNotAFlushBankOrASolidWall() {
        val field = road(1)
        val map = field.slice(0.0)
        val end = Point2(.5, 24.0)
        assertTrue(map.iceBlock(1, 12))
        assertTrue(map.webAt(1, 12))
        assertTrue(map.obstacleAt(1.3, 12.5))
        assertFalse(map.clear(start, end))
        assertFalse(map.supportedSweep(start, end))
        assertTrue(map.avoidsBank(start, end))
        assertNull(map.wallDistance(start, Point2(0.0, 1.0), 24.0))
        assertEquals(end - start, map.clip(start, end - start))
        assertEquals(.98, map.friction(Point2(.5, 12.5)), 1e-6)
        val touch = 1 - HULL_HALF
        assertTrue(map.clear(Point2(touch, .5), Point2(touch, 24.0)))
        assertFalse(map.clear(Point2(Math.nextUp(touch), .5), Point2(Math.nextUp(touch), 24.0)))
        assertFalse(field.avoidsWeb(start, end, 0.0))
        assertTrue(field.avoidsWeb(start, end, 1.0))
        assertTrue(road(1, 1).slice(0.0).clear(start, end))
    }

    @Test fun detectTheVanillaAxisOrderEvenWhenTheDiagonalMissesAndCheckFalling() {
        val field = road(3, 0, 0)
        val flat = field.slice(0.0)
        val p = Point2(4.5, 4.5)
        assertTrue(flat.clear(start, p))
        val moving = boat.copy(velocity = p - start)
        val hit = IcerPhysics.resolve(moving, BoatInput.RELEASED, flat)!!
        assertEquals(p, hit.position)
        assertTrue(hit.webbed)
        assertTrue(field.resolve(moving, BoatInput.RELEASED)!!.webbed)
        val fall = road(0, 1, 0).resolve(boat.copy(y = 3.0, vy = -4.0), BoatInput.RELEASED)!!
        assertEquals(0.0, fall.y)
        assertTrue(fall.webbed)
        val slowed = field.resolve(moving.copy(webbed = true), BoatInput.RELEASED)!!
        assertEquals(Point2(1.5, 1.5), slowed.position)
        assertEquals(Point2.ZERO, slowed.velocity)
        assertFalse(slowed.webbed)
    }

    @Test fun addingAndRemovingWebInvalidatesOldRouteAndAllActualMovesAvoidIt() {
        for (wx in listOf(-1, 0, 1)) {
            val old = road()
            val original = old.slice(0.0)
            val pilot = LocalPilot()
            pilot.next(boat, original, IcerSettings.DEFAULT, 48, 0) { old }
            val line = pilot.route!!
            val field = road(wx, previous = old)
            val map = field.slice(0.0, original)
            assertNotSame(old, field)
            assertNotSame(map, original)
            assertSame(field, road(wx, previous = field))
            val cleared = road(previous = field)
            assertNotSame(field, cleared)
            assertTrue(cleared.slice(.0, map).clear(start, Point2(.5, 24.0)))
            var state = boat
            for (t in 1..100) {
                val measured = field.measure(state)
                val keys = pilot.next(measured, map, IcerSettings.DEFAULT, 48, t.toLong()) { field }
                val path = pilot.route!!
                assertNotSame(line, path)
                assertTrue(path.points.zipWithNext().all { (a,b) -> map.clear(a,b) })
                assertTrue(pilot.controller.trajectory.zipWithNext().all { (a,b) -> map.clear(a,b) })
                state = field.resolve(measured, keys)!!
                assertFalse(state.webbed, "wx=$wx tick=$t state=$state")
                if (state.position.z > 20) break
            }
            assertTrue(state.position.z > 20, "wx=$wx $state")
        }
    }

    @Test fun aBoatAlreadySnaggedAtTheRimCanDriveOutAndResume() {
        for (wx in listOf(-1, 1)) {
            val field = road(wx, 0, 0)
            val map = field.slice(0.0)
            val pilot = LocalPilot()
            var s = boat.copy(webbed = true)
            for (t in 0..180) {
                val measured = field.measure(s)
                val input = pilot.next(measured, map, IcerSettings.DEFAULT, 48, t.toLong()) { field }
                s = field.resolve(measured, input)!!
                if (s.position.z > 5) break
            }
            assertFalse(s.webbed)
            assertTrue(s.position.z > 5, "wx=$wx $s")
        }
    }

    @Test fun avoidAWebAfterAcceleratingAcrossMultipleSnapshotWindows() {
        for (lane in listOf(0, -1, 1)) {
            val pilot = LocalPilot()
            var state = boat
            val log = StringBuilder("web x=$lane\n")
            var anchor = Int.MIN_VALUE
            lateinit var field: IceVolume
            lateinit var map: IceTerrain
            for (tick in 0..210) {
                val z0 = floor(state.position.z).toInt() and -8
                if (z0 != anchor) {
                    anchor = z0
                    field = IceVolume.Builder(-78..82, -4..4, z0 - 75..z0 + 82).apply {
                        for (z in max(-8, z0 - 75)..min(165, z0 + 82)) for (x in -48..15) {
                            val onIce = if (z <= 15) x == 0 else x in -2..2 || z in 24..39 && x <= -2
                            if (onIce || x in -15..15) block(x, -1, z, onIce,
                                if (!onIce) .6f else if (z < 16) .989f else .98f)
                            if (x == -3 && z in 17..22) block(x, 0, z)
                            if (x == lane && z == 84) web(x, 0, z)
                        }
                    }.build()
                    map = field.slice(0.0)
                }
                val at = field.measure(state)
                val keys = pilot.next(at, map, IcerSettings.DEFAULT, 72, tick.toLong(), inspect = false) { field }
                val c = pilot.controller
                val path = pilot.route
                val next = field.resolve(at, keys)!!
                if (state.position.z > 35 && (tick % 2 == 0 || next.webbed))
                    log.appendLine("t=$tick at=${state.position} v=${state.velocity} yaw=${Math.toDegrees(state.yaw)} keys=$keys ${c.status} " +
                        "guide=${path?.points?.minByOrNull { abs(it.z-84) }} end=${path?.points?.last()} s=${c.progress} " +
                        "plan=${c.trajectory.size} to=${c.trajectory.lastOrNull()}")
                state = next
                assertFalse(next.webbed, log::toString)
                assertTrue(map.avoidsBank(at.position, state.position), log::toString)
                if (state.position.z >= 94.0) break
            }
            assertTrue(state.position.z >= 94.0, log::toString)
        }
    }
}

package adreno.turneler.navigation

import kotlin.math.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

class IcerNarrowObstacleTest {
    // Bank behind the lip, exposed ice over a lower level and small non-cube collision shapes.
    private fun ride(rot: Int, yaw: Double, first: Int, cake: Boolean, dirtBeside: Boolean = false) {
        val dir = listOf(Point2(.0, 1.0), Point2(1.0, .0), Point2(.0, -1.0), Point2(-1.0, .0))[rot]
        val base = Point2(3.5, -4.5)
        fun at(x: Double, z: Double) = base + dir.normal() * x + dir * z
        val field = IceVolume.Builder(-54..54, -8..4, -54..54).apply {
            for (z in -5..42) for (x in -1..1) {
                val p = at(x.toDouble(), z.toDouble())
                val bx = floor(p.x).toInt()
                val bz = floor(p.z).toInt()
                if (z < 0 || dirtBeside && x != 0) block(bx, -1, bz)
                else if (x == 0) block(bx, -1, bz, true, .989f)
                if (z in 0..39 && x != 0) block(bx, -5, bz, true, .98f)
            }
            fun placed(z: Int, rx: Double, rz: Double, h: Double) {
                val a = at(-rx, z - rz)
                val b = at(rx, z + rz)
                obstacle(HullBox(IceObstacle(min(a.x,b.x), min(a.z,b.z), max(a.x,b.x), max(a.z,b.z)), .0, h))
            }
            placed(first, .1875, .125, .375)
            placed(first + 2, .0625, .0625, 1.0)
            placed(first + 5, .0625, .0625, 1.0)
            if (cake) placed(first + 7, .4375, .4375, .5)
        }.build()
        val map = field.slice(.0)
        val pilot = LocalPilot()
        var s = BoatState(at(0.0, -.15), Point2.ZERO, atan2(-dir.x, dir.z) + yaw, .0)
        val log = StringBuilder("rot=$rot yaw=$yaw first=$first cake=$cake\n")
        for (tick in 0L..220L) {
            val m = field.measure(s)
            val key = pilot.next(m, map, IcerSettings.DEFAULT, 36, tick, false) { field }
            val route = pilot.route
            val next = field.resolve(m, key)!!
            val end = route?.points?.lastOrNull()
            if (tick % 5 == 0L || next.y < 0.0)
                log.appendLine("t=$tick p=${s.position} v=${s.velocity} yaw=${Math.toDegrees(s.yaw)} key=$key end=$end ${pilot.controller.status}")
            if (dirtBeside) {
                assertTrue(route == null || route.points.all { (it - base).dot(dir) < first }, log::toString)
                assertTrue(map.avoidsBank(s.position, next.position), log::toString)
                if (tick >= 35) return
            } else if (tick == 0L)
                assertTrue(end != null && (end - base).dot(dir) > first + 10, log::toString)
            assertTrue(next.y == .0 && map.supportedSweep(s.position, next.position), log::toString)
            if ((next.position - base).dot(dir) > first + 13) return
            s = next
        }
        fail<Unit>(log.toString())
    }

    @Test fun candlesAndBarsInSingleLane() {
        for (rot in 0..3) ride(rot, .0, 3, false)
    }

    @Test fun fullCakeOnlyOneSixteenthOfIceLeft() {
        for (rot in 0..3) ride(rot, .0, 3, true)
    }

    @Test fun skewedOrSidewaysLaunch() {
        for (yaw in listOf(-.35, .35, -PI/2, PI/2)) ride(0, yaw, 2, true)
    }

    @Test fun flushDirtIsNeverAnEscapeLane() = ride(0, .0, 3, true, true)
}

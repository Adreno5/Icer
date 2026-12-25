package adreno.turneler.navigation

import kotlin.math.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** The measured position is still supported even when its floor coordinate is air. */
class IcerRimTest {
    private fun runAcross(offset: Int, sign: Int, rotate: Boolean, z0: Double, wall: Boolean, wallStart: Int = 3) {
        val dir = if (rotate) Point2(1.0, 0.0) else Point2(0.0, 1.0)
        val right = dir.normal() * sign.toDouble()
        fun p(x: Double, z: Double) = Point2(.5, .5) + right * x + dir * (z - .5)
        val field = IceVolume.Builder(-36..36, -5..4, -36..36).apply {
            fun tile(x: Int, z: Int, h: Int = -1) {
                val q = p(x.toDouble(), z + .5)
                block(floor(q.x).toInt(), h, floor(q.z).toInt(), h < 0)
            }
            for (z in -10..0) tile(0, z)
            for (z in 2..5) tile(offset, z)
            for (z in 7..9) tile(offset + 1, z)
            for (z in 11..26) tile(offset, z)
            if (wall) {
                tile(offset - 1, wallStart, 0)
                tile(offset - 1, wallStart, 1)
                tile(offset + 2, 8, 0)
            }
        }.build()
        val map = field.slice(.0)
        val pilot = LocalPilot()
        var s = BoatState(p(.0, z0), Point2.ZERO, atan2(-dir.x, dir.z), .0)
        val label = "offset=$offset sign=$sign rotate=$rotate z0=$z0 wall=$wall pillar=$wallStart"
        assertTrue(map.touchesIce(s.position))
        assertTrue(map.clear(s.position, s.position))
        if (z0 >= 1) assertEquals(Support.CENTRE_OUT, Support.at(map, s.position))
        val log = StringBuilder(label)
        for (t in 0..160) {
            val measured = field.measure(s)
            val key = pilot.next(measured, map, IcerSettings.DEFAULT, 32, t.toLong(), inspect = false) { field }
            val r = pilot.route
            val next = field.resolve(measured, key)!!
            if (t == 0 || t % 8 == 0 || r == null)
                log.appendLine(" t=$t s=${s.position} yaw=${s.yaw} v=${s.velocity} key=$key end=${r?.points?.last()} ${pilot.controller.status}")
            if (t == 0) assertTrue(r != null && (r.points.last() - s.position).dot(dir) > 12, log::toString)
            assertTrue(next.y == 0.0 && map.supportedSweep(s.position, next.position), log::toString)
            if ((next.position - p(.0, .5)).dot(dir) > 15) return
            s = next
        }
        fail<Unit>(log.toString())
    }

    @Test fun startOnASeamWithNoIceUnderCentre() {
        for (sign in listOf(-1, 1)) for (rotate in listOf(false, true))
            runAcross(1, sign, rotate, 1.49, false)
    }

    @Test fun aPillarLeavesLessThanHalfABlockAtTheFirstLanding() {
        for (sign in listOf(-1, 1)) for (rotate in listOf(false, true))
            runAcross(1, sign, rotate, 1.21, true)
    }

    @Test fun shiftedCornerToCornerFromRest() {
        for (sign in listOf(-1, 1)) for (rotate in listOf(false, true))
            runAcross(2, sign, rotate, 1.44, true)
    }

    @Test fun crossingFromAnOrdinaryApproachDoesNotWaitForAStall() {
        for (sign in listOf(-1, 1)) runAcross(1, sign, false, -4.5, true)
    }
}

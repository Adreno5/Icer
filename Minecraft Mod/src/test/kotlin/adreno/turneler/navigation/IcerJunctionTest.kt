package adreno.turneler.navigation

import kotlin.math.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class IcerJunctionTest {
    private val start = Point2(0.5, 0.5)
    private val moving = BoatState(start, Point2(0.0, 1.52), 0.0, 0.0)
    private val paths = IcerPathGenerator()

    /** Give the side branch more room than the through lane and vary all world axes. */
    @Test fun throughLaneWinsOverWiderTurnsEvenWithAnOldTurnOrSidewaysBow() {
        for (flip in listOf(-1, 1)) for (rotate in listOf(false, true)) for (width in listOf(0, 2, 5)) {
            val along = if (rotate) Point2(1.0, 0.0) else Point2(0.0, 1.0)
            val side = along.normal() * flip.toDouble()
            val map = IceTerrain.grid(-90..90, -90..90) { x, z ->
                val d = Point2(x.toDouble(), z.toDouble())
                abs(d.dot(side)) <= width || d.dot(along) in 12.0..26.0 && d.dot(side) >= 0
            }
            val old = IcerRoute(listOf(start, start + along * 19.0, start + along * 19.0 + side * 46.0), map)
            for (prior in listOf(null, old)) {
                val boat = moving.copy(velocity = along * moving.speed, yaw = atan2(-side.x, side.z))
                val r = paths.generate(boat, map, prior, 64.0)!!
                assertTrue((r.points.last() - start).dot(along) > 60.0, "width=$width end=${r.points.last()}")
                assertTrue(r.points.all { abs((it - start).dot(side)) < 0.3 })
            }
        }
    }

    @Test fun aClosedThroughLaneReopensTheForkBeforeTheRetainedHalfwayPoint() {
        for (side in listOf(-1, 1)) {
            val prior = IceTerrain.grid(-90..90, -90..90) { x, _ -> abs(x) <= 1 }
            val old = paths.generate(moving, prior, null, 64.0)!!
            val map = IceTerrain.grid(-90..90, -90..90) { x, z ->
                abs(x) <= 1 && z < 39 || x * side > 0 && z in 12..16
            }
            for (line in listOf(null, old)) {
                val r = paths.generate(moving, map, line, 64.0)!!
                assertTrue((r.points.last().x - start.x) * side > 40.0, "end=${r.points.last()}")
                assertTrue(r.points.all { it.z <= 17.0 })
            }
        }
    }

    @Test fun forwardContinuationCanBendOrNarrowAfterTheFork() {
        for (side in listOf(-1, 1)) {
            val map = IceTerrain.grid(-90..90, -90..90) { x, z ->
                val offset = (max(0, z - 20) / 3) * -side
                abs(x - offset) <= (if (z > 20) 1 else 3) || x * side > 0 && z in 9..20
            }
            val r = paths.generate(moving, map, null, 56.0)!!
            assertTrue(r.points.last().z > 46, "end=${r.points.last()}")
            assertTrue(r.points.all { it.x * side < 4 })
        }
    }

    @Test fun repeatedExtensionsOnCurvedRoadsDoNotFoldBackAtTheJoin() {
        for (sign in listOf(-1.0, 1.0)) {
            fun lane(z: Double) = sign * (8.0 * sin(z / 18.0) + z * .24)
            val map = IceTerrain.grid(-90..90, -24..184) { x, z ->
                abs(x - lane(z.toDouble())) <= (if (z % 50 in 12..32) 9.0 else 3.0)
            }
            var prior: IcerRoute? = null
            var prev = start
            var hint = 0.0
            for (frame in 0..40) {
                val z = frame * 2.61 + .42
                val p = Point2(.5 + lane(z), z)
                val dir = Point2(lane(z + .5) - lane(z - .5), 1.0).unit()
                val boat = moving.copy(position = p, velocity = dir * 1.52, yaw = frame * .17)
                val progress = prior?.project(p, hint, (p - prev).length())?.s ?: 0.0
                val r = paths.generate(boat, map, prior, 72.0, previousS = progress)!!
                for (i in 1 until r.points.size) {
                    val a = r.points[i-1]
                    val b = r.points[i]
                    assertTrue(b.z >= a.z - 1e-6, "frame=$frame i=$i folded $a -> $b")
                }
                assertTrue(r.length > 45, "frame=$frame length=${r.length}")
                prior = r
                prev = p
                hint = r.project(p, 0.0, boat.speed).s
            }
        }
    }

    @Test fun stillValidButLoopedPreviousPrefixIsReplacedBeforeSteering() {
        val map = IceTerrain.grid(-72..72,-72..72) { x,z ->
            abs(x) <= 5 && z < 32 || z >= 27 && abs(x-6) <= 5
        }
        val loop = IcerRoute(listOf(start, Point2(.5, 9.5), Point2(3.5, 12.5), Point2(.5, 15.5),
            Point2(-2.5, 12.5), Point2(.5, 9.5), Point2(.5, 29.5), Point2(5.5, 29.5),
            Point2(5.5, 54.5)), map)
        val road = paths.generate(moving, map, loop, 64.0)!!
        assertTrue(road.points.zipWithNext().all { (a,b) -> b.z >= a.z - 1e-6 })
        assertTrue(road.points.last().z > 55.0)
    }

    @Test fun aCappedLaneDoesNotInventASpiralToGainLength() {
        for (width in listOf(2, 4, 8, 12)) for (speed in listOf(.0, 1.48)) {
            val map = IceTerrain.grid(-90..90, -90..90) { x,z -> abs(x) <= width && z <= 25 }
            var prior: IcerRoute? = null
            for (step in 0..22) {
                val boat = moving.copy(position = Point2(.37, step + .65), velocity = Point2(.02, speed))
                val r = paths.generate(boat, map, prior, 72.0, previousS = 1.0) ?: break
                val last = r.points.last()
                assertTrue(abs(last.x - boat.position.x) < 1.0 && last.z > 23.5,
                    "width=$width step=$step speed=$speed end=$last")
                assertTrue(r.points.zipWithNext().all { (a,b) -> b.z >= a.z - 1e-6 })
                prior = r
            }
        }
    }
}

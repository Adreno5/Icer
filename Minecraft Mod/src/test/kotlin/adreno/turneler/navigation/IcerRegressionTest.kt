package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.math.*

/** Combined three-block course exported from the lab. The automatic driver never sees the reference. */
class IcerRegressionTest {
    private val fixture = javaClass.getResource("/combined-3.txt")!!.readText().replace("\r\n", "\n")
    private val ice = HashSet<Pair<Int, Int>>()
    private val boxes = ArrayList<IceObstacle>()
    private val vertices = ArrayList<Point2>()
    private val dir = Path.of("build", "icer")
    private val csv = dir.resolve("combined.csv")

    init {
        var section = ""
        for (line in fixture.lines()) {
            if (line.startsWith('[')) section = line
            else if (line.isNotBlank() && !line.startsWith('#')) {
                val p = line.split(" ").map(String::toDouble)
                when (section) {
                    "[ice]" -> for (x in p.drop(1)) ice.add(x.toInt() to p[0].toInt())
                    "[obstacles]" -> boxes.add(IceObstacle(p[0], p[1], p[2], p[3]))
                    "[cubics]" -> {
                        val curve = CubicBezier(Point2(p[0], p[1]), Point2(p[2], p[3]),
                            Point2(p[4], p[5]), Point2(p[6], p[7]))
                        val n = ceil(((curve.p1 - curve.p0).length() + (curve.p2 - curve.p1).length() +
                            (curve.p3 - curve.p2).length()) * 2).toInt()
                        for (i in (if (vertices.isEmpty()) 0 else 1)..n) vertices.add(curve.point(i.toDouble() / n))
                    }
                }
            }
        }
    }

    private fun terrain(friction: Float, wall: Boolean, xs: IntRange = -80..190, zs: IntRange = -80..190): IceTerrain {
        val map = IceTerrain.Builder(xs, zs)
        for (x in xs) for (z in zs) {
            val onIce = (x to z) in ice
            map.floor(x, z, onIce, if (onIce) friction else 0.6f)
        }
        for (box in boxes) if (wall || box.minX < 108.0) map.obstacle(box)
        return map.build()
    }

    private fun sha(data: String) = java.util.HexFormat.of().formatHex(
        MessageDigest.getInstance("SHA-256").digest(data.toByteArray()))

    // Independent oracle includes entering and trailing edges and all intervening open intervals.
    private fun supported(a: Point2, b: Point2): Boolean {
        val cuts = sortedSetOf(0.0, 1.0)
        fun axis(start: Double, end: Double) {
            if (start == end) return
            for (h in listOf(-0.6875, 0.6875)) {
                for (k in ceil(min(start, end) + h).toInt()..floor(max(start, end) + h).toInt()) {
                    cuts.add(((k - h - start) / (end - start)).coerceIn(0.0, 1.0))
                }
            }
        }
        axis(a.x, b.x)
        axis(a.z, b.z)
        var last = 0.0
        for (cut in cuts) {
            for (t in listOf(cut, (last + cut) / 2)) {
                val p = a + (b - a) * t
                if ((floor(p.x - 0.6875).toInt() until ceil(p.x + 0.6875).toInt()).none { x ->
                    (floor(p.z - 0.6875).toInt() until ceil(p.z + 0.6875).toInt()).any { z -> (x to z) in ice }
                }) return false
            }
            last = cut
        }
        return true
    }

    private fun runCourse(material: String, automatic: Boolean, wall: Boolean): Boolean {
        val id = "$material-${if (automatic) "auto" else "drawn"}-${if (wall) "wall" else "open"}"
        val friction = if (material == "blue") 0.989f else 0.98f
        val map = terrain(friction, wall)
        var window = map
        var anchor: Pair<Int, Int>? = null
        val reference = IcerRoute(vertices, map, terminal = true)
        val drawn = IcerPathGenerator().buildRoad(vertices, map)!!
        val pilot = LocalPilot()
        val driver = pilot.controller
        val start = BoatState(vertices.first(), Point2.ZERO, 0.0, 0.0)
        var state = start
        var progress = 0.0
        var peak = 0.0
        var sum = 0.0
        var partial = 0
        var centre = 0
        var off = 0
        var arrived = false
        var far = false
        var returning = false
        val tape = arrayListOf<BoatInput>()
        val states = arrayListOf<BoatState>()
        val impacts = arrayListOf<String>()
        val timings = arrayListOf<Double>()
        val trace = StringBuilder("tick,x,z,vx,vz,yaw,omega,input,progress,error,support,status,routeX,routeZ\n")
        for (tick in 0L until 800L) {
            val measured = IcerPhysics.damp(state, map.friction(state.position))
            if (automatic) {
                val tile = (floor(state.position.x).toInt() and -8) to (floor(state.position.z).toInt() and -8)
                if (tile != anchor) {
                    anchor = tile
                    window = terrain(friction, wall, tile.first - 51..tile.first + 58, tile.second - 51..tile.second + 58)
                }
            }
            val before = System.nanoTime()
            val input = if (automatic) pilot.next(measured, window, IcerSettings.DEFAULT, 48, tick)
                else driver.next(measured, map, drawn, tick = tick)
            timings.add((System.nanoTime() - before) / 1e6)
            val previous = state
            state = IcerPhysics.resolve(measured, input, map)!!
            if (!supported(previous.position, state.position)) off++
            val contact = Support.at(map, state.position)
            if (contact == Support.PARTIAL) partial++
            if (contact == Support.CENTRE_OUT) centre++
            val p = state.position
            val query = reference.project(p, progress, (p - previous.position).length())
            progress = query.s
            val error = abs(query.tangent.cross(p - query.point))
            peak = max(peak, error)
            sum += error * error
            val incoming = IcerPhysics.moveAfterDamping(measured, input)
            if (state.velocity.x == 0.0 && incoming.velocity.x != 0.0)
                impacts.add("${tick + 1}/${Math.toDegrees(incoming.yaw)}/x/${incoming.velocity.x}")
            if (state.velocity.z == 0.0 && incoming.velocity.z != 0.0)
                impacts.add("${tick + 1}/${Math.toDegrees(incoming.yaw)}/z/${incoming.velocity.z}")
            tape.add(input)
            states.add(state)
            val end = pilot.route?.points?.last()
            trace.appendLine(listOf(tick + 1, p.x, p.z, state.velocity.x, state.velocity.z, state.yaw,
                state.angularVelocity, mask(input), progress, error, contact, driver.status, end?.x, end?.z).joinToString(","))
            if (p.z > 111 && p.x > 100) far = true
            if (p.x > 105 && p.z < 110) returning = true
            arrived = reference.finished(p, progress) && (p - vertices.last()).length() < 1.5 && far && returning
            if (off > 0 || arrived || (tick > 60 && state.speed < 0.001 && driver.trajectory.isEmpty())) break
        }
        Files.writeString(dir.resolve("$id.csv"), trace)
        var replay = start
        for ((i, input) in tape.withIndex()) {
            replay = IcerPhysics.resolve(IcerPhysics.damp(replay, map.friction(replay.position)), input, map)!!
            assertEquals(states[i], replay, "$id tick $i")
        }
        val n = tape.size
        val keys = tape.joinToString("") { mask(it).toString(16) }
        val wallLog = impacts.joinToString("|") { impact ->
            val i = impact.substringBefore('/').toInt()
            "$impact/${keys.drop(i).take(10)}"
        }
        timings.sort()
        val row = listOf(id, arrived, n, n / 20.0, progress / n, sqrt(sum / n), peak, partial, centre, off,
            driver.solves, timings.average(), timings[(n * 0.95).toInt()], wallLog, sha(keys), sha(states.joinToString()))
        Files.writeString(csv, row.joinToString(",") + "\n", java.nio.file.StandardOpenOption.APPEND)
        return arrived && off == 0 && centre == 0
    }

    private fun mask(key: BoatInput) = (if (key.forward) 1 else 0) + (if (key.left) 2 else 0) +
        (if (key.backward) 4 else 0) + (if (key.right) 8 else 0)

    @Test fun combinedTrackWithAndWithoutWall() {
        Files.createDirectories(dir)
        Files.writeString(dir.resolve("geometry.sha256"), sha(fixture))
        Files.writeString(csv, "case,finished,ticks,seconds,progressPerTick,rms,peak,partial,centreOff,fullyOff,solves,avgMs,p95Ms,impactTick/yaw/axis/speed/nextKeys,keysSha256,statesSha256\n")
        val failed = mutableListOf<String>()
        for (material in listOf("ice", "packed", "blue")) for (auto in listOf(true, false)) {
            for (wall in listOf(true, false)) {
                if (!runCourse(material, auto, wall)) failed.add("$material automatic=$auto wall=$wall")
            }
        }
        assertTrue(failed.isEmpty(), "$failed. See $csv for full metrics.")
    }
}

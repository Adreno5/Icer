package adreno.turneler.navigation

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import kotlin.math.*

/**
 * Closed-loop evaluation of the real local controller. Only the referee sees the goal.
 * The game has no finish marker. This intentionally measures route choice as well as driving.
 * A miss is retained in the CSV, even when the boat took another valid exit.
 */
object ParkourBenchmark {
    private fun JsonObject.d(k: String) = get(k).asDouble
    private fun JsonObject.i(k: String) = get(k).asInt
    private val shapes = mapOf(
        "candles" to listOf(5, 6, 11, 9, 6), "bars" to listOf(7, 7, 9, 9, 16),
        "cake" to listOf(1, 1, 15, 15, 8),
    )
    private fun terrain(data: JsonObject): IceVolume {
        require(data.i("version") == 4)
        val tiles = data.getAsJsonArray("blocks").map { it.asJsonObject }
        fun bounds(axis: String) = tiles.minOf { it.i(axis) } - 8..tiles.maxOf { it.i(axis) } + 8
        val xs = bounds("x")
        val ys = bounds("y")
        val zs = bounds("z")
        require(xs.count().toLong() * ys.count() * zs.count() <= 8_000_000)
        return IceVolume.Builder(xs, ys, zs).apply {
            for (b in tiles) {
                val x = b.i("x")
                val y = b.i("y")
                val z = b.i("z")
                when (val type = b.get("type").asString) {
                    "ice", "packed", "blue" -> block(x, y, z, true, if (type == "blue") .989f else .98f)
                    "web" -> web(x, y, z)
                    "ground", "block" -> {
                        require(!b.has("box") && !b.has("boxes") && !b.has("height"))
                        block(x, y, z)
                    }
                    else -> {
                        val s = requireNotNull(shapes[type]) { "Unknown generated obstacle $type" }
                        val shape = HullBox(IceObstacle(x + s[0] / 16.0, z + s[1] / 16.0,
                            x + s[2] / 16.0, z + s[3] / 16.0), y.toDouble(), y + s[4] / 16.0)
                        obstacle(shape)
                        contact(x, y, z, .6f, listOf(shape))
                    }
                }
            }
        }.build()
    }

    private fun evaluate(data: JsonObject, log: File): String {
        val map = terrain(data)
        val spawn = data.getAsJsonObject("spawn")
        val goal = data.getAsJsonObject("goal")
        val pilot = LocalPilot()
        var state = BoatState(Point2(spawn.d("x"), spawn.d("z")), Point2.ZERO,
            Math.toRadians(spawn.d("yaw")), .0, y = spawn.d("y"))
        val settings = IcerSettings.DEFAULT
        val trace = StringBuilder()
        var slice: IceTerrain? = null
        var lastY = Double.NaN
        var hint: ParkourRoute? = null
        var ticks = 0
        var remaining = Double.POSITIVE_INFINITY
        var bestTick = 0
        var bestPosition = state.position
        var travelSinceBest = 0.0
        var solveNanos = 0L
        var maxNanos = 0L
        var plans = 0
        fun result(outcome: String): String {
            log.writeText(trace.toString())
            // No improvement for 120 ticks can mean another branch, a local
            // loop or a real stop. Retain the original outcome and raw distances.
            val shift = (state.position - bestPosition).length()
            val activity = when {
                outcome != "stalled" -> ""
                !map.sample(state.position, state.y).supported -> "unsupported"
                travelSinceBest < 2 * HULL_HALF -> "stopped"
                shift < 2 * HULL_HALF -> "returned"
                else -> "moved"
            }
            return listOf(outcome, ticks, remaining, state.y, goal.d("y"), plans,
                solveNanos / 1e6, maxNanos / 1e6, travelSinceBest, shift, activity).joinToString(",")
        }
        while (ticks < 700) {
            val p = state.position
            val ground = map.sample(p, state.y)
            if (state.ejected || state.webbed || ground.dry) return result("unsafe")
            val dx = maxOf(goal.d("x0") - p.x, .0, p.x - goal.d("x1"))
            val dz = maxOf(goal.d("z0") - p.z, .0, p.z - goal.d("z1"))
            val dy = abs(goal.d("y") - state.y)
            val distance = hypot(hypot(dx, dz), dy)
            if (ground.supported && distance < remaining - 1e-3) {
                remaining = distance
                bestTick = ticks
                bestPosition = p
                travelSinceBest = 0.0
            }
            if (ground.ice && dy < 1e-7 && dx == .0 && dz == .0 && p.x < goal.d("x1") && p.z < goal.d("z1"))
                return result("pass")
            if (ticks - bestTick > 120) return result("stalled")
            val before = map.measure(state)
            if (lastY != before.y) {
                slice = map.slice(before.y, slice)
                lastY = before.y
            }
            val t = System.nanoTime()
            val input = pilot.next(before, requireNotNull(slice), settings, 48, ticks.toLong(), false) { map }
            val elapsed = System.nanoTime() - t
            solveNanos += elapsed
            maxNanos = max(maxNanos, elapsed)
            val c = pilot.controller
            if (hint !== c.parkour) {
                hint = c.parkour
                trace.appendLine(hint?.points?.joinToString { "(${it.p.x} ${it.y} ${it.p.z})" } ?: "flat")
            }
            if (c.trajectory.isNotEmpty()) plans++
            trace.appendLine("$ticks ${p.x} ${state.y} ${p.z} ${state.speed} ${Math.toDegrees(state.yaw)} " +
                "${c.padIndex} ${c.status} ${IcerMotion.actions.indexOf(input)} ${elapsed/1e6}")
            state = map.resolve(before, input) ?: return result("outside")
            travelSinceBest += (state.position - p).length()
            if (!map.avoidsBank(p, state.position, state.y)) return result("bank")
            ticks++
        }
        return result("timeout")
    }

    @JvmStatic fun main(args: Array<String>) {
        val maps = File(args[0]).listFiles { f -> f.extension == "json" }?.sortedBy { it.name }.orEmpty()
        require(maps.isNotEmpty()) { "Export maps first, no JSON in ${args[0]}" }
        val report = File(args[1]).absoluteFile
        val traces = File(report.parentFile, report.nameWithoutExtension).apply { mkdirs() }
        report.bufferedWriter().use { out ->
            out.appendLine("map,result,ticks,closest,finalY,goalY,plannedTicks,pilotMs,slowestMs," +
                "travelSinceBest,offsetSinceBest,stallActivity")
            for (file in maps) {
                val data = file.reader().use { JsonParser.parseReader(it).asJsonObject }
                val summary = evaluate(data, File(traces, file.nameWithoutExtension + ".log"))
                out.appendLine("${file.nameWithoutExtension},$summary")
                out.flush()
            }
        }
    }
}

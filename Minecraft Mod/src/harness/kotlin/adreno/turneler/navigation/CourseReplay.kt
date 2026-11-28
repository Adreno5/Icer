package adreno.turneler.navigation

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.math.*

/** Drives the live adapter on the original supplied cubics, without a worker making a replacement line.
 * A route veto is reported at its first tick (after applying the returned input), never as a finish. */
object CourseReplay {
    private val courses = Path.of("harness", "courses")
    val names: List<String> get() = Files.readAllLines(courses.resolve("names.txt"))
    private const val H = IcerRoute.HULL_HALF_WIDTH
    private data class Row(val z: Int, val x0: Int, val x1: Int, val retention: Float)

    private class Grid(rows: List<Row>) : NavigationEnvironment {
        val x0 = rows.minOf { it.x0 }; val x1 = rows.maxOf { it.x1 }
        val z0 = rows.minOf { it.z }; val z1 = rows.maxOf { it.z }
        private val stride = x1 - x0 + 1
        private val tiles = FloatArray((z1 - z0 + 1) * stride).also { table ->
            for (r in rows) for (x in r.x0..r.x1) table[(r.z-z0)*stride+x-x0] = r.retention
        }
        private fun tile(x: Int, z: Int) = if (x in x0..x1 && z in z0..z1) tiles[(z-z0)*stride+x-x0] else 0f
        override fun iceBlock(x: Int, z: Int) = tile(x, z) != 0f
        override fun ice(position: Point2): Boolean {
            for (x in floor(position.x-H).toInt() until ceil(position.x+H).toInt())
                for (z in floor(position.z-H).toInt() until ceil(position.z+H).toInt()) if (!iceBlock(x,z)) return false
            return true
        }
        fun mixedAt(p: Point2): Boolean {
            var blue = false; var ordinary = false
            for (x in floor(p.x-H).toInt() until ceil(p.x+H).toInt())
                for (z in floor(p.z-H).toInt() until ceil(p.z+H).toInt()) when (tile(x,z)) {
                    0.989f -> blue = true
                    0.98f -> ordinary = true
                }
            return blue && ordinary
        }
        override fun friction(position: Point2): Double {
            var sum = 0f; var count = 0
            for (x in floor(position.x-H).toInt() until ceil(position.x+H).toInt())
                for (z in floor(position.z-H).toInt() until ceil(position.z+H).toInt()) {
                    val f = tile(x,z); sum += if (f == 0f) 0.6f else f; count++
                }
            return (sum/count).toDouble()
        }
        override fun clear(from: Point2, to: Point2): Boolean {
            val d = to - from
            for (x in floor(min(from.x,to.x)-H).toInt() until ceil(max(from.x,to.x)+H).toInt())
                for (z in floor(min(from.z,to.z)-H).toInt() until ceil(max(from.z,to.z)+H).toInt()) {
                    if (!iceBlock(x,z) && sweptOverlap(from.x-H, from.z-H, from.x+H, from.z+H, d,
                            x.toDouble(), z.toDouble(), x+1.0, z+1.0)) return false
                }
            return true
        }
        // Independent continuous audit: contact is constant between consecutive AABB/grid crossings.
        fun audit(a: Point2, b: Point2): Boolean {
            val d = b-a; val events = sortedSetOf(0.0, 1.0)
            fun crossings(x: Double, dx: Double) {
                if (dx != 0.0) for (k in ceil(min(x,x+dx)).toInt()..floor(max(x,x+dx)).toInt()) {
                    val t = (k-x)/dx; if (t > 0 && t < 1) events.add(t)
                }
            }
            crossings(a.x-H,d.x); crossings(a.x+H,d.x); crossings(a.z-H,d.z); crossings(a.z+H,d.z)
            return ice(a) && ice(b) && events.zipWithNext().all { (u,v) -> ice(a + d * ((u+v)/2)) }
        }
    }

    data class Run(val name: String, val status: String, val ticks: Int, val s: Double, val length: Double,
        val firstUnsafeArc: Double?, val hullOff: Int, val centreOff: Int, val unsafeSweeps: Int,
        val maxError: Double, val rms: Double, val peakSpeed: Double, val firstJoinSpeed: Double?, val keyDigest: String, val checkedThrough: Double?, val mixedHullTicks: Int) {
        val finished get() = status == "finish"
        val safe get() = hullOff == 0 && centreOff == 0 && unsafeSweeps == 0
        fun csv() = listOf(name,status,ticks,s,length,firstUnsafeArc ?: "",hullOff,centreOff,unsafeSweeps,
            maxError,rms,peakSpeed,firstJoinSpeed ?: "",keyDigest,checkedThrough ?: "",mixedHullTicks).joinToString(",")
    }

    fun drive(name: String): Run {
        val injections = mutableMapOf<Int, BoatInput>(); val segments = mutableListOf<CubicBezier>(); val rows = mutableListOf<Row>(); var initial: BoatState? = null
        for (line in Files.readAllLines(courses.resolve("$name.track"))) {
            val c = line.split(' ')
            when(c[0]) {
                "#" -> Unit
                "start" -> initial = BoatState(Point2(c[1].toDouble(),c[2].toDouble()), Point2.ZERO, Math.toRadians(c[3].toDouble()), 0.0)
                "inject" -> { val mask = c[2].toInt(); injections[c[1].toInt()] = BoatInput(mask and 2 != 0, mask and 8 != 0, mask and 1 != 0, mask and 4 != 0) }
                "cubic" -> { val p = c.drop(1).map(String::toDouble).chunked(2).map { Point2(it[0],it[1]) }
                    segments += CubicBezier(p[0],p[1],p[2],p[3]) }
                "row" -> rows += Row(c[1].toInt(), c[2].toInt(), c[3].toInt(), when(c[4]) {
                    "blue" -> 0.989f; "ice", "packed" -> 0.98f; else -> error(line)
                })
                else -> error(line)
            }
        }
        var boat = requireNotNull(initial); val env = Grid(rows); val pilot = IcerController()
        val route = IcerRoute.profiled(BezierPath(segments), boat.position, env, IcerSettings.DEFAULT[IcerParameter.WIDTH_LIMIT], true)
        val end = route.path.end; val tangent = route.tangent(route.length); val join = BezierPath(segments.first()).length
        var firstUnsafe: Double? = null; var prev = route.point(0.0)
        for (i in 1..ceil(route.length / 0.25).toInt()) {
            val s = min(route.length, i * 0.25); val p = route.point(s)
            if (!env.audit(prev,p)) { firstUnsafe=s; break }; prev=p
        }
        val tape = MessageDigest.getInstance("SHA-256")
        var foot = route.project(boat.position); var travelled = 0.0; var joinSpeed: Double? = null
        var mixed=0; var hullOff=0; var centreOff=0; var badSweep=0; var peak=0.0; var maxError=0.0; var squared=0.0
        fun result(reason: String,tick: Int) = Run(name,reason,tick,foot.s,route.length,firstUnsafe,hullOff,centreOff,badSweep,
            maxError,sqrt(squared/tick),peak,joinSpeed,HexFormat.of().formatHex(tape.digest()),pilot.checkedThroughS,mixed)
        val budget = min(6000, max(250, ceil(route.length/0.2).toInt()*8))
        for (tick in 1..budget) {
            val before = boat.position; if (env.mixedAt(before)) mixed++
            val measured = IcerPhysics.damp(boat, env.friction(before))
            val auto = pilot.next(measured,env,route)
            val keys = injections[tick] ?: auto
            val mask = (if (keys.forward) 1 else 0) + (if (keys.left) 2 else 0) + (if (keys.backward) 4 else 0) + (if (keys.right) 8 else 0)
            tape.update(mask.toByte())
            boat = IcerPhysics.moveAfterDamping(measured,keys)
            val move = (boat.position-before).length(); travelled += move; peak=max(peak,move)
            if (!env.ice(boat.position)) hullOff++; if (!env.iceBlock(floor(boat.position.x).toInt(),floor(boat.position.z).toInt())) centreOff++
            if (!env.audit(before,boat.position)) badSweep++
            // Do not grant a finish just because another branch is geometrically near the endpoint.
            foot = route.trackProjection(boat.position,foot.s,move)
            if (joinSpeed == null && foot.s >= join) joinSpeed=move
            val lateral = (boat.position-foot.point).dot(foot.tangent.normal()); maxError=max(maxError,abs(lateral)); squared+=lateral*lateral
            if (pilot.decision == null) return result(pilot.status,tick)
            if (hullOff+centreOff+badSweep > 0) return result("unsafe movement",tick)
            val tail = boat.position-end
            if (foot.s >= route.length-0.01 && tail.dot(tangent)>=0.0 && tail.length() <= max(2.0,3*move) && travelled >= 0.85*route.length)
                return result("finish",tick)
        }
        return result("timeout",budget)
    }

    // This oracle is generated independently from the release Web plant on the same material cells.
    // Map names only select fixtures here. Production code never receives an expected outcome.
    data class WebRun(val ticks: Int, val max: Double, val rms: Double, val peak: Double, val entry: Double?,
        val hullOff: Int, val keyDigest: String, val firstUnsafeArc: Double?)
    fun expectations(): Map<String,WebRun> = Files.readAllLines(Path.of("src/test/resources/web-courses.csv")).drop(2).associate { row ->
        val c = row.split(',')
        c[0] to WebRun(c[1].toInt(),c[2].toDouble(),c[3].toDouble(),c[4].toDouble(),c[5].toDoubleOrNull(),
            c[6].toInt(),c[7],c[8].toDoubleOrNull())
    }

    fun verify(run: Run, ref: WebRun) {
        check(run.safe) { "actual hull/sweep failed: $run" }
        check(run.firstUnsafeArc == ref.firstUnsafeArc) { "independent first unsafe centre-line interval differs: $run vs $ref" }
        if (ref.firstUnsafeArc != null) {
            // The first unsafe chord ends at firstUnsafeArc and is at most 0.25 blocks long.
            check(!run.finished && run.status == "route ahead blocked" && run.s < ref.firstUnsafeArc &&
                run.checkedThrough != null && run.checkedThrough >= ref.firstUnsafeArc - 0.25) { "unexplained or late veto: $run" }
        } else {
            check(run.finished && run.ticks == ref.ticks && run.keyDigest == ref.keyDigest) { "finish or key tape differs: $run vs $ref" }
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        val runs = names.map { drive(it).also { r -> System.out.println(r.csv()) } }
        val header="case,status,ticks,arc,length,first_unsafe_arc,hull_off,centre_off,unsafe_sweeps,max_lateral_error,rms_lateral_error,peak_speed,first_join_speed,key_digest,checked_through,mixed_hull_ticks"
        Files.createDirectories(Path.of("build")); Files.writeString(Path.of("build/icer-courses.csv"),header+"\n"+runs.joinToString("\n") { it.csv() }+"\n")
        val web = expectations()
        check(runs.map { it.name }.toSet() == web.keys && runs.size == 35)
        runs.forEach { verify(it, web.getValue(it.name)) }
        System.out.println("${runs.count { it.finished }}/${runs.size} physical finishes, ${runs.count { !it.finished }} verified route vetoes; no unsafe hull sweeps")
    }
}

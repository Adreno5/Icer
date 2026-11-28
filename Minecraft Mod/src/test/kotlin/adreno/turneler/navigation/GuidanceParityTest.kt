package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import kotlin.math.*

/** JS public-API goldens. Independent of Node, sibling checkout or a running game at test time. */
class GuidanceParityTest {
    private val inf = Double.POSITIVE_INFINITY
    private fun at(shape: String, s: Double): IcerGuidance.ArcPoint {
        val segments = when (shape) {
            "line" -> listOf(inf to 0.0)
            "left" -> listOf(inf to -1.0 / 18)
            "right", "mixed" -> listOf(inf to 1.0 / 18)
            "switch" -> listOf(20.0 to 0.0, 12.0 to 0.1, 12.0 to -0.125, inf to 0.0)
            "hairpin" -> listOf(8.0 to 0.0, 2 * PI to 0.5, inf to 0.0)
            else -> error(shape)
        }
        var p = Point2.ZERO; var angle = 0.0; var left = s
        for ((length, q) in segments) {
            val ds = min(length, left); val end = angle + ds * q
            val t = Point2(sin(end), cos(end))
            p += if (q == 0.0) t * ds else Point2((cos(angle)-cos(end))/q, (sin(end)-sin(angle))/q)
            if (left <= length) return IcerGuidance.ArcPoint(p, t, -q)
            left -= length; angle = end
        }
        error("outside fixture $s")
    }

    @TestFactory fun frozenWebCases(): List<DynamicTest> {
        val rows = javaClass.getResourceAsStream("/guidance-parity.csv")!!.bufferedReader().use { it.readLines() }
        val header = rows[1].split(',')
        assertTrue(rows.first().matches(Regex("# JS SHA256 [0-9a-f]{64}")))
        assertEquals(16, rows.size - 2)
        return rows.drop(2).map { row ->
            val c = header.zip(row.split(',')).toMap()
            DynamicTest.dynamicTest(c.getValue("case")) { compare(c) }
        }
    }

    private fun compare(c: Map<String, String>) {
        val shape = c.getValue("shape"); val terrain = c.getValue("terrain"); val h = IcerRoute.HULL_HALF_WIDTH
        fun n(key: String) = c.getValue(key).toDouble()
        fun records(key: String) = c.getValue(key).split(';').map { it.split(':').map(String::toDouble) }
        fun friction(p: Point2): Double {
            var sum = 0f; var count = 0
            for (x in floor(p.x-h).toInt() until ceil(p.x+h).toInt()) for (z in floor(p.z-h).toInt() until ceil(p.z+h).toInt()) {
                sum += if (shape == "mixed" && z < 17) 0.98f else 0.989f; count++
            }
            return (sum / count).toDouble()
        }
        fun chord(a: Point2, b: Point2) = when (terrain) {
            "west" -> min(a.x,b.x) - h >= -0.765625
            "east" -> max(a.x,b.x) + h <= 0.765625
            "wall" -> max(a.z,b.z) + h <= 1.3125
            "open" -> true
            else -> error(terrain)
        }
        val profile = IcerGuidance.build(100.0, { at(shape, it) }) { friction(at(shape, it).position) }
        for ((index, k, f, limit) in records("limits")) {
            val i = index.toInt(); assertEquals(k, profile.k[i], 1e-14); assertEquals(f, profile.f[i])
            assertEquals(limit, profile.limit[i], 1e-12, "squared speed knot $i")
        }
        val rooms = mutableMapOf<Int, IcerGuidance.Room>()
        for ((index, radius, offset) in records("rooms")) {
            val room = IcerGuidance.roomAt(profile, index * profile.spacing, rooms, ::chord)
            assertEquals(radius, room.radius, 1e-14); assertEquals(offset, room.offset, 1e-14)
        }
        val s = n("s"); val p = at(shape, s)
        val state = BoatState(Point2(n("x"),n("z")), Point2(n("vx"),n("vz")), Math.toRadians(n("yaw")), Math.toRadians(n("omega")))
        val foot = IcerProjection(p.position, p.tangent, p.curvature, s, (p.position-state.position).length())
        val reference = IcerGuidance.reference(profile, state, foot, friction(state.position), ::chord)
        assertEquals(n("referenceS"), reference.end, 1e-10)
        assertEquals(n("previewS"), IcerGuidance.previewS(s, reference.end) { chord(state.position, profile.at(it).position) }, 1e-10)
        var mask = 0
        val d = IcerGuidance.decide(state, reference) { keys ->
            val safe = chord(state.position, IcerPhysics.moveAfterDamping(state, keys).position)
            if (safe) mask = mask or (1 shl BoatInput.guidanceActions.indexOf(keys))
            safe
        }!!
        assertEquals(n("safeMask").toInt(), mask); assertEquals(n("n").toInt(), d.horizon)
        assertEquals(n("bank").toInt(), d.bank)
        assertEquals(BoatInput.steer(n("turn").toInt(), n("W") == 1.0, n("S") == 1.0), d.keys)
        assertEquals(n("a0"), d.firstImpulse); assertEquals(n("a1"), d.frontImpulse, 1e-10)
        assertEquals(n("a2"), d.backImpulse, 1e-10); assertEquals(n("cost"), d.loss, 1e-8)
        assertEquals(n("firstYaw"), d.firstYaw, 1e-10); assertEquals(n("targetYaw"), d.targetYaw, 1e-10)
        assertEquals(n("rate"), d.referenceRate, 1e-10)
    }
}

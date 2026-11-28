package adreno.turneler.navigation

import java.math.BigDecimal
import kotlin.math.*

/** Every sweep is of the entire axis-aligned boat, not a ray from its centre. */
internal object RouteSafety {
    private fun finite(p: Point2) = p.x.isFinite() && p.z.isFinite()

    fun chord(from: Point2, to: Point2, env: NavigationEnvironment): Boolean {
        if (!finite(from) || !finite(to) || !env.ice(from) || !env.ice(to) || !env.clear(from, to)) return false
        if (from == to) return true
        // Live clear() already checks the continuous swept footprint against both tiles and solid
        // shapes. Also certify floor contact for adapters where clear() supplies only obstacles:
        // the set of floor blocks is constant between consecutive hull-edge/grid-plane events.
        val d = to - from
        val cuts = ArrayList<Double>()
        fun gridEvents(a: Double, b: Double) {
            if (a == b) return
            for (offset in listOf(-IcerRoute.HULL_HALF_WIDTH, IcerRoute.HULL_HALF_WIDTH)) {
                val lo = min(a, b) + offset; val hi = max(a, b) + offset
                for (plane in (floor(lo).toLong() + 1)..(ceil(hi).toLong() - 1)) {
                    val t = ((plane - offset) - a) / (b - a)
                    if (t > 0.0 && t < 1.0) cuts += t
                }
            }
        }
        gridEvents(from.x, to.x); gridEvents(from.z, to.z)
        cuts.sort()
        var lower = 0.0
        for (i in 0..cuts.size) {
            val upper = cuts.getOrElse(i) { 1.0 }
            if (upper == lower) continue
            val mid = lower + (upper - lower) / 2.0
            // If even a representative double does not exist, touching and positive overlap
            // cannot be distinguished from the point predicate. Do not certify that interval.
            if (mid <= lower || mid >= upper || !env.ice(from + d * mid)) return false
            lower = upper
        }
        return true
    }

    private fun CubicBezier.split(t: Double): Pair<CubicBezier, CubicBezier> {
        fun mix(a: Point2, b: Point2) = a + (b - a) * t
        val a = mix(p0, p1); val b = mix(p1, p2); val c = mix(p2, p3)
        val ab = mix(a, b); val bc = mix(b, c); val mid = mix(ab, bc)
        return CubicBezier(p0, a, ab, mid) to CubicBezier(mid, bc, c, p3)
    }

    fun arc(route: IcerRoute, start: Double, end: Double, env: NavigationEnvironment): Boolean {
        if (!start.isFinite() || !end.isFinite() || !route.length.isFinite()) return false
        val lo = min(start, end).coerceIn(0.0, route.length)
        val hi = max(start, end).coerceIn(0.0, route.length)
        if (lo == hi) return chord(route.point(lo), route.point(lo), env)
        val (first, u) = route.segmentParameter(lo)
        val (last, v) = route.segmentParameter(hi)
        for (i in first..last) {
            val a = if (i == first) u else 0.0
            val b = if (i == last) v else 1.0
            if (a == b) continue
            var piece = route.path.segments[i]
            if (i > first && route.path.segments[i - 1].p3 != piece.p0) return false
            if (b < 1.0) piece = piece.split(b).first
            if (a > 0.0) piece = piece.split(a / b).second
            if (!curve(piece, env)) return false
        }
        return true
    }

    /** Collinear controls inside the endpoints have exactly the chord's geometric image, even
     * with nonuniform parameter speed. Resolve an apparently zero determinant in exact binary
     * coordinate arithmetic; never flatten an almost-straight excursion on an epsilon. */
    private fun onSegment(p: Point2, a: Point2, b: Point2): Boolean {
        if (p.x !in min(a.x,b.x)..max(a.x,b.x) || p.z !in min(a.z,b.z)..max(a.z,b.z)) return false
        if (a.x == b.x || a.z == b.z || p == a || p == b) return true
        val ab = b - a; val ap = p - a
        if (ab.cross(ap) != 0.0) return false
        fun exact(v: Double) = BigDecimal(v)
        return ((exact(b.x) - exact(a.x)) * (exact(p.z) - exact(a.z))).compareTo(
            (exact(b.z) - exact(a.z)) * (exact(p.x) - exact(a.x))) == 0
    }

    /** Cover, don't just sample. A cubic lies in its control box. If the box's short side is at
     * most one hull width, sweeps of its two long edges overlap and cover that entire box plus
     * the footprint. Failed covers are subdivided; an unresolvable cover is never accepted. */
    fun curve(curve: CubicBezier, env: NavigationEnvironment): Boolean {
        if (!finite(curve.p0) || !finite(curve.p1) || !finite(curve.p2) || !finite(curve.p3)) return false
        val pending = ArrayDeque<CubicBezier>()
        pending.addLast(curve)
        while (pending.isNotEmpty()) {
            val c = pending.removeLast()
            val x0 = minOf(c.p0.x, c.p1.x, c.p2.x, c.p3.x); val x1 = maxOf(c.p0.x, c.p1.x, c.p2.x, c.p3.x)
            val z0 = minOf(c.p0.z, c.p1.z, c.p2.z, c.p3.z); val z1 = maxOf(c.p0.z, c.p1.z, c.p2.z, c.p3.z)
            val dx = x1 - x0; val dz = z1 - z0
            if (onSegment(c.p1, c.p0, c.p3) && onSegment(c.p2, c.p0, c.p3)) {
                if (chord(c.p0, c.p3, env)) continue
            } else if (dx <= dz && Math.nextUp(dx) <= IcerRoute.HULL_WIDTH) {
                if (chord(Point2(x0,z0), Point2(x0,z1), env) && chord(Point2(x1,z0), Point2(x1,z1), env)) continue
            } else if (dz <= dx && Math.nextUp(dz) <= IcerRoute.HULL_WIDTH) {
                if (chord(Point2(x0,z0), Point2(x1,z0), env) && chord(Point2(x0,z1), Point2(x1,z1), env)) continue
            }
            val magnitude = maxOf(IcerRoute.HULL_WIDTH, abs(x0), abs(x1), abs(z0), abs(z1))
            if (max(dx,dz) <= Math.ulp(magnitude)) return false
            val (left, right) = c.split(0.5)
            if (left == c || right == c || !chord(left.p3, left.p3, env)) return false
            pending.addLast(right); pending.addLast(left)
        }
        return true
    }
}

/** Open-slab intersection. Merely touching an edge does not put a hull over that tile/obstacle. */
fun sweptOverlap(minX: Double, minZ: Double, maxX: Double, maxZ: Double, delta: Point2,
    x0: Double, z0: Double, x1: Double, z1: Double): Boolean {
    var enter = 0.0; var exit = 1.0
    fun axis(lo: Double, hi: Double, d: Double, a: Double, b: Double): Boolean {
        if (d == 0.0) return lo < b && hi > a
        val t0 = (a - hi) / d; val t1 = (b - lo) / d
        enter = max(enter, min(t0, t1)); exit = min(exit, max(t0, t1))
        return enter < exit
    }
    return axis(minX, maxX, delta.x, x0, x1) && axis(minZ, maxZ, delta.z, z0, z1)
}

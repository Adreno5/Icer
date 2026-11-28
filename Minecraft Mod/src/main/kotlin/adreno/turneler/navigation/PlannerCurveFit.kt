package adreno.turneler.navigation

import kotlin.math.*

/** Fit the simplest spans supported by the measured corridor. No smoothing/steering parameters. */
internal object PlannerCurveFit {
    /** Hermite derivatives converted to cubic controls. A frozen incoming handle is never scaled. */
    private fun interpolate(points: List<Point2>, scale: Double, fixed: Point2? = null): List<CubicBezier> {
        val handles = points.indices.map { i ->
            val derivative = when (i) {
                0 -> points[1] - points[0]
                points.lastIndex -> points[i] - points[i - 1]
                else -> (points[i + 1] - points[i - 1]) * 0.5
            }
            derivative * (scale / 3.0)
        }
        return (0 until points.lastIndex).map { i ->
            CubicBezier(points[i], points[i] + (if (i == 0 && fixed != null) fixed else handles[i]),
                points[i + 1] - handles[i + 1], points[i + 1])
        }
    }

    /** Search in handle displacement down to the spatial resolution, not a palette of gains.
     * A non-convex obstacle can make the feasible scales disconnected: only return a tested fit. */
    fun validated(points: List<Point2>, world: NavigationEnvironment, fixed: Point2? = null): List<CubicBezier>? {
        val natural = interpolate(points, 1.0, fixed)
        fun safe(curves: List<CubicBezier>) = curves.all { RouteSafety.curve(it, world) }
        if (safe(natural)) return natural
        val arm = natural.maxOf { max((it.p1 - it.p0).length(), (it.p2 - it.p3).length()) }
        val precision = points.maxOf(PlannerSections::resolution)
        var rejected = 1.0
        while (rejected > 0.0) {
            val scale = if (rejected * arm <= precision) 0.0 else rejected / 2.0
            var candidate = interpolate(points, scale, fixed)
            if (safe(candidate)) {
                var lo = scale
                var hi = rejected
                while ((hi - lo) * arm > precision) {
                    val mid = (hi + lo) / 2.0
                    val trial = interpolate(points, mid, fixed)
                    if (safe(trial)) { lo = mid; candidate = trial } else hi = mid
                }
                return candidate
            }
            rejected = scale
        }
        return null
    }

    fun fit(stations: List<PlannerStation>, world: NavigationEnvironment): BezierPath? {
        if (stations.size < 2) return null
        val distances = DoubleArray(stations.size)
        for (i in 1..stations.lastIndex) distances[i] = distances[i - 1] + (stations[i].point - stations[i - 1].point).length()
        val knots = mutableListOf(0, stations.lastIndex)
        fun worstDeviation(segment: Int, curve: CubicBezier): Pair<Int, Double> {
            val left = knots[segment]; val right = knots[segment + 1]
            var worst = -1
            var ratio = -1.0
            for (i in left + 1 until right) {
                val t = (distances[i] - distances[left]) / (distances[right] - distances[left])
                val error = (curve.point(t) - stations[i].point).length()
                val relative = error / max(stations[i].room, PlannerSections.resolution(stations[i].point))
                if (relative > ratio) { ratio = relative; worst = i }
            }
            return worst to ratio
        }
        while (true) {
            val anchors = knots.map { stations[it].point }
            val curves = interpolate(anchors, 1.0)
            val splits = ArrayList<Int>()
            var shorten = false
            for ((j, curve) in curves.withIndex()) {
                val (worst, ratio) = worstDeviation(j, curve)
                if (ratio > 1.0 || !RouteSafety.curve(curve, world)) {
                    if (worst >= 0) splits += worst else shorten = true
                }
            }
            if (splits.isEmpty()) {
                if (!shorten) return BezierPath(curves)
                val scaled = validated(anchors, world)
                // Shortening a neighbour's handle can also change a previously good long span.
                // Split it rather than accepting an out-of-corridor fit or losing a safe raw trace.
                for (j in curves.indices) {
                    val (worst, ratio) = worstDeviation(j, scaled?.get(j) ?: curves[j])
                    if (worst >= 0 && (scaled == null || ratio > 1.0)) splits += worst
                }
                if (splits.isEmpty()) return scaled?.let(::BezierPath)
            }
            knots.addAll(splits)
            knots.sort()
        }
    }

    /** Split the final cubic by arc length; geometry before the split does not change. */
    fun prefix(path: BezierPath, length: Double): BezierPath {
        if (path.length <= length) return path
        var left = length
        val result = ArrayList<CubicBezier>()
        for (curve in path.segments) {
            val arc = BezierPath(curve)
            if (left >= arc.length) { result += curve; left -= arc.length } else {
                if (left > 0.0) {
                    val t = arc.parameterAt(left)
                    val rev = CubicBezier(curve.p3, curve.p2, curve.p1, curve.p0).suffix(1.0 - t)
                    result += CubicBezier(rev.p3, rev.p2, rev.p1, rev.p0)
                }
                break
            }
        }
        return BezierPath(result)
    }
}

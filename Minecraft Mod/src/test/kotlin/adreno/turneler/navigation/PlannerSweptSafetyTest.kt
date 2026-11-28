package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.*

class PlannerSweptSafetyTest {
    private val h = IcerRoute.HULL_HALF_WIDTH
    private fun world(ice: (Point2) -> Boolean = { true }, sweep: (Point2, Point2) -> Boolean = { _, _ -> true }) =
        object : NavigationEnvironment {
            override fun iceBlock(x: Int, z: Int) = x != 0 || z != 0
            override fun ice(position: Point2) = ice(position)
            override fun clear(from: Point2, to: Point2) = sweep(from, to)
            override fun friction(position: Point2) = 0.98
        }

    @Test fun positiveOverlapWithADryTileBetweenAllOldChordSamplesIsRejected() {
        // The square hull clips the top-left corner of [0,1]² for 0.00001 blocks of X travel.
        val env = world(ice = { p -> !(p.x + h > 0 && p.x - h < 1 && p.z + h > 0 && p.z - h < 1) })
        fun crosses(inset: Double): Boolean {
            val a = Point2(-h - 1.03, 1 + h - 1.03 - inset)
            return RouteSafety.chord(a, a + Point2(2.0, 2.0), env)
        }
        assertFalse(crosses(0.00001)); assertTrue(crosses(-0.00001))
    }

    // A quadratic encoded exactly as a cubic in X=t, Z=peak-(t-u)². Its extremum is not on a regular lattice.
    private fun arch(peak: Double): CubicBezier {
        val u = 0.37123
        val a = peak - u*u; val b = peak - (1-u)*(1-u)
        return CubicBezier(Point2(0.0, a), Point2(1.0/3, a + 2*u/3),
            Point2(2.0/3, b + 2*(1-u)/3), Point2(1.0, b))
    }
    private val ceiling = world(sweep = { a,b -> max(a.z, b.z) + h <= 0.0 })

    @Test fun aCurveCanHitWhatEveryChordOfTheOldTessellationMissed() {
        val hit = arch(-h + 1e-7); val miss = arch(-h - 1e-7)
        assertTrue(RouteSafety.chord(hit.p0, hit.p3, ceiling))
        assertFalse(RouteSafety.curve(hit, ceiling), "positive hull penetration at the unsampled maximum")
        assertTrue(RouteSafety.curve(miss, ceiling), "unsafe control polygon alone does not make the curve unsafe")
    }

    @Test fun arcClipsTheOriginalCubicsAndChecksOnlyTheRequestedPartInEitherDirection() {
        val c = arch(-h + 1e-7)
        val a = c.p0 - Point2(2.0, 0.0)
        val d = (c.p0 - a) * (1.0/3)
        val route = IcerRoute(BezierPath(listOf(CubicBezier(a, a+d, c.p0-d, c.p0), c)), a,
            doubleArrayOf(2.0), doubleArrayOf(0.98))
        assertTrue(RouteSafety.arc(route, 0.0, 2.15, ceiling))
        assertTrue(RouteSafety.arc(route, 2.15, 0.0, ceiling))
        assertFalse(RouteSafety.arc(route, 1.99, route.length, ceiling))
        assertFalse(RouteSafety.arc(route, route.length, 1.99, ceiling))
        assertTrue(RouteSafety.arc(route, route.length - 0.1, route.length, ceiling))
    }

    @Test fun aLongStraightCubicNeedsOneContinuousObstacleSweepNotAChainOfShortSweeps() {
        var sweeps = 0
        val env = world(sweep = { _,_ -> sweeps++; true })
        val c = CubicBezier(Point2(-40.0,-40.0), Point2(-28.0,-28.0), Point2(17.0,17.0), Point2(50.0,50.0))
        assertTrue(RouteSafety.curve(c, env))
        assertEquals(1, sweeps)
    }
}

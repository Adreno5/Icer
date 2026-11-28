package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class RouteProfileTest {
    @Test fun shortHandlesKeepTheirActualCurvatureAndRepeatedEndpointsUseTheOneSidedTangent() {
        val a = CubicBezier(Point2(0.0, -3.0), Point2(0.0, -2.0), Point2(0.0, -0.1), Point2.ZERO)
        val b = CubicBezier(Point2.ZERO, Point2(0.1, 0.0), Point2(1.0, 0.0), Point2(3.0, 0.0))
        val corner = IcerRoute(BezierPath(listOf(a,b)), a.p0, doubleArrayOf(3.0), doubleArrayOf(0.98))
        // Both arms are straight. A discontinuous tangent is not an invented band of curvature.
        assertEquals(0.0, corner.curvature(2.5), 1e-12); assertEquals(0.0, corner.curvature(3.5), 1e-12)
        val p = Point2(3.0, 0.0)
        val repeated = IcerRoute(BezierPath(CubicBezier(Point2.ZERO, Point2.ZERO, p, p)), Point2.ZERO,
            doubleArrayOf(3.0), doubleArrayOf(0.98))
        for (s in listOf(0.0,repeated.length)) {
            assertEquals(Point2(1.0,0.0),repeated.tangent(s)); assertEquals(0.0,repeated.curvature(s))
        }
    }

    @Test fun sweptWallAndFractionalEndpointDetermineMeasuredWidthNotTheIceAcrossTheWall() {
        val env = object : NavigationEnvironment {
            override fun iceBlock(x: Int, z: Int) = true
            override fun ice(position: Point2) = true
            override fun clear(from: Point2, to: Point2) = listOf(from, to).all {
                it.x >= -8.0 && it.x <= if (it.z >= 7.2) 0.5 else 2.0
            }
            override fun friction(position: Point2) = if (position.z >= 7.2) 0.989 else 0.98
        }
        val length = 7.25; val end = Point2(0.0, length)
        val route = IcerRoute.profiled(BezierPath(CubicBezier(Point2.ZERO, end * (1.0/3), end * (2.0/3), end)),
            Point2.ZERO, env, 8.0, true)
        assertEquals(IcerRoute.HULL_HALF_WIDTH + 2.0, route.halfWidth(2.0), 0.02)
        assertEquals(IcerRoute.HULL_HALF_WIDTH + 0.5, route.halfWidth(length), 0.02)
        assertEquals(0.989, route.friction(length), 1e-12)
        assertEquals(0.989, route.guidance.f.last(), 1e-12)
    }
}

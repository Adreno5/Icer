package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.*

class PlannerTerrainTest {
    private val h = IcerRoute.HULL_HALF_WIDTH
    private val start = BoatState(Point2.ZERO, Point2(0.0, 0.6), PI / 2, 0.0)
    private data class Box(val x0: Double, val z0: Double, val x1: Double, val z1: Double)

    /** Actual unit floor tiles, plus separate solid shapes above the ice. */
    private fun terrain(block: (Int, Int) -> Boolean = { _, _ -> true }, walls: List<Box> = emptyList()) =
        object : NavigationEnvironment {
            override fun iceBlock(x: Int, z: Int) = block(x, z)
            override fun ice(position: Point2) =
                (floor(position.x - h).toInt() until ceil(position.x + h).toInt()).all { x ->
                    (floor(position.z - h).toInt() until ceil(position.z + h).toInt()).all { z -> block(x, z) }
                }
            override fun clear(from: Point2, to: Point2): Boolean {
                fun hits(b: Box) = sweptOverlap(from.x - h, from.z - h, from.x + h, from.z + h,
                    to - from, b.x0, b.z0, b.x1, b.z1)
                for (x in floor(min(from.x, to.x) - h).toInt() until ceil(max(from.x, to.x) + h).toInt()) {
                    for (z in floor(min(from.z, to.z) - h).toInt() until ceil(max(from.z, to.z) + h).toInt()) {
                        if (!block(x, z) && hits(Box(x.toDouble(), z.toDouble(), x + 1.0, z + 1.0))) return false
                    }
                }
                return walls.none(::hits)
            }
            override fun friction(position: Point2) = 0.989
        }

    private fun line(from: Point2, to: Point2, env: NavigationEnvironment): IcerRoute {
        val d = (to - from) * (1.0 / 3.0)
        return IcerRoute.profiled(BezierPath(CubicBezier(from, from + d, to - d, to)), from, env, 8.0, true)
    }

    @Test fun requestedDistanceIsTheFittedHorizonIncludingFractionalLastStation() {
        val env = terrain()
        for (horizon in listOf(7.25, 85.5)) {
            val route = IcerPathGenerator().generate(start, env, horizon = horizon)!!
            assertTrue(route.reachesHorizon)
            assertEquals(horizon, route.length, 1e-6)
            assertEquals(0.0, route.path.end.x, 1e-8)
            assertEquals(horizon, route.path.end.z, 1e-6)
        }
        for (invalid in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY))
            assertNull(IcerPathGenerator().generate(start, env, horizon = invalid))
    }

    @Test fun aWallOverContinuousIceIsABankForTheWholeHull() {
        // Reachable hull centres: [1 + h, 9 - h]. Ice continues on the far side of the wall.
        val env = terrain({ x, _ -> x in -6..8 }, listOf(Box(0.0, -100.0, 1.0, 100.0)))
        val state = start.copy(position = Point2(2.0, 0.0))
        val route = IcerPathGenerator().generate(state, env, horizon = 32.0)
        assertNotNull(route, "the lane on the current side of the wall is open")
        assertTrue(route!!.reachesHorizon)
        assertTrue(env.clear(state.position, route.path.start))
        assertTrue(route.path.points.all { abs(it.x - 5.0) < 0.04 }, "expected the measured lane centre, not the ice centre")
        assertTrue(route.path.points.zipWithNext().all { (a,b) -> env.clear(a,b) })
    }

    @Test fun anOpposingIncumbentDoesNotReverseMeasuredTravel() {
        val env = terrain()
        val old = line(Point2(0.0, 8.0), Point2(0.0, -30.0), env)
        val route = IcerPathGenerator().generate(start, env, old, 12.0)!!
        assertTrue(route.path.end.z > 11.9, "old route pulled the scan backwards: ${route.path.end}")
    }

    @Test fun legacyShapeAndScoreKeysCannotSteerTheGenerator() {
        val env = terrain({ x,z -> x in (if (z < 12) -1..6 else 1..8) })
        val state = start.copy(position = Point2(0.0, 0.0))
        val keys = listOf("turn_range", "start_search", "section_search", "centre_shift", "guide_distance",
            "incumbent_distance", "margin_weight", "turn_weight", "shift_weight", "incumbent_weight",
            "smooth_passes", "anchor_stride", "smooth_room", "smooth_min", "smooth_max", "handle_scale")
        fun solve(value: Double) = IcerPathGenerator().generate(state, env, horizon = 36.0,
            settings = IcerSettings(keys.associateWith { value }))!!.path.segments
        assertEquals(solve(-100.0), solve(100.0))
    }

    @Test fun nearbyParallelLanesCannotAverageAcrossARealDividerEvenIfTheMeanIsSafe() {
        val env = terrain(walls = listOf(Box(-0.25, -10.0, 0.0, 40.0)))
        // The profiles were captured before the divider appeared, so neither cached width can reject it.
        val previousTerrain = terrain()
        val fresh = line(Point2(3.0, 0.0), Point2(3.0, 20.0), previousTerrain)
        val old = line(Point2(-1.0, 0.0), Point2(-1.0, 20.0), previousTerrain)
        assertTrue(env.clear(Point2(1.0, 0.0), Point2(1.0, 20.0)), "arithmetic mean itself is unobstructed")
        assertSame(fresh, IcerRouteAverager.average(fresh, 1, listOf(IcerRouteSample(0, old)), env))
    }

    @Test fun historyUsesMeasuredCorridorsRatherThanAFixedFourBlockGate() {
        val env = terrain()
        val fresh = line(Point2(3.0, 0.0), Point2(3.0, 20.0), env)
        val old = line(Point2(-3.0, 0.0), Point2(-3.0, 20.0), env)
        val mean = IcerRouteAverager.average(fresh, 1, listOf(IcerRouteSample(0, old)), env)
        assertEquals(0.0, mean.point(10.0).x, 1e-9)
    }

    @Test fun aDeadEndPublishesTheUsableFractionOfItsLastStation() {
        val env = terrain({ x,z -> x in -1..0 && z in -12..7 })
        val route = IcerPathGenerator().generate(start, env, horizon = 25.0)!!
        assertFalse(route.reachesHorizon)
        assertEquals(8.0 - h, route.path.end.z, 0.03, "last reachable hull centre, not a whole scan stride short")
        assertTrue(route.path.points.zipWithNext().all { (a,b) -> env.clear(a,b) })
    }

    @Test fun aSideExitBeforeADeadEndIsFoundOnEitherBank() {
        for (mirror in listOf(false, true)) {
            val env = terrain({ x,z ->
                val bx = if (mirror) -1 - x else x
                (bx in -2..1 && z in -6..16) || (bx in 0..45 && z in 7..11)
            })
            val route = IcerPathGenerator().generate(start, env, horizon = 35.0)!!
            assertTrue(route.reachesHorizon, "truncated instead of following the exit: ${route.path.end}")
            assertTrue((if (mirror) -route.path.end.x else route.path.end.x) > 19.0)
            assertEquals(35.0, route.length, 0.016)
            assertTrue(route.path.points.zipWithNext().all { (a,b) -> env.clear(a,b) })
        }
    }

    @Test fun aClosedStraightLaneIsNotExtendedBehindTheBoatToFillTheBudget() {
        val env = terrain({ x,z -> x in -3..2 && z in -50..10 })
        val route = IcerPathGenerator().generate(start, env, horizon = 30.0)!!
        assertFalse(route.reachesHorizon, "the only continuing ice is behind us: ${route.path.end}")
        assertEquals(11.0 - h, route.path.end.z, 0.03)
        assertTrue(route.path.points.all { abs(it.x) < 0.05 }, "a terminal bank is not a junction")
    }

    @Test fun clampedEndpointProjectionsDoNotInventHistoricalOverlap() {
        val env = terrain()
        val ended = line(Point2(0.0, 0.0), Point2(0.0, 5.0), env)
        val beyond = line(Point2(2.0, 6.0), Point2(2.0, 20.0), env)
        assertSame(beyond, IcerRouteAverager.average(beyond, 1, listOf(IcerRouteSample(0, ended)), env),
            "the old endpoint is behind every new station")

        val later = line(Point2(0.0, 3.0), Point2(0.0, 13.0), env)
        val fresh = line(Point2(2.0, 0.0), Point2(2.0, 16.0), env)
        val mean = IcerRouteAverager.average(fresh, 1, listOf(IcerRouteSample(0, later)), env)
        assertEquals(fresh.path.start, mean.path.start, "the old route had not begun here")
        val knots = mean.path.segments.map { it.p0 } + mean.path.end
        assertTrue(knots.any { abs(it.x - 1.0) < 1e-8 && abs(it.z - 4.0) < 1e-8 }, "overlap should still vote")
        assertEquals(fresh.path.end, mean.path.end)
    }

    @Test fun identicalHullGeometryDoesNotSelectADifferentPathByIceMaterial() {
        val blue = terrain({ x,z -> x in (if (z < 12) -1..6 else 1..8) })
        val packed = object : NavigationEnvironment by blue { override fun friction(position: Point2) = 0.98 }
        val a = IcerPathGenerator().generate(start, blue, horizon = 27.5)!!
        val b = IcerPathGenerator().generate(start, packed, horizon = 27.5)!!
        assertEquals(a.path.segments, b.path.segments)
        assertEquals(0.989, a.friction(11.0), 1e-12)
        assertEquals(0.98, b.friction(11.0), 1e-12)
    }

    @Test fun anObliqueSliceFindsABlockSupportedIntervalBetweenAllRegularProbes() {
        val env = terrain({ x,z -> x <= 2 && z <= 2 })
        val cap = 3.0 - h
        val dir = Point2(1.0, 1.0).unit()
        val origin = Point2(cap + 0.025, cap - 0.075)
        val from = origin - dir * 3.0
        // x <= cap and z <= cap leaves normal offset [0.025*sqrt(2), 0.075*sqrt(2)].
        // The whole interval is strictly between 0 and 1/8, but it is real, connected ice.
        val exits = PlannerSections(env, 8.0).exits(from, dir, 3.0)
        assertTrue(exits.any { env.clear(from, it.point) && (it.point - origin).dot(dir.normal()) in 0.035..0.107 },
            "lost the interval between the two hull/block contacts: $exits")
    }

    @Test fun edgeMeasurementResolvesARealOneTickDisplacementWithoutOverstatingClearance() {
        val edge = 0.509
        val env = terrain(walls = listOf(Box(edge + h, -5.0, 5.0, 5.0)))
        val measured = PlannerSections(env, 8.0).reach(Point2.ZERO, Point2(1.0, 0.0), 8.0)
        assertTrue(measured in (edge - IcerPhysics.BARE_TURN)..edge, "actual=$edge measured=$measured")
    }

    @Test fun subBlockSolidsCanLeaveAnOpeningBetweenOrdinaryBlockContactEvents() {
        // The floor is all ice. The usable hull-centre slot in the forward face is x=[0.04,0.08].
        val env = terrain(walls = listOf(Box(-20.0, 3.6, 0.04 - h, 8.0), Box(0.08 + h, 3.6, 20.0, 8.0)))
        val exits = PlannerSections(env, 8.0).exits(Point2.ZERO, Point2(0.0, 1.0), 3.0)
        assertTrue(exits.any { it.point.x in 0.04..0.08 && env.clear(Point2.ZERO, it.point) }, "exits=$exits")
    }
}

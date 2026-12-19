package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class IceVolumeTest {
    private val free = BoatInput.RELEASED
    private fun world() = IceVolume.Builder(-10..10, -8..8, -10..20)
    private fun start(y: Double, z: Double = 0.5, speed: Double = 0.0, vy: Double = 0.0) =
        BoatState(Point2(0.5, z), Point2(0.0, speed), 0.0, 0.0, y = y, vy = vy)

    @Test fun firstTickLeavesLedgeAtOriginalHeightThenFallsWithAirDrag() {
        val map = world().apply {
            block(0, 2, 0, true, 0.989f)
            for (z in 2..10) block(0, 1, z, true)
        }.build()
        val initial = start(3.0, 1.5, 0.42)
        val first = map.resolve(map.measure(initial), free)!!
        assertEquals(3.0, first.y)
        assertEquals(0.0, first.vy)
        assertEquals(0.42 * 0.989f, first.velocity.z)
        assertTrue(map.sample(first.position, first.y).air)
        var state = first
        for (t in 1..6) {
            state = map.resolve(map.measure(state), free)!!
            assertEquals(3.0 - 0.02 * t * (t + 1), state.y, 1e-12)
            assertEquals(-0.04 * t, state.vy, 1e-12)
        }
        val landed = map.resolve(map.measure(state), free)!!
        assertEquals(2.0, landed.y)
        assertEquals(0.0, landed.vy)
        assertTrue(map.sample(landed.position, landed.y).ice)
        assertEquals(0.98f.toDouble(), map.sample(landed.position, landed.y).friction, 1e-6)
    }

    @Test fun passBelowBridgeAndLandOnFirstActualSurfaceWithoutSnappingUp() {
        val map = world().apply {
            block(0, -1, 0, true)
            block(0, 1, 0, true, 0.989f)
            block(0, 0, 3, true)
        }.build()
        val p = start(0.0)
        assertTrue(map.clear(p.position, p.position, p.y))
        assertEquals(0.98f.toDouble(), map.sample(p.position, 0.0).friction)
        assertEquals(0.989f.toDouble(), map.sample(p.position, 2.0).friction)
        assertEquals(2.0, map.resolve(start(5.0, vy = -7.0), free)!!.y)
        val hit = map.resolve(start(0.0, speed = 4.0, vy = -0.04), free)!!
        assertEquals(0.0, hit.y)
        assertEquals(3.0 - HULL_HALF, hit.position.z)
        assertEquals(0.0, hit.speed)
        val head = map.resolve(start(0.0, vy = 1.0), free)!!
        assertEquals(1.0 - map.hullHeight, head.y)
        assertEquals(0.0, head.vy)
        assertFalse(map.sample(Point2(1.0 + HULL_HALF, 0.5), 2.0).ice)
    }

    @Test fun heightScopedShapesDryFloorFrictionAndUnknownAreIndependent() {
        val shape = HullBox(IceObstacle(0.0, 2.4, 1.0, 2.6), 0.0, 0.125)
        val map = world().apply {
            block(0, -1, 0, true)
            block(1, -1, 0)
            obstacle(shape)
            contact(0, 0, 2, 0.6f, listOf(shape, shape))
            unknown(0, 7)
        }.build()
        assertTrue(map.sample(Point2(2.0, 0.5), 0.0).dry)
        val mix = map.sample(Point2(1.0, 0.5), 0.0)
        assertTrue(mix.ice)
        assertEquals(((0.98f + 0.6f) / 2).toDouble(), mix.friction)
        assertEquals(2.4 - HULL_HALF, map.resolve(start(0.0, speed = 5.0), free)!!.position.z)
        assertEquals(5.5, map.resolve(start(0.125, speed = 5.0), free)!!.position.z)
        assertNull(map.resolve(start(1.0, speed = 7.0), free))
        assertNull(map.resolve(start(-7.0, vy = -2.0), free))
    }

    @Test fun measuredHookDoesNotApplyGravityTwiceAndUsesNewBowInAir() {
        val map = world().build()
        val state = start(3.0, speed = 0.7, vy = -0.2).copy(angularVelocity = Math.toRadians(4.0))
        val measured = map.measure(state)
        for (input in IcerMotion.actions) {
            val step = map.resolve(measured, input)!!
            assertEquals(2.76, step.y, 1e-12)
            assertEquals(-0.24, step.vy, 1e-12)
            assertEquals(IcerPhysics.step(state, input, 0.9f.toDouble()).velocity, step.velocity)
        }
    }
}

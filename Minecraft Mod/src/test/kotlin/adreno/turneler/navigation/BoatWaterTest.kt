package adreno.turneler.navigation

import adreno.turneler.navigation.BoatMedium.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BoatWaterTest {
    private val start = BoatState(Point2(0.5, 0.5), Point2(0.0, 0.2), 0.0, 0.0, y = 0.5)
    private val idle = BoatInput.RELEASED
    private fun pool(cell: WaterCell = WaterCell()) =
        IceVolume.Builder(-4..4, -8..10, -6..16).apply { water(0, 0, 0, cell) }.build()

    @Test fun normalWaterDamagesNeitherYawNorMomentumOnSplashThenAppliesBuoyancy() {
        val field = pool()
        val fall = start.copy(medium = IN_AIR, vy = -0.42, lastYd = -0.42, angularVelocity = 0.2)
        val hit = field.measure(fall)
        assertEquals(IN_WATER, hit.medium)
        assertEquals(1.0 - 0.5625 + 0.101, hit.y, 1e-12)
        assertEquals(0.0, hit.vy)
        assertEquals(fall.velocity, hit.velocity)
        assertEquals(fall.angularVelocity, hit.angularVelocity)
        val afloat = field.measure(field.resolve(hit, idle)!!)
        assertEquals(0.9f * 0.2, afloat.velocity.z, 1e-12)
        val expected = (-0.04 + ((8f/9f - hit.y) / 0.5625) * 0.04 / 0.65) * 0.75
        assertEquals(expected, afloat.vy, 1e-12)
        assertFalse(field.sample(hit.position, hit.y).dry)
    }

    @Test fun sourceFlowAndUnderwaterTimeoutUseDifferentBranches() {
        val water = pool()
        val under = start.copy(y = 0.1, underwaterTicks = 59)
        val s = water.measure(under)
        assertEquals(UNDER_WATER, s.medium)
        assertEquals(0.45f * 0.2, s.velocity.z)
        assertEquals((-0.04 + 0.01f * (0.04 / 0.65)) * 0.75, s.vy, 1e-12)
        assertTrue(s.ejected)
        assertEquals(0, water.measure(start.copy(underwaterTicks = 59)).underwaterTicks)
        val current = pool(WaterCell(source = false, flow = Point2(0.5, 0.0)))
        val f = current.measure(under.copy(underwaterTicks = 0))
        assertEquals(UNDER_FLOWING_WATER, f.medium)
        assertEquals(-0.0007, f.vy)
        assertEquals(0.014 * 0.9f, f.velocity.x, 1e-12)
        assertFalse(f.ejected)
    }

    @Test fun surfaceBubblesNeedSixtyConsecutiveContactsAndLeavingCancels() {
        for (sign in listOf(-1, 1)) {
            val field = pool(WaterCell(bubble = sign))
            var s = start.copy(velocity = Point2.ZERO)
            repeat(59) {
                s = field.resolve(field.measure(s), idle)!!
                assertEquals(59 - it, s.bubbleTime)
                assertTrue(kotlin.math.abs(s.vy) < 0.1)
                assertFalse(s.ejected)
            }
            val before = field.measure(s)
            val away = field.resolve(before.copy(velocity = Point2(0.0, 2.0)), idle)!!
            assertEquals(0, away.bubbleTime)
            assertFalse(away.ejected)
            val fired = field.resolve(before, idle)!!
            assertEquals(0, fired.bubbleTime)
            assertEquals(if (sign > 0) 0.6 else before.vy - 0.7, fired.vy, 1e-12)
            assertEquals(sign < 0, fired.ejected)
        }
    }

    @Test fun submergedBubblesActDuringTheTwoBlockEffectPassesAndRespectCaps() {
        for (sign in listOf(-1, 1)) {
            val field = pool(WaterCell(bubble = sign, height = 1f, openTop = false))
            val s = start.copy(y = 0.15, velocity = Point2.ZERO)
            val next = field.resolve(s, idle)!!
            assertEquals(0, next.bubbleTime)
            assertEquals(if (sign < 0) -0.06 else 0.12, next.vy, 1e-12)
            val limit = field.resolve(s.copy(vy = if (sign > 0) 0.65 else -0.29), idle)!!
            assertEquals(if (sign < 0) -0.3 else 0.7, limit.vy)
        }
    }
}

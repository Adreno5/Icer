package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.sin

class VanillaActionTest {
    /** Independent transcription of AbstractBoat and Mth, including separate float multiply/add sites. */
    @Test fun allKeyCombinationsMatchTheVanillaActionAtBothObservationBoundaries() {
        fun table(index: Long) = sin((index and 65535L) / 10430.378350470453).toFloat()
        for (f in listOf(0.98f, 0.989f)) for (y in listOf(-135.125f, 0f, 73.625f)) for (bits in 0..15) {
            val keys = BoatInput(bits and 1 != 0, bits and 2 != 0, bits and 4 != 0, bits and 8 != 0)
            val pos = Point2(-21.5, 48.0); val velocity = Point2(-1.1, 0.73)
            val state = BoatState(pos, velocity, Math.toRadians(y.toDouble()), Math.toRadians(-3.125))
            val measured = IcerPhysics.damp(state, f.toDouble())
            assertEquals(velocity * f.toDouble(), measured.velocity)
            var rate = -3.125f * f
            assertEquals(Math.toRadians(rate.toDouble()), measured.angularVelocity)
            if (keys.left) rate -= 1f
            if (keys.right) rate += 1f
            val yaw = y + rate; val rad = yaw * (Math.PI / 180).toFloat()
            var thrust = if (keys.left != keys.right && !keys.forward && !keys.backward) 0.005f else 0f
            if (keys.forward) thrust += 0.04f
            if (keys.backward) thrust -= 0.005f
            val ax = table((-rad * 10430.378350470453).toLong()) * thrust
            val az = table((rad * 10430.378350470453 + 16384.0).toLong()) * thrust
            val acc = Point2(ax.toDouble(), az.toDouble()); val v = velocity * f.toDouble() + acc
            val expected = BoatState(pos + v, v, Math.toRadians(yaw.toDouble()), Math.toRadians(rate.toDouble()), acc)
            assertEquals(expected, IcerPhysics.moveAfterDamping(measured, keys), "yaw=$y F=$f bits=$bits")
            assertEquals(expected, IcerPhysics.step(state, keys, f.toDouble()))
        }
    }
}

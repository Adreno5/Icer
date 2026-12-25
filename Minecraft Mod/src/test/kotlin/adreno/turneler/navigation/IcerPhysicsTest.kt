package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.sin

class IcerPhysicsTest {
    @Test fun propulsionMatchesVanillaFloatAnglesProductsAndIndependentSineCosineIndices() {
        val table = FloatArray(65536) { sin(it * (2.0 * PI / 65536)).toFloat() }
        for (degrees in listOf(-1_000_000f, -719.37f, -92.21f, -35.73f, 1.13f, 35.73f, 719.37f, 1_000_000f)) {
            for (bits in 0..15) {
                val input = BoatInput(bits and 1 != 0, bits and 2 != 0, bits and 4 != 0, bits and 8 != 0)
                val state = BoatState(Point2(1.0, 2.0), Point2(0.3, 1.4), Math.toRadians(degrees.toDouble()),
                    Math.toRadians(2.73f.toDouble()))
                var omega = 2.73f
                if (input.left) omega--
                if (input.right) omega++
                val yaw = degrees + omega
                var thrust = 0f
                if (input.left != input.right && !input.forward && !input.backward) thrust += 0.005f
                if (input.forward) thrust += 0.04f
                if (input.backward) thrust -= 0.005f
                val negativeAngle = -yaw * (PI / 180).toFloat()
                val positiveAngle = yaw * (PI / 180).toFloat()
                val sx = table[((negativeAngle.toDouble() * 10430.378350470453).toLong() and 65535).toInt()]
                val cz = table[((positiveAngle.toDouble() * 10430.378350470453 + 16384).toLong() and 65535).toInt()]
                val impulse = Point2((sx * thrust).toDouble(), (cz * thrust).toDouble())
                val actual = IcerPhysics.moveAfterDamping(state, input)
                assertEquals(impulse, actual.acceleration, "yaw=$degrees mask=$bits")
                assertEquals(state.velocity + impulse, actual.velocity)
                assertEquals(state.position + actual.velocity, actual.position)
            }
        }
    }
}

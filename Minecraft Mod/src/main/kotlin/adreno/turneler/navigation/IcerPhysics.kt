package adreno.turneler.navigation

import kotlin.math.sin

/** AbstractBoat.floatBoat/controlBoat. Rates at the action boundary are already damped. */
object IcerPhysics {
    val FORWARD = 0.04f.toDouble()                 // blocks/tick²
    val REVERSE = 0.005f.toDouble()
    val BARE_TURN = 0.005f.toDouble()
    const val YAW_STEP = 1.0                 // degrees/tick²
    private const val SINE_SCALE = 10430.378350470453
    private val radiansPerDegree = (Math.PI / 180.0).toFloat()
    private val sine = FloatArray(65536) { i -> sin(i / SINE_SCALE).toFloat() }

    data class Rotation(val yaw: Float, val rate: Float) // vanilla float degrees

    fun rotation(yaw: Double, dampedRate: Double, input: BoatInput): Rotation {
        var rate = dampedRate.toFloat()
        if (input.left) rate -= YAW_STEP.toFloat()
        if (input.right) rate += YAW_STEP.toFloat()
        return Rotation(yaw.toFloat() + rate, rate)
    }

    private fun bow(yawDegrees: Float): Point2 {
        val rad = yawDegrees * radiansPerDegree
        fun at(index: Double) = sine[(index.toLong() and 65535L).toInt()].toDouble()
        // Mth.cos offsets its floating table index before truncating, including at negative yaw.
        return Point2(at(-rad * SINE_SCALE), at(rad * SINE_SCALE + 16384.0))
    }

    fun facing(yawRadians: Double) = bow(Math.toDegrees(yawRadians).toFloat())

    fun thrust(input: BoatInput): Float {
        var a = if (input.left != input.right && !input.forward && !input.backward) BARE_TURN.toFloat() else 0f
        if (input.forward) a += FORWARD.toFloat()
        if (input.backward) a -= REVERSE.toFloat()
        return a
    }

    fun acceleration(rotation: Rotation, input: BoatInput): Point2 {
        val direction = bow(rotation.yaw)
        val a = thrust(input)
        return Point2((direction.x.toFloat() * a).toDouble(), (direction.z.toFloat() * a).toDouble())
    }

    fun damp(state: BoatState, friction: Double): BoatState {
        val f = friction.toFloat() // floatBoat promotes its float invFriction to double for world translation only.
        val rate = Math.toDegrees(state.angularVelocity).toFloat() * f
        return state.copy(velocity = state.velocity * f.toDouble(), angularVelocity = Math.toRadians(rate.toDouble()))
    }

    fun moveAfterDamping(state: BoatState, input: BoatInput): BoatState {
        val rotation = rotation(Math.toDegrees(state.yaw), Math.toDegrees(state.angularVelocity), input)
        val acceleration = acceleration(rotation, input)
        val velocity = state.velocity + acceleration
        return BoatState(state.position + velocity, velocity, Math.toRadians(rotation.yaw.toDouble()),
            Math.toRadians(rotation.rate.toDouble()), acceleration, state.y)
    }

    fun step(state: BoatState, input: BoatInput, friction: Double) = moveAfterDamping(damp(state, friction), input)
}

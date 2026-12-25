package adreno.turneler.navigation

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Block friction in vanilla is the fraction of velocity retained, so higher is faster.
 * Cap the comparison at the ice range. Mandatory rim contacts must remain traversable. */
internal fun IcerSettings.iceCost(retention: Double) =
    this[IcerParameter.ICE_PREFERENCE] * (.989 - retention.coerceIn(.98, .989))

/** The horizontal ice-boat tick used by Icer diagnostics; yaw and yaw rate mirror float arithmetic. */
object IcerPhysics {
    private val sine = FloatArray(65536) { index -> sin(index * (2.0 * PI / 65536.0)).toFloat() }
    private const val SINE_SCALE = 10430.378350470453
    private val radiansPerDegree = (PI / 180.0).toFloat()

    const val FORWARD = 0.04f

    fun facing(yawRadians: Double): Point2 {
        val yaw = Math.toDegrees(yawRadians).toFloat()
        return Point2(sinYaw(yaw).toDouble(), cosYaw(yaw).toDouble())
    }

    private fun sinYaw(yaw: Float) = sine[(((-yaw * radiansPerDegree).toDouble() * SINE_SCALE).toLong() and 65535L).toInt()]
    private fun cosYaw(yaw: Float) = sine[(((yaw * radiansPerDegree).toDouble() * SINE_SCALE + 16384.0).toLong() and 65535L).toInt()]

    fun damp(state: BoatState, friction: Double): BoatState {
        val retention = friction.coerceIn(0.05, 0.999)
        val omega = Math.toDegrees(state.angularVelocity).toFloat() * retention.toFloat()
        return state.copy(velocity = state.velocity * retention,
            angularVelocity = Math.toRadians(omega.toDouble()))
    }

    fun moveAfterDamping(state: BoatState, input: BoatInput): BoatState {
        var omega = Math.toDegrees(state.angularVelocity).toFloat()
        if (input.left) omega -= 1.0f
        if (input.right) omega += 1.0f
        val yaw = Math.toDegrees(state.yaw).toFloat() + omega
        var thrust = if (input.left != input.right && !input.forward && !input.backward) 0.005f else 0.0f
        if (input.forward) thrust += FORWARD
        if (input.backward) thrust -= 0.005f
        // Vanilla rounds angle multiplication and each sine/cosine * thrust product to Float.
        // cos() adds its phase BEFORE truncating the index, independently of sin().
        val acceleration = Point2((sinYaw(yaw) * thrust).toDouble(), (cosYaw(yaw) * thrust).toDouble())
        val velocity = state.velocity + acceleration
        return state.copy(position = state.position + velocity, velocity = velocity,
            yaw = Math.toRadians(yaw.toDouble()), angularVelocity = Math.toRadians(omega.toDouble()),
            acceleration = acceleration)
    }

    fun step(state: BoatState, input: BoatInput, friction: Double) =
        moveAfterDamping(damp(state, friction), input)

    /** Return the simulated state after Entity.move. No writes to the real boat. */
    fun resolve(state: BoatState, input: BoatInput, terrain: NavigationEnvironment): BoatState? {
        val moved = moveAfterDamping(state, input)
        val velocity = if (state.webbed) moved.velocity * .25 else moved.velocity
        val delta = terrain.clip(state.position, velocity) ?: return null
        val end = if (delta == velocity && !state.webbed) moved.position else state.position + delta
        val webbed = terrain.webContact(state.position, end, abs(velocity.x) >= abs(velocity.z))
        if (delta == velocity && !webbed && !state.webbed) return moved
        // Entity.move drops just the component that actually hit a face.
        val epsilon = 1.0e-5f.toDouble()
        val vx = if (abs(velocity.x - delta.x) >= epsilon) 0.0 else velocity.x
        val vz = if (abs(velocity.z - delta.z) >= epsilon) 0.0 else velocity.z
        val length = delta.lengthSquared()
        val position = if (length > 1.0e-7 || velocity.lengthSquared() - length < 1.0e-7)
            state.position + delta else state.position
        return moved.copy(position = position, velocity = if (state.webbed) Point2.ZERO else Point2(vx, vz),
            webbed = webbed)
    }
}

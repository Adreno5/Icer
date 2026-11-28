package adreno.turneler.navigation

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Geometry at the current tick, shared by the worker's old-route guide and live result admission. */
object PlannerRouteContact {
    fun forwardProjection(route: IcerRoute, state: BoatState, world: NavigationEnvironment): IcerProjection? {
        val speed = state.speed
        if (!speed.isFinite() || route.length <= 0.0) return null
        val p = route.project(state.position, (state.position - route.origin).length())
        val room = route.halfWidth(p.s) - IcerRoute.HULL_HALF_WIDTH
        if (p.s >= route.length || p.tangent.dot(state.travel) <= 0.0 ||
            p.distance > room + PlannerSections.resolution(p.point)) return null
        // Captured width is just a bound. Check the connector and the potentially travelled arc
        // against current terrain; a nearby route across a divider is not a usable route.
        val end = min(route.length, p.s + speed + IcerPhysics.FORWARD)
        return p.takeIf { RouteSafety.chord(state.position, p.point, world) && RouteSafety.arc(route, p.s, end, world) }
    }

    /** Is this displacement impossible even allowing an axis to be clipped by collision? Velocity
     * at controlBoat HEAD is already damped. Each component of the subsequent thrust is bounded
     * by the magnitude of this actual key combination, independently of the old world momentum. */
    fun outsideLastTick(previous: Point2, dampedVelocity: Point2, input: BoatInput, current: Point2): Boolean {
        val impulse = abs(IcerPhysics.thrust(input).toDouble())
        fun outside(origin: Double, v: Double, now: Double): Boolean {
            if (!origin.isFinite() || !v.isFinite() || !now.isFinite()) return true
            val lo = origin + min(0.0, v - impulse)
            val hi = origin + max(0.0, v + impulse)
            return now < Math.nextDown(lo) || now > Math.nextUp(hi)
        }
        return outside(previous.x, dampedVelocity.x, current.x) || outside(previous.z, dampedVelocity.z, current.z)
    }
}

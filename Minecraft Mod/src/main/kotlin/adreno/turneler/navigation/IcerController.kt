package adreno.turneler.navigation

import kotlin.math.*

/** Live adapter: the guidance law never sees track identity, the tick counter, or a throttle phase. */
class IcerController {
    private var activeRoute: IcerRoute? = null
    private var progress = 0.0
    private var lastObservation: Point2? = null
    private var displayS: Double? = null
    var status = "scanning ice"
        private set
    var target: Point2? = null
        private set
    var targetTangent: Point2? = null
        private set
    /** End of the actual route sweep attempted this tick, including on an obstacle veto. */
    internal var checkedThroughS: Double? = null
        private set
    internal var decision: IcerGuidance.Decision? = null
        private set

    fun reset() {
        activeRoute = null
        checkedThroughS = null
        lastObservation = null
        progress = 0.0
        clearTarget("scanning ice")
    }

    private fun clearTarget(reason: String) {
        displayS = null
        target = null
        targetTangent = null
        decision = null
        status = reason
    }

    fun next(state: BoatState, environment: NavigationEnvironment, route: IcerRoute?): BoatInput {
        checkedThroughS = null
        fun stop(reason: String): BoatInput {
            clearTarget(reason)
            return stopInput(state, environment)
        }
        if (!state.position.x.isFinite() || !state.position.z.isFinite() || !state.velocity.x.isFinite() ||
            !state.velocity.z.isFinite() || !state.yaw.isFinite() || !state.angularVelocity.isFinite()) {
            clearTarget("invalid boat observation")
            return BoatInput.RELEASED
        }
        if (activeRoute !== route) { activeRoute = route; progress = 0.0; lastObservation = null; displayS = null }
        if (route == null) return stop("no safe centre line")
        if (!route.hasForwardGeometry) return stop("invalid centre line")
        val projection = lastObservation?.let { last ->
            route.trackProjection(state.position, progress, (state.position - last).length())
        } ?: route.trackProjection(state.position, route.project(state.position).s, 0.0)
        lastObservation = state.position
        progress = projection.s
        if (!(progress < route.length)) return stop("centre line exhausted")
        if (!RouteSafety.chord(state.position, projection.point, environment)) return stop("route connector blocked")
        val f = environment.friction(state.position)
        val profile = route.guidance
        if (!(f > 0.0 && f < 1.0) || !profile.valid) return stop("invalid ground contact")
        val reference = IcerGuidance.reference(profile, state, projection, f) { a, b -> RouteSafety.chord(a, b, environment) }
        // The reference follows the line; lateral momentum may carry the real hull much farther.
        // Cover both, up to the route end. Candidate sweeps below still extend beyond a finish plane.
        val next = BoatInput.guidanceActions.associateWith { IcerPhysics.moveAfterDamping(state, it).position }
        val reach = next.values.maxOf { (it - state.position).length() }
        val end = min(route.length, max(reference.end, progress + reach))
        checkedThroughS = end
        if (!RouteSafety.arc(route, progress, end, environment)) return stop("route ahead blocked")
        val choice = IcerGuidance.decide(state, reference) { input ->
            RouteSafety.chord(state.position, next.getValue(input), environment)
        } ?: return stop("next hull motion blocked")
        // Preview is a rendering target on the same route, not a request to cut across a bend.
        var preview = IcerGuidance.previewS(progress, choice.referenceS) { s ->
            RouteSafety.chord(state.position, route.point(s), environment)
        }
        val held = displayS
        if (held != null && held > preview && RouteSafety.chord(state.position, route.point(held), environment)) preview = held
        displayS = preview
        target = route.point(preview)
        targetTangent = route.tangent(preview)
        decision = choice
        status = "tracking ice"
        return choice.keys
    }

    /** Never command W on a lost route. Counter spin and brake only along a hull-safe one-tick motion.
     * Releasing keys cannot remove world momentum when every possible next position is already unsafe. */
    private fun stopInput(state: BoatState, env: NavigationEnvironment): BoatInput {
        val rate = Math.toDegrees(state.angularVelocity)
        val turn = if (abs(rate) > IcerPhysics.YAW_STEP / 2) -sign(rate).toInt() else 0
        // Prefer S to the bare-turn forward shove in a tie, but never reverse a stationary, unspinning boat.
        val candidates = listOf(BoatInput.steer(turn, reverse = true), BoatInput.steer(turn), BoatInput.RELEASED).distinct()
        return candidates.map { it to IcerPhysics.moveAfterDamping(state, it) }
            .filter { RouteSafety.chord(state.position, it.second.position, env) }
            .minWithOrNull(compareBy({ abs(it.second.angularVelocity) }, { it.second.velocity.lengthSquared() }))?.first
            ?: BoatInput.RELEASED
    }
}

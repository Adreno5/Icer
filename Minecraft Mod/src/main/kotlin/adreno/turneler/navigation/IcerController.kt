package adreno.turneler.navigation

import kotlin.math.floor
import kotlin.math.min

enum class Support(val label: String) {
    FULL("整船压冰"), PARTIAL("部分压冰"), CENTRE_OUT("船心离冰"), NONE("完全离冰");

    companion object {
        fun at(terrain: NavigationEnvironment, position: Point2) = when {
            !terrain.touchesIce(position) -> NONE
            !terrain.iceBlock(floor(position.x).toInt(), floor(position.z).toInt()) -> CENTRE_OUT
            terrain.ice(position) -> FULL
            else -> PARTIAL
        }
    }
}

/** State at the controlBoat hook. A cached plan can only advance by one real boat tick. */
class IcerController {
    var progress = 0.0
        private set
    var status = "正在寻找路线"
        private set
    var support = Support.NONE
        private set
    var solveMillis = 0.0
        private set
    var solves = 0
        private set
    var trajectory: List<Point2> = emptyList()
        private set
    var trials: List<ThrottleTrial> = emptyList()
        private set
    var target: Point2? = null
        private set
    var targetTangent: Point2? = null
        private set
    var targetProgress = 0.0
        private set

    private var route: IcerRoute? = null
    private var terrain: NavigationEnvironment? = null
    private var settings: IcerSettings? = null
    private var last: Point2? = null
    private var expectedTick = Long.MIN_VALUE
    private var plan = emptyList<DriveStep>()
    private var used = 0

    fun reset() {
        progress = 0.0
        route = null
        terrain = null
        settings = null
        last = null
        support = Support.NONE
        solves = 0
        release("正在寻找路线")
    }

    private fun release(reason: String): BoatInput {
        status = reason
        plan = emptyList()
        used = 0
        target = null
        targetTangent = null
        targetProgress = 0.0
        trajectory = emptyList()
        trials = emptyList()
        solveMillis = 0.0
        return BoatInput.RELEASED
    }

    // Vanilla can return -0.0 on a blocked axis. Compare the primitive components:
    // data-class equality distinguishes the two signs of zero and drops a valid plan.
    private fun Point2.matches(other: Point2) = x == other.x && z == other.z

    private fun BoatState.matches(other: BoatState) =
        position.matches(other.position) && velocity.matches(other.velocity) && yaw == other.yaw &&
            angularVelocity == other.angularVelocity && y == other.y

    private fun passable(terrain: NavigationEnvironment, a: Point2, b: Point2) =
        terrain.clear(a, b) && terrain.supportedSweep(a, b)

    fun next(
        state: BoatState, terrain: NavigationEnvironment, route: IcerRoute?,
        settings: IcerSettings = IcerSettings.DEFAULT, tick: Long, inspect: Boolean = true,
    ): BoatInput {
        val sameRoute = this.route === route
        val reuse = sameRoute && this.terrain === terrain && this.settings === settings && tick == expectedTick &&
            used < settings.int(IcerParameter.PLAN_REUSE) && plan.getOrNull(used)?.before?.matches(state) == true
        val travel = if (sameRoute) last?.let { (state.position - it).length() } ?: 0.0
            else route?.points?.firstOrNull()?.let { (state.position - it).length() } ?: 0.0
        if (!sameRoute) progress = 0.0
        this.route = route
        this.terrain = terrain
        this.settings = settings
        last = state.position
        expectedTick = tick + 1
        support = Support.at(terrain, state.position)
        if (support == Support.NONE) return release("已离冰，松开按键")
        if (route == null) return release("未找到可通行路线")
        val foot = route.project(state.position, progress, travel)
        progress = foot.s
        if (!passable(terrain, state.position, foot.point)) return release("无法安全接上路线")
        if (route.finished(state.position, progress)) return release("已通过终点")
        if (progress >= route.length) return release("等待路线延长")

        // Check each actual road edge up to the preview and the furthest possible first move.
        val lead = settings[IcerParameter.AIM_TICKS]
        val until = min(route.length, progress + maxOf(state.speed + IcerPhysics.FORWARD,
            lead * state.speed + IcerPhysics.FORWARD * lead * (lead + 1) / 2.0))
        var a = foot.point
        for (i in 1..route.points.lastIndex) {
            if (route.distanceAt(i) <= progress) continue
            val b = route.points[i]
            if (!passable(terrain, a, b)) return release("前方路线已断开")
            if (route.distanceAt(i) >= until) break
            a = b
        }
        if (!reuse) {
            val start = System.nanoTime()
            plan = IcerMotion(route, terrain, settings).solve(state, progress)
            solveMillis = (System.nanoTime() - start) / 1e6
            solves++
            used = 0
        }
        val step = plan.getOrNull(used) ?: return release("未找到安全按键")
        val moved = IcerPhysics.resolve(state, step.input, terrain)
        if (moved == null || !step.moved.matches(moved) || !terrain.supportedSweep(state.position, moved.position))
            return release("下一步不安全")
        val remaining = plan.subList(used, plan.size)
        trajectory = buildList {
            add(state.position)
            for (row in remaining) add(row.moved.position)
        }
        trials = if (inspect) IcerMotion.compare(remaining, terrain) else emptyList()
        val preview = remaining[min(remaining.lastIndex, settings.int(IcerParameter.AIM_TICKS) - 1)].moved.position
        var distance = min(route.length - progress, (preview - state.position).length())
        while (distance > 0.0 && !passable(terrain, state.position, route.point(progress + distance))) {
            distance = if (distance <= 0.5) 0.0 else distance * 0.5
        }
        targetProgress = progress + distance
        target = route.point(targetProgress)
        targetTangent = route.tangent(targetProgress)
        status = "自动驾驶中"
        used++
        return step.input
    }
}

/** Local routes have a moving frontier. Only explicitly supplied courses have a finish. */
class LocalPilot {
    val controller = IcerController()
    private val generator = IcerPathGenerator()
    var route: IcerRoute? = null
        private set
    private var terrain: IceTerrain? = null
    private var settings: IcerSettings? = null
    private var horizon = 0
    private var last: Point2? = null

    fun reset() {
        route = null
        last = null
        terrain = null
        controller.reset()
    }

    fun next(state: BoatState, terrain: IceTerrain, settings: IcerSettings, horizon: Int, tick: Long,
             inspect: Boolean = true): BoatInput {
        val travel = last?.let { (state.position - it).length() } ?: 0.0
        if (this.settings !== settings || this.horizon != horizon || travel > maxOf(4.0, state.speed * 3)) reset()
        last = state.position
        this.settings = settings
        this.horizon = horizon
        val old = route
        if (!terrain.touchesIce(state.position) || !terrain.clear(state.position, state.position)) {
            route = null
        } else if (old == null || terrain !== this.terrain || controller.progress >= horizon / 3.0 ||
            old.length - controller.progress <= state.speed * 2 + HULL_HALF || controller.trajectory.isEmpty()) {
            val hint = old?.project(state.position, controller.progress, travel)?.s ?: 0.0
            route = generator.generate(state, terrain, old, horizon.toDouble(), settings, previousS = hint)
        }
        this.terrain = terrain
        return controller.next(state, terrain, route, settings, tick, inspect)
    }
}

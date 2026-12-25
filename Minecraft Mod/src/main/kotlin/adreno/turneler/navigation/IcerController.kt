package adreno.turneler.navigation

import kotlin.math.floor
import kotlin.math.min

enum class Support(val label: String) {
    FULL("整船压冰"), PARTIAL("部分压冰"), CENTRE_OUT("船心离冰"), AIR("空中"), WATER("水面"),
    UP("上升气泡"), DOWN("下拉气泡"), NONE("完全离冰");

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
    /** Only immutable snapshots and already published value lists cross the worker boundary. */
    internal fun fork() = IcerController().also { copy ->
        copy.progress = progress
        copy.parkour = parkour
        copy.volume = volume
        copy.padIndex = padIndex
        copy.route = route
        copy.terrain = terrain
        copy.settings = settings
        copy.last = last
        copy.expectedTick = expectedTick
        copy.plan = plan
        copy.used = used
        copy.solves = solves
        copy.solveMillis = solveMillis
        copy.search = search
        copy.trajectory = trajectory
    }

    internal fun sameObservation(expected: BoatState, actual: BoatState) =
        expected.matches(actual, true)

    internal fun needsSolve(expected: BoatState? = null) =
        used >= plan.size || used >= (settings?.int(IcerParameter.PLAN_REUSE) ?: 0) ||
            expected != null && (!plan[used].before.matches(expected, parkour != null) ||
                parkour?.let { expected.y < it.points[padIndex].y && expected.medium == BoatMedium.ON_LAND } == true)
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
    var levels: List<Double> = emptyList()
        private set
    var parkour: ParkourRoute? = null
        private set
    var padIndex = 0
        private set
    var search = SearchReading()
        internal set
    private var volume: IceVolume? = null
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
        parkour = null
        search = SearchReading()
        volume = null
        padIndex = 0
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
        levels = emptyList()
        trials = emptyList()
        solveMillis = 0.0
        return BoatInput.RELEASED
    }

    // Vanilla can return -0.0 on a blocked axis. Compare the primitive components:
    // data-class equality distinguishes the two signs of zero and drops a valid plan.
    private fun Point2.matches(other: Point2) = x == other.x && z == other.z

    private fun BoatState.matches(other: BoatState, volume: Boolean = false) =
        position.matches(other.position) && velocity.matches(other.velocity) && yaw == other.yaw &&
            angularVelocity == other.angularVelocity && y == other.y && vy == other.vy && webbed == other.webbed &&
            (!volume || medium == other.medium && bubbleTime == other.bubbleTime &&
                underwaterTicks == other.underwaterTicks && ejected == other.ejected && lastYd == other.lastYd)

    private fun passable(terrain: NavigationEnvironment, a: Point2, b: Point2) =
        terrain.clear(a, b) && terrain.supportedSweep(a, b)

    /** Already stuck on a real block effect, usually after spawning or a correction.
     * Search for the closest clear, supported exit and recheck the actual key on every tick. */
    internal fun escape(state: BoatState, terrain: IceTerrain, forward: Point2, settings: IcerSettings): BoatInput {
        reset()
        val p = state.position
        support = Support.at(terrain, p)
        var aim: Point2? = null
        var best = Double.POSITIVE_INFINITY
        val bins = settings.int(IcerParameter.HEADING_BINS)
        for (i in 0 until bins) {
            val dir = forward.rotate(i * 2 * kotlin.math.PI / bins)
            for (n in 1..48) {
                val q = p + dir * (n / 16.0)
                if (!terrain.canEscape(p, q)) break
                if (!terrain.clear(q, q)) continue
                val cost = (q - p).length() + HULL_HALF * (1.0 - dir.dot(forward))
                if (cost < best) {
                    best = cost
                    aim = dir
                }
                break
            }
        }
        val direction = aim ?: return release("蜘蛛网 · 出口受阻")
        var selected: DriveStep? = null
        var highest = Double.NEGATIVE_INFINITY
        for (input in IcerMotion.actions) {
            val moved = IcerPhysics.resolve(state, input, terrain) ?: continue
            if (!terrain.canEscape(p, moved.position)) continue
            val facing = Point2.facing(moved.yaw + settings[IcerParameter.YAW_LEAD] * moved.angularVelocity)
            val score = direction.dot(facing) + direction.dot(moved.position - p) / IcerPhysics.FORWARD
            if (score > highest) {
                highest = score
                selected = DriveStep(state, input, moved)
            }
        }
        val step = selected ?: return release("蜘蛛网 · 出口受阻")
        status = "正在脱离蜘蛛网"
        trajectory = listOf(p, step.moved.position)
        return step.input
    }

    /** Return null only if there is no layer transition to handle. A released input is a decision. */
    internal fun nextParkour(
        state: BoatState, terrain: IceTerrain, field: IceVolume, direction: Point2, horizon: Int,
        settings: IcerSettings, tick: Long, inspect: Boolean,
    ): BoatInput? {
        val ground = field.sample(state.position, state.y)
        val travel = last?.let { (it - state.position).length() } ?: 0.0
        val old = parkour
        val current = old?.locate(state, padIndex, travel, ground) ?: -1
        val follows = old != null && this.settings === settings && tick == expectedTick && current >= 0 &&
            plan.getOrNull(used)?.before?.matches(state, true) == true
        val landed = old != null && current >= 0 && ground.ice && old.points[current].y < old.points[padIndex].y
        val reuse = follows && !landed && field === volume && used < settings.int(IcerParameter.PLAN_REUSE)
        val started = System.nanoTime()
        val trace = if (inspect && !reuse) SearchTrace() else null
        val prior = if (old != null && current >= 0 && (field === volume || ground.air && follows) &&
            (current < old.last || reuse) && (state.position - old.points[current].p).length() <= horizon)
            old else null
        // Descending opens a new vertical search window even if the world snapshot
        // was already present. Extend before crossing the last short landing.
        val fresh = if (prior == null || landed && prior.points.none { it.water })
            ParkourPath.find(state, field, direction, horizon.toDouble(), settings, trace) else null
        var course = when {
            prior == null -> fresh ?: return null
            fresh != null && fresh.points.last().y < prior.points.last().y &&
                fresh.length > prior.length - prior.arc[current] -> fresh
            else -> prior
        }
        padIndex = if (course === old) current else 0
        volume = field
        this.settings = settings
        route = null
        this.terrain = null
        target = null
        targetTangent = null
        last = state.position
        expectedTick = tick + 1
        support = when {
            ground.air -> Support.AIR
            ground.water?.bubble == 1 -> Support.UP
            ground.water?.bubble == -1 -> Support.DOWN
            ground.water != null -> Support.WATER
            else -> Support.at(terrain, state.position)
        }
        var motion = ParkourMotion(course, field, settings, trace)
        if (!reuse) {
            val retained = if (follows) motion.replay(state, padIndex, plan.drop(used).map { it.input })
                else emptyList()
            val found = motion.solve(state, padIndex)
            // Replanning must not strand a boat halfway through a verified flight.
            plan = if (retained.isNotEmpty() && (found.isEmpty() ||
                motion.progress(retained, padIndex) > motion.progress(found, padIndex))) retained else found
            val end = course.endOfLeg(padIndex)
            val next = course.points.getOrNull(end + 1)
            val lead = settings[IcerParameter.AIM_TICKS]
            if (ground.ice && next != null && !next.water && next.y < state.y &&
                (plan.isEmpty() || plan.last().moved.y >= state.y) &&
                course.arc[end] - course.arc[padIndex] < state.speed * lead + IcerPhysics.FORWARD * lead * lead) {
                trace?.reject(next.p, next.y)
                val alternative = ParkourPath.find(state, field, direction, horizon.toDouble(), settings, trace, next)
                if (alternative != null) {
                    val retry = ParkourMotion(alternative, field, settings, trace)
                    val steps = retry.solve(state, 0)
                    if (steps.isNotEmpty() && steps.last().moved.y < state.y) {
                        course = alternative
                        motion = retry
                        plan = steps
                        padIndex = 0
                    }
                }
            }
            search = trace?.snapshot() ?: SearchReading()
            solveMillis = (System.nanoTime() - started) / 1e6
            used = 0
            solves++
        }
        parkour = course
        progress = course.arc[padIndex]
        val step = plan.getOrNull(used) ?: return release("未找到安全落点")
        val check = field.resolve(state, step.input)
        if (check == null || check.webbed || !step.moved.matches(check, true)) return release("落点已改变，重新计算")
        val remaining = plan.subList(used, plan.size)
        trajectory = listOf(state.position) + remaining.map { it.moved.position }
        levels = listOf(state.y) + remaining.map { it.moved.y }
        trials = if (!inspect) emptyList() else IcerMotion.actions.filter {
            it.left == step.input.left && it.right == step.input.right
        }.map { first ->
            val trial = motion.replay(state, padIndex, remaining.mapIndexed { i, row -> if (i == 0) first else row.input })
            val rms = if (trial.isEmpty()) null else kotlin.math.sqrt(trial.indices.sumOf { i ->
                val a = trial[i].moved
                val b = remaining[i].moved
                (a.position - b.position).lengthSquared() + (a.y - b.y) * (a.y - b.y)
            } / trial.size)
            ThrottleTrial(first, rms != null, rms)
        }
        status = when {
            ground.air -> {
                val landing = remaining.firstOrNull { field.sample(it.moved.position, it.moved.y).supported }?.moved
                    ?: return release("落点已改变，重新计算")
                if (field.sample(landing.position, landing.y).ice) "空中修正 · 落冰 Y ${landing.y.toInt()}" else "空中修正 · 落水"
            }
            ground.water?.bubble != null && ground.water.bubble != 0 -> "气泡倒计时 · ${state.bubbleTime.takeIf { it > 0 } ?: 60} 刻"
            else -> "跑酷 · 前方 ${course.points.size - padIndex - 1} 个落点"
        }
        used++
        return step.input
    }

    fun next(
        state: BoatState, terrain: NavigationEnvironment, route: IcerRoute?,
        settings: IcerSettings = IcerSettings.DEFAULT, tick: Long, inspect: Boolean = true,
    ): BoatInput {
        if (parkour != null) reset()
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
        if (progress >= route.length && (!route.endsAtBank || state.speed < 1e-4)) return release("等待路线延长")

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
        if (moved == null || moved.webbed || !step.moved.matches(moved) || !terrain.supportedSweep(state.position, moved.position))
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
class LocalPilot(private val driver: IcerController = IcerController()) {
    val controller get() = driver
    private val generator = IcerPathGenerator()
    var route: IcerRoute? = null
        private set
    private var terrain: IceTerrain? = null
    private var settings: IcerSettings? = null
    private var horizon = 0
    private var last: Point2? = null
    private var beforeWeb: Point2? = null

    internal fun fork() = LocalPilot(controller.fork()).also {
        it.route = route
        it.terrain = terrain
        it.settings = settings
        it.horizon = horizon
        it.last = last
        it.beforeWeb = beforeWeb
    }

    fun needsSolve(expected: BoatState? = null) = controller.needsSolve(expected) || route?.let {
        controller.progress >= horizon / 3.0 ||
            it.length - controller.progress <= (expected?.speed ?: .0) * 2 + HULL_HALF
    } == true

    fun reset() {
        route = null
        beforeWeb = null
        last = null
        terrain = null
        controller.reset()
    }

    fun next(state: BoatState, terrain: IceTerrain, settings: IcerSettings, horizon: Int, tick: Long,
             inspect: Boolean = true, volume: (() -> IceVolume)? = null): BoatInput {
        val travel = last?.let { (state.position - it).length() } ?: 0.0
        if (this.settings !== settings || this.horizon != horizon || travel > maxOf(4.0, state.speed * 3)) reset()
        last = state.position
        this.settings = settings
        this.horizon = horizon
        val old = route
        if (!terrain.avoidsWeb(state.position, state.position)) {
            val heading = beforeWeb ?: old?.tangent(controller.progress) ?: state.travel
            beforeWeb = heading
            route = null
            this.terrain = terrain
            return controller.escape(state, terrain, heading, settings)
        }
        // A verified flight has its own progress and current floor. Avoid rebuilding a
        // flat dead end every tick while approaching or leaving an edge.
        if (controller.parkour != null && volume != null && settings.int(IcerParameter.DROP_DEPTH) > 0) {
            val course = controller.parkour!!
            val i = controller.padIndex
            val dir = (course.points[min(i + 1, course.last)].p - course.points[i].p).unit(state.travel)
            val key = controller.nextParkour(state, terrain, volume(), dir, horizon, settings, tick, inspect)
            if (key != null) {
                route = null
                this.terrain = terrain
                return key
            }
            controller.reset()
        }
        if (!terrain.touchesIce(state.position) || !terrain.clear(state.position, state.position)) {
            route = null
        } else if (old == null || terrain !== this.terrain || controller.progress >= horizon / 3.0 ||
            old.length - controller.progress <= state.speed * 2 + HULL_HALF || controller.trajectory.isEmpty()) {
            val hint = old?.project(state.position, controller.progress, travel)?.s ?: 0.0
            val trace = if (inspect) SearchTrace() else null
            val approach = beforeWeb?.let { state.copy(yaw = kotlin.math.atan2(-it.x, it.z)) } ?: state
            beforeWeb = null
            route = generator.generate(approach, terrain, old, horizon.toDouble(), settings, previousS = hint, trace = trace)
            if (route == null && terrain === this.terrain && old?.endsAtBank == true &&
                state.speed > 1e-4 && terrain.clear(state.position, old.points.last()) &&
                terrain.supportedSweep(state.position, old.points.last())) {
                // At a genuine cliff there may be no more forward samples. Keep the
                // verified last point as a braking target while the boat is still moving.
                route = old
            }
            controller.search = trace?.snapshot() ?: SearchReading()
        }
        val depth = settings.int(IcerParameter.DROP_DEPTH)
        val remaining = route?.let { it.length - if (it === old) controller.progress else 0.0 } ?: 0.0
        if (volume != null && depth > 0 && (controller.parkour != null || remaining < horizon * 0.5)) {
            val direction = controller.parkour?.let { line ->
                val i = controller.padIndex
                (line.points[min(i + 1, line.last)].p - line.points[i].p).unit(state.travel)
            } ?: old?.tangent(controller.progress) ?: state.travel
            val input = controller.nextParkour(state, terrain, volume(), direction, horizon, settings, tick, inspect)
            if (input != null) {
                route = null
                this.terrain = terrain
                return input
            }
        }
        this.terrain = terrain
        return controller.next(state, terrain, route, settings, tick, inspect)
    }
}

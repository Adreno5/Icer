package adreno.turneler.client

import adreno.turneler.navigation.*
import net.minecraft.gizmos.Gizmos
import net.minecraft.world.phys.Vec3
import kotlin.math.*

/** Draw in world space. Only the current, validated preview is eligible for display. */
internal class RouteOverlay {
    private val clock = FrameClock()
    private val open = Phase()
    private val depth = Phase()
    private val road = Stroke(0xFF60E3AB.toInt(), 2.3f)
    private val motion = Stroke(0xFF62C4FF.toInt(), 3.5f)
    private var route: IcerRoute? = null
    private var terrain: IceTerrain? = null
    private var y = 0.0
    private var marker = Phase()
    private var aim: Double? = null
    private var cursor: Follow? = null
    private var origin: Point2? = null
    private var markerPoint: Point2? = null
    private var markerAxis = Point2.ZERO
    private var cameraBoat: Point2? = null
    private val thirdPerson = Phase()
    private var clearance = 0.0

    fun update(height: Double, snapshot: IceTerrain, next: IcerRoute?, controller: IcerController, position: Point2) {
        y = height
        terrain = snapshot
        if (next !== route) {
            // Carry the cursor over the retained branch only. The driver has already
            // computed this tick's controls independently of the display.
            val previous = route
            val old = cursor?.let { previous?.point(it.value) }
            val hint = (controller.targetProgress - controller.progress).coerceAtLeast(0.0)
            cursor = if (old == null || next == null) null else Follow(next.project(old, hint, 0.0).s)
            route = next
        }
        val pads = controller.parkour?.points?.drop(controller.padIndex).orEmpty()
        if (next != null) road.replace(next.points, next.vertexAt(controller.progress))
        else road.replace(pads.map { it.p }, heights = pads.map { it.y + height - (controller.levels.firstOrNull() ?: height) })
        origin = position
        aim = controller.target?.let { controller.targetProgress }
        val base = controller.levels.firstOrNull() ?: height
        motion.replace(controller.trajectory, heights = controller.levels.map { height + .06 + it - base })
    }

    fun draw(visible: Boolean, onTop: Boolean, position: Point2?, external: Boolean) {
        val dt = clock.step()
        if (position != null) cameraBoat = position
        clearance = 0.72 + 2.45 * thirdPerson.step(external, dt)
        val amount = open.step(visible, dt, 0.28)
        val cover = depth.step(onTop, dt, 0.25)
        if (amount == 0.0) {
            // A paused game has no control ticks to republish the preview. Keep the
            // latest snapshot while mounted, but discard any hidden transition.
            road.settle(position != null)
            motion.settle(position != null)
            if (position == null && terrain != null) {
                route = null
                terrain = null
                cursor = null
                aim = null
                origin = null
                cameraBoat = null
                markerPoint = null
                marker = Phase()
            }
            return
        }
        road.draw(amount, y, cover)
        motion.draw(amount, y + 0.06, cover)
        drawAim(dt, amount, cover, visible)
    }

    private fun safe(a: Point2, b: Point2): Boolean {
        val map = terrain ?: return false
        return map.supportedSweep(a, b) && map.clear(a, b)
    }

    private fun ink(a: Point2, b: Point2, height: Double, color: Int, width: Float, top: Boolean) {
        if (a == b || !safe(a, b)) return
        val stroke = Gizmos.line(Vec3(a.x, height, a.z), Vec3(b.x, height, b.z), color, width)
        if (top) stroke.setAlwaysOnTop()
    }

    /** The notch unfolds from the tangent. Never interpolate a chord across an unsafe bend. */
    private fun drawAim(dt: Double, amount: Double, cover: Double, visible: Boolean) {
        val line = route
        val goal = aim
        val boat = origin ?: return
        var show = false
        if (visible && line != null && goal != null && goal <= line.length * amount) {
            val follow = cursor ?: Follow(goal).also { cursor = it }
            val s = follow.step(goal, dt, 30.0)
            val p = line.point(s)
            if (safe(boat, p)) {
                markerPoint = p
                markerAxis = line.tangent(s)
                show = true
            } else {
                follow.value = goal
            }
        }
        val active = marker.step(show, dt, 0.14)
        if (active == 0.0) {
            markerPoint = null
            return
        }
        val p = markerPoint ?: return
        // Fold the wings into the road before the target reaches the player's silhouette.
        val distance = (p - (cameraBoat ?: boat)).length()
        val fold = active * ease((distance - clearance) / 1.5)
        if (fold == 0.0) return
        if (!safe(boat, p)) {
            markerPoint = null
            marker = Phase()
            return
        }
        val axis = markerAxis
        val side = axis.normal()
        val tip = p + axis * (0.42 * fold)
        val base = p - axis * (0.28 * fold)
        val top = line != null && (cursor?.value ?: line.length) <= cover * line.length
        val wing = side * (0.34 * fold + 0.09 * stretch(fold))
        for (sign in listOf(-1.0, 1.0)) {
            val end = base + wing * sign
            ink(tip, end, y + 0.12, -1, 3.2f * fold.toFloat(), top)
            ink(end, p, y + 0.12, -1, 1.8f * fold.toFloat(), top)
        }
    }

    private inner class Stroke(private val color: Int, private val width: Float) {
        private val stroke = RouteStroke()

        private var levels = emptyList<Double>()

        fun settle(mounted: Boolean) {
            stroke.settle(mounted)
            if (!mounted) levels = emptyList()
        }

        fun replace(points: List<Point2>, start: Double = 0.0, heights: List<Double> = emptyList()) {
            levels = heights
            stroke.replace(points, start)
        }

        fun draw(amount: Double, height: Double, cover: Double) {
            stroke.draw(amount) drawStroke@ { points, skip, to ->
                val a = cameraBoat?.let { visibleStart(points, skip, it, clearance) } ?: skip
                val b = min(points.lastIndex.toDouble(), a + to * (points.lastIndex - a))
                if (a >= b) return@drawStroke
                val split = cover * points.lastIndex
                var i = floor(a).toInt()
                while (i < ceil(b).toInt()) {
                    val p = points[i]
                    var j = i + 1
                    val axis = points[j] - p
                    val h0 = levels.getOrNull(i) ?: height
                    // Combine only consecutive collinear edges at exactly the same height.
                    while (j < floor(b).toInt() && (levels.getOrNull(j) ?: height) == h0 &&
                        (levels.getOrNull(j + 1) ?: height) == h0 && (j <= split) == (j + 1 <= split)) {
                        val d = points[j + 1] - points[j]
                        if (axis.dot(d) <= 0 || abs(axis.cross(d)) > 1e-12) break
                        j++
                    }
                    val h1 = levels.getOrNull(j) ?: height
                    val t0 = max(0.0, a - i)
                    val t1 = min(1.0, b - j + 1)
                    val start = p + axis * t0
                    val end = points[j - 1] + (points[j] - points[j - 1]) * t1
                    val fromY = h0 + (h1 - h0) * t0
                    val toY = h0 + (h1 - h0) * t1
                    val glint = stretch(to) * ease((j - b + 2) / 2)
                    val tint = blend(color, 0xFFE4FAFF.toInt(), glint)
                    val weight = width + 1.5f * glint.toFloat()
                    // The actual airborne arc is in the blue tick samples. A green
                    // chord between two floors would falsely imply a straight jump.
                    if ((this !== road || h0 == h1) && (start != end || fromY != toY)) {
                        val gizmo = Gizmos.line(Vec3(start.x, fromY, start.z), Vec3(end.x, toY, end.z), tint, weight)
                        if (j <= split) gizmo.setAlwaysOnTop()
                    }
                    i = j
                }
            }
        }
    }
}

package adreno.turneler.client

import adreno.turneler.navigation.IceTerrain
import adreno.turneler.navigation.IcerRoute
import adreno.turneler.navigation.Point2
import adreno.turneler.navigation.IceVolume
import adreno.turneler.navigation.PadAim
import kotlin.math.*

/** Published at tick boundaries. The map never calls the solver, even in a paused screen. */
data class MapReading(
    val terrain: IceTerrain,
    val speed: Double,
    val route: IcerRoute? = null,
    val progress: Double = 0.0,
    val trajectory: List<Point2> = emptyList(),
    val volume: IceVolume? = null,
    val altitude: Double = 0.0,
    val velocity: Point2 = Point2.ZERO,
    val bow: Double = 0.0,
    val levels: List<Double> = emptyList(),
    val steps: List<PadAim> = emptyList(),
    val probes: List<PadAim> = emptyList(),
    val rejected: List<PadAim> = emptyList(),
    val checkedCount: Int = 0,
    val rejectedCount: Int = 0,
    val limited: Boolean = false,
    val palette: MapPalette? = null,
) {
    val bend = MinimapView.bend(route, progress)
    val radius = MinimapView.radius(speed, bend)
}

/** World X/Z to screen right/down. Yaw is the player's view in radians, independent of boat slip. */
class MinimapView(val centre: Point2, yaw: Double, val radius: Double, val pixels: Int) {
    private val up = Point2.facing(yaw)
    private val right = up.normal()
    private val half = pixels * 0.5
    val scale = half / radius
    val across = right * (1.0 / scale)
    val down = up * (-1.0 / scale)

    fun project(point: Point2): Point2 {
        val delta = point - centre
        return Point2(half + delta.dot(right) * scale, half - delta.dot(up) * scale)
    }

    fun world(x: Double, y: Double) = centre + across * (x - half) + down * (y - half)

    companion object {
        // Fixed display range, independent of the route search and the driver's braking profile.
        const val MAX_RADIUS = 24.0

        /** Integrate unsigned direction changes so opposing turns in an S never cancel. */
        fun bend(route: IcerRoute?, progress: Double): Double {
            if (route == null) return 0.0
            val start = progress.coerceIn(0.0, route.length)
            val stop = min(route.length, start + MAX_RADIUS)
            var heading = route.tangent(start)
            var result = 0.0
            var s = start
            while (s < stop) {
                val next = min(stop, s + 0.5)
                val direction = route.tangent(next)
                val weight = 1.0 - ((next + s) * 0.5 - start) / MAX_RADIUS
                result += abs(heading.angleTo(direction)) * weight
                heading = direction
                s = next
            }
            return result
        }

        /** Independent monotone responses to blocks/second and weighted radians. */
        fun radius(speed: Double, bend: Double): Double {
            val v = speed.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
            val angle = bend.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
            return 3.0 + (1.0 + (MAX_RADIUS - 4.0) * (v / (24.0 + v))) / (1.0 + angle * .35)
        }
    }
}

/** Exact critically damped response. A new curve changes acceleration without snapping the view. */
class MapLens(initial: Double) {
    var radius = initial
        private set
    private var velocity = 0.0

    fun step(target: Double, seconds: Double): Double {
        val dt = seconds.coerceIn(0.0, 0.035)
        val rate = 16.0
        val gap = radius - target
        val impulse = velocity + rate * gap
        val decay = exp(-rate * dt)
        radius = target + (gap + impulse * dt) * decay
        velocity = (velocity - rate * impulse * dt) * decay
        return radius
    }
}

/** The two cards are dragged together. Reserve the trial rows even while they are folded. */
class HudLayout(screenWidth: Int, screenHeight: Int, map: Boolean, guiScale: Int = 1) {
    private val room = ease(min((screenWidth - 640) / 200.0, (screenHeight - 320) / 120.0))
    fun spacing(tight: Int, wide: Int) = mixPixel(tight, wide, room)
    val cardWidth = spacing(164, 211)
    val top = spacing(80, 101)
    val details = spacing(58, 68)
    val side = top + details + spacing(5, 12)
    val offset = cardWidth + 5
    private val total = offset + side
    // Use native text size where there is room and keep at least one physical pixel elsewhere.
    private val density = max(1.0 / guiScale, min(1.0, screenWidth / 580.0))
    private val fullHeight = if (map) side + 24 else top + details
    val scale = minOf(density, screenHeight.toDouble() / fullHeight, screenWidth.toDouble() / total)
    val card = (cardWidth * scale).roundToInt()
    val height = (fullHeight * scale).roundToInt()
    val mapLeft = (offset * scale).roundToInt()
    val mapSize = if (map) (total * scale).roundToInt() - mapLeft else 0
    val width = if (mapSize > 0) mapLeft + mapSize else card
    val mapHeight = if (mapSize > 0) height else 0
    private val maxX = screenWidth - width
    private val maxY = screenHeight - height

    fun placed(x: Int, y: Int) = intArrayOf(x.coerceIn(0, maxX), y.coerceIn(0, maxY))
}

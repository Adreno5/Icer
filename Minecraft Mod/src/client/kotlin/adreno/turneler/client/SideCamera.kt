package adreno.turneler.client

import adreno.turneler.navigation.Point2
import kotlin.math.*

/** Right on screen is the direction of travel. The camera never swaps shoulders at a bend. */
data class SideView(
    val centre: Point2, val y: Double, val axis: Point2, val pitch: Double,
    val radius: Double, val size: Int, val boat: Point2, val bottom: Double, val reveal: Int = 96,
) {
    private val into = axis.normal() * -1.0
    private val half = size * .5
    private val sine = sin(pitch)
    private val cosine = cos(pitch)
    private val distance = radius * 2.65
    val scale = half / radius

    fun lateral(x: Double, z: Double) = (x - centre.x) * into.x + (z - centre.z) * into.z
    fun project(x: Double, h: Double, z: Double, result: ScreenVertex): ScreenVertex {
        val side = lateral(x, z)
        val vertical = h - y
        val depth = distance + side * cosine - vertical * sine
        val inverse = 1.0 / max(.01, depth)
        val factor = distance * scale * inverse
        result.x = half + ((x - centre.x) * axis.x + (z - centre.z) * axis.z) * factor
        result.y = half - (vertical * cosine + side * sine) * factor
        result.inverse = inverse
        return result
    }

    fun project(p: Point2, y: Double) = project(p.x, y, p.z, ScreenVertex()).point()
}

class ScreenVertex(var x: Double = 0.0, var y: Double = 0.0, var inverse: Double = 0.0,
                   var u: Double = 0.0, var v: Double = 0.0) {
    fun point() = Point2(x, y)
}

class SideCamera {
    private var axis: MapLens? = null
    private var range: MapLens? = null
    private var pitch: MapLens? = null
    private var lift: MapLens? = null
    private var lead: MapLens? = null
    private var last: Point2? = null
    private var probes: List<*>? = null
    private var probeCount = 0.0

    fun reset() {
        last = null
        axis = null
        range = null
        pitch = null
        lift = null
        lead = null
        probes = null
        probeCount = 0.0
    }

    fun frame(data: MapReading, boat: Point2, y: Double, seconds: Double, pixels: Int): SideView {
        if (last?.let { (it - boat).lengthSquared() > 64.0 } == true) reset()
        last = boat
        val initial = Point2.facing(data.bow)
        val guide = data.trajectory.getOrNull(min(10, data.trajectory.lastIndex.coerceAtLeast(0)))
            ?: data.steps.getOrNull(min(3, data.steps.lastIndex.coerceAtLeast(0)))
                ?.p ?: data.route?.point(min(data.route.length, data.progress + data.radius * .55))
        val current = axis?.let { Point2.facing(it.radius) } ?: initial
        // At rest hold the last side. Spinning the bow for a counter-steer must not rotate the map.
        val drift = if (data.speed > .45) data.velocity.unit(current) else current
        val direction = guide?.let { (it - boat).unit(drift) } ?: drift
        val heading = (drift * .72 + direction * .28).unit(drift)
        val angle = axis ?: MapLens(atan2(-heading.x, heading.z)).also { axis = it }
        val turn = Point2.facing(angle.radius).angleTo(heading)
        val facing = Point2.facing(angle.step(angle.radius + turn.coerceIn(-.48, .48), seconds))
        var change = 0.0
        var advance = 0.0
        var obscured = 0.0
        val reach = max(5.0, data.radius)
        fun inspect(p: Point2, height: Double) {
            val delta = p - boat
            if (delta.lengthSquared() > reach * reach || delta.dot(facing) < -1.0) return
            val dh = height - y
            if (abs(dh) > abs(change)) {
                change = dh
                advance = abs(delta.dot(facing))
            }
            // Elevate only if depth along the route is foreshortened in the current side view.
            val lateral = abs(delta.cross(facing))
            val forward = abs(delta.dot(facing))
            obscured = max(obscured, ((lateral - .75 * forward - .55) / (reach * .4)).coerceIn(0.0, 1.0))
        }
        for (i in 0 until min(28, data.trajectory.size))
            inspect(data.trajectory[i], data.levels.getOrNull(i) ?: data.altitude)
        for (i in 0 until min(18, data.steps.size)) inspect(data.steps[i].p, data.steps[i].y)
        data.route?.let { line ->
            for (i in 1..6) inspect(line.point(min(line.length, data.progress + reach * i / 6)), data.altitude)
        }
        if (data.steps.isEmpty() && data.levels.isEmpty() && data.volume != null) {
            for (i in 1..min(8, reach.toInt())) {
                val p = boat + facing * i.toDouble()
                val x = floor(p.x).toInt()
                val z = floor(p.z).toInt()
                if (data.volume.ice(x, y.roundToInt(), z)) continue
                val below = data.volume.below(x, z, y) ?: continue
                if (below >= y - 6.0) inspect(p, below.toDouble())
            }
        }
        val height = abs(change)
        val relief = (height / 2).coerceIn(0.0, 1.0)
        val target = max(data.radius * (1.0 - .16 * relief), max(height * .73 + 1.4, advance * .84 + .5))
            .coerceIn(3.3, MinimapView.MAX_RADIUS)
        val radius = (range ?: MapLens(target).also { range = it }).step(target, seconds)
        val degrees = 10.0 + 46.0 * obscured
        val tilt = (pitch ?: MapLens(degrees).also { pitch = it }).step(degrees, seconds)
        val ahead = radius * (.06 + .23 * data.speed.coerceIn(0.0, 24.0) / 24 + relief * .07)
        val offset = (lead ?: MapLens(ahead).also { lead = it }).step(ahead, seconds)
        val vertical = change * .42 + .22
        val focus = (lift ?: MapLens(vertical).also { lift = it }).step(vertical, seconds)
        if (data.probes !== probes) {
            probes = data.probes
            probeCount = 8.0
        }
        probeCount = min(96.0, probeCount + seconds.coerceIn(.0, .05) * 480)
        return SideView(boat + facing * offset, y + focus, facing, Math.toRadians(tilt), radius, pixels, boat, y,
            probeCount.toInt())
    }
}

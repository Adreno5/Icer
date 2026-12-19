package adreno.turneler.client

import adreno.turneler.navigation.IceTerrain
import adreno.turneler.navigation.Point2
import kotlin.math.*

/** One reusable ARGB tile for the HUD. No graphics resources or live world access here. */
internal class MinimapImage {
    val size = 256
    val pixels = IntArray(size * size)
    private val raster = MapRaster(size, pixels)
    private val road = RouteStroke()
    private val drift = RouteStroke()
    private var marker = Phase()
    private val half = size * 0.5
    private val centre = Point2(half, half)
    private val rim = 0xFF0A1C2B.toInt()
    private val obstacle = 0xFFFFB067.toInt()
    private val outline = 0xFFF06B35.toInt()
    private val grid = IntArray(17) { blend(0xFF365876.toInt(), 0xFF6493B8.toInt(), it / 16.0) }
    private val seam = IntArray(17) { blend(0xFF536677.toInt(), 0xFFB1C5D2.toInt(), it / 16.0) }
    private var arrow: Point2? = null
    private var direction = Point2.ZERO

    fun clear() {
        raster.clear()
        road.settle(false)
        drift.settle(false)
        arrow = null
        marker = Phase()
    }

    fun render3d(view: SideView, data: MapReading) = render3d(view, data, null)

    internal fun render3d(view: SideView, data: MapReading, assets: MapAssets?) {
        raster.draw(view, data, assets)
        val blue = 0xFF53C9FF.toInt()
        val green = 0xFF5BEEAD.toInt()
        fun segment(a: Point2, b: Point2, width: Double, color: Int) {
            line(a, b, width + 1.1, rim)
            line(a, b, width, color)
        }
        fun probe(mark: adreno.turneler.navigation.PadAim, color: Int) {
            val p = view.project(mark.p, mark.y + .18)
            line(p, p, 1.65, color)
        }
        for (p in data.probes) probe(p, 0xFFFFD060.toInt())
        for (p in data.rejected) probe(p, 0xFFFF6962.toInt())
        val route = data.route
        if (route != null) {
            var s = data.progress
            val stop = min(route.length, s + 2 * view.radius)
            var p = view.project(route.point(s), data.altitude + .07)
            while (s < stop) {
                s = min(stop, s + .5)
                val q = view.project(route.point(s), data.altitude + .07)
                segment(p, q, 2.0, green)
                p = q
            }
        }
        for (i in 1 until data.steps.size) {
            val a = data.steps[i - 1]
            val b = data.steps[i]
            if (abs(a.y - b.y) > .01) {
                probe(b, green)
                continue
            }
            segment(view.project(a.p, a.y + .07), view.project(b.p, b.y + .07), 2.0, green)
        }
        for (i in 1 until data.trajectory.size) {
            val a = data.trajectory[i - 1]
            val b = data.trajectory[i]
            if ((b - view.boat).lengthSquared() < .85) continue
            val p = view.project(a, (data.levels.getOrNull(i - 1) ?: data.altitude) + .22)
            val q = view.project(b, (data.levels.getOrNull(i) ?: data.altitude) + .22)
            segment(p, q, 1.35, blue)
        }
        val centre = view.project(view.boat, view.bottom + .76)
        val under = view.project(view.boat, view.bottom + .63)
        val w = if (assets == null) 4.0 else 2.0
        segment(centre - Point2(w * 2, 0.0), under, 1.4, -1)
        segment(centre + Point2(w * 2, 0.0), under, 1.4, -1)
    }

    fun render(view: MinimapView, data: MapReading, dt: Double) {
        terrain(view, data.terrain)
        outlineObstacles()
        val route = data.route
        road.replace(route?.points.orEmpty(), route?.vertexAt(data.progress) ?: 0.0)
        drift.replace(data.trajectory)
        trace(road, view, data.terrain, dt, 3.5, 0xFF53F2A9.toInt())
        trace(drift, view, data.terrain, dt, 1.55, 0xFF3BAFFF.toInt())
        // Aim along the same branch even when a nearby arm of a hairpin is closer.
        val s = route?.project(view.centre, data.progress, data.speed / 20)?.s ?: 0.0
        val ahead = s + view.radius * 0.59
        val active = route != null && ahead < route.length && data.trajectory.isNotEmpty()
        if (active) {
            arrow = route.point(ahead)
            direction = route.tangent(ahead)
        }
        val fold = marker.step(active, dt, 0.16)
        val tip = arrow
        if (fold > 0 && tip != null && data.terrain.clear(tip, tip) && data.terrain.touchesIce(tip)) {
            val p = view.project(tip)
            val axis = (view.project(tip + direction) - p).unit()
            val wing = axis.normal() * (8 * fold + 2 * stretch(fold))
            val base = p - axis * (6 * fold)
            val front = p + axis * (3 * fold)
            for (i in 0..1) {
                val width = (if (i == 0) 4.2 else 2.1) * fold
                val color = if (i == 0) rim else -1
                line(base + wing, front, width, color)
                line(base - wing, front, width, color)
            }
        }
        player()
    }

    private fun terrain(view: MinimapView, terrain: IceTerrain) {
        val dx = view.across.x
        val dz = view.across.z
        val scale = view.scale
        for (y in 0 until size) {
            val first = view.world(0.5, y + 0.5)
            var x = first.x
            var z = first.z
            var i = y * size
            for (u in 0 until size) {
                val bx = floor(x).toInt()
                val bz = floor(z).toInt()
                val fx = x - bx
                val fz = z - bz
                val edge = min(min(fx, 1 - fx), min(fz, 1 - fz)) * scale
                val color = when {
                    !terrain.knownCell(bx, bz) -> if ((bx + bz) and 1 == 0) 0xFF12161E.toInt() else 0xFF171C24.toInt()
                    terrain.obstacleAt(x, z) -> obstacle
                    terrain.iceBlock(bx, bz) -> grid[min(16, (edge * 11).toInt())]
                    terrain.seamAt(bx, bz) -> seam[min(16, (edge * 11).toInt())]
                    else -> 0xFF1E2A36.toInt()
                }
                pixels[i++] = color
                x += dx
                z += dz
            }
        }
    }

    /** Keep narrow fence posts legible at the widest field of view. Only the rim is enlarged. */
    private fun outlineObstacles() {
        for (i in pixels.indices) {
            if (pixels[i] != obstacle) continue
            val x = i % size
            val y = i / size
            if (x > 0 && x < size - 1 && y > 0 && y < size - 1 &&
                pixels[i - 1] == obstacle && pixels[i + 1] == obstacle &&
                pixels[i - size] == obstacle && pixels[i + size] == obstacle) continue
            for (row in max(0, y - 2)..min(size - 1, y + 2)) {
                for (col in max(0, x - 2)..min(size - 1, x + 2)) {
                    val j = row * size + col
                    if (pixels[j] != obstacle) pixels[j] = outline
                }
            }
        }
    }

    private fun trace(stroke: RouteStroke, view: MinimapView, terrain: IceTerrain, dt: Double,
                      width: Double, color: Int) {
        stroke.draw(1.0) { points, trim, to ->
            val start = trim
            val end = trim + to * (points.lastIndex - trim)
            for (i in floor(start).toInt() until ceil(end).toInt()) {
                val p = points[i]
                val delta = points[i + 1] - p
                val a = p + delta * max(0.0, start - i)
                val b = p + delta * min(1.0, end - i)
                if (!terrain.clear(a, b) || !terrain.supportedSweep(a, b)) continue
                line(view.project(a), view.project(b), width, color)
            }
        }
    }

    /** Distance to a capped line segment, with a one-pixel coverage band on each edge. */
    private fun line(a: Point2, b: Point2, width: Double, color: Int) {
        val d = b - a
        val inv = 1.0 / max(1e-12, d.lengthSquared())
        val r = width + 0.5
        val x0 = max(0, floor(min(a.x, b.x) - r).toInt())
        val x1 = min(size - 1, ceil(max(a.x, b.x) + r).toInt())
        val y0 = max(0, floor(min(a.z, b.z) - r).toInt())
        val y1 = min(size - 1, ceil(max(a.z, b.z) + r).toInt())
        for (y in y0..y1) for (x in x0..x1) {
            val dx = x + 0.5 - a.x
            val dy = y + 0.5 - a.z
            val t = ((dx * d.x + dy * d.z) * inv).coerceIn(0.0, 1.0)
            val ex = dx - t * d.x
            val ey = dy - t * d.z
            val squared = ex * ex + ey * ey
            if (squared >= r * r) continue
            val i = y * size + x
            pixels[i] = if (squared <= (r - 1) * (r - 1)) color
                else blend(pixels[i], color, r - sqrt(squared))
        }
    }

    /** Two facets and a notch keep the player distinguishable from the route chevron. */
    private fun player() {
        for (y in -20..16) for (x in -16..15) {
            val across = abs(x + 0.5)
            val down = y + 0.5
            val edge = min((down + 15) * 0.43 - across, 6 + across * 0.44 - down)
            val color = when {
                edge < -2.4 -> continue
                edge < 0 -> rim
                x < 0 -> -1
                else -> 0xFFB5ECFF.toInt()
            }
            pixels[(centre.z.toInt() + y) * size + centre.x.toInt() + x] = color
        }
    }
}

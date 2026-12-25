package adreno.turneler.client

import adreno.turneler.navigation.*
import kotlin.math.*

internal class MapSkin(val width: Int, val height: Int, val pixels: IntArray) {
    fun sample(u: Double, v: Double): Int {
        val x = (u * width).toInt().coerceIn(0, width - 1)
        val y = (v * height).toInt().coerceIn(0, height - 1)
        return pixels[y * width + x]
    }
}

internal data class HullVertex(val x: Double, val y: Double, val z: Double, val u: Double, val v: Double)
internal class MapAssets(val skin: List<MapSkin>, val boat: MapSkin, val mesh: List<HullVertex>)

/** Test-only reference for headless image checks.
 * No additional world camera, chunk render or change to Minecraft's main view. */
internal class MapRaster(val size: Int, val pixels: IntArray) {
    private val depth = DoubleArray(size * size)
    private val corners = Array(8) { ScreenVertex() }
    private val palette = intArrayOf(0xFF9BBCEF.toInt(), 0xFF689CEA.toInt(), 0xFF397FE6.toInt(),
        0xFF48DFE7.toInt(), 0xFFFF8247.toInt(), 0xFF65778A.toInt(), 0xFFF1A263.toInt())
    private var geometry: List<MapBlock> = emptyList()
    private var last: MapReading? = null
    private var span = 0
    private val background = IntArray(size) { blend(0xFF142537.toInt(), 0xFF253D51.toInt(), it.toDouble() / size) }

    fun clear() {
        last = null
        geometry = emptyList()
    }

    private fun shade(color: Int, light: Int) = 0xFF000000.toInt() or
        ((((color and 0xFF00FF) * light) ushr 8) and 0xFF00FF) or
        ((((color and 0x00FF00) * light) ushr 8) and 0x00FF00)

    private fun triangle(a: ScreenVertex, b: ScreenVertex, c: ScreenVertex,
                         skin: MapSkin?, color: Int, light: Int, material: Int) {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val ex = c.x - a.x
        val ey = c.y - a.y
        val det = dx * ey - dy * ex
        if (abs(det) < .005) return
        val left = max(0, floor(min(a.x, min(b.x, c.x))).toInt())
        val right = min(size - 1, ceil(max(a.x, max(b.x, c.x))).toInt())
        val top = max(0, floor(min(a.y, min(b.y, c.y))).toInt())
        val bottom = min(size - 1, ceil(max(a.y, max(b.y, c.y))).toInt())
        if (left > right || top > bottom) return
        val du = ey / det
        val dv = -dy / det
        for (row in top..bottom) {
            val y = row + .5 - a.y
            var u = (left + .5 - a.x) * du - y * ex / det
            var v = (left + .5 - a.x) * dv + y * dx / det
            var index = row * size + left
            for (col in left..right) {
                val w = 1 - u - v
                if (u >= -1e-7 && v >= -1e-7 && w >= -1e-7) {
                    val z = a.inverse * w + b.inverse * u + c.inverse * v
                    if (z > depth[index]) {
                        val s = (w * a.inverse * a.u + u * b.inverse * b.u + v * c.inverse * c.u) / z
                        val t = (w * a.inverse * a.v + u * b.inverse * b.v + v * c.inverse * c.v) / z
                        var ink = skin?.sample(s, t) ?: color
                        if (material in MapGeometry.WATER..MapGeometry.DOWN || material == MapGeometry.WALL)
                            ink = blend(ink, color, .72)
                        val edge = material >= 0 && (min(s, t) < .025 || max(s, t) > .975)
                        if (material >= 0 || (ink ushr 24) > 0) {
                            pixels[index] = shade(ink, if (edge) light * 3 / 4 else light)
                            depth[index] = z
                        }
                    }
                }
                u += du
                v += dv
                index++
            }
        }
    }

    private fun face(i: Int, j: Int, k: Int, l: Int, texture: MapSkin?, paint: Int, light: Int) {
        val a = corners[i]; val b = corners[j]; val c = corners[k]; val d = corners[l]
        a.u = 0.0; a.v = 0.0
        b.u = 1.0; b.v = 0.0
        c.u = 1.0; c.v = 1.0
        d.u = 0.0; d.v = 1.0
        triangle(a, b, c, texture, palette[paint], light, paint)
        triangle(a, c, d, texture, palette[paint], light, paint)
    }

    private fun block(view: SideView, b: MapBlock, texture: MapSkin?) {
        val x = (b.x0 + b.x1) / 2
        val z = (b.z0 + b.z1) / 2
        val side = view.lateral(x, z)
        val along = (x - view.centre.x) * view.axis.x + (z - view.centre.z) * view.axis.z
        if (abs(side) > view.radius * 1.15 || abs(along) > view.radius + 1 + side / 2.65) return
        // Slice away the camera-side bank at a low angle. Keep the lip by the boat,
        // the far bank, collision posts and all supports on the selected branch.
        val away = side - view.lateral(view.boat.x, view.boat.z)
        if (away < -1.75 && b.top > view.bottom + .05 && b.paint == MapGeometry.WALL) return
        if (away < -1.3 && b.top - view.y > .65) return
        for (i in 0..7) {
            view.project(if (i and 1 == 0) b.x0 else b.x1, if (i < 4) b.top else b.bottom,
                if (i and 2 == 0) b.z0 else b.z1, corners[i])
        }
        val p = b.paint
        val eyeX = view.centre.x - view.axis.z * 2.65 * view.radius * cos(view.pitch)
        val eyeZ = view.centre.z + view.axis.x * 2.65 * view.radius * cos(view.pitch)
        if (eyeZ < b.z0) face(0, 1, 5, 4, texture, p, 192)
        if (eyeZ > b.z1) face(3, 2, 6, 7, texture, p, 192)
        if (eyeX < b.x0) face(2, 0, 4, 6, texture, p, 158)
        if (eyeX > b.x1) face(1, 3, 7, 5, texture, p, 158)
        face(0, 1, 3, 2, texture, p, 256)
    }

    private fun boat(view: SideView, angle: Double, assets: MapAssets) {
        val dx = -sin(angle)
        val dz = cos(angle)
        for (i in assets.mesh.indices) {
            val vertex = assets.mesh[i]
            val a = view.project(view.boat.x + vertex.x * dz + vertex.z * dx,
                view.bottom + vertex.y, view.boat.z + vertex.z * dz - vertex.x * dx, corners[i % 3])
            a.u = vertex.u
            a.v = vertex.v
            if (i % 3 == 2) triangle(corners[0], corners[1], corners[2], assets.boat, -1, 256, -1)
        }
    }

    fun draw(view: SideView, data: MapReading, assets: MapAssets?) {
        val radius = ceil(view.radius).toInt()
        if (last !== data || span != radius) {
            span = radius
            geometry = MapGeometry.collect(data, view.boat, radius + 1.0)
            last = data
        }
        depth.fill(0.0)
        for (i in 0 until size) pixels.fill(background[i], i * size, i * size + size)
        for (b in geometry) block(view, b, assets?.skin?.getOrNull(b.paint))
        // The hull must remain readable behind a near lip. Occlusion is local to the HUD.
        depth.fill(0.0)
        if (assets != null) boat(view, data.bow, assets)
    }
}

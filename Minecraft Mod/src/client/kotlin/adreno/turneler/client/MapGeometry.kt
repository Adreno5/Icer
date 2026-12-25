package adreno.turneler.client

import adreno.turneler.navigation.*
import kotlin.math.*

/** A visibility cut for the HUD only. Neither route nor collision queries use this copy. */
data class MapBlock(val x0: Double, val z0: Double, val x1: Double, val z1: Double,
                    val bottom: Double, val top: Double, val paint: Int, val model: Int = 0)

/** Client-only display metadata. Common ice and dirt need no entries. Allocate just
 * the horizontal planes containing other models instead of a second dense volume. */
class MapPalette(private val xs: IntRange, private val ys: IntRange, private val zs: IntRange) {
    private val width = zs.last - zs.first + 1
    private val planes = arrayOfNulls<IntArray>(ys.last - ys.first + 1)
    private fun index(x: Int, z: Int) = (x - xs.first) * width + z - zs.first

    fun put(x: Int, y: Int, z: Int, model: Int) {
        val i = y - ys.first
        val plane = planes[i] ?: IntArray((xs.last - xs.first + 1) * width).also { planes[i] = it }
        plane[index(x, z)] = model
    }

    fun get(x: Int, y: Int, z: Int) = if (x !in xs || z !in zs || y !in ys) 0
        else planes[y - ys.first]?.get(index(x, z)) ?: 0

    companion object { const val PACKED = -1 }
}

object MapGeometry {
    const val ICE = 0
    const val BLUE = 1
    const val WATER = 2
    const val UP = 3
    const val DOWN = 4
    const val FLOOR = 5
    const val WALL = 6
    const val PACKED = 7
    const val WEB = 8
    const val MODEL = 9

    /** Retain riding surfaces and shapes in the hull band. Never include roofs, full
     * stacks of rock, or unrelated floors directly over a lower branch. */
    fun collect(data: MapReading, centre: Point2, radius: Double): List<MapBlock> {
        val field = data.volume ?: return emptyList()
        val boxes = ArrayList<MapBlock>()
        val base = data.altitude
        val span = ceil(radius * 1.48 + 1).toInt()
        val cx = floor(centre.x).toInt()
        val cz = floor(centre.z).toInt()
        val course = data.steps.take(40)
        val low = floor(min(base, min(data.levels.minOrNull() ?: base, course.minOfOrNull { it.y } ?: base))).toInt()
        val high = ceil(max(base, max(data.levels.maxOrNull() ?: base, course.maxOfOrNull { it.y } ?: base))).toInt()
        val minY = max(low - 2, floor(base - 32).toInt())
        val maxY = min(high, ceil(base + 8).toInt())
        for (x in cx - span..cx + span) for (z in cz - span..cz + span) {
            val px = x.toDouble()
            val pz = z.toDouble()
            var height = base
            var nearest = 16.0
            for (p in course) {
                val dx = px + .5 - p.p.x
                val dz = pz + .5 - p.p.z
                val dist = dx * dx + dz * dz
                if (dist < nearest) {
                    nearest = dist
                    height = p.y
                }
            }
            if (course.isEmpty() && data.levels.isNotEmpty()) {
                for (i in 0 until min(data.trajectory.size, data.levels.size) step 2) {
                    val dx = px + .5 - data.trajectory[i].x
                    val dz = pz + .5 - data.trajectory[i].z
                    val dist = dx * dx + dz * dz
                    if (dist < nearest) {
                        nearest = dist
                        height = data.levels[i]
                    }
                }
            }
            var support = false
            for (wy in field.websAt(x, z)) {
                if (wy < height + field.hullHeight && wy + 1 > height)
                    boxes.add(MapBlock(px, pz, px + 1, pz + 1, wy.toDouble(), wy + 1.0, WEB,
                        data.palette?.get(x, wy, z) ?: 0))
            }
            val first = min(maxY, floor(height + .55).toInt())
            val floorY = max(minY - 5, first - 8)
            for (by in first downTo floorY) {
                val f = field.solid(x, by, z)
                val water = field.water(x, by, z)
                if (water != null && water.openTop && by + water.height < height + 1.1) {
                    val paint = if (water.bubble == 0) WATER else if (water.bubble > 0) UP else DOWN
                    boxes.add(MapBlock(px, pz, px + 1, pz + 1, by.toDouble(), by + water.height.toDouble(), paint))
                    support = true
                    break
                }
                if (f == 0f) continue
                val obstacle = by + 1 > height + 1e-6
                val model = data.palette?.get(x, by, z) ?: 0
                val paint = when {
                    model == MapPalette.PACKED -> PACKED
                    obstacle -> WALL
                    f > .985f -> BLUE
                    f > 0f -> ICE
                    by + 1 < height - 1.25 -> break
                    else -> FLOOR
                }
                val top = if (obstacle) min(by + 1.0, height + field.hullHeight + .09) else by + 1.0
                boxes.add(MapBlock(px, pz, px + 1, pz + 1, by.toDouble(), top, paint, model.coerceAtLeast(0)))
                support = true
                break
            }
            var lastModelY = Int.MIN_VALUE
            for (b in field.boxesAt(x, z)) {
                if (b.bottom >= height + field.hullHeight || b.top < height - .75) continue
                val face = b.base
                if (floor(face.minX).toInt() != x || floor(face.minZ).toInt() != z) continue
                val paint = if (b.top > height + 1e-6) WALL else FLOOR
                val by = floor(b.bottom).toInt()
                val model = data.palette?.get(x, by, z) ?: 0
                if (model > 0) {
                    // One baked model can contribute many collision boxes.
                    if (by != lastModelY && (paint == WALL || !support)) {
                        boxes.add(MapBlock(px, pz, px + 1, pz + 1, by.toDouble(), b.top, paint, model))
                        lastModelY = by
                    }
                    continue
                }
                if (paint == WALL || !support)
                    boxes.add(MapBlock(face.minX, face.minZ, face.maxX, face.maxZ, b.bottom,
                        min(b.top, height + field.hullHeight + .09), paint))
            }
        }
        return boxes
    }
}

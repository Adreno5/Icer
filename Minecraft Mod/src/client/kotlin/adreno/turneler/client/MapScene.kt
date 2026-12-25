package adreno.turneler.client

import adreno.turneler.navigation.*
import kotlin.math.*

data class MapSurface(val box: MapBlock, val sides: Int)

/** Reuse the visible floor across camera interpolation and ordinary flat driving ticks. */
class MapScene {
    private var source: MapReading? = null
    private var centre = Point2.ZERO
    private var range = 0.0
    private var batches = emptyMap<Int, List<MapSurface>>()

    fun surfaces(data: MapReading, view: SideView): Map<Int, List<MapSurface>> {
        val old = source
        val delta = view.centre - centre
        if (old != null && data.volume === old.volume && data.palette === old.palette && data.altitude == old.altitude &&
            (old === data || data.steps.isEmpty() && old.steps.isEmpty()) &&
            delta.length() + view.radius <= range && view.radius * 2 + 4 >= range) return batches
        source = data
        range = ceil(view.radius) + 4
        centre = view.centre
        val boxes = MapGeometry.collect(data, centre, range)
        val radius = ceil(range * 1.48 + 1).toInt() + 2
        val stride = radius * 2 + 1
        val x0 = floor(centre.x).toInt() - radius
        val z0 = floor(centre.z).toInt() - radius
        val filled = arrayOfNulls<MapBlock>(stride * stride)
        fun index(b: MapBlock) = (floor(b.x0).toInt() - x0) * stride + floor(b.z0).toInt() - z0
        fun cube(b: MapBlock) = b.model == 0 && b.paint != MapGeometry.WEB && b.x1 - b.x0 == 1.0 && b.z1 - b.z0 == 1.0
        for (box in boxes) if (cube(box)) filled[index(box)] = box
        val offsets = intArrayOf(-1, 1, -stride, stride)
        val next = linkedMapOf<Int, MutableList<MapSurface>>()
        for (box in boxes) {
            var sides = 15
            if (cube(box)) for (i in offsets.indices) {
                val other = filled[index(box) + offsets[i]] ?: continue
                if (other.top >= box.top && other.bottom <= box.bottom) sides = sides xor (1 shl i)
            }
            val group = if (box.model > 0) MapGeometry.MODEL else box.paint
            next.getOrPut(group) { ArrayList() }.add(MapSurface(box, sides))
        }
        batches = next
        return next
    }
}

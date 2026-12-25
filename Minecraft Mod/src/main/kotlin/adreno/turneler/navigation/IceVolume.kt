package adreno.turneler.navigation

import adreno.turneler.navigation.IceTerrain.Companion.clipAxis
import kotlin.math.*

/** One copied shape in world coordinates. A block can have different movement and ground shapes. */
data class HullBox(val base: IceObstacle, val bottom: Double, val top: Double) {
    init { require(bottom < top && base.minX < base.maxX && base.minZ < base.maxZ) }
    fun intersects(y: Double, height: Double) = top > y + FACE_EPS && bottom < y + height - FACE_EPS
}

private const val FACE_EPS = 1.0e-7
private data class GroundBlock(val y: Int, val friction: Float, val parts: List<HullBox>)
data class IcePad(val x: Int, val y: Int, val z: Int) {
    val centre get() = Point2(x + 0.5, z + 0.5)
}

data class GroundSample(val ice: Boolean, val friction: Double, val air: Boolean = false, val water: WaterSample? = null) {
    val supported get() = ice || water != null
    val dry get() = !supported && !air
}

/**
 * A bounded copy of loaded columns. Full cubes fit in one signed float (ice positive, other
 * solid negative). Partial shapes are sparse. Solid floors are also obstacles to lower boats.
 * Block Y denotes the bottom of a cube. Pad Y and BoatState.y denote the top / hull bottom.
 */
class IceVolume private constructor(
    private val xs: IntRange, private val ys: IntRange, private val zs: IntRange,
    val hullHeight: Double, private val blocks: FloatArray, private val known: BooleanArray,
    private val shapes: Array<out List<HullBox>?>?, private val floors: Array<out List<GroundBlock>?>?,
    val pads: List<IcePad>, val waterPads: List<IcePad>, private val fluids: Array<WaterCell?>?,
    val hasBubbles: Boolean,
    private val webs: Array<out List<Int>?>?,
) {
    private val stride = zs.last - zs.first + 1
    private val depth = ys.last - ys.first + 1
    private fun column(x: Int, z: Int) = (x - xs.first) * stride + z - zs.first
    private fun index(col: Int, y: Int) = col * depth + y - ys.first

    fun sameGeometry(other: IceVolume) = this === other || xs == other.xs && ys == other.ys && zs == other.zs &&
        hullHeight == other.hullHeight && known.contentEquals(other.known) && blocks.contentEquals(other.blocks) &&
        shapes.contentEquals(other.shapes) && floors.contentEquals(other.floors) && fluids.contentEquals(other.fluids) &&
        webs.contentEquals(other.webs)

    val hasWater get() = fluids != null
    fun solid(x: Int, y: Int, z: Int): Float {
        if (x !in xs || z !in zs || y !in ys) return 0f
        val c = column(x, z)
        return if (known[c]) blocks[index(c, y)] else 0f
    }

    fun boxesAt(x: Int, z: Int): List<HullBox> =
        if (shapes != null && x in xs && z in zs) shapes[column(x, z)].orEmpty() else emptyList()

    fun websAt(x: Int, z: Int): List<Int> =
        if (webs != null && x in xs && z in zs) webs[column(x, z)].orEmpty() else emptyList()

    /** The chord is for routing. Entity block effects follow Y and the two ordered axes. */
    fun avoidsWeb(p: Point2, q: Point2, y: Double, toY: Double = y): Boolean {
        if (webs == null) return true
        val bottom = min(y, toY)
        val top = max(y, toY) + hullHeight
        for (x in max(xs.first, firstCell(min(p.x, q.x)))..min(xs.last, lastCell(max(p.x, q.x))))
            for (z in max(zs.first, firstCell(min(p.z, q.z)))..min(zs.last, lastCell(max(p.z, q.z)))) {
                val cells = webs[column(x, z)] ?: continue
                if (cells.any { it + 1 > bottom + FACE_EPS && it < top - FACE_EPS } &&
                    IceObstacle.tile(x, z).entry(p, q.x - p.x, q.z - p.z) < 1.0) return false
            }
        return true
    }

    fun passable(p: Point2, q: Point2, y: Double) =
        clear(p, q, y) && avoidsBank(p, q, y) && avoidsWeb(p, q, y)

    /** Derive the horizontal projection from the very same tick and shapes used in 3D. */
    fun slice(y: Double, previous: IceTerrain? = null): IceTerrain {
        val builder = IceTerrain.Builder(xs, zs, y)
        val low = floor(y - .001).toInt() - 1
        val high = ceil(y).toInt()
        for (x in xs) for (z in zs) {
            val c = column(x, z)
            if (!known[c]) {
                builder.unknown(x, z)
                continue
            }
            for (by in max(ys.first, low)..min(ys.last, ceil(y + hullHeight).toInt())) {
                val f = blocks[index(c, by)]
                if (f == 0f) continue
                if (by < y && by + 1 > y - .001) {
                    val flush = abs(y - by - 1) <= FACE_EPS
                    builder.floor(x, z, f > 0 && flush, abs(f), flush)
                }
                if (builder.intersectsHull(by.toDouble(), by + 1.0, y + hullHeight))
                    builder.obstacle(IceObstacle(x.toDouble(), z.toDouble(), x + 1.0, z + 1.0))
            }
            if (webs?.get(c)?.any { builder.intersectsHull(it.toDouble(), it + 1.0, y + hullHeight) } == true)
                builder.web(x, z)
            floors?.get(c)?.forEach { block ->
                val parts = block.parts.filter { it.top > y - .001 && it.bottom < y }
                if (parts.isNotEmpty()) builder.contact(x, z, block.friction, parts.map { it.base },
                    block.y != low && block.y != high, parts.filter { abs(it.top - y) <= FACE_EPS }.map { it.base })
            }
            shapes?.get(c)?.forEach { b ->
                if (b.intersects(y, hullHeight) && x == max(xs.first, floor(b.base.minX).toInt()) &&
                    z == max(zs.first, floor(b.base.minZ).toInt())) builder.obstacle(b.base)
            }
        }
        return builder.build(previous)
    }

    fun water(x: Int, y: Int, z: Int): WaterCell? {
        if (fluids == null || x !in xs || z !in zs || y !in ys) return null
        val c = column(x, z)
        return if (known[c]) fluids[index(c, y)] else null
    }

    fun ice(x: Int, y: Int, z: Int) = x in xs && z in zs && y - 1 in ys && known[column(x, z)] &&
        blocks[index(column(x, z), y - 1)] > 0f

    fun below(x: Int, z: Int, y: Double): Int? {
        if (x !in xs || z !in zs) return null
        val c = column(x, z)
        if (!known[c]) return null
        for (i in min(ys.last, ceil(y).toInt() - 2) downTo ys.first) {
            val block = blocks[index(c, i)]
            if (block != 0f) return if (block > 0f) i + 1 else null
        }
        return null
    }

    /** No dry fallback for air. Filter contact parts once per block in vanilla X, Z, Y order. */
    fun sample(p: Point2, y: Double): GroundSample {
        if (hasWater) BoatWater.sample(this, p, y)?.let { return it }
        val x0 = firstCell(p.x)
        val x1 = lastCell(p.x)
        val z0 = firstCell(p.z)
        val z1 = lastCell(p.z)
        val border = if (floors == null) 0 else 1
        val low = floor(y - 0.001).toInt() - 1
        val high = ceil(y).toInt()
        var sum = 0f
        var count = 0
        var ice = false
        for (x in max(x0 - border, xs.first)..min(x1 + border, xs.last)) {
            for (z in max(z0 - border, zs.first)..min(z1 + border, zs.last)) {
                val edge = x !in x0..x1 || z !in z0..z1
                if (x !in x0..x1 && z !in z0..z1) continue
                val c = column(x, z)
                if (!known[c]) continue
                val parts = floors?.get(c)
                for (by in max(low, ys.first)..min(high, ys.last)) {
                    if (edge && (by == low || by == high)) continue
                    val f = blocks[index(c, by)]
                    if (!edge && f != 0f && by < y && by + 1.0 > y - 0.001) {
                        sum += abs(f)
                        count++
                        if (f > 0f && abs(y - by - 1.0) <= FACE_EPS) ice = true
                    }
                    if (parts != null) for (block in parts) {
                        if (block.y == by && block.parts.any { it.top > y - 0.001 && it.bottom < y && it.base.overlaps(p) }) {
                            sum += block.friction
                            count++
                        }
                    }
                }
            }
        }
        return if (count == 0) AIR else GroundSample(ice, (sum / count).toDouble())
    }

    /** Scan all swept columns, including any unknown cell along the way. No invented walls. */
    private inline fun scan(p: Point2, q: Point2, bottom: Double, top: Double,
        visit: (Double, Double, Double, Double, Double, Double) -> Unit): Boolean {
        val x0 = firstCell(min(p.x, q.x))
        val x1 = lastCell(max(p.x, q.x))
        val z0 = firstCell(min(p.z, q.z))
        val z1 = lastCell(max(p.z, q.z))
        if (x0 !in xs || x1 !in xs || z0 !in zs || z1 !in zs ||
            bottom < ys.first - FACE_EPS || top > ys.last + 1.0 + FACE_EPS) return false
        val lo = max(ys.first, floor(bottom + FACE_EPS).toInt())
        val hi = min(ys.last, ceil(top - FACE_EPS).toInt() - 1)
        for (x in x0..x1) for (z in z0..z1) {
            val c = column(x, z)
            if (!known[c]) return false
            for (by in lo..hi) {
                if (blocks[index(c, by)] != 0f) visit(x.toDouble(), z.toDouble(), x + 1.0, z + 1.0, by.toDouble(), by + 1.0)
            }
            val parts = shapes?.get(c) ?: continue
            for (i in parts.indices) {
                val shape = parts[i]
                if (!shape.intersects(bottom, top - bottom)) continue
                val b = shape.base
                visit(b.minX, b.minZ, b.maxX, b.maxZ, shape.bottom, shape.top)
            }
        }
        return true
    }

    fun clear(p: Point2, q: Point2, y: Double): Boolean {
        return scan(p, q, y, y + hullHeight) { x0, z0, x1, z1, _, _ ->
            if (IceObstacle(x0, z0, x1, z1).entry(p, q.x - p.x, q.z - p.z) < 1.0) return false
        }
    }

    fun headroom(p: Point2, y: Double, to: Double): Boolean =
        to >= y && clipY(p, y, to - y) == to - y

    /** Test only the centre against solid non-ice tops at the new Y.
     * Vanilla clips Y before X/Z. Overflight at a higher Y stays legal. */
    fun avoidsBank(p: Point2, q: Point2, y: Double): Boolean {
        val ax = floor(p.x).toInt()
        val az = floor(p.z).toInt()
        val bx = floor(q.x).toInt()
        val bz = floor(q.z).toInt()
        val by = y.roundToInt() - 1
        val integer = abs(y - (by + 1)) <= FACE_EPS
        if (!integer && floors == null) return true
        val edge = if (floors == null) 0 else 1
        for (x in max(xs.first, min(ax, bx) - edge)..min(xs.last, max(ax, bx) + edge))
            for (z in max(zs.first, min(az, bz) - edge)..min(zs.last, max(az, bz) + edge)) {
                if (integer && solid(x, by, z) < 0f && IceObstacle.tile(x, z).crossesCentre(p, q))
                    return false
                val extra = floors?.get(column(x, z)) ?: continue
                for (block in extra) for (box in block.parts) if (abs(y - box.top) <= FACE_EPS &&
                    box.base.crossesCentre(p, q)) return false
            }
        return true
    }

    private fun clipY(p: Point2, y: Double, dy: Double): Double? {
        var delta = dy
        val ok = scan(p, p, min(y, y + dy), max(y, y + dy) + hullHeight) { x0, z0, x1, z1, bottom, top ->
            if (p.x + HULL_HALF <= x0 + FACE_EPS || p.x - HULL_HALF >= x1 - FACE_EPS ||
                p.z + HULL_HALF <= z0 + FACE_EPS || p.z - HULL_HALF >= z1 - FACE_EPS) return@scan
            if (top <= y + FACE_EPS) {
                if (dy < 0) delta = max(delta, top - y)
            } else if (bottom >= y + hullHeight - FACE_EPS) {
                if (dy > 0) delta = min(delta, bottom - y - hullHeight)
            } else return null
        }
        return if (ok) delta else null
    }

    private fun horizontal(p: Point2, y: Double, delta: Double, xAxis: Boolean): Double? {
        if (delta == 0.0) return 0.0
        val end = if (xAxis) Point2(p.x + delta, p.z) else Point2(p.x, p.z + delta)
        var result = delta
        val ok = scan(p, end, y, y + hullHeight) { x0, z0, x1, z1, _, _ ->
            result = if (xAxis) clipAxis(p.x, p.z, result, x0, x1, z0, z1)
                else clipAxis(p.z, p.x, result, z0, z1, x0, x1)
        }
        return if (ok) result else null
    }

    /** Entity.move clips Y at the old X/Z, then the larger horizontal axis, X on ties. */
    fun resolve(measured: BoatState, input: BoatInput): BoatState? {
        if (measured.ejected) return null
        val p = measured.position
        val wantedY = if (measured.webbed) measured.vy * .05f else measured.vy
        val dy = clipY(p, measured.y, wantedY) ?: return null
        val y = measured.y + dy
        val moved = IcerPhysics.moveAfterDamping(measured, input)
        val v = if (measured.webbed) moved.velocity * .25 else moved.velocity
        val dx: Double
        val dz: Double
        if (abs(v.x) >= abs(v.z)) {
            dx = horizontal(p, y, v.x, true) ?: return null
            dz = horizontal(Point2(p.x + dx, p.z), y, v.z, false) ?: return null
        } else {
            dz = horizontal(p, y, v.z, false) ?: return null
            dx = horizontal(Point2(p.x, p.z + dz), y, v.x, true) ?: return null
        }
        val actual = dx * dx + dy * dy + dz * dz
        val advance = actual > FACE_EPS || v.lengthSquared() + wantedY * wantedY - actual < FACE_EPS
        val epsilon = 1.0e-5f.toDouble()
        val q = if (advance) Point2(p.x + dx, p.z + dz) else p
        val bottom = if (advance) y else measured.y
        val snagged = if (webs == null) false else {
            val corner = if (abs(v.x) >= abs(v.z)) Point2(q.x, p.z) else Point2(p.x, q.z)
            !avoidsWeb(p, p, measured.y, bottom) || !avoidsWeb(p, corner, bottom) || !avoidsWeb(corner, q, bottom)
        }
        return BoatWater.bubbles(this, moved.copy(position = q, webbed = snagged,
            velocity = if (measured.webbed) Point2.ZERO else Point2(
                if (abs(dx - v.x) < epsilon) v.x else 0.0, if (abs(dz - v.z) < epsilon) v.z else 0.0),
            y = bottom, vy = if (!measured.webbed && dy == wantedY) dy else 0.0, lastYd = wantedY))
    }

    fun measure(state: BoatState, contact: GroundSample = sample(state.position, state.y)): BoatState =
        BoatWater.measure(this, state, contact)

    class Builder(private val xs: IntRange, private val ys: IntRange, private val zs: IntRange,
                  private val hullHeight: Double = 0.5625) {
        private val stride = zs.last - zs.first + 1
        private val depth = ys.last - ys.first + 1
        private val count = (xs.last - xs.first + 1) * stride
        private val known = BooleanArray(count) { true }
        private val blocks = FloatArray(count * depth)
        private var shapes: Array<MutableList<HullBox>?>? = null
        private var floors: Array<MutableList<GroundBlock>?>? = null
        private val pads = ArrayList<IcePad>()
        private var fluids: Array<WaterCell?>? = null
        private val waterPads = ArrayList<IcePad>()
        private var bubbles = false
        private var webs: Array<MutableList<Int>?>? = null
        private var built = false
        private fun column(x: Int, z: Int): Int {
            check(!built)
            require(x in xs && z in zs)
            return (x - xs.first) * stride + z - zs.first
        }
        fun unknown(x: Int, z: Int) { known[column(x, z)] = false }

        fun web(x: Int, y: Int, z: Int) {
            require(y in ys)
            val i = column(x, z)
            val buckets = webs ?: arrayOfNulls<MutableList<Int>>(count).also { webs = it }
            (buckets[i] ?: ArrayList<Int>().also { buckets[i] = it }).add(y)
        }

        fun water(x: Int, y: Int, z: Int, cell: WaterCell = WaterCell()) {
            require(y in ys)
            val i = column(x, z) * depth + y - ys.first
            val cells = fluids ?: arrayOfNulls<WaterCell>(blocks.size).also { fluids = it }
            require(cells[i] == null)
            cells[i] = cell
            if (cell.openTop) waterPads.add(IcePad(x, y + 1, z))
            if (cell.bubble != 0) bubbles = true
        }

        fun block(x: Int, y: Int, z: Int, ice: Boolean = false, friction: Float = if (ice) 0.98f else 0.6f) {
            require(y in ys && friction > 0f && friction.isFinite())
            val i = column(x, z) * depth + y - ys.first
            require(blocks[i] == 0f)
            blocks[i] = if (ice) friction else -friction
            if (ice) pads.add(IcePad(x, y + 1, z))
        }

        fun obstacle(shape: HullBox) {
            check(!built)
            val b = shape.base
            val buckets = shapes ?: arrayOfNulls<MutableList<HullBox>>(count).also { shapes = it }
            for (x in max(xs.first, floor(b.minX).toInt())..min(xs.last, ceil(b.maxX).toInt() - 1))
                for (z in max(zs.first, floor(b.minZ).toInt())..min(zs.last, ceil(b.maxZ).toInt() - 1)) {
                    val i = column(x, z)
                    val rows = buckets[i] ?: ArrayList<HullBox>().also { buckets[i] = it }
                    rows.add(shape)
                }
        }

        fun contact(x: Int, y: Int, z: Int, friction: Float, parts: List<HullBox>) {
            val i = column(x, z)
            val buckets = floors ?: arrayOfNulls<MutableList<GroundBlock>>(count).also { floors = it }
            val rows = buckets[i] ?: ArrayList<GroundBlock>().also { buckets[i] = it }
            rows.add(GroundBlock(y, friction, parts.toList()))
        }

        fun build(previous: IceVolume? = null): IceVolume {
            check(!built)
            built = true
            val field = IceVolume(xs, ys, zs, hullHeight, blocks, known, shapes, floors, pads.toList(),
                waterPads.toList(), fluids, bubbles, webs)
            return if (previous != null && previous.sameGeometry(field)) previous else field
        }
    }

    companion object {
        const val GRAVITY = 0.04
        private val AIR = GroundSample(false, 0.9f.toDouble(), true)
    }
}

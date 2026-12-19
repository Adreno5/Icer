package adreno.turneler.navigation

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Horizontal projection of one actual collision box, in world coordinates. */
data class IceObstacle(val minX: Double, val minZ: Double, val maxX: Double, val maxZ: Double) {
    companion object {
        fun tile(x: Int, z: Int) = IceObstacle(x.toDouble(), z.toDouble(), x + 1.0, z + 1.0)
    }

    /** Block coordinates use floor, so the low edge belongs to this cell, the high edge does not. */
    fun crossesCentre(a: Point2, b: Point2): Boolean {
        if (max(a.x, b.x) < minX || min(a.x, b.x) >= maxX ||
            max(a.z, b.z) < minZ || min(a.z, b.z) >= maxZ) return false
        if (a.x == b.x || a.z == b.z) return true
        fun inside(p: Point2) = p.x >= minX && p.x < maxX && p.z >= minZ && p.z < maxZ
        return inside(a) || inside(b) || entry(a, b.x - a.x, b.z - a.z, 0.0) < 1.0
    }

    fun overlaps(p: Point2): Boolean =
        p.x > minX - HULL_HALF && p.x < maxX + HULL_HALF &&
            p.z > minZ - HULL_HALF && p.z < maxZ + HULL_HALF

    /** Ray vs the open interior of the box expanded by the square boat. Grazing is allowed. */
    fun entry(from: Point2, dx: Double, dz: Double, margin: Double = HULL_HALF): Double {
        var near = 0.0
        var far = Double.POSITIVE_INFINITY
        val x0 = minX - margin - from.x
        val x1 = maxX + margin - from.x
        val z0 = minZ - margin - from.z
        val z1 = maxZ + margin - from.z
        if (dx == 0.0) {
            if (x0 >= 0 || x1 <= 0) return Double.POSITIVE_INFINITY
        } else {
            near = max(near, (if (dx > 0) x0 else x1) / dx)
            far = min(far, (if (dx > 0) x1 else x0) / dx)
        }
        if (dz == 0.0) {
            if (z0 >= 0 || z1 <= 0) return Double.POSITIVE_INFINITY
        } else {
            near = max(near, (if (dz > 0) z0 else z1) / dz)
            far = min(far, (if (dz > 0) z1 else z0) / dz)
        }
        return if (near < far) near else Double.POSITIVE_INFINITY
    }
}

private data class Contact(val friction: Float, val boxes: List<IceObstacle>, val border: Boolean,
                           val flush: List<IceObstacle>)

/**
 * Immutable horizontal slice. Use dense primitive planes for the common full-block floor,
 * and bucket the sparse protruding shapes. There are no level, entity or block references.
 */
class IceTerrain private constructor(
    private val xs: IntRange,
    private val zs: IntRange,
    private val height: Double,
    private val known: BooleanArray,
    private val icy: BooleanArray,
    private val floorFriction: FloatArray,
    private val contacts: Array<out List<Contact>?>?,
    private val walls: Array<out List<IceObstacle>?>?,
    private val webs: BooleanArray?,
    private val banks: BooleanArray?,
) : NavigationEnvironment {
    private val stride = zs.last - zs.first + 1
    private val allKnown = known.all { it }
    private val hasBanks = contacts != null || banks != null
    // Non-ice contacts already contribute real damping. Only compare ice grades
    // when the copied slice actually offers both grades of drivable ice.
    internal val hasFasterIce = icy.indices.any { icy[it] && floorFriction[it] > .9801f } &&
        icy.indices.any { icy[it] && floorFriction[it] <= .9801f }
    private fun index(x: Int, z: Int) = (x - xs.first) * stride + z - zs.first

    fun sameGeometry(other: IceTerrain): Boolean = this === other ||
        (xs == other.xs && zs == other.zs && height == other.height &&
            known.contentEquals(other.known) && icy.contentEquals(other.icy) &&
            floorFriction.contentEquals(other.floorFriction) && contacts.contentEquals(other.contacts) &&
            walls.contentEquals(other.walls) && webs.contentEquals(other.webs) && banks.contentEquals(other.banks))

    fun knownCell(x: Int, z: Int): Boolean = x in xs && z in zs && known[index(x, z)]

    /** Minimap sample of the shape itself, without the clearance needed by the hull. */
    fun obstacleAt(x: Double, z: Double): Boolean {
        val bx = floor(x).toInt()
        val bz = floor(z).toInt()
        if (!knownCell(bx, bz)) return false
        if (webAt(bx, bz)) return true
        if (walls == null) return false
        val boxes = walls[index(bx, bz)] ?: return false
        for (i in boxes.indices) {
            val box = boxes[i]
            if (x >= box.minX && x < box.maxX && z >= box.minZ && z < box.maxZ) return true
        }
        return false
    }

    override fun iceBlock(x: Int, z: Int): Boolean {
        if (x !in xs || z !in zs) return false
        val i = index(x, z)
        return known[i] && icy[i]
    }

    fun webAt(x: Int, z: Int) = webs != null && knownCell(x, z) && webs[index(x, z)]
    internal val hasWebs get() = webs != null
    internal val hasWalls get() = walls != null
    internal fun wallShapes(x: Int, z: Int): List<IceObstacle> =
        if (knownCell(x, z)) walls?.get(index(x, z)).orEmpty() else emptyList()

    override fun avoidsWeb(from: Point2, to: Point2): Boolean {
        if (webs == null) return true
        for (x in max(xs.first, firstCell(min(from.x, to.x)))..min(xs.last, lastCell(max(from.x, to.x))))
            for (z in max(zs.first, firstCell(min(from.z, to.z)))..min(zs.last, lastCell(max(from.z, to.z)))) {
                if (webs[index(x, z)] && IceObstacle.tile(x, z).entry(from, to.x - from.x, to.z - from.z) < 1.0)
                    return false
            }
        return true
    }

    override fun webContact(from: Point2, to: Point2, xFirst: Boolean): Boolean {
        if (webs == null) return false
        val corner = if (xFirst) Point2(to.x, from.z) else Point2(from.x, to.z)
        return !avoidsWeb(from, corner) || !avoidsWeb(corner, to)
    }

    /** Recovery is only allowed to leave the web cells already touching this hull. */
    fun canEscape(from: Point2, to: Point2): Boolean {
        if (!touchesIce(to) || !avoidsBank(from, to) || clip(from, to - from) != to - from) return false
        for (x in firstCell(min(from.x, to.x))..lastCell(max(from.x, to.x)))
            for (z in firstCell(min(from.z, to.z))..lastCell(max(from.z, to.z)))
                if (webAt(x, z) && !IceObstacle.tile(x, z).overlaps(from)) return false
        return true
    }

    // A one-tile line enclosed by ice can be crossed without losing support.
    // Flood only cardinal neighbours, so separate diagonal dots stay separate.
    // A dry 2x2 square can contain the entire hull. Reject that component,
    // and anything leading to a shore, wall, unloaded cell or window boundary.
    private val insets by lazy {
        val seen = BooleanArray(icy.size)
        val result = BooleanArray(icy.size)
        val queue = IntArray(icy.size)
        val offsets = intArrayOf(-1, 1, -stride, stride)
        for (seed in icy.indices) {
            if (icy[seed] || seen[seed]) continue
            var count = 1
            var head = 0
            var enclosed = true
            seen[seed] = true
            queue[0] = seed
            while (head < count) {
                val i = queue[head++]
                val edge = i < stride || i >= icy.size - stride || i % stride == 0 || i % stride == stride - 1
                if (edge || !known[i] || walls?.get(i) != null || webs?.get(i) == true ||
                    floorFriction[i] > 0f || contacts?.get(i) != null)
                    enclosed = false
                if (enclosed && !icy[i + 1] && !icy[i + stride] && !icy[i + stride + 1]) enclosed = false
                for (offset in offsets) {
                    val j = i + offset
                    if (j !in icy.indices || icy[j] || seen[j]) continue
                    if (offset == -1 && i % stride == 0 || offset == 1 && i % stride == stride - 1) continue
                    seen[j] = true
                    queue[count++] = j
                }
            }
            if (enclosed) for (k in 0 until count) result[queue[k]] = true
        }
        result
    }

    override fun laneBlock(x: Int, z: Int): Boolean =
        knownCell(x, z) && !webAt(x, z) && (icy[index(x, z)] || insets[index(x, z)])

    /** A flush solid is a forbidden centre line, never a collision wall.
     * The overhanging rim still contributes to the real friction below. */
    override fun avoidsBank(from: Point2, to: Point2): Boolean {
        if (!hasBanks) return true
        val border = if (contacts == null) 0 else 1
        val ax = floor(from.x).toInt()
        val az = floor(from.z).toInt()
        val bx = floor(to.x).toInt()
        val bz = floor(to.z).toInt()
        for (x in max(xs.first, min(ax, bx) - border)..min(xs.last, max(ax, bx) + border))
            for (z in max(zs.first, min(az, bz) - border)..min(zs.last, max(az, bz) + border)) {
                val i = index(x, z)
                if (banks?.get(i) == true && IceObstacle.tile(x, z).crossesCentre(from, to)) return false
                val extra = contacts?.get(i) ?: continue
                for (block in extra) for (box in block.flush) if (box.crossesCentre(from, to)) return false
            }
        return true
    }

    /** A minimap hint only. A transverse gap may also lead out to the shore. */
    fun seamAt(x: Int, z: Int): Boolean = knownCell(x, z) && !iceBlock(x, z) &&
        !webAt(x, z) && floorFriction[index(x, z)] == 0f && contacts?.get(index(x, z)) == null &&
        (insets[index(x, z)] || iceBlock(x - 1, z) && iceBlock(x + 1, z) ||
            iceBlock(x, z - 1) && iceBlock(x, z + 1))

    override fun friction(position: Point2): Double {
        val x0 = firstCell(position.x)
        val x1 = lastCell(position.x)
        val z0 = firstCell(position.z)
        val z1 = lastCell(position.z)
        val border = if (contacts == null) 0 else 1
        var sum = 0f
        var count = 0
        // Match AbstractBoat.getGroundFriction's X, Z, Y order and float rounding.
        for (x in max(xs.first, x0 - border)..min(xs.last, x1 + border)) {
            for (z in max(zs.first, z0 - border)..min(zs.last, z1 + border)) {
                val i = index(x, z)
                val edges = (if (x in x0..x1) 0 else 1) + (if (z in z0..z1) 0 else 1)
                if (edges == 2) continue
                if (edges == 0 && floorFriction[i] > 0f) {
                    sum += floorFriction[i]
                    count++
                }
                val blocks = contacts?.get(i) ?: continue
                for (block in blocks) {
                    if ((edges == 0 || block.border) && block.boxes.any { it.overlaps(position) }) {
                        sum += block.friction
                        count++
                    }
                }
            }
        }
        return if (count == 0) 0.9 else (sum / count).toDouble()
    }

    /**
     * Scan the requested motion's envelope. An unloaded cell is a failed query, never a
     * surface that can be used for braking. A straight route and vanilla movement use
     * different narrow phases: a segment test and two successive axis clips.
     */
    private inline fun scan(from: Point2, x: Double, z: Double, visit: (IceObstacle) -> Unit): Boolean {
        val x0 = firstCell(min(from.x, x))
        val x1 = lastCell(max(from.x, x))
        val z0 = firstCell(min(from.z, z))
        val z1 = lastCell(max(from.z, z))
        if (x0 !in xs || x1 !in xs || z0 !in zs || z1 !in zs) return false
        if (allKnown && walls == null) return true
        for (bx in x0..x1) for (bz in z0..z1) {
            val i = index(bx, bz)
            if (!known[i]) return false
            val boxes = walls?.get(i) ?: continue
            for (j in boxes.indices) visit(boxes[j])
        }
        return true
    }

    override fun clear(from: Point2, to: Point2): Boolean {
        if (!avoidsWeb(from, to)) return false
        val dx = to.x - from.x
        val dz = to.z - from.z
        return scan(from, to.x, to.z) {
            if (it.entry(from, dx, dz) < 1.0) return false
        }
    }

    override fun wallDistance(from: Point2, direction: Point2, maxDistance: Double): Double? {
        if (walls == null || maxDistance <= 0 || direction.lengthSquared() < 1e-12 ||
            firstCell(from.x) !in xs || lastCell(from.x) !in xs ||
            firstCell(from.z) !in zs || lastCell(from.z) !in zs) return null
        val unit = direction.unit()
        // Visit short sections so a distant unloaded chunk cannot hide a nearby wall.
        // Compare exact entry times, including the first unknown tile beyond the window.
        var start = from
        var distance = 0.0
        while (distance < maxDistance) {
            distance = min(distance + 2.0, maxDistance)
            val end = from + unit * (distance + COLLISION_EPSILON)
            var nearest = Double.POSITIVE_INFINITY
            var unknown = Double.POSITIVE_INFINITY
            for (x in firstCell(min(start.x, end.x))..lastCell(max(start.x, end.x))) {
                for (z in firstCell(min(start.z, end.z))..lastCell(max(start.z, end.z))) {
                    if (x !in xs || z !in zs || !known[index(x, z)]) {
                        val cell = IceObstacle(x.toDouble(), z.toDouble(), x + 1.0, z + 1.0)
                        unknown = min(unknown, cell.entry(from, unit.x, unit.z))
                        continue
                    }
                    val boxes = walls[index(x, z)] ?: continue
                    for (i in boxes.indices) nearest = min(nearest, boxes[i].entry(from, unit.x, unit.z))
                }
            }
            if (nearest <= distance && nearest < unknown) return nearest
            if (unknown <= distance) return null
            start = end
        }
        return null
    }

    override fun clip(from: Point2, movement: Point2): Point2? {
        val x = from.x + movement.x
        val z = from.z + movement.z
        if (walls == null) return if (scan(from, x, z) {}) movement else null
        val xFirst = abs(movement.x) >= abs(movement.z)
        var dx = movement.x
        var dz = movement.z
        var encountered = false
        val valid = scan(from, x, z) { wall ->
            if (wall.overlaps(from)) return null
            encountered = true
            if (xFirst) {
                dx = clipAxis(from.x, from.z, dx, wall.minX, wall.maxX, wall.minZ, wall.maxZ)
            } else {
                dz = clipAxis(from.z, from.x, dz, wall.minZ, wall.maxZ, wall.minX, wall.maxX)
            }
        }
        if (!valid) return null
        if (!encountered) return movement
        scan(from, x, z) { wall ->
            if (xFirst) {
                dz = clipAxis(from.z, from.x + dx, dz, wall.minZ, wall.maxZ, wall.minX, wall.maxX)
            } else {
                dx = clipAxis(from.x, from.z + dz, dx, wall.minX, wall.maxX, wall.minZ, wall.maxZ)
            }
        }
        return if (dx == movement.x && dz == movement.z) movement else Point2(dx, dz)
    }

    /** The builder owns its arrays until build() and cannot mutate them afterwards. */
    class Builder(private val xs: IntRange, private val zs: IntRange, private val height: Double = 0.0) {
        private val stride = zs.last - zs.first + 1
        private val size = (xs.last - xs.first + 1) * stride
        private val known = BooleanArray(size) { true }
        private val icy = BooleanArray(size)
        private val floorFriction = FloatArray(size)
        private var contacts: Array<MutableList<Contact>?>? = null
        private var walls: Array<MutableList<IceObstacle>?>? = null
        private var webs: BooleanArray? = null
        private var banks: BooleanArray? = null
        private var built = false

        private fun index(x: Int, z: Int): Int {
            check(!built)
            require(x in xs && z in zs)
            return (x - xs.first) * stride + z - zs.first
        }

        fun unknown(x: Int, z: Int) { known[index(x, z)] = false }

        /** A full tile of ground touching the boat's bottom slice. */
        fun floor(x: Int, z: Int, ice: Boolean, friction: Float, flush: Boolean = true) {
            val i = index(x, z)
            icy[i] = ice
            floorFriction[i] = friction
            if (!ice && flush) (banks ?: BooleanArray(size).also { banks = it })[i] = true
            else banks?.set(i, false)
        }

        fun web(x: Int, z: Int) {
            val i = index(x, z)
            (webs ?: BooleanArray(size).also { webs = it })[i] = true
        }

        /** One contacted block, however many overlapping sub-boxes its shape contains. */
        fun contact(x: Int, z: Int, friction: Float, boxes: List<IceObstacle>, border: Boolean,
                    flush: List<IceObstacle> = boxes) {
            val i = index(x, z)
            val buckets = contacts ?: arrayOfNulls<MutableList<Contact>>(size).also { contacts = it }
            val bucket = buckets[i] ?: ArrayList<Contact>().also { buckets[i] = it }
            bucket.add(Contact(friction, boxes.toList(), border, flush.toList()))
        }

        /** Only the open vertical overlap with the hull can block horizontal movement.
         * Match vanilla's face tolerance when the boat rests a few ulps below a tile top. */
        fun intersectsHull(minY: Double, maxY: Double, hullTop: Double): Boolean =
            maxY > height + COLLISION_EPSILON && minY < hullTop - COLLISION_EPSILON

        fun obstacle(box: IceObstacle) {
            check(!built)
            val buckets = walls ?: arrayOfNulls<MutableList<IceObstacle>>(size).also { walls = it }
            for (x in max(xs.first, floor(box.minX).toInt())..min(xs.last, ceil(box.maxX).toInt() - 1)) {
                for (z in max(zs.first, floor(box.minZ).toInt())..min(zs.last, ceil(box.maxZ).toInt() - 1)) {
                    val i = index(x, z)
                    val bucket = buckets[i] ?: ArrayList<IceObstacle>().also { buckets[i] = it }
                    bucket.add(box)
                }
            }
        }

        fun build(previous: IceTerrain? = null): IceTerrain {
            check(!built)
            built = true
            val terrain = IceTerrain(xs, zs, height, known, icy, floorFriction, contacts, walls, webs, banks)
            return if (previous != null && previous.sameGeometry(terrain)) previous else terrain
        }
    }

    companion object {
        private const val COLLISION_EPSILON = 1e-7

        internal fun clipAxis(at: Double, across: Double, delta: Double, low: Double, high: Double,
            crossLow: Double, crossHigh: Double): Double {
            if (across + HULL_HALF <= crossLow + COLLISION_EPSILON ||
                across - HULL_HALF >= crossHigh - COLLISION_EPSILON) return delta
            val ahead = low - (at + HULL_HALF)
            val behind = high - (at - HULL_HALF)
            return when {
                delta > 0 && ahead >= -COLLISION_EPSILON -> min(delta, ahead)
                delta < 0 && behind <= COLLISION_EPSILON -> max(delta, behind)
                else -> delta
            }
        }

        fun grid(xRange: IntRange, zRange: IntRange, obstacles: List<IceObstacle> = emptyList(),
            friction: Double = 0.98, ice: (Int, Int) -> Boolean): IceTerrain {
            val builder = Builder(xRange, zRange)
            for (x in xRange) for (z in zRange) {
                if (ice(x, z)) builder.floor(x, z, true, friction.toFloat())
            }
            obstacles.forEach(builder::obstacle)
            return builder.build()
        }
    }
}

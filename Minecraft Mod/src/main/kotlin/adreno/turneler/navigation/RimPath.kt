package adreno.turneler.navigation

import java.util.PriorityQueue
import kotlin.math.*

/**
 * Fallback for discontinuous riding surfaces. Use the overlap of the hull-centre regions
 * of two ice tiles as a gate. A block centre may be inside an expanded pillar, and the
 * measured start may be on neither block, so neither is required to be a grid vertex.
 */
internal object RimPath {
    private class Tile(val x: Int, val z: Int, val p: Point2) {
        var cost = Double.POSITIVE_INFINITY
        var arc = 0.0
        var parent: Tile? = null
        var gates: List<Point2> = emptyList()
    }
    private data class Entry(val tile: Tile, val cost: Double) : Comparable<Entry> {
        override fun compareTo(other: Entry) = cost.compareTo(other.cost)
    }

    private val shifts = listOf(Point2(-.25, .0), Point2(.25, .0), Point2(.0, -.25), Point2(.0, .25),
        Point2(-.25, -.25), Point2(-.25, .25), Point2(.25, -.25), Point2(.25, .25))

    fun find(p: Point2, dir: Point2, terrain: NavigationEnvironment, reach: Double, settings: IcerSettings,
             trace: SearchTrace?, y: Double): List<Point2>? {
        val budget = settings.int(IcerParameter.PATH_NODE_BUDGET)
        val map = HashMap<Long, Tile?>()
        val queue = PriorityQueue<Entry>()
        fun valid(a: Point2, b: Point2) = terrain.clear(a, b) && terrain.supportedSweep(a, b)
        fun cell(x: Int, z: Int): Tile? {
            if (!terrain.iceBlock(x, z)) return null
            val key = (x.toLong() shl 32) xor (z.toLong() and 0xffffffffL)
            if (map.containsKey(key)) return map[key]
            val centre = Point2(x + .5, z + .5)
            val at = if (valid(centre, centre)) centre else shifts.firstNotNullOfOrNull {
                val q = centre + it
                if (valid(q, q)) q else null
            }
            val tile = at?.let { Tile(x, z, it) }
            map[key] = tile
            return tile
        }
        // A void separating two parallel lanes is not an invitation to switch arms.
        fun parallel(a: Tile, b: Tile): Boolean {
            val ax = a.x
            val az = a.z
            val bx = b.x
            val bz = b.z
            fun strip(x: Int, z: Int, dx: Int, dz: Int) =
                terrain.iceBlock(x, z) && terrain.iceBlock(x - dx, z - dz) && terrain.iceBlock(x + dx, z + dz)
            if (abs(ax - bx) == 2 && !terrain.iceBlock((ax + bx) / 2, az) &&
                (strip(bx, az, 0, 1) || strip(ax, bz, 0, 1))) return true
            if (abs(az - bz) == 2 && !terrain.iceBlock(ax, (az + bz) / 2) &&
                (strip(ax, bz, 1, 0) || strip(bx, az, 1, 0))) return true
            return false
        }
        // Temporary roots represent every tile under the actual hull, with no mandatory
        // detour backwards to a centre. Keep normal visited cells separate from these roots.
        for (x in firstCell(p.x)..lastCell(p.x)) for (z in firstCell(p.z)..lastCell(p.z)) {
            if (!terrain.iceBlock(x, z)) continue
            val root = Tile(x, z, p)
            root.cost = 0.0
            queue.add(Entry(root, .0))
        }
        var best: Tile? = null
        var score = 0.0
        var visits = 0
        val bias = settings[IcerParameter.FORWARD_PREFERENCE]
        while (queue.isNotEmpty() && visits < budget) {
            val (a, cost) = queue.remove()
            if (cost != a.cost) continue
            visits++
            trace?.explore(a.p, y)
            val delta = a.p - p
            val ahead = delta.dot(dir)
            val rank = a.arc + bias * ahead - (cost - a.arc)
            if (ahead > 0 && rank > score) {
                score = rank
                best = a
            }
            val incoming = a.parent?.let { (a.p - it.p).unit(dir) } ?: dir
            for (dx in -2..2) for (dz in -2..2) {
                if (dx == 0 && dz == 0 && a.parent != null) continue
                val b = cell(a.x + dx, a.z + dz) ?: continue
                if (b.cost <= cost || b === a.parent) continue
                val d = b.p - a.p
                val length = d.length()
                if (length < 1e-9 || a.arc + length > reach + 1e-8 || cost + length >= b.cost ||
                    (b.p - p).dot(dir) < -0.25) continue
                val gap = abs(dx) == 2 || abs(dz) == 2
                if (gap && parallel(a, b)) continue
                var gates = emptyList<Point2>()
                var travelled = length
                if (!valid(a.p, b.p)) {
                    // The crossing of the two expanded supports is only 0.375 blocks
                    // wide for a missing row. Test its centre plus both sides.
                    val mid = Point2((a.x + b.x + 1) * .5, (a.z + b.z + 1) * .5)
                    val halfX = HULL_HALF + .5 - abs(dx) * .5
                    val halfZ = HULL_HALF + .5 - abs(dz) * .5
                    fun bend(u: Point2, v: Point2, centre: Point2) = shifts.firstNotNullOfOrNull {
                        val q = centre + it
                        if (valid(u, q) && valid(q, v)) q else null
                    }
                    fun bridge(q: Point2): List<Point2>? {
                        if (!valid(q, q)) return null
                        val first = if (valid(a.p, q)) null else
                            bend(a.p, q, Point2(a.x + .5, a.z + .5)) ?: return null
                        val last = if (valid(q, b.p)) null else
                            bend(q, b.p, Point2(b.x + .5, b.z + .5)) ?: return null
                        return listOfNotNull(first, q, last)
                    }
                    val path = bridge(mid) ?: shifts.firstNotNullOfOrNull {
                        val q = mid + Point2(it.x * 3 * halfX, it.z * 3 * halfZ)
                        bridge(q)
                    }
                    if (path == null) {
                        trace?.reject(mid, y)
                        continue
                    }
                    gates = path
                    travelled = (listOf(a.p) + gates + b.p).zipWithNext().sumOf { (u, v) -> (u - v).length() }
                }
                val next = cost + travelled * (1 + settings.iceCost(terrain.friction(b.p))) +
                    HULL_HALF * (1 - incoming.dot(d.unit()))
                if (next >= b.cost || a.arc + travelled > reach) continue
                b.cost = next
                b.arc = a.arc + travelled
                b.parent = a
                b.gates = gates
                queue.add(Entry(b, next))
            }
        }
        if (queue.isNotEmpty()) trace?.limited = true
        var node = best ?: return null
        val points = ArrayList<Point2>()
        while (true) {
            points.add(node.p)
            points.addAll(node.gates.asReversed())
            node = node.parent ?: break
        }
        points.reverse()
        return points
    }
}

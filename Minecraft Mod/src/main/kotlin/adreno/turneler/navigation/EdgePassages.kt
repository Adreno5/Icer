package adreno.turneler.navigation

import java.util.PriorityQueue
import kotlin.math.*

/** Visibility graph at exact expanded collision corners. A small object on the only
 * ice tile can leave a passable strip much thinner than a half-grid search cell.
 * The ship's centre may overhang air, never a flush bank. No wall or support is added. */
internal object EdgePassages {
    private class Site(val p: Point2, val x: Int, val z: Int) {
        var cost = Double.POSITIVE_INFINITY
        var length = 0.0
        var parent: Site? = null
    }
    private data class Visit(val site: Site, val cost: Double) : Comparable<Visit> {
        override fun compareTo(other: Visit) = cost.compareTo(other.cost)
    }

    fun find(start: Point2, dir: Point2, map: IceTerrain, reach: Double, settings: IcerSettings,
             trace: SearchTrace?, y: Double): List<Point2>? {
        val budget = settings.int(IcerParameter.PATH_NODE_BUDGET)
        val cells = HashMap<Long, List<Site>>()
        val open = PriorityQueue<Visit>()
        var sawCorner = false
        fun valid(a: Point2, b: Point2) = map.clear(a, b) && map.supportedSweep(a, b)
        fun sites(x: Int, z: Int): List<Site> {
            if (!map.iceBlock(x, z)) return emptyList()
            val id = (x.toLong() shl 32) xor (z.toLong() and 0xffffffffL)
            cells[id]?.let { return it }
            val available = ArrayList<Site>()
            fun add(p: Point2) {
                if (available.any { it.p == p }) return
                if (valid(p, p)) available.add(Site(p, x, z)) else trace?.reject(p, y)
            }
            val centre = Point2(x + .5, z + .5)
            add(centre)
            for (u in x-1..x+1) for (v in z-1..z+1) for (box in map.wallShapes(u, v)) {
                if (!box.overlaps(centre) && (u != x || v != z)) continue
                val left = box.minX - HULL_HALF
                val right = box.maxX + HULL_HALF
                val front = box.minZ - HULL_HALF
                val back = box.maxZ + HULL_HALF
                // Reserve half the remaining strip on narrow faces. A fixed margin
                // would erase a legal one-sixteenth strip beside a wide block.
                val ax = left - ((box.minX - x) * .5).coerceIn(.0, .125)
                val bx = right + ((x + 1 - box.maxX) * .5).coerceIn(.0, .125)
                val az = front - ((box.minZ - z) * .5).coerceIn(.0, .125)
                val bz = back + ((z + 1 - box.maxZ) * .5).coerceIn(.0, .125)
                val n = available.size
                for (a in doubleArrayOf(ax, bx)) {
                    add(Point2(a, centre.z))
                    add(Point2(a, az))
                    add(Point2(a, bz))
                }
                add(Point2(centre.x, az))
                add(Point2(centre.x, bz))
                if (available.size > n) sawCorner = true
            }
            cells[id] = available
            return available
        }
        for (x in firstCell(start.x)..lastCell(start.x)) for (z in firstCell(start.z)..lastCell(start.z)) {
            if (!map.iceBlock(x, z)) continue
            val root = Site(start, x, z)
            root.cost = .0
            open.add(Visit(root, .0))
        }
        val bias = settings[IcerParameter.FORWARD_PREFERENCE]
        var best = 0.0
        var end: Site? = null
        var visited = 0
        while (open.isNotEmpty() && visited < budget) {
            val (a, cost) = open.remove()
            if (cost != a.cost) continue
            if (Thread.currentThread().isInterrupted) return null
            visited++
            trace?.explore(a.p, y)
            val delta = a.p - start
            val forward = delta.dot(dir)
            val score = delta.length() + bias * forward - (cost - delta.length()) * .5
            if (score > best && forward >= -HULL_HALF) {
                best = score
                end = a
            }
            val incoming = a.parent?.let { (a.p - it.p).unit(dir) } ?: dir
            for (x in a.x-1..a.x+1) for (z in a.z-1..a.z+1) for (b in sites(x,z)) {
                if (b === a || b === a.parent || b.cost <= cost) continue
                val d = b.p - a.p
                val distance = d.length()
                if (a.length + distance > reach || (b.p - start).dot(dir) < -2 * HULL_HALF) continue
                val penalty = if (distance < 1e-8) 0.0 else HULL_HALF * (1 - incoming.dot(d.unit()))
                val next = cost + distance * (1.0 + settings.iceCost(map.friction(b.p))) + penalty
                if (next >= b.cost || !valid(a.p, b.p)) continue
                b.cost = next
                b.length = a.length + distance
                b.parent = a
                open.add(Visit(b, next))
            }
        }
        if (open.isNotEmpty()) trace?.limited = true
        if (!sawCorner) return null
        var a = end ?: return null
        val path = ArrayList<Point2>()
        while (true) {
            if (a.p != path.lastOrNull()) path.add(a.p)
            a = a.parent ?: break
        }
        path.reverse()
        return path
    }
}

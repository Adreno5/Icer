package adreno.turneler.navigation

import kotlin.math.floor
import kotlin.math.abs

const val HULL_HALF = 1.375 / 2

// Compare the centre with exact grid thresholds. Adding half a hull before rounding
// loses one-ulp overlaps near zero. Touching a face alone never counts as support.
internal fun firstCell(c: Double): Int {
    val i = floor(c).toInt()
    return if (c < i + HULL_HALF) i - 1 else i
}

internal fun lastCell(c: Double): Int {
    val i = floor(c).toInt()
    return if (c > i + (1 - HULL_HALF)) i + 1 else i
}

/** Coordinate on the other axis at the instant a trailing edge crosses a grid line. */
private fun crossing(offset: Double, travel: Double, start: Double, delta: Double): Double {
    val c = Math.fma(offset / travel, delta, start)
    val cell = floor(c)
    val face = cell + if (c - cell < 0.5) 1 - HULL_HALF else HULL_HALF
    if (abs(c - face) > 4 * Math.ulp(abs(start) + abs(delta))) return c
    // Simultaneous crossings must exclude both touching cells. Compare cross-products,
    // including multiplication residuals, before dividing by travel (which may be negative).
    val other = face - start
    val product = other * travel
    val side = Math.fma(offset, delta, -product) - Math.fma(other, travel, -product)
    return when {
        side == 0.0 -> face
        (side > 0) == (travel > 0) -> Math.nextUp(face)
        else -> Math.nextDown(face)
    }
}

interface NavigationEnvironment {
    fun iceBlock(x: Int, z: Int): Boolean

    /** Lane geometry only. Never use a marking as physical ice support. */
    fun laneBlock(x: Int, z: Int): Boolean = iceBlock(x, z)

    fun avoidsBank(from: Point2, to: Point2): Boolean = true

    /** A web slows movement, but supplies neither collision nor friction. */
    fun avoidsWeb(from: Point2, to: Point2): Boolean = true
    fun webContact(from: Point2, to: Point2, xFirst: Boolean): Boolean = false

    fun insideLane(position: Point2): Boolean {
        for (x in firstCell(position.x)..lastCell(position.x))
            for (z in firstCell(position.z)..lastCell(position.z))
                if (!laneBlock(x, z)) return false
        return true
    }

    /** Full support is diagnostic. Even the last sliver of one tile can carry the boat. */
    fun ice(position: Point2): Boolean {
        for (x in firstCell(position.x)..lastCell(position.x))
            for (z in firstCell(position.z)..lastCell(position.z))
                if (!iceBlock(x, z)) return false
        return true
    }

    fun touchesIce(position: Point2): Boolean {
        for (x in firstCell(position.x)..lastCell(position.x))
            for (z in firstCell(position.z)..lastCell(position.z))
                if (iceBlock(x, z)) return true
        return false
    }

    /**
     * The set of covered tiles can only shrink when a trailing edge crosses a grid line.
     * At that instant outgoing AND just-entering tiles have zero overlap. The open interval
     * before the next such event contains at least the tiles covered at this event.
     * Checking those exact events and both endpoints therefore covers the entire chord.
     */
    fun supportedSweep(from: Point2, to: Point2): Boolean {
        if (!touchesIce(from) || !touchesIce(to) || !avoidsBank(from, to) || !avoidsWeb(from, to)) return false
        val dx = to.x - from.x
        val dz = to.z - from.z
        if (dx != 0.0) {
            val step = if (dx > 0) 1 else -1
            var x = if (dx > 0) firstCell(from.x) + 1 + HULL_HALF else lastCell(from.x) - HULL_HALF
            while ((to.x - x) * step > 0) {
                val z = crossing(x - from.x, dx, from.z, dz)
                if (!touchesIce(Point2(x, z))) return false
                x += step
            }
        }
        if (dz != 0.0) {
            val step = if (dz > 0) 1 else -1
            var z = if (dz > 0) firstCell(from.z) + 1 + HULL_HALF else lastCell(from.z) - HULL_HALF
            while ((to.z - z) * step > 0) {
                val x = crossing(z - from.z, dz, from.x, dx)
                if (!touchesIce(Point2(x, z))) return false
                z += step
            }
        }
        return true
    }

    /** Straight swept hull with no penetration. Ground and ice are checked separately. */
    fun clear(from: Point2, to: Point2): Boolean

    /** Actual displacement after axis-ordered collision. Unknown geometry is never a wall. */
    fun clip(from: Point2, movement: Point2): Point2? =
        if (clear(from, from + movement)) movement else null

    /** Distance along a straight ray to the first blocking face, if known. */
    fun wallDistance(from: Point2, direction: Point2, maxDistance: Double): Double? = null

    fun friction(position: Point2): Double
}

enum class BoatMedium { ON_LAND, IN_AIR, IN_WATER, UNDER_WATER, UNDER_FLOWING_WATER }

data class BoatState(
    val position: Point2,
    val velocity: Point2,
    val yaw: Double,
    val angularVelocity: Double,
    val acceleration: Point2 = Point2.ZERO,
    val y: Double = 0.0,
    /** Same phase as velocity. At controlBoat this already contains this tick's gravity. */
    val vy: Double = 0.0,
    /** Last getStatus/floatBoat result, needed for the air-to-water transition. */
    val medium: BoatMedium = BoatMedium.ON_LAND,
    val bubbleTime: Int = 0,
    val underwaterTicks: Int = 0,
    val ejected: Boolean = false,
    val lastYd: Double = vy,
    /** Entity.move consumes the multiplier left by the previous block effect. */
    val webbed: Boolean = false,
) {
    val speed get() = velocity.length()
    val forward get() = Point2.facing(yaw)
    val travel get() = velocity.unit(forward)
}

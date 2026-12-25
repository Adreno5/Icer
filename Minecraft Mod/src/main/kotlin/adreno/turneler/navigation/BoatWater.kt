package adreno.turneler.navigation

import adreno.turneler.navigation.BoatMedium.*
import kotlin.math.*

/** Water heights are relative to block bottoms. The game adapter copies flow, not the Level. */
data class WaterCell(
    val height: Float = 8f / 9f, val source: Boolean = true,
    val flow: Point2 = Point2.ZERO, val flowY: Double = 0.0,
    val bubble: Int = 0, val openTop: Boolean = true,
) {
    init {
        require(height > 0f && height <= 1f && bubble in -1..1)
        require(flow.x.isFinite() && flow.z.isFinite() && flowY.isFinite())
    }
}

data class WaterSample(val medium: BoatMedium, val level: Double, val bubble: Int)

/** AbstractBoat.getStatus, floatBoat, EntityFluidInteraction and post-move block effects. */
internal object BoatWater {
    fun sample(field: IceVolume, p: Point2, y: Double): GroundSample? {
        val top = y + field.hullHeight + 0.001
        var level = Double.NEGATIVE_INFINITY
        var submerged = false
        var flowing = false
        var bubble = 0
        for (x in firstCell(p.x)..lastCell(p.x)) for (z in firstCell(p.z)..lastCell(p.z)) {
            for (by in floor(y).toInt()..floor(top).toInt()) {
                val cell = field.water(x, by, z) ?: continue
                val surface = (by + cell.height).toDouble()
                if (by <= floor(y + 0.001) && surface > y) level = max(level, surface)
                if (surface > top) {
                    submerged = true
                    if (!cell.source) flowing = true
                }
                if (cell.bubble != 0 && by < top - 0.001) bubble = cell.bubble
            }
        }
        val medium = when {
            flowing -> UNDER_FLOWING_WATER
            submerged -> UNDER_WATER
            level > y -> IN_WATER
            else -> return null
        }
        return GroundSample(false, (if (medium == UNDER_WATER) 0.45f else 0.9f).toDouble(),
            water = WaterSample(medium, if (submerged) y + field.hullHeight else level, bubble))
    }

    // Vanilla samples the hull top back to its previous height to place a splashing boat.
    private fun surfaceAbove(field: IceVolume, state: BoatState): Float {
        val p = state.position
        val top = state.y + field.hullHeight
        val end = ceil(top - state.lastYd).toInt()
        for (y in floor(top).toInt() until end) {
            var h = 0f
            for (x in firstCell(p.x)..lastCell(p.x)) for (z in firstCell(p.z)..lastCell(p.z))
                h = max(h, field.water(x, y, z)?.height ?: 0f)
            if (h < 1f) return y + h
        }
        return (end + 1).toFloat()
    }

    private fun current(field: IceVolume, state: BoatState): BoatState {
        val p = state.position
        val half = HULL_HALF - 0.001
        var dx = 0.0
        var dy = 0.0
        var dz = 0.0
        var depth = 0.0
        for (x in floor(p.x - half).toInt() until ceil(p.x + half).toInt())
            for (y in floor(state.y + 0.001).toInt() until ceil(state.y + field.hullHeight - 0.001).toInt())
                for (z in floor(p.z - half).toInt() until ceil(p.z + half).toInt()) {
                    val cell = field.water(x, y, z) ?: continue
                    val d = y + cell.height.toDouble() - state.y
                    if (d < 0.001) continue
                    depth = max(depth, d)
                    val scale = if (depth < 0.4) depth else 1.0
                    dx += cell.flow.x * scale
                    dy += cell.flowY * scale
                    dz += cell.flow.z * scale
                }
        val squared = dx * dx + dy * dy + dz * dz
        if (squared < 1e-5f) return state
        val factor = 0.014 / sqrt(squared)
        return state.copy(velocity = state.velocity + Point2(dx * factor, dz * factor), vy = state.vy + dy * factor)
    }

    fun measure(field: IceVolume, state: BoatState, ground: GroundSample): BoatState {
        val water = ground.water
        val medium = water?.medium ?: if (ground.air) IN_AIR else ON_LAND
        val submerged = medium == UNDER_WATER || medium == UNDER_FLOWING_WATER
        val ticks = if (submerged) state.underwaterTicks + 1 else 0
        val actual = if (field.hasWater) current(field, state) else state
        val before = actual.copy(medium = medium, underwaterTicks = ticks, ejected = state.ejected || ticks >= 60)
        if (state.medium == IN_AIR && water != null) {
            val y = (surfaceAbove(field, state) - field.hullHeight.toFloat()).toDouble() + 0.101
            val wet = before.copy(medium = IN_WATER)
            return if (field.clear(state.position, state.position, y))
                wet.copy(y = y, vy = 0.0, lastYd = 0.0) else wet
        }
        val buoyancy = when (medium) {
            UNDER_WATER -> 0.01f.toDouble()
            IN_WATER -> (water!!.level - state.y) / field.hullHeight
            else -> 0.0
        }
        var vy = before.vy - if (medium == UNDER_FLOWING_WATER) 0.0007 else IceVolume.GRAVITY
        if (buoyancy > 0) vy = (vy + buoyancy * (IceVolume.GRAVITY / 0.65)) * 0.75
        return IcerPhysics.damp(before, ground.friction).copy(vy = vy)
    }

    /** Simulate the server countdown. In the client we re-anchor to its synced value at the hook. */
    fun bubbles(field: IceVolume, state: BoatState): BoatState {
        if (!field.hasBubbles) return if (state.bubbleTime == 0) state else state.copy(bubbleTime = 0)
        val p = state.position
        var vy = state.vy
        var surface = 0
        // AbstractBoat.tick calls applyEffectsFromBlocks twice. BubbleColumnBlock checks final overlap.
        repeat(2) {
            for (z in firstCell(p.z)..lastCell(p.z))
                for (y in floor(state.y).toInt() until ceil(state.y + field.hullHeight).toInt())
                    for (x in firstCell(p.x)..lastCell(p.x)) {
                        val cell = field.water(x, y, z) ?: continue
                        if (cell.bubble == 0) continue
                        if (cell.openTop) surface = cell.bubble
                        else vy = if (cell.bubble < 0) max(-0.3, vy - 0.03) else min(0.7, vy + 0.06)
                    }
        }
        val timer = if (surface == 0) 0 else (if (state.bubbleTime > 0) state.bubbleTime else 60) - 1
        val trigger = timer == 0 && surface != 0
        if (trigger) vy = if (surface < 0) vy - 0.7 else 0.6
        return state.copy(vy = vy, bubbleTime = timer, ejected = state.ejected || trigger && surface < 0)
    }
}

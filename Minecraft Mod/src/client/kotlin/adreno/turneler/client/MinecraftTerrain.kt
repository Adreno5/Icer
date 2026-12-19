package adreno.turneler.client

import adreno.turneler.navigation.IceObstacle
import adreno.turneler.navigation.IceTerrain
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LilyPadBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.Shapes
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Copy live block shapes on the client thread. Navigation only sees this immutable slice. */
class MinecraftTerrain(private val level: Level, private val boat: AbstractBoat) {
    fun snapshot(radius: Int, previous: IceTerrain? = null): IceTerrain {
        val hull = boat.boundingBox
        val bottom = hull.minY - 0.001
        val minY = floor(bottom).toInt() - 1
        val maxY = ceil(hull.maxY).toInt()
        val contactTop = ceil(hull.minY).toInt()
        // A stable window lets consecutive ticks share a plan until the map actually changes.
        fun window(coord: Double): IntRange {
            val anchor = floor(coord).toInt() and -8
            return (anchor - radius)..(anchor + 7 + radius)
        }
        val xs = window(boat.x)
        val zs = window(boat.z)
        val builder = IceTerrain.Builder(xs, zs, hull.minY)
        val pos = BlockPos.MutableBlockPos()
        val context = CollisionContext.of(boat)
        for (cx in (xs.first shr 4)..(xs.last shr 4)) for (cz in (zs.first shr 4)..(zs.last shr 4)) {
            val chunk = level.chunkSource.getChunkNow(cx, cz)
            val xRange = max(xs.first, cx * 16)..min(xs.last, cx * 16 + 15)
            val zRange = max(zs.first, cz * 16)..min(zs.last, cz * 16 + 15)
            for (x in xRange) for (z in zRange) {
                if (chunk == null) {
                    builder.unknown(x, z)
                    continue
                }
                for (y in minY..maxY) {
                    pos.set(x, y, z)
                    val state = chunk.getBlockState(pos)
                    if (state.isAir) continue
                    val block = state.block
                    // Ground uses the context-free shape and the same contact slice as the boat.
                    if (y <= contactTop && block !is LilyPadBlock) {
                        val floorShape = state.getCollisionShape(level, pos)
                        if (floorShape === Shapes.block()) {
                            if (y < hull.minY && y + 1 > bottom) {
                                val ice = block === Blocks.ICE || block === Blocks.BLUE_ICE ||
                                    block === Blocks.PACKED_ICE || block === Blocks.FROSTED_ICE
                                builder.floor(x, z, ice, block.friction)
                            }
                        } else if (!floorShape.isEmpty) {
                            val contacts = floorShape.toAabbs().filter {
                                it.maxY + y > bottom && it.minY + y < hull.minY
                            }.map { it.project(x, z) }
                            if (contacts.isNotEmpty()) {
                                builder.contact(x, z, block.friction, contacts, y != minY && y != contactTop)
                            }
                        }
                    }
                    // Connected walls/fences have multiple boxes. Preserve every part at hull height.
                    val shape = context.getCollisionShape(state, level, pos)
                    if (shape === Shapes.block()) {
                        if (builder.intersectsHull(y.toDouble(), y + 1.0, hull.maxY)) {
                            builder.obstacle(IceObstacle(x.toDouble(), z.toDouble(), x + 1.0, z + 1.0))
                        }
                    } else if (!shape.isEmpty) {
                        for (box in shape.toAabbs()) {
                            if (builder.intersectsHull(box.minY + y, box.maxY + y, hull.maxY)) {
                                builder.obstacle(box.project(x, z))
                            }
                        }
                    }
                }
            }
        }
        return builder.build(previous)
    }

    private fun AABB.project(x: Int, z: Int) = IceObstacle(minX + x, minZ + z, maxX + x, maxZ + z)
}

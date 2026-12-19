package adreno.turneler.client

import adreno.turneler.navigation.*
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.BubbleColumnBlock
import net.minecraft.world.level.block.LilyPadBlock
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.material.Fluids
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.Shapes
import kotlin.math.*

/** Only called on the client thread. No Level, chunk, state or entity escapes this adapter. */
class MinecraftTerrain(private val level: Level, private val boat: AbstractBoat) {
    private data class Stamp(val part: LevelChunkSection?, val revision: Int, val loaded: Boolean)
    private data class Window(val xs: IntRange, val ys: IntRange, val zs: IntRange, val height: Double)
    private var window: Window? = null
    private var revisions: List<Stamp> = emptyList()
    private var last: IceVolume? = null
    private var lastSlice: IceTerrain? = null
    private var sliceY = Double.NaN
    var palette: MapPalette? = null
        private set
    fun matches(world: Level, vehicle: AbstractBoat) = world === level && vehicle === boat

    fun slice(field: IceVolume, y: Double): IceTerrain {
        if (field === last && y == sliceY) lastSlice?.let { return it }
        val result = field.slice(y, lastSlice)
        if (field === last) {
            sliceY = y
            lastSlice = result
        }
        return result
    }

    fun volume(radius: Int, depth: Int, previous: IceVolume? = null,
               xPos: Double = boat.x, zPos: Double = boat.z): IceVolume {
        val hull = boat.boundingBox
        fun window(coord: Double): IntRange {
            val anchor = floor(coord).toInt() and -8
            return (anchor - radius)..(anchor + 7 + radius)
        }
        val xs = window(xPos)
        val zs = window(zPos)
        val slice = floor(hull.minY).toInt() and -4
        val ys = (slice - max(2, depth + 1))..(slice + 10)
        // Block updates, chunk replacements, unloads and neighbouring cells that affect
        // fluids or connected shapes all invalidate the immutable snapshot.
        val next = Window(xs, ys, zs, hull.maxY - hull.minY)
        val stamps = ArrayList<Stamp>(revisions.size)
        for (cx in ((xs.first - 1) shr 4)..((xs.last + 1) shr 4))
            for (cz in ((zs.first - 1) shr 4)..((zs.last + 1) shr 4)) {
                val chunk = level.chunkSource.getChunkNow(cx, cz)
                for (sy in ((ys.first - 1) shr 4)..((ys.last + 1) shr 4)) {
                    val part = chunk?.sections?.getOrNull(chunk.getSectionIndex(sy * 16))
                    val revision = (part as? SectionRevision)?.`turneler$revision`() ?: if (part == null) 0 else boat.tickCount
                    stamps.add(Stamp(part, revision, chunk != null))
                }
            }
        if (next == window && stamps == revisions) last?.let { return it }
        val builder = IceVolume.Builder(xs, ys, zs, next.height)
        val models = MapPalette(xs, ys, zs)
        val pos = BlockPos.MutableBlockPos()
        val context = CollisionContext.of(boat)
        for (cx in (xs.first shr 4)..(xs.last shr 4)) for (cz in (zs.first shr 4)..(zs.last shr 4)) {
            val chunk = level.chunkSource.getChunkNow(cx, cz)
            val xRange = max(xs.first, cx * 16)..min(xs.last, cx * 16 + 15)
            val zRange = max(zs.first, cz * 16)..min(zs.last, cz * 16 + 15)
            if (chunk == null) {
                for (x in xRange) for (z in zRange) builder.unknown(x, z)
                continue
            }
            for (sy in (ys.first shr 4)..(ys.last shr 4)) {
                val section = chunk.sections.getOrNull(chunk.getSectionIndex(sy * 16)) ?: continue
                if (section.hasOnlyAir()) continue
                val yRange = max(ys.first, sy * 16)..min(ys.last, sy * 16 + 15)
                for (x in xRange) for (z in zRange) for (y in yRange) {
                    val state = section.getBlockState(x and 15, y and 15, z and 15)
                    if (state.isAir) continue
                    pos.set(x, y, z)
                    val block = state.block
                    // WebBlock.entityInside affects the entire swept hull despite its empty collision shape.
                    if (block === Blocks.COBWEB) {
                        models.put(x, y, z, Block.getId(state))
                        builder.web(x, y, z)
                        continue
                    }
                    val fluid = state.fluidState
                    if (fluid.type === Fluids.WATER || fluid.type === Fluids.FLOWING_WATER) {
                        val flow = fluid.getFlow(level, pos)
                        val bubble = if (block !== Blocks.BUBBLE_COLUMN) 0
                            else if (state.getValue(BubbleColumnBlock.DRAG_DOWN)) -1 else 1
                        val open = chunk.getBlockState(pos.above()).isAir
                        builder.water(x, y, z, WaterCell(fluid.getHeight(level, pos), fluid.isSource,
                            Point2(flow.x, flow.z), flow.y, bubble, open))
                    }
                    val shape = context.getCollisionShape(state, level, pos)
                    val floor = if (block is LilyPadBlock) Shapes.empty() else state.getCollisionShape(level, pos)
                    if (shape === Shapes.block() && floor === Shapes.block()) {
                        val ice = block === Blocks.ICE || block === Blocks.BLUE_ICE ||
                            block === Blocks.PACKED_ICE || block === Blocks.FROSTED_ICE
                        builder.block(x, y, z, ice, block.friction)
                        when (block) {
                            Blocks.PACKED_ICE -> models.put(x, y, z, MapPalette.PACKED)
                            Blocks.BLUE_ICE, Blocks.ICE, Blocks.DIRT -> Unit
                            else -> models.put(x, y, z, Block.getId(state))
                        }
                    } else {
                        if (!shape.isEmpty) models.put(x, y, z, Block.getId(state))
                        if (!shape.isEmpty) for (box in shape.toAabbs()) builder.obstacle(box.world(x, y, z))
                        if (!floor.isEmpty) builder.contact(x, y, z, block.friction,
                            floor.toAabbs().map { it.world(x, y, z) })
                    }
                }
            }
        }
        val result = builder.build(last ?: previous)
        if (last !== result) sliceY = Double.NaN
        window = next
        palette = models
        revisions = stamps
        last = result
        return result
    }

    private fun AABB.world(x: Int, y: Int, z: Int) =
        HullBox(IceObstacle(minX + x, minZ + z, maxX + x, maxZ + z), minY + y, maxY + y)
}

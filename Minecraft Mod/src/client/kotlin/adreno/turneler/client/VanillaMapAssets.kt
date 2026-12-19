package adreno.turneler.client

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.model.`object`.boat.BoatModel
import net.minecraft.client.renderer.block.BlockStateModelSet
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart
import net.minecraft.client.renderer.entity.state.BoatRenderState
import net.minecraft.client.resources.model.geometry.BakedQuad
import net.minecraft.core.Direction
import net.minecraft.util.RandomSource
import net.minecraft.world.level.block.Block
import org.joml.Vector3f

internal data class BoatVertex(val x: Double, val y: Double, val z: Double, val u: Float, val v: Float)

/** Bake Minecraft's model once. Textures are bound by the client renderer and honour reloads. */
internal fun vanillaBoatMesh(): List<BoatVertex> {
    val root = BoatModel.createBoatModel().bakeRoot()
    BoatModel(root).setupAnim(BoatRenderState())
    val vertices = ArrayList<BoatVertex>()
    root.visit(PoseStack()) { pose, _, _, cube ->
        for (polygon in cube.polygons) for (v in polygon.vertices()) {
            val p = pose.pose().transformPosition(Vector3f(v.worldX(), v.worldY(), v.worldZ()))
            vertices.add(BoatVertex(p.z.toDouble(), .375 - p.y, p.x.toDouble(), v.u(), v.v()))
        }
    }
    return vertices
}

/** Use the current resource pack's actual pieces (including cake bites, attached
 * bars and candle count). Never bake a model per frame or on a navigation thread. */
internal class MapModelCache {
    private var source: BlockStateModelSet? = null
    private val quads = HashMap<Int, List<BakedQuad>>()

    fun refresh() {
        val models = Minecraft.getInstance().modelManager.blockStateModelSet
        if (source !== models) {
            source = models
            quads.clear()
        }
    }

    fun get(id: Int): List<BakedQuad> = quads.getOrPut(id) {
        val parts = ArrayList<BlockStateModelPart>()
        source!!.get(Block.stateById(id)).collectParts(RandomSource.create(0L), parts)
        buildList {
            for (part in parts) {
                addAll(part.getQuads(null))
                for (side in Direction.entries) if (side != Direction.DOWN) addAll(part.getQuads(side))
            }
        }
    }
}

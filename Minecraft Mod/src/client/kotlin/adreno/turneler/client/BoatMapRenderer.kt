package adreno.turneler.client

import adreno.turneler.navigation.*
import com.mojang.blaze3d.platform.Lighting
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.Minecraft
import net.minecraft.client.model.geom.builders.UVPair
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.core.Direction
import net.minecraft.resources.Identifier
import org.joml.Matrix3x2fc
import kotlin.math.*

internal class BoatMapState(
    private val x: Int, private val y: Int, private val size: Int, visible: Int, private val matrix: Matrix3x2fc,
    val data: MapReading, val view: SideView,
) : PictureInPictureRenderState {
    private val clip = ScreenRectangle(x, y, visible, size).transformMaxBounds(matrix)
    override fun x0() = x
    override fun y0() = y
    override fun x1() = x + size
    override fun y1() = y + size
    override fun pose() = matrix
    override fun scale() = size.toFloat() / view.size
    override fun scissorArea() = clip
    override fun bounds() = PictureInPictureRenderState.getBounds(x, y, x1(), y1(), matrix, clip)
}

/** The client owns the colour and depth targets. Batch quads by texture and cull internal faces. */
internal class BoatMapRenderer : PictureInPictureRenderer<BoatMapState>() {
    private val mesh = vanillaBoatMesh()
    private val textures = listOf("block/ice", "block/blue_ice", "block/water_still", "block/water_still",
        "block/water_still", "block/dirt", "block/stone", "block/packed_ice", "block/cobweb", "entity/boat/oak")
        .map {
            val texture = Identifier.withDefaultNamespace("textures/$it.png")
            if (it == "block/ice" || it == "block/water_still") RenderTypes.entityTranslucentEmissive(texture)
            else RenderTypes.entityCutout(texture)
        }
    private val tints = intArrayOf(-1, -1, 0xff508dfa.toInt(), 0xff5ceee9.toInt(), 0xffff8a4c.toInt(),
        0xffd1c8be.toInt(), 0xffffb589.toInt(), -1, -1)
    private val scene = MapScene()
    private val models = MapModelCache()
    private val blocks = RenderTypes.entityCutout(Identifier.withDefaultNamespace("textures/atlas/blocks.png"))
    private var previous: BoatMapState? = null

    override fun getRenderStateClass() = BoatMapState::class.java
    override fun getTextureLabel() = "Turneler boat view"
    override fun getTranslateY(height: Int, guiScale: Int) = height * .5f
    override fun textureIsReadyToBlit(state: BoatMapState) = previous?.let {
        it.data === state.data && it.view == state.view
    } ?: false

    override fun renderToTexture(state: BoatMapState, pose: PoseStack, collector: SubmitNodeCollector) {
        previous = state
        Minecraft.getInstance().gameRenderer.lighting().setupFor(Lighting.Entry.ENTITY_IN_UI)
        val view = state.view
        val groups = RideTimings.measure("scene") { scene.surfaces(state.data, view) }
        models.refresh()
        for ((paint, faces) in groups) {
            val custom = paint == MapGeometry.MODEL
            collector.submitCustomGeometry(pose, if (custom) blocks else textures[paint]) { matrix, buffer ->
                val batch = MapBatch(view, matrix, buffer)
                RideTimings.measure("quads") {
                    for (face in faces) batch.draw(face, if (custom) -1 else tints[paint], models)
                }
            }
        }
        collector.submitCustomGeometry(pose, RenderTypes.debugQuads()) { matrix, buffer ->
            RideTimings.measure("lines") { MapBatch(view, matrix, buffer).overlays(state.data) }
        }
        collector.submitCustomGeometry(pose, textures.last()) { matrix, buffer ->
            RideTimings.measure("hull") { MapBatch(view, matrix, buffer).boat(state.data.bow, mesh) }
        }
    }
}

private class MapBatch(val view: SideView, val pose: PoseStack.Pose, val buf: VertexConsumer) {
    private val half = view.size * .5
    private val verts = Array(8) { ScreenVertex() }
    private val eyeX = view.centre.x - view.axis.z * 2.65 * view.radius * cos(view.pitch)
    private val eyeZ = view.centre.z + view.axis.x * 2.65 * view.radius * cos(view.pitch)
    private val origin = view.lateral(view.boat.x, view.boat.z)

    private fun vertex(p: ScreenVertex, u: Float, v: Float, color: Int, bias: Float = 0f) {
        buf.addVertex(pose, (p.x - half).toFloat(), (p.y - half).toFloat(), (1.0 / p.inverse).toFloat() + bias)
            .setColor(color).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY).setLight(0xf000f0)
            .setNormal(0f, -1f, 0f)
    }

    private fun face(i: Int, j: Int, k: Int, l: Int, color: Int, v: Float) {
        vertex(verts[i], 0f, 0f, color)
        vertex(verts[j], 1f, 0f, color)
        vertex(verts[k], 1f, v, color)
        vertex(verts[l], 0f, v, color)
    }

    fun draw(surface: MapSurface, tint: Int, models: MapModelCache) {
        val b = surface.box
        val x = (b.x0 + b.x1) * .5
        val z = (b.z0 + b.z1) * .5
        val side = view.lateral(x, z)
        val along = (x - view.centre.x) * view.axis.x + (z - view.centre.z) * view.axis.z
        if (abs(side) > view.radius * 1.12 || abs(along) > view.radius + 1 + side / 2.65) return
        if (side - origin < -1.3 && b.top > view.bottom + .05 && b.paint != MapGeometry.WEB) return
        if (b.paint == MapGeometry.FLOOR && abs(side - origin) > 4.0 && side < origin) return
        if (b.model > 0) {
            val pieces = models.get(b.model)
            for (i in pieces.indices) {
                val q = pieces[i]
                val color = if (q.direction() == Direction.UP || b.paint == MapGeometry.WEB) -1 else 0xffdcdcdc.toInt()
                for (k in 0..3) {
                    val p = q.position(k)
                    val uv = q.packedUV(k)
                    vertex(view.project(b.x0 + p.x(), b.bottom + p.y(), b.z0 + p.z(), verts[0]),
                        UVPair.unpackU(uv), UVPair.unpackV(uv), color)
                }
            }
            return
        }
        for (i in 0 until if (surface.sides == 0) 4 else 8) {
            view.project(if (i and 1 == 0) b.x0 else b.x1, if (i < 4) b.top else b.bottom,
                if (i and 2 == 0) b.z0 else b.z1, verts[i])
        }
        if (b.paint == MapGeometry.WEB) {
            face(0, 3, 7, 4, tint, 1f)
            face(2, 1, 5, 6, tint, 1f)
            return
        }
        val v = if (b.paint in MapGeometry.WATER..MapGeometry.DOWN) 1f / 32 else 1f
        face(0, 1, 3, 2, tint, v)
        if (surface.sides == 0) return
        val shade = (tint ushr 2 and 0x003f3f3f)
        if (eyeZ < b.z0 && surface.sides and 1 != 0) face(0, 1, 5, 4, tint - shade, v)
        if (eyeZ > b.z1 && surface.sides and 2 != 0) face(3, 2, 6, 7, tint - shade, v)
        if (eyeX < b.x0 && surface.sides and 4 != 0) face(2, 0, 4, 6, tint - shade, v)
        if (eyeX > b.x1 && surface.sides and 8 != 0) face(1, 3, 7, 5, tint - shade, v)
    }

    fun boat(angle: Double, mesh: List<BoatVertex>) {
        val dx = -sin(angle)
        val dz = cos(angle)
        // Keep the actual hull clear of the search marks, including at speed.
        val scale = max(1.0, 22.0 / view.scale)
        for (v in mesh) {
            val p = view.project(view.boat.x + (v.x * dz + v.z * dx) * scale,
                view.bottom + v.y * scale, view.boat.z + (v.z * dz - v.x * dx) * scale, verts[0])
            vertex(p, v.u, v.v, -1, -105f)
        }
    }

    private fun mark(x: Double, y: Double, color: Int) {
        buf.addVertex(pose, (x - half).toFloat(), (y - half).toFloat(), -5f).setColor(color)
    }

    private fun stroke(a: ScreenVertex, b: ScreenVertex, w: Double, color: Int) {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val n = hypot(dx, dy)
        if (n < .01) return
        val u = -dy * w / n
        val v = dx * w / n
        mark(a.x + u, a.y + v, color)
        mark(b.x + u, b.y + v, color)
        mark(b.x - u, b.y - v, color)
        mark(a.x - u, a.y - v, color)
    }

    fun overlays(data: MapReading) {
        fun dots(rows: List<PadAim>, ink: Int) {
            val visible = min(rows.size, view.reveal)
            for (i in 0 until visible step 2) {
                val p = rows[i]
                if ((p.p - view.boat).lengthSquared() > view.radius * view.radius) continue
                val q = view.project(p.p.x, p.y + .07, p.p.z, verts[0])
                mark(q.x - 1, q.y + 1, ink)
                mark(q.x + 1, q.y + 1, ink)
                mark(q.x + 1, q.y - 1, ink)
                mark(q.x - 1, q.y - 1, ink)
            }
        }
        dots(data.probes, 0xb6ffd572.toInt())
        dots(data.rejected, 0xc6ff806d.toInt())
        fun line(count: Int, start: Int, weight: Double, color: Int, at: (Int) -> Point2, height: (Int) -> Double) {
            for (i in start until count) {
                val p = at(i)
                val b = view.project(p.x, height(i), p.z, verts[i and 1])
                if (i == start || view.lateral(p.x, p.z) < -view.radius * 1.5) continue
                if ((p - view.boat).lengthSquared() > view.radius * view.radius * 3) continue
                stroke(verts[(i - 1) and 1], b, weight, color)
            }
        }
        val green = 0xff64ebac.toInt()
        data.route?.let {
            line(it.points.size, it.vertexAt(data.progress).toInt(), 1.0, green, it.points::get) { data.altitude + .1 }
        }
        for (i in 1 until data.steps.size) {
            val a = data.steps[i - 1]
            val b = data.steps[i]
            if (a.y != b.y || (b.p - view.boat).lengthSquared() > view.radius * view.radius * 3) continue
            stroke(view.project(a.p.x, a.y + .1, a.p.z, verts[0]),
                view.project(b.p.x, b.y + .1, b.p.z, verts[1]), 1.0, green)
        }
        line(data.trajectory.size, 0, 1.4, 0xff52baff.toInt(), data.trajectory::get) {
            (data.levels.getOrNull(it) ?: data.altitude) + .32
        }
    }
}

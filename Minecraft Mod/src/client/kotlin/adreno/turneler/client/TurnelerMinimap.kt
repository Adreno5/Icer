package adreno.turneler.client

import adreno.turneler.Turneler
import adreno.turneler.navigation.Point2
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.texture.DynamicTexture
import kotlin.math.roundToInt

/** Both the position editor and live HUD use the same lens and registered texture. */
internal class TurnelerMinimap {
    private val id = Turneler.id("hud/ice_map")
    private val image = MinimapImage()
    private var texture: DynamicTexture? = null
    private val open = Phase()
    private var live = Phase()
    private var range = LiveText("10 格")
    private var last: MapReading? = null
    private var lens: MapLens? = null
    private var centre = Point2.ZERO
    private var yaw = 0.0
    val fraction get() = open.value

    fun close(client: Minecraft) {
        if (texture != null) client.textureManager.release(id)
        texture = null
        reset()
    }

    private fun reset() {
        image.clear()
        last = null
        lens = null
        live = Phase()
    }

    private fun drawImage(client: Minecraft, g: GuiGraphicsExtractor, x: Int, y: Int, side: Int,
                          data: MapReading, radius: Double, dt: Double) {
        val n = image.size
        val tile = texture ?: DynamicTexture("Turneler minimap", n, n, false).also {
            client.textureManager.register(id, it)
            texture = it
        }
        image.render(MinimapView(centre, yaw, radius, n), data, dt)
        val pixels = tile.pixels
        for (row in 0 until n) for (column in 0 until n) {
            pixels.setPixel(column, row, image.pixels[row * n + column])
        }
        tile.upload()
        g.blit(RenderPipelines.GUI_TEXTURED, id, x, y, 0f, 0f, side, side, n, n, n, n)
    }

    fun draw(g: GuiGraphicsExtractor, font: Font, x: Int, y: Int, side: Int, edge: Int, dt: Double,
             show: Boolean, placing: Boolean) {
        val client = Minecraft.getInstance()
        val player = client.player
        val current = TurnelerClient.pilot.mapReading
        val t = open.step(show && side > 0 && (placing || current != null && player != null), dt, 0.24)
        if (t == 0.0 || side <= 12) {
            if (last != null) reset()
            return
        }
        if (current != null && player != null) {
            if (last == null) range = LiveText("${current.radius.roundToInt()} 格")
            val partial = client.deltaTracker.getGameTimeDeltaPartialTick(false)
            val pos = player.getPosition(partial)
            centre = Point2(pos.x, pos.z)
            yaw = Math.toRadians(player.getViewYRot(partial).toDouble())
            last = current
        }
        val reveal = live.step(current != null && player != null || !placing && last != null, dt, 0.18)
        if (reveal == 0.0 && last != null && current == null) reset()
        val reading = last
        val height = side + 24
        val seam = mixPixel(x, x + side, t)
        Material.clip(g, x, y, seam, y + height) {
            Material.rect(g, x, y, side, height, 12, edge)
            Material.rect(g, x + 1, y + 1, side - 2, height - 2, 11, Material.SURFACE)
            val inner = side - 10
            val divide = if (reading == null) x else mixPixel(x, x + side, reveal)
            if (reading != null) Material.clip(g, x, y, divide, y + height) {
                val radius = (lens ?: MapLens(reading.radius).also { lens = it }).step(reading.radius, dt)
                drawImage(client, g, x + 5, y + 5, inner, reading, radius, dt)
                Material.corners(g, x + 5, y + 5, inner, inner, 8, 8, Material.SURFACE, mask = true)
                Symbol.MAP.draw(g, x + 9, y + side + 1, 14, Material.PRIMARY)
                g.text(font, "半径", x + 28, y + side + 4, Material.MUTED, false)
                range.draw(g, font, "${radius.roundToInt()} 格", x + side - 50, y + side + 4, 39, dt, Material.PRIMARY, true)
            }
            if (placing) Material.clip(g, divide, y, x + side, y + height) {
                Material.rect(g, x + 5, y + 5, inner, inner, 8, Material.CONTAINER)
                Symbol.MAP.draw(g, x + side / 2 - 12, y + side / 2 - 20, 24, Material.PRIMARY)
                val label = "上船后显示"
                g.text(font, label, x + (side - font.width(label)) / 2, y + side / 2 + 10, Material.MUTED, false)
                g.text(font, "小地图", x + 10, y + side + 4, Material.PRIMARY, false)
            }
        }
    }
}

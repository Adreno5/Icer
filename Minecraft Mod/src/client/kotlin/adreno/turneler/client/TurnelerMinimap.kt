package adreno.turneler.client

import adreno.turneler.navigation.Point2
import adreno.turneler.client.mixin.MapGuiAccessor
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import org.joml.Matrix3x2f
import kotlin.math.roundToInt

/** Submit a small scene to Minecraft's GUI pass. No pixel buffer or per-frame texture upload. */
internal class TurnelerMinimap {
    private val camera = SideCamera()
    private var bottom = 0.0
    private val open = Phase()
    private var live = Phase()
    private var range = LiveText("10 格")
    private var last: MapReading? = null
    private var centre = Point2.ZERO
    val fraction get() = open.value

    fun close() = reset()

    private fun reset() {
        last = null
        camera.reset()
        live = Phase()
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
            val pos = (player.vehicle ?: player).getPosition(partial)
            centre = Point2(pos.x, pos.z)
            bottom = pos.y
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
                val view = camera.frame(reading, centre, bottom, dt, 256)
                val radius = view.radius
                val visible = minOf(seam, divide, x + side - 5) - x - 5
                if (visible > 0) {
                    Material.rect(g, x + 5, y + 5, inner, inner, 8, 0xff172b40.toInt())
                    val state = BoatMapState(x + 5, y + 5, inner, visible, Matrix3x2f(g.pose()), reading, view)
                    (g as MapGuiAccessor).`turneler$getGuiState`().addPicturesInPictureState(state)
                }
                Material.corners(g, x + 5, y + 5, inner, inner, 8, 8, Material.SURFACE, mask = true)
                Symbol.MAP.draw(g, x + 9, y + side + 1, 14, Material.PRIMARY)
                val stats = if (reading.checkedCount == 0 && reading.rejectedCount == 0) "侧视"
                    else "探 ${reading.checkedCount}  弃 ${reading.rejectedCount}" + if (reading.limited) " · 达限" else ""
                val color = if (reading.limited) Material.ERROR else Material.MUTED
                val space = side - 75
                g.text(font, font.plainSubstrByWidth(stats, space), x + 28, y + side + 4, color, false)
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

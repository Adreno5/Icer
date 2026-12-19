package adreno.turneler.client

import adreno.turneler.navigation.Support
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** One animated surface is shared by the live overlay and the placement editor. */
object TurnelerHud : HudElement {
    private val minimap = TurnelerMinimap()
    private val clock = FrameClock()
    private val open = Phase()
    private val editing = Phase()
    private val details = Phase()
    private val throttle = KeyAxis('W', 'S')
    private val steering = KeyAxis('A', 'D')
    private var diagnostics: Reveal<List<TrialDisplay>>? = null
    private var left: Follow? = null
    private var top: Follow? = null
    private val labels = mutableMapOf<String, LiveText>()

    override fun extractRenderState(graphics: GuiGraphicsExtractor, deltaTracker: DeltaTracker) {
        val client = Minecraft.getInstance()
        if (client.gui.screen() is TurnelerConfigScreen) return
        val config = TurnelerClient.config
        draw(graphics, client.font, config, TurnelerClient.pilot.display,
            client.player != null && !config.hudHidden, false)
    }

    private fun layout(map: Boolean = TurnelerClient.config.showMinimap): HudLayout {
        val window = Minecraft.getInstance().window
        return HudLayout(window.guiScaledWidth, window.guiScaledHeight, map, window.guiScale)
    }

    fun size(): IntArray = layout().let { intArrayOf(it.width, it.height) }

    fun placed(x: Int, y: Int) = layout().placed(x, y)

    fun close() = minimap.close()

    fun contains(mouseX: Double, mouseY: Double): Boolean {
        val x = left?.value ?: return false
        val y = top?.value ?: return false
        val layout = layout()
        val card = mouseX >= x && mouseX < x + layout.card * open.value &&
            mouseY < y + (layout.top + details.value * layout.details) * layout.scale
        val map = mouseX >= x + layout.mapLeft && mouseX < x + layout.mapLeft + layout.mapSize * minimap.fraction &&
            mouseY < y + layout.mapHeight
        return mouseY >= y && (card || map)
    }

    internal fun draw(g: GuiGraphicsExtractor, font: Font, config: TurnelerConfig, data: PilotDisplay,
                      visible: Boolean, placing: Boolean) {
        val dt = clock.step()
        val t = open.step(visible, dt, 0.21)
        throttle.step(data.keys, dt)
        steering.step(data.keys, dt)
        editing.step(placing, dt)
        details.step(data.candidates.isNotEmpty(), dt, 0.21)
        val layout = layout(config.showMinimap || minimap.fraction > 0)
        val pos = layout.placed(config.hudX, config.hudY)
        if (t == 0.0 && minimap.fraction == 0.0) {
            left = null
            top = null
            labels.clear()
            diagnostics = null
            return
        }
        val px = (left ?: Follow(pos[0].toDouble()).also { left = it })
            .step(pos[0].toDouble(), dt, if (placing) 58.0 else 22.0).roundToInt()
        val py = (top ?: Follow(pos[1].toDouble()).also { top = it })
            .step(pos[1].toDouble(), dt, if (placing) 58.0 else 22.0).roundToInt()
        val travel = (abs(pos[0] - px) + abs(pos[1] - py)).coerceAtMost(12)
        val pose = g.pose()
        pose.pushMatrix()
        try {
            pose.translate(px.toFloat(), py.toFloat())
            pose.scale(layout.scale.toFloat(), layout.scale.toFloat())
            drawCards(g, font, data, layout, dt, travel, visible && config.showMinimap, placing)
        } finally {
            pose.popMatrix()
        }
    }

    private fun drawCards(g: GuiGraphicsExtractor, font: Font, data: PilotDisplay, layout: HudLayout,
                          dt: Double, travel: Int, showMap: Boolean, placing: Boolean) {
        val w = layout.cardWidth
        val pad = layout.spacing(8, 11)
        val expanded = details.value
        val h = layout.top + (layout.details * expanded).roundToInt()
        val edge = blend(Material.CONTAINER, Material.PRIMARY, editing.value)
        RideTimings.measure("map") {
            minimap.draw(g, font, layout.offset, 0, layout.side, edge, dt, showMap, placing)
        }
        if (data.candidates.isNotEmpty()) {
            val trials = diagnostics ?: Reveal(data.candidates).also { diagnostics = it }
            trials.step(data.candidates, dt, 0.05)
        }
        if (expanded == 0.0) diagnostics = null

        fun text(id: String, value: String, dx: Int, dy: Int, available: Int,
                 color: Int = Material.TEXT, end: Boolean = false, scale: Float = 1f) {
            labels.getOrPut(id) { LiveText(value) }.draw(g, font, value, dx, dy, available,
                dt, color, end, scale, if (id == "speed" || id == "plan") 0.05 else 0.12)
        }

        Material.clip(g, 0, 0, mixPixel(0, w, open.value), h) {
            Material.rect(g, 0, 0, w, h, 12, edge)
            Material.rect(g, 1, 1, w - 2, h - 2, 11, Material.SURFACE)
            Symbol.SAIL.draw(g, pad, pad - 2, 15, Material.PRIMARY)
            g.text(font, "Turneler", pad + 20, pad + 1, Material.TEXT, false)
            val support = data.support
            val badgeWidth = font.width(support) + 14
            val offIce = support == Support.NONE.label
            Material.rect(g, w - pad - badgeWidth, pad - 3, badgeWidth, 16, 8,
                if (offIce) Material.ERROR_CONTAINER else Material.SECONDARY_CONTAINER)
            g.text(font, support, w - pad - badgeWidth + 7, pad + 1,
                if (offIce) Material.ERROR else Material.ON_SECONDARY, false)
            text("status", data.status, pad, layout.spacing(23, 30), w - pad * 2, Material.MUTED)

            val speed = String.format(Locale.ROOT, "%.2f", data.speed)
            val keyY = layout.spacing(37, 46)
            val pitch = layout.spacing(17, 21)
            val keySize = pitch - 2
            val keysLeft = w - pad - 4 * pitch + 2
            val unit = "格/秒"
            val unitX = keysLeft - font.width(unit) - 6
            text("speed", speed, pad, keyY + 3, unitX - pad - 3, Material.PRIMARY, scale = 1.55f)
            g.text(font, unit, unitX, keyY + 6, Material.MUTED, false)
            "WASD".forEachIndexed { i, key ->
                val hot = (if (i % 2 == 0) throttle else steering).pressure(key)
                val cx = keysLeft + i * pitch
                val cap = key.toString()
                Material.rect(g, cx, keyY, keySize, 18, mixPixel(5, 9, hot),
                    blend(Material.HIGH, Material.PRIMARY, hot))
                g.text(font, cap, cx + (keySize - font.width(cap)) / 2, keyY + 5,
                    blend(Material.TEXT, Material.ON_PRIMARY, hot), false)
            }
            val planY = layout.spacing(66, 84)
            val divider = layout.spacing(60, 75)
            g.fill(pad, divider, w - pad, divider + 1, Material.DIVIDER)
            g.text(font, "规划", pad, planY, Material.MUTED, false)
            text("plan", data.plan, 40, planY, w - pad - 40, end = true)
            if (expanded > 0.0) {
                val top = layout.top
                g.fill(pad, top, mixPixel(pad, w - pad, expanded), top + 1, Material.DIVIDER)
                val heading = top + layout.spacing(5, 8)
                val middle = layout.spacing(40, 50)
                g.text(font, "首刻", pad, heading, Material.MUTED, false)
                g.text(font, "预演", middle, heading, Material.MUTED, false)
                val rms = "偏差 (RMS)"
                g.text(font, rms, w - pad - font.width(rms), heading, Material.MUTED, false)
                val trials = diagnostics
                trials?.visible?.forEachIndexed { i, trial ->
                    val row = heading + (i + 1) * layout.spacing(13, 14)
                    val changed = trials.incoming?.getOrNull(i)
                    val previous = trials.current.getOrNull(i)
                    val pulse = if (changed == null) 0.0 else stretch(trials.fraction)
                    g.text(font, trial.key, pad, row, Material.PRIMARY, false)
                    Material.readout(g, font, trial.support, middle, row, 45, Material.TEXT, false, 1f,
                        if (changed?.support == previous?.support) 0.0 else pulse)
                    Material.readout(g, font, trial.rms, middle + 46, row, w - pad - middle - 46, Material.TEXT, true, 1f,
                        if (changed?.rms == previous?.rms) 0.0 else pulse)
                }
            }
            val grip = mixPixel(0, 12, editing.value) + travel
            if (grip > 0) Material.rect(g, w / 2 - grip, 3, grip * 2, 2, 1, Material.PRIMARY)
        }
    }
}

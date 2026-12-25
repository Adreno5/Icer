package adreno.turneler.client

import adreno.turneler.Turneler
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import kotlin.math.roundToInt

/** Material 3 dark color roles derived from ice blue. All dimensions are GUI pixels. */
internal object Material {
    val SURFACE = 0xFF10161A.toInt()
    val CONTAINER = 0xFF1C242A.toInt()
    val HIGH = 0xFF273037.toInt()
    val HIGHEST = 0xFF343E45.toInt()
    val OUTLINE = 0xFF8B959D.toInt()
    val DIVIDER = 0xFF404950.toInt()
    val TEXT = 0xFFE5EBF0.toInt()
    val MUTED = 0xFFB9C6CF.toInt()
    val PRIMARY = 0xFF8DD3FF.toInt()
    val ON_PRIMARY = 0xFF00344C.toInt()
    val HERO = 0xFF123D55.toInt()
    val ON_HERO = 0xFFCBEAFF.toInt()
    val SECONDARY_CONTAINER = 0xFF304C5E.toInt()
    val ON_SECONDARY = 0xFFD0E9FC.toInt()
    val ERROR = 0xFFFFB4AB.toInt()
    val ERROR_CONTAINER = 0xFF5D3131.toInt()

    private val circle = Turneler.id("textures/gui/circle.png")
    private val lake = Turneler.id("textures/gui/lake.png")

    fun landscape(g: GuiGraphicsExtractor, right: Int, y: Int, height: Int) {
        val width = (height * 2.4).roundToInt()
        g.blit(RenderPipelines.GUI_TEXTURED, lake, right - width, y, 0f, 0f, width, height, 576, 240, 576, 240)
    }

    /** Non-overlapping strips and four filtered quadrants also work on translucent HUD surfaces. */
    fun rect(g: GuiGraphicsExtractor, x: Int, y: Int, w: Int, h: Int, radius: Int, color: Int,
             top: Int = radius, bottom: Int = radius) {
        if (w <= 0 || h <= 0) return
        val limit = minOf(w, h) / 2
        val a = top.coerceIn(0, limit)
        val b = bottom.coerceIn(0, limit)
        if (h > a + b) g.fill(x, y + a, x + w, y + h - b, color)
        if (a > 0 && w > 2 * a) g.fill(x + a, y, x + w - a, y + a, color)
        if (b > 0 && w > 2 * b) g.fill(x + b, y + h - b, x + w - b, y + h, color)
        corners(g, x, y, w, h, a, b, color)
    }

    /** The other half of the texture masks the square corners of the live map. */
    fun corners(g: GuiGraphicsExtractor, x: Int, y: Int, w: Int, h: Int, top: Int, bottom: Int,
                color: Int, mask: Boolean = false) {
        val u = if (mask) 64f else 0f
        fun part(dx: Int, dy: Int, r: Int, du: Float, v: Float) {
            if (r > 0) g.blit(RenderPipelines.GUI_TEXTURED, circle, dx, dy, u + du, v, r, r, 32, 32, 128, 64, color)
        }
        part(x, y, top, 0f, 0f)
        part(x + w - top, y, top, 32f, 0f)
        part(x, y + h - bottom, bottom, 0f, 32f)
        part(x + w - bottom, y + h - bottom, bottom, 32f, 32f)
    }

    inline fun clip(g: GuiGraphicsExtractor, x: Int, y: Int, right: Int, bottom: Int, render: () -> Unit) {
        if (x >= right || y >= bottom) return
        g.enableScissor(x, y, right, bottom)
        try {
            render()
        } finally {
            g.disableScissor()
        }
    }

    fun title(g: GuiGraphicsExtractor, font: Font, label: String, x: Int, y: Int, scale: Float,
              color: Int = TEXT) {
        g.pose().pushMatrix()
        g.pose().translate(x.toFloat(), y.toFloat())
        g.pose().scale(scale, scale)
        g.text(font, label, 0, 0, color, false)
        g.pose().popMatrix()
    }

    fun readout(g: GuiGraphicsExtractor, font: Font, raw: String, x: Int, y: Int, width: Int,
                color: Int, alignEnd: Boolean, scale: Float, pulse: Double) {
        val size = minOf(scale, width.toFloat() / font.width(raw).coerceAtLeast(1))
        val left = if (alignEnd) x + width - (font.width(raw) * size).roundToInt() else x
        val ink = blend(color, PRIMARY, pulse * 0.3)
        if (size == 1f) g.text(font, raw, left, y, ink, false)
        else title(g, font, raw, left, y, size, ink)
    }
}

/** Tile order in the 4 x 4 monochrome symbol sheet. */
internal enum class Symbol {
    SAIL, NAVIGATE, TUNE, DISPLAY,
    RESET, BACK, NEXT, CHECK,
    WHEEL, EYE, ROUTE, TURN,
    KEYS, TARGET, MOVE, MAP;

    fun draw(g: GuiGraphicsExtractor, x: Int, y: Int, size: Int, color: Int) {
        val u = (ordinal % 4) * 48f
        val v = (ordinal / 4) * 48f
        g.blit(RenderPipelines.GUI_TEXTURED, atlas, x, y, u, v, size, size, 48, 48, 192, 192, color)
    }

    companion object {
        private val atlas = Turneler.id("textures/gui/symbols.png")
    }
}

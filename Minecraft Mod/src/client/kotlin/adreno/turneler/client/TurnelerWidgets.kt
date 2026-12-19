package adreno.turneler.client

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.narration.NarratedElementType
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import java.math.BigDecimal
import java.util.Locale
import kotlin.math.roundToInt

/** Keep the full glyphs readable even when telemetry changes every tick. */
internal class LiveText(initial: String) {
    private val reveal = Reveal(initial)

    fun draw(g: GuiGraphicsExtractor, font: Font, value: String, x: Int, y: Int, width: Int,
             dt: Double, color: Int, alignEnd: Boolean = false, scale: Float = 1f, duration: Double = 0.11) {
        reveal.step(value, dt, duration)
        Material.readout(g, font, reveal.visible, x, y, width, color, alignEnd, scale, stretch(reveal.fraction))
    }
}

internal abstract class TurnelerWidget(
    x: Int, y: Int, width: Int, height: Int, protected val label: String, protected val font: Font,
    protected val description: String = "",
) : AbstractWidget(x, y, width, height, Component.literal(label)) {
    var dt = 0.0
    private val pointer = Phase()
    private val focus = Phase()
    private val pressure = Phase()
    private var pressing = false
    private var pulse = 0.0
    protected var heat = 0.0
    protected var pressed = 0.0

    /** Layer on-surface ink over the resting tone. Mouse clicks do not leave a focus outline. */
    protected fun surface(g: GuiGraphicsExtractor, resting: Int, radius: Int, bottomRadius: Int = radius,
                          left: Int = x, top: Int = y, w: Int = width, h: Int = height) {
        heat = pointer.step(isHovered, dt, 0.12)
        val keyboard = isFocused && Minecraft.getInstance().lastInputType.isKeyboard
        val focused = focus.step(keyboard, dt, 0.10)
        pulse = (pulse - dt).coerceAtLeast(0.0)
        pressed = pressure.step(pressing || pulse > 0, dt, 0.08)
        val fill = blend(resting, Material.TEXT, maxOf(0.08 * heat, 0.10 * focused, 0.14 * pressed))
        if (focused > 0.0) {
            Material.rect(g, left, top, w, h, radius, blend(fill, Material.PRIMARY, focused), bottom = bottomRadius)
            Material.rect(g, left + 1, top + 1, w - 2, h - 2, radius - 1, fill, bottom = bottomRadius - 1)
        } else Material.rect(g, left, top, w, h, radius, fill, bottom = bottomRadius)
        if (isHovered) handleCursor(g)
    }

    fun pulse() { pulse = 0.115 }
    protected abstract fun activate()
    protected open fun narratedValue(): String = ""

    override fun keyPressed(event: KeyEvent): Boolean {
        if (!active || !event.isConfirmation()) return super.keyPressed(event)
        pulse()
        activate()
        return true
    }

    override fun onClick(event: MouseButtonEvent, doubleClick: Boolean) {
        pressing = true
        pulse()
        activate()
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        pressing = false
        return super.mouseReleased(event)
    }

    override fun setFocused(focused: Boolean) {
        if (!focused) pressing = false
        super.setFocused(focused)
    }

    override fun updateWidgetNarration(output: NarrationElementOutput) {
        output.add(NarratedElementType.TITLE, Component.literal("$label ${narratedValue()}"))
        if (description.isNotEmpty()) output.add(NarratedElementType.HINT, Component.literal(description))
    }
}

/** A connected Material list. Keep supporting text clear of the trailing control. */
internal abstract class SettingCard(
    protected val layout: SettingsLayout, label: String, font: Font, description: String,
    private val icon: Symbol?, reserved: Int, slider: Boolean = false,
) : TurnelerWidget(layout.contentX, 0, layout.contentW, 0, label, font, description) {
    private val inset = if (icon == null) 14 else 41
    private val textWidth = (width - inset - 14 - reserved).coerceAtLeast(20)
    private val lines = font.split(Component.literal(description), textWidth)
    var first = false
    var last = false

    init { height = layout.rowHeight(lines.size, slider) }

    protected fun content(g: GuiGraphicsExtractor, valueWidth: Int = 0) {
        surface(g, Material.CONTAINER, if (first) 13 else 3, if (last) 13 else 3)
        icon?.draw(g, x + 13, y + layout.labelY, 16, Material.PRIMARY)
        val size = minOf(1.12f, (textWidth - valueWidth).toFloat() / font.width(label).coerceAtLeast(1))
        Material.title(g, font, label, x + inset, y + layout.labelY, size)
        lines.forEachIndexed { index, line ->
            g.text(font, line, x + inset, y + layout.supportingY + index * 12, Material.MUTED, false)
        }
    }
}

internal class TurnelerToggle(layout: SettingsLayout, label: String, font: Font, description: String, icon: Symbol?,
                              private val read: () -> Boolean, private val write: (Boolean) -> Unit) :
    SettingCard(layout, label, font, description, icon, 44) {
    private val on = Phase(read())
    override fun activate() = write(!read())
    override fun narratedValue() = if (read()) "开启" else "关闭"

    override fun extractWidgetRenderState(g: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
        content(g)
        val t = on.step(read(), dt, 0.17)
        val left = right - 46
        val cy = y + height / 2
        val rim = blend(Material.OUTLINE, Material.PRIMARY, t)
        Material.rect(g, left, cy - 10, 32, 20, 10, rim)
        Material.rect(g, left + 1, cy - 9, 30, 18, 9, blend(Material.HIGHEST, rim, t))
        val cx = left + 10 + mixPixel(0, 12, t)
        val r = mixPixel(5, 8, t) + pressed.roundToInt()
        val thumb = blend(Material.MUTED, Material.ON_PRIMARY, t)
        Material.rect(g, cx - r, cy - r, r * 2, r * 2, r, thumb)
        if (t > 0.5) Symbol.CHECK.draw(g, cx - 6, cy - 6, 12, blend(thumb, Material.PRIMARY, t * 2 - 1))
    }
}

internal class TurnelerSlider(
    layout: SettingsLayout, label: String, font: Font, description: String, icon: Symbol?,
    private val minValue: Double, private val upperBound: () -> Double, private val step: Double,
    private val read: () -> Double, private val write: (Double) -> Unit, private val unit: String,
) : SettingCard(layout, label, font, description, icon, 0, slider = true) {
    private val decimals = BigDecimal.valueOf(step).stripTrailingZeros().scale().coerceIn(0, 8)
    private val railWidth get() = (width - 32).coerceAtLeast(1)
    private val railLeft get() = x + 16
    private val railY get() = bottom - layout.sliderInset
    private val maxValue get() = upperBound().coerceAtLeast(minValue)
    private fun value() = read().coerceIn(minValue, maxValue)
    private fun ratio() = (value() - minValue) / (maxValue - minValue).coerceAtLeast(1e-9)
    private val thumb = Follow(railWidth * ratio())
    private var dragging = false

    override fun narratedValue() = String.format(Locale.ROOT, "%.${decimals}f", value()) + unit
    override fun activate() = Unit

    private fun updateFromMouse(mouseX: Double) {
        val fraction = ((mouseX - railLeft) / railWidth).coerceIn(0.0, 1.0)
        val target = minValue + ((maxValue - minValue) * fraction / step).roundToInt() * step
        write(target.coerceIn(minValue, maxValue))
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        if (!active) return false
        when {
            event.isLeft() -> write((value() - step).coerceAtLeast(minValue))
            event.isRight() -> write((value() + step).coerceAtMost(maxValue))
            else -> return super.keyPressed(event)
        }
        pulse()
        return true
    }

    override fun onClick(event: MouseButtonEvent, doubleClick: Boolean) {
        super.onClick(event, doubleClick)
        dragging = kotlin.math.abs(event.y() - railY) <= 11
        if (dragging) updateFromMouse(event.x())
    }

    override fun mouseDragged(event: MouseButtonEvent, dragX: Double, dragY: Double): Boolean {
        if (!active || !dragging) return false
        updateFromMouse(event.x())
        return true
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        dragging = false
        return super.mouseReleased(event)
    }

    override fun extractWidgetRenderState(g: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
        val digits = narratedValue()
        val badge = font.width(digits) + 16
        content(g, badge + 8)
        val baseline = y + layout.labelY
        val pad = if (layout.dense) 3 else 5
        Material.rect(g, right - 14 - badge, baseline - pad, badge, 9 + pad * 2, 6, Material.SECONDARY_CONTAINER)
        g.text(font, digits, right - 6 - badge, baseline, Material.ON_SECONDARY, false)

        val target = railWidth * ratio()
        if (dragging) thumb.value = target
        val pos = railLeft + thumb.step(target, dt, 30.0).roundToInt()
        val end = railLeft + railWidth
        val color = blend(Material.PRIMARY, Material.TEXT, heat * 0.3)
        Material.rect(g, railLeft, railY - 4, pos - 5 - railLeft, 8, 4, color)
        Material.rect(g, pos + 5, railY - 4, end - pos - 5, 8, 4, Material.HIGHEST)
        if (pos < end - 10) Material.rect(g, end - 5, railY - 1, 2, 2, 1, Material.MUTED)
        val handle = mixPixel(4, 2, pressed)
        Material.rect(g, pos - handle / 2, railY - 10, handle, 20, 2, color)
    }
}

internal class TurnelerLink(layout: SettingsLayout, label: String, font: Font, description: String,
                            icon: Symbol, private val action: () -> Unit) :
    SettingCard(layout, label, font, description, icon, 20) {
    override fun activate() = action()

    override fun extractWidgetRenderState(g: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
        content(g)
        Symbol.NEXT.draw(g, right - 27 + mixPixel(0, 2, heat), y + height / 2 - 7, 14,
            blend(Material.MUTED, Material.PRIMARY, heat))
    }
}

package adreno.turneler.client

import adreno.turneler.navigation.IcerParameter
import adreno.turneler.navigation.IcerSettings
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import kotlin.math.roundToInt

/** A Material navigation drawer becomes a bottom bar when space is limited. */
class TurnelerConfigScreen(private val client: Minecraft, private val config: TurnelerConfig) :
    Screen(Component.literal("Turneler")) {
    private enum class Page(val key: String, val label: String, val icon: Symbol) {
        DRIVE("drive", "驾驶", Symbol.NAVIGATE),
        TUNING("tuning", "调校", Symbol.TUNE),
        DISPLAY("display", "显示", Symbol.DISPLAY)
    }
    private data class Location(val page: Page, val group: String? = null)

    private val view = config.settingsView.sanitize()
    private val initial = Page.entries.first { it.key == view.page }
    private var target = Location(initial, view.group.takeIf { initial == Page.TUNING })
    private var pages = Reveal(target)
    private val sheets = mutableMapOf<Location, Sheet>()
    private val chrome = arrayListOf<TurnelerWidget>()
    private val clock = FrameClock()
    private val shell = Phase()
    private lateinit var layout: SettingsLayout
    private var closing = false
    private var positioning = false
    private var hudDragging = false
    private var barDragging = false
    private var grabX = 0.0
    private var grabY = 0.0

    private val contentX get() = layout.contentX
    private val contentW get() = layout.contentW
    private val viewportTop get() = layout.viewportTop
    private val viewportBottom get() = layout.viewportBottom
    private val viewport get() = layout.viewport
    private val current get() = sheets.getValue(target)
    private val settled get() = pages.current == target && pages.incoming == null

    override fun init() {
        layout = SettingsLayout(width, height)
        clampHud()
        pages = Reveal(target)
        sheets.clear()
        chrome.clear()
        Page.entries.forEach { page ->
            chrome += object : TurnelerWidget(layout.navX(page.ordinal), layout.navY(page.ordinal),
                layout.navW, layout.navH, page.label, this.font) {
                private val selected = Phase(target.page == page)

                override fun activate() {
                    val group = if (page == Page.TUNING && target.page != page) view.group else null
                    navigate(Location(page, group))
                }

                override fun narratedValue() = if (target.page == page) "已选中" else ""

                override fun extractWidgetRenderState(g: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
                    val t = selected.step(target.page == page, dt, 0.16)
                    val ink = blend(Material.MUTED, Material.ON_SECONDARY, t)
                    val tone = blend(Material.CONTAINER, Material.SECONDARY_CONTAINER, t)
                    if (layout.compact) {
                        val centre = x + width / 2
                        val span = mixPixel(28, 44, t)
                        surface(g, tone, 11, left = centre - span / 2, top = y + 1, w = span, h = 21)
                        page.icon.draw(g, centre - 7, y + 4, 14, ink)
                        g.text(font, label, centre - font.width(label) / 2, y + 25, ink, false)
                    } else {
                        surface(g, tone, height / 2)
                        page.icon.draw(g, x + 13, y + 8, 16, ink)
                        g.text(font, label, x + 39, y + 12, ink, false)
                    }
                }
            }
        }
        val resetW = font.width("恢复默认") + 36
        chrome += object : TurnelerWidget(contentX + contentW - resetW, layout.y + layout.topBar / 2 - 12,
            resetW, 24, "恢复默认", this.font) {
            override fun activate() = resetPage()
            override fun extractWidgetRenderState(g: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
                surface(g, Material.HIGH, 12)
                Symbol.RESET.draw(g, x + 9, y + 5, 14, Material.PRIMARY)
                g.text(font, label, x + 26, y + 8, Material.PRIMARY, false)
            }
        }
        sheets[target] = Sheet(target)
        registerPage()
    }

    private fun registerPage() {
        clearFocus()
        clearWidgets()
        setDragging(false)
        barDragging = false
        chrome.forEach { addRenderableWidget(it) }
        current.back?.let { addRenderableWidget(it) }
        current.rows.forEach { addRenderableWidget(it) }
    }

    private inner class Sheet(val location: Location) {
        val rows = mutableListOf<SettingCard>()
        val back = location.group?.let {
            object : TurnelerWidget(contentX, layout.y + layout.topBar / 2 - 12, 24, 24, "返回调校", this@TurnelerConfigScreen.font) {
                override fun activate() = navigate(Location(Page.TUNING))
                override fun extractWidgetRenderState(g: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
                    surface(g, Material.SURFACE, 12)
                    Symbol.BACK.draw(g, x + 4, y + 4, 16, Material.TEXT)
                }
            }
        }
        private val status = LiveText(TurnelerClient.pilot.display.status)
        private val header: Int
        private val bar = Phase()
        private val total: Int
        val maxScroll: Int
        var scroll: Int
        val offset: Follow

        init {
            when (location.page) {
                Page.DRIVE -> {
                    toggle(Symbol.WHEEL, "自动驾驶", "上船后沿前方冰面行驶。", { config.enabled }) { config.enabled = it }
                    slider("路线视野", "向前找多远的路。视野越远，越早看见弯道。", 24.0, { 72.0 }, 1.0,
                        { config.icerHorizon.toDouble() }, { config.icerHorizon = it.roundToInt() }, " 格", Symbol.EYE)
                }
                Page.TUNING -> {
                    if (location.group == null) {
                        IcerParameter.entries.groupBy { it.group }.forEach { (name, parameters) ->
                            val preview = parameters.take(2).joinToString("、") { it.label }
                            val icon = when (name) {
                                IcerParameter.PATH_NODE_BUDGET.group -> Symbol.ROUTE
                                IcerParameter.CURVATURE_SPAN.group -> Symbol.TURN
                                IcerParameter.PLAN_TICKS.group -> Symbol.KEYS
                                else -> Symbol.TARGET
                            }
                            rows += TurnelerLink(layout, name, font,
                                if (parameters.size > 2) "$preview 等 ${parameters.size} 项" else preview, icon) {
                                navigate(Location(Page.TUNING, name))
                            }
                        }
                    } else {
                        IcerParameter.entries.filter { it.group == location.group }.forEach { p ->
                            slider(p.label, p.description, p.minimum, { p.maximum }, p.step,
                                { p.sanitize(config.parameters[p.key]) },
                                { config.parameters = IcerSettings(config.parameters + (p.key to p.sanitize(it))).toMap() }, p.unit)
                        }
                    }
                }
                Page.DISPLAY -> {
                    toggle(Symbol.ROUTE, "路线预览", "在冰面上标出前方路线。", { config.showRoute }) { config.showRoute = it }
                    toggle(Symbol.EYE, "透过方块显示", "即使被挡住，也能看到路线。", { config.alwaysOnTop }) { config.alwaysOnTop = it }
                    startGroup()
                    toggle(Symbol.DISPLAY, "状态栏", "控制驾驶信息和小地图。", { !config.hudHidden }) { config.hudHidden = !it }
                    rows += TurnelerLink(layout, "拖动调整位置", font, "用鼠标拖动或按方向键微调。按 Esc 返回。", Symbol.MOVE) {
                        clampHud()
                        positioning = true
                    }
                    toggle(Symbol.MAP, "小地图", "玩家朝向始终向上。过弯时看近处，提速后看得更远。", { config.showMinimap }) {
                        config.showMinimap = it
                        clampHud()
                    }
                    startGroup()
                    slider("水平位置", "状态栏离屏幕左侧的距离。", 0.0, { maxOf(0, width - TurnelerHud.size()[0]).toDouble() }, 1.0,
                        { config.hudX.toDouble() }, { config.hudX = it.roundToInt() }, " px")
                    slider("垂直位置", "状态栏离屏幕顶部的距离。", 0.0, { maxOf(0, height - TurnelerHud.size()[1]).toDouble() }, 1.0,
                        { config.hudY.toDouble() }, { config.hudY = it.roundToInt() }, " px")
                }
            }
            rows.firstOrNull()?.first = true
            rows.lastOrNull()?.last = true
            for (i in 1 until rows.size) rows[i].first = rows[i - 1].last
            val body = rows.sumOf { it.height + gapAfter(it) }
            header = if (location.page == Page.DRIVE) layout.heroHeight(body) + 8 else 0
            total = header + body
            maxScroll = layout.maxScroll(total)
            scroll = view.scrollFor(location.page.key, location.group).coerceIn(0, maxScroll)
            offset = Follow(scroll.toDouble())
            positionRows()
            remember()
        }

        private fun startGroup() {
            rows.last().last = true
        }

        private fun gapAfter(row: SettingCard) = when {
            row === rows.last() -> 0
            row.last -> 8
            else -> 2
        }

        private fun toggle(icon: Symbol, label: String, desc: String, read: () -> Boolean, write: (Boolean) -> Unit) {
            rows += TurnelerToggle(layout, label, font, desc, icon, read, write)
        }

        private fun slider(label: String, desc: String, min: Double, max: () -> Double, step: Double,
                           read: () -> Double, write: (Double) -> Unit, unit: String, icon: Symbol? = null) {
            rows += TurnelerSlider(layout, label, font, desc, icon, min, max, step, read, write, unit)
        }

        fun remember() = view.remember(location.page.key, location.group, scroll)

        fun scrollTo(destination: Int) {
            scroll = destination.coerceIn(0, maxScroll)
            remember()
        }

        private fun positionRows() {
            var next = viewportTop + header - offset.value.roundToInt()
            rows.forEach { row ->
                row.y = next
                next += row.height + gapAfter(row)
            }
        }

        private val thumb get() = minOf(viewport, maxOf(18, viewport * viewport / total.coerceAtLeast(1)))
        private val thumbY get() = viewportTop + ((viewport - thumb) * offset.value / maxScroll.coerceAtLeast(1)).roundToInt()

        fun dragBar(mouseY: Double, start: Boolean = false) {
            if (start) {
                grabY = if (mouseY >= thumbY && mouseY < thumbY + thumb) mouseY - thumbY else thumb * 0.5
            }
            scrollTo(((mouseY - viewportTop - grabY) * maxScroll / maxOf(1, viewport - thumb)).roundToInt())
        }

        fun render(g: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float, dt: Double) {
            val title = location.group ?: location.page.label
            val cy = layout.y + layout.topBar / 2
            var titleX = contentX
            if (back != null) {
                back.dt = dt
                back.extractRenderState(g, mouseX, mouseY, delta)
                titleX += 30
            } else if (layout.compact) {
                Symbol.SAIL.draw(g, titleX + 2, cy - 8, 16, Material.PRIMARY)
                g.text(font, "Turneler", titleX + 23, cy - 4, Material.TEXT, false)
                titleX += font.width("Turneler") + 37
            }
            val size = if (layout.compact) 1.25f else 1.55f
            val scale = minOf(size, (chrome.last().x - titleX - 6).toFloat() / font.width(title).coerceAtLeast(1))
            Material.title(g, font, title, titleX, cy - (4 * scale).roundToInt(), scale)
            offset.step(scroll.toDouble(), dt, if (barDragging) 45.0 else 22.0)
            positionRows()
            Material.clip(g, contentX, viewportTop, contentX + contentW, viewportBottom) {
                if (header > 0) {
                    val top = viewportTop - offset.value.roundToInt()
                    val h = header - 8
                    Material.rect(g, contentX, top, contentW, h, (h * 0.175).roundToInt(), Material.HERO)
                    Material.landscape(g, contentX + contentW, top, h)
                    val padding = if (h < 54) 14 else 18
                    val tx = contentX + padding
                    val mid = top + h / 2
                    if (h >= 44) g.text(font, "驾驶状态", tx, mid - 15, Material.PRIMARY, false)
                    status.draw(g, font, TurnelerClient.pilot.display.status, tx, mid + (if (h >= 44) 2 else -5),
                        contentW - padding - 2 * h, dt, Material.ON_HERO, scale = if (h < 54) 1.2f else 1.45f)
                }
                for (row in rows) {
                    if (row.bottom <= viewportTop || row.y >= viewportBottom) continue
                    row.dt = dt
                    row.extractRenderState(g, mouseX, mouseY, delta)
                }
            }
            if (maxScroll > 0) {
                val over = barDragging || (mouseX in layout.right - layout.inset until layout.right && mouseY in viewportTop until viewportBottom)
                val progress = bar.step(over, dt)
                val thickness = mixPixel(2, 5, progress)
                Material.rect(g, layout.right - layout.inset / 2 - thickness / 2, thumbY, thickness, thumb, 2,
                    blend(Material.DIVIDER, Material.PRIMARY, progress))
            }
        }
    }

    private fun navigate(location: Location) {
        if (target == location) return
        current.remember()
        target = location
        sheets.getOrPut(target) { Sheet(target) }.remember()
        registerPage()
    }

    private fun resetPage() {
        when (target.page) {
            Page.DRIVE -> {
                config.enabled = true
                config.icerHorizon = 48
            }
            Page.DISPLAY -> {
                config.showRoute = true
                config.alwaysOnTop = true
                config.hudHidden = false
                config.showMinimap = true
                config.hudX = 6
                config.hudY = 6
                clampHud()
            }
            Page.TUNING -> {
                val defaults = IcerParameter.entries.filter { target.group == null || it.group == target.group }
                config.parameters = config.parameters + defaults.associate { it.key to it.default }
            }
        }
        config.sanitize()
    }

    override fun setFocused(listener: GuiEventListener?) {
        super.setFocused(listener)
        if (listener !is SettingCard || listener !in current.rows) return
        val scroll = current.offset.value.roundToInt()
        if (listener.y < viewportTop) current.scrollTo(scroll + listener.y - viewportTop)
        else if (listener.bottom > viewportBottom) current.scrollTo(scroll + listener.bottom - viewportBottom)
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        if (closing) return true
        if (positioning) {
            when (event.key()) {
                InputConstants.KEY_ESCAPE, InputConstants.KEY_RETURN -> endPositioning()
                InputConstants.KEY_LEFT -> config.hudX--
                InputConstants.KEY_RIGHT -> config.hudX++
                InputConstants.KEY_UP -> config.hudY--
                InputConstants.KEY_DOWN -> config.hudY++
                else -> return false
            }
            clampHud()
            return true
        }
        if (!settled && event.key() != InputConstants.KEY_ESCAPE) return true
        return super.keyPressed(event)
    }

    override fun mouseScrolled(x: Double, y: Double, horizontal: Double, vertical: Double): Boolean {
        if (closing || positioning || !settled || !layout.inViewport(x, y)) return false
        if (!isDragging && !barDragging) current.scrollTo(current.scroll - (vertical * 46).roundToInt())
        return true
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (closing || event.button() != InputConstants.MOUSE_BUTTON_LEFT) return false
        if (positioning) {
            if (!TurnelerHud.contains(event.x(), event.y())) return false
            hudDragging = true
            grabX = event.x() - config.hudX
            grabY = event.y() - config.hudY
            return true
        }
        if (shell.value < 0.95) return false
        val inside = layout.inViewport(event.x(), event.y())
        if (settled && inside && current.maxScroll > 0 && event.x() >= layout.right - layout.inset) {
            barDragging = true
            current.dragBar(event.y(), true)
            return true
        }
        val widget = chrome.firstOrNull { (settled || it !== chrome.last()) && it.isMouseOver(event.x(), event.y()) }
            ?: if (!settled) null
            else if (inside) current.rows.firstOrNull { it.isMouseOver(event.x(), event.y()) }
            else current.back?.takeIf { it.isMouseOver(event.x(), event.y()) }
        if (widget == null) return false
        setFocused(widget)
        setDragging(true)
        return widget.mouseClicked(event, doubleClick)
    }

    override fun mouseDragged(event: MouseButtonEvent, dx: Double, dy: Double): Boolean {
        if (closing) return false
        if (hudDragging) {
            config.hudX = (event.x() - grabX).roundToInt()
            config.hudY = (event.y() - grabY).roundToInt()
            clampHud()
            return true
        }
        if (barDragging) {
            current.dragBar(event.y())
            return true
        }
        return !positioning && super.mouseDragged(event, dx, dy)
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        val handled = hudDragging || barDragging
        hudDragging = false
        barDragging = false
        return super.mouseReleased(event) || handled
    }

    private fun clampHud() {
        val corner = TurnelerHud.placed(config.hudX, config.hudY)
        config.hudX = corner[0]
        config.hudY = corner[1]
    }

    private fun endPositioning() {
        hudDragging = false
        positioning = false
        clampHud()
    }

    override fun onClose() {
        if (positioning) endPositioning() else closing = true
    }

    override fun tick() {
        if (closing && shell.value == 0.0 && client.gui.screen() === this) client.gui.setScreen(null)
    }

    override fun removed() {
        current.remember()
        config.save()
        super.removed()
    }

    /** Share the live HUD's reveal as settings take over and give the screen back. */
    override fun extractBackground(g: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
        TurnelerHud.draw(g, font, config, TurnelerClient.pilot.display, positioning || closing && !config.hudHidden, positioning)
    }

    override fun extractRenderState(g: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
        val dt = clock.step()
        val t = shell.step(!positioning && !closing, dt, if (closing) 0.15 else 0.22)
        if (t == 0.0) return
        g.fill(0, 0, width, height, mixPixel(0, 126, t) shl 24)
        val x = layout.x
        val y = layout.y
        val w = layout.w
        val h = layout.h
        g.pose().pushMatrix()
        try {
            val scale = (0.92 + 0.08 * t).toFloat()
            g.pose().translate(width * (1 - scale) / 2, height * (1 - scale) / 2 + mixPixel(10, 0, t))
            g.pose().scale(scale, scale)
            Material.rect(g, x, y + 3, w, h, 20, mixPixel(0, 70, t) shl 24)
            Material.rect(g, x, y, w, h, 20, Material.CONTAINER)
            if (layout.compact) {
                Material.rect(g, x, y, w, h - 46, 20, Material.SURFACE, bottom = 0)
            } else {
                Material.rect(g, x + layout.side, y, w - layout.side, h, 20, Material.SURFACE)
                Symbol.SAIL.draw(g, x + 17, y + 14, 20, Material.PRIMARY)
                Material.title(g, font, "Turneler", x + 43, y + 19, 1.28f)
            }
            pages.step(target, dt, 0.20)
            val page = sheets.getValue(pages.visible)
            chrome.forEach {
                it.dt = dt
                it.extractRenderState(g, mouseX, mouseY, delta)
            }
            page.render(g, if (settled) mouseX else -1, if (settled) mouseY else -1, delta, dt)
            if (pages.incoming != null) {
                val fade = 1.0 - kotlin.math.abs(2 * pages.fraction - 1)
                val tint = blend(Material.SURFACE and 0xFFFFFF, Material.SURFACE, fade)
                Material.rect(g, contentX, y + 2, contentW, viewportBottom - y - 2, 12, tint)
            }
            if (t < 1.0) {
                Material.rect(g, x, y, w, h, 20, blend(Material.SURFACE, Material.SURFACE and 0xFFFFFF, t))
            }
        } finally {
            g.pose().popMatrix()
        }
    }
}

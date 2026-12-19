package adreno.turneler.client

/** Shares the same bounds between painting, clipping, pointer hits and keyboard scrolling. */
class SettingsLayout(width: Int, height: Int) {
    val compact = width < 432 || height < 200
    private val margin = if (compact) 6 else 10
    val w = minOf(548, width - 2 * margin)
    val h = minOf(288, height - 2 * margin)
    val x = (width - w) / 2
    val y = (height - h) / 2
    val right = x + w
    val bottom = y + h
    val side = if (compact) 0 else 116
    val inset = if (compact) 10 else 16
    val contentX = x + side + inset
    val contentW = w - side - 2 * inset
    val topBar = if (compact) 36 else 48
    val viewportTop = y + topBar
    val viewportBottom = bottom - if (compact) 50 else 14
    val viewport = (viewportBottom - viewportTop).coerceAtLeast(1)
    val navW = if (compact) (w - 12) / 3 else side - 20
    val navH = if (compact) 38 else 32
    fun navX(index: Int) = if (compact) x + (w - 3 * navW) / 2 + index * navW else x + 10
    fun navY(index: Int) = if (compact) bottom - 42 else viewportTop + index * 38
    fun inViewport(mx: Double, my: Double) =
        mx >= contentX && mx < right && my >= viewportTop && my < viewportBottom

    val dense = viewport < 178
    val labelY = if (dense) 6 else 11
    val supportingY = if (dense) 21 else 28
    val sliderInset = if (dense) 15 else 19
    fun rowHeight(lines: Int, slider: Boolean) = (if (dense) 26 else 38) + lines * 12 +
        (if (!slider) 0 else if (dense) 20 else 24)

    fun heroHeight(rowsHeight: Int) = (viewport - rowsHeight - 8).coerceIn(if (dense) 36 else 44, 80)
    fun maxScroll(total: Int) = maxOf(0, total - viewport)
}

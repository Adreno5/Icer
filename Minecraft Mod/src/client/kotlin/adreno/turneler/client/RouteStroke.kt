package adreno.turneler.client

import adreno.turneler.navigation.Point2

/** One published stroke per frame. A replacement can invalidate the entire old tail.
 * Smooth the reveal and boat camera, never interpolate between mutually exclusive paths. */
class RouteStroke {
    private var line = emptyList<Point2>()
    private var trim = 0.0

    fun settle(mounted: Boolean) {
        if (!mounted) replace(emptyList())
    }

    fun replace(points: List<Point2>, start: Double = 0.0) {
        line = points
        trim = start
    }

    fun draw(amount: Double, render: (List<Point2>, Double, Double) -> Unit) {
        if (line.size > 1 && amount > .0) render(line, trim, amount)
    }
}

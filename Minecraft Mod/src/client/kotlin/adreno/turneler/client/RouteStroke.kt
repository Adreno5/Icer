package adreno.turneler.client

import adreno.turneler.navigation.Point2
import kotlin.math.exp
import kotlin.math.min

/** Replace a polyline by tracing the new one over the old one. Never blend across a corner. */
internal class RouteStroke {
    private var old = emptyList<Point2>()
    private var line = emptyList<Point2>()
    private var requested = emptyList<Point2>()
    private var seam = 1.0
    private var trim = 0.0
    private var oldTrim = 0.0
    private var requestedTrim = 0.0

    fun settle(mounted: Boolean) {
        if (!mounted) replace(emptyList())
        old = emptyList()
        line = requested
        seam = 1.0
        trim = requestedTrim
        oldTrim = 0.0
    }

    fun replace(points: List<Point2>, start: Double = 0.0) {
        requested = points
        requestedTrim = start
    }

    fun draw(dt: Double, amount: Double,
             render: (List<Point2>, Double, Double, Double, Boolean) -> Unit) {
        if (line !== requested) {
            val skip = line.size - requested.size
            if (requested.isNotEmpty() && skip >= 0 && line.subList(skip, line.size) == requested) {
                // Retract the executed part without shifting any future point.
                trim = min(skip.toDouble(), trim + dt * 20.0)
                if (trim >= skip) {
                    line = requested
                    trim = 0.0
                }
            } else if (seam == 1.0) {
                old = line
                oldTrim = trim
                line = requested
                trim = requestedTrim
                seam = 0.0
            }
        }
        if (line === requested) trim += (requestedTrim - trim) * (1 - exp(-dt * 32))
        seam = min(1.0, seam + dt / 0.15)
        val edge = ease(seam)
        render(line, trim, 0.0, min(edge, amount), false)
        if (edge < amount) render(old, oldTrim, edge, amount, true)
        if (edge == 1.0) old = emptyList()
    }
}

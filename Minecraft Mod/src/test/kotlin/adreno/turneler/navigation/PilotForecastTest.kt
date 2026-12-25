package adreno.turneler.navigation

import java.util.concurrent.Executor
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PilotForecastTest {
    private fun course(web: Boolean) = IceVolume.Builder(-18..18, -4..4, -10..90).apply {
        for (x in -2..2) for (z in -8..76) block(x, -1, z, true)
        if (web) web(0, 0, 12)
    }.build()

    @Test fun futureInputMustMatchTheExactObservationAndMap() {
        val field = course(false)
        val terrain = field.slice(.0)
        val changed = course(true)
        val settings = IcerSettings(mapOf("plan_reuse" to 1.0))
        val initial = field.measure(BoatState(Point2(.5, .5), Point2.ZERO, .0, .0))
        for (variation in 0..8) {
            var late: Runnable? = null
            val forecast = PilotForecast(Executor { if (variation == 8) late = it else it.run() })
            val sync = LocalPilot()
            val key = forecast.next(initial, terrain, field, settings, 36, 0L, true)
            assertEquals(sync.next(initial, terrain, settings, 36, 0L) { field }, key)
            val predicted = field.measure(field.resolve(initial, key)!!)
            forecast.prepare(predicted, field, terrain, field, settings, 36, 1L, true)
            val current = when (variation) {
                1 -> predicted.copy(yaw = Math.nextUp(predicted.yaw))
                2 -> predicted.copy(velocity = Point2(.03, .0))
                3 -> predicted.copy(position = predicted.position + Point2(-.3, .0))
                4 -> predicted.copy(webbed = true)
                else -> predicted
            }
            val tick = if (variation == 5) 2L else 1L
            val snapshot = if (variation == 6) changed else field
            val map = if (variation == 6) snapshot.slice(.0) else terrain
            val inspect = variation != 7
            val actual = forecast.next(current, map, snapshot, settings, 36, tick, inspect)
            late?.run()
            val expected = sync.next(current, map, settings, 36, tick, inspect) { snapshot }
            assertEquals(expected, actual, "case=$variation")
            assertEquals(sync.controller.trajectory, forecast.pilot.controller.trajectory, "case=$variation")
            assertEquals(if (variation == 0) 1 else 0, forecast.hits, "case=$variation")
            forecast.reset()
            assertNull(forecast.pilot.route)
        }
    }
}

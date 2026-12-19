package adreno.turneler.navigation

import java.util.concurrent.*

/**
 * Speculate by one tick on immutable terrain. The render thread never waits for a worker.
 * A missed prediction is just a cache miss, with the same synchronous safety checks.
 */
class PilotForecast(private val executor: Executor) {
    var pilot = LocalPilot()
        private set
    private data class Forecast(val tick: Long, val expected: BoatState, val map: IceTerrain,
                                val field: IceVolume, val settings: IcerSettings, val horizon: Int,
                                val inspect: Boolean, val job: FutureTask<Pair<LocalPilot, BoatInput>>)
    private var pending: Forecast? = null
    var hits = 0
        private set
    var lastMiss: String? = null
        private set

    fun reset() {
        pending?.job?.cancel(true)
        pending = null
        pilot.reset()
        hits = 0
        lastMiss = null
    }

    fun next(state: BoatState, map: IceTerrain, field: IceVolume, settings: IcerSettings, horizon: Int,
             tick: Long, inspect: Boolean): BoatInput {
        val cached = pending
        pending = null
        lastMiss = when {
            cached == null -> null
            cached.tick != tick || cached.settings !== settings || cached.horizon != horizon ||
                cached.inspect != inspect -> "context"
            cached.map !== map || cached.field !== field -> "terrain"
            !pilot.controller.sameObservation(cached.expected, state) -> "observation"
            !cached.job.isDone || cached.job.isCancelled -> "late"
            else -> null
        }
        if (cached != null && lastMiss == null) {
            // isDone includes exceptional completion. Retry on the client so the ordinary
            // error handler still reports any reproducible failure and releases inputs.
            val result = try { cached.job.get() } catch (_: ExecutionException) { null }
            if (result != null) {
                pilot = result.first
                hits++
                return result.second
            }
        }
        cached?.job?.cancel(true)
        return pilot.next(state, map, settings, horizon, tick, inspect) { field }
    }

    fun prepare(expected: BoatState, current: IceVolume, map: IceTerrain, field: IceVolume,
                settings: IcerSettings, horizon: Int, tick: Long, inspect: Boolean) {
        if (current === field && !pilot.needsSolve(expected)) return
        val forecast = pilot.fork()
        val job = FutureTask {
            forecast to forecast.next(expected, map, settings, horizon, tick, inspect) { field }
        }
        pending?.job?.cancel(true)
        pending = Forecast(tick, expected, map, field, settings, horizon, inspect, job)
        executor.execute(job)
    }
}

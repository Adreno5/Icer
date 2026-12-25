package adreno.turneler.client

import adreno.turneler.navigation.*
import adreno.turneler.client.mixin.WebContactAccessor
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import org.slf4j.LoggerFactory
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.floor

/** Vanilla owns the boat. This hook changes only the four inputs, once per controlBoat. */
class BoatPilot(private val config: TurnelerConfig) : AutoCloseable {
    private val logger = LoggerFactory.getLogger(BoatPilot::class.java)
    private val worker = Executors.newSingleThreadExecutor { work ->
        Thread(work, "Icer next input").apply { isDaemon = true }
    }
    private val forecast = PilotForecast(worker)
    private val pilot get() = forecast.pilot
    private val lines = RouteOverlay()
    private var boat: AbstractBoat? = null
    private var map: IceTerrain? = null
    private var volume: IceVolume? = null
    private var adapter: MinecraftTerrain? = null
    private fun terrainFor(vehicle: AbstractBoat): MinecraftTerrain =
        adapter?.takeIf { it.matches(vehicle.level(), vehicle) }
            ?: MinecraftTerrain(vehicle.level(), vehicle).also { adapter = it }
    private var source = config.parameters
    private var settings = IcerSettings(source)
    private var lastError = 0L
    private var reading: PilotDisplay? = null
    private var manualSpeed = 0.0
    var mapReading: MapReading? = null
        private set
    val display: PilotDisplay get() = when {
        !config.enabled -> PilotDisplay("自动驾驶已关闭", manualSpeed, "", "待机", "已暂停")
        else -> reading ?: PilotDisplay("乘坐冰船后开始", 0.0, "", "待机", "等待上船")
    }

    fun controlBoat(client: Minecraft, boat: AbstractBoat, angularVelocity: Float,
                    medium: String, bubble: Int, submerged: Int, lastYd: Double) {
        val player = client.player ?: return
        val level = client.level ?: return
        if (boat.controllingPassenger !== player || boat.level() !== level) return
        if (!config.enabled) {
            // LocalPlayer.rideTick already supplied the manual input.
            reset()
            return
        }
        if (this.boat !== boat || config.parameters != source) {
            reset()
            this.boat = boat
            source = config.parameters
            settings = IcerSettings(source)
        }
        val state = BoatState(Point2(boat.x, boat.z), Point2(boat.deltaMovement.x, boat.deltaMovement.z),
            Math.toRadians(boat.yRot.toDouble()), Math.toRadians(angularVelocity.toDouble()), y = boat.y,
            vy = boat.deltaMovement.y, medium = BoatMedium.valueOf(medium), bubbleTime = bubble,
            underwaterTicks = submerged, lastYd = lastYd,
            webbed = (boat as WebContactAccessor).`turneler$getStuckMultiplier`().x == .25)
        val input = try {
            val reader = terrainFor(boat)
            val field = RideTimings.measure("volume") {
                reader.volume(config.icerHorizon + 3, settings.int(IcerParameter.DROP_DEPTH), volume)
            }
            volume = field
            val terrain = RideTimings.measure("slice") { reader.slice(field, state.y) }
            map = terrain
            val palette = reader.palette
            val previousHits = forecast.hits
            val selected = RideTimings.measure("plan") {
                forecast.next(state, terrain, field, settings, config.icerHorizon, boat.tickCount.toLong(),
                    !config.hudHidden)
            }
            if (forecast.hits > previousHits) RideTimings.sample?.accept("async", 0)
            forecast.lastMiss?.let { RideTimings.sample?.accept("miss.$it", 0) }
            val control = pilot.controller
            if (control.trajectory.size >= 2) RideTimings.measure("prepare") {
                // All world access stays here, including the next window if an anchor
                // boundary is about to be crossed. Check section identities again next tick.
                val next = field.resolve(state, selected)?.let { field.measure(it) }
                if (next != null && !next.ejected) {
                    fun anchor(x: Double) = floor(x).toInt() shr 3
                    val q = next.position
                    val shifted = anchor(q.x) != anchor(state.position.x) || anchor(q.z) != anchor(state.position.z)
                    val region = if (shifted && next.y == state.y)
                        reader.volume(config.icerHorizon + 3, settings.int(IcerParameter.DROP_DEPTH), field, q.x, q.z)
                    else field
                    if (region !== field || pilot.needsSolve(next)) {
                        val slice = if (region === field && next.y == state.y) terrain else reader.slice(region, next.y)
                        forecast.prepare(next, field, slice, region, settings, config.icerHorizon,
                            boat.tickCount.toLong() + 1, !config.hudHidden)
                    }
                }
            }
            mapReading = MapReading(terrain, state.speed * 20, pilot.route, control.progress, control.trajectory,
                field, state.y, state.velocity, state.yaw, control.levels,
                control.parkour?.points?.drop(control.padIndex).orEmpty(), control.search.probes, control.search.rejected,
                control.search.visited, control.search.discarded, control.search.limited, palette)
            val plan = if (control.trajectory.isEmpty()) "等待安全路线" else
                String.format(Locale.ROOT, "%d 刻 · %.2f ms", control.trajectory.size - 1, control.solveMillis)
            reading = PilotDisplay(control.status, state.speed * 20.0, selected.label(), control.support.label,
                plan, control.trials.map { trial ->
                    val label = if (trial.input.forward) "W" else if (trial.input.backward) "S" else "松开"
                    val support = if (!trial.supported) "未通过" else if (control.parkour != null) "已落稳" else "全程压冰"
                    val error = trial.rms?.let { String.format(Locale.ROOT, "%.3f 格", it) } ?: "未知"
                    TrialDisplay(label, support, error)
                })
            lines.update(boat.boundingBox.maxY + 0.12, terrain, pilot.route, control, state.position)
            selected
        } catch (e: RuntimeException) {
            reset()
            val now = System.currentTimeMillis()
            if (now - lastError > 5000) {
                logger.warn("Unable to plan boat input", e)
                lastError = now
            }
            reading = PilotDisplay("路线计算失败，已松键", state.speed * 20, "", "未知", "等待重试")
            BoatInput.RELEASED
        }
        boat.setInput(input.left, input.right, input.forward, input.backward)
    }

    private fun BoatInput.label() = buildString {
        if (forward) append('W')
        if (left) append('A')
        if (backward) append('S')
        if (right) append('D')
    }

    fun tick(client: Minecraft) {
        val vehicle = client.player?.vehicle as? AbstractBoat
        manualSpeed = vehicle?.deltaMovement?.horizontalDistance()?.times(20.0) ?: 0.0
        if (!config.enabled || client.player?.vehicle !== boat || client.level !== boat?.level() ||
            boat?.controllingPassenger !== client.player) reset()
        // When steering by hand, copy terrain only. Never call next() or write boat inputs.
        if (boat != null) return
        mapReading = if (vehicle != null && vehicle.level() === client.level && config.showMinimap && !config.hudHidden) {
            try {
                val reader = terrainFor(vehicle)
                val field = reader.volume(
                    MinimapView.MAX_RADIUS.toInt() + 3, settings.int(IcerParameter.DROP_DEPTH), mapReading?.volume)
                MapReading(reader.slice(field, vehicle.y), manualSpeed, volume = field,
                    altitude = vehicle.y, velocity = Point2(vehicle.deltaMovement.x, vehicle.deltaMovement.z),
                    bow = Math.toRadians(vehicle.yRot.toDouble()), palette = reader.palette)
            } catch (e: RuntimeException) {
                val now = System.currentTimeMillis()
                if (now - lastError > 5000) {
                    logger.warn("Unable to read minimap terrain", e)
                    lastError = now
                }
                null
            }
        } else {
            adapter = null
            null
        }
    }

    fun renderGizmos() {
        val client = Minecraft.getInstance()
        val position = boat?.getPosition(client.deltaTracker.getGameTimeDeltaPartialTick(false))
        RideTimings.measure("overlay") {
            lines.draw(config.enabled && config.showRoute && boat != null, config.alwaysOnTop,
                position?.let { Point2(it.x, it.z) }, !client.options.cameraType.isFirstPerson)
        }
    }

    private fun reset() {
        if (boat == null && reading == null) return
        boat = null
        adapter = null
        map = null
        volume = null
        mapReading = null
        reading = null
        forecast.reset()
    }

    override fun close() {
        reset()
        adapter = null
        mapReading = null
        worker.shutdownNow()
    }
}

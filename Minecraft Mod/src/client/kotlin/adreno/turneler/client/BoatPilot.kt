package adreno.turneler.client

import adreno.turneler.navigation.*
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import org.slf4j.LoggerFactory
import java.util.Locale

/** Vanilla owns the boat. This hook changes only the four inputs, once per controlBoat. */
class BoatPilot(private val config: TurnelerConfig) : AutoCloseable {
    private val logger = LoggerFactory.getLogger(BoatPilot::class.java)
    private val pilot = LocalPilot()
    private val lines = RouteOverlay()
    private var boat: AbstractBoat? = null
    private var map: IceTerrain? = null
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

    fun controlBoat(client: Minecraft, boat: AbstractBoat, angularVelocity: Float) {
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
            Math.toRadians(boat.yRot.toDouble()), Math.toRadians(angularVelocity.toDouble()), y = boat.y)
        val input = try {
            val terrain = MinecraftTerrain(level, boat).snapshot(config.icerHorizon + 3, map)
            map = terrain
            val selected = pilot.next(state, terrain, settings, config.icerHorizon, boat.tickCount.toLong(),
                !config.hudHidden)
            val control = pilot.controller
            mapReading = MapReading(terrain, state.speed * 20, pilot.route, control.progress, control.trajectory)
            val plan = if (control.trajectory.isEmpty()) "等待安全路线" else
                String.format(Locale.ROOT, "%d 刻 · %.2f ms", control.trajectory.size - 1, control.solveMillis)
            reading = PilotDisplay(control.status, state.speed * 20.0, selected.label(), control.support.label,
                plan, control.trials.map { trial ->
                    val label = if (trial.input.forward) "W" else if (trial.input.backward) "S" else "松开"
                    val support = if (trial.supported) "全程压冰" else "未通过"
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
                val terrain = MinecraftTerrain(vehicle.level(), vehicle)
                    .snapshot(MinimapView.MAX_RADIUS.toInt() + 3, mapReading?.terrain)
                MapReading(terrain, manualSpeed)
            } catch (e: RuntimeException) {
                val now = System.currentTimeMillis()
                if (now - lastError > 5000) {
                    logger.warn("Unable to read minimap terrain", e)
                    lastError = now
                }
                null
            }
        } else null
    }

    fun renderGizmos() {
        val client = Minecraft.getInstance()
        val position = boat?.getPosition(client.deltaTracker.getGameTimeDeltaPartialTick(false))
        lines.draw(config.enabled && config.showRoute && boat != null, config.alwaysOnTop,
            position?.let { Point2(it.x, it.z) }, !client.options.cameraType.isFirstPerson)
    }

    private fun reset() {
        if (boat == null && reading == null) return
        boat = null
        map = null
        mapReading = null
        reading = null
        pilot.reset()
    }

    override fun close() {
        reset()
        mapReading = null
    }
}
